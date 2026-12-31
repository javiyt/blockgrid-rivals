package dev.javiyt.blockgridrivals.duel

/**
 * Reference implementation of [DuelChannel] for the in-memory tests of
 * docs/tasks/T31.md point 2: two linked endpoints with fragmentation,
 * concatenation and controlled close. No threads, no sleeps, no I/O —
 * everything is deterministic and driven synchronously by the tests
 * (the real transport of T33+ will implement the same interface).
 *
 * Design boundaries:
 *
 * - **Fragmentation**: every [write] splits its bytes into fragments
 *   of at most [fragmentBytes], so a single frame can cross several
 *   deliveries; [read] may also return partial fragments, which the
 *   [DuelFrameCodec] reassembles byte-exactly (issue #31: «two
 *   in-memory endpoints with fragmentation, concatenation and
 *   controlled close»).
 * - **Single bounded write queue per channel**: each direction owns one
 *   queue of at most [capacity] pending fragments; an overflowing write
 *   throws [DuelChannelOverflowException] and leaves the queue
 *   untouched (docs/DUELS.md: «A single bounded write queue per
 *   channel»; the overflow is reported, never silent nor unbounded).
 * - **Controlled close**: [close] cancels the reader and writer of the
 *   closing endpoint (reads return `null`, writes throw
 *   [DuelChannelClosedException]) and half-closes the peer: the peer
 *   drains the frames already in flight and then reaches end of
 *   stream, while its writes are canceled too.
 */
class InMemoryDuelChannel private constructor(
    /** Fragments written by the peer; this endpoint reads them. */
    private val inbox: ArrayDeque<ByteArray>,
    /** Fixed capacity of the inbound queue, in fragments. */
    private val capacity: Int,
    /** Fragment size used when splitting writes. */
    private val fragmentBytes: Int,
) : DuelChannel {

    /** The linked endpoint of this one (assigned by [createPair]). */
    private lateinit var peer: InMemoryDuelChannel

    private fun attachPeer(other: InMemoryDuelChannel) {
        check(!::peer.isInitialized) { "endpoint is already linked" }
        peer = other
    }

    init {
        require(capacity > 0) { "capacity must be positive, got $capacity" }
        require(fragmentBytes > 0) { "fragment size must be positive, got $fragmentBytes" }
    }

    /** True when this endpoint was closed (reader and writer canceled). */
    var isClosed: Boolean = false
        private set

    /** True when the peer endpoint was closed (drain-then-EOF). */
    var isPeerClosed: Boolean = false
        private set

    /** Fragments currently pending in the inbound queue (pressure tests). */
    val pendingFragments: Int
        get() = inbox.size

    /** Bytes currently pending in the inbound queue. */
    val pendingBytes: Int
        get() = inbox.sumOf { it.size }

    override fun read(maxBytes: Int): ByteArray? {
        require(maxBytes > 0) { "maxBytes must be positive, got $maxBytes" }
        // Close cancels the reader: no more data, ever.
        if (isClosed) return null
        if (inbox.isEmpty()) {
            // End of stream once the peer closed and everything drained.
            return if (isPeerClosed) null else EMPTY
        }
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
        if (isClosed) throw DuelChannelClosedException("channel is closed; writes are canceled")
        if (peer.isClosed) throw DuelChannelClosedException("peer channel is closed; writes are canceled")
        val fragments = fragment(bytes)
        // One bounded queue per channel: the overflow is reported before
        // anything is enqueued, so a full queue never loses or hides data.
        if (peer.inbox.size + fragments.size > peer.capacity) {
            throw DuelChannelOverflowException(
                "write queue is full: ${fragments.size} fragment(s) would exceed the " +
                    "capacity of ${peer.capacity} (pending: ${peer.pendingBytes} bytes)",
            )
        }
        fragments.forEach { peer.inbox.addLast(it) }
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        inbox.clear() // this endpoint's reader is canceled: pending data is dropped
        peer.isPeerClosed = true // peer drains in-flight frames, then EOF; its writes are canceled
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

    companion object {

        /**
         * Default fragment size: 512 bytes, so any valid v1 frame
         * (payload of at most 16 KiB plus the 4-byte prefix, i.e. at
         * most 33 fragments) fits in an **empty** bounded queue of
         * [DEFAULT_CAPACITY] fragments — a single legal frame can
         * never be rejected by an idle queue. Tests that need finer
         * fragmentation pass a smaller size to [createPair].
         */
        const val DEFAULT_FRAGMENT_BYTES: Int = 512

        /** Default capacity of the bounded write queue, in fragments. */
        const val DEFAULT_CAPACITY: Int = 64

        private val EMPTY = ByteArray(0)

        /**
         * Creates the two linked endpoints of one in-memory channel.
         * What endpoint 1 writes arrives (fragmented) at endpoint 2 and
         * vice versa.
         */
        fun createPair(
            capacity: Int = DEFAULT_CAPACITY,
            fragmentBytes: Int = DEFAULT_FRAGMENT_BYTES,
        ): Pair<InMemoryDuelChannel, InMemoryDuelChannel> {
            val first = InMemoryDuelChannel(ArrayDeque(), capacity, fragmentBytes)
            val second = InMemoryDuelChannel(ArrayDeque(), capacity, fragmentBytes)
            first.attachPeer(second)
            second.attachPeer(first)
            return first to second
        }
    }
}