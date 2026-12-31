package dev.javiyt.blockgridrivals.duel

/**
 * Bidirectional byte channel of the duel protocol (docs/tasks/T31.md
 * point 1, docs/DUELS.md «Protocol v1»): «Use a bidirectional byte
 * channel with cancelable reads and writes.»
 *
 * Design boundaries:
 *
 * - The API is synchronous and cancelable: [read] and [write] never
 *   block the caller in this module's reference implementations, and
 *   [close] cancels both directions — a pending or subsequent read
 *   returns `null` (end of stream) and a write reports
 *   [DuelChannelClosedException]. I/O waits stay off the main thread
 *   when a real transport implements this interface (T33+).
 * - **A single bounded write queue per channel**: implementations
 *   buffer outbound bytes in one queue with a fixed capacity and
 *   report an overflow ([DuelChannelOverflowException]) instead of
 *   growing silently or dropping frames (docs/DUELS.md: «A single
 *   bounded write queue per channel»).
 * - The channel carries opaque bytes; framing is [DuelFrameCodec]'s
 *   job and message semantics [DuelMessageCodec]'s. No Android, no
 *   sockets, no clock in `:duel` (docs/ARCHITECTURE.md).
 */
interface DuelChannel {

    /**
     * Reads up to [maxBytes] bytes from the inbound stream. Returns
     * `null` when the stream is closed and drained (end of stream —
     * the read was canceled by [close]); an empty array means «no data
     * available right now, stream still open».
     */
    fun read(maxBytes: Int): ByteArray?

    /**
     * Writes [bytes] into the single bounded write queue of this
     * channel.
     *
     * @throws DuelChannelOverflowException when the queue is full (the
     *   overflow is reported, never silent nor unbounded).
     * @throws DuelChannelClosedException when the channel (or its
     *   peer) is closed.
     */
    fun write(bytes: ByteArray)

    /**
     * Cancels reader and writer: subsequent reads return `null` and
     * writes throw [DuelChannelClosedException]. Idempotent.
     */
    fun close()
}

/** Raised when a write hits a closed channel (reader/writer canceled). */
class DuelChannelClosedException(message: String) : Exception(message)

/** Raised when the bounded write queue of a channel overflows. */
class DuelChannelOverflowException(message: String) : Exception(message)