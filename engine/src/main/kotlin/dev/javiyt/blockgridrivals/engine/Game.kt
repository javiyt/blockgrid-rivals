package dev.javiyt.blockgridrivals.engine

import java.time.LocalDate

/**
 * Free mode session (docs/tasks/T07.md): the stable state, the move
 * transition and the pure move query of the technical contracts in
 * docs/ARCHITECTURE.md (`newGame(seed), play(state, action)` and
 * `hasMove(state)`).
 *
 * The transition follows docs/RULES.md «Resolving a move» in order:
 *
 * 1. Validate session, phase, turn, slot, bounds and collisions. An
 *    invalid action returns a reason without spending piece, turn or
 *    streak: a rejection never modifies the input state nor the next
 *    draw (docs/ARCHITECTURE.md). Identity, turn and tray are checked
 *    before touching the board (point 1 of the sheet).
 * 2. Mark the piece, compute the complete rows and columns before
 *    emptying them and clear their union ([resolve], T05).
 * 3. With `n` the placed size and `L` the total number of lines: if `L`
 *    is zero the streak resets to 0 and `n` is added; if `L` is
 *    positive the streak increments and `n + 12 * L^2 + 4 * (streak - 1)`
 *    is added, in `Long` (docs/RULES.md).
 * 4. Consume the slot and advance the turn, then evaluate the end of
 *    the session, branching by [GameState.mode] (docs/RULES.md step 4):
 *    in [GameMode.FREE] [consume] (T06) replenishes the tray from the
 *    generator when it empties, so the game is never lost when emptying
 *    the tray without trying the next one, and defeat is evaluated over
 *    the remaining pieces: if no remaining piece fits in any of the 64
 *    anchors, the game is lost even with free cells.
 *    In [GameMode.CAMPAIGN] and [GameMode.DAILY] the batches are finite
 *    ([consumeCampaign], T13): victory takes priority over any defeat,
 *    then an empty tray loads the next batch, exhaustion of the batches
 *    loses with [EndReason.OUT_OF_BATCHES] and a blockage loses with
 *    [EndReason.BLOCKED] even with future batches. The Daily challenge
 *    (T19) shares the campaign machinery but plays the mirrored variant
 *    of the board and of each piece geometry ([DailyChallenge.kt]).
 *
 * The visual data of the move ([MoveDelta]) travels separately from the
 * stable [GameState]: dialogs, animations and previews are never stored
 * (docs/ARCHITECTURE.md). The engine is pure: no Context, clock, I/O or
 * global generators.
 */

/**
 * Game mode of the session: [FREE] (docs/tasks/T07.md), [CAMPAIGN],
 * the Adventure levels with finite batches and goals
 * (docs/tasks/T13.md), or [DAILY], the local daily challenge (T19):
 * the level of the day with mirrored board and piece geometries,
 * finite batches and goals like the campaign ([DailyChallenge.kt]).
 */
enum class GameMode { FREE, CAMPAIGN, DAILY }

/**
 * Phase of the session. Free mode only reaches [PLAYING] and [LOST];
 * Adventure adds [WON] when the level goals are met. `PAUSED` belongs
 * to later tasks (docs/RULES.md step 4).
 */
enum class GamePhase { PLAYING, WON, LOST }

/**
 * Exact reason a session ended (docs/tasks/T13.md, point 2: «Emit the
 * exact end reason»). It is [EndReason.NONE] while the session is
 * [GamePhase.PLAYING]; in Free mode a defeat reports [EndReason.BLOCKED].
 */
enum class EndReason {
    /** The session is still playing (no end reason yet). */
    NONE,

    /** The level goals were met; victory takes priority over any defeat. */
    VICTORY,

    /** The finite batches are exhausted without a victory. */
    OUT_OF_BATCHES,

    /** No remaining piece fits in any anchor, even with future batches. */
    BLOCKED,
}

/**
 * Stable state of a Free mode session (docs/ARCHITECTURE.md): the mode,
 * the phase, the board, the dealing fragment (seed identity, current `s`
 * and tray), the turn, the points and the streak. Immutable and compared
 * by content; it carries no visual data.
 */
