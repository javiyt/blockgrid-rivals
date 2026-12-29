package dev.javiyt.blockgridrivals.engine.campaign

import dev.javiyt.blockgridrivals.engine.PieceId

/**
 * Pure reader of the campaign (docs/tasks/T12.md, point 1): text in,
 * validated data out. There is no I/O here (docs/ARCHITECTURE.md: `:engine`
 * is pure); the app layer reads the asset and injects the text, and the
 * tests inject reproducible fixtures.
 *
 * [parseCampaign] never throws on content: JSON syntax errors and
 * validation failures return [CampaignLoadResult.Failure] whose errors
 * carry the level ID and the field (point 3 of the sheet). The JSON parser
 * is a minimal private scanner (no third-party dependency in `:engine`);
 * it accepts the JSON subset used by content/campaign.json — objects,
 * arrays, strings, integers, booleans, null and whitespace — with a
 * nesting-depth guard, and rejects everything else cleanly.
 *
 * Validation is structural (docs/tasks/T12.md, point 2): supported
 * version, chapters 1–3, unique non-empty IDs, 8×8 geometry with the
 * symbols `. X *`, non-empty batches of exactly three piece indices in
 * the catalog range 0–11, non-negative thresholds that are not both zero,
 * `goalGems` within the gems available on the board, and no initially
 * complete row or column. The exact size of the included campaign
 * (24 levels, three chapters of eight, L01–L24) is pinned by the test of
 * the real file, not by the loader, so future content can reuse and extend
 * the catalog without touching the reader.
 */
fun parseCampaign(text: String): CampaignLoadResult =
    try {
        validateCampaign(MiniJson.parse(text))
    } catch (e: JsonSyntaxException) {
        CampaignLoadResult.Failure(
            listOf(CampaignError(null, "json", e.message ?: "malformed JSON")),
        )
    } catch (e: Exception) {
        // Defense in depth: the sealed contract promises no exception for
        // any content, so unexpected failures also become a Failure.
        CampaignLoadResult.Failure(
            listOf(CampaignError(null, "json", "unreadable campaign: ${e.message}")),
        )
    }

/** Raised by [MiniJson] on malformed JSON; [parseCampaign] converts it into a Failure. */
internal class JsonSyntaxException(message: String) : Exception(message)

/**
 * Minimal JSON scanner for the campaign subset. Produces
 * `Map<String, Any?>`, `List<Any?>`, `String`, `Long`, `Double`,
 * `Boolean` or `null`; iterative where possible and guarded against
 * unbounded recursion (the real data nests at most four levels).
 */
private object MiniJson {

    /** Maximum nesting depth accepted; the included campaign uses ≤ 4. */
    private const val MAX_DEPTH = 32

