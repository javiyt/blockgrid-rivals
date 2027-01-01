package dev.javiyt.blockgridrivals.duel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T35.md (issue #35): «Recover the
 * connection without losing or repeating moves».
 *
 * Two [DuelSession] endpoints recover the link with the T35 layer:
 *
 * - **AC-1**: a cut after a MOVE and before its ACK, recovered inside
 *   the 30 s window (the test drops 15 s), preserves the points exactly
 *   — the resent MOVE is applied once and a duplicated delivery is
 *   classified REPEATED (never rescored).
 * - **AC-2**: the recovery window expiring interrupts the round —
 *   [DuelResult] INTERRUPTED, no winner, retry offered, the seat is
 *   never replaced and foreign messages never touch the state.
 * - **AC-3**: a duplicated FORFEIT yields a single result, and a
 *   forfeit cut before its confirmation resolves as an unconfirmed
 *   abandonment — never as a local victory.
 * - **AC-4**: two different actions with the same sequence freeze the
 *   room without adjudicating (no RESULT emitted or confirmed).
 * - **AC-5**: the 3 s / 10 s / 30 s limits of docs/DUELS.md are the
 *   defaults, ordered, and fully configurable through
 *   [DuelRecoveryLimits]; the fake clock drives every transition
 *   (no sleeps anywhere).
 *
 * The time source is [FakeClock] (decision D1: `:duel` never reads a
 * real clock) and the link is [DropChannel], a test double that can
 * drop writes while « disconnected » and deliver them again on
 * « reconnect ».
 */
class DuelRecoveryTest {

    private val campaign = realCampaign()
    private val l01 = realLevel(campaign, "L01")
    private val spec = ChallengeSpec.of(campaign, l01, "round-t35-l01")

    // ----------------------------------------------------------------
    // AC-1: points preserved across a drop and a recovery.
    // ----------------------------------------------------------------

    @Test
    fun `a drop after a move and a recovery inside the window preserves the points`() {
        val clock = FakeClock()
        val pair = DropPair()
        val a = DuelSession(spec, DuelPlayer.A, pair.a, clock, DuelRecoveryLimits())
        val b = DuelSession(spec, DuelPlayer.B, pair.b, clock, DuelRecoveryLimits())
        negotiateToPlaying(a, b)

        // The link drops; A's MOVE never reaches B (the cut happens
        // after applying the MOVE and before the ACK).
        pair.linked = false
        val moveA = a.playLocal(slot = 0, row = 0, column = 6) // pair at G1: 14 points
        assertNotNull(moveA)
        assertEquals(1L, moveA!!.sequence)
        assertEquals(1L, a.mirror().ack(DuelPlayer.A))
        assertEquals(0L, b.mirror().ack(DuelPlayer.A)) // the MOVE was lost

        // Silence: at 10 s both rooms pause (inputs suspended).
        clock.advance(10_000)
        a.tick()
        b.tick()
        assertEquals(DuelSessionPhase.LINK_PAUSED, a.phase)
        assertEquals(DuelSessionPhase.LINK_PAUSED, b.phase)
        assertThrows(IllegalArgumentException::class.java) { a.playLocal(slot = 1, row = 0, column = 6) }

        // At 15 s the window has NOT expired (pause started at 10 s,
        // the recovery window is 30 s): still paused, no interruption.
        clock.advance(5_000)
        a.tick()
        b.tick()
        assertEquals(DuelSessionPhase.LINK_PAUSED, a.phase)
        assertEquals(DuelSessionPhase.LINK_PAUSED, b.phase)
        assertNull(a.interruption)
        assertNull(b.interruption)

        // The link recovers at 15 s: both sides request the resync.
        pair.linked = true
        a.resumeLink()
        b.resumeLink()
        repeat(4) {
            a.pump()
            b.pump()
        }

        // Both rooms are running again with the SAME points: the
        // resent MOVE was applied exactly once on B (14), no double
        // score, and the acks converged.
        assertEquals(DuelSessionPhase.PLAYING, a.phase)
        assertEquals(DuelSessionPhase.PLAYING, b.phase)
        assertEquals(14L, a.mirror().outcome(DuelPlayer.A).points)
        assertEquals(14L, b.mirror().outcome(DuelPlayer.A).points)
        assertEquals(1L, a.mirror().ack(DuelPlayer.A))
        assertEquals(1L, b.mirror().ack(DuelPlayer.A))
        assertEquals(1L, a.peerAck(DuelPlayer.A))

        // B plays its square (16 points) after the recovery; the move
        // flows normally and both mirrors agree.
        val moveB = b.playLocal(slot = 1, row = 0, column = 6)
        assertNotNull(moveB)
        repeat(3) {
            a.pump()
            b.pump()
        }
        assertEquals(16L, a.mirror().outcome(DuelPlayer.B).points)
        assertEquals(16L, b.mirror().outcome(DuelPlayer.B).points)
        assertEquals(1L, b.peerAck(DuelPlayer.B))

        // A duplicated delivery of the already-applied MOVE is
        // REPEATED: the prefix and the points never move (AC-1: never
        // repeated, never rescored).
        pair.a.write(
            rawFrame(
                DuelMessage.Move(
                    player = DuelPlayer.A,
                    roundId = spec.roundId,
                    sequence = moveA.sequence,
                    slot = moveA.slot,
                    row = moveA.row,
                    column = moveA.column,
                ),
            ),
        )
        b.pump()
        assertEquals(1L, b.mirror().ack(DuelPlayer.A))
        assertEquals(14L, b.mirror().outcome(DuelPlayer.A).points)
        assertEquals(
            a.mirror().log(DuelPlayer.A).batches(),
            b.mirror().log(DuelPlayer.A).batches(),
        )
        assertEquals(
            a.mirror().log(DuelPlayer.B).batches(),
            b.mirror().log(DuelPlayer.B).batches(),
        )
        assertNull("no interruption: the recovery succeeded", a.interruption)
        assertNull("no interruption: the recovery succeeded", b.interruption)
        assertNull(a.confirmedResult)
        assertNull(b.confirmedResult)
    }

    // ----------------------------------------------------------------
    // AC-2: the recovery window expiry interrupts with no winner.
    // ----------------------------------------------------------------

    @Test
    fun `the recovery window expiry interrupts the round with no winner`() {
        val clock = FakeClock()
        val pair = DropPair()
        val a = DuelSession(spec, DuelPlayer.A, pair.a, clock, DuelRecoveryLimits())
        val b = DuelSession(spec, DuelPlayer.B, pair.b, clock, DuelRecoveryLimits())
        negotiateToPlaying(a, b)

        // A MOVE claiming the local identity (B into B's inbox) never
        // touches the state: the identity is bound to the channel.
        pair.a.write(rawFrame(DuelMessage.Move(DuelPlayer.B, spec.roundId, 1L, 0, 0, 6)))
        b.pump()
        assertEquals(0L, b.mirror().ack(DuelPlayer.A))

        // The cut: A's MOVE is lost, then the silence pauses both.
        pair.linked = false
        a.playLocal(slot = 0, row = 0, column = 6)
        clock.advance(10_000)
        a.tick()
        b.tick()
        assertEquals(DuelSessionPhase.LINK_PAUSED, a.phase)
        assertEquals(DuelSessionPhase.LINK_PAUSED, b.phase)

        // A third party knocks while the room is paused: the HELLO is
        // ignored (the negotiation gate is closed) and never replaces
        // the seat.
        pair.a.deliver(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)))
        a.pump()
        assertEquals(DuelSessionPhase.LINK_PAUSED, a.phase)

        // At 41 s (pause at 10 s + the 30 s window) the recovery
        // expires: both rooms close with the interrupted result — no
        // winner, retry offered, nothing confirmed.
        clock.advance(31_000)
        a.tick()
        b.tick()
        val interrupted = DuelResult(DuelOutcome.NO_VICTORY, DuelReason.INTERRUPTED, winner = null, offerRetry = true)
        assertEquals(DuelSessionPhase.CLOSED, a.phase)
        assertEquals(DuelSessionPhase.CLOSED, b.phase)
        assertEquals(interrupted, a.interruption)
        assertEquals(interrupted, b.interruption)
        assertNull(a.confirmedResult)
        assertNull(b.confirmedResult)
        assertFalse(a.resultEmitted)
        assertFalse(b.resultEmitted)

        // The seat is never replaced: admitting a new channel for an
        // already-bound player is refused.
        assertThrows(IllegalStateException::class.java) {
            a.mirror().admit(DuelPlayer.B, ChannelId("new-visitor"))
        }
    }

    // ----------------------------------------------------------------
    // AC-3: surrender semantics.
    // ----------------------------------------------------------------

    @Test
    fun `a duplicated forfeit yields exactly one result and it is confirmed`() {
        val clock = FakeClock()
        val pair = DropPair()
        val a = DuelSession(spec, DuelPlayer.A, pair.a, clock, DuelRecoveryLimits())
        val b = DuelSession(spec, DuelPlayer.B, pair.b, clock, DuelRecoveryLimits())
        negotiateToPlaying(a, b)

        // B surrenders; A receives it and emits its single RESULT.
        b.sendForfeit()
        a.pump()
        assertTrue(a.resultEmitted)

        // A duplicated FORFEIT changes nothing: the receipt guard
        // emits exactly one result (peek the inbox without consuming).
        pair.b.write(rawFrame(DuelMessage.Forfeit(DuelPlayer.B)))
        a.pump()
        val results = pair.b.buffered().count { it is DuelMessage.Result }
        assertEquals("exactly one RESULT may reach the peer", 1, results)

        // The comparison confirms the abandonment on both screens.
        b.pump()
        a.pump()
        val confirmed = DuelResult(
            outcome = DuelOutcome.VICTORY,
            reason = DuelReason.ABANDONMENT_CONFIRMED,
            winner = DuelPlayer.A,
            offerRetry = false,
        )
        assertEquals(confirmed, a.confirmedResult)
        assertEquals(confirmed, b.confirmedResult)
        assertEquals(DuelSessionPhase.CLOSING, a.phase)
        assertEquals(DuelSessionPhase.CLOSING, b.phase)
    }

    @Test
    fun `a forfeit cut before its confirmation grants no local victory`() {
        val clock = FakeClock()
        val pair = DropPair()
        val a = DuelSession(spec, DuelPlayer.A, pair.a, clock, DuelRecoveryLimits())
        val b = DuelSession(spec, DuelPlayer.B, pair.b, clock, DuelRecoveryLimits())
        negotiateToPlaying(a, b)

        // B surrenders and A receives it (RESULT emitted, pending the
        // peer's confirmation); the link cuts BEFORE the RESULT_ACK.
        b.sendForfeit()
        a.pump()
        assertTrue(a.resultEmitted)
        assertNull(a.confirmedResult)
        pair.linked = false

        // Both rooms go silent, pause and expire: the abandonment was
        // never confirmed, so neither side may adjudicate a winner.
        clock.advance(10_000)
        a.tick()
        b.tick()
        clock.advance(31_000)
        a.tick()
        b.tick()
        val unconfirmed = DuelResult(
            outcome = DuelOutcome.NO_VICTORY,
            DuelReason.UNCONFIRMED_ABANDONMENT,
            winner = null,
            offerRetry = true,
        )
        assertEquals(unconfirmed, a.interruption)
        assertEquals(unconfirmed, b.interruption)
        assertNull("an unconfirmed abandonment is never a victory", a.confirmedResult)
        assertNull("an unconfirmed abandonment is never a victory", b.confirmedResult)
        assertNull(a.interruption!!.winner)
        assertNull(b.interruption!!.winner)
        assertFalse(
            "the expiry must not turn into a confirmed abandonment",
            a.interruption!!.reason == DuelReason.ABANDONMENT_CONFIRMED,
        )
    }

    // ----------------------------------------------------------------
    // AC-4: discrepancy freeze.
    // ----------------------------------------------------------------

    @Test
    fun `two different actions with the same sequence freeze the room without adjudicating`() {
        val clock = FakeClock()
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val a = DuelSession(spec, DuelPlayer.A, chanA, clock, DuelRecoveryLimits())
        val b = DuelSession(spec, DuelPlayer.B, chanB, clock, DuelRecoveryLimits())
        negotiateToPlaying(a, b)

        // A plays its pair (sequence 1) and B applies it.
        a.playLocal(slot = 0, row = 0, column = 6)
        b.pump()
        assertEquals(1L, b.mirror().ack(DuelPlayer.A))

        // A modified peer replays sequence 1 with a DIFFERENT action:
        // the histories diverge — the room freezes, no RESULT is
        // emitted and nothing is adjudicated.
        chanA.write(rawFrame(DuelMessage.Move(DuelPlayer.A, spec.roundId, 1L, 1, 2, 2)))
        b.pump()
        assertEquals(DuelSessionPhase.CLOSED, b.phase)
        assertTrue("the freeze records the discrepancy", b.lastError is DuelMessageException)
        assertFalse(b.resultEmitted)
        assertNull(b.confirmedResult)

        // The frozen side cancels the channel: the other side observes
        // the end of the stream and never presents a confirmed result.
        a.pump()
        assertFalse(a.resultEmitted)
        assertNull(a.confirmedResult)
        assertNull(a.interruption)
    }

    // ----------------------------------------------------------------
    // AC-5: the configurable recovery clock.
    // ----------------------------------------------------------------

    @Test
    fun `the recovery limits are the docs defaults, ordered and configurable`() {
        val defaults = DuelRecoveryLimits()
        assertEquals(3_000L, defaults.heartbeatMillis)
        assertEquals(10_000L, defaults.silenceMillis)
        assertEquals(30_000L, defaults.recoveryMillis)
        assertEquals(defaults, DuelRecoveryLimits.DEFAULT)

        // The ordering heartbeat < silence < recovery is required.
        assertThrows(IllegalArgumentException::class.java) {
            DuelRecoveryLimits(heartbeatMillis = 0, silenceMillis = 10_000, recoveryMillis = 30_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DuelRecoveryLimits(heartbeatMillis = 10_000, silenceMillis = 10_000, recoveryMillis = 30_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DuelRecoveryLimits(heartbeatMillis = 3_000, silenceMillis = 2_000, recoveryMillis = 30_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DuelRecoveryLimits(heartbeatMillis = 3_000, silenceMillis = 10_000, recoveryMillis = 10_000)
        }

        // Custom limits drive the same transitions (1 s / 2 s / 5 s).
        val clock = FakeClock()
        val pair = DropPair()
        val limits = DuelRecoveryLimits(heartbeatMillis = 1_000, silenceMillis = 2_000, recoveryMillis = 5_000)
        val a = DuelSession(spec, DuelPlayer.A, pair.a, clock, limits)
        val b = DuelSession(spec, DuelPlayer.B, pair.b, clock, limits)
        negotiateToPlaying(a, b)

        clock.advance(1_000)
        a.tick()
        assertEquals(1, pair.b.buffered().count { it is DuelMessage.Ping }) // heartbeat probe

        pair.linked = false
        clock.advance(1_000)
        a.tick()
        assertEquals(DuelSessionPhase.LINK_PAUSED, a.phase) // silence at 2 s
        clock.advance(5_000)
        a.tick()
        assertEquals(DuelSessionPhase.CLOSED, a.phase) // window at pause+5 s
        assertEquals(DuelReason.INTERRUPTED, a.interruption!!.reason)
    }

    @Test
    fun `the heartbeat pings an idle link and the pong answers keep it alive`() {
        val clock = FakeClock()
        val pair = DropPair()
        val a = DuelSession(spec, DuelPlayer.A, pair.a, clock, DuelRecoveryLimits())
        val b = DuelSession(spec, DuelPlayer.B, pair.b, clock, DuelRecoveryLimits())
        negotiateToPlaying(a, b)

        // Just below the heartbeat: no probe yet.
        clock.advance(2_999)
        a.tick()
        assertEquals(0, pair.b.buffered().count { it is DuelMessage.Ping })

        // At 3 s of idle time the PING probes the link.
        clock.advance(1)
        a.tick()
        assertEquals(1, pair.b.buffered().count { it is DuelMessage.Ping })

        // The peer answers PONG; the received traffic refreshes both
        // silence clocks and the room stays running.
        b.pump()
        a.pump()
        assertEquals(DuelSessionPhase.PLAYING, a.phase)
        assertEquals(DuelSessionPhase.PLAYING, b.phase)
        assertEquals(0, pair.b.buffered().count { it is DuelMessage.Ping }) // the probe was consumed
        clock.advance(2_999)
        a.tick()
        assertEquals(0, pair.b.buffered().count { it is DuelMessage.Ping }) // refreshed: no probe yet

        // The PONG refreshed the clock: the next probe is at +3 s from
        // the last traffic, not from the room start.
        clock.advance(1)
        a.tick()
        assertEquals(1, pair.b.buffered().count { it is DuelMessage.Ping })
    }

    @Test
    fun `a background pause suspends the inputs and recovers through the resume exchange`() {
        val clock = FakeClock()
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val a = DuelSession(spec, DuelPlayer.A, chanA, clock, DuelRecoveryLimits())
        val b = DuelSession(spec, DuelPlayer.B, chanB, clock, DuelRecoveryLimits())
        negotiateToPlaying(a, b)

        // The explicit lifecycle pause (decision D7): inputs suspended.
        a.pauseForBackground()
        assertEquals(DuelSessionPhase.LINK_PAUSED, a.phase)
        assertThrows(IllegalArgumentException::class.java) { a.playLocal(slot = 0, row = 0, column = 6) }
        // Pausing twice is a no-op.
        a.pauseForBackground()
        assertEquals(DuelSessionPhase.LINK_PAUSED, a.phase)

        // The room comes back: the RESUME exchange restores PLAYING on
        // both sides (the peer replies with its own RESUME).
        a.resumeLink()
        repeat(3) {
            a.pump()
            b.pump()
        }
        assertEquals(DuelSessionPhase.PLAYING, a.phase)
        assertEquals(DuelSessionPhase.PLAYING, b.phase)
        assertNull(a.interruption)
        assertNull(b.interruption)
    }

    @Test
    fun `a session without a clock never recovers and keeps the pre-T35 behaviour`() {
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val a = DuelSession(spec, DuelPlayer.A, chanA) // no clock injected
        val b = DuelSession(spec, DuelPlayer.B, chanB)
        negotiateToPlaying(a, b)

        // tick() is a no-op without a clock: no pause, no interruption,
        // no heartbeat, no matter how much time passes.
        a.tick()
        b.tick()
        assertEquals(DuelSessionPhase.PLAYING, a.phase)
        assertEquals(DuelSessionPhase.PLAYING, b.phase)
        assertNull(a.interruption)
        val move = a.playLocal(slot = 0, row = 0, column = 6)
        assertNotNull(move)
        b.pump()
        a.pump()
        assertEquals(14L, b.mirror().outcome(DuelPlayer.A).points)
    }

    // ----------------------------------------------------------------
    // Helpers and test doubles.
    // ----------------------------------------------------------------

    /** Runs negotiation, proposal, readies and the single START. */
    private fun negotiateToPlaying(a: DuelSession, b: DuelSession) {
        b.sendHello()
        a.pump()
        b.pump()
        assertEquals(DuelSessionPhase.PROPOSING, a.phase)
        assertEquals(DuelSessionPhase.PROPOSING, b.phase)

        a.sendOffer()
        b.pump()
        a.pump()
        b.pump()

        assertEquals(DuelSessionPhase.PLAYING, a.phase)
        assertEquals(DuelSessionPhase.PLAYING, b.phase)
    }

    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))

    /** Deterministic monotonic time: no sleeps, no real clock (D1). */
    private class FakeClock : DuelClock {
        var now = 0L
            private set

        override fun nowMillis(): Long = now

        fun advance(millis: Long) {
            now += millis
        }
    }

    /**
     * A channel pair whose link can be cut: while « disconnected » the
     * writes are dropped (the frames never travel); on « reconnect »
     * they flow again. [deliver] injects a frame into one endpoint
     * regardless of the link state (third-party traffic).
     */
    private class DropPair {
        val a = DropChannel()
        val b = DropChannel()
        var linked = true

        init {
            a.peer = b
            b.peer = a
            a.link = this
            b.link = this
        }
    }

    private class DropChannel : DuelChannel {
        val inbox = ArrayDeque<ByteArray>()
        var peer: DropChannel? = null
        var link: DropPair? = null
        private var closed = false
        private var peerClosed = false

        /** Buffered messages not consumed by [read] (one write = one frame). */
        fun buffered(): List<DuelMessage> = inbox.map {
            // Each inbox entry is one complete frame: the four-byte
            // length prefix of [DuelFrameCodec] precedes the payload.
            DuelMessageCodec.decode(it.copyOfRange(DuelFrameCodec.LENGTH_PREFIX_BYTES, it.size))
        }

        /** Injects a raw frame into this endpoint's inbox, even dropped. */
        fun deliver(bytes: ByteArray) {
            inbox.addLast(bytes.copyOf())
        }

        override fun read(maxBytes: Int): ByteArray? {
            if (closed) return null
            if (inbox.isEmpty()) return if (peerClosed) null else ByteArray(0)
            val available = inbox.sumOf { it.size }
            val out = ByteArray(minOf(maxBytes, available))
            var filled = 0
            while (filled < out.size && inbox.isNotEmpty()) {
                val head = inbox.first()
                val take = minOf(head.size, out.size - filled)
                System.arraycopy(head, 0, out, filled, take)
                filled += take
                if (take == head.size) {
                    inbox.removeFirst()
                } else {
                    inbox[0] = head.copyOfRange(take, head.size)
                }
            }
            return out
        }

        override fun write(bytes: ByteArray) {
            require(bytes.isNotEmpty()) { "write of an empty payload is not a frame" }
            if (closed) throw DuelChannelClosedException("channel is closed; writes are canceled")
            val p = peer ?: throw DuelChannelClosedException("write without peer")
            if (p.closed) throw DuelChannelClosedException("peer channel is closed; writes are canceled")
            if (link?.linked != true) return // the cut: the frame never travels
            p.inbox.addLast(bytes.copyOf())
        }

        override fun close() {
            if (closed) return
            closed = true
            inbox.clear() // this endpoint's reader is canceled
            peer?.peerClosed = true // peer drains in-flight frames, then EOF
        }
    }
}