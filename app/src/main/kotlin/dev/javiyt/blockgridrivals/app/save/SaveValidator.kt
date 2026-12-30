package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.app.LevelProgress
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.DRAW_MASK
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import dev.javiyt.blockgridrivals.engine.hasMove
import java.time.LocalDate

/**
 * Result of [SaveValidator.validate].
 *
 * The three classes map one-to-one to the T17 sheet: [Success] yields the
 * restored engine states, [Corrupted] is damaged data (bad IDs, impossible
 * phases, broken invariants), and [FutureVersion] is a document written by
 * a newer build — never treated as corruption, never overwritten (AC-2).
 */
sealed class SaveValidation {
    data class Success(val save: ValidatedSave) : SaveValidation()
    data class Corrupted(val reason: String) : SaveValidation()
    data class FutureVersion(val storedVersion: Int) : SaveValidation()
}

/**
 * A validated save, ready to restore: the original document plus the
 * reconstructed engine states and the unlock list. Schema v2
 * (docs/tasks/T18.md) carries one state per game mode: [freeState] and
 * [campaignState] are `null` when that slot is absent, so one mode never
 * depends on the other. Schema v3 (docs/tasks/T19.md) adds [dailyState]
 * for the daily challenge slot. The engine objects exist only here, after
 * every range check (docs/tasks/T17.md).
 */
data class ValidatedSave(
    val document: SaveDocument,
    val freeState: GameState?,
    val campaignState: GameState?,
    val dailyState: GameState?,
    val unlocks: List<LevelProgress>,
)

/**
 * Semantic validation of a save document (docs/tasks/T17.md, AC-1/AC-2;
 * docs/tasks/T18.md for the per-slot rules).
 *
 * Pure function: it never touches the filesystem or the engine state
 * beyond the public queries of the engine (`hasMove`). It checks the
 * invariants the rules guarantee, and nothing else — reachability of a
 * position through play is not required, only consistency:
 *
 * - catalog range of every piece ID (docs/RULES.md, catalog v1: 0–11);
 * - generator state inside the unsigned 32-bit range;
 * - non-negative counters (turn, points, streak, record, revision, goals,
 *   lines, gems);
 * - one slot per mode: the free slot carries a Free session, the campaign
 *   slot carries a Campaign session and the daily slot carries a Daily
 *   session (docs/tasks/T18.md, docs/tasks/T19.md);
 * - phase/end-reason coherence with the goals and with the mode;
 * - the batch-end invariant (an empty tray loads the next batch, and the
 *   exhausted-batches defeat is the only non-winning empty-tray state);
 * - `hasMove` coherence with the phase (a playing session always has a
 *   move; a lost session has none left);
 * - gems are occupied cells (docs/RULES.md: «A gem is an occupied block»);
 * - the daily slot carries an ISO-8601 challenge date and the mirror
 *   indicator (docs/tasks/T19.md);
 * - the daily stamp calendar is bounded by [SaveSchema.MAX_STAMPS] and
 *   holds strictly ascending, unique epoch days inside the calendar
 *   range (docs/tasks/T20.md; docs/RULES.md: «One stamp per date, with
 *   no penalty for missing a day»).
 */
object SaveValidator {

    fun validate(document: SaveDocument): SaveValidation {
        // Schema classification first: a newer format is a future document,
        // never corruption (AC-2, docs/ARCHITECTURE.md).
        if (document.schemaVersion > SaveSchema.SUPPORTED_SCHEMA_VERSION) {
            return SaveValidation.FutureVersion(document.schemaVersion)
        }
        if (document.schemaVersion < SaveSchema.SUPPORTED_SCHEMA_VERSION) {
            return SaveValidation.Corrupted(
                "schema version ${document.schemaVersion} is older than the supported " +
                    "${SaveSchema.SUPPORTED_SCHEMA_VERSION} and has no migration path",
            )
        }
        if (document.rulesVersion != SaveSchema.RULES_VERSION) {
            return SaveValidation.Corrupted(
                "rules version ${document.rulesVersion} is incompatible with " +
                    "${SaveSchema.RULES_VERSION}",
            )
        }
        return validateData(document)
    }