    /** Parses [text]; throws [JsonSyntaxException] on any syntax problem. */
    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.readValue(0)
        parser.skipWhitespace()
        if (!parser.atEnd()) throw parser.error("trailing content after the JSON value")
        return value
    }

    private class Parser(private val text: String) {

        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun error(detail: String): JsonSyntaxException =
            JsonSyntaxException("$detail at offset $pos")

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\r\n") pos++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw error("nesting deeper than $MAX_DEPTH levels")
            skipWhitespace()
            if (atEnd()) throw error("unexpected end of input")
            return when (val c = text[pos]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> if (c == '-' || c.isDigit()) readNumber() else throw error("unexpected character '$c'")
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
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
                result[name] = readValue(depth + 1)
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

        private fun readArray(depth: Int): List<Any?> {
            pos++ // '['
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (!atEnd() && text[pos] == ']') {
                pos++
                return result
            }
            while (true) {
                result.add(readValue(depth + 1))
                skipWhitespace()
                when {
                    atEnd() -> throw error("unexpected end of input inside an array")
                    text[pos] == ',' -> pos++
                    text[pos] == ']' -> {
                        pos++
                        return result
                    }
                    else -> throw error("expected ',' or ']' inside an array")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening '"'
            val builder = StringBuilder()
            while (true) {
                if (atEnd()) throw error("unterminated string")
                when (val c = text[pos++]) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        if (atEnd()) throw error("unterminated escape")
                        when (val e = text[pos++]) {
                            '"', '\\', '/' -> builder.append(e)
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) throw error("truncated \\u escape")
                                val hex = text.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: throw error("invalid \\u escape '$hex'")
                                builder.append(code.toChar())
                                pos += 4
                            }
                            else -> throw error("invalid escape '\\$e'")
                        }
                    }
                    else -> {
                        if (c < ' ') throw error("unescaped control character in a string")
                        builder.append(c)
                    }
                }
            }
        }

        private fun readNumber(): Any {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            if (atEnd() || !text[pos].isDigit()) throw error("expected a digit in a number")
            while (!atEnd() && text[pos].isDigit()) pos++
            var floating = false
            if (!atEnd() && text[pos] == '.') {
                floating = true
                pos++
                if (atEnd() || !text[pos].isDigit()) throw error("expected a digit after '.'")
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                floating = true
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                if (atEnd() || !text[pos].isDigit()) throw error("expected a digit in the exponent")
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            val token = text.substring(start, pos)
            return if (floating) {
                token.toDoubleOrNull() ?: throw error("invalid number '$token'")
            } else {
                token.toLongOrNull() ?: throw error("integer out of range '$token'")
            }
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (!text.startsWith(literal, pos)) throw error("expected '$literal'")
            pos += literal.length
            return value
        }
    }
}

// Validation limits of the campaign schema (docs/RULES.md «Included
// campaign» and docs/tasks/T12.md, point 2).

private const val SUPPORTED_VERSION = 1
private const val MIN_CHAPTER = 1
private const val MAX_CHAPTER = 3
private const val BOARD_SIZE = 8
private const val BOARD_SYMBOLS = ".X*"
private const val TRAY_SLOTS = 3

/** Validates the parsed document and collects every error found. */
@Suppress("UNCHECKED_CAST")
private fun validateCampaign(root: Any?): CampaignLoadResult {
    val errors = mutableListOf<CampaignError>()

    val doc = root as? Map<String, Any?>
        ?: return CampaignLoadResult.Failure(
            listOf(CampaignError(null, "json", "the campaign root must be a JSON object")),
        )

    // version: present and supported.
    val version = intOf(doc["version"])
    when {
        version == null -> errors += CampaignError(
            null, "version", "missing or non-integer version; supported version is $SUPPORTED_VERSION",
        )
        version != SUPPORTED_VERSION -> errors += CampaignError(
            null, "version", "unsupported version $version; supported version is $SUPPORTED_VERSION",
        )
    }

    // shapes: list of strings, in the contractual order of the catalog.
    val shapesRaw = doc["shapes"]
    val shapes: List<String> = when {
        shapesRaw == null -> {
            errors += CampaignError(null, "shapes", "missing shapes list")
            emptyList()
        }
        shapesRaw !is List<*> -> {
            errors += CampaignError(null, "shapes", "shapes must be a JSON array")
            emptyList()
        }
        else -> {
            val bad = shapesRaw.indices.firstOrNull { shapesRaw[it] !is String }
            if (bad != null) {
                errors += CampaignError(null, "shapes[$bad]", "shape entry at $bad must be a string")
                emptyList()
            } else {
                shapesRaw.map { it as String }
            }
        }
    }

    // levels: list of level objects.
    val levelsRaw = doc["levels"]
    if (levelsRaw == null) {
        errors += CampaignError(null, "levels", "missing levels list")
        return CampaignLoadResult.Failure(errors)
    }
    if (levelsRaw !is List<*>) {
        errors += CampaignError(null, "levels", "levels must be a JSON array")
        return CampaignLoadResult.Failure(errors)
    }

    val seenIds = mutableSetOf<String>()
    val levels = mutableListOf<CampaignLevel>()
    levelsRaw.forEachIndexed { index, entry ->
        val levelErrors = mutableListOf<CampaignError>()
        val level = validateLevel(entry as? Map<String, Any?>, index, shapes, seenIds, levelErrors)
        errors += levelErrors
        if (level != null) levels += level
    }

    return if (errors.isEmpty()) {
        CampaignLoadResult.Success(Campaign(version!!, shapes, levels))
    } else {
        CampaignLoadResult.Failure(errors)
    }
}

