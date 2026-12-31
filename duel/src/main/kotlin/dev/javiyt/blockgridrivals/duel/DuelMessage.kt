package dev.javiyt.blockgridrivals.duel

import java.security.MessageDigest

/**
 * The v1 messages of the duel protocol (docs/tasks/T31.md point 1,
 * docs/DUELS.md «Protocol v1»). Each message is a flat JSON object
 * with a type tag `t`; [DuelMessageCodec] encodes and decodes them
 * with a private bounded scanner that rejects unknown types, unknown
 * fields, impossible values and any nested structure — arbitrary
 * objects are never deserialized (docs/DUELS.md: «Do not deserialize
 * arbitrary objects»).
 *
 * Message map (docs/DUELS.md «Protocol v1»):
 *
 * | Messages | Behavior here |
 * |---|---|
 * | [HELLO], [ACCEPT], [REJECT] | negotiate version and roles; the identity is bound to the admitted channel ([DuelSession]) |
 * | [OFFER], [READY], [START] | propose the challenge, confirm the same fingerprint, launch a single start; a changed proposal clears both readies ([DuelSession]) |
 * | [MOVE], [ACK] | move with round, player, sequence from 1, slot 0–2, row/column 0–7; confirm the largest applied prefix per player |
 * | [PING], [PONG], [RESUME] | **vocabulary reserved for T35** (docs/tasks/T35.md owns heartbeats, loss detection and recovery); [DuelSession] accepts the types without recovery behavior |
 * | [FINISH], [RESULT], [RESULT_ACK] | verify the end of a board, resolve the duel and compare the canonical result before presenting it as confirmed ([DuelSession]) |
 * | [REMATCH], [FORFEIT], [LEAVE] | another game (out of T31 scope), an express surrender or a room close outside the game |
 */

/** One v1 protocol message. */
sealed class DuelMessage {

    /**
     * Opens a negotiation and states the sender's protocol version
     * ([DUEL_PROTOCOL_VERSION] for v1 rooms).
     */
    data class Hello(val protocolVersion: Int) : DuelMessage()

    /** Accepts a [Hello] of a compatible version. */
    data class Accept(val protocolVersion: Int) : DuelMessage()

    /** Refuses a negotiation; [reason] is a short machine-readable cause. */
    data class Reject(val reason: String) : DuelMessage()

    /**
     * Proposes the challenge of [roundId]: [fingerprint] is the SHA-256
     * of the canonical bytes ([ChallengeSpec.fingerprint]) and
     * [protocolVersion] the version the proposal speaks. The joiner
     * rejects any other fingerprint before readying (consistency check,
     * not authentication — docs/DUELS.md «Canonical challenge bytes»).
     */
    data class Offer(
        val roundId: String,
        val fingerprint: String,
        val protocolVersion: Int,
    ) : DuelMessage()

    /** Confirms the sender accepts the offered proposal of [roundId]. */
    data class Ready(val roundId: String) : DuelMessage()

    /** Launches the single start of the round [roundId]. */
    data class Start(val roundId: String) : DuelMessage()

    /**
     * One move towards the rival mirror; the five contractual fields
     * of [MoveEvent] and nothing else (no points, no screenshots, no
     * finger positions).
     */
    data class Move(
        val player: DuelPlayer,
        val roundId: String,
        val sequence: Long,
        val slot: Int,
        val row: Int,
        val column: Int,
    ) : DuelMessage()

    /**
     * Confirms the largest applied prefix of [player] in [roundId]
     * (docs/DUELS.md: «Confirm the largest applied prefix per
     * player»); a duplicate is acknowledged without reapplying.
     */
    data class Ack(val player: DuelPlayer, val roundId: String, val prefix: Long) : DuelMessage()

    /** The sender's board of [roundId] reached its end. */
    data class Finish(val roundId: String) : DuelMessage()

    /**
     * The canonical result of the duel: the resolved summary
     * ([DuelResult] fields) plus the two engine-derived scores and the
     * fingerprints of both histories (docs/DUELS.md: «The close
     * includes both last numbers and the fingerprints of the
     * histories»). [abandoned] carries an express surrender when the
     * result comes from a [Forfeit].
     */
    data class Result(
        val roundId: String,
        val outcome: DuelOutcome,
        val reason: DuelReason,
        val winner: DuelPlayer?,
        val abandoned: DuelPlayer?,
        val pointsA: Long,
        val pointsB: Long,
        val historyA: String,
        val historyB: String,
    ) : DuelMessage()

