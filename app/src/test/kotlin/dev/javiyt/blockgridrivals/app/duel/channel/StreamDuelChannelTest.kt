package dev.javiyt.blockgridrivals.app.duel.channel

import dev.javiyt.blockgridrivals.duel.DuelChannel
import dev.javiyt.blockgridrivals.duel.DuelChannelClosedException
import dev.javiyt.blockgridrivals.duel.DuelChannelOverflowException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch

/**
 * The real [DuelChannel] over byte streams (docs/tasks/T33.md issue
 * #33, extracted to a shared adapter by docs/tasks/T36.md issue #36:
 * «Adapt the streams to T31 without duplicating the logic»): bounded
 * queues, fragmentation, idempotent close and the overflow/closed
 * errors of docs/DUELS.md «Protocol v1». The tests wire two channels
 * over piped streams — the same byte semantics the TCP and RFCOMM
 * transports provide on the phones — and never touch the `:duel`
 * module. The Bluetooth transport test suite reuses this contract;
 * `LanDuelChannelTest` keeps the alias smoke.
 */
class StreamDuelChannelTest {

    @Test
    fun roundTripDeliversBytesExactly() {
        val (host, joiner) = pipePair()
        val payload = "L01 proposal bytes".toByteArray()
        host.write(payload)
        val received = awaitAllBytes(joiner, payload.size)
        assertArrayEquals(payload, received)
        host.close()
        joiner.close()
    }

    @Test
    fun largePayloadReassemblesByteExactly() {
        val (host, joiner) = pipePair()
        // 2000 bytes cross the 512-byte fragmentation of the channel
        // and reassemble on the other side without a single lost byte.
        val payload = ByteArray(2000) { (it % 251).toByte() }
        host.write(payload)
        // read(maxBytes) may hand back a partial frame while the reader
        // thread is still draining the stream: accumulate every chunk
        // until the whole payload arrived, byte-exactly, nothing lost.
        val received = awaitAllBytes(joiner, payload.size)
        assertArrayEquals(payload, received)
        host.close()
        joiner.close()
    }

    @Test
    fun readReturnsEmptyWhileOpenAndNullAfterPeerClose() {
        val (host, joiner) = pipePair()
        // Stream open, no data buffered: read yields an empty array.
        assertEquals(0, joiner.read(64)!!.size)
        // Peer close: once the inbox drains, read yields null (EOF).
        host.close()
        val drained = awaitNull(joiner)
        assertNull("read must yield null once the peer closed and drained", drained)
        joiner.close()
    }

    @Test
    fun closeIsIdempotentAndCancelsBothDirections() {
        val (host, joiner) = pipePair()
        host.close()
        host.close() // idempotent: never double-frees (the exit hook depends on it)
        assertTrue(host.isClosed)
        assertNull(host.read(64)) // pending data dropped, reads yield null
        try {
            host.write("x".toByteArray())
            fail("write after close must throw DuelChannelClosedException")
        } catch (_: DuelChannelClosedException) {
            // Expected.
        }
        joiner.close()
    }

    @Test
    fun writeAfterCloseThrowsClosed() {
        val (_, joiner) = pipePair()
        joiner.close()
        try {
            joiner.write(ByteArray(10))
            fail("write on a closed channel must throw")
        } catch (_: DuelChannelClosedException) {
            // Expected.
        }
    }

