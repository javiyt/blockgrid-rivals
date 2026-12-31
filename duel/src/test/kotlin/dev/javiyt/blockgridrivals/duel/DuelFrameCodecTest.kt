package dev.javiyt.blockgridrivals.duel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Acceptance criteria 1 and 2 of docs/tasks/T31.md (issue #31) for the
 * bounded frame codec of docs/DUELS.md «Protocol v1»: «For each frame,
 * four-byte integer length in network order and UTF-8 JSON of up to
 * 16 KiB. Reject zero size, excess, truncated data and impossible
 * fields.»
 *
 * - AC-1: a frame delivered byte by byte is reconstructed and two
 *   concatenated frames are distinguished (never merged nor lost).
 * - AC-2a/b: a declared length greater than 16384 or equal to zero
 *   fails **from the prefix alone** — the payload buffer is never
 *   reserved, which the tests observe by feeding only the four prefix
 *   bytes and expecting the rejection before any payload arrives.
 * - AC-2c: a truncated frame fails at end of stream and the codec
 *   keeps no partial state after a rejection.
 *
 * The data are fixed byte vectors (AGENTS.md: reproducible data); the
 * codec is pure, so no channel, clock or I/O is involved.
 */
class DuelFrameCodecTest {

    private val payload = "hello duel".toByteArray(Charsets.UTF_8)

    // ----------------------------------------------------------------
    // Encoding: the four-byte big-endian prefix (docs/DUELS.md).
    // ----------------------------------------------------------------

    @Test
    fun `encode prefixes the payload with a four-byte big-endian length`() {
        val wire = DuelFrameCodec.encode(payload)
        assertEquals(DuelFrameCodec.LENGTH_PREFIX_BYTES + payload.size, wire.size)
        // 10 = 0x0000000A in network order.
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 10),
            byteArrayOf(wire[0], wire[1], wire[2], wire[3]),
        )
        assertArrayEquals(payload, wire.copyOfRange(4, wire.size))
    }

    @Test
    fun `round trip encodes and decodes a frame`() {
        val codec = DuelFrameCodec()
        val frames = codec.feed(DuelFrameCodec.encode(payload))
        assertEquals(1, frames.size)
        assertArrayEquals(payload, frames[0])
        codec.endOfStream() // no leftover: a clean stream
    }

    @Test
    fun `encode rejects an empty or oversized payload`() {
        expectFrameFailure("payload of 0 bytes") { DuelFrameCodec.encode(ByteArray(0)) }
        expectFrameFailure("payload of ${DuelFrameCodec.MAX_FRAME_BYTES + 1} bytes") {
            DuelFrameCodec.encode(ByteArray(DuelFrameCodec.MAX_FRAME_BYTES + 1))
        }
    }

    // ----------------------------------------------------------------
    // AC-1: byte-by-byte delivery and concatenated frames.
    // ----------------------------------------------------------------

    @Test
    fun `a frame delivered byte by byte is reconstructed`() {
        val codec = DuelFrameCodec()
        val wire = DuelFrameCodec.encode(payload)
        val received = mutableListOf<ByteArray>()
        for (byte in wire) {
            received += codec.feed(byteArrayOf(byte))
        }
        // The single frame surfaces exactly when its last byte lands.
        assertEquals(1, received.size)
        assertArrayEquals(payload, received[0])
        codec.endOfStream()
    }

    @Test
    fun `two concatenated frames in one delivery are two frames`() {
        val first = "first".toByteArray(Charsets.UTF_8)
        val second = "second payload".toByteArray(Charsets.UTF_8)
        val codec = DuelFrameCodec()
        val delivered = codec.feed(
            concat(DuelFrameCodec.encode(first), DuelFrameCodec.encode(second)),
        )
        assertEquals(2, delivered.size)
        assertArrayEquals(first, delivered[0])
        assertArrayEquals(second, delivered[1])
        codec.endOfStream()
    }

    @Test
    fun `three frames split across arbitrary deliveries keep their order`() {
        val payloads = listOf(
            "aaa".toByteArray(Charsets.UTF_8),
            "bb".toByteArray(Charsets.UTF_8),
            "ccc".toByteArray(Charsets.UTF_8),
        )
        val wire = payloads.fold(ByteArray(0)) { acc, p -> concat(acc, DuelFrameCodec.encode(p)) }
        // Chunk boundaries chosen to cut prefixes and payloads apart:
        // wire is 7 + 6 + 7 = 20 bytes (three framed payloads).
        val boundaries = listOf(0, 3, 8, 12, 17, 20)
        val codec = DuelFrameCodec()
        val received = mutableListOf<ByteArray>()
        for (i in 0 until boundaries.size - 1) {
            received += codec.feed(wire.copyOfRange(boundaries[i], boundaries[i + 1]))
        }
        assertEquals(payloads.size, received.size)
        payloads.forEachIndexed { index, expected -> assertArrayEquals(expected, received[index]) }
        codec.endOfStream()
    }

    // ----------------------------------------------------------------
    // AC-2a/b: bounded rejection from the prefix alone.
    // ----------------------------------------------------------------

    @Test
    fun `a declared length above 16384 fails from the prefix alone`() {
        // 16385 = 0x00004001: the rejection must happen with only the
        // four prefix bytes delivered, before any payload is awaited
        // or copied (issue #31: «without reserving unlimited memory»).
        val codec = DuelFrameCodec()
        expectFrameFailure("length 16385") {
            codec.feed(byteArrayOf(0, 0, 64, 1))
        }
        assertTrue(codec.failed)
    }

    @Test
    fun `an absurd declared length fails from the prefix alone`() {
        val codec = DuelFrameCodec()
        // 0x7F7F7F7F = 2139062143 bytes declared: still rejected by
        // the prefix, no payload ever arrives.
        val declared = 0x7F7F7F7F
        expectFrameFailure("length $declared") {
            codec.feed(byteArrayOf(0x7F, 0x7F, 0x7F, 0x7F))
        }
        assertTrue(codec.failed)
    }

    @Test
    fun `a declared length of zero is rejected from the prefix alone`() {
        val codec = DuelFrameCodec()
        expectFrameFailure("length 0") {
            codec.feed(byteArrayOf(0, 0, 0, 0))
        }
        assertTrue(codec.failed)
        // The failure is permanent: no further data revives the codec.
        expectFrameFailure("codec already failed") { codec.feed(payload) }
    }

    @Test
    fun `the maximum payload of 16 KiB is accepted`() {
        val max = ByteArray(DuelFrameCodec.MAX_FRAME_BYTES) { (it % 251).toByte() }
        val codec = DuelFrameCodec()
        val frames = codec.feed(DuelFrameCodec.encode(max))
        assertEquals(1, frames.size)
        assertArrayEquals(max, frames[0])
        codec.endOfStream()
    }

    // ----------------------------------------------------------------
    // AC-2c: truncated data fails without partial state.
    // ----------------------------------------------------------------

    @Test
    fun `a stream truncated mid payload fails at end of stream`() {
        val wire = DuelFrameCodec.encode(payload)
        val codec = DuelFrameCodec()
        // Half of the payload arrives, then the stream ends.
        assertEquals(
            emptyList<ByteArray>(),
            codec.feed(wire.copyOfRange(0, 4 + payload.size / 2)),
        )
        expectFrameFailure("truncated frame") { codec.endOfStream() }
        assertTrue(codec.failed)
    }

    @Test
    fun `a stream truncated inside the prefix fails at end of stream`() {
        val codec = DuelFrameCodec()
        assertEquals(emptyList<ByteArray>(), codec.feed(byteArrayOf(0, 0)))
        expectFrameFailure("truncated frame") { codec.endOfStream() }
        assertTrue(codec.failed)
    }

    @Test
    fun `a failed codec drops the partial buffer and stays failed`() {
        val codec = DuelFrameCodec()
        val wire = DuelFrameCodec.encode(payload)
        codec.feed(wire.copyOfRange(0, 6)) // partial: prefix plus two payload bytes
        expectFrameFailure("truncated frame") { codec.endOfStream() }
        // No partial state survives: further feeds are rejected too.
        expectFrameFailure("codec already failed") { codec.feed(wire) }
        expectFrameFailure("codec already failed") { codec.endOfStream() }
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    private inline fun expectFrameFailure(what: String, block: () -> Unit) {
        try {
            block()
            fail("expected a DuelFrameException for $what, but nothing was thrown")
        } catch (expected: DuelFrameException) {
            assertTrue(
                "the failure message should mention '$what', got '${expected.message}'",
                expected.message!!.contains(what),
            )
        }
    }

    private fun concat(a: ByteArray, b: ByteArray): ByteArray {
        val out = ByteArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }
}