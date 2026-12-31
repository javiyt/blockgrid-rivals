package dev.javiyt.blockgridrivals.duel

/**
 * Bounded frame codec of the duel protocol (docs/tasks/T31.md point 1,
 * docs/DUELS.md «Protocol v1»): every frame is a **four-byte integer
 * length in network order (big-endian)** followed by the UTF-8 JSON
 * payload of at most [MAX_FRAME_BYTES] bytes (16 KiB).
 *
 * Design boundaries:
 *
 * - The size decision is taken **from the prefix alone, before any
 *   payload buffer is reserved**: a declared length of `0` or greater
 *   than [MAX_FRAME_BYTES] is rejected the moment the four prefix
 *   bytes are available, so an impossible frame can never make the
 *   decoder allocate unbounded memory (issue #31 acceptance criteria:
 *   «fail without reserving unlimited memory»).
 * - The decoder is incremental: frames may be delivered byte by byte
 *   or two (or more) concatenated frames may arrive in a single
 *   delivery; [feed] returns exactly the complete payloads, never a
 *   merged or lost frame.
 * - Truncated data is a hard failure: [endOfStream] reports a stream
 *   that ends in the middle of a payload, and once the codec has
 *   failed it stays failed — the partial buffer is discarded, so no
 *   partial state survives a rejection.
 * - Framing is pure: no I/O, no sockets, no clock (docs/DUELS.md keeps
 *   the transport separate; the real channel is T33+). The payload is
 *   opaque here — message semantics live in [DuelMessageCodec].
 */

/** Raised by [DuelFrameCodec] on a framing violation (zero size, excess, truncation). */
class DuelFrameException(message: String) : Exception(message)

/**
 * Incremental decoder/encoder of duel frames. One codec instance
 * decodes one inbound byte stream; [feed] accepts any chunking (one
 * byte at a time, whole frames, or several concatenated frames) and
 * returns the complete payloads in arrival order.
 *
 * After a failure the codec is permanently invalid: every further
 * [feed] or [endOfStream] throws [DuelFrameException] and no payload
 * buffer is ever reserved for a rejected frame.
 */
class DuelFrameCodec {

    /** Bytes received but not yet delivered as a complete frame. */
    private var buffer = ByteArray(0)

    /** True once a framing violation invalidated the codec. */
    var failed: Boolean = false
        private set

    /**
     * Appends [bytes] to the stream and returns the payloads of every
     * frame completed by this delivery. The four-byte prefix is
     * validated as soon as it is complete — **before** the payload is
     * awaited or copied — so a zero or excess length fails immediately
     * even when no payload bytes ever arrive.
     *
     * @throws DuelFrameException when the declared length is `0` or
     *   greater than [MAX_FRAME_BYTES], or when the codec already
     *   failed.
     */
    fun feed(bytes: ByteArray): List<ByteArray> {
        if (failed) {
            throw DuelFrameException("codec already failed; partial state was discarded")
        }
        buffer = concat(buffer, bytes)
        val frames = mutableListOf<ByteArray>()
        while (buffer.size >= LENGTH_PREFIX_BYTES) {
            val declared = readLengthBE(buffer, 0)
            if (declared < MIN_FRAME_BYTES || declared > MAX_FRAME_BYTES) {
                // Rejected from the prefix alone: the payload buffer is
                // never reserved for an impossible frame.
                fail("frame length $declared is outside [$MIN_FRAME_BYTES, $MAX_FRAME_BYTES]")
                throw DuelFrameException(lastError)
            }
            if (buffer.size < LENGTH_PREFIX_BYTES + declared) break // wait for more bytes
            val payload = buffer.copyOfRange(LENGTH_PREFIX_BYTES, LENGTH_PREFIX_BYTES + declared)
            buffer = buffer.copyOfRange(LENGTH_PREFIX_BYTES + declared, buffer.size)
            frames += payload
        }
        return frames
    }

    /**
     * Signals the end of the inbound stream. A stream that ends in the
     * middle of a payload is truncated data and fails the codec
     * (docs/DUELS.md: «Reject ... truncated data»).
     *
     * @throws DuelFrameException when leftover bytes remain or the
     *   codec already failed.
     */
    fun endOfStream() {
        if (failed) {
            throw DuelFrameException("codec already failed; partial state was discarded")
        }
        if (buffer.isNotEmpty()) {
            fail("truncated frame: ${buffer.size} byte(s) of payload never completed")
            throw DuelFrameException(lastError)
        }
    }

    private var lastError: String = ""

    private fun fail(detail: String) {
        failed = true
        lastError = detail
        buffer = ByteArray(0) // no partial state survives a rejection
    }

    companion object {

        /** Size of the length prefix, in bytes (docs/DUELS.md «Protocol v1»). */
        const val LENGTH_PREFIX_BYTES: Int = 4

        /**
         * Maximum payload size in bytes: 16 KiB (docs/DUELS.md
         * «Protocol v1»: «UTF-8 JSON of up to 16 KiB»).
         */
        const val MAX_FRAME_BYTES: Int = 16 * 1024

        /** A zero-size frame is rejected (docs/DUELS.md: «Reject zero size»). */
        const val MIN_FRAME_BYTES: Int = 1

        /**
         * Encodes [payload] into one framed wire image: big-endian
         * length prefix plus payload.
         *
         * @throws DuelFrameException when [payload] is empty or larger
         *   than [MAX_FRAME_BYTES].
         */
        fun encode(payload: ByteArray): ByteArray {
            if (payload.size !in MIN_FRAME_BYTES..MAX_FRAME_BYTES) {
                throw DuelFrameException(
                    "frame payload of ${payload.size} bytes is outside " +
                        "[$MIN_FRAME_BYTES, $MAX_FRAME_BYTES]",
                )
            }
            val out = ByteArray(LENGTH_PREFIX_BYTES + payload.size)
            val length = payload.size
            out[0] = ((length ushr 24) and 0xFF).toByte()
            out[1] = ((length ushr 16) and 0xFF).toByte()
            out[2] = ((length ushr 8) and 0xFF).toByte()
            out[3] = (length and 0xFF).toByte()
            System.arraycopy(payload, 0, out, LENGTH_PREFIX_BYTES, payload.size)
            return out
        }

        /** Reads a big-endian 4-byte integer at [offset]. */
        private fun readLengthBE(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)

        /** Concatenates two byte arrays (keeps the decoder pure and allocation-bounded). */
        private fun concat(a: ByteArray, b: ByteArray): ByteArray {
            val out = ByteArray(a.size + b.size)
            System.arraycopy(a, 0, out, 0, a.size)
            System.arraycopy(b, 0, out, a.size, b.size)
            return out
        }
    }
}