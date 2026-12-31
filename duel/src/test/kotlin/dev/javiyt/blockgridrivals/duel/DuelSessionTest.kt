package dev.javiyt.blockgridrivals.duel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criterion 2 of docs/tasks/T31.md (issue #31): «A length
 * greater than 16384, an incomplete frame or an incompatible version
 * fail without reserving unlimited memory nor starting a game.»
 *
 * The session layer is tested here with two linked in-memory endpoints
 * over the bounded channel: an incompatible protocol version is
 * rejected during negotiation (HELLO and ACCEPT), a differing challenge
 * fingerprint is rejected **before any READY**, and an impossible frame
 * on the wire (zero length, unknown type) closes the session with a
 * recorded error. In none of the cases does a session reach PLAYING or
 * produce a result — the game never starts on a rejected room.
 *
 * The fixtures are hand-built levels (deterministic data, AGENTS.md);
 * no content file is needed for these protocol-level failures.
 */
class DuelSessionTest {

    private val board = List(8) { "........" }

    /** Two specs with the same shape but different goals: different fingerprints. */
    private val specA = ChallengeSpec(
        roundId = "round-t31-fail",
        catalogVersion = 1,
        shapes = listOf("X", "XX", "X/X"),
        level = handBuiltLevel("T31A", board, listOf(listOf(0, 1, 2)), goalLines = 1, goalGems = 0),
    )
    private val specB = ChallengeSpec(
        roundId = "round-t31-fail",
        catalogVersion = 1,
        shapes = listOf("X", "XX", "X/X"),
        level = handBuiltLevel("T31B", board, listOf(listOf(0, 1, 2)), goalLines = 2, goalGems = 0),
    )

    // ----------------------------------------------------------------
    // AC-2d: incompatible version → REJECT, never START.
    // ----------------------------------------------------------------

    @Test
    fun `a hello with an incompatible version is rejected and never starts`() {
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val sessionA = DuelSession(specA, DuelPlayer.A, chanA)
        val sessionB = DuelSession(specA, DuelPlayer.B, chanB)

        // The joiner opens with a protocol version the room does not speak.
        chanB.write(rawFrame(DuelMessage.Hello(protocolVersion = 2)))
        sessionA.pump()

        assertEquals(DuelSessionPhase.CLOSED, sessionA.phase)
        assertNull("a rejected negotiation never produces a result", sessionA.confirmedResult)

        // The joiner receives the REJECT and closes too.
        sessionB.pump()
        assertEquals(DuelSessionPhase.CLOSED, sessionB.phase)
        assertTrue(
            "the joiner must record the rejection reason, got ${sessionB.lastError}",
            sessionB.lastError is DuelMessageException &&
                sessionB.lastError!!.message!!.contains("protocol-version-mismatch"),
        )

        // Neither side ever reached READY or PLAYING: no game started.
        assertTrue(sessionA.phase != DuelSessionPhase.PLAYING)
        assertTrue(sessionB.phase != DuelSessionPhase.PLAYING)
    }

    @Test
    fun `an accept with an incompatible version is rejected and never starts`() {
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val sessionA = DuelSession(specA, DuelPlayer.A, chanA)
        val sessionB = DuelSession(specA, DuelPlayer.B, chanB)

        // A foreign ACCEPT v2 arrives while the creator still negotiates.
        chanB.write(rawFrame(DuelMessage.Accept(protocolVersion = 2)))
        sessionA.pump()

        assertEquals(DuelSessionPhase.CLOSED, sessionA.phase)
        assertNull(sessionA.confirmedResult)
        assertTrue(sessionA.phase != DuelSessionPhase.PLAYING)
        assertTrue(sessionB.phase != DuelSessionPhase.PLAYING)
    }

    // ----------------------------------------------------------------
    // AC-2e: differing fingerprint → rejected before any READY.
    // ----------------------------------------------------------------

    @Test
    fun `an offer with a different fingerprint is rejected before ready`() {
        assertTrue("the fixtures must differ in fingerprint", specA.fingerprint != specB.fingerprint)

        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val sessionA = DuelSession(specA, DuelPlayer.A, chanA)
        val sessionB = DuelSession(specB, DuelPlayer.B, chanB)

        // Negotiation succeeds (both speak v1).
        sessionB.sendHello()
        sessionA.pump()
        sessionB.pump()
        assertEquals(DuelSessionPhase.PROPOSING, sessionA.phase)
        assertEquals(DuelSessionPhase.PROPOSING, sessionB.phase)

        // The creator proposes its challenge; the joiner's content differs.
        sessionA.sendOffer()
        sessionB.pump()

        assertEquals(
            "the joiner must reject before readying, phase is ${sessionB.phase}",
            DuelSessionPhase.CLOSED,
            sessionB.phase,
        )
        assertTrue("the joiner must never reach READY", sessionB.phase != DuelSessionPhase.READY)

        // The creator receives the REJECT and records the reason; no
        // side ever readies or plays.
        sessionA.pump()
        assertEquals(DuelSessionPhase.CLOSED, sessionA.phase)
        assertTrue(
            "the creator must record the fingerprint-mismatch rejection, got ${sessionA.lastError}",
            sessionA.lastError is DuelMessageException &&
                sessionA.lastError!!.message!!.contains("fingerprint-mismatch"),
        )
        assertNull(sessionA.confirmedResult)
        assertNull(sessionB.confirmedResult)
        assertTrue(sessionA.phase != DuelSessionPhase.PLAYING)
    }

    // ----------------------------------------------------------------
    // AC-2c/e: impossible frames on the wire close the session.
    // ----------------------------------------------------------------

    @Test
    fun `a zero-length frame on the wire closes the session without starting`() {
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val sessionA = DuelSession(specA, DuelPlayer.A, chanA)

        // A raw frame whose declared length is zero: the codec rejects
        // it from the prefix alone (no payload is ever reserved).
        chanB.write(byteArrayOf(0, 0, 0, 0))
        sessionA.pump()

        assertEquals(DuelSessionPhase.CLOSED, sessionA.phase)
        assertTrue(
            "the session must record the framing failure, got ${sessionA.lastError}",
            sessionA.lastError is DuelFrameException,
        )
        assertNull(sessionA.confirmedResult)
    }

    @Test
    fun `an unknown message type on the wire closes the session without starting`() {
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val sessionA = DuelSession(specA, DuelPlayer.A, chanA)

        chanB.write(rawFrameText("""{"t":"TELEPORT"}"""))
        sessionA.pump()

        assertEquals(DuelSessionPhase.CLOSED, sessionA.phase)
        assertTrue(
            "the session must record the decoding failure, got ${sessionA.lastError}",
            sessionA.lastError is DuelMessageException,
        )
        assertNull(sessionA.confirmedResult)
    }

    @Test
    fun `a truncated frame on the wire closes the session without starting`() {
        val (chanA, chanB) = InMemoryDuelChannel.createPair()
        val sessionA = DuelSession(specA, DuelPlayer.A, chanA)

        // Prefix declaring 10 payload bytes, then only half of them,
        // then the end of the stream: truncated data (docs/DUELS.md).
        chanB.write(concat(byteArrayOf(0, 0, 0, 10), "hello".toByteArray(Charsets.UTF_8)))
        chanB.close() // end of stream with a partial frame buffered
        sessionA.pump()

        assertEquals(DuelSessionPhase.CLOSED, sessionA.phase)
        assertTrue(
            "the session must record the truncation, got ${sessionA.lastError}",
            sessionA.lastError is DuelFrameException,
        )
        assertNull(sessionA.confirmedResult)
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))

    private fun rawFrameText(json: String): ByteArray =
        DuelFrameCodec.encode(json.toByteArray(Charsets.UTF_8))

    private fun concat(a: ByteArray, b: ByteArray): ByteArray {
        val out = ByteArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }
}