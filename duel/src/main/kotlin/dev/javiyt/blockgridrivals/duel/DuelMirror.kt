package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import dev.javiyt.blockgridrivals.engine.play

/**
 * In-memory mirror of a duel room (docs/tasks/T30.md): it replays and
 * validates the rival's moves on top of the same deterministic
 * Adventure engine (`:engine`) that each phone runs locally, so the
 * points of the two boards can be checked without trusting anything a
 * remote peer sends.
 *
 * Design boundaries (docs/DUELS.md «Technical design», «Protocol v1»):
 *
 * - Each player has an independent mirrored state, created from the
 *   shared [ChallengeSpec] through two separate [ChallengeSpec.initialState]
 *   calls; replaying one player's events never touches the other's
 *   board («Replay actions per player, independently of the order
 *   between players»).
 * - Events are validated before the engine: admitted channel bound to
 *   the event's player, the room's round id and the field ranges
 *   (sequence ≥ 1, slot 0–2, row/column 0–7). Anything impossible is
 *   classified [MoveClassification.ILLEGAL] without touching the state;
 *   arbitrary objects are never deserialized.
 * - Per-player ordering follows the sequence: an identical duplicate is
 *   [MoveClassification.REPEATED] (acknowledged, never re-applied or
 *   scored twice); a future sequence is [MoveClassification.SEQUENCE_SLOT]
 *   and the mirror reports the pending prefix to request; two different
 *   actions with the same number are [MoveClassification.CONFLICT] and
 *   pause that player's flow for discrepancy — never adjudicated by
 *   silence. Resuming a paused flow is T31 (RESUME); T30 deliberately
 *   offers no resume path.
 * - Points and `solved` come **only** from the engine
 *   ([GameState.points], [EndReason.VICTORY] via [PlayerOutcome]); a
 *   [MoveEvent] carries no score, so no remote input can ever inflate a
 *   result (docs/DUELS.md: «without trusting sent points»).
 * - A player whose board finished stops accepting local inputs (the
 *   engine answers NOT_PLAYING, [localMove] returns `null`) but keeps
 *   validating the rival's flow: [apply], [ack] and deduplication of
 *   the other player stay fully operational (docs/DUELS.md: «A finished
 *   player stays connected to validate the other»).
 * - Accepted events are recorded in a per-player [BoundedMoveLog]
 *   (batches of at most TRAY_SIZE events), sealed automatically when a
 *   batch fills; the history lives in memory for the duration of the
 *   room only.
 *
 * Pure and deterministic: no I/O, no clock, no sockets (transport and
 * codec are T31). All state is in memory and compared by content.
 */
class DuelMirror(val spec: ChallengeSpec) {

    /** The round the mirror speaks; events of another round are ILLEGAL. */
    private val roundId: String = spec.roundId

    /** Independent mirrored state per player (two separate creations). */
    private val states = mutableMapOf<DuelPlayer, GameState>()

    /** Applied events per player, keyed by sequence; exactly 1..ack are present. */
    private val applied = mutableMapOf<DuelPlayer, MutableMap<Long, MoveEvent>>()

    /** Largest applied contiguous prefix per player (the ACK of docs/DUELS.md). */
    private val prefixes = mutableMapOf<DuelPlayer, Long>()

    /** Highest well-formed sequence observed per player (for the pending prefix). */
    private val highestSeen = mutableMapOf<DuelPlayer, Long>()

    /** Bounded move log per player (docs/tasks/T30.md point 1). */
    private val logs = mutableMapOf<DuelPlayer, BoundedMoveLog>()

    /** Players whose flow is paused for discrepancy (docs/DUELS.md). */
    private val paused = mutableSetOf<DuelPlayer>()

    /** Admitted channel bound to each player (docs/DUELS.md: identity bound to channel). */
    private val channels = mutableMapOf<DuelPlayer, ChannelId>()

    init {
        for (player in listOf(DuelPlayer.A, DuelPlayer.B)) {
            states[player] = spec.initialState()
            applied[player] = mutableMapOf()
            prefixes[player] = 0L
            highestSeen[player] = 0L
            logs[player] = BoundedMoveLog()
        }
    }

    // ----------------------------------------------------------------
    // Room admission (identity bound to the admitted channel).
    // ----------------------------------------------------------------

