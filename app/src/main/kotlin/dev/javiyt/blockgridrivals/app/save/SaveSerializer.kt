package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE

/**
 * Result of [SaveSerializer.parse].
 *
 * `Invalid` covers malformed text (wrong keys, broken values, oversized
 * documents). It never covers semantic problems: a piece ID outside the
 * catalog or an impossible phase parses fine here and is classified by
 * [SaveValidator] instead, so the two stages have distinct jobs
 * (docs/tasks/T17.md sheet).
 */
sealed class ParseResult {
    data class Success(val document: SaveDocument) : ParseResult()
    data class Invalid(val reason: String) : ParseResult()
}

/**
 * Pure text codec for the versioned save document (docs/tasks/T17.md).
 *
 * The format is a deterministic, line-oriented `key=value` document with
 * `#` comment lines, chosen so a save file stays readable in tests and in
 * a debugger (the sheet asks for a readable example kept in tests). It is
 * deliberately not a general-purpose format: strict parsing rejects any
 * unknown key, duplicate key or malformed value, and the limits of
 * [SaveSchema] bound the work done on untrusted input.
 *
 * Serialization is deterministic: the same document always produces the
 * same bytes, which the round-trip tests rely on.
 */
object SaveSerializer {

    /** Renders [document] as a save file. Deterministic. */
    fun serialize(document: SaveDocument): String = buildString {
        appendLine(
            "# BlockGrid Rivals save — schema v${document.schemaVersion}, " +
                "rules v${document.rulesVersion}.",
        )
        appendLine("# Format and keys documented in docs/tasks/T17.md; '#' lines are comments.")
        appendLine("${SaveSchema.KEY_SCHEMA_VERSION}=${document.schemaVersion}")
        appendLine("${SaveSchema.KEY_RULES_VERSION}=${document.rulesVersion}")

        val session = document.session
        appendLine("${SaveSchema.KEY_MODE}=${session.mode.name}")
        appendLine("${SaveSchema.KEY_PHASE}=${session.phase.name}")
        appendLine("${SaveSchema.KEY_END_REASON}=${session.endReason.name}")
        appendLine("${SaveSchema.KEY_TURN}=${session.turn}")
        appendLine("${SaveSchema.KEY_POINTS}=${session.points}")
        appendLine("${SaveSchema.KEY_STREAK}=${session.streak}")
        appendLine("${SaveSchema.KEY_BOARD}=${session.board.joinToString("/")}")
        appendLine("${SaveSchema.KEY_SEED}=${session.seed}")
        appendLine("${SaveSchema.KEY_DEAL_STATE}=${session.dealState}")
        appendLine(
            "${SaveSchema.KEY_TRAY}=" +
                session.tray.joinToString(",") { id -> id?.toString() ?: SaveSchema.EMPTY },
        )

        session.campaign?.let { campaign ->
            appendLine("${SaveSchema.KEY_LEVEL_ID}=${campaign.levelId}")
            appendLine("${SaveSchema.KEY_CONTENT_VERSION}=${campaign.contentVersion}")
            appendLine(
                "${SaveSchema.KEY_TRAYS}=" +
                    if (campaign.trays.isEmpty()) {
                        SaveSchema.EMPTY
                    } else {
                        campaign.trays.joinToString("|") { batch -> batch.joinToString(",") }
                    },
            )
            appendLine("${SaveSchema.KEY_GOAL_LINES}=${campaign.goalLines}")
            appendLine("${SaveSchema.KEY_GOAL_GEMS}=${campaign.goalGems}")
            appendLine("${SaveSchema.KEY_BATCH_INDEX}=${campaign.batchIndex}")
            appendLine("${SaveSchema.KEY_LINES}=${campaign.lines}")
            appendLine("${SaveSchema.KEY_GEMS}=${campaign.gems}")
            appendLine(
                "${SaveSchema.KEY_REMAINING_GEMS}=" +
                    if (campaign.remainingGems.isEmpty()) {
                        SaveSchema.EMPTY
                    } else {
                        campaign.remainingGems.joinToString(";") { "${it.row},${it.column}" }
                    },
            )
        }

        appendLine(
            "${SaveSchema.KEY_UNLOCKS}=" +
                if (document.unlocks.isEmpty()) {
                    SaveSchema.EMPTY
                } else {
                    document.unlocks.joinToString(";") { entry ->
                        "${entry.levelId},${entry.completed},${entry.bestScore}"
                    }
                },
        )
        appendLine("${SaveSchema.KEY_RECORD}=${document.record}")

        document.preferences.toSortedMap().forEach { (key, value) ->
            appendLine("${SaveSchema.PREFIX_PREFERENCE}$key=$value")
        }
    }