    /**
     * Acknowledges a [Result]; [confirmed] is `false` when the
     * receiver's canonical result does not match (the duel is then
     * never presented as confirmed — «without adjudicating by
     * silence»).
     */
    data class ResultAck(val roundId: String, val confirmed: Boolean) : DuelMessage()

    /** Express surrender of [player] during the game. */
    data class Forfeit(val player: DuelPlayer) : DuelMessage()

    /** Closes the room outside the game. */
    data object Leave : DuelMessage()

    // ----------------------------------------------------------------
    // Vocabulary reserved for T35 (docs/tasks/T35.md): the types exist
    // in v1 but carry no recovery behavior in T31.
    // ----------------------------------------------------------------

    /** Liveness probe (behavior: T35). */
    data object Ping : DuelMessage()

    /** Liveness answer (behavior: T35). */
    data object Pong : DuelMessage()

    /**
     * Resumption request exchanging the last acknowledged prefixes
     * (behavior: T35; T31 only reserves the vocabulary).
     */
    data class Resume(val roundId: String, val lastAckA: Long, val lastAckB: Long) : DuelMessage()
}

/** Raised by [DuelMessageCodec] on a malformed or impossible message. */
class DuelMessageException(message: String) : Exception(message)

/**
 * Codec of [DuelMessage]: hand-written JSON encoding plus a private
 * strict scanner for the flat-object subset the protocol uses. The
 * scanner bounds the input size (a frame never exceeds
 * [DuelFrameCodec.MAX_FRAME_BYTES]), accepts at most one nesting level
 * (the top-level object) and rejects nested objects/arrays, floating
 * point numbers, unknown types, unknown fields, missing fields and
 * wrong value types — an impossible field fails the decode instead of
 * touching any state (docs/DUELS.md: «Reject ... impossible fields»).
 */
object DuelMessageCodec {

    /** Maximum payload size accepted by the decoder (16 KiB, one frame). */
    const val MAX_MESSAGE_BYTES: Int = DuelFrameCodec.MAX_FRAME_BYTES

    /** Encodes [message] into its UTF-8 JSON payload (no frame prefix). */
    fun encode(message: DuelMessage): ByteArray = render(message).toByteArray(Charsets.UTF_8)

    /** Encodes [message] into its JSON text (test helper). */
    fun encodeText(message: DuelMessage): String = render(message)

    /** Decodes one payload into a message; fails on any violation. */
    fun decode(payload: ByteArray): DuelMessage {
        if (payload.size > MAX_MESSAGE_BYTES) {
            throw DuelMessageException("payload of ${payload.size} bytes exceeds $MAX_MESSAGE_BYTES")
        }
        val text = payload.toString(Charsets.UTF_8)
        val fields = parseObject(text)
        return fromFields(fields)
    }

    // ----------------------------------------------------------------
    // Rendering (encoding).
    // ----------------------------------------------------------------

