package dev.javiyt.blockgridrivals.duel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The v1 messages of docs/tasks/T31.md point 1 («Define the v1
 * messages with examples and errors») and docs/DUELS.md «Protocol
 * v1» («Reject ... impossible fields. Do not deserialize arbitrary
 * objects»).
 *
 * Every message type round-trips through the codec (examples), and
 * every impossible field class — unknown type, unknown field, missing
 * field, wrong value type, floating point, nested structure, invalid
 * player or enum, trailing content, non-object payload, oversized
 * payload — fails with a [DuelMessageException] instead of touching
 * any state. The scanner is the private bounded subset of docs/DUELS.md
 * (no third-party dependency, the precedent of the engine's MiniJson).
 */
class DuelMessageCodecTest {

    private val round = "round-t31"
    private val fp = "753226ac3a4a4da66b7e616f10e10ed3e13491e617a5e4e884b736ee5e1777e7"

    // ----------------------------------------------------------------
    // Examples: every v1 message round-trips.
    // ----------------------------------------------------------------

    @Test
    fun `every v1 message round-trips through encode and decode`() {
        val messages = listOf(
            DuelMessage.Hello(1),
            DuelMessage.Accept(1),
            DuelMessage.Reject("protocol-version-mismatch"),
            DuelMessage.Offer(round, fp, 1),
            DuelMessage.Ready(round),
            DuelMessage.Start(round),
            DuelMessage.Move(DuelPlayer.B, round, 7L, 2, 3, 4),
            DuelMessage.Ack(DuelPlayer.A, round, 12L),
            DuelMessage.Finish(round),
            DuelMessage.Result(
                roundId = round,
                outcome = DuelOutcome.VICTORY,
                reason = DuelReason.HIGHER_SCORE,
                winner = DuelPlayer.B,
                abandoned = null,
                pointsA = 14L,
                pointsB = 16L,
                historyA = fp,
                historyB = fp.reversed(),
            ),
            DuelMessage.ResultAck(round, confirmed = true),
            DuelMessage.Forfeit(DuelPlayer.A),
            DuelMessage.Leave,
            DuelMessage.Ping,
            DuelMessage.Pong,
            DuelMessage.Resume(round, 3L, 5L),
        )
        for (message in messages) {
            val decoded = DuelMessageCodec.decode(DuelMessageCodec.encode(message))
            assertEquals("round trip of $message", message, decoded)
        }
    }

    @Test
    fun `the wire format of a hello is the documented flat example`() {
        assertEquals(
            "{\"t\":\"HELLO\",\"v\":1}",
            DuelMessageCodec.encodeText(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)),
        )
    }

    @Test
    fun `strings with escapes round-trip`() {
        val tricky = DuelMessage.Reject("bad \"quote\" and\nnewline\\slash\ttab")
        val decoded = DuelMessageCodec.decode(DuelMessageCodec.encode(tricky))
        assertEquals(tricky, decoded)
    }

    // ----------------------------------------------------------------
    // Errors: impossible fields never reach a state.
    // ----------------------------------------------------------------

    @Test
    fun `an unknown message type is rejected`() {
        expectMessageFailure("unknown message type") { decodeText("""{"t":"TELEPORT"}""") }
    }

    @Test
    fun `an unknown field for a known type is rejected`() {
        expectMessageFailure("unknown fields") { decodeText("""{"t":"HELLO","v":1,"x":2}""") }
    }

    @Test
    fun `a missing field is rejected`() {
        expectMessageFailure("missing field 'v'") { decodeText("""{"t":"HELLO"}""") }
        expectMessageFailure("missing field 'reason'") { decodeText("""{"t":"REJECT"}""") }
    }

    @Test
    fun `a field with the wrong value type is rejected`() {
        expectMessageFailure("must be an integer") { decodeText("""{"t":"HELLO","v":"1"}""") }
        expectMessageFailure("must be a string") { decodeText("""{"t":"REJECT","reason":7}""") }
        expectMessageFailure("must be a boolean") { decodeText("""{"t":"RESULT_ACK","round":"r","confirmed":"yes"}""") }
    }

    @Test
    fun `a floating point number is rejected`() {
        expectMessageFailure("floating point") { decodeText("""{"t":"HELLO","v":1.5}""") }
    }

    @Test
    fun `a nested structure is rejected — no arbitrary deserialization`() {
        expectMessageFailure("nested structures") { decodeText("""{"t":"HELLO","v":{"a":1}}""") }
        // Arrays are not part of the flat subset: the scanner rejects
        // the opening bracket before any value is read.
        expectMessageFailure("unexpected character '['") { decodeText("""{"t":"REJECT","reason":["x"]}""") }
    }

    @Test
    fun `an invalid player is rejected`() {
        expectMessageFailure("must be 'A' or 'B'") { decodeText("""{"t":"FORFEIT","player":"C"}""") }
    }

    @Test
    fun `an invalid enum value is rejected`() {
        val bad = """{"t":"RESULT","round":"$round","outcome":"TELEPORTED","reason":"SOLVER_WINS",""" +
            """"winner":null,"abandoned":null,"pointsA":0,"pointsB":0,"historyA":"x","historyB":"y"}"""
        expectMessageFailure("not a valid DuelOutcome") { decodeText(bad) }
    }

    @Test
    fun `an out-of-range integer field is rejected`() {
        // 2147483648 does not fit a 32-bit Int.
        expectMessageFailure("outside the 32-bit range") { decodeText("""{"t":"HELLO","v":2147483648}""") }
    }

    @Test
    fun `trailing content and non-object payloads are rejected`() {
        expectMessageFailure("trailing content") { decodeText("""{"t":"LEAVE"} garbage""") }
        expectMessageFailure("expected a JSON object") { decodeText("5") }
        expectMessageFailure("unexpected character '['") { decodeText("""[1,2,3]""") }
        expectMessageFailure("unexpected end of input") { decodeText("") }
    }

    @Test
    fun `a payload larger than one frame is rejected before parsing`() {
        expectMessageFailure("exceeds") {
            DuelMessageCodec.decode(ByteArray(DuelMessageCodec.MAX_MESSAGE_BYTES + 1))
        }
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    private fun decodeText(text: String): DuelMessage =
        DuelMessageCodec.decode(text.toByteArray(Charsets.UTF_8))

    private inline fun expectMessageFailure(what: String, block: () -> Unit) {
        try {
            block()
            fail("expected a DuelMessageException for $what, but nothing was thrown")
        } catch (expected: DuelMessageException) {
            assertTrue(
                "the failure message should mention '$what', got '${expected.message}'",
                expected.message!!.contains(what),
            )
        }
    }
}