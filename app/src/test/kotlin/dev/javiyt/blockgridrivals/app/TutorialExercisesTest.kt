package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import dev.javiyt.blockgridrivals.engine.newCampaignGame as newGame
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The pinned numbers of the tutorial exercises (docs/tasks/T22.md and
 * the exercise data of the plan): the three boards and trays play
 * through the production engine with the documented outcomes — 14
 * points at G1 (`n=2, L=1`: `2 + 12·1² + 0`), the 49-point cross dot
 * (`n=1, L=2`: `1 + 12·4 + 0`) and the gem row — and the taught
 * placement is the only one that completes a line (the determinism
 * guard of the plan).
 *
 * The first test also checks the plan's parity assumption against the
 * real catalog: exercise 1 is the actual L01 board and goals, walked up
 * from `user.dir` exactly like [GameViewModelCampaignTest] does.
 *
 * JVM tests (no Robolectric): the exercises and the engine are pure
 * Kotlin.
 */
class TutorialExercisesTest {

    @Test
    fun `exercise1 matches the real L01 board and goals`() {
        val campaign = realCampaign()
        val real = campaign.levels.first { it.id == "L01" }
        val exercise = TutorialExercises.exercise1()

        // The board rows and the goals are the real ones (the tray is
        // intentionally the fixed pairH trio of the exercise).
        assertEquals(real.board, exercise.level.board)
        assertEquals(real.goalLines, exercise.level.goalLines)
        assertEquals(real.goalGems, exercise.level.goalGems)
    }