    /**
     * Parses save file text into a [SaveDocument]. Never throws on malformed
     * content: it returns [ParseResult.Invalid] with a descriptive reason.
     */
    fun parse(text: String): ParseResult {
        if (text.length > SaveSchema.MAX_DOCUMENT_CHARS) {
            return ParseResult.Invalid(
                "document exceeds ${SaveSchema.MAX_DOCUMENT_CHARS} characters",
            )
        }
        val values = HashMap<String, String>()
        var lineCount = 0
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            lineCount++
            if (lineCount > SaveSchema.MAX_LINES) {
                return ParseResult.Invalid("document exceeds ${SaveSchema.MAX_LINES} lines")
            }
            val separator = line.indexOf('=')
            if (separator <= 0) {
                return ParseResult.Invalid("malformed line (expected key=value): $line")
            }
            val key = line.substring(0, separator).trim()
            val value = line.substring(separator + 1).trim()
            if (key.isEmpty()) {
                return ParseResult.Invalid("malformed line (empty key): $line")
            }
            if (value.length > SaveSchema.MAX_VALUE_CHARS) {
                return ParseResult.Invalid("value of $key exceeds ${SaveSchema.MAX_VALUE_CHARS} characters")
            }
            if (!isKnownKey(key)) {
                return ParseResult.Invalid("unknown key: $key")
            }
            if (values.put(key, value) != null) {
                return ParseResult.Invalid("duplicate key: $key")
            }
        }
        return parseValues(values)
    }

    private fun isKnownKey(key: String): Boolean =
        key in SaveSchema.PAYLOAD_KEYS || key.startsWith(SaveSchema.PREFIX_PREFERENCE)

    private fun Map<String, String>.longValue(key: String): Long? = this[key]?.toLongOrNull()

    private fun parseValues(values: Map<String, String>): ParseResult {
        val schemaVersion = values[SaveSchema.KEY_SCHEMA_VERSION]?.toIntOrNull()
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_SCHEMA_VERSION}")
        val rulesVersion = values[SaveSchema.KEY_RULES_VERSION]?.toIntOrNull()
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_RULES_VERSION}")

        val mode = when (values[SaveSchema.KEY_MODE]) {
            null -> return ParseResult.Invalid("missing ${SaveSchema.KEY_MODE}")
            "FREE" -> GameMode.FREE
            "CAMPAIGN" -> GameMode.CAMPAIGN
            else -> return ParseResult.Invalid("unknown mode: ${values[SaveSchema.KEY_MODE]}")
        }
        val phase = when (values[SaveSchema.KEY_PHASE]) {
            null -> return ParseResult.Invalid("missing ${SaveSchema.KEY_PHASE}")
            "PLAYING" -> GamePhase.PLAYING
            "WON" -> GamePhase.WON
            "LOST" -> GamePhase.LOST
            else -> return ParseResult.Invalid("unknown phase: ${values[SaveSchema.KEY_PHASE]}")
        }
        val endReason = when (values[SaveSchema.KEY_END_REASON]) {
            null -> return ParseResult.Invalid("missing ${SaveSchema.KEY_END_REASON}")
            "NONE" -> EndReason.NONE
            "VICTORY" -> EndReason.VICTORY
            "OUT_OF_BATCHES" -> EndReason.OUT_OF_BATCHES
            "BLOCKED" -> EndReason.BLOCKED
            else -> return ParseResult.Invalid("unknown end reason: ${values[SaveSchema.KEY_END_REASON]}")
        }

        val turn = values.longValue(SaveSchema.KEY_TURN)
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_TURN}")
        val points = values.longValue(SaveSchema.KEY_POINTS)
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_POINTS}")
        val streak = values[SaveSchema.KEY_STREAK]?.toIntOrNull()
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_STREAK}")

        val board = parseBoard(values[SaveSchema.KEY_BOARD])
            ?: return ParseResult.Invalid(
                "${SaveSchema.KEY_BOARD} must be ${Board.SIZE} rows of ${Board.SIZE} '.'/'X' characters",
            )

        val seed = values.longValue(SaveSchema.KEY_SEED)
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_SEED}")
        val dealState = values.longValue(SaveSchema.KEY_DEAL_STATE)
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_DEAL_STATE}")

        val tray = parseTray(values[SaveSchema.KEY_TRAY])
            ?: return ParseResult.Invalid("${SaveSchema.KEY_TRAY} must be three comma-separated IDs or '-'")

        var campaign: SavedCampaign? = null
        if (mode == GameMode.FREE) {
            val stray = SaveSchema.CAMPAIGN_KEYS.firstOrNull { it in values }
            if (stray != null) {
                return ParseResult.Invalid("campaign key $stray present in a Free document")
            }
        } else {
            val levelId = values[SaveSchema.KEY_LEVEL_ID]
            if (levelId.isNullOrEmpty()) {
                return ParseResult.Invalid("missing or empty ${SaveSchema.KEY_LEVEL_ID}")
            }
            val contentVersion = values[SaveSchema.KEY_CONTENT_VERSION]?.toIntOrNull()
                ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_CONTENT_VERSION}")
            val trays = parseTrays(values[SaveSchema.KEY_TRAYS])
                ?: return ParseResult.Invalid("${SaveSchema.KEY_TRAYS} must be '-' or batches of three IDs separated by '|'")
            val goalLines = values[SaveSchema.KEY_GOAL_LINES]?.toIntOrNull()
                ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_GOAL_LINES}")
            val goalGems = values[SaveSchema.KEY_GOAL_GEMS]?.toIntOrNull()
                ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_GOAL_GEMS}")
            val batchIndex = values[SaveSchema.KEY_BATCH_INDEX]?.toIntOrNull()
                ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_BATCH_INDEX}")
            val lines = values[SaveSchema.KEY_LINES]?.toIntOrNull()
                ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_LINES}")
            val gems = values[SaveSchema.KEY_GEMS]?.toIntOrNull()
                ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_GEMS}")
            val remainingGems = parseCells(values[SaveSchema.KEY_REMAINING_GEMS])
                ?: return ParseResult.Invalid(
                    "${SaveSchema.KEY_REMAINING_GEMS} must be '-' or 'row,column' pairs separated by ';'",
                )
            campaign = SavedCampaign(
                levelId = levelId,
                contentVersion = contentVersion,
                trays = trays,
                goalLines = goalLines,
                goalGems = goalGems,
                batchIndex = batchIndex,
                lines = lines,
                gems = gems,
                remainingGems = remainingGems,
            )
        }

        val unlocks = parseUnlocks(values[SaveSchema.KEY_UNLOCKS])
            ?: return ParseResult.Invalid(
                "${SaveSchema.KEY_UNLOCKS} must be '-' or 'levelId,completed,bestScore' entries separated by ';'",
            )

        val record = values.longValue(SaveSchema.KEY_RECORD)
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_RECORD}")

        val preferences = HashMap<String, String>()
        for ((key, value) in values) {
            if (!key.startsWith(SaveSchema.PREFIX_PREFERENCE)) continue
            val name = key.removePrefix(SaveSchema.PREFIX_PREFERENCE)
            if (name !in SaveSchema.PREFERENCE_KEYS) {
                return ParseResult.Invalid("unknown preference key: $key")
            }
            if (value.isEmpty()) {
                return ParseResult.Invalid("empty value for $key")
            }
            preferences[name] = value
        }

        val session = SavedSession(
            mode = mode,
            phase = phase,
            endReason = endReason,
            board = board,
            seed = seed,
            dealState = dealState,
            tray = tray,
            turn = turn,
            points = points,
            streak = streak,
            campaign = campaign,
        )
        return ParseResult.Success(
            SaveDocument(
                schemaVersion = schemaVersion,
                rulesVersion = rulesVersion,
                session = session,
                unlocks = unlocks,
                record = record,
                preferences = preferences,
            ),
        )
    }

    /** Parses the board rows; `null` when the shape is wrong. */
    private fun parseBoard(text: String?): List<String>? {
        if (text == null) return null
        val rows = text.split('/')
        if (rows.size != Board.SIZE) return null
        rows.forEach { row ->
            if (row.length != Board.SIZE) return null
            row.forEach { symbol ->
                if (symbol != '.' && symbol != 'X') return null
            }
        }
        return rows
    }

    /** Parses the tray; `null` when the shape is wrong. IDs are not range-checked here. */
    private fun parseTray(text: String?): List<Int?>? {
        if (text == null) return null
        val entries = text.split(',')
        if (entries.size != TRAY_SIZE) return null
        val pieces = ArrayList<Int?>(TRAY_SIZE)
        for (entry in entries) {
            when (entry) {
                SaveSchema.EMPTY -> pieces += null
                else -> {
                    val id = entry.toIntOrNull() ?: return null
                    pieces += id
                }
            }
        }
        return pieces
    }

    /** Parses campaign batches; `null` when the shape is wrong. */
    private fun parseTrays(text: String?): List<List<Int>>? {
        if (text == null) return null
        if (text == SaveSchema.EMPTY) return emptyList()
        val batches = ArrayList<List<Int>>()
        for (batchText in text.split('|')) {
            val entries = batchText.split(',')
            if (entries.size != TRAY_SIZE) return null
            val batch = ArrayList<Int>(TRAY_SIZE)
            for (entry in entries) {
                val id = entry.toIntOrNull() ?: return null
                batch += id
            }
            batches += batch
        }
        return batches
    }

    /** Parses unlock entries; `null` when the shape is wrong. */
    private fun parseUnlocks(text: String?): List<SavedLevelProgress>? {
        if (text == null) return null
        if (text == SaveSchema.EMPTY) return emptyList()
        val entries = ArrayList<SavedLevelProgress>()
        for (entryText in text.split(';')) {
            val parts = entryText.split(',')
            if (parts.size != 3) return null
            val completed = parts[1].toBooleanStrictOrNull() ?: return null
            val bestScore = parts[2].toLongOrNull() ?: return null
            entries += SavedLevelProgress(levelId = parts[0], completed = completed, bestScore = bestScore)
        }
        return entries
    }

    /** Parses `row,column` cell pairs; `null` when the shape or bounds are wrong. */
    private fun parseCells(text: String?): List<Cell>? {
        if (text == null) return null
        if (text == SaveSchema.EMPTY) return emptyList()
        val cells = ArrayList<Cell>()
        for (cellText in text.split(';')) {
            val parts = cellText.split(',')
            if (parts.size != 2) return null
            val row = parts[0].toIntOrNull() ?: return null
            val column = parts[1].toIntOrNull() ?: return null
            val cell = Cell.of(row, column) ?: return null
            cells += cell
        }
        return cells
    }
}