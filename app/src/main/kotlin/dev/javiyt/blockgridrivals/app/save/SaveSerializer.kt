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
 * Pure text codec for the versioned save document (docs/tasks/T17.md,
 * docs/tasks/T18.md).
 *
 * The format is a deterministic, line-oriented `key=value` document with
 * `#` comment lines, chosen so a save file stays readable in tests and in
 * a debugger (the sheet asks for a readable example kept in tests). It is
 * deliberately not a general-purpose format: strict parsing rejects any
 * unknown key, duplicate key or malformed value, and the limits of
 * [SaveSchema] bound the work done on untrusted input.
 *
 * Schema v2 (docs/tasks/T18.md) carries one slot per game mode: the keys
 * of the Free session are prefixed with `free.` and the keys of the
 * Campaign session with `campaign.`, so both modes coexist in one file.
 * The document also carries `revision`, the monotonic write counter of
 * the serialized save writer. A v1 document (one unsuffixed session) is
 * migrated on read: its session becomes the slot matching its mode and
 * the revision starts at zero.
 *
 * Schema v3 (docs/tasks/T19.md) adds the Daily slot (`daily.`): on top
 * of the campaign keys it shares, a Daily session carries
 * `challenge_date` (the ISO-8601 start date the session respects across
 * midnight) and `mirrored` (the mirror indicator of the board; the
 * geometry is never serialized — the engine derives it from the mode).
 * A v2 document migrates on read: its slots are preserved, the daily
 * slot starts empty and the revision is preserved; a v1 document
 * travels the full chain v1 -> v2 -> v3. Documents of a newer schema
 * version are parsed with the current shape and classified by
 * [SaveValidator] as [LoadResult.FutureVersion], never downgraded.
 *
 * Schema v4 (docs/tasks/T20.md) adds the shared `stamps` key: comma
 * separated epoch days of the won daily challenges (sorted ascending,
 * deduplicated) or `-` when empty. A v3 document migrates on read with
 * empty stamps; a v2 or v3 document carrying a `stamps` key is
 * malformed, not migratable (the unknown-key policy of T18 AC-3).
 *
 * Serialization is deterministic: the same document always produces the
 * same bytes, which the round-trip tests rely on.
 */
object SaveSerializer {

    /** Raised inside the slot parsers with the first malformed-value reason. */
    private class SaveInvalid(val reason: String) : Exception(reason)