    /**
     * Binds [origin] to [player] as the admitted channel of the room.
     * A channel admitted to one player can never serve another (the
     * identity stays bound), and a player is never replaced mid-game
     * (docs/DUELS.md: «Do not accept old messages nor allow replacing
     * a participant mid-game»).
     *
     * @throws IllegalStateException when the channel is already
     *   admitted to the other player or the player already holds a
     *   different channel.
     */
    fun admit(player: DuelPlayer, origin: ChannelId) {
        channels.forEach { (boundPlayer, boundChannel) ->
            if (boundChannel == origin && boundPlayer != player) {
                throw IllegalStateException(
                    "channel '${origin.value}' is already admitted to player $boundPlayer",
                )
            }
        }
        val current = channels[player]
        if (current != null && current != origin) {
            throw IllegalStateException(
                "player $player is already bound to channel '${current.value}'; " +
                    "replacing a participant mid-game is not allowed",
            )
        }
        channels[player] = origin
    }

    /** The admitted channel of [player], or `null` before admission. */
    fun channelOf(player: DuelPlayer): ChannelId? = channels[player]

    // ----------------------------------------------------------------
    // Local play.
    // ----------------------------------------------------------------

    /**
     * Produces and applies one local move of [player] and returns the
     * generated [MoveEvent], or `null` when no MOVE is generated
     * (docs/DUELS.md: «An invalid local action does not generate a
     * MOVE»):
     *
     * - the player is not admitted yet (a local event needs its
     *   admitted channel as origin) — throws [IllegalStateException],
     *   a room misuse, not a game flow;
     * - the player's flow is paused for discrepancy;
     * - the board finished (frozen copy: the engine answers NOT_PLAYING);
     * - the engine rejects the action (invalid slot, out of bounds,
     *   overlap): the state stays untouched.
     *
     * The event is generated with the next sequence of the player and
     * applied through the same [apply] path as a remote event, so there
     * is a single validation and scoring source of truth.
     */
    fun localMove(player: DuelPlayer, slot: Int, row: Int, column: Int): MoveEvent? {
        val origin = channels[player]
            ?: throw IllegalStateException("player $player is not admitted to any channel")
        if (player in paused) return null
        val state = states.getValue(player)
        if (state.phase != GamePhase.PLAYING) return null
        val action = PlayAction(
            sessionId = state.deal.seed,
            turn = state.turn,
            slot = slot,
            anchor = Anchor(row, column),
        )
        if (play(state, action) !is PlayResult.Accepted) return null
        val event = MoveEvent(
            player = player,
            roundId = roundId,
            sequence = prefixes.getValue(player) + 1L,
            slot = slot,
            row = row,
            column = column,
        )
        val classification = apply(origin, event)
        check(classification == MoveClassification.ACCEPTED) {
            "a pre-validated local move must be accepted, got $classification"
        }
        return event
    }

    // ----------------------------------------------------------------
    // Remote validation.
    // ----------------------------------------------------------------

