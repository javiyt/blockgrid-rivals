package dev.javiyt.blockgridrivals.duel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Issue #31 / docs/tasks/T31.md point 2: «Implement two in-memory
 * endpoints with fragmentation, concatenation and controlled close.
 * Cancel the reader and writer on close. Add pressure tests on the
 * queue.»
 *
 * The channel is deterministic: no threads, no sleeps, synchronous
 * drives, so every assertion is reproducible (AGENTS.md). The bounded
 * write queue is exercised to its exact capacity: the overflow is
 * reported with the fixed limit, the queue is never left partially
 * written, and a closed endpoint cancels both directions.
 */
class InMemoryDuelChannelTest {

    // ----------------------------------------------------------------
    // Fragmentation and concatenation.
    // ----------------------------------------------------------------

    @Test
    fun `a write is fragmented and the peer reassembles it byte-exactly`() {
        val (first, second) = InMemoryDuelChannel.createPair(fragmentBytes = 3)
        val data = "0123456789".toByteArray(Charsets.UTF_8) // 10 bytes -> 4 fragments
        first.write(data)
        assertEquals(4, second.pendingFragments)

        val received = mutableListOf<ByteArray>()
        while (true) {
            val chunk = second.read(3) ?: break
            if (chunk.isEmpty()) break // open stream, nothing buffered
            received += chunk
        }
        assertArrayEquals(data, concatAll(received))
    }

    @Test
    fun `two frames written in one delivery are read concatenated and stay distinct`() {
        val (first, second) = InMemoryDuelChannel.createPair(fragmentBytes = 5)
        val frameA = DuelFrameCodec.encode("alpha".toByteArray(Charsets.UTF_8))
        val frameB = DuelFrameCodec.encode("beta payload".toByteArray(Charsets.UTF_8))
        first.write(concat(frameA, frameB)) // one write, two frames

        val wire = second.read(1024)
        assertTrue("the peer must receive the whole delivery", wire != null && wire.isNotEmpty())
        val codec = DuelFrameCodec()
        val payloads = codec.feed(wire!!)
        assertEquals(2, payloads.size)
        assertArrayEquals("alpha".toByteArray(Charsets.UTF_8), payloads[0])
        assertArrayEquals("beta payload".toByteArray(Charsets.UTF_8), payloads[1])
    }

    @Test
    fun `an open channel with nothing buffered reports no data, not end of stream`() {
        val (_, second) = InMemoryDuelChannel.createPair()
        val chunk = second.read(64)
        assertTrue("an open idle channel must return an empty array, not null", chunk != null && chunk.isEmpty())
    }

    // ----------------------------------------------------------------
    // Controlled close: reader and writer canceled.
    // ----------------------------------------------------------------

    @Test
    fun `close cancels the reader and the writer of the closing endpoint`() {
        val (first, second) = InMemoryDuelChannel.createPair()
        first.write(DuelFrameCodec.encode("pending".toByteArray(Charsets.UTF_8)))

        first.close()
        assertTrue(first.isClosed)

        // The closing endpoint's reader is canceled: null, not the data.
        assertNull("the closing endpoint reads nothing after close", first.read(64))
        expectChannelFailure(DuelChannelClosedException::class.java, "writes are canceled") {
            first.write(DuelFrameCodec.encode("x".toByteArray(Charsets.UTF_8)))
        }

        // The peer drains the frames already in flight, then EOF; its
        // writes are canceled too.
        val drained = second.read(1024)
        assertTrue(drained != null && drained.isNotEmpty())
        assertNull("the peer reaches end of stream after draining", second.read(1024))
        expectChannelFailure(DuelChannelClosedException::class.java, "writes are canceled") {
            second.write(DuelFrameCodec.encode("y".toByteArray(Charsets.UTF_8)))
        }
    }

    @Test
    fun `close drops the pending data of the closing endpoint`() {
        val (first, second) = InMemoryDuelChannel.createPair()
        second.write(DuelFrameCodec.encode("in-flight".toByteArray(Charsets.UTF_8)))
        assertEquals(1, first.pendingFragments)

        first.close() // the reader of the closing endpoint is canceled
        assertEquals(0, first.pendingFragments)
        assertNull(first.read(1024))

        // The peer still sees its own closed state.
        assertTrue(second.isPeerClosed)
    }

    @Test
    fun `close is idempotent`() {
        val (first, _) = InMemoryDuelChannel.createPair()
        first.close()
        first.close() // no exception, no state change
        assertTrue(first.isClosed)
    }

    // ----------------------------------------------------------------
    // Pressure on the single bounded write queue (docs/DUELS.md).
    // ----------------------------------------------------------------

    @Test
    fun `the write queue is bounded and the overflow is reported, never silent`() {
        val (first, second) = InMemoryDuelChannel.createPair(capacity = 4, fragmentBytes = 8)
        val chunk = ByteArray(8) { 'a'.code.toByte() }

        // Four writes fill the queue exactly (one fragment each).
        repeat(4) { first.write(chunk) }
        assertEquals(4, second.pendingFragments)

        // The fifth write overflows: the exception names the fixed
        // capacity and the queue stays untouched.
        expectChannelFailure(DuelChannelOverflowException::class.java, "capacity of 4") {
            first.write(chunk)
        }
        assertEquals("the overflowed write must not partially enqueue", 4, second.pendingFragments)

        // After a drain the queue accepts writes again.
        val drained = second.read(1024)!!
        assertEquals(32, drained.size)
        first.write(chunk)
        assertEquals(1, second.pendingFragments)
    }

    @Test
    fun `a single write larger than the whole queue is rejected without touching it`() {
        val (first, second) = InMemoryDuelChannel.createPair(capacity = 4, fragmentBytes = 8)
        // 40 bytes -> 5 fragments: more than the entire capacity, so
        // it can never fit even in an empty queue. The rejection is
        // reported and the queue stays empty.
        expectChannelFailure(DuelChannelOverflowException::class.java, "capacity of 4") {
            first.write(ByteArray(40))
        }
        assertEquals(0, second.pendingFragments)
    }

    @Test
    fun `a write to a closed peer is reported as closed, not buffered`() {
        val (first, second) = InMemoryDuelChannel.createPair()
        second.close()
        expectChannelFailure(DuelChannelClosedException::class.java, "peer channel is closed") {
            first.write(ByteArray(4))
        }
        assertEquals(0, first.pendingFragments)
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    private fun concat(a: ByteArray, b: ByteArray): ByteArray {
        val out = ByteArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }

    private fun concatAll(parts: List<ByteArray>): ByteArray =
        parts.fold(ByteArray(0)) { acc, part -> concat(acc, part) }

    private inline fun expectChannelFailure(
        klass: Class<out Throwable>,
        what: String,
        block: () -> Unit,
    ) {
        try {
            block()
            fail("expected a ${klass.simpleName} for $what, but nothing was thrown")
        } catch (expected: Throwable) {
            assertTrue(
                "expected ${klass.simpleName} but got ${expected::class.java.simpleName}",
                klass.isInstance(expected),
            )
            assertTrue(
                "the failure message should mention '$what', got '${expected.message}'",
                expected.message!!.contains(what),
            )
        }
    }
}