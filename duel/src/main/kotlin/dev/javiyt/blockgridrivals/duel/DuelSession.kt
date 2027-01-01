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
 * Recovery (T35, docs/tasks/T35.md): when a [DuelClock] and
 * [DuelRecoveryLimits] are injected, [tick] detects the silence of the
 * link (docs/DUELS.md: 3 s heartbeat, 10 s silence, 30 s recovery
 * window). On silence the room enters [DuelSessionPhase.LINK_PAUSED]
 * and every input is suspended; the link recovers through the
 * [DuelMessage.Ping]/[DuelMessage.Pong] heartbeat and the
 * [DuelMessage.Resume] exchange (resend of the missing prefixes and
 * the mirror's dedup: a resent MOVE is REPEATED, never rescored). If
 * the window expires, [interruption] records the interrupted result
 * (no winner, retry offered) and the session closes; a forfeit cut
 * before its confirmation resolves as an unconfirmed abandonment,
 * never as a local victory.
 *
 * Pure and deterministic: no I/O, no real clock, no sockets; time
 * enters only through the injected [DuelClock], so tests drive the
 * recovery with a fake clock. The in-memory channel of
 * [InMemoryDuelChannel] is the reference implementation and the real
 * transport (T33+) implements [DuelChannel].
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

    /**
     * The link went silent (T35): inputs are suspended, the heartbeat
     * keeps probing and the recovery window counts down; a successful
     * RESUME returns to [PLAYING], an expired window interrupts.
     */
    LINK_PAUSED,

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
 * @param clock the monotonic time source of the T35 recovery layer;
 *   `null` disables heartbeats, silence detection and the recovery
 *   window (the pre-T35 behaviour), keeping [tick] a no-op.
 * @param limits the 3 s / 10 s / 30 s recovery timing of docs/DUELS.md
 *   (only consulted when [clock] is non-null).
 */
class DuelSession(
    val spec: ChallengeSpec,
    val localPlayer: DuelPlayer,
    private val channel: DuelChannel,
    private val clock: DuelClock? = null,
    val limits: DuelRecoveryLimits = DuelRecoveryLimits(),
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

    /**
     * The interrupted result recorded when the T35 recovery window
     * expired without recovering the link: no winner, retry offered;
     * `null` while the room runs or when it closed by another path.
     */
    var interruption: DuelResult? = null
        private set

    private var selfReady = false
    private var peerReady = false
    private var offeredLocally = false
    private var forfeitBy: DuelPlayer? = null
    private var emittedResult: DuelResult? = null
    private val peerAcks = mutableMapOf<DuelPlayer, Long>()

    // T35 recovery state (only live when [clock] is non-null).
    private var lastInboundMillis = 0L
    private var lastOutboundMillis = 0L
    private var pausedSinceMillis = 0L
    private var resumeSent = false
    private var resumeReplySent = false
    private val resentThrough = mutableMapOf<DuelPlayer, Long>()

    init {
        // Identity bound to the admitted channel (docs/DUELS.md): the
        // local seat plays through its own channel, the rival's remote
        // events through the peer channel; neither can be replaced.
        mirror.admit(localPlayer, ChannelId("local-${spec.roundId}"))
        mirror.admit(peerPlayer, ChannelId("peer-${spec.roundId}"))
        if (clock != null) {
            lastInboundMillis = clock.nowMillis()
            lastOutboundMillis = lastInboundMillis
        }
    }

    /** The room mirror: boards, outcomes, logs and the pending prefix. */
    fun mirror(): DuelMirror = mirror

    /** The largest prefix of [player] the peer confirmed ([DuelMessage.Ack]). */
    fun peerAck(player: DuelPlayer): Long = peerAcks[player] ?: 0L

    // ----------------------------------------------------------------
    // T35 recovery drive: heartbeat, silence detection, RESUME.
    // ----------------------------------------------------------------

    /**
     * Advances the T35 recovery state machine by one non-blocking step
     * (docs/tasks/T35.md decision D1): the owner (the room ViewModel)
     * calls it from its own ticker. With no injected [clock] this is a
     * no-op.
     *
     * In [DuelSessionPhase.PLAYING]: after [DuelRecoveryLimits.silenceMillis]
     * without any traffic the room pauses ([DuelSessionPhase.LINK_PAUSED]);
     * otherwise, after [DuelRecoveryLimits.heartbeatMillis] of idle time,
     * a PING probes the link (the peer answers PONG).
     *
     * In [DuelSessionPhase.LINK_PAUSED]: the heartbeat keeps probing and
     * a successful RESUME returns to PLAYING; after
     * [DuelRecoveryLimits.recoveryMillis] the recovery window expires
     * and the round is interrupted (see [interruption]).
     */
    fun tick() {
        val now = clock?.nowMillis() ?: return
        when (phase) {
            DuelSessionPhase.PLAYING ->
                if (now - lastInboundMillis >= limits.silenceMillis) {
                    enterLinkPaused(now)
                } else if (now - maxOf(lastInboundMillis, lastOutboundMillis) >= limits.heartbeatMillis) {
                    sendPingSafely()
                }

            DuelSessionPhase.LINK_PAUSED ->
                if (now - pausedSinceMillis >= limits.recoveryMillis) {
                    expireRecovery()
                } else if (now - maxOf(lastInboundMillis, lastOutboundMillis) >= limits.heartbeatMillis) {
                    sendPingSafely()
                }

            else -> Unit // negotiation and close flows never recover
        }
    }

    /**
     * Suspends the inputs for an explicit pause (the app lifecycle of
     * docs/tasks/T35.md decision D7: the room goes to background while
     * the round runs). No-op outside [DuelSessionPhase.PLAYING]; the
     * recovery proceeds through [resumeLink] or the peer's traffic.
     */
    fun pauseForBackground() {
        if (phase != DuelSessionPhase.PLAYING) return
        enterLinkPaused(clock?.nowMillis() ?: 0L)
    }

    /**
     * Requests the recovery of a paused room (the app comes back to the
     * foreground, or the transport reports the link back): sends one
     * RESUME per pause episode; the peer replies with its own RESUME
     * carrying its acks, and the missing prefixes are resent.
     */
    fun resumeLink() {
        if (phase != DuelSessionPhase.LINK_PAUSED) return
        if (!resumeSent) {
            resumeSent = true
            sendResumeSafely()
        }
    }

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
        if (clock != null) {
            lastInboundMillis = clock.nowMillis()
            // Any traffic during a pause proves the link is back: ask
            // for the resync exactly once per episode (the peer's reply
            // carries its acks).
            if (phase == DuelSessionPhase.LINK_PAUSED && !resumeSent && message !is DuelMessage.Resume) {
                resumeSent = true
                sendResumeSafely()
            }
        }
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
            is DuelMessage.Ping -> onPing()
            is DuelMessage.Pong -> Unit // the inbound timestamp already refreshed
            is DuelMessage.Resume -> onResume(message)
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

    /**
     * Express surrender of the local player (docs/DUELS.md). The local
     * seat remembers its own surrender so the RESULT/RESULT_ACK exchange
     * can be confirmed; if the confirmation never arrives (the link is
     * cut first) the room resolves as an unconfirmed abandonment,
     * never as a local victory (issue #35 AC-3).
     */
    fun sendForfeit() {
        require(phase == DuelSessionPhase.PLAYING) { "FORFEIT needs a running round, phase is $phase" }
        forfeitBy = localPlayer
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
            DuelSessionPhase.PLAYING, DuelSessionPhase.LINK_PAUSED, DuelSessionPhase.CLOSING -> {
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

            MoveClassification.SEQUENCE_SLOT ->
                Unit // the pending prefix is requested through the T35 RESUME resend

            MoveClassification.CONFLICT -> {
                // Two different actions with the same number: the
                // histories diverge. Freeze and cancel without
                // adjudicating (issue #35 AC-4): no RESULT is emitted.
                lastError = DuelMessageException("move conflict: the histories diverge")
                close()
            }

            MoveClassification.ILLEGAL -> Unit // rejected without touching the state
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
        // A surrender also lands during a pause (T35): the receipt is
        // still confirmed through RESULT/RESULT_ACK, and if that
        // confirmation never arrives the expiry path resolves it as an
        // unconfirmed abandonment (issue #35 AC-3).
        if (phase != DuelSessionPhase.PLAYING && phase != DuelSessionPhase.LINK_PAUSED) return
        if (message.player != peerPlayer) return
        if (resultEmitted) return // a duplicated FORFEIT yields a single result
        // Express surrender: the receipt is confirmed through the
        // RESULT/RESULT_ACK exchange (docs/DUELS.md).
        forfeitBy = peerPlayer
        emitResult()
    }

    private fun onPing() {
        // The heartbeat of docs/DUELS.md: answer while the room is
        // running or paused; the inbound timestamp already refreshed.
        if (phase != DuelSessionPhase.PLAYING && phase != DuelSessionPhase.LINK_PAUSED) return
        sendPongSafely()
    }

    private fun onResume(message: DuelMessage.Resume) {
        if (phase != DuelSessionPhase.PLAYING && phase != DuelSessionPhase.LINK_PAUSED) return
        if (message.roundId != spec.roundId) return // foreign round
        if (mirror.isPaused(localPlayer) || mirror.isPaused(peerPlayer)) {
            // The exchanged prefixes revealed divergent histories: freeze
            // and cancel without adjudicating (issue #35 AC-4).
            lastError = DuelMessageException("resume discrepancy: the histories diverge")
            close()
            return
        }
        resendMissing(message)
        if (phase == DuelSessionPhase.LINK_PAUSED) {
            phase = DuelSessionPhase.PLAYING
            pausedSinceMillis = 0L
            if (clock != null) {
                val now = clock.nowMillis()
                lastInboundMillis = now
                lastOutboundMillis = now
            }
        }
        // One reply per episode: it carries our acks so the recovering
        // side can decide its own resends. The one-shot budget keeps the
        // exchange bounded (no ping-pong while moves are in flight).
        if (!resumeReplySent) {
            resumeReplySent = true
            sendResumeSafely()
        }
    }

    private fun onLeave() {
        // «Close the room outside the game»: only before/after play.
        if (phase == DuelSessionPhase.PLAYING || phase == DuelSessionPhase.CLOSING) return
        close()
    }

    // ----------------------------------------------------------------
    // Close flow.
    // ----------------------------------------------------------------

    /** Moves the room into [DuelSessionPhase.LINK_PAUSED] and resets the episode. */
    private fun enterLinkPaused(now: Long) {
        phase = DuelSessionPhase.LINK_PAUSED
        pausedSinceMillis = now
        resumeSent = false
        resumeReplySent = false
        resentThrough.clear()
        lastOutboundMillis = now
    }

    /**
     * The recovery window expired: record the interrupted result and
     * close. A forfeit cut before its confirmation resolves as an
     * unconfirmed abandonment (no winner); otherwise the round was
     * interrupted (issue #35 AC-2/AC-3). No RESULT is emitted on the
     * wire: the outcome is local, and the peer decides its own.
     */
    private fun expireRecovery() {
        val report = DuelReport(
            a = mirror.outcome(DuelPlayer.A),
            b = mirror.outcome(DuelPlayer.B),
            abandonment = forfeitBy?.let { Abandonment(by = it, confirmed = false) },
            interrupted = forfeitBy == null,
        )
        interruption = resolveDuel(report)
        close()
    }

    /**
     * Resends the moves of each player the peer has not confirmed yet
     * (the RESUME carries the peer's acks). The resend high-water
     * ([resentThrough]) bounds the work: a repeated RESUME never
     * resends the same prefix twice, and the mirror classifies any
     * duplicate delivery as REPEATED (never rescored).
     */
    private fun resendMissing(message: DuelMessage.Resume) {
        for (player in listOf(DuelPlayer.A, DuelPlayer.B)) {
            val reported = if (player == DuelPlayer.A) message.lastAckA else message.lastAckB
            val applied = mirror.ack(player)
            val from = maxOf(reported, resentThrough[player] ?: 0L) + 1L
            if (applied < from) continue
            val missing = mirror.log(player).batches().flatten().filter { it.sequence in from..applied }
            for (event in missing) {
                send(
                    DuelMessage.Move(
                        player = event.player,
                        roundId = event.roundId,
                        sequence = event.sequence,
                        slot = event.slot,
                        row = event.row,
                        column = event.column,
                    ),
                )
            }
            resentThrough[player] = applied
        }
    }

    /** Sends a RESUME without letting a dead channel interrupt the tick. */
    private fun sendResumeSafely() {
        try {
            send(
                DuelMessage.Resume(
                    roundId = spec.roundId,
                    lastAckA = mirror.ack(DuelPlayer.A),
                    lastAckB = mirror.ack(DuelPlayer.B),
                ),
            )
        } catch (_: Exception) {
            // The channel is already failing; the recovery window decides
            // the outcome (pump records the error separately).
        }
    }

    /** Sends the heartbeat PING without letting a dead channel interrupt the tick. */
    private fun sendPingSafely() {
        try {
            send(DuelMessage.Ping)
        } catch (_: Exception) {
            // The channel is already failing; the recovery window decides
            // the outcome (pump records the error separately).
        }
    }

    /** Answers a PING with a PONG on a live channel. */
    private fun sendPongSafely() {
        try {
            send(DuelMessage.Pong)
        } catch (_: Exception) {
            // Same as the PING: the recovery window decides.
        }
    }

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
        if (clock != null) {
            lastOutboundMillis = clock.nowMillis()
        }
    }

    private fun fail(error: Exception) {
        lastError = error
        close()
    }
}