data class GameState(
    val mode: GameMode,
    val phase: GamePhase,
    val board: Board,
    val deal: DealState,
    val turn: Long,
    val points: Long,
    val streak: Int,

    /**
     * Adventure progress (content identity, goals, batch index, lines,
     * gems and remaining gem cells); `null` in Free mode
     * (docs/ARCHITECTURE.md, docs/tasks/T13.md).
     */
    val campaign: CampaignProgress? = null,

    /**
     * Exact end reason of the session; [EndReason.NONE] while playing
     * (docs/RULES.md step 4; docs/tasks/T13.md point 2).
     */
    val endReason: EndReason = EndReason.NONE,

    /**
     * Calendar date of the daily challenge the session belongs to
     * (docs/RULES.md «Local daily challenge»; T19): the start date is
     * respected even if the day changes mid-game, and the session is
     * saved with it. `null` in Free and campaign modes. The engine is
     * pure (docs/ARCHITECTURE.md): the date enters as a value and the
     * engine never reads a clock.
     */
    val challengeDate: LocalDate? = null,
)

/**
 * User intent to place a piece (docs/ARCHITECTURE.md, unidirectional
 * flow): it carries the session identity and the turn the user saw, so a
 * stale or foreign attempt is rejected before any effect.
 */
data class PlayAction(
    /**
     * Identity of the session: the seed with which it was created. In a
     * campaign session it is the identity derived from the level and the
     * content version ([campaignSessionId], docs/tasks/T13.md).
     */
    val sessionId: Long,

    /** The turn the user saw when building the action. */
    val turn: Long,

    /** Tray slot to spend: 0 = A, 1 = B, 2 = C. */
    val slot: Int,

    /** Anchor of the placement: top-left corner of the shape's box. */
    val anchor: Anchor,
)

/**
 * Rejection reasons of [play], in contractual order: the session,
 * identity, turn and tray checks run before the board checks, so an
 * action that fails several checks reports the first one (docs/RULES.md
 * step 1; point 1 of the sheet).
 */
enum class PlayRejection {
    /** The session is finished: a finished game accepts no inputs. */
    NOT_PLAYING,

    /** The action belongs to another session. */
    SESSION_MISMATCH,

    /** The action was built on a previous turn (stale callback). */
    STALE_TURN,

    /** The slot is out of range or already spent. */
    INVALID_SLOT,

    /** Some cell of the shape falls outside the board. */
    OUT_OF_BOUNDS,

    /** Some cell of the shape falls on an occupied cell. */
    OVERLAP,
}

/**
 * Visual delta of an accepted move (docs/ARCHITECTURE.md: «An accepted
 * result includes the visual delta of that move»). Transient data for
 * rendering: it is never stored in [GameState].
 */
data class MoveDelta(
    /** Slot that was spent. */
    val slot: Int,

    /** Cells added by the placed piece. */
    val placedCells: Set<Cell>,

    /** Union of the cells of the complete lines, cleared once each. */
    val clearedCells: Set<Cell>,

    /** Indices of the complete rows, in ascending order. */
    val clearedRows: List<Int>,

    /** Indices of the complete columns, in ascending order. */
    val clearedColumns: List<Int>,

    /** Points earned by this move (docs/RULES.md step 3). */
    val pointsEarned: Long,

    /** Streak after applying the move. */
    val newStreak: Int,

    /** True when the move ended the game with a defeat. */
    val defeated: Boolean,

    /**
     * Number of lines completed by this move (docs/RULES.md step 2);
     * the campaign goals accumulate it (docs/tasks/T13.md point 2).
     */
    val completedLines: Int = 0,

    /**
     * Gems collected by this move from the cleared union; a gem in a
     * cross counts once (docs/RULES.md step 2; T13 point 2).
     */
    val collectedGems: Int = 0,

    /**
     * Exact end reason after the move; [EndReason.NONE] when the
     * session continues (docs/RULES.md step 4).
     */
    val endReason: EndReason = EndReason.NONE,
)

/**
 * Result of [play]: accepted with the new state and the visual delta, or
 * rejected with a reason and the input state intact (a rejected result
 * never spends piece, turn, streak nor draw).
 */