/**
 * Validates one level entry and returns it when every check passes; the
 * errors carry the level ID (when known) and the field, following the
 * syntax documented in [CampaignError].
 */
private fun validateLevel(
    entry: Map<String, Any?>?,
    index: Int,
    shapes: List<String>,
    seenIds: MutableSet<String>,
    errors: MutableList<CampaignError>,
): CampaignLevel? {
    if (entry == null) {
        errors += CampaignError(null, "levels[$index]", "level entries must be JSON objects")
        return null
    }

    // id: present, non-empty string, unique across the campaign.
    val id: String? = when (val raw = entry["id"]) {
        null -> {
            errors += CampaignError(null, "id", "missing level id at position $index")
            null
        }
        !is String -> {
            errors += CampaignError(null, "id", "level id at position $index must be a string")
            null
        }
        "" -> {
            errors += CampaignError(null, "id", "level id at position $index must not be empty")
            null
        }
        else -> {
            if (!seenIds.add(raw)) {
                errors += CampaignError(raw, "id", "repeated level id '$raw'")
            }
            raw
        }
    }

    // chapter: integer within 1..3.
    val chapter = intOf(entry["chapter"])
    if (chapter == null) {
        errors += CampaignError(id, "chapter", "missing or non-integer chapter")
    } else if (chapter !in MIN_CHAPTER..MAX_CHAPTER) {
        errors += CampaignError(id, "chapter", "chapter $chapter outside $MIN_CHAPTER..$MAX_CHAPTER")
    }

    // board: eight rows of eight characters from `. X *`, with no
    // initially complete row or column.
    val board = validateBoard(entry["board"], id, errors)

    // trays: non-empty list of batches, each a triple of piece indices
    // within the catalog range (0–11) and the shapes list.
    val trays = validateTrays(entry["trays"], shapes, id, errors)

    // goalLines / goalGems: non-negative integers, not both zero, and the
    // gem goal within the gems available on the board.
    val goalLines = intOf(entry["goalLines"])
    if (goalLines == null) {
        errors += CampaignError(id, "goalLines", "missing or non-integer goalLines")
    } else if (goalLines < 0) {
        errors += CampaignError(id, "goalLines", "goalLines $goalLines must not be negative")
    }

    val goalGems = intOf(entry["goalGems"])
    if (goalGems == null) {
        errors += CampaignError(id, "goalGems", "missing or non-integer goalGems")
    } else if (goalGems < 0) {
        errors += CampaignError(id, "goalGems", "goalGems $goalGems must not be negative")
    }

    if (goalLines != null && goalGems != null && goalLines == 0 && goalGems == 0) {
        errors += CampaignError(
            id, "goals",
            "goalLines and goalGems cannot both be zero: a level needs at least one goal",
        )
    }

    if (goalGems != null && goalGems >= 0 && board != null) {
        val availableGems = board.sumOf { row -> row.count { it == '*' } }
        if (goalGems > availableGems) {
            errors += CampaignError(
                id, "goalGems",
                "goalGems $goalGems exceeds the $availableGems gems available on the board",
            )
        }
    }

    // Any error invalidates the level: the caller keeps the errors and
    // does not add a half-validated level to the campaign.
    if (errors.isNotEmpty()) return null
    if (id == null || chapter == null || board == null || trays == null || goalLines == null || goalGems == null) {
        return null
    }
    return CampaignLevel(
        id = id,
        chapter = chapter,
        board = board,
        trays = trays,
        goalLines = goalLines,
        goalGems = goalGems,
    )
}

