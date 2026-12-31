package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.EndReason

/**
 * Room state machine of one duel endpoint (docs/tasks/T31.md point 3):
 * negotiation, proposal, readies, start, MOVE/ACK and close, with the
 * same player perspective in both instances. Each session owns one
 * [DuelChannel], one [DuelFrameCodec] and one [DuelMirror] built on the
 * shared [ChallengeSpec]; all domain decisions (move validation,
 * ordering, points, victory) stay delegated to the mirror and the
 * T29 rules — the session only routes messages and enforces the phase
 * gates (docs/DUELS.md: «Separate the transport from the logic»).
 *
 * Flow (docs/DUELS.md «Protocol v1»):
 *
 * 1. [DuelMessage.Hello]/[DuelMessage.Accept]/[DuelMessage.Reject]
 *    negotiate [DUEL_PROTOCOL_VERSION]; an incompatible version is
 *    rejected and never reaches START.
 * 2. [DuelMessage.Offer] carries the round id and the challenge
 *    fingerprint ([ChallengeSpec.fingerprint]); a different
 *    fingerprint (or round) is rejected **before** any READY. A changed
 *    proposal clears both readies.
 * 3. [DuelMessage.Ready] from both sides and a single [DuelMessage.Start]
 *    from the proposer launch the round.
 * 4. [DuelMessage.Move] is applied through [DuelMirror.apply] (the
 *    five contractual fields, round isolation and field ranges are the
 *    mirror's contract); [DuelMessage.Ack] confirms the largest applied
 *    prefix per player.
 * 5. [DuelMessage.Finish] is **not confirmed while a sequence gap
 *    exists** ([DuelMirror.pendingPrefix] non-null): the result stays
 *    pending until the gap fills — «without adjudicating by silence».
 *    Once the sender's mirrored board is verified finished, both sides
 *    exchange [DuelMessage.Result] (canonical summary, engine-derived
 *    scores and the fingerprints of the histories) and
 *    [DuelMessage.ResultAck]; only a matching comparison presents the
 *    result as confirmed.
 *
 * [DuelMessage.Ping], [DuelMessage.Pong] and [DuelMessage.Resume] are
 * **vocabulary reserved for T35** (docs/tasks/T35.md owns heartbeats,
 * loss detection and recovery): the session accepts the types without
 * any recovery behavior.
 *
 * Pure and deterministic: no I/O, no clock, no sockets; the in-memory
 * channel of [InMemoryDuelChannel] is the reference implementation and
 * the real transport (T33+) will implement [DuelChannel].
 */
enum class DuelSessionPhase {

    /** Opening the negotiation (HELLO/ACCEPT/REJECT). */
    NEGOTIATING,

    /** Proposing the challenge (OFFER); readies may start here. */
    PROPOSING,

    /** Both sides confirmed the proposal and wait for START. */
    READY,

    /** The round is running: MOVE/ACK and the close flow. */
    PLAYING,

    /** The result was compared and confirmed; the room is winding down. */
    CLOSING,

    /** The session is over (rejected, closed or finished). */
    CLOSED,
}

/**
 * One endpoint of a duel room. Both instances of a test run the same
 * class with the same [ChallengeSpec] and opposite [localPlayer]
 * seats; [resolveDuel] excludes any host/creator role by design
 * (docs/DUELS.md: swapping who creates the room never alters the
 * winner), so the two sessions always converge on the same
 * [DuelResult].
 *
 * @param spec the shared challenge (round id, content and fingerprint).
 * @param localPlayer the seat this endpoint owns.
 * @param channel the bidirectional byte channel of this endpoint.
 */
