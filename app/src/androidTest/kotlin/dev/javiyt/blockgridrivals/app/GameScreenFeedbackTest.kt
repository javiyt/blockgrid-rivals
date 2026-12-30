package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.Tray
import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Acceptance criteria of docs/tasks/T24.md (issue #24): the optional
 * visual, haptic and sound feedback, instrumented with the injectable
 * fixtures the suite already uses (the `newSession` seam of
 * [GameViewModel] and the [SeedSource] convention).
 *
 * The board fixtures are hand-built from the reference cases of
 * docs/RULES.md — the cross («row 1 and column 5 full except (1,5)»,
 * 49 points) and a double-row position with two independent clearing
 * moves — so every journey is reproducible data and the assertions do
 * not depend on colors: the feedback is verified through its test tags
 * (`clear_flash`, `points_indicator`) and the published texts.
 *
 * The animation window is frame-driven (the overlay animates on the
 * frame clock), so the tests take control of the clock with
 * `autoAdvance = false` and advance it explicitly. With the clock held,
 * a state change recomposes (the semantics tree is fresh) but the
 * layout only catches up when a frame runs — [settle] therefore waits
 * for the recomposition and advances one frame before every displayed
 * assertion, and [endFeedbackWindow] runs the clock past the window so
 * the effect completes and leaves no residues. No network, no
 * permissions, no device-specific data: the journeys run in airplane
 * mode, and the haptic and audio channels are no-ops without hardware
 * (AC-2: the game works without a vibrator and without audio).
 */
@RunWith(AndroidJUnit4::class)
class GameScreenFeedbackTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun crossClearsOnceWithFlashAndPointsIndicator() {
        // AC-1: one accepted cross clears the union once — the flash
        // covers the 15 cleared cells and the indicator reads the 49
        // points (docs/RULES.md reference case), while the logical
        // board is already updated (the points header reads 49).
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ -> crossFreeState() }
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        settle()

        // Idle board: no feedback nodes.
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(0)

        // Select the dot (slot A) and tap the free intersection: the
        // move is accepted and the feedback fires once.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_1_5").performClick()
        settle()

        // The logical board is updated: the points header and the
        // cleared cells (the union is empty again — cleared once).
        composeTestRule.onNodeWithText("Points: 49").assertIsDisplayed()
        assertCellEmpty(1, 5)
        assertCellEmpty(1, 0)
        assertCellEmpty(0, 5)

        // The single cleanup response: one indicator with the points
        // and one flash per cleared cell (15 = row 1 + column 5 − 1).
        composeTestRule.onNodeWithTag("points_indicator").assertIsDisplayed()
        composeTestRule.onNodeWithText("+49").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(15)

        // AC-3: the controls stay free during the effect — the tray
        // accepts a new selection while the window is open. The frame
        // settles the semantics config (the selection marker) without
        // closing the window.
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        settle()
        assertSlotSelected(1)

        // The window ends on the frame clock: no residues afterwards.
        endFeedbackWindow()
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(0)
        // The points survive the effect: the score is not rolled back.
        settle()
        composeTestRule.onNodeWithText("Points: 49").assertIsDisplayed()
    }

    @Test
    fun resumeDoesNotRepeatTheFeedback() {
        // AC-1: the event is view state — a pause (ON_STOP) clears it
        // and a resume never replays the effect of the move.
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ -> crossFreeState() }
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        settle()

        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_1_5").performClick()
        settle()
        composeTestRule.onNodeWithTag("points_indicator").assertIsDisplayed()

        // The pause interrupts the effect cleanly. With the clock held
        // the hierarchy only settles on a frame, so the resume settles
        // before the assertions (probe-verified: the ON_STOP observer
        // clears the event and the selection; the frame makes it
        // visible to the semantics tree).
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeTestRule.waitForIdle()
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        settle()

        // The resume does not repeat it: no feedback nodes, and the
        // logical score is untouched.
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(0)
        settle()
        composeTestRule.onNodeWithText("Points: 49").assertIsDisplayed()
    }

    @Test
    fun allFeedbackOffPlaysTheSameWithoutVisuals() {
        // AC-2: with the feedback off the game plays the same — no
        // flash, no indicator, and the placements keep working (the
        // audio and haptic channels are no-ops here: the test injects
        // no sound and the emulator has no vibrator).
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ -> crossFreeState() }
        viewModel.updateSetting(FeedbackSetting.EFFECTS, false)
        viewModel.updateSetting(FeedbackSetting.SOUND, false)
        viewModel.updateSetting(FeedbackSetting.VIBRATION, false)
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        settle()

        // The cross is accepted: the score and the cleared cells are
        // the same as with the feedback on.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_1_5").performClick()
        settle()
        composeTestRule.onNodeWithText("Points: 49").assertIsDisplayed()
        assertCellEmpty(1, 5)

        // No feedback nodes at any point of the window (the clock is
        // held: the window never elapsed, yet nothing is rendered).
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(0)
        endFeedbackWindow()
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(0)

        // The game plays the same: another placement scores normally.
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        settle()
        settle()
        composeTestRule.onNodeWithText("Points: 50").assertIsDisplayed()
        assertCellOccupied(0, 0)
    }

    @Test
    fun reducedMotionKeepsThePointsWithoutAnimation() {
        // AC-2: reduced motion is the instant visual alternative — the
        // points information is preserved (the indicator reads +49)
        // and there is no flash (no motion). The window still ends on
        // the frame clock, so no residues remain.
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ -> crossFreeState() }
        viewModel.updateSetting(FeedbackSetting.REDUCED_MOTION, true)
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        settle()

        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_1_5").performClick()
        settle()

        // The points are kept, the flash never appears.
        composeTestRule.onNodeWithTag("points_indicator").assertIsDisplayed()
        composeTestRule.onNodeWithText("+49").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(0)

        // The window ends: no residues.
        endFeedbackWindow()
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(0)
    }

    @Test
    fun fastPlayReplacesTheEventWithoutResiduesOrBlockedControls() {
        // AC-3: fast play during the effect neither duplicates actions
        // nor leaves residues nor blocks controls — the second accepted
        // clearing move replaces the first event (one indicator, one
        // flash union at any time) and the tray stays clickable.
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ -> doubleRowFreeState() }
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        settle()

        // First clearing move: the horizontal pair at (0, 6) closes
        // row 0 — 8 cells and 14 points from streak zero.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_6").performClick()
        settle()
        composeTestRule.onNodeWithText("+14").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(8)

        // Fast play: the second clearing move before the window ends —
        // the pair at (7, 0) closes row 7 (18 points, streak 2). The
        // event is replaced, never stacked: still one indicator and
        // one flash union of 8 cells.
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        composeTestRule.onNodeWithTag("cell_7_0").performClick()
        settle()
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(1)
        composeTestRule.onNodeWithText("+18").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(8)
        // The controls stayed free: both placements were accepted.
        composeTestRule.onNodeWithText("Points: 32").assertIsDisplayed()

        // The window ends: no residues.
        endFeedbackWindow()
        composeTestRule.onAllNodesWithTag("points_indicator").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("clear_flash").assertCountEquals(0)
    }

    // region Clock helpers (autoAdvance = false discipline).

    /**
     * Runs the pending recomposition and one frame: with the clock
     * held, a state change updates the semantics tree but the layout
     * only catches up when a frame runs, so a displayed assertion
     * needs this settle first. The step is far below the feedback
     * window, so the effect stays open.
     */
    private fun settle() {
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.advanceTimeBy(LAYOUT_FRAME_MS)
    }

    /**
     * Runs the clock past the feedback window (the flash plus the
     * points indicator) so the effect completes and clears itself,
     * then waits for the removal to recompose.
     */
    private fun endFeedbackWindow() {
        composeTestRule.mainClock.advanceTimeBy(POINTS_INDICATOR_MS + WINDOW_MARGIN_MS)
        composeTestRule.waitForIdle()
    }

    // endregion

    // region Fixtures (reproducible data, docs/RULES.md reference cases).

    /**
     * The cross of docs/RULES.md as a Free session: row 1 and column 5
     * full except the free intersection (1, 5), the rest empty, and the
     * dot in every slot. The dot at the intersection clears 15 cells
     * and adds exactly 49 points from streak zero (n=1, L=2).
     */
    private fun crossFreeState(): GameState {
        val cells = mutableSetOf<Cell>()
        for (column in 0 until Board.SIZE) {
            if (column != CROSS_FREE_COLUMN) cells += Cell(CROSS_ROW, column)
        }
        for (row in 0 until Board.SIZE) {
            if (row != CROSS_ROW) cells += Cell(row, CROSS_FREE_COLUMN)
        }
        val game = newGame(0L)
        return game.copy(
            board = Board.of(cells),
            deal = game.deal.copy(tray = Tray(listOf(DOT, DOT, DOT))),
        )
    }

    /**
     * A Free session with two independent clearing moves: row 0 full
     * except (0, 6)–(0, 7) and row 7 full except (7, 0)–(7, 1), with
     * the horizontal pair in every slot. The pair at (0, 6) closes row
     * 0 (14 points, streak 1) and the pair at (7, 0) closes row 7
     * (18 points, streak 2) — the fast-play replacement journey.
     */
    private fun doubleRowFreeState(): GameState {
        val cells = mutableSetOf<Cell>()
        for (column in 0 until 6) cells += Cell(0, column)
        for (column in 2 until Board.SIZE) cells += Cell(7, column)
        val game = newGame(0L)
        return game.copy(
            board = Board.of(cells),
            deal = game.deal.copy(tray = Tray(listOf(PAIR_H, PAIR_H, PAIR_H))),
        )
    }

    // endregion

    // region Assertion helpers (tag + content description, no colors).

    /** The content description of the node with [testTag], joined as text. */
    private fun descriptionOf(testTag: String): String =
        composeTestRule.onNodeWithTag(testTag)
            .fetchSemanticsNode()
            .config
            .getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }
            ?.joinToString(" ")
            .orEmpty()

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
    }

    /** The slot [slot] must carry the selection marker. */
    private fun assertSlotSelected(slot: Int) {
        val description = descriptionOf("tray_slot_$slot")
        assertTrue(
            "slot $slot should be selected, was: $description",
            description.contains(SELECTED_MARKER),
        )
    }

    // endregion

    private companion object {
        /** The piece IDs of the fixtures, from the catalog order. */
        val DOT: PieceId = PieceId.of(0)
        val PAIR_H: PieceId = PieceId.of(1)

        /** The free intersection of the cross fixture (docs/RULES.md). */
        const val CROSS_ROW = 1
        const val CROSS_FREE_COLUMN = 5

        /** One layout frame with the clock held (probe-verified). */
        const val LAYOUT_FRAME_MS = 16L

        /** Margin so the window is over regardless of the frame delay. */
        const val WINDOW_MARGIN_MS = 200L

        /** Markers of the semantics published by the app (strings.xml). */
        const val SELECTED_MARKER = "Selected"
        const val OCCUPIED_MARKER = "occupied"
    }

    /**
     * Fixed seed source: every session gets the same seed
     * (reproducible data, norm of AGENTS.md). Nested and private, like
     * the fixture of AccessibilityNavigationTest — the top-level
     * fixture of GameScreenTest is private to its file and cannot be
     * shared.
     */
    private class FixedSeedSource(private val seed: Long) : SeedSource {
        override fun nextSeed(): Long = seed
    }
}