    private fun render(message: DuelMessage): String = buildString {
        append('{')
        when (message) {
            is DuelMessage.Hello -> fields("t" to "\"HELLO\"", "v" to message.protocolVersion.toString())
            is DuelMessage.Accept -> fields("t" to "\"ACCEPT\"", "v" to message.protocolVersion.toString())
            is DuelMessage.Reject -> fields("t" to "\"REJECT\"", "reason" to jsonString(message.reason))
            is DuelMessage.Offer -> fields(
                "t" to "\"OFFER\"",
                "round" to jsonString(message.roundId),
                "fp" to jsonString(message.fingerprint),
                "v" to message.protocolVersion.toString(),
            )
            is DuelMessage.Ready -> fields("t" to "\"READY\"", "round" to jsonString(message.roundId))
            is DuelMessage.Start -> fields("t" to "\"START\"", "round" to jsonString(message.roundId))
            is DuelMessage.Move -> fields(
                "t" to "\"MOVE\"",
                "player" to jsonString(message.player.name),
                "round" to jsonString(message.roundId),
                "seq" to message.sequence.toString(),
                "slot" to message.slot.toString(),
                "row" to message.row.toString(),
                "col" to message.column.toString(),
            )
            is DuelMessage.Ack -> fields(
                "t" to "\"ACK\"",
                "player" to jsonString(message.player.name),
                "round" to jsonString(message.roundId),
                "prefix" to message.prefix.toString(),
            )
            is DuelMessage.Finish -> fields("t" to "\"FINISH\"", "round" to jsonString(message.roundId))
            is DuelMessage.Result -> fields(
                "t" to "\"RESULT\"",
                "round" to jsonString(message.roundId),
                "outcome" to jsonString(message.outcome.name),
                "reason" to jsonString(message.reason.name),
                "winner" to nullablePlayer(message.winner),
                "abandoned" to nullablePlayer(message.abandoned),
                "pointsA" to message.pointsA.toString(),
                "pointsB" to message.pointsB.toString(),
                "historyA" to jsonString(message.historyA),
                "historyB" to jsonString(message.historyB),
            )
            is DuelMessage.ResultAck -> fields(
                "t" to "\"RESULT_ACK\"",
                "round" to jsonString(message.roundId),
                "confirmed" to message.confirmed.toString(),
            )
            is DuelMessage.Forfeit -> fields("t" to "\"FORFEIT\"", "player" to jsonString(message.player.name))
            is DuelMessage.Leave -> field("t" to "\"LEAVE\"")
            is DuelMessage.Ping -> field("t" to "\"PING\"")
            is DuelMessage.Pong -> field("t" to "\"PONG\"")
            is DuelMessage.Resume -> fields(
                "t" to "\"RESUME\"",
                "round" to jsonString(message.roundId),
                "lastAckA" to message.lastAckA.toString(),
                "lastAckB" to message.lastAckB.toString(),
            )
        }
        append('}')
    }

    private fun StringBuilder.field(first: Pair<String, String>) {
        append(jsonString(first.first)).append(':').append(first.second)
    }

    private fun StringBuilder.fields(vararg entries: Pair<String, String>) {
        entries.forEachIndexed { index, entry ->
            if (index > 0) append(',')
            append(jsonString(entry.first)).append(':').append(entry.second)
        }
    }

    private fun nullablePlayer(player: DuelPlayer?): String =
        if (player == null) "null" else jsonString(player.name)