    /** Renders [document] as a save file. Deterministic. */
    fun serialize(document: SaveDocument): String = buildString {
        appendLine(
            "# BlockGrid Rivals save — schema v${document.schemaVersion}, " +
                "rules v${document.rulesVersion}.",
        )
        appendLine("# Format and keys documented in docs/tasks/T20.md; '#' lines are comments.")
        appendLine("${SaveSchema.KEY_SCHEMA_VERSION}=${document.schemaVersion}")
        appendLine("${SaveSchema.KEY_RULES_VERSION}=${document.rulesVersion}")
        appendLine("${SaveSchema.KEY_REVISION}=${document.revision}")

        document.freeSession?.let { session ->
            appendSlot(this, SaveSchema.SLOT_PREFIX_FREE, session)
        }
        document.campaignSession?.let { session ->
            appendSlot(this, SaveSchema.SLOT_PREFIX_CAMPAIGN, session)
        }
        document.dailySession?.let { session ->
            appendSlot(this, SaveSchema.SLOT_PREFIX_DAILY, session)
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
        appendLine(
            "${SaveSchema.KEY_STAMPS}=" +
                if (document.stamps.isEmpty()) {
                    SaveSchema.EMPTY
                } else {
                    document.stamps.joinToString(",")
                },
        )

        document.preferences.toSortedMap().forEach { (key, value) ->
            appendLine("${SaveSchema.PREFIX_PREFERENCE}$key=$value")
        }
    }

    /** Appends one session slot under [prefix]; deterministic key order. */
    private fun appendSlot(out: StringBuilder, prefix: String, session: SavedSession) {
        out.appendLine("$prefix${SaveSchema.KEY_MODE}=${session.mode.name}")
        out.appendLine("$prefix${SaveSchema.KEY_PHASE}=${session.phase.name}")
        out.appendLine("$prefix${SaveSchema.KEY_END_REASON}=${session.endReason.name}")
        out.appendLine("$prefix${SaveSchema.KEY_TURN}=${session.turn}")
        out.appendLine("$prefix${SaveSchema.KEY_POINTS}=${session.points}")
        out.appendLine("$prefix${SaveSchema.KEY_STREAK}=${session.streak}")
        out.appendLine("$prefix${SaveSchema.KEY_BOARD}=${session.board.joinToString("/")}")
        out.appendLine("$prefix${SaveSchema.KEY_SEED}=${session.seed}")
        out.appendLine("$prefix${SaveSchema.KEY_DEAL_STATE}=${session.dealState}")
        out.appendLine(
            "$prefix${SaveSchema.KEY_TRAY}=" +
                session.tray.joinToString(",") { id -> id?.toString() ?: SaveSchema.EMPTY },
        )

        session.campaign?.let { campaign ->
            out.appendLine("$prefix${SaveSchema.KEY_LEVEL_ID}=${campaign.levelId}")
            out.appendLine("$prefix${SaveSchema.KEY_CONTENT_VERSION}=${campaign.contentVersion}")
            out.appendLine(
                "$prefix${SaveSchema.KEY_TRAYS}=" +
                    if (campaign.trays.isEmpty()) {
                        SaveSchema.EMPTY
                    } else {
                        campaign.trays.joinToString("|") { batch -> batch.joinToString(",") }
                    },
            )
            out.appendLine("$prefix${SaveSchema.KEY_GOAL_LINES}=${campaign.goalLines}")
            out.appendLine("$prefix${SaveSchema.KEY_GOAL_GEMS}=${campaign.goalGems}")
            out.appendLine("$prefix${SaveSchema.KEY_BATCH_INDEX}=${campaign.batchIndex}")
            out.appendLine("$prefix${SaveSchema.KEY_LINES}=${campaign.lines}")
            out.appendLine("$prefix${SaveSchema.KEY_GEMS}=${campaign.gems}")
            out.appendLine(
                "$prefix${SaveSchema.KEY_REMAINING_GEMS}=" +
                    if (campaign.remainingGems.isEmpty()) {
                        SaveSchema.EMPTY
                    } else {
                        campaign.remainingGems.joinToString(";") { "${it.row},${it.column}" }
                    },
            )
        }

        // The Daily slot carries the challenge date and the mirror
        // indicator on top of the campaign keys (schema v3, T19). The
        // geometry is never written: the engine mirrors from the mode.
        if (session.mode == GameMode.DAILY) {
            out.appendLine(
                "$prefix${SaveSchema.KEY_CHALLENGE_DATE}=" +
                    (session.challengeDate ?: SaveSchema.EMPTY),
            )
            out.appendLine("$prefix${SaveSchema.KEY_MIRRORED}=${if (session.mirrored) 1 else 0}")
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
        key in SaveSchema.KNOWN_KEYS || key.startsWith(SaveSchema.PREFIX_PREFERENCE)

    private fun Map<String, String>.longValue(key: String): Long? = this[key]?.toLongOrNull()

    private fun parseValues(values: Map<String, String>): ParseResult {
        val schemaVersion = values[SaveSchema.KEY_SCHEMA_VERSION]?.toIntOrNull()
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_SCHEMA_VERSION}")
        val rulesVersion = values[SaveSchema.KEY_RULES_VERSION]?.toIntOrNull()
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_RULES_VERSION}")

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

        // The version gate lives in the validator, but the shape dispatch
        // lives here: v1 carries one unsuffixed session, v2 and v3 carry
        // one slot per mode (v3 adds the daily slot, v4 adds the stamp
        // calendar). A newer version is parsed with the current shape and
        // the validator classifies it as future (never downgraded).
        return when {
            schemaVersion < 1 -> ParseResult.Invalid("unsupported schema version: $schemaVersion")
            schemaVersion == 1 -> parseLegacy(values, rulesVersion, unlocks, record, preferences)
            else -> parseCurrent(values, schemaVersion, rulesVersion, unlocks, record, preferences)
        }
    }

    /**
     * Parses a schema v1 document (one unsuffixed session) and migrates
     * it towards the current schema through the v2 shape: the session
     * becomes the slot matching its mode, the revision starts at zero
     * and the daily slot is empty (the v1 -> v2 -> v3 -> v4 chain of
     * T18/T19/T20; a v1 document carries no daily data, so the v2 -> v3
     * step adds nothing and the v3 -> v4 step adds empty stamps).
     * Slot-prefixed keys, the revision key and the stamp key are not
     * part of v1 and are rejected.
     */
    private fun parseLegacy(
        values: Map<String, String>,
        rulesVersion: Int,
        unlocks: List<SavedLevelProgress>,
        record: Long,
        preferences: Map<String, String>,
    ): ParseResult {
        if (SaveSchema.KEY_REVISION in values) {
            return ParseResult.Invalid("${SaveSchema.KEY_REVISION} is not part of schema v1")
        }
        if (SaveSchema.KEY_STAMPS in values) {
            return ParseResult.Invalid("${SaveSchema.KEY_STAMPS} is not part of schema v1")
        }
        val slotKey = values.keys.firstOrNull { SaveSchema.slotKeyOf(it) != null }
        if (slotKey != null) {
            return ParseResult.Invalid("slot key $slotKey is not part of schema v1")
        }

        val session = try {
            parseSession(values, "")
        } catch (invalid: SaveInvalid) {
            return ParseResult.Invalid(invalid.reason)
        }
        if (session.mode == GameMode.DAILY) {
            // The daily mode is part of schema v3 only (T19): a v1
            // document cannot carry it, and it must not be dropped.
            return ParseResult.Invalid("daily mode is not part of schema v1")
        }
        val migrated = if (session.mode == GameMode.CAMPAIGN) {
            val campaign = try {
                parseCampaign(values, "")
            } catch (invalid: SaveInvalid) {
                return ParseResult.Invalid(invalid.reason)
            }
            session.copy(campaign = campaign)
        } else {
            // A Free session must not carry campaign keys (v1 rule).
            val stray = SaveSchema.CAMPAIGN_KEYS.firstOrNull { it in values }
            if (stray != null) {
                return ParseResult.Invalid("campaign key $stray present in a Free document")
            }
            session
        }
        return ParseResult.Success(
            SaveDocument(
                schemaVersion = SaveSchema.SUPPORTED_SCHEMA_VERSION,
                rulesVersion = rulesVersion,
                revision = 0L,
                freeSession = if (migrated.mode == GameMode.FREE) migrated else null,
                campaignSession = if (migrated.mode == GameMode.CAMPAIGN) migrated else null,
                dailySession = null,
                unlocks = unlocks,
                record = record,
                stamps = emptyList(),
                preferences = preferences,
            ),
        )
    }

    /**
     * Parses a schema v2, v3 or v4 document: one slot per game mode plus
     * the revision (v3 adds the daily slot, v4 the stamp calendar,
     * T19/T20). Flat v1 session keys are rejected; a missing slot is
     * `null`, and a slot whose keys are present must be complete. A v2
     * or v3 document migrates on read: the daily slot and the stamps
     * start empty and the revision is preserved; daily keys are not
     * part of v2 and the stamp key is not part of v2 or v3, so both are
     * rejected there rather than guessed at.
     */
    private fun parseCurrent(
        values: Map<String, String>,
        schemaVersion: Int,
        rulesVersion: Int,
        unlocks: List<SavedLevelProgress>,
        record: Long,
        preferences: Map<String, String>,
    ): ParseResult {
        val revision = values.longValue(SaveSchema.KEY_REVISION)
            ?: return ParseResult.Invalid("missing or non-integer ${SaveSchema.KEY_REVISION}")
        if (revision < 0) {
            return ParseResult.Invalid("negative ${SaveSchema.KEY_REVISION}: $revision")
        }
        val flatKey = values.keys.firstOrNull { it in SaveSchema.LEGACY_SESSION_KEYS }
        if (flatKey != null) {
            return ParseResult.Invalid("flat session key $flatKey is not part of schema v2")
        }

        // The daily slot is part of schema v3 only (T19): a v2 document
        // carrying daily keys is malformed, not migratable.
        if (schemaVersion < 3) {
            val dailyKey = values.keys.firstOrNull { it.startsWith(SaveSchema.SLOT_PREFIX_DAILY) }
            if (dailyKey != null) {
                return ParseResult.Invalid("daily key $dailyKey is not part of schema v2")
            }
        }

        // The stamp calendar is part of schema v4 only (T20): a v2 or v3
        // document carrying a `stamps` key is malformed, not migratable;
        // a v4 document must carry it (the shape is required, like
        // `record` and `unlocks`).
        if (schemaVersion < 4 && SaveSchema.KEY_STAMPS in values) {
            return ParseResult.Invalid("${SaveSchema.KEY_STAMPS} is not part of schema v3")
        }
        val stamps = if (schemaVersion >= 4) {
            parseStamps(values[SaveSchema.KEY_STAMPS])
                ?: return ParseResult.Invalid(
                    "${SaveSchema.KEY_STAMPS} must be '-' or epoch-day integers separated by ','",
                )
        } else {
            emptyList()
        }

        val free = try {
            parseSlot(values, SaveSchema.SLOT_PREFIX_FREE, "free")
        } catch (invalid: SaveInvalid) {
            return ParseResult.Invalid(invalid.reason)
        }
        val campaign = try {
            parseSlot(values, SaveSchema.SLOT_PREFIX_CAMPAIGN, "campaign")
        } catch (invalid: SaveInvalid) {
            return ParseResult.Invalid(invalid.reason)
        }
        val daily = if (schemaVersion >= 3) {
            try {
                parseSlot(values, SaveSchema.SLOT_PREFIX_DAILY, "daily")
            } catch (invalid: SaveInvalid) {
                return ParseResult.Invalid(invalid.reason)
            }
        } else {
            null
        }

        return ParseResult.Success(
            SaveDocument(
                // A migrated document (v2 -> v3 -> v4) carries the
                // supported version; a document at or above it keeps its
                // version so the validator can classify a future document.
                schemaVersion = maxOf(schemaVersion, SaveSchema.SUPPORTED_SCHEMA_VERSION),
                rulesVersion = rulesVersion,
                revision = revision,
                freeSession = free,
                campaignSession = campaign,
                dailySession = daily,
                unlocks = unlocks,
                record = record,
                stamps = stamps,
                preferences = preferences,
            ),
        )
    }

    /**
     * Parses one slot under [prefix]. Returns `null` when the slot is
     * absent (no key of the slot at all); a slot whose mode key is
     * present must carry every session key, a CAMPAIGN or DAILY session
     * must carry its campaign keys, and a DAILY session must carry the
     * daily keys (challenge date and mirror indicator, T19).
     * [failure] carries the first error.
     */
    private fun parseSlot(
        values: Map<String, String>,
        prefix: String,
        slotName: String,
    ): SavedSession? {
        val modeKey = prefix + SaveSchema.KEY_MODE
        val hasSlotKey = values.keys.any { it.startsWith(prefix) }
        if (modeKey !in values) {
            if (hasSlotKey) {
                throw SaveInvalid("$slotName slot is missing ${SaveSchema.KEY_MODE}")
            }
            return null
        }
        val session = parseSession(values, prefix)
        // Key ownership per slot (T18/T19): the campaign keys belong to
        // the Campaign and Daily slots, the daily keys to the Daily slot
        // only; a slot carrying another slot's keys is malformed.
        if (session.mode == GameMode.FREE) {
            val stray = SaveSchema.CAMPAIGN_KEYS.firstOrNull { prefix + it in values }
            if (stray != null) {
                throw SaveInvalid("campaign key $stray present in the $slotName slot")
            }
        }
        if (session.mode != GameMode.DAILY) {
            val strayDaily = SaveSchema.DAILY_ONLY_KEYS.firstOrNull { prefix + it in values }
            if (strayDaily != null) {
                throw SaveInvalid("daily key $strayDaily present in the $slotName slot")
            }
        }
        if (session.mode == GameMode.CAMPAIGN || session.mode == GameMode.DAILY) {
            val campaign = parseCampaign(values, prefix)
            return if (session.mode == GameMode.DAILY) {
                session.copy(
                    campaign = campaign,
                    challengeDate = parseChallengeDate(values, prefix),
                    mirrored = parseMirrored(values, prefix),
                )
            } else {
                session.copy(campaign = campaign)
            }
        }
        return session
    }

    /**
     * Parses the challenge date of a Daily slot (T19): the key must be
     * present and non-empty. The value is passed through as text; the
     * validator checks that it is ISO-8601.
     */
    private fun parseChallengeDate(values: Map<String, String>, prefix: String): String {
        val date = values[prefix + SaveSchema.KEY_CHALLENGE_DATE]
        if (date.isNullOrEmpty() || date == SaveSchema.EMPTY) {
            throw SaveInvalid("missing or empty ${prefix}${SaveSchema.KEY_CHALLENGE_DATE}")
        }
        return date
    }

    /** Parses the mirror indicator of a Daily slot (T19): `1` or `0`. */
    private fun parseMirrored(values: Map<String, String>, prefix: String): Boolean {
        return when (values[prefix + SaveSchema.KEY_MIRRORED]) {
            "1" -> true
            "0" -> false
            else -> throw SaveInvalid(
                "missing or invalid ${prefix}${SaveSchema.KEY_MIRRORED} (expected 1 or 0)",
            )
        }
    }

    /**
     * Parses the ten session keys under [prefix] (empty prefix for the
     * flat v1 shape). Returns the session without campaign data; the
     * caller attaches [SavedCampaign] for CAMPAIGN sessions.
     */
    private fun parseSession(values: Map<String, String>, prefix: String): SavedSession {
        val mode = when (values[prefix + SaveSchema.KEY_MODE]) {
            null -> throw SaveInvalid("missing ${prefix}${SaveSchema.KEY_MODE}")
            "FREE" -> GameMode.FREE
            "CAMPAIGN" -> GameMode.CAMPAIGN
            "DAILY" -> GameMode.DAILY
            else -> throw SaveInvalid("unknown mode: ${values[prefix + SaveSchema.KEY_MODE]}")
        }
        val phase = when (values[prefix + SaveSchema.KEY_PHASE]) {
            null -> throw SaveInvalid("missing ${prefix}${SaveSchema.KEY_PHASE}")
            "PLAYING" -> GamePhase.PLAYING
            "WON" -> GamePhase.WON
            "LOST" -> GamePhase.LOST
            else -> throw SaveInvalid("unknown phase: ${values[prefix + SaveSchema.KEY_PHASE]}")
        }
        val endReason = when (values[prefix + SaveSchema.KEY_END_REASON]) {
            null -> throw SaveInvalid("missing ${prefix}${SaveSchema.KEY_END_REASON}")
            "NONE" -> EndReason.NONE
            "VICTORY" -> EndReason.VICTORY
            "OUT_OF_BATCHES" -> EndReason.OUT_OF_BATCHES
            "BLOCKED" -> EndReason.BLOCKED
            else -> throw SaveInvalid("unknown end reason: ${values[prefix + SaveSchema.KEY_END_REASON]}")
        }

        val turn = values.longValue(prefix + SaveSchema.KEY_TURN)
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_TURN}")
        val points = values.longValue(prefix + SaveSchema.KEY_POINTS)
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_POINTS}")
        val streak = values[prefix + SaveSchema.KEY_STREAK]?.toIntOrNull()
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_STREAK}")

        val board = parseBoard(values[prefix + SaveSchema.KEY_BOARD])
            ?: throw SaveInvalid(
                "${prefix}${SaveSchema.KEY_BOARD} must be ${Board.SIZE} rows of ${Board.SIZE} '.'/'X' characters",
            )

        val seed = values.longValue(prefix + SaveSchema.KEY_SEED)
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_SEED}")
        val dealState = values.longValue(prefix + SaveSchema.KEY_DEAL_STATE)
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_DEAL_STATE}")

        val tray = parseTray(values[prefix + SaveSchema.KEY_TRAY])
            ?: throw SaveInvalid("${prefix}${SaveSchema.KEY_TRAY} must be three comma-separated IDs or '-'")

        return SavedSession(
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
            campaign = null,
        )
    }

    /** Parses the campaign keys of a CAMPAIGN session under [prefix]. */
    private fun parseCampaign(values: Map<String, String>, prefix: String): SavedCampaign {
        val levelId = values[prefix + SaveSchema.KEY_LEVEL_ID]
        if (levelId.isNullOrEmpty()) {
            throw SaveInvalid("missing or empty ${prefix}${SaveSchema.KEY_LEVEL_ID}")
        }
        val contentVersion = values[prefix + SaveSchema.KEY_CONTENT_VERSION]?.toIntOrNull()
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_CONTENT_VERSION}")
        val trays = parseTrays(values[prefix + SaveSchema.KEY_TRAYS])
            ?: throw SaveInvalid("${prefix}${SaveSchema.KEY_TRAYS} must be '-' or batches of three IDs separated by '|'")
        val goalLines = values[prefix + SaveSchema.KEY_GOAL_LINES]?.toIntOrNull()
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_GOAL_LINES}")
        val goalGems = values[prefix + SaveSchema.KEY_GOAL_GEMS]?.toIntOrNull()
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_GOAL_GEMS}")
        val batchIndex = values[prefix + SaveSchema.KEY_BATCH_INDEX]?.toIntOrNull()
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_BATCH_INDEX}")
        val lines = values[prefix + SaveSchema.KEY_LINES]?.toIntOrNull()
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_LINES}")
        val gems = values[prefix + SaveSchema.KEY_GEMS]?.toIntOrNull()
            ?: throw SaveInvalid("missing or non-integer ${prefix}${SaveSchema.KEY_GEMS}")
        val remainingGems = parseCells(values[prefix + SaveSchema.KEY_REMAINING_GEMS])
            ?: throw SaveInvalid(
                "${prefix}${SaveSchema.KEY_REMAINING_GEMS} must be '-' or 'row,column' pairs separated by ';'",
            )
        return SavedCampaign(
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

    /**
     * Parses the daily stamp calendar (T20, schema v4); `null` when the
     * shape is wrong (a non-integer token, an empty token or a missing
     * key). The semantics — strictly ascending order, no duplicates and
     * the calendar range — belong to [SaveValidator], never to the
     * parser (docs/tasks/T17.md sheet).
     */
    private fun parseStamps(text: String?): List<Long>? {
        if (text == null) return null
        if (text == SaveSchema.EMPTY) return emptyList()
        val stamps = ArrayList<Long>()
        for (token in text.split(',')) {
            val value = token.toLongOrNull() ?: return null
            stamps += value
        }
        return stamps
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