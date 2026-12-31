package dev.javiyt.blockgridrivals.duel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criterion 3 of docs/tasks/T31.md (issue #31): «Two
 * simulated clients reach the same L01 result. A FINISH before the
 * last MOVE is not confirmed.»
 *
 * Two [DuelSession] endpoints over the in-memory channel run the
 * complete v1 flow — negotiation (HELLO/ACCEPT), proposal (OFFER with
 * the [ChallengeSpec] fingerprint of the **real** L01 level), readies,
 * the single START, MOVE/ACK and the close (FINISH/RESULT/RESULT_ACK)
 * — on the acceptance route of docs/DUELS.md «Acceptance test with two
 * phones»: phone A drags the horizontal pair to G1 (14 points) and
 * phone B the square at G1 (16 points); both complete the line of one
 * gem-free goal and B wins (the pins are those of [DuelL01Test]).
 *
 * Both instances must converge on the **same** [DuelResult] with the
 * same player perspective (docs/DUELS.md: swapping who creates the room
 * never alters the winner; [resolveDuel] excludes any host role), and
 * a FINISH received while a sequence gap exists must leave the result
 * pending — never confirmed by silence.
 *
 * The channel fragments every write into small pieces, so the whole
 * flow also exercises byte-by-byte reassembly of the frames.
 */
class DuelSessionL01Test {

    private val campaign = realCampaign()
    private val l01 = realLevel(campaign, "L01")
    private val spec = ChallengeSpec.of(campaign, l01, "round-t31-l01")

    /** The expected outcome of the two-phones acceptance route. */
    private val expected = DuelResult(
        outcome = DuelOutcome.VICTORY,
        reason = DuelReason.HIGHER_SCORE,
        winner = DuelPlayer.B, // the square (16) beats the pair (14).
        offerRetry = false,
    )

    // ----------------------------------------------------------------
    // AC-3: the full v1 flow on the real L01.
    // ----------------------------------------------------------------

    @Test
    fun `two simulated clients reach the same L01 result through the full v1 flow`() {
        // The channel fragments every write into small pieces, so the
        // whole flow also exercises byte-by-byte reassembly of the
        // frames. The capacity leaves headroom for the Ack + RESULT
        // burst of the close flow under the fine fragmentation (the
        // bounded queue fails loudly on overflow, as designed).
        val (chanA, chanB) = InMemoryDuelChannel.createPair(capacity = 256, fragmentBytes = 16)
        val a = DuelSession(spec, DuelPlayer.A, chanA)
        val b = DuelSession(spec, DuelPlayer.B, chanB)

        negotiateToPlaying(a, b)
        assertEquals(DuelSessionPhase.PLAYING, a.phase)
        assertEquals(DuelSessionPhase.PLAYING, b.phase)

        // Phone A: the horizontal pair (slot 0) at G1 — 14 points, solved.
        val moveA = a.playLocal(slot = 0, row = 0, column = 6)
        assertNotNull("the pair at G1 must generate a MOVE", moveA)
        assertEquals(1L, moveA!!.sequence)

        // The rival mirror validates it and confirms the prefix (ACK).
        b.pump()
        a.pump()
        assertEquals(1L, a.peerAck(DuelPlayer.A))

        // Phone B: the square (slot 1) at G1 — 16 points, solved.
        val moveB = b.playLocal(slot = 1, row = 0, column = 6)
        assertNotNull("the square at G1 must generate a MOVE", moveB)
        assertEquals(1L, moveB!!.sequence)

        a.pump()
        b.pump()
        assertEquals(1L, b.peerAck(DuelPlayer.B))

        // Both boards are finished: each side verifies the mirrored
        // board, emits the canonical RESULT and confirms the peer's.
        a.sendFinish()
        b.sendFinish()
        repeat(4) {
            a.pump()
            b.pump()
        }

        // The same result on both screens, confirmed (docs/DUELS.md).
        assertEquals(expected, a.confirmedResult)
        assertEquals(expected, b.confirmedResult)
        assertEquals(a.confirmedResult, b.confirmedResult)
        assertTrue(a.resultEmitted)
        assertTrue(b.resultEmitted)
        assertEquals(DuelSessionPhase.CLOSING, a.phase)
        assertEquals(DuelSessionPhase.CLOSING, b.phase)

        // The engine-derived pins of the acceptance route (DuelL01Test):
        // pair 14, square 16, both solved, the square wins.
        assertEquals(14L, a.mirror().outcome(DuelPlayer.A).points)
        assertEquals(16L, a.mirror().outcome(DuelPlayer.B).points)
        assertTrue(a.mirror().outcome(DuelPlayer.A).solved)
        assertTrue(a.mirror().outcome(DuelPlayer.B).solved)
        assertEquals(14L, b.mirror().outcome(DuelPlayer.A).points)
        assertEquals(16L, b.mirror().outcome(DuelPlayer.B).points)

        // The histories agree: both mirrors logged the same events.
        assertEquals(
            a.mirror().log(DuelPlayer.A).batches(),
            b.mirror().log(DuelPlayer.A).batches(),
        )
        assertEquals(
            a.mirror().log(DuelPlayer.B).batches(),
            b.mirror().log(DuelPlayer.B).batches(),
        )
    }

    // ----------------------------------------------------------------
    // AC-3 (second half): FINISH before the last MOVE stays pending.
    // ----------------------------------------------------------------

    @Test
    fun `a finish before the last move is not confirmed until the gap fills`() {
        // Fine fragmentation with capacity headroom for the Ack +
        // RESULT burst (see the test above).
        val (chanA, chanB) = InMemoryDuelChannel.createPair(capacity = 256, fragmentBytes = 16)
        val a = DuelSession(spec, DuelPlayer.A, chanA)
        val b = DuelSession(spec, DuelPlayer.B, chanB)

        negotiateToPlaying(a, b)

        // A plays its winning move; the MOVE travels to B's queue.
        val moveA = a.playLocal(slot = 0, row = 0, column = 6)
        assertNotNull(moveA)

        // A future MOVE of B (sequence 2) arrives **before** its
        // sequence 1: the mirror parks it and reports the pending
        // prefix (the T30 ordering contract the gate relies on).
        chanB.write(
            rawFrame(
                DuelMessage.Move(
                    player = DuelPlayer.B,
                    roundId = spec.roundId,
                    sequence = 2L,
                    slot = 1,
                    row = 0,
                    column = 6,
                ),
            ),
        )
        a.pump()
        assertNotNull(
            "the gap must be reported by the mirror",
            a.mirror().pendingPrefix(DuelPlayer.B),
        )

        // B claims the end of its board while its first MOVE has not
        // reached A: the FINISH must stay **pending** — no RESULT, no
        // winner, never confirmed by silence (issue #31 AC-3).
        b.sendFinish()
        a.pump()
        assertTrue("the FINISH must stay pending while the gap exists", a.pendingFinish)
        assertFalse("no RESULT may be emitted while the gap exists", a.resultEmitted)
        assertNull("no result may be confirmed while the gap exists", a.confirmedResult)
        assertEquals(DuelSessionPhase.PLAYING, a.phase)

        // The missing MOVE finally arrives: the deferred FINISH
        // resolves and the canonical RESULT is emitted.
        val moveB = b.playLocal(slot = 1, row = 0, column = 6)
        assertNotNull("the square at G1 must generate a MOVE", moveB)
        a.pump()
        assertFalse("the gap is filled: the FINISH resolves", a.pendingFinish)
        assertTrue("the deferred FINISH now emits the RESULT", a.resultEmitted)

        // The result travels to B and is confirmed on both sides.
        b.pump() // B applies MOVE(A,1), acknowledges it, compares RESULT.
        a.pump() // A receives the ACK of its own move and the RESULT_ACK.
        b.pump()

        assertEquals(expected, a.confirmedResult)
        assertEquals(expected, b.confirmedResult)
        assertEquals(DuelSessionPhase.CLOSING, a.phase)
        assertEquals(DuelSessionPhase.CLOSING, b.phase)
        assertEquals(1L, a.peerAck(DuelPlayer.A))

        // The engine-derived pins still hold on the mirrored boards.
        assertEquals(14L, a.mirror().outcome(DuelPlayer.A).points)
        assertEquals(16L, a.mirror().outcome(DuelPlayer.B).points)
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    /** Runs negotiation, proposal, readies and the single START. */
    private fun negotiateToPlaying(a: DuelSession, b: DuelSession) {
        b.sendHello() // the joiner opens with the v1 version
        a.pump() // ACCEPT sent, both PROPOSING
        b.pump()
        assertEquals(DuelSessionPhase.PROPOSING, a.phase)
        assertEquals(DuelSessionPhase.PROPOSING, b.phase)

        a.sendOffer() // the creator proposes the challenge fingerprint
        b.pump() // READY sent, both READY
        a.pump() // READY received, START sent, both PLAYING
        b.pump() // READY + START received, PLAYING

        assertEquals(DuelSessionPhase.PLAYING, a.phase)
        assertEquals(DuelSessionPhase.PLAYING, b.phase)
    }

    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))
}