sealed class PlayResult {

    /** Accepted move: new stable state and its visual delta. */
    data class Accepted(val state: GameState, val delta: MoveDelta) : PlayResult()

    /** Rejected move: the reason; [state] is the input state, unmodified. */
    data class Rejected(val reason: PlayRejection, val state: GameState) : PlayResult()
}

/**
 * Creates an empty Free mode session from [seed] (docs/RULES.md «Free
 * mode»): empty board, turn, points and streak at zero, phase [PLAYING]
 * and the first batch dealt in the order A, B and C. Deterministic: the
 * same seed always produces the same session.
 */
fun newGame(seed: Long): GameState = GameState(
    mode = GameMode.FREE,
    phase = GamePhase.PLAYING,
    board = Board.empty(),
    deal = newDeal(seed),
    turn = 0L,
    points = 0L,
    streak = 0,
)

/**
 * Applies the user intent [action] to [state] (docs/RULES.md «Resolving a
 * move»). On rejection the input state and the next draw are untouched;
 * on acceptance the new state and the visual delta are returned
 * separately (docs/ARCHITECTURE.md).
 */
fun play(state: GameState, action: PlayAction): PlayResult {
    // Step 1: validate identity, turn and tray before touching the board.
    if (state.phase != GamePhase.PLAYING) {
        return PlayResult.Rejected(PlayRejection.NOT_PLAYING, state)
    }
    if (action.sessionId != state.deal.seed) {
        return PlayResult.Rejected(PlayRejection.SESSION_MISMATCH, state)
    }
    if (action.turn != state.turn) {
        return PlayResult.Rejected(PlayRejection.STALE_TURN, state)
    }
    val piece = state.deal.tray.pieces.getOrNull(action.slot)
        ?: return PlayResult.Rejected(PlayRejection.INVALID_SLOT, state)

    // Step 2: place the piece; bounds before overlap (T04 contract).
    // The Daily challenge mirrors the catalog geometry within its box
    // (docs/RULES.md «Local daily challenge»); every other mode plays
    // the geometry as written in the catalog.
    val shape = shapeForPlacement(state.mode, piece)
    val placement = place(state.board, shape, action.anchor)
    val placed = when (placement) {
        is Placement.Success -> placement
        is Placement.Failure -> {
            val reason = when (placement.reason) {
                RejectionReason.OUT_OF_BOUNDS -> PlayRejection.OUT_OF_BOUNDS
                RejectionReason.OVERLAP -> PlayRejection.OVERLAP
            }
            return PlayResult.Rejected(reason, state)
        }
    }

    // Step 3: resolve the lines and score the move (docs/RULES.md).
    val resolution = resolve(placed.board)
    val lineCount = resolution.rows.size + resolution.columns.size
    val placedSize = shape.size.toLong()
    val newStreak: Int
    val pointsEarned: Long
    if (lineCount == 0) {
        newStreak = 0
        pointsEarned = placedSize
    } else {
        newStreak = state.streak + 1
        pointsEarned = placedSize + 12L * lineCount * lineCount + 4L * (newStreak - 1)
    }

    // Step 4 (docs/RULES.md): consume the slot, advance the goals and
    // evaluate the end. Victory takes priority over any defeat (T13).
    val deal: DealState
    val phase: GamePhase
    val endReason: EndReason
    val campaign: CampaignProgress?
    val collectedGems: Int
    val defeated: Boolean
    when (state.mode) {
        GameMode.FREE -> {
            // Consume replenishes the tray from the generator when it
            // empties and defeat is evaluated over the remaining pieces.
            deal = consume(state.deal, action.slot)
            defeated = !anyRemainingPieceFits(resolution.board, deal.tray, state.mode)
            phase = if (defeated) GamePhase.LOST else GamePhase.PLAYING
            endReason = if (defeated) EndReason.BLOCKED else EndReason.NONE
            campaign = null
            collectedGems = 0
        }

        // Campaign and daily share the finite-batch machinery (T13,
        // T19): the daily differs only in the mirrored geometries
        // resolved in step 2 and in the session identity.
        GameMode.CAMPAIGN, GameMode.DAILY -> {
            val progress = checkNotNull(state.campaign) {
                "a campaign or daily session always carries its progress"
            }
            val consumed = consumeCampaign(state.deal, progress, action.slot)
            deal = consumed.first
            // Accumulate from the cleared union (docs/RULES.md step 2):
            // each gem cell is collected once, intersections included.
            val collected = resolution.clearedCells intersect progress.remainingGems
            val updated = consumed.second.copy(
                lines = progress.lines + lineCount,
                gems = progress.gems + collected.size,
                remainingGems = progress.remainingGems - collected,
            )
            campaign = updated
            collectedGems = collected.size
            val won = updated.lines >= updated.goalLines && updated.gems >= updated.goalGems
            when {
                // Victory first: it takes priority over any defeat.
                won -> {
                    phase = GamePhase.WON
                    endReason = EndReason.VICTORY
                    defeated = false
                }

                // Empty tray with no batches left: the finite deal is over.
                deal.tray.isEmpty && updated.batchIndex >= updated.trays.size -> {
                    phase = GamePhase.LOST
                    endReason = EndReason.OUT_OF_BATCHES
                    defeated = true
                }

                // No remaining piece fits in any of the 64 anchors, even
                // with future batches (they load only when the tray empties).
                !anyRemainingPieceFits(resolution.board, deal.tray, state.mode) -> {
                    phase = GamePhase.LOST
                    endReason = EndReason.BLOCKED
                    defeated = true
                }

                else -> {
                    phase = GamePhase.PLAYING
                    endReason = EndReason.NONE
                    defeated = false
                }
            }
        }
    }
    val nextState = state.copy(
        phase = phase,
        board = resolution.board,
        deal = deal,
        turn = state.turn + 1,
        points = state.points + pointsEarned,
        streak = newStreak,
        campaign = campaign,
        endReason = endReason,
    )
    val delta = MoveDelta(
        slot = action.slot,
        placedCells = placed.addedCells,
        clearedCells = resolution.clearedCells,
        clearedRows = resolution.rows,
        clearedColumns = resolution.columns,
        pointsEarned = pointsEarned,
        newStreak = newStreak,
        defeated = defeated,
        completedLines = lineCount,
        collectedGems = collectedGems,
        endReason = endReason,
    )
    return PlayResult.Accepted(nextState, delta)
}