    private fun validateData(document: SaveDocument): SaveValidation {
        // Document-level ranges (shared keys, outside any slot).
        if (document.record < 0) return corrupted("record ${document.record} is negative")
        if (document.revision < 0) return corrupted("revision ${document.revision} is negative")

        // One slot per mode (docs/tasks/T18.md): the slot prefix fixes the
        // mode, so a slot carrying the other mode's session is damaged.
        val free = document.freeSession
        if (free != null && free.mode != GameMode.FREE) {
            return corrupted("the free slot carries a ${free.mode.name} session")
        }
        val campaignSlot = document.campaignSession
        if (campaignSlot != null && campaignSlot.mode != GameMode.CAMPAIGN) {
            return corrupted("the campaign slot carries a ${campaignSlot.mode.name} session")
        }
        val dailySlot = document.dailySession
        if (dailySlot != null && dailySlot.mode != GameMode.DAILY) {
            return corrupted("the daily slot carries a ${dailySlot.mode.name} session")
        }

        // Each present slot is validated and reconstructed independently:
        // one damaged slot never hides the others, and a document without
        // a slot is valid (the mode was never played or was discarded).
        val freeState = free?.let { slot ->
            try {
                validateSession(slot, "free")
            } catch (invalid: SlotInvalid) {
                return corrupted(invalid.reason)
            }
        }
        val campaignState = campaignSlot?.let { slot ->
            try {
                validateSession(slot, "campaign")
            } catch (invalid: SlotInvalid) {
                return corrupted(invalid.reason)
            }
        }
        val dailyState = dailySlot?.let { slot ->
            try {
                validateSession(slot, "daily")
            } catch (invalid: SlotInvalid) {
                return corrupted(invalid.reason)
            }
        }

        // Unlock entries: unique, non-empty level IDs, non-negative scores.
        val seenLevels = HashSet<String>()
        document.unlocks.forEach { entry ->
            if (entry.levelId.isEmpty()) {
                return corrupted("unlock entry with an empty level ID")
            }
            if (!seenLevels.add(entry.levelId)) {
                return corrupted("duplicate unlock entry for ${entry.levelId}")
            }
            if (entry.bestScore < 0) {
                return corrupted("best score of ${entry.levelId} is negative")
            }
        }

        // Daily stamp calendar (schema v4, docs/tasks/T20.md): one stamp
        // per calendar date, strictly ascending and unique, inside the
        // calendar range and bounded by the retention policy. Anything
        // else is damaged data, never guessed at (the parser already
        // rejected malformed shapes; the semantics live here).
        if (document.stamps.size > SaveSchema.MAX_STAMPS) {
            return corrupted(
                "the document carries ${document.stamps.size} stamps, " +
                    "above the policy of ${SaveSchema.MAX_STAMPS}",
            )
        }
        var previousStamp: Long? = null
        document.stamps.forEach { stamp ->
            runCatching { LocalDate.ofEpochDay(stamp) }.getOrElse {
                return corrupted("stamp $stamp is not a valid epoch day")
            }
            val previous = previousStamp
            if (previous != null) {
                if (stamp == previous) {
                    return corrupted("duplicate stamp $stamp")
                }
                if (stamp < previous) {
                    return corrupted("stamp $stamp is out of order (after $previous)")
                }
            }
            previousStamp = stamp
        }

        // Preferences: only known keys, boolean values. T24
        // (docs/tasks/T24.md) extended the whitelist with the feedback
        // switches (effects, vibration, reduced_motion) on top of the
        // reserved sound toggle: every preference is an optional
        // boolean, so the check is the same for all of them.
        document.preferences.forEach { (key, value) ->
            if (key !in SaveSchema.PREFERENCE_KEYS) {
                return corrupted("unknown preference key: $key")
            }
            if (value != "true" && value != "false") {
                return corrupted("preference $key must be 'true' or 'false', was '$value'")
            }
        }

        return SaveValidation.Success(
            ValidatedSave(
                document = document,
                freeState = freeState,
                campaignState = campaignState,
                dailyState = dailyState,
                unlocks = document.unlocks.map { LevelProgress(it.levelId, it.completed, it.bestScore) },
            ),
        )
    }

    /** Raised inside [validateSession] with the first damaged-data reason. */
    private class SlotInvalid(val reason: String) : Exception(reason)