    /** Minimal JSON string escaping (the protocol content is ASCII-safe anyway). */
    private fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\u0008' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c < ' ') {
                    append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }

    // ----------------------------------------------------------------
    // Parsing (decoding): flat objects only, strict field contract.
    // ----------------------------------------------------------------

    private fun parseObject(text: String): Map<String, Any?> {
        val parser = Parser(text)
        val value = parser.readValue()
        parser.skipWhitespace()
        if (!parser.atEnd()) throw parser.error("trailing content after the JSON value")
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?> ?: throw DuelMessageException("expected a JSON object")
    }

    private class Parser(private val text: String) {

        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun error(detail: String): DuelMessageException =
            DuelMessageException("$detail at offset $pos")

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\r\n") pos++
        }

        /** Parses one value; nesting deeper than the top-level object is rejected. */
        fun readValue(): Any? {
            skipWhitespace()
            if (atEnd()) throw error("unexpected end of input")
            return when (val c = text[pos]) {
                '{' -> readObject()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> if (c == '-' || c.isDigit()) readInteger() else throw error("unexpected character '$c'")
            }
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!atEnd() && text[pos] == '}') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[pos] != '"') throw error("expected a quoted member name")
                val name = readString()
                skipWhitespace()
                if (atEnd() || text[pos] != ':') throw error("expected ':' after member name '$name'")
                pos++
                val value = readValue()
                // Bounded scanner: no nested structures beyond the top level.
                if (value is Map<*, *> || value is List<*>) {
                    throw error("nested structures are not part of the message subset")
                }
                result[name] = value
                skipWhitespace()
                when {
                    atEnd() -> throw error("unexpected end of input inside an object")
                    text[pos] == ',' -> pos++
                    text[pos] == '}' -> {
                        pos++
                        return result
                    }
                    else -> throw error("expected ',' or '}' inside an object")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening '"'
            val out = StringBuilder()
            while (true) {
                if (atEnd()) throw error("unterminated string")
                when (val c = text[pos]) {
                    '"' -> {
                        pos++
                        return out.toString()
                    }
                    '\\' -> {
                        pos++
                        if (atEnd()) throw error("unterminated escape")
                        when (val e = text[pos]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\u0008')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 >= text.length) throw error("truncated unicode escape")
                                val hex = text.substring(pos + 1, pos + 5)
                                val code = hex.toIntOrNull(16) ?: throw error("invalid unicode escape '\\u$hex'")
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> throw error("invalid escape '\\$e'")
                        }
                        pos++
                    }
                    else -> {
                        if (c < ' ') throw error("unescaped control character in string")
                        out.append(c)
                        pos++
                    }
                }
            }
        }

        /** Integers only: the protocol carries no floating point values. */
        private fun readInteger(): Long {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            if (atEnd() || !text[pos].isDigit()) throw error("expected an integer")
            while (!atEnd() && text[pos].isDigit()) pos++
            if (!atEnd() && (text[pos] == '.' || text[pos] == 'e' || text[pos] == 'E')) {
                throw error("floating point numbers are not part of the message subset")
            }
            return text.substring(start, pos).toLongOrNull() ?: throw error("integer out of range")
        }

        private fun <T> readLiteral(literal: String, value: T): T {
            if (!text.startsWith(literal, pos)) throw error("expected '$literal'")
            pos += literal.length
            return value
        }
    }

    // ----------------------------------------------------------------
    // Field contract: every message type declares its exact fields.
    // ----------------------------------------------------------------

    private fun fromFields(fields: Map<String, Any?>): DuelMessage {
        val type = requireString(fields, "t")
        // Impossible fields: the type must be known and carry exactly
        // its declared fields (no unknown field travels silently).
        val allowed = knownKeys[type]
            ?: throw DuelMessageException("unknown message type '$type'")
        val extra = fields.keys - allowed
        if (extra.isNotEmpty()) {
            throw DuelMessageException("unknown fields ${extra.sorted()} for message type '$type'")
        }
        return when (type) {
            "HELLO" -> DuelMessage.Hello(requireInt(fields, "v"))
            "ACCEPT" -> DuelMessage.Accept(requireInt(fields, "v"))
            "REJECT" -> DuelMessage.Reject(requireString(fields, "reason"))
            "OFFER" -> DuelMessage.Offer(
                roundId = requireString(fields, "round"),
                fingerprint = requireString(fields, "fp"),
                protocolVersion = requireInt(fields, "v"),
            )
            "READY" -> DuelMessage.Ready(requireString(fields, "round"))
            "START" -> DuelMessage.Start(requireString(fields, "round"))
            "MOVE" -> DuelMessage.Move(
                player = requirePlayer(fields, "player"),
                roundId = requireString(fields, "round"),
                sequence = requireLong(fields, "seq"),
                slot = requireInt(fields, "slot"),
                row = requireInt(fields, "row"),
                column = requireInt(fields, "col"),
            )
            "ACK" -> DuelMessage.Ack(
                player = requirePlayer(fields, "player"),
                roundId = requireString(fields, "round"),
                prefix = requireLong(fields, "prefix"),
            )
            "FINISH" -> DuelMessage.Finish(requireString(fields, "round"))
            "RESULT" -> DuelMessage.Result(
                roundId = requireString(fields, "round"),
                outcome = requireEnum<DuelOutcome>(fields, "outcome"),
                reason = requireEnum<DuelReason>(fields, "reason"),
                winner = requireNullablePlayer(fields, "winner"),
                abandoned = requireNullablePlayer(fields, "abandoned"),
                pointsA = requireLong(fields, "pointsA"),
                pointsB = requireLong(fields, "pointsB"),
                historyA = requireString(fields, "historyA"),
                historyB = requireString(fields, "historyB"),
            )
            "RESULT_ACK" -> DuelMessage.ResultAck(
                roundId = requireString(fields, "round"),
                confirmed = requireBoolean(fields, "confirmed"),
            )
            "FORFEIT" -> DuelMessage.Forfeit(requirePlayer(fields, "player"))
            "LEAVE" -> DuelMessage.Leave
            "PING" -> DuelMessage.Ping
            "PONG" -> DuelMessage.Pong
            "RESUME" -> DuelMessage.Resume(
                roundId = requireString(fields, "round"),
                lastAckA = requireLong(fields, "lastAckA"),
                lastAckB = requireLong(fields, "lastAckB"),
            )
            else -> throw DuelMessageException("unreachable type '$type'")
        }
    }

    private val knownKeys = mapOf(
        "HELLO" to setOf("t", "v"),
        "ACCEPT" to setOf("t", "v"),
        "REJECT" to setOf("t", "reason"),
        "OFFER" to setOf("t", "round", "fp", "v"),
        "READY" to setOf("t", "round"),
        "START" to setOf("t", "round"),
        "MOVE" to setOf("t", "player", "round", "seq", "slot", "row", "col"),
        "ACK" to setOf("t", "player", "round", "prefix"),
        "FINISH" to setOf("t", "round"),
        "RESULT" to setOf("t", "round", "outcome", "reason", "winner", "abandoned", "pointsA", "pointsB", "historyA", "historyB"),
        "RESULT_ACK" to setOf("t", "round", "confirmed"),
        "FORFEIT" to setOf("t", "player"),
        "LEAVE" to setOf("t"),
        "PING" to setOf("t"),
        "PONG" to setOf("t"),
        "RESUME" to setOf("t", "round", "lastAckA", "lastAckB"),
    )

    private fun requireString(fields: Map<String, Any?>, key: String): String {
        val value = fields[key] ?: throw DuelMessageException("missing field '$key'")
        if (value !is String) throw DuelMessageException("field '$key' must be a string, got ${describe(value)}")
        return value
    }

    private fun requireLong(fields: Map<String, Any?>, key: String): Long {
        val value = fields[key] ?: throw DuelMessageException("missing field '$key'")
        if (value !is Long) throw DuelMessageException("field '$key' must be an integer, got ${describe(value)}")
        return value
    }

    private fun requireInt(fields: Map<String, Any?>, key: String): Int {
        val value = requireLong(fields, key)
        if (value > Int.MAX_VALUE || value < Int.MIN_VALUE) {
            throw DuelMessageException("field '$key' = $value is outside the 32-bit range")
        }
        return value.toInt()
    }

    private fun requireBoolean(fields: Map<String, Any?>, key: String): Boolean {
        val value = fields[key] ?: throw DuelMessageException("missing field '$key'")
        if (value !is Boolean) throw DuelMessageException("field '$key' must be a boolean, got ${describe(value)}")
        return value
    }

    private fun requirePlayer(fields: Map<String, Any?>, key: String): DuelPlayer {
        val name = requireString(fields, key)
        return when (name) {
            "A" -> DuelPlayer.A
            "B" -> DuelPlayer.B
            else -> throw DuelMessageException("field '$key' must be 'A' or 'B', got '$name'")
        }
    }

    private fun requireNullablePlayer(fields: Map<String, Any?>, key: String): DuelPlayer? {
        // An explicit JSON null is a valid value (a draw has no
        // winner, an unfinished duel has no abandoner): only a
        // genuinely absent key is "missing field".
        if (!fields.containsKey(key)) throw DuelMessageException("missing field '$key'")
        val value = fields[key]
        if (value == null) return null
        return requirePlayer(fields, key)
    }

    private inline fun <reified T : Enum<T>> requireEnum(fields: Map<String, Any?>, key: String): T {
        val name = requireString(fields, key)
        return runCatching { enumValueOf<T>(name) }.getOrElse {
            throw DuelMessageException("field '$key' = '$name' is not a valid ${T::class.simpleName}")
        }
    }

    private fun describe(value: Any?): String = when (value) {
        null -> "null"
        is String -> "string '$value'"
        is Long -> "number $value"
        is Boolean -> "boolean $value"
        else -> value::class.simpleName ?: "value"
    }
}

/** SHA-256 hex of a history text (the fingerprints carried by [DuelMessage.Result]). */
internal fun duelSha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }