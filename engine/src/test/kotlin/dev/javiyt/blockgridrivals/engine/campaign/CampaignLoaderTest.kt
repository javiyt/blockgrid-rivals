package dev.javiyt.blockgridrivals.engine.campaign

import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T12.md (issue #12), with text
 * injected into the reader (point 1 of the sheet: the parser is pure and
 * never does I/O):
 *
 * - AC-2: the negative cases with a repeated ID, a seven-character row,
 *   piece ID 12 and a level without batches point to the correct field
 *   (`id`, `board[r]`, `trays[b][s]` and `trays` respectively).
 * - AC-2 extended (point 2 of the sheet): unsupported version, chapters
 *   outside 1–3, wrong geometry, invalid symbols, batches that are not
 *   triples, negative or empty goals, gem goals above the available gems,
 *   initially complete lines and malformed JSON are rejected with their
 *   field.
 * - AC-4 (point 3 of the sheet): invalid content returns [Failure]
 *   without throwing, so Free mode stays available (it never consults the
 *   catalog).
 *
 * The fixtures are reproducible constants (norm of AGENTS.md). The real
 * file is covered by [RealCampaignTest].
 */
class CampaignLoaderTest {

    // ---------- AC-2: the four pinned negative cases ----------

    @Test
    fun `repeated level id reports the level id and the id field`() {
        val text = campaignJson(validLevel(), validLevel())

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("id", error.field)
    }

    @Test
    fun `seven character row reports the board row field`() {
        val text = campaignJson(validLevel(rowAt = 2, rowValue = "XXXXXXX"))

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("board[2]", error.field)
    }

    @Test
    fun `piece index twelve reports the tray slot field`() {
        val text = campaignJson(validLevel(trays = "[[0, 0, 12]]"))

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("trays[0][2]", error.field)
    }

    @Test
    fun `level without batches reports the trays field`() {
        val text = campaignJson(validLevel(trays = "[]"))

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("trays", error.field)
    }

    // ---------- AC-2 extended: the rest of the validation ----------

    @Test
    fun `unsupported version is rejected with the version field`() {
        val error = singleError(failure(parseCampaign(campaignJson(validLevel(), version = 2))))

        assertEquals(null, error.levelId)
        assertEquals("version", error.field)
    }

    @Test
    fun `chapter outside the supported range is rejected with the chapter field`() {
        val error = singleError(failure(parseCampaign(campaignJson(validLevel(chapter = 4)))))

        assertEquals("L01", error.levelId)
        assertEquals("chapter", error.field)
    }

    @Test
    fun `board with seven rows is rejected with the board field`() {
        val text = campaignJson(
            validLevel(board = List(7) { "........" }),
        )

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("board", error.field)
    }

    @Test
    fun `invalid symbol is rejected with the board row field`() {
        val text = campaignJson(validLevel(rowValue = "Y......."))

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("board[0]", error.field)
    }

    @Test
    fun `batch that is not a triple is rejected with the tray batch field`() {
        val text = campaignJson(validLevel(trays = "[[0, 0]]"))

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("trays[0]", error.field)
    }

    @Test
    fun `negative goals are rejected with their own fields`() {
        val linesError = singleError(failure(parseCampaign(campaignJson(validLevel(goalLines = -1)))))

        assertEquals("L01", linesError.levelId)
        assertEquals("goalLines", linesError.field)

        val gemsError = singleError(failure(parseCampaign(campaignJson(validLevel(goalGems = -2)))))

        assertEquals("L01", gemsError.levelId)
        assertEquals("goalGems", gemsError.field)
    }

    @Test
    fun `both goals at zero are rejected`() {
        val error = singleError(failure(parseCampaign(campaignJson(validLevel(goalLines = 0, goalGems = 0)))))

        assertEquals("L01", error.levelId)
        assertEquals("goals", error.field)
    }

    @Test
    fun `goalGems above the available gems is rejected with the goalGems field`() {
        // One gem on the board, goal of two: an unreachable goal.
        val text = campaignJson(
            validLevel(board = listOf("...*....") + List(7) { "........" }, goalGems = 2),
        )

        val error = singleError(failure(parseCampaign(text)))

        assertEquals("L01", error.levelId)
        assertEquals("goalGems", error.field)
    }

    @Test
    fun `initially complete row or column is rejected`() {
        val rowError = singleError(
            failure(parseCampaign(campaignJson(validLevel(rowValue = "XXXXXXXX")))),
        )

        assertEquals("L01", rowError.levelId)
        assertEquals("board[0]", rowError.field)

        val columnError = singleError(
            failure(
                parseCampaign(
                    campaignJson(
                        validLevel(
                            board = EMPTY_BOARD.map { row -> row.mapIndexed { c, ch -> if (c == 3) 'X' else ch }.joinToString("") },
                        ),
                    ),
                ),
            ),
        )

        assertEquals("L01", columnError.levelId)
        assertEquals("board", columnError.field)
    }

    @Test
    fun `malformed JSON is rejected without throwing and points to the json field`() {
        val result = parseCampaign("{ this is not json ")

        val error = singleError(failure(result))

        assertEquals(null, error.levelId)
        assertEquals("json", error.field)
    }

    // ---------- AC-4: an error leaves Free available ----------

    @Test
    fun `malformed input returns Failure and Free stays available`() {
        val result = parseCampaign("")

        assertTrue("expected Failure but got $result", result is CampaignLoadResult.Failure)
        assertEquals("json", (result as CampaignLoadResult.Failure).errors.single().field)

        // Free mode does not consult the catalog: a broken campaign cannot
        // block a Free session.
        val state = newGame(0L)
        assertEquals(GameMode.FREE, state.mode)
        assertEquals(0L, state.turn)
    }

    // ---------- happy path with injected text ----------

    @Test
    fun `valid campaign text returns Success with the content unchanged`() {
        val result = parseCampaign(campaignJson(validLevel()))

        val campaign = (result as CampaignLoadResult.Success).campaign
        assertEquals(1, campaign.version)
        assertEquals(listOf("X"), campaign.shapes)

        val level = campaign.levels.single()
        assertEquals("L01", level.id)
        assertEquals(1, level.chapter)
        // The rows are preserved exactly as written (out of scope clause).
        assertEquals(EMPTY_BOARD, level.board)
        assertEquals(listOf(listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0))), level.trays)
        assertEquals(1, level.goalLines)
        assertEquals(0, level.goalGems)
    }

    // ---------- reproducible fixtures ----------

    private companion object {

        val EMPTY_BOARD: List<String> = List(8) { "........" }

        /**
         * Builds a minimal valid level (empty board, one batch of three
         * index 0, goal of one line) with one field replaced; each defect
         * fixture isolates a single error.
         */
        fun validLevel(
            id: String = "L01",
            chapter: Int = 1,
            board: List<String> = EMPTY_BOARD,
            trays: String = "[[0, 0, 0]]",
            goalLines: Int = 1,
            goalGems: Int = 0,
            rowAt: Int = 0,
            rowValue: String? = null,
        ): String {
            val rows = if (rowValue != null) {
                board.toMutableList().also { it[rowAt] = rowValue }
            } else {
                board
            }
            val boardText = rows.joinToString(",\n    ") { "\"$it\"" }
            return """
                {
                  "id": "$id",
                  "chapter": $chapter,
                  "board": [
                    $boardText
                  ],
                  "trays": $trays,
                  "goalLines": $goalLines,
                  "goalGems": $goalGems
                }
            """.trimIndent()
        }

        fun campaignJson(vararg levels: String, version: Int = 1, shapes: List<String> = listOf("X")): String {
            val levelsText = levels.joinToString(",\n    ") { it.indented(4) }
            val shapesText = shapes.joinToString(", ") { "\"$it\"" }
            return """
                {
                  "version": $version,
                  "shapes": [$shapesText],
                  "levels": [
                    $levelsText
                  ]
                }
            """.trimIndent()
        }

        fun String.indented(width: Int): String =
            lines().joinToString("\n") { " ".repeat(width) + it }

        /** Runs the expectation that the result is a Failure and returns it. */
        fun failure(result: CampaignLoadResult): CampaignLoadResult.Failure {
            assertTrue("expected Failure but got $result", result is CampaignLoadResult.Failure)
            return result as CampaignLoadResult.Failure
        }

        /** The Failure must carry exactly one error (the fixture isolates the defect). */
        fun singleError(failure: CampaignLoadResult.Failure): CampaignError {
            assertEquals("expected exactly one error, got ${failure.errors}", 1, failure.errors.size)
            return failure.errors.single()
        }
    }
}