package dev.javiyt.blockgridrivals.app.duel.channel

import dev.javiyt.blockgridrivals.duel.DuelChannel
import dev.javiyt.blockgridrivals.duel.DuelChannelClosedException
import dev.javiyt.blockgridrivals.duel.DuelChannelOverflowException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The real [DuelChannel] over a pair of byte streams (docs/DUELS.md
 * «Protocol v1»: «Use a bidirectional byte channel with cancelable
 * reads and writes… A single bounded write queue per channel. I/O
 * waits stay off the main thread»).
 *
 * T36 (docs/tasks/T36.md, issue #36) extracted this adapter from
 * [dev.javiyt.blockgridrivals.app.duel.lan.LanDuelChannel] so the
 * Bluetooth RFCOMM transport reuses **the same** stream logic without
 * duplicating it («Adapt the streams to T31 without duplicating the
 * logic», issue #36 point 2): a TCP socket and an RFCOMM socket both
 * expose exactly `InputStream`/`OutputStream`, and the room protocol
 * is transport-agnostic. [dev.javiyt.blockgridrivals.app.duel.lan.LanDuelChannel]
 * stays as a typealias of this class so the LAN call sites keep
 * compiling.
 *
 * Design boundaries (mirroring the [InMemoryDuelChannel] semantics of
 * `:duel`, which this implementation must not modify):
 *
 * - Two daemon threads own the I/O — a reader that fragments inbound
 *   bytes into the inbox and a writer that drains the single bounded
 *   write queue into the stream. [read] and [write] never block the
 *   caller beyond the bounded queues: `read` returns an empty array
 *   when no data is buffered (stream still open) and `null` when the
 *   stream is closed and drained; `write` enqueues fragments and
 *   throws [DuelChannelOverflowException] instead of growing
 *   silently.
 * - The inbound queue is bounded too (backpressure): the reader waits
 *   while more than [MAX_INBOUND_BYTES] are buffered, so a stalled
 *   peer cannot inflate memory without limit.
 * - [close] cancels both directions and is idempotent: a second close
 *   never double-frees (the ViewModel's exit hook depends on it);
 *   reads return `null`, writes throw [DuelChannelClosedException]
 *   and the streams are closed once.
 * - A write or read failure on the stream ends the channel exactly
 *   like a peer close: the reader reaches end of stream and the pump
 *   of `DuelRoomViewModel` winds the room down (docs/DUELS.md: a
 *   broken channel ends the room).
 */
class StreamDuelChannel(
    private val input: InputStream,
    private val output: OutputStream,
    /** Capacity of the bounded write queue, in bytes. */
    writeCapacityBytes: Int = DEFAULT_WRITE_CAPACITY_BYTES,
    /** Inbound fragment size; the frame codec reassembles byte-exactly. */
    private val fragmentBytes: Int = DEFAULT_FRAGMENT_BYTES,
) : DuelChannel {

    init {
        require(writeCapacityBytes > 0) { "writeCapacityBytes must be positive" }
        require(fragmentBytes > 0) { "fragmentBytes must be positive" }
    }

    /** The single bounded write queue (docs/DUELS.md), in pending bytes. */
    private val writeCapacity = writeCapacityBytes

    private val stateLock = Object() // wait/notify: a plain Any hides them in Kotlin
    private val inbox = ArrayDeque<ByteArray>()
    private var inboxBytes = 0
    private val writeQueue = ArrayDeque<ByteArray>()
    private var writeBytes = 0
    private val closed = AtomicBoolean(false)
    private var peerReachedEnd = false

    private val readerThread = thread("duel-stream-reader") { pumpInbound() }
    private val writerThread = thread("duel-stream-writer") { pumpOutbound() }

    /** True once [close] ran (idempotent guard for the streams). */
    val isClosed: Boolean get() = closed.get()

    override fun read(maxBytes: Int): ByteArray? {
        require(maxBytes > 0) { "maxBytes must be positive, got $maxBytes" }
        synchronized(stateLock) {
            // Close cancels the reader: pending data is dropped (the
            // :duel contract of InMemoryDuelChannel.close).
            if (closed.get()) {
                inbox.clear()
                inboxBytes = 0
                return null
            }
            if (inbox.isEmpty()) {
                // End of stream once the peer closed and everything drained.
                return if (peerReachedEnd) null else EMPTY
            }
            val out = ByteArray(minOf(maxBytes, inboxBytes))
            var filled = 0
            while (filled < out.size && inbox.isNotEmpty()) {
                val head = inbox.removeFirst()
                inboxBytes -= head.size
                val take = minOf(head.size, out.size - filled)
                System.arraycopy(head, 0, out, filled, take)
                filled += take
                if (take < head.size) {
                    inbox.addFirst(head.copyOfRange(take, head.size))
                    inboxBytes += head.size - take
                }
            }
            stateLock.notifyAll() // the reader may resume filling the inbox
            return out
        }
    }

    override fun write(bytes: ByteArray) {
        require(bytes.isNotEmpty()) { "write of an empty payload is not a frame" }
        synchronized(stateLock) {
            if (closed.get()) throw DuelChannelClosedException("channel is closed; writes are canceled")
            val fragments = fragment(bytes)
            // One bounded queue per channel: the overflow is reported
            // before anything is enqueued, so a full queue never loses
            // or hides data.
            if (writeBytes + bytes.size > writeCapacity) {
                throw DuelChannelOverflowException(
                    "write queue is full: ${bytes.size} byte(s) would exceed the capacity of " +
                        "$writeCapacity (pending: $writeBytes bytes)",
                )
            }
            fragments.forEach { writeQueue.addLast(it) }
            writeBytes += bytes.size
            stateLock.notifyAll() // wake the writer
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return // idempotent: never double-frees
        synchronized(stateLock) {
            inbox.clear()
            inboxBytes = 0
            writeQueue.clear()
            writeBytes = 0
            stateLock.notifyAll() // release the writer and a backpressured reader
        }
        // Closing the streams cancels the blocked I/O of both threads;
        // the threads exit on the next read/write or interrupt.
        runCatching { input.close() }
        runCatching { output.close() }
        readerThread.interrupt()
        writerThread.interrupt()
    }

    // ----------------------------------------------------------------
    // I/O threads.
    // ----------------------------------------------------------------

    /** Reads the stream into the bounded inbox; end of stream ends the channel. */
    private fun pumpInbound() {
        val buffer = ByteArray(fragmentBytes)
        try {
            while (!closed.get()) {
                val read = input.read(buffer)
                if (read == -1) {
                    synchronized(stateLock) {
                        peerReachedEnd = true
                        stateLock.notifyAll()
                    }
                    return
                }
                if (read == 0) continue
                val fragment = buffer.copyOfRange(0, read)
                synchronized(stateLock) {
                    // Backpressure: wait while the inbox is over budget.
                    while (inboxBytes + fragment.size > MAX_INBOUND_BYTES && !closed.get()) {
                        stateLock.wait()
                    }
                    if (closed.get()) return
                    inbox.addLast(fragment)
                    inboxBytes += fragment.size
                }
            }
        } catch (_: Exception) {
            // A broken stream is an end of stream for the pump: the
            // room winds down through the same path as a peer close.
            synchronized(stateLock) {
                peerReachedEnd = true
                stateLock.notifyAll()
            }
        }
    }

    /** Drains the bounded write queue into the stream. */
    private fun pumpOutbound() {
        try {
            while (!closed.get()) {
                val fragment = synchronized(stateLock) {
                    while (writeQueue.isEmpty() && !closed.get()) {
                        stateLock.wait()
                    }
                    if (closed.get() && writeQueue.isEmpty()) return
                    writeQueue.removeFirst().also { writeBytes -= it.size }
                }
                output.write(fragment)
                output.flush()
            }
        } catch (_: Exception) {
            // A failed write cancels the channel: the reader reaches
            // end of stream and the room winds down.
            close()
        }
    }

    private fun thread(name: String, body: () -> Unit): Thread = Thread(body, name).apply {
        isDaemon = true
        start()
    }

    /** Splits [bytes] into fragments of at most [fragmentBytes]. */
    private fun fragment(bytes: ByteArray): List<ByteArray> {
        if (bytes.size <= fragmentBytes) return listOf(bytes)
        val out = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + fragmentBytes, bytes.size)
            out += bytes.copyOfRange(offset, end)
            offset = end
        }
        return out
    }

    private companion object {

        private val EMPTY = ByteArray(0)

        /** Inbound fragment size, matching the `:duel` reference channel. */
        const val DEFAULT_FRAGMENT_BYTES: Int = 512

        /**
         * Capacity of the single bounded write queue, in bytes: 64
         * fragments of 512 bytes, so one legal v1 frame (at most
         * 16 KiB + 4) fits in an idle queue — the same invariant the
         * `:duel` reference guarantees in fragments.
         */
        const val DEFAULT_WRITE_CAPACITY_BYTES: Int = 64 * DEFAULT_FRAGMENT_BYTES

        /** Inbound budget before the reader applies backpressure. */
        const val MAX_INBOUND_BYTES: Int = 256 * 1024
    }
}