    /**
     * Validates one session slot and reconstructs its engine state.
     * [slotName] labels the error messages ("free", "campaign" or
     * "daily"). The slot/mode consistency is checked by the caller; here
     * the session mode drives the campaign-coherence and daily rules.
     * Raises [SlotInvalid] with the first broken invariant.
     */
    private fun validateSession(session: SavedSession, slotName: String): GameState {
        // 1. Structural shape. validate() may receive hand-built documents
        //    (the store validates before writing), so it re-checks what the
        //    parser guarantees rather than trusting the caller.
        if (session.board.size != Board.SIZE) {
            throw SlotInvalid("$slotName: board has ${session.board.size} rows, expected ${Board.SIZE}")
        }
        session.board.forEachIndexed { row, text ->
            if (text.length != Board.SIZE || text.any { it != '.' && it != 'X' }) {
                throw SlotInvalid(
                    "$slotName: board row $row is not ${Board.SIZE} '.'/'X' characters",
                )
            }
        }
        if (session.tray.size != TRAY_SIZE) {
            throw SlotInvalid("$slotName: tray has ${session.tray.size} slots, expected $TRAY_SIZE")
        }

        // 2. Ranges of the session counters.
        if (session.dealState < 0 || session.dealState > DRAW_MASK) {
            throw SlotInvalid("$slotName: deal state ${session.dealState} outside the range 0..$DRAW_MASK")
        }
        if (session.turn < 0) throw SlotInvalid("$slotName: turn ${session.turn} is negative")
        if (session.points < 0) throw SlotInvalid("$slotName: points ${session.points} are negative")
        if (session.streak < 0) throw SlotInvalid("$slotName: streak ${session.streak} is negative")

        // 3. Catalog membership of every tray piece (docs/RULES.md catalog v1).
        session.tray.forEachIndexed { slot, id ->
            if (id != null && (id < PieceId.MIN_ID || id > PieceId.MAX_ID)) {
                throw SlotInvalid(
                    "$slotName: tray slot $slot carries piece ID $id outside the catalog " +
                        "${PieceId.MIN_ID}..${PieceId.MAX_ID}",
                )
            }
        }

        // 4. Mode and campaign coherence.
        if (session.mode == GameMode.FREE && session.campaign != null) {
            throw SlotInvalid("$slotName: a Free session carries campaign progress")
        }
        if ((session.mode == GameMode.CAMPAIGN || session.mode == GameMode.DAILY) &&
            session.campaign == null
        ) {
            throw SlotInvalid("$slotName: a ${session.mode.name} session has no campaign progress")
        }

        // 4b. Daily keys (schema v3, T19): the challenge date and the
        // mirror indicator belong to the Daily session only, and a Daily
        // session must carry both — the date is what the session
        // respects across midnight, and the mirror documents the geometry
        // the engine derives from the mode.
        if (session.mode == GameMode.DAILY) {
            val date = session.challengeDate
            if (date == null) {
                throw SlotInvalid("$slotName: a Daily session has no challenge date")
            }
            runCatching { LocalDate.parse(date) }.getOrElse {
                throw SlotInvalid("$slotName: challenge date '$date' is not an ISO-8601 date")
            }
            if (!session.mirrored) {
                throw SlotInvalid("$slotName: a Daily session is not marked as mirrored")
            }
        } else {
            if (session.challengeDate != null) {
                throw SlotInvalid("$slotName: a ${session.mode.name} session carries a challenge date")
            }
            if (session.mirrored) {
                throw SlotInvalid("$slotName: a ${session.mode.name} session is marked as mirrored")
            }
        }

        // 5. Campaign data.
        val campaign = session.campaign
        if (campaign != null) {
            if (campaign.levelId.isEmpty()) {
                throw SlotInvalid("$slotName: campaign level ID is empty")
            }
            if (campaign.levelId.any { it.isWhitespace() }) {
                throw SlotInvalid("$slotName: campaign level ID contains whitespace")
            }
            if (campaign.contentVersion < 1) {
                throw SlotInvalid("$slotName: content version ${campaign.contentVersion} is not positive")
            }
            if (campaign.trays.isEmpty()) {
                throw SlotInvalid("$slotName: a campaign always carries at least one batch")
            }
            campaign.trays.forEachIndexed { batchIndex, batch ->
                if (batch.size != TRAY_SIZE) {
                    throw SlotInvalid(
                        "$slotName: batch $batchIndex has ${batch.size} pieces, expected $TRAY_SIZE",
                    )
                }
                batch.forEachIndexed { slot, id ->
                    if (id < PieceId.MIN_ID || id > PieceId.MAX_ID) {
                        throw SlotInvalid(
                            "$slotName: batch $batchIndex slot $slot carries piece ID $id outside the " +
                                "catalog ${PieceId.MIN_ID}..${PieceId.MAX_ID}",
                        )
                    }
                }
            }
            if (campaign.goalLines < 0) throw SlotInvalid("$slotName: goal lines are negative")
            if (campaign.goalGems < 0) throw SlotInvalid("$slotName: goal gems are negative")
            if (campaign.lines < 0) throw SlotInvalid("$slotName: lines are negative")
            if (campaign.gems < 0) throw SlotInvalid("$slotName: gems are negative")
            if (campaign.batchIndex < 0 || campaign.batchIndex > campaign.trays.size) {
                throw SlotInvalid(
                    "$slotName: batch index ${campaign.batchIndex} outside 0..${campaign.trays.size}",
                )
            }
            // Gems are occupied cells (docs/RULES.md); a gem on an empty
            // cell is impossible data.
            val occupied = occupiedCells(session.board)
            campaign.remainingGems.forEach { gem ->
                if (gem !in occupied) {
                    throw SlotInvalid("$slotName: gem cell $gem is not occupied on the board")
                }
            }
        }

        // 6. Phase coherence with the goals, the mode and the end reason.
        when (session.phase) {
            GamePhase.PLAYING -> {
                if (session.endReason != EndReason.NONE) {
                    throw SlotInvalid("$slotName: a playing session carries an end reason")
                }
            }

            GamePhase.WON -> {
                if (session.mode != GameMode.CAMPAIGN && session.mode != GameMode.DAILY) {
                    throw SlotInvalid("$slotName: only a Campaign or Daily session can be won")
                }
                if (session.endReason != EndReason.VICTORY) {
                    throw SlotInvalid("$slotName: a won session ends with VICTORY")
                }
                val progress = requireNotNull(campaign)
                if (progress.lines < progress.goalLines || progress.gems < progress.goalGems) {
                    throw SlotInvalid("$slotName: a won session must have met its goals")
                }
            }

            GamePhase.LOST -> {
                if (session.endReason == EndReason.NONE) {
                    throw SlotInvalid("$slotName: a lost session carries no end reason")
                }
                when (session.mode) {
                    GameMode.FREE -> {
                        if (session.endReason != EndReason.BLOCKED) {
                            throw SlotInvalid("$slotName: a Free defeat ends with BLOCKED")
                        }
                    }

                    // Daily shares the finite-batch mechanics of Campaign
                    // (docs/RULES.md, T19): the same two defeat reasons.
                    GameMode.CAMPAIGN, GameMode.DAILY -> {
                        if (session.endReason != EndReason.OUT_OF_BATCHES &&
                            session.endReason != EndReason.BLOCKED
                        ) {
                            throw SlotInvalid(
                                "$slotName: a ${session.mode.name} defeat ends with " +
                                    "OUT_OF_BATCHES or BLOCKED",
                            )
                        }
                    }
                }
            }
        }

        // 7. Batch-end invariant (docs/RULES.md step 4): an empty tray loads
        //    the next batch; the exhausted-batches defeat is the only
        //    non-winning state with an empty tray and batches left.
        if (campaign != null) {
            val trayEmpty = session.tray.all { it == null }
            if (campaign.batchIndex >= campaign.trays.size && !trayEmpty) {
                throw SlotInvalid("$slotName: the batches are exhausted but the tray is not empty")
            }
            if (trayEmpty && session.phase != GamePhase.WON) {
                val coherent = campaign.batchIndex >= campaign.trays.size &&
                    session.endReason == EndReason.OUT_OF_BATCHES &&
                    session.phase == GamePhase.LOST
                if (!coherent) {
                    throw SlotInvalid(
                        "$slotName: an empty tray outside a win must be an exhausted-batches defeat",
                    )
                }
            }
        }

        // 8. hasMove coherence, using the engine's pure query (the rules
        //    are not restated here; the engine answers).
        val state = runCatching { session.toEngine() }.getOrElse {
            throw SlotInvalid("$slotName: the session cannot be reconstructed: ${it.message}")
        }
        val movable = hasMove(state)
        if (session.phase == GamePhase.PLAYING && !movable) {
            throw SlotInvalid("$slotName: a playing session always has a move")
        }
        if (session.phase == GamePhase.LOST && movable) {
            throw SlotInvalid("$slotName: a lost session has no move left")
        }

        return state
    }

    private fun corrupted(reason: String): SaveValidation = SaveValidation.Corrupted(reason)

    private fun occupiedCells(board: List<String>): Set<Cell> {
        val cells = HashSet<Cell>()
        board.forEachIndexed { row, text ->
            text.forEachIndexed { column, symbol ->
                if (symbol == 'X') cells += Cell(row, column)
            }
        }
        return cells
    }
}