package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.descriptionOf
import dev.javiyt.blockgridrivals.app.harness.textOf
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Acceptance criteria of docs/tasks/T23.md (issue #23), migrated to
 * the JVM tier by T43 (docs/tasks/T43.md): the same 8 journeys as the
 * instrumented [AccessibilityNavigationTest] — which stays untouched
 * as the on-demand device tier — running on the JVM through
 * Robolectric on top of the shared harness. The cursor is driven
 * through the real key dispatch (`requestFocus()` on the board plus
 * `performKeyInput`, which sends the events through the view
 * hierarchy), so the tests verify the keyboard and d-pad path end to
 * end; the touch alternative is verified through the buttons of the
 * cluster. The fixtures are the reproducible ones of GameScreenTest:
 * seed 0 deals [pairV, trioH, step] and the `newSession` seam forces
 * the terminal state. No network, no permissions, no device-specific
 * data.
 *
 * The coverage map (the issue registers the rest as manual):
 * - AC-2 `cursorNavigationReproducesTheTapTurn` and
 *   `focusSurvivesScoringRecomposition`: the cursor produces the
 *   identical game as the tap against the engine reference, and the
 *   focus on the board survives the scoring recomposition.
 * - AC-3 `previewDoesNotAnnounceContinuously` and
 *   `cursorIsLimitedAtTheFourEdges`: the live summary changes only on
 *   confirmed actions (one live region in the whole tree) and the
 *   cursor stays on the board at the four edges (the clamp arithmetic
 *   is locked by BoardGeometryTest).
 * - AC-4 `traySlotsDescribeThePiecesInWords`: the pieces are described
 *   in words (name, dimensions, pattern).
 * - AC-5 `cursorControlsReachFortyEightDpAndMoveTheCursorByTouch`:
 *   the controls reach the 48 dp target size and the arrows move the
 *   cursor by touch.
 * - AC-6 `focusReachesTheBoardAndReturnsAfterPauseAndEnd`: the end
 *   panel primary action receives the focus at the end and the focus
 *   survives the pause.
 *
 * AC-1 (the TalkBack journey) stays manual: the announcements cannot
 * be observed from the instrumentation.
 *
 * JVM adaptation (T43): the harness [FixedSeedSource], [descriptionOf]
 * and [textOf] replace the local duplicates; the sequential seed source
 * stays nested so it cannot collide package-wide with the private
 * fixtures of GameScreenTest (T43 norm: migrated fakes are nested or
 * private inside their class). The key dispatch is the real view-
 * hierarchy path, kept verbatim from the instrumented original — the
 * no-skip rule (T43 AC-1) binds: a failing mechanism is fixed, never
 * skipped.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AccessibilityNavigationTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun cursorNavigationReproducesTheTapTurn() {
        // AC-2 (T23): moving the cursor with the arrow keys and
        // confirming with Enter produces the same GameState as tapping
        // the anchor — the confirmation reuses the tap path, the
        // identical intent (reproducible data: seed 0, tray
        // [pairV, trioH, step]).
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        val initialTray = viewModel.state.value.deal.tray.pieces

        // Reference: the engine plays pairV at anchor (3, 2) on seed 0.
        val reference = play(
            newGame(0L),
            PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(3, 2)),
        )
        assertTrue(reference is PlayResult.Accepted)
        val referenceState = (reference as PlayResult.Accepted).state

        // Run 1: select A and tap the anchor (3, 2).
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_3_2").performClick()
        val tapState = viewModel.state.value
        assertEquals(referenceState, tapState)

        // Run 2: restart the same seed and navigate with the cursor:
        // three downs and two rights land the cursor on (3, 2); pairV
        // is 2 tall, so the anchor is the cursor cell (3 <= 8 - 2).
        viewModel.restart()
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        // The cursor activates at the origin and the position is
        // announced as plain text (never a live region, AC-3).
        composeTestRule.onNodeWithTag("cursor_position").assertIsDisplayed()
        composeTestRule.onNodeWithTag("board_grid").requestFocus()
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
        }
        // The preview follows the cursor: the anchor cell (3, 2) is
        // marked and placeable before confirming.
        assertPreviewPlaceable(3, 2)
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.Enter)
        }
        val cursorState = viewModel.state.value

        // One confirmation produced exactly one action: the same game
        // as the tap and as the engine reference.
        assertEquals("cursor and tap must produce the same game", tapState, cursorState)
        assertEquals(referenceState, cursorState)
        assertEquals(2L, cursorState.points)
        assertEquals(1L, cursorState.turn)
        val expectedTray = initialTray.mapIndexed { index, piece ->
            if (index == 0) null else piece
        }
        assertEquals(expectedTray, cursorState.deal.tray.pieces)
        // The accepted placement clears the cursor: the controls appear
        // only while navigating (AC-5).
        composeTestRule.onAllNodesWithTag("cursor_controls").assertCountEquals(0)
    }

    @Test
    fun focusSurvivesScoringRecomposition() {
        // AC-2 (T23): the focus on the board survives the scoring
        // recomposition of an accepted placement — the cursor user
        // keeps the focus after each move.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("board_grid").requestFocus()
        composeTestRule.onNodeWithTag("board_grid").assertIsFocused()

        // Confirm with the keyboard: one down lands the cursor on
        // (1, 0) and pairV (2 tall) fits below it — the placement
        // scores and the header recomposes.
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.Enter)
        }
        assertEquals(2L, viewModel.state.value.points)
        assertEquals(1L, viewModel.state.value.turn)
        // The focus is still on the board after the scoring.
        composeTestRule.onNodeWithTag("board_grid").assertIsFocused()
    }

    @Test
    fun previewDoesNotAnnounceContinuously() {
        // AC-3 (T23): moving the cursor never changes the live summary
        // — one announcement per confirmed action, and exactly one
        // live region in the whole tree. The preview nodes (cells,
        // cursor position) carry no live region.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        // No summary before any action, and selecting is not a
        // confirmed action: the summary stays absent.
        composeTestRule.onAllNodesWithTag("action_summary").assertCountEquals(0)
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onAllNodesWithTag("action_summary").assertCountEquals(0)

        // Move the cursor: the position text changes, the summary
        // stays absent.
        composeTestRule.onNodeWithTag("board_grid").requestFocus()
        repeat(5) {
            composeTestRule.onNodeWithTag("board_grid").performKeyInput {
                pressKey(Key.DirectionDown)
            }
        }
        assertTrue(composeTestRule.textOf("cursor_position").contains("row 5"))
        composeTestRule.onAllNodesWithTag("action_summary").assertCountEquals(0)

        // Confirm: the summary appears once, with the outcome.
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.Enter)
        }
        val summaryAfterConfirm = composeTestRule.descriptionOf("action_summary")
        assertTrue(summaryAfterConfirm.contains("Points: 2"))
        assertTrue(summaryAfterConfirm.contains("Turn: 1"))
        composeTestRule.onAllNodesWithTag("action_summary").assertCountEquals(1)

        // The only live region of the screen is the summary: walk the
        // semantics tree (unmerged) and count the nodes carrying one.
        val liveRegions = composeTestRule
            .onAllNodes(
                SemanticsMatcher("has live region") { node ->
                    node.config.getOrElseNullable(SemanticsProperties.LiveRegion) { null } != null
                },
                useUnmergedTree = true,
            )
            .fetchSemanticsNodes()
            .size
        assertEquals("exactly one live region: the summary", 1, liveRegions)

        // A second confirmed action changes the summary once more
        // (turn 2); the cursor reactivates at the origin on the new
        // selection and the confirmation is accepted on the empty row.
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.Enter)
        }
        val summarySecond = composeTestRule.descriptionOf("action_summary")
        assertNotEquals(summaryAfterConfirm, summarySecond)
        assertTrue(summarySecond.contains("Turn: 2"))
    }

    @Test
    fun cursorIsLimitedAtTheFourEdges() {
        // AC-3 (T23): the cursor is limited at the four edges of the
        // board — up at row 0, left at column 0, down at row 7 and
        // right at column 7 keep it on the board (the clamp arithmetic
        // is locked by BoardGeometryTest).
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("board_grid").requestFocus()

        // Up and left at the origin: the cursor stays at (0, 0).
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionLeft)
        }
        assertTrue(composeTestRule.textOf("cursor_position").contains("row 0, column 0"))

        // Down and right past the far edge: the cursor stays at (7, 7).
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            repeat(10) { pressKey(Key.DirectionDown) }
            repeat(10) { pressKey(Key.DirectionRight) }
        }
        assertTrue(composeTestRule.textOf("cursor_position").contains("row 7, column 7"))

        // The anchor of the 1×2 pairV at the far corner clamps the row
        // to 6 and keeps the column at 7 — BoardGeometry.anchorForCursor
        // clamps each axis by the piece extent (8-height, 8-width), so
        // a 1-wide piece never clamps the column. The confirmation at
        // the edge is accepted on the empty board and the piece
        // occupies (6, 7) and (7, 7).
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.Enter)
        }
        assertEquals(2L, viewModel.state.value.points)
        assertTrue(viewModel.state.value.board.contains(Cell(6, 7)))
        assertTrue(viewModel.state.value.board.contains(Cell(7, 7)))
        assertFalse(viewModel.state.value.board.contains(Cell(6, 6)))
    }

    @Test
    fun escapeCancelsTheCursorInteraction() {
        // AC-2/AC-6 (T23): Escape cancels the interaction — the same
        // cancellation as tapping the selected slot again (T09, point
        // 1): the selection and the cursor are cleared and the stable
        // state is untouched.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("board_grid").requestFocus()
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.DirectionDown)
        }
        composeTestRule.onNodeWithTag("board_grid").performKeyInput {
            pressKey(Key.Escape)
        }

        // The controls disappear, the selection is cleared and the
        // stable state never moved.
        composeTestRule.onAllNodesWithTag("cursor_controls").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("cursor_position").assertCountEquals(0)
        assertNotSlotSelected(0)
        assertEquals(0L, viewModel.state.value.points)
        assertEquals(0L, viewModel.state.value.turn)
    }

    @Test
    fun cursorControlsReachFortyEightDpAndMoveTheCursorByTouch() {
        // AC-5 (T23): the cursor controls are touch targets of at
        // least 48 dp (WCAG 2.5.5) — the arrows move the cursor by
        // touch, the alternative to the keyboard and the d-pad — and
        // the confirmation places the piece (the 64 cells keep the
        // T08/T10 geometry; the JVM test locks that no cell is
        // enlarged).
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        val density = composeTestRule.activity.resources.displayMetrics.density

        // Without a selection there are no cursor controls.
        composeTestRule.onAllNodesWithTag("cursor_controls").assertCountEquals(0)

        // Select A: the cluster appears with five 48 dp targets.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        for (tag in listOf(
            "cursor_up", "cursor_down", "cursor_left", "cursor_right", "cursor_confirm",
        )) {
            val bounds = composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "$tag should be at least 48 dp, was ${bounds.width}x${bounds.height} px",
                bounds.width >= 48f * density - 1f && bounds.height >= 48f * density - 1f,
            )
        }

        // The arrows move the cursor by touch: down and right land the
        // cursor on (1, 1) and the confirm places pairV there — the
        // same intent as the tap (cells (1, 1) and (2, 1)).
        composeTestRule.onNodeWithTag("cursor_down").performClick()
        composeTestRule.onNodeWithTag("cursor_right").performClick()
        assertTrue(composeTestRule.textOf("cursor_position").contains("row 1, column 1"))
        composeTestRule.onNodeWithTag("cursor_confirm").performClick()
        assertEquals(2L, viewModel.state.value.points)
        assertEquals(1L, viewModel.state.value.turn)
        assertTrue(viewModel.state.value.board.contains(Cell(1, 1)))
        assertTrue(viewModel.state.value.board.contains(Cell(2, 1)))
    }

    @Test
    fun traySlotsDescribeThePiecesInWords() {
        // AC-4 (T23): the tray slots describe their pieces with the
        // catalog name, the box dimensions and the occupancy pattern —
        // the shape in words, not by color alone (reproducible data:
        // seed 0, tray [pairV, trioH, step]).
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        val slotA = composeTestRule.descriptionOf("tray_slot_0")
        assertTrue(slotA.contains("pairV"))
        assertTrue(slotA.contains("1 by 2"))
        assertTrue(slotA.contains("pattern X/X"))
        val slotB = composeTestRule.descriptionOf("tray_slot_1")
        assertTrue(slotB.contains("trioH"))
        assertTrue(slotB.contains("3 by 1"))
        assertTrue(slotB.contains("pattern XXX"))

        // The header states the streak in words (AC-4).
        composeTestRule.onNodeWithText("Streak: 0").assertIsDisplayed()
    }

    @Test
    fun focusReachesTheBoardAndReturnsAfterPauseAndEnd() {
        // AC-6 (T23): the primary action of the end panel receives the
        // focus when the game ends (a keyboard, d-pad or switch user
        // lands on it without hunting), and the focus on the board
        // survives the pause. The terminal fixture forces the end:
        // seed 0 ends the game, the next seed plays normally.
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
        composeTestRule.waitForIdle()

        // The end panel is shown and «Another game» receives the
        // focus without any user action.
        composeTestRule.onNodeWithTag("another_game").assertIsDisplayed()
        composeTestRule.onNodeWithTag("another_game").assertIsFocused()

        // «Another game» restarts: the game plays again and the end
        // panel disappears.
        composeTestRule.onNodeWithTag("another_game").performClick()
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        composeTestRule.onAllNodesWithTag("another_game").assertCountEquals(0)

        // The board takes the focus and keeps it across the pause:
        // ON_STOP/ON_START do not touch the window focus.
        composeTestRule.onNodeWithTag("board_grid").requestFocus()
        composeTestRule.onNodeWithTag("board_grid").assertIsFocused()
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeTestRule.onNodeWithTag("board_grid").assertIsFocused()
    }

    // region Assertion helpers (tag + content description, no colors).

    /** The slot [slot] must not carry the selection marker. */
    private fun assertNotSlotSelected(slot: Int) {
        val description = composeTestRule.descriptionOf("tray_slot_$slot")
        assertFalse(
            "slot $slot should not be selected, was: $description",
            description.contains(SELECTED_MARKER),
        )
    }

    /** The anchor `(row, column)` is previewed as placeable (T10). */
    private fun assertPreviewPlaceable(row: Int, column: Int) {
        val description = composeTestRule.descriptionOf("cell_${row}_${column}")
        assertTrue(
            "the anchor ($row, $column) should be placeable, was: $description",
            description.contains(ANCHOR_MARKER) &&
                description.contains(PREVIEW_PLACEABLE_MARKER),
        )
    }

    // endregion

    private companion object {
        /** Markers of the semantics published by the app (strings.xml). */
        const val SELECTED_MARKER = "Selected"
        const val ANCHOR_MARKER = "Anchor"

        /** Marker of the placeable preview semantics (T10, strings.xml). */
        const val PREVIEW_PLACEABLE_MARKER = "placeable"
    }

    /**
     * Sequential seed source: each session creation asks for the next
     * seed, so a restart gets a new session identity (T09, point 3).
     * Nested inside the test because the package already carries the
     * private fixtures of GameScreenTest (T43 norm: migrated fakes
     * stay nested or private inside their class).
     */
    private class SequenceSeedSource(vararg seeds: Long) : SeedSource {
        private val remaining = ArrayDeque(seeds.toList())

        override fun nextSeed(): Long = remaining.removeFirst()
    }
}