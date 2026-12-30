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

/**
 * Result of [SaveValidator.validate].
 *
 * The three classes map one-to-one to the T17 sheet: [Success] yields the
 * restored engine state, [Corrupted] is damaged data (bad IDs, impossible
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
 * reconstructed [GameState] and the unlock list. The engine objects exist
 * only here, after every range check (docs/tasks/T17.md).
 */
data class ValidatedSave(
    val document: SaveDocument,
    val state: GameState,
    val unlocks: List<LevelProgress>,
)

/**
 * Semantic validation of a save document (docs/tasks/T17.md, AC-1/AC-2).
 *
 * Pure function: it never touches the filesystem or the engine state
 * beyond the public queries of the engine (`hasMove`). It checks the
 * invariants the rules guarantee, and nothing else — reachability of a
 * position through play is not required, only consistency:
 *
 * - catalog range of every piece ID (docs/RULES.md, catalog v1: 0–11);
 * - generator state inside the unsigned 32-bit range;
 * - non-negative counters (turn, points, streak, record, goals, lines, gems);
 * - phase/end-reason coherence with the goals and with the mode;
 * - the batch-end invariant (an empty tray loads the next batch, and the
 *   exhausted-batches defeat is the only non-winning empty-tray state);
 * - `hasMove` coherence with the phase (a playing session always has a
 *   move; a lost session has none left);
 * - gems are occupied cells (docs/RULES.md: «A gem is an occupied block»).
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
        val session = document.session

        // 1. Structural shape. validate() may receive hand-built documents
        //    (the store validates before writing), so it re-checks what the
        //    parser guarantees rather than trusting the caller.
        if (session.board.size != Board.SIZE) {
            return corrupted("board has ${session.board.size} rows, expected ${Board.SIZE}")
        }
        session.board.forEachIndexed { row, text ->
            if (text.length != Board.SIZE || text.any { it != '.' && it != 'X' }) {
                return corrupted("board row $row is not ${Board.SIZE} '.'/'X' characters")
            }
        }
        if (session.tray.size != TRAY_SIZE) {
            return corrupted("tray has ${session.tray.size} slots, expected $TRAY_SIZE")
        }

        // 2. Ranges of the session counters.
        if (session.dealState < 0 || session.dealState > DRAW_MASK) {
            return corrupted("deal state ${session.dealState} outside the range 0..$DRAW_MASK")
        }
        if (session.turn < 0) return corrupted("turn ${session.turn} is negative")
        if (session.points < 0) return corrupted("points ${session.points} are negative")
        if (session.streak < 0) return corrupted("streak ${session.streak} is negative")
        if (document.record < 0) return corrupted("record ${document.record} is negative")

        // 3. Catalog membership of every tray piece (docs/RULES.md catalog v1).
        session.tray.forEachIndexed { slot, id ->
            if (id != null && (id < PieceId.MIN_ID || id > PieceId.MAX_ID)) {
                return corrupted(
                    "tray slot $slot carries piece ID $id outside the catalog " +
                        "${PieceId.MIN_ID}..${PieceId.MAX_ID}",
                )
            }
        }

        // 4. Mode and campaign coherence.
        if (session.mode == GameMode.FREE && session.campaign != null) {
            return corrupted("a Free session carries campaign progress")
        }
        if (session.mode == GameMode.CAMPAIGN && session.campaign == null) {
            return corrupted("a Campaign session has no campaign progress")
        }

        // 5. Unlock entries: unique, non-empty level IDs, non-negative scores.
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

        // 6. Preferences: only known keys, boolean sound value.
        document.preferences.forEach { (key, value) ->
            if (key !in SaveSchema.PREFERENCE_KEYS) {
                return corrupted("unknown preference key: $key")
            }
            if (key == SaveSchema.PREF_SOUND && value != "true" && value != "false") {
                return corrupted("preference $key must be 'true' or 'false', was '$value'")
            }
        }

        // 7. Campaign data.
        val campaign = session.campaign
        if (campaign != null) {
            if (campaign.levelId.isEmpty()) {
                return corrupted("campaign level ID is empty")
            }
            if (campaign.levelId.any { it.isWhitespace() }) {
                return corrupted("campaign level ID contains whitespace")
            }
            if (campaign.contentVersion < 1) {
                return corrupted("content version ${campaign.contentVersion} is not positive")
            }
            if (campaign.trays.isEmpty()) {
                return corrupted("a campaign always carries at least one batch")
            }
            campaign.trays.forEachIndexed { batchIndex, batch ->
                if (batch.size != TRAY_SIZE) {
                    return corrupted("batch $batchIndex has ${batch.size} pieces, expected $TRAY_SIZE")
                }
                batch.forEachIndexed { slot, id ->
                    if (id < PieceId.MIN_ID || id > PieceId.MAX_ID) {
                        return corrupted(
                            "batch $batchIndex slot $slot carries piece ID $id outside the " +
                                "catalog ${PieceId.MIN_ID}..${PieceId.MAX_ID}",
                        )
                    }
                }
            }
            if (campaign.goalLines < 0) return corrupted("goal lines are negative")
            if (campaign.goalGems < 0) return corrupted("goal gems are negative")
            if (campaign.lines < 0) return corrupted("lines are negative")
            if (campaign.gems < 0) return corrupted("gems are negative")
            if (campaign.batchIndex < 0 || campaign.batchIndex > campaign.trays.size) {
                return corrupted(
                    "batch index ${campaign.batchIndex} outside 0..${campaign.trays.size}",
                )
            }
            // Gems are occupied cells (docs/RULES.md); a gem on an empty
            // cell is impossible data.
            val occupied = occupiedCells(session.board)
            campaign.remainingGems.forEach { gem ->
                if (gem !in occupied) {
                    return corrupted("gem cell $gem is not occupied on the board")
                }
            }
        }

        // 8. Phase coherence with the goals, the mode and the end reason.
        when (session.phase) {
            GamePhase.PLAYING -> {
                if (session.endReason != EndReason.NONE) {
                    return corrupted("a playing session carries an end reason")
                }
            }

            GamePhase.WON -> {
                if (session.mode != GameMode.CAMPAIGN) {
                    return corrupted("only a Campaign session can be won")
                }
                if (session.endReason != EndReason.VICTORY) {
                    return corrupted("a won session ends with VICTORY")
                }
                val progress = requireNotNull(campaign)
                if (progress.lines < progress.goalLines || progress.gems < progress.goalGems) {
                    return corrupted("a won session must have met its goals")
                }
            }

            GamePhase.LOST -> {
                if (session.endReason == EndReason.NONE) {
                    return corrupted("a lost session carries no end reason")
                }
                when (session.mode) {
                    GameMode.FREE -> {
                        if (session.endReason != EndReason.BLOCKED) {
                            return corrupted("a Free defeat ends with BLOCKED")
                        }
                    }

                    GameMode.CAMPAIGN -> {
                        if (session.endReason != EndReason.OUT_OF_BATCHES &&
                            session.endReason != EndReason.BLOCKED
                        ) {
                            return corrupted("a Campaign defeat ends with OUT_OF_BATCHES or BLOCKED")
                        }
                    }
                }
            }
        }

        // 9. Batch-end invariant (docs/RULES.md step 4): an empty tray loads
        //    the next batch; the exhausted-batches defeat is the only
        //    non-winning state with an empty tray and batches left.
        if (campaign != null) {
            val trayEmpty = session.tray.all { it == null }
            if (campaign.batchIndex >= campaign.trays.size && !trayEmpty) {
                return corrupted("the batches are exhausted but the tray is not empty")
            }
            if (trayEmpty && session.phase != GamePhase.WON) {
                val coherent = campaign.batchIndex >= campaign.trays.size &&
                    session.endReason == EndReason.OUT_OF_BATCHES &&
                    session.phase == GamePhase.LOST
                if (!coherent) {
                    return corrupted("an empty tray outside a win must be an exhausted-batches defeat")
                }
            }
        }

        // 10. hasMove coherence, using the engine's pure query (the rules
        //     are not restated here; the engine answers).
        val state = runCatching { session.toEngine() }.getOrElse {
            return corrupted("the session cannot be reconstructed: ${it.message}")
        }
        val movable = hasMove(state)
        if (session.phase == GamePhase.PLAYING && !movable) {
            return corrupted("a playing session always has a move")
        }
        if (session.phase == GamePhase.LOST && movable) {
            return corrupted("a lost session has no move left")
        }

        return SaveValidation.Success(
            ValidatedSave(
                document = document,
                state = state,
                unlocks = document.unlocks.map { LevelProgress(it.levelId, it.completed, it.bestScore) },
            ),
        )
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