/**
 * Pure query: true when some remaining piece of the tray fits in at
 * least one of the 64 anchors of [state.board] (point 3 of the sheet).
 * Independent of the stored phase (docs/ARCHITECTURE.md): a finished
 * session can still be queried. An empty tray has no move. The Daily
 * challenge fits with its mirrored geometries (T19).
 */
fun hasMove(state: GameState): Boolean =
    anyRemainingPieceFits(state.board, state.deal.tray, state.mode)

/**
 * The placement geometry of [piece] in [mode]: the Daily challenge
 * mirrors the catalog geometry within its box (docs/RULES.md
 * «Local daily challenge», T19); every other mode plays the geometry
 * as written in the catalog. Pure lookup, no state.
 */
internal fun shapeForPlacement(mode: GameMode, piece: PieceId): Shape {
    val shape = ShapeCatalog.byId(piece)
    return if (mode == GameMode.DAILY) shape.mirrored() else shape
}

/**
 * Sweeps the 64 anchors for each non-null piece of [tray] over [board]
 * and reports whether any placement is accepted, with the placement
 * geometry of [mode] (the Daily challenge mirrors, T19). Pure query
 * shared by [hasMove] and the defeat checks of [play] in all modes.
 */
internal fun anyRemainingPieceFits(board: Board, tray: Tray, mode: GameMode): Boolean {
    val pieces = tray.pieces.filterNotNull()
    if (pieces.isEmpty()) return false
    return pieces.any { piece ->
        val shape = shapeForPlacement(mode, piece)
        (0 until Board.SIZE).any { row ->
            (0 until Board.SIZE).any { column ->
                inspect(board, shape, Anchor(row, column)).rejection == null
            }
        }
    }
}