    @Test
    fun emptyWriteIsRejected() {
        val (host, joiner) = pipePair()
        try {
            host.write(ByteArray(0))
            fail("an empty payload is not a frame")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
        host.close()
        joiner.close()
    }

    @Test
    fun fullWriteQueueOverflowsInsteadOfGrowing() {
        // The writer thread cannot drain a stalled stream: the pending
        // bytes accumulate and the next write must report the bounded
        // queue overflow (docs/DUELS.md: one bounded write queue per
        // channel; overflow is an error, never silent growth). With a
        // capacity of one fragment, at most two writes fill the queue
        // (or the in-flight slot) and the third reports the overflow.
        val stall = StallableOutputStream()
        val stalled = StreamDuelChannel(
            input = object : InputStream() {
                override fun read(): Int = -1 // end of stream: no inbound data
            },
            output = stall,
            writeCapacityBytes = 512, // one fragment of capacity
        )
        var overflowed = false
        try {
            repeat(4) { stalled.write(ByteArray(512)) }
        } catch (_: DuelChannelOverflowException) {
            overflowed = true
        }
        assertTrue("the bounded write queue must overflow, never grow", overflowed)
        stalled.close()
        stall.release()
    }

    @Test
    fun writerFailureEndsTheChannelLikeAPeerClose() {
        // A stream that fails on write: the writer thread catches it,
        // closes the channel and the reader reaches end of stream —
        // the room winds down through the same path as a peer close.
        val failing = object : OutputStream() {
            override fun write(b: Int) {
                throw java.io.IOException("broken stream")
            }
        }
        val channel = StreamDuelChannel(object : InputStream() {
                override fun read(): Int = -1 // end of stream: no inbound data
            }, failing)
        channel.write(ByteArray(10))
        // The writer fails asynchronously; the channel must end up closed.
        val deadline = System.currentTimeMillis() + 5_000
        while (!channel.isClosed && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue("a failed write must close the channel", channel.isClosed)
        assertNull(channel.read(64))
    }

    @Test
    fun fragmentedReadsYieldPartialFrames() {
        val (host, joiner) = pipePair()
        val payload = ByteArray(1200) { (it % 199).toByte() }
        host.write(payload)
        // read(maxBytes) never exceeds the caller's budget: the frame
        // crosses in pieces, byte-exactly (the frame codec reassembles).
        var received = 0
        val deadline = System.currentTimeMillis() + 5_000
        while (received < payload.size && System.currentTimeMillis() < deadline) {
            val chunk = joiner.read(300)
                ?: run {
                    fail("the channel ended before the payload drained")
                    return
                }
            assertArrayEquals(
                payload.copyOfRange(received, received + chunk.size),
                chunk,
            )
            received += chunk.size
        }
        assertEquals(payload.size, received)
        host.close()
        joiner.close()
    }

    // ----------------------------------------------------------------

    private fun pipePair(): Pair<StreamDuelChannel, StreamDuelChannel> {
        val hostOut = PipedOutputStream()
        val joinerIn = PipedInputStream(hostOut)
        val joinerOut = PipedOutputStream()
        val hostIn = PipedInputStream(joinerOut)
        val host = StreamDuelChannel(hostIn, hostOut)
        val joiner = StreamDuelChannel(joinerIn, joinerOut)
        return host to joiner
    }

    /**
     * Reads until the expected number of bytes arrived, or fails after
     * the timeout. [DuelChannel.read] may legitimately return a partial
     * frame while the reader thread is still draining the stream (the
     * contract `fragmentedReadsYieldPartialFrames` documents), so the
     * payload is accumulated across reads and compared byte-exactly:
     * a lost byte or an early end of stream fails the expectation.
     */
    private fun awaitAllBytes(channel: DuelChannel, expectedBytes: Int): ByteArray {
        val received = ByteArray(expectedBytes)
        var filled = 0
        val deadline = System.currentTimeMillis() + 5_000
        while (filled < expectedBytes && System.currentTimeMillis() < deadline) {
            val chunk = channel.read(expectedBytes - filled)
                ?: run {
                    fail("the channel ended before $expectedBytes byte(s) drained")
                    return ByteArray(0)
                }
            if (chunk.isNotEmpty()) {
                System.arraycopy(chunk, 0, received, filled, chunk.size)
                filled += chunk.size
            } else {
                Thread.sleep(5)
            }
        }
        if (filled < expectedBytes) {
            fail("only $filled of $expectedBytes byte(s) arrived within the timeout")
        }
        return received
    }

    /** Reads until null (EOF) or fails after the timeout. */
    private fun awaitNull(channel: DuelChannel): ByteArray? {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val data = channel.read(4096)
            if (data == null) return null
            Thread.sleep(5)
        }
        fail("the channel never reached end of stream")
        return null
    }

    /** An output stream whose write blocks until [release] is called. */
    private class StallableOutputStream : OutputStream() {
        private val released = CountDownLatch(1)

        override fun write(b: Int) {
            released.await()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            released.await()
        }

        fun release() {
            released.countDown()
        }
    }
}