class DuelSession(
    val spec: ChallengeSpec,
    val localPlayer: DuelPlayer,
    private val channel: DuelChannel,
) {

    /** The other seat. */
    val peerPlayer: DuelPlayer = localPlayer.opponent()

    private val codec = DuelFrameCodec()
    private val mirror = DuelMirror(spec)

    /** Current room phase. */
    var phase: DuelSessionPhase = DuelSessionPhase.NEGOTIATING
        private set

    /** The result presented as confirmed, or `null` while pending. */
    var confirmedResult: DuelResult? = null
        private set

    /** True when a FINISH arrived while a sequence gap blocked confirmation. */
    var pendingFinish: Boolean = false
        private set

    /** True when this session emitted its RESULT. */
    var resultEmitted: Boolean = false
        private set

    /** The last framing/decoding error that closed the session, if any. */
    var lastError: Exception? = null
        private set

    private var selfReady = false
    private var peerReady = false
    private var offeredLocally = false
    private var forfeitBy: DuelPlayer? = null
    private var emittedResult: DuelResult? = null
    private val peerAcks = mutableMapOf<DuelPlayer, Long>()

    init {
        // Identity bound to the admitted channel (docs/DUELS.md): the
        // local seat plays through its own channel, the rival's remote
        // events through the peer channel; neither can be replaced.
        mirror.admit(localPlayer, ChannelId("local-${spec.roundId}"))
        mirror.admit(peerPlayer, ChannelId("peer-${spec.roundId}"))
    }

    /** The room mirror: boards, outcomes, logs and the pending prefix. */
    fun mirror(): DuelMirror = mirror

    /** The largest prefix of [player] the peer confirmed ([DuelMessage.Ack]). */
    fun peerAck(player: DuelPlayer): Long = peerAcks[player] ?: 0L

    // ----------------------------------------------------------------
    // Drive: read frames and route messages.
    // ----------------------------------------------------------------

    /**
     * Reads every available frame from the channel, decodes it and
     * routes it through [onMessage]; stops at end of stream or when no
     * more data is buffered. A framing or decoding failure closes the
     * session (recorded in [lastError]) — an impossible frame never
     * reaches the game state.
     *
     * @return the number of messages processed.
     */
    fun pump(): Int {
        var processed = 0
        while (true) {
            val chunk = try {
                channel.read(DuelFrameCodec.MAX_FRAME_BYTES + DuelFrameCodec.LENGTH_PREFIX_BYTES)
            } catch (e: Exception) {
                fail(e)
                return processed
            }
            if (chunk == null) {
                // End of stream: a stream that ends in the middle of a
                // payload is truncated data (docs/DUELS.md: «Reject ...
                // truncated data»), so the codec must inspect its
                // leftover buffer before the session winds down.
                if (!codec.failed) {
                    try {
                        codec.endOfStream()
                    } catch (e: DuelFrameException) {
                        fail(e)
                    }
                }
                break
            }
            if (chunk.isEmpty()) break // nothing buffered right now
            val payloads = try {
                codec.feed(chunk)
            } catch (e: DuelFrameException) {
                fail(e)
                return processed
            }
            for (payload in payloads) {
                val message = try {
                    DuelMessageCodec.decode(payload)
                } catch (e: DuelMessageException) {
                    fail(e)
                    return processed
                }
                onMessage(message)
                processed++
            }
        }
        return processed
    }

    /**
     * Routes one decoded message through the phase gates. Public for
     * tests that inject messages directly; [pump] is the normal path.
     */
    fun onMessage(message: DuelMessage) {
        when (message) {
            is DuelMessage.Hello -> onHello(message)
            is DuelMessage.Accept -> onAccept(message)
            is DuelMessage.Reject -> onReject(message)
            is DuelMessage.Offer -> onOffer(message)
            is DuelMessage.Ready -> onReady(message)
            is DuelMessage.Start -> onStart(message)
            is DuelMessage.Move -> onMove(message)
            is DuelMessage.Ack -> onAck(message)
            is DuelMessage.Finish -> onFinish(message)
            is DuelMessage.Result -> onResult(message)
            is DuelMessage.ResultAck -> onResultAck(message)
            is DuelMessage.Forfeit -> onForfeit(message)
            is DuelMessage.Leave -> onLeave()
            // PING/PONG/RESUME: vocabulary reserved for T35, no behavior.
            is DuelMessage.Ping, is DuelMessage.Pong, is DuelMessage.Resume -> Unit
        }
    }

    // ----------------------------------------------------------------
    // Outbound actions.
    // ----------------------------------------------------------------

    /** Opens the negotiation (joiner side); only in [DuelSessionPhase.NEGOTIATING]. */
    fun sendHello() {
        require(phase == DuelSessionPhase.NEGOTIATING) { "HELLO only opens the negotiation, phase is $phase" }
        send(DuelMessage.Hello(DUEL_PROTOCOL_VERSION))
    }

    /** Proposes the challenge (creator side); only in [DuelSessionPhase.PROPOSING]. */
    fun sendOffer() {
        require(phase == DuelSessionPhase.PROPOSING) { "OFFER only proposes during PROPOSING, phase is $phase" }
        offeredLocally = true
        send(DuelMessage.Offer(spec.roundId, spec.fingerprint, DUEL_PROTOCOL_VERSION))
    }

    /**
     * Plays one local move and sends the generated MOVE to the peer.
     * Returns the event, or `null` when no MOVE is generated (paused
     * flow, finished board or engine rejection — docs/DUELS.md: «An
     * invalid local action does not generate a MOVE»).
     *
     * @throws IllegalStateException when the round is not running.
     */
    fun playLocal(slot: Int, row: Int, column: Int): MoveEvent? {
        require(phase == DuelSessionPhase.PLAYING) { "local moves need a running round, phase is $phase" }
        val event = mirror.localMove(localPlayer, slot, row, column) ?: return null
        send(
            DuelMessage.Move(
                player = localPlayer,
                roundId = spec.roundId,
                sequence = event.sequence,
                slot = event.slot,
                row = event.row,
                column = event.column,
            ),
        )
        return event
    }

    /** Announces the end of the local board; the gate decides confirmation. */
    fun sendFinish() {
        require(phase == DuelSessionPhase.PLAYING) { "FINISH needs a running round, phase is $phase" }
        send(DuelMessage.Finish(spec.roundId))
    }

    /** Express surrender of the local player (docs/DUELS.md). */
    fun sendForfeit() {
        require(phase == DuelSessionPhase.PLAYING) { "FORFEIT needs a running round, phase is $phase" }
        send(DuelMessage.Forfeit(localPlayer))
    }

    /** Closes the channel and the session; idempotent. */
    fun close() {
        channel.close()
        if (phase != DuelSessionPhase.CLOSED) phase = DuelSessionPhase.CLOSED
    }

    // ----------------------------------------------------------------
    // Inbound handlers (phase gates).
    // ----------------------------------------------------------------

    private fun onHello(message: DuelMessage.Hello) {
        if (phase != DuelSessionPhase.NEGOTIATING) return // stale or duplicated
        if (message.protocolVersion != DUEL_PROTOCOL_VERSION) {
            // Incompatible version: rejected, never START (issue #31 AC-2).
            send(DuelMessage.Reject("protocol-version-mismatch"))
            close()
            return
        }
        send(DuelMessage.Accept(message.protocolVersion))
        phase = DuelSessionPhase.PROPOSING
    }

    private fun onAccept(message: DuelMessage.Accept) {
        if (phase != DuelSessionPhase.NEGOTIATING) return
        if (message.protocolVersion != DUEL_PROTOCOL_VERSION) {
            send(DuelMessage.Reject("protocol-version-mismatch"))
            close()
            return
        }
        phase = DuelSessionPhase.PROPOSING
    }

    private fun onReject(message: DuelMessage.Reject) {
        if (phase == DuelSessionPhase.PLAYING || phase == DuelSessionPhase.CLOSED) return
        lastError = DuelMessageException("negotiation rejected: ${message.reason}")
        close()
    }

    private fun onOffer(message: DuelMessage.Offer) {
        when (phase) {
            DuelSessionPhase.NEGOTIATING, DuelSessionPhase.CLOSED -> return // out of order
            DuelSessionPhase.PLAYING, DuelSessionPhase.CLOSING -> {
                send(DuelMessage.Reject("unexpected-offer"))
                close()
                return
            }
            DuelSessionPhase.PROPOSING, DuelSessionPhase.READY -> Unit
        }
        if (message.fingerprint != spec.fingerprint) {
            // Content difference: rejected before any READY (issue #31 AC-2).
            send(DuelMessage.Reject("fingerprint-mismatch"))
            close()
            return
        }
        if (message.roundId != spec.roundId) {
            // Same content, new proposal: both readies are cleared and
            // the room waits for the new round's READY (docs/DUELS.md:
            // «Changing the proposal clears both readies»).
            selfReady = false
            peerReady = false
            pendingFinish = false
            phase = DuelSessionPhase.PROPOSING
            return
        }
        // Accepted proposal: confirm readiness.
        selfReady = true
        phase = DuelSessionPhase.READY
        send(DuelMessage.Ready(spec.roundId))
    }

    private fun onReady(message: DuelMessage.Ready) {
        if (phase == DuelSessionPhase.CLOSED || phase == DuelSessionPhase.NEGOTIATING) return
        if (message.roundId != spec.roundId) return // foreign round
        peerReady = true
        if (!selfReady) {
            if (phase == DuelSessionPhase.PROPOSING) {
                selfReady = true
                phase = DuelSessionPhase.READY
                send(DuelMessage.Ready(spec.roundId))
            } else {
                return
            }
        }
        // Only the proposer launches the single start.
        if (offeredLocally && phase == DuelSessionPhase.READY && selfReady && peerReady) {
            phase = DuelSessionPhase.PLAYING
            send(DuelMessage.Start(spec.roundId))
        }
    }

    private fun onStart(message: DuelMessage.Start) {
        if (phase != DuelSessionPhase.READY) return
        if (message.roundId != spec.roundId) return // foreign round
        phase = DuelSessionPhase.PLAYING
    }

    private fun onMove(message: DuelMessage.Move) {
        if (phase != DuelSessionPhase.PLAYING) return
        if (message.player != peerPlayer) return // identity bound to the channel
        val origin = checkNotNull(mirror.channelOf(peerPlayer)) { "peer channel must be admitted" }
        val event = MoveEvent(
            player = message.player,
            roundId = message.roundId,
            sequence = message.sequence,
            slot = message.slot,
            row = message.row,
            column = message.column,
        )
        // All domain validation stays in the mirror (round isolation,
        // field ranges, ordering, engine decision).
        when (mirror.apply(origin, event)) {
            MoveClassification.ACCEPTED, MoveClassification.REPEATED ->
                // Confirm the largest applied prefix (duplicates ack without reapplying).
                send(DuelMessage.Ack(message.player, message.roundId, mirror.ack(message.player)))

            MoveClassification.SEQUENCE_SLOT, MoveClassification.CONFLICT, MoveClassification.ILLEGAL ->
                Unit // the pending prefix is requested through RESUME (T35); conflicts pause
        }
        resolveDeferredFinish()
    }

    private fun onAck(message: DuelMessage.Ack) {
        if (phase != DuelSessionPhase.PLAYING) return
        // An ACK confirms the prefix of the mover it names; the peer
        // only ever confirms our own moves, so the named player must
        // be the local seat (docs/DUELS.md: «Confirm the largest
        // applied prefix per player»). Acks about the peer's stream
        // are foreign and never touch our state.
        if (message.player != localPlayer) return
        if (message.roundId != spec.roundId) return
        if (message.prefix < 0) return
        peerAcks[message.player] = maxOf(peerAcks[message.player] ?: 0L, message.prefix)
    }

    private fun onFinish(message: DuelMessage.Finish) {
        if (phase != DuelSessionPhase.PLAYING) return
        if (message.roundId != spec.roundId) return
        if (resultEmitted || forfeitBy != null) return // already resolved
        checkNotNull(mirror.channelOf(peerPlayer)) { "peer channel must be admitted" }
        if (mirror.pendingPrefix(peerPlayer) != null) {
            // FINISH before the last MOVE: the result stays pending,
            // never confirmed by silence (issue #31 AC-4).
            pendingFinish = true
            return
        }
        if (mirror.state(peerPlayer).endReason != EndReason.VICTORY) {
            // The sender claims the end but the mirrored board is not
            // verified finished: keep pending instead of adjudicating.
            pendingFinish = true
            return
        }
        pendingFinish = false
        emitResult()
    }

    private fun onResult(message: DuelMessage.Result) {
        if (phase != DuelSessionPhase.PLAYING) return
        if (message.roundId != spec.roundId) return
        // Compare the canonical result before presenting it as confirmed
        // (docs/DUELS.md «Protocol v1»).
        val report = DuelReport(
            a = mirror.outcome(DuelPlayer.A),
            b = mirror.outcome(DuelPlayer.B),
            abandonment = message.abandoned?.let { Abandonment(by = it, confirmed = true) },
        )
        val local = resolveDuel(report)
        val matches = local.outcome == message.outcome &&
            local.reason == message.reason &&
            local.winner == message.winner &&
            message.pointsA == mirror.outcome(DuelPlayer.A).points &&
            message.pointsB == mirror.outcome(DuelPlayer.B).points &&
            message.historyA == historyFingerprint(DuelPlayer.A) &&
            message.historyB == historyFingerprint(DuelPlayer.B)
        if (matches) {
            send(DuelMessage.ResultAck(spec.roundId, confirmed = true))
            confirmedResult = local
            phase = DuelSessionPhase.CLOSING
        } else {
            // Mismatched canonical result: never presented as confirmed.
            send(DuelMessage.ResultAck(spec.roundId, confirmed = false))
            lastError = DuelMessageException("canonical result mismatch")
        }
    }

    private fun onResultAck(message: DuelMessage.ResultAck) {
        if (phase != DuelSessionPhase.PLAYING) return
        if (message.roundId != spec.roundId) return
        if (!message.confirmed) {
            // The peer rejected the comparison: stays unconfirmed.
            lastError = DuelMessageException("result not confirmed by the peer")
            return
        }
        confirmedResult = emittedResult
            ?: resolveDuel(
                DuelReport(
                    a = mirror.outcome(DuelPlayer.A),
                    b = mirror.outcome(DuelPlayer.B),
                    abandonment = forfeitBy?.let { Abandonment(by = it, confirmed = true) },
                ),
            )
        phase = DuelSessionPhase.CLOSING
    }

    private fun onForfeit(message: DuelMessage.Forfeit) {
        if (phase != DuelSessionPhase.PLAYING) return
        if (message.player != peerPlayer) return
        if (resultEmitted) return
        // Express surrender: the receipt is confirmed through the
        // RESULT/RESULT_ACK exchange (docs/DUELS.md).
        forfeitBy = peerPlayer
        emitResult()
    }

    private fun onLeave() {
        // «Close the room outside the game»: only before/after play.
        if (phase == DuelSessionPhase.PLAYING || phase == DuelSessionPhase.CLOSING) return
        close()
    }

    // ----------------------------------------------------------------
    // Close flow.
    // ----------------------------------------------------------------

    /** Emits the canonical RESULT of the current mirrored state. */
    private fun emitResult() {
        val report = DuelReport(
            a = mirror.outcome(DuelPlayer.A),
            b = mirror.outcome(DuelPlayer.B),
            abandonment = forfeitBy?.let { Abandonment(by = it, confirmed = true) },
        )
        val result = resolveDuel(report)
        emittedResult = result
        resultEmitted = true
        send(
            DuelMessage.Result(
                roundId = spec.roundId,
                outcome = result.outcome,
                reason = result.reason,
                winner = result.winner,
                abandoned = forfeitBy,
                pointsA = mirror.outcome(DuelPlayer.A).points,
                pointsB = mirror.outcome(DuelPlayer.B).points,
                historyA = historyFingerprint(DuelPlayer.A),
                historyB = historyFingerprint(DuelPlayer.B),
            ),
        )
    }

    /** Re-checks a deferred FINISH after every applied move (AC-4). */
    private fun resolveDeferredFinish() {
        if (!pendingFinish || resultEmitted) return
        if (mirror.pendingPrefix(peerPlayer) != null) return
        if (mirror.state(peerPlayer).endReason != EndReason.VICTORY) return
        pendingFinish = false
        emitResult()
    }

    /** SHA-256 of the canonical history text of [player] (docs/DUELS.md close). */
    private fun historyFingerprint(player: DuelPlayer): String {
        val text = mirror.log(player).batches().flatten().joinToString("") { event ->
            "${event.player}:${event.roundId}:${event.sequence}:${event.slot}:${event.row}:${event.column}\n"
        }
        return duelSha256Hex(text)
    }

    /**
     * Frames one message (four-byte big-endian length prefix plus
     * UTF-8 JSON) and writes it into the single bounded write queue of
     * the channel (docs/DUELS.md «Protocol v1»); the peer reassembles
     * it with its own [DuelFrameCodec].
     */
    private fun send(message: DuelMessage) {
        channel.write(DuelFrameCodec.encode(DuelMessageCodec.encode(message)))
    }

    private fun fail(error: Exception) {
        lastError = error
        close()
    }
}