    /**
     * Validates and applies one event received on [origin]. The
     * classification follows [MoveClassification]; the board changes
     * only on [MoveClassification.ACCEPTED].
     *
     * Validation order (each step leaves the state untouched):
     *
     * 1. [origin] must be an admitted channel bound to [event.player]
     *    (an unadmitted channel or a foreign player is ILLEGAL);
     * 2. [event.roundId] must be the room's round (an old or foreign
     *    round is ILLEGAL);
     * 3. field ranges: sequence ≥ [MoveEvent.MIN_SEQUENCE], slot
     *    0 until TRAY_SIZE, row/column 0 until Board.SIZE (otherwise
     *    ILLEGAL);
     * 4. a paused flow classifies every well-formed event CONFLICT
     *    (no further application until external resolution, T31);
     * 5. sequence ≤ ack: identical duplicate REPEATED (acknowledged
     *    without reapplying), different action CONFLICT (pause);
     * 6. sequence = ack + 1: the engine decides — ACCEPTED (state and
     *    prefix advance, the event joins the bounded log) or ILLEGAL
     *    (an engine rejection never spends piece, turn, streak nor
     *    draw);
     * 7. sequence > ack + 1: SEQUENCE_SLOT; [pendingPrefix] reports
     *    what to request.
     */
    fun apply(origin: ChannelId, event: MoveEvent): MoveClassification {
        // 1. Channel admitted and bound to the event's player.
        val boundPlayer = channels.entries.firstOrNull { it.value == origin }?.key
            ?: return MoveClassification.ILLEGAL
        if (boundPlayer != event.player) return MoveClassification.ILLEGAL

        // 2. Round isolation.
        if (event.roundId != roundId) return MoveClassification.ILLEGAL

        // 3. Field ranges (an impossible field is rejected, not applied).
        if (event.sequence < MoveEvent.MIN_SEQUENCE) return MoveClassification.ILLEGAL
        if (event.slot !in 0 until TRAY_SIZE) return MoveClassification.ILLEGAL
        if (event.row !in 0 until Board.SIZE || event.column !in 0 until Board.SIZE) {
            return MoveClassification.ILLEGAL
        }

        val player = event.player
        highestSeen[player] = maxOf(highestSeen.getValue(player), event.sequence)

        // 4. Paused flow: no further event of this stream is applied.
        if (player in paused) return MoveClassification.CONFLICT

        val prefix = prefixes.getValue(player)
        val seen = applied.getValue(player)

        return when {
            // Already-applied sequences: deduplication by content.
            event.sequence <= prefix -> {
                val previous = seen.getValue(event.sequence)
                if (previous == event) {
                    // Identical duplicate: ACK without reapplying (AC-2a).
                    MoveClassification.REPEATED
                } else {
                    // Two different actions with the same number: pause
                    // for discrepancy, never adjudicate by silence.
                    paused += player
                    MoveClassification.CONFLICT
                }
            }

            // Next in order: the deterministic engine decides.
            event.sequence == prefix + 1L -> {
                val state = states.getValue(player)
                val action = PlayAction(
                    sessionId = state.deal.seed,
                    turn = state.turn,
                    slot = event.slot,
                    anchor = Anchor(event.row, event.column),
                )
                when (val result = play(state, action)) {
                    is PlayResult.Accepted -> {
                        states[player] = result.state
                        prefixes[player] = event.sequence
                        seen[event.sequence] = event
                        appendToLog(player, event)
                        MoveClassification.ACCEPTED
                    }

                    is PlayResult.Rejected -> MoveClassification.ILLEGAL
                }
            }

            // Future sequence: request the pending prefix.
            else -> MoveClassification.SEQUENCE_SLOT
        }
    }

    /**
     * Largest applied contiguous prefix of [player] — the ACK sent to
     * the peer (docs/DUELS.md: «Confirm the largest applied prefix per
     * player»); `0` before any accepted move. A duplicate never moves
     * it (AC-2a: a repeated message does not add twice).
     */
    fun ack(player: DuelPlayer): Long = prefixes.getValue(player)

    /**
     * The prefix to request from [player] when a future sequence was
     * observed (docs/DUELS.md: «A future sequence requests the pending
     * prefix»): `1 + ack .. highestSeen - 1` while a gap exists,
     * `null` when the next expected sequence is the one to apply.
     */
    fun pendingPrefix(player: DuelPlayer): LongRange? {
        val prefix = prefixes.getValue(player)
        val highest = highestSeen.getValue(player)
        return if (highest >= prefix + 2L) (prefix + 1L)..(highest - 1L) else null
    }

    /** True when [player]'s flow is paused for discrepancy (T31 resumes it). */
    fun isPaused(player: DuelPlayer): Boolean = player in paused

    /** The mirrored state of [player]; points, board and progress come from the engine. */
    fun state(player: DuelPlayer): GameState = states.getValue(player)

    /**
     * Engine-derived outcome of [player]: [solved] agrees with
     * [EndReason.VICTORY] and the points are the engine's
     * ([PlayerOutcome] invariant, AC-2e). No event input reaches here.
     */
    fun outcome(player: DuelPlayer): PlayerOutcome {
        val state = states.getValue(player)
        return PlayerOutcome(
            solved = state.endReason == EndReason.VICTORY,
            points = state.points,
            endReason = state.endReason,
        )
    }

    /**
     * The duel summary: the two engine-derived outcomes resolved by
     * [resolveDuel] (T29). Computed independently of any ordering
     * between players; identical replays always yield identical
     * summaries (AC-1).
     */
    fun summary(): DuelResult = resolveDuel(
        DuelReport(
            a = outcome(DuelPlayer.A),
            b = outcome(DuelPlayer.B),
        ),
    )

    /** The bounded move log of [player] (accepted events, batches ≤ TRAY_SIZE). */
    fun log(player: DuelPlayer): BoundedMoveLog = logs.getValue(player)

    /** Records an accepted event, sealing the current batch when it fills. */
    private fun appendToLog(player: DuelPlayer, event: MoveEvent) {
        val log = logs.getValue(player)
        if (!log.append(event)) {
            // The open batch is full (append returned false): seal it
            // and the fresh one accepts the event.
            check(log.sealBatch()) { "a full batch must be sealable" }
            check(log.append(event)) { "a fresh batch must accept the next event" }
        }
    }
}