/** Validates the board geometry and the initial completeness; returns the rows when valid. */
private fun validateBoard(raw: Any?, id: String?, errors: MutableList<CampaignError>): List<String>? {
    if (raw == null) {
        errors += CampaignError(id, "board", "missing board")
        return null
    }
    if (raw !is List<*>) {
        errors += CampaignError(id, "board", "board must be a JSON array")
        return null
    }
    if (raw.size != BOARD_SIZE) {
        errors += CampaignError(
            id, "board", "board must have $BOARD_SIZE rows, found ${raw.size}",
        )
        return null
    }

    val rows = ArrayList<String>(BOARD_SIZE)
    var geometryValid = true
    raw.forEachIndexed { r, rowRaw ->
        if (rowRaw !is String) {
            errors += CampaignError(id, "board[$r]", "row $r must be a string")
            geometryValid = false
            return@forEachIndexed
        }
        if (rowRaw.length != BOARD_SIZE) {
            errors += CampaignError(
                id, "board[$r]", "row $r must have $BOARD_SIZE characters, found ${rowRaw.length}",
            )
            geometryValid = false
            return@forEachIndexed
        }
        val badColumn = rowRaw.indices.firstOrNull { rowRaw[it] !in BOARD_SYMBOLS }
        if (badColumn != null) {
            errors += CampaignError(
                id, "board[$r]",
                "row $r has invalid symbol '${rowRaw[badColumn]}' at column $badColumn; allowed symbols are `. X *`",
            )
            geometryValid = false
            return@forEachIndexed
        }
        rows += rowRaw
    }
    if (!geometryValid || rows.size != BOARD_SIZE) return null

    // docs/tasks/T12.md, point 2: reject initially complete lines. A line
    // is complete when it has no free cell.
    rows.forEachIndexed { r, row ->
        if (!row.contains('.')) {
            errors += CampaignError(id, "board[$r]", "row $r is initially complete")
        }
    }
    for (c in 0 until BOARD_SIZE) {
        if (rows.none { it[c] == '.' }) {
            errors += CampaignError(id, "board", "column $c is initially complete")
        }
    }
    return rows
}

/** Validates the trays; returns the batches as [PieceId] when valid. */
private fun validateTrays(
    raw: Any?,
    shapes: List<String>,
    id: String?,
    errors: MutableList<CampaignError>,
): List<List<PieceId>>? {
    if (raw == null) {
        errors += CampaignError(id, "trays", "missing trays")
        return null
    }
    if (raw !is List<*>) {
        errors += CampaignError(id, "trays", "trays must be a JSON array")
        return null
    }
    if (raw.isEmpty()) {
        errors += CampaignError(id, "trays", "a level needs at least one batch")
        return null
    }

    val batches = ArrayList<List<PieceId>>(raw.size)
    raw.forEachIndexed { b, batchRaw ->
        if (batchRaw !is List<*>) {
            errors += CampaignError(id, "trays[$b]", "batch $b must be a JSON array")
            return@forEachIndexed
        }
        if (batchRaw.size != TRAY_SLOTS) {
            errors += CampaignError(
                id, "trays[$b]", "batch $b must have exactly $TRAY_SLOTS slots, found ${batchRaw.size}",
            )
            return@forEachIndexed
        }
        val indices = ArrayList<PieceId>(TRAY_SLOTS)
        var batchValid = true
        batchRaw.forEachIndexed { s, indexRaw ->
            val index = intOf(indexRaw)
            when {
                index == null -> {
                    errors += CampaignError(id, "trays[$b][$s]", "piece index at slot $s must be an integer")
                    batchValid = false
                }
                index !in PieceId.MIN_ID..PieceId.MAX_ID -> {
                    errors += CampaignError(
                        id, "trays[$b][$s]",
                        "piece index $index outside catalog range ${PieceId.MIN_ID}..${PieceId.MAX_ID}",
                    )
                    batchValid = false
                }
                shapes.isNotEmpty() && index >= shapes.size -> {
                    errors += CampaignError(
                        id, "trays[$b][$s]",
                        "piece index $index outside the shapes list (${shapes.size} entries)",
                    )
                    batchValid = false
                }
                else -> indices += PieceId.of(index)
            }
        }
        if (batchValid) batches += indices
    }
    return batches.ifEmpty { null }
}

/** Integer value of a parsed JSON number within the Int range, else null. */
private fun intOf(value: Any?): Int? =
    (value as? Long)?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()