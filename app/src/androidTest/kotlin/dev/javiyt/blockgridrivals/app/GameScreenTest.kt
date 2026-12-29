package dev.javiyt.blockgridrivals.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Acceptance criteria of docs/tasks/T09.md (issue #9), instrumented
 * with injectable fixtures (point 3): the [GameViewModel] receives a
 * fixed or sequential [SeedSource] and, when the end of the game must
 * be forced, the `newSession` seam replaces the session factory with a
 * terminal fixture. No network, no permissions, no device-specific
 * data: the journeys run in airplane mode (AC-3).
 *
 * The UI is verified through the test tags of [GameRoot] and through
 * the content descriptions published by the cells and the tray slots
 * (occupancy, marked anchor and selection), so the assertions do not
 * depend on colors. The marker words ("Selected", "Anchor",
 * "occupied", "empty") and the texts come from the single English
 * language of the app (norm of strings.xml, pending localization).
 */
@RunWith(AndroidJUnit4::class)
class GameScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun seedZeroPicksAAtOriginScoresTwoPointsAndExplainsTheOverlap() {
        // AC-1: with seed 0 the tray is [pairV, trioH, step] (docs/RULES.md).
        // Picking A and tapping the anchor (0, 0) places pairV (vertical):
        // 2 points and the cells (0, 0) and (1, 0) occupied.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        composeTestRule.onNodeWithText("Points: 0").assertIsDisplayed()

        // Select A and tap the anchor: the placement is accepted.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        assertSlotSelected(0)
        composeTestRule.onNodeWithTag("cell_0_0").performClick()

        // The points are announced from the engine and the selection
        // is cleared (T09, point 2).
        composeTestRule.onNodeWithText("Points: 2").assertIsDisplayed()
        assertNotSlotSelected(0)
        // Two occupied cells: pairV is vertical (0, 0) and (1, 0); the
        // neighbours stay empty.
        assertCellOccupied(0, 0)
        assertCellOccupied(1, 0)
        assertCellEmpty(0, 1)
        assertCellEmpty(2, 0)

        // Select B (trioH) and try the same anchor: the overlap is
        // rejected with an explanation, the points stay at 2 and the
        // selection B is kept (T09, point 1).
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        assertSlotSelected(1)
        composeTestRule.onNodeWithTag("cell_0_0").performClick()

        composeTestRule.onNodeWithTag("rejection_message").assertIsDisplayed()
        composeTestRule.onNodeWithText(OVERLAP_EXPLANATION).assertIsDisplayed()
        composeTestRule.onNodeWithText("Points: 2").assertIsDisplayed()
        assertSlotSelected(1)
        // The rejected attempt keeps its anchor marked (T09, point 1).
        assertAnchorMarked(0, 0)
        // The state was not modified by the rejection.
        assertEquals(2L, viewModel.state.value.points)
        assertEquals(1L, viewModel.state.value.turn)
    }

    @Test
    fun terminalFixtureShowsResultBlocksBoardTapsAndRestartsToZero() {
        // AC-2: with a terminal fixture the result is seen, taps on the
        // board are not accepted and «Another game» resets to zero with
        // a new session identity (T09, points 2–3). The seam forces the
        // end: seed 0 ends the game, the next seed plays normally.
        val viewModel = GameViewModel(SequenceSeedSource(0L, 1L)) { seed ->
            if (seed == 0L) {
                newGame(seed).copy(phase = GamePhase.LOST, points = 12)
            } else {
                newGame(seed)
            }
        }
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        // The result is seen: game over and final score.
        composeTestRule.onNodeWithTag("game_over").assertIsDisplayed()
        composeTestRule.onNodeWithTag("final_score").assertIsDisplayed()
        composeTestRule.onNodeWithText("Final score: 12").assertIsDisplayed()

        // Taps on the board are not accepted: select A and tap (0, 0).
        // The board is blocked (T09, point 2): no intent is dispatched.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()

        // The state is intact: no effect published.
        assertEquals(12L, viewModel.state.value.points)
        assertEquals(GamePhase.LOST, viewModel.state.value.phase)
        assertEquals(0L, viewModel.state.value.turn)
        assertFalse(viewModel.state.value.board.contains(Cell(0, 0)))
        assertFalse(viewModel.state.value.board.contains(Cell(1, 0)))
        // The UI keeps the final score and the cells stay empty; the
        // blocked tap does not even produce a rejection message.
        composeTestRule.onNodeWithText("Final score: 12").assertIsDisplayed()
        assertCellEmpty(0, 0)
        assertCellEmpty(1, 0)
        composeTestRule.onAllNodesWithTag("rejection_message").assertCountEquals(0)

        // «Another game»: full reset with a new session identity.
        val seedBefore = viewModel.state.value.deal.seed
        composeTestRule.onNodeWithTag("another_game").performClick()

        val state = viewModel.state.value
        assertEquals(0L, state.points)
        assertEquals(0L, state.turn)
        assertEquals(GamePhase.PLAYING, state.phase)
        assertNotEquals("a restart must start a new session", seedBefore, state.deal.seed)
        // The UI returns to a playing game at zero points.
        composeTestRule.onNodeWithText("Points: 0").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("game_over").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("final_score").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("another_game").assertCountEquals(0)
    }

    @Test
    fun tappingTheSelectedSlotAgainCancelsTheSelection() {
        // AC-4 / T09 point 1: tapping the selected one again cancels
        // the selection and never changes the stable state.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        val before = viewModel.state.value
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        assertSlotSelected(0)
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        assertNotSlotSelected(0)

        assertEquals(before, viewModel.state.value)
    }

    // region Assertion helpers (tag + content description, no colors).

    /** The slot [slot] must carry the selection marker. */
    private fun assertSlotSelected(slot: Int) {
        val description = descriptionOf("tray_slot_$slot")
        assertTrue(
            "slot $slot should be selected, was: $description",
            description.contains(SELECTED_MARKER),
        )
    }

    /** The slot [slot] must not carry the selection marker. */
    private fun assertNotSlotSelected(slot: Int) {
        val description = descriptionOf("tray_slot_$slot")
        assertFalse(
            "slot $slot should not be selected, was: $description",
            description.contains(SELECTED_MARKER),
        )
    }

    /** The cell `(row, column)` must be occupied. */
    private fun assertCellOccupied(row: Int, column: Int) {
        val description = descriptionOf("cell_${row}_${column}")
        assertTrue(
            "cell ($row, $column) should be occupied, was: $description",
            description.contains(OCCUPIED_MARKER),
        )
    }

    /** The cell `(row, column)` must be empty. */
    private fun assertCellEmpty(row: Int, column: Int) {
        val description = descriptionOf("cell_${row}_${column}")
        assertFalse(
            "cell ($row, $column) should be empty, was: $description",
            description.contains(OCCUPIED_MARKER),
        )
        assertTrue(
            "cell ($row, $column) should be described as empty, was: $description",
            description.contains(EMPTY_MARKER),
        )
    }

    /** The cell `(row, column)` must carry the anchor marker. */
    private fun assertAnchorMarked(row: Int, column: Int) {
        val description = descriptionOf("cell_${row}_${column}")
        assertTrue(
            "the anchor should be marked at ($row, $column), was: $description",
            description.contains(ANCHOR_MARKER),
        )
    }

    /** Content description of the node with [testTag], joined as text. */
    private fun descriptionOf(testTag: String): String =
        composeTestRule.onNodeWithTag(testTag)
            .fetchSemanticsNode()
            .config
            .getOrElseNullable(SemanticsProperties.ContentDescription) { null }
            ?.joinToString(" ")
            .orEmpty()

    // endregion

    private companion object {
        /** Markers of the semantics published by the app (strings.xml). */
        const val SELECTED_MARKER = "Selected"
        const val ANCHOR_MARKER = "Anchor"
        const val OCCUPIED_MARKER = "occupied"
        const val EMPTY_MARKER = "empty"

        /** English text of the overlap rejection (strings.xml). */
        const val OVERLAP_EXPLANATION = "The piece overlaps occupied cells."
    }
}

/**
 * Fixed seed source: every session gets the same seed (reproducible
 * data, norm of AGENTS.md). Mirrors the fixture of GameViewModelTest.
 */
private class FixedSeedSource(private val seed: Long) : SeedSource {
    override fun nextSeed(): Long = seed
}

/**
 * Sequential seed source: each session creation asks for the next
 * seed, so a restart gets a new session identity (T09, point 3).
 */
private class SequenceSeedSource(vararg seeds: Long) : SeedSource {
    private val remaining = ArrayDeque(seeds.toList())

    override fun nextSeed(): Long = remaining.removeFirst()
}