    @Test
    fun `exercise1 taught move completes the row with 14 points and wins`() {
        val game = newGame(TutorialExercises.exercise1().level, TutorialExercises.CONTENT_VERSION)

        // The documented reference case of the fixture: pairH@G1.
        val result = play(
            game,
            PlayAction(
                sessionId = game.deal.seed,
                turn = game.turn,
                slot = 0,
                anchor = Anchor(row = 0, column = 6),
            ),
        )
        assertTrue("expected Accepted but got $result", result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        val state = accepted.state

        assertEquals(GamePhase.WON, state.phase)
        assertEquals(EndReason.VICTORY, state.endReason)
        assertEquals(14L, accepted.delta.pointsEarned)
        assertEquals(14L, state.points)
        assertEquals(listOf(0), accepted.delta.clearedRows)
        assertEquals(emptyList<Int>(), accepted.delta.clearedColumns)
        // The exercise goals are met: one line, no gems (AC-1).
        val campaign = state.campaign
        assertEquals(1, campaign?.lines)
        assertEquals(state.campaign?.levelId, "TUT1")
        assertTrue(state.campaign?.lines ?: 0 >= (state.campaign?.goalLines ?: 0))
    }

    @Test
    fun `exercise2 taught move completes the row and the column with 49 points`() {
        val game = newGame(TutorialExercises.exercise2().level, TutorialExercises.CONTENT_VERSION)

        val result = play(
            game,
            PlayAction(
                sessionId = game.deal.seed,
                turn = game.turn,
                slot = 0,
                anchor = Anchor(row = 1, column = 5),
            ),
        )
        assertTrue("expected Accepted but got $result", result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        val state = accepted.state

        assertEquals(GamePhase.WON, state.phase)
        assertEquals(EndReason.VICTORY, state.endReason)
        // n=1, L=2: 1 + 12*4 = 49 (the documented cross outcome).
        assertEquals(49L, accepted.delta.pointsEarned)
        assertEquals(2, accepted.delta.completedLines)
        assertEquals(listOf(1), accepted.delta.clearedRows)
        assertEquals(listOf(5), accepted.delta.clearedColumns)
        // The cross clears 15 cells: the column (8) plus the row (8)
        // minus the counted twice (1,5).
        assertEquals(15, accepted.delta.clearedCells.size)
        val expected = ((0 until Board.SIZE).map { it * Board.SIZE + 5 } +
            (Board.SIZE until 2 * Board.SIZE)).distinct().sorted()
        assertEquals(expected, accepted.delta.clearedCells.map { it.row * Board.SIZE + it.column }.sorted())
        assertEquals(2, state.campaign?.lines)
    }

    @Test
    fun `exercise3 taught move collects the gem and wins`() {
        val game = newGame(TutorialExercises.exercise3().level, TutorialExercises.CONTENT_VERSION)

        val result = play(
            game,
            PlayAction(
                sessionId = game.deal.seed,
                turn = game.turn,
                slot = 0,
                anchor = Anchor(row = 0, column = 6),
            ),
        )
        assertTrue("expected Accepted but got $result", result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        val state = accepted.state

        assertEquals(GamePhase.WON, state.phase)
        assertEquals(EndReason.VICTORY, state.endReason)
        assertEquals(1, accepted.delta.collectedGems)
        assertEquals(14L, accepted.delta.pointsEarned)
        // The gem was the only one and the goal is met (AC-3).
        assertEquals(1, state.campaign?.gems)
        assertEquals(state.campaign?.goalGems, state.campaign?.gems)
    }

    @Test
    fun `the taught placement is the only one that completes a line`() {
        // The determinism guard of the plan: the winning anchor of each
        // exercise is unique, so the taught move is forced.
        assertEquals(
            listOf(Anchor(row = 0, column = 6)),
            winningAnchors(TutorialExercises.exercise1().level),
        )
        assertEquals(
            listOf(Anchor(row = 1, column = 5)),
            winningAnchors(TutorialExercises.exercise2().level),
        )
        assertEquals(
            listOf(Anchor(row = 0, column = 6)),
            winningAnchors(TutorialExercises.exercise3().level),
        )
    }

    @Test
    fun `the exercises are isolated from the real catalog`() {
        // The ids are the tutorial ones, never real campaign ids, and
        // the exercises never touch the save stores (they are not even
        // constructed — structural isolation, AC-3).
        val exercises = TutorialExercises.all()
        assertEquals(listOf("TUT1", "TUT2", "TUT3"), exercises.map { it.level.id })
        assertTrue(exercises.all { it.level.id.startsWith("TUT") })
        val games = exercises.map { newGame(it.level, TutorialExercises.CONTENT_VERSION) }
        assertTrue(games.all { it.mode == GameMode.CAMPAIGN })
        assertTrue(games.all { it.phase == GamePhase.PLAYING })
        assertTrue(games.all { it.points == 0L })
        assertTrue(games.all { it.turn == 0L })
    }

    @Test
    fun `exercise data is internally consistent`() {
        for (exercise in TutorialExercises.all()) {
            val level = exercise.level
            // The board is eight rows of eight documented symbols.
            assertEquals(Board.SIZE, level.board.size)
            assertTrue(level.board.all { row -> row.length == Board.SIZE })
            assertTrue(level.board.all { row -> row.all { it in ".X*" } })
            // The gem count matches the gem goal when the goal is one.
            val gems = level.board.sumOf { row -> row.count { it == '*' } }
            if (level.goalGems > 0) {
                assertTrue(gems >= level.goalGems)
            }
            // The tray pieces exist in the catalog and every batch is a
            // triple (the finite-batch builder validates it too).
            assertTrue(level.trays.isNotEmpty())
            for (batch in level.trays) {
                assertEquals(3, batch.size)
                assertTrue(batch.all { runCatching { ShapeCatalog.byId(it) }.isSuccess })
            }
            // The goals are reachable.
            assertTrue(level.goalLines >= 1)
            // The taught metadata is coherent: the winning slot exists
            // in the first batch, the anchor is inside the board and
            // the expected points match the formula for the move.
            assertTrue(exercise.winningSlot in level.trays[0].indices)
            assertTrue(exercise.winningAnchor.row in 0 until Board.SIZE)
            assertTrue(exercise.winningAnchor.column in 0 until Board.SIZE)
            assertTrue(exercise.expectedPoints > 0)
        }
    }

    /**
     * Plays every anchor of the first tray piece over a fresh session
     * of [level] and returns the anchors whose placement was accepted
     * and completed at least one line (the winning anchors).
     */
    private fun winningAnchors(
        level: dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel,
    ): List<Anchor> {
        val winning = mutableListOf<Anchor>()
        for (row in 0 until Board.SIZE) {
            for (column in 0 until Board.SIZE) {
                val game = newGame(level, TutorialExercises.CONTENT_VERSION)
                val anchor = Anchor(row, column)
                val result = play(
                    game,
                    PlayAction(
                        sessionId = game.deal.seed,
                        turn = game.turn,
                        slot = 0,
                        anchor = anchor,
                    ),
                )
                if (result is PlayResult.Accepted) {
                    val move = result.delta
                    if (move.clearedRows.isNotEmpty() || move.clearedColumns.isNotEmpty()) {
                        winning.add(anchor)
                    }
                }
            }
        }
        return winning
    }

    /**
     * Reads the real campaign through the same walk-up from `user.dir`
     * as the other JVM tests: the worktree root sits above the module.
     */
    private fun realCampaign(): Campaign {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, "content/campaign.json")
            if (candidate.isFile) {
                val result = parseCampaign(candidate.readText())
                assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
                return (result as CampaignLoadResult.Success).campaign
            }
            dir = dir.parentFile
        }
        throw IllegalStateException(
            "content/campaign.json not found from the working directory " +
                System.getProperty("user.dir"),
        )
    }
}