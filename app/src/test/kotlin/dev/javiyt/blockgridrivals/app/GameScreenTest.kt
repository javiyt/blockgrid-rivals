package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveOutcome
import dev.javiyt.blockgridrivals.app.save.SaveState
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.newDailyGame
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import java.io.IOException
import java.time.LocalDate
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
 *
 * The drag of docs/tasks/T10.md (issue #10) adds: the equivalence
 * between tap and drag against an engine reference run, the invalid
 * release that preserves the tray, the streak and the deal state, and
 * the preview semantics (silhouette, candidate lines, validity) that
 * keep the tests independent from colors.
 *
 * T18 (docs/tasks/T18.md) adds the record of the Free end panel
 * (AC-6), the save-failure banner with its retry (AC-3/D7) and the
 * cancellation of the transient interaction on `ON_STOP` (AC-8/D8).
 * The rule is [createAndroidComposeRule]: [GameRoot] installs a
 * lifecycle observer (D8), which needs a real [ComponentActivity] as
 * the lifecycle owner — the plain `createComposeRule` has no lifecycle
 * owner and the observer would throw.
 *
 * T42 (docs/tasks/T42.md): this file is the JVM/Robolectric reference
 * copy of the instrumented [GameScreenTest] — the same 11 journeys,
 * the same fixtures and assertions, running on the JVM in the fast
 * gate (no device or emulator). The androidTest original stays
 * untouched as the on-device tier.
 */
@RunWith(AndroidJUnit4::class)
class GameScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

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

    @Test
    fun equivalentTapAndDragProduceTheSameGame() {
        // AC-1 (T10): tapping the anchor and dragging to the same
        // anchor produce the same GameState — points, turn, tray,
        // board occupancy, streak and deal state — against an engine
        // reference run (reproducible data: seed 0).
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

        // Run 2: restart the same seed (fixed source) and drag to the
        // same anchor. pairV is 2 tall, so the finger lands on the cell
        // below the anchor: cell (4, 2) shows the box at (3, 2).
        viewModel.restart()
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        dragOnBoard(fromRow = 6, fromColumn = 4, toRow = 4, toColumn = 2)
        val dragState = viewModel.state.value

        // One drag produced exactly one action: the same game as the tap.
        assertEquals("tap and drag must produce the same game", tapState, dragState)
        assertEquals(referenceState, dragState)
        // Concrete values: 2 points, turn 1, streak 0, the tray without
        // slot A, the occupancy of pairV and the deal state untouched.
        assertEquals(2L, dragState.points)
        assertEquals(1L, dragState.turn)
        assertEquals(0, dragState.streak)
        val expectedTray = initialTray.mapIndexed { index, piece ->
            if (index == 0) null else piece
        }
        assertEquals(expectedTray, dragState.deal.tray.pieces)
        assertTrue(dragState.board.contains(Cell(3, 2)))
        assertTrue(dragState.board.contains(Cell(4, 2)))
        assertFalse(dragState.board.contains(Cell(2, 2)))
        assertEquals(referenceState.deal.state, dragState.deal.state)
        // The selection is cleared after an accepted drag (T09, point 2).
        assertNotSlotSelected(0)
    }

    @Test
    fun invalidDragReleasePreservesTrayStreakAndDealState() {
        // AC-2 (T10): an invalid release preserves the tray, the streak
        // and the deal state; the rejection is explained and the
        // selection stays, like the rejected tap of T09.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        // Place pairV at (0, 0) by tap: it occupies (0, 0) and (1, 0).
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        val before = viewModel.state.value
        assertEquals(2L, before.points)

        // Select B (trioH) and drag to the anchor (0, 0): the finger
        // lands on cell (0, 0) (trioH is 1 tall). The box covers
        // (0, 0), (0, 1) and (0, 2): (0, 0) is occupied, so the
        // release is refused by the engine.
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        dragOnBoard(fromRow = 5, fromColumn = 5, toRow = 0, toColumn = 0)

        // The state was not modified: tray, streak and deal state
        // preserved (the engine rejected without publishing).
        val after = viewModel.state.value
        assertEquals(before, after)
        assertEquals(before.deal.tray.pieces, after.deal.tray.pieces)
        assertEquals(before.streak, after.streak)
        assertEquals(before.deal.state, after.deal.state)
        // The rejection is explained and the selection stays (T09, p. 1).
        composeTestRule.onNodeWithTag("rejection_message").assertIsDisplayed()
        composeTestRule.onNodeWithText(OVERLAP_EXPLANATION).assertIsDisplayed()
        assertSlotSelected(1)
        // The release used exactly the anchor shown: it stays marked.
        assertAnchorMarked(0, 0)
    }

    @Test
    fun dragPreviewMarksSilhouetteLinesAndValidityWithoutColors() {
        // AC-2c (T10): the preview marks the silhouette (inspect) and
        // the candidate lines (resolve), and publishes the validity, so
        // the tests do not depend on colors. Fixture: row 0 filled
        // except (0, 5), (0, 6) and (0, 7); trioH at anchor (0, 5)
        // completes the row.
        val rowWithoutTail = Board.of((0 until 5).map { Cell(0, it) })
        val gameState = newGame(0L).copy(board = rowWithoutTail)
        composeTestRule.setContent {
            MaterialTheme {
                GameScreen(
                    gameState = gameState,
                    selectedSlot = 1, // B: trioH with seed 0.
                    selectedAnchor = null,
                    dragAnchor = Anchor(0, 5), // as if mid-drag.
                    rejection = null,
                    onSlotTap = {},
                    onCellTap = { _, _ -> },
                    onDragAnchorChange = {},
                    onDragRelease = {},
                    onDragAbort = {},
                    onRestart = {},
                )
            }
        }

        // The silhouette: the three cells of trioH at (0, 5).
        assertCellPreviewPiece(0, 5)
        assertCellPreviewPiece(0, 6)
        assertCellPreviewPiece(0, 7)
        // The candidate line: the rest of the completed row 0.
        assertCellCandidateLine(0, 0)
        assertCellCandidateLine(0, 4)
        // A cell outside the line and the silhouette stays clean.
        assertCellClean(1, 0)
        // The validity is published on the anchor: placeable here.
        assertPreviewPlaceable(0, 5)
    }

    @Test
    fun invalidDragPreviewMarksTheAnchorAsBlocked() {
        // The error differs by shape and color (T10): an invalid
        // preview marks the anchor as blocked. pairV (2 tall) at anchor
        // (7, 7) goes off the board: inspect rejects it entirely and
        // keeps only the in-bounds cells of the silhouette.
        val gameState = newGame(0L)
        composeTestRule.setContent {
            MaterialTheme {
                GameScreen(
                    gameState = gameState,
                    selectedSlot = 0, // A: pairV with seed 0.
                    selectedAnchor = null,
                    dragAnchor = Anchor(7, 7),
                    rejection = null,
                    onSlotTap = {},
                    onCellTap = { _, _ -> },
                    onDragAnchorChange = {},
                    onDragRelease = {},
                    onDragAbort = {},
                    onRestart = {},
                )
            }
        }

        val anchorDescription = descriptionOf("cell_7_7")
        assertTrue(
            "the anchor (7, 7) should be marked and blocked, was: $anchorDescription",
            anchorDescription.contains(ANCHOR_MARKER) &&
                anchorDescription.contains(PREVIEW_BLOCKED_MARKER),
        )
        // The in-bounds silhouette cell keeps the piece marker.
        assertTrue(anchorDescription.contains(PREVIEW_PIECE_MARKER))
        // No candidate lines for an invalid preview.
        assertCellClean(0, 0)
    }

    @Test
    fun onStopClearsTheTransientInteraction() {
        // AC-8 (D8): going to the background cancels the transient
        // interaction — the selection, the marked anchor and the
        // rejection are view state and are cleared on `ON_STOP`. The
        // stable state and the save never depend on the lifecycle: the
        // save transaction ran in `submit`, when the pair was placed.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        // Place pairV at (0, 0), then select trioH and tap the occupied
        // cell: the rejection is explained, the selection stays and the
        // anchor (0, 0) is marked.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        assertSlotSelected(1)
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        composeTestRule.onNodeWithTag("rejection_message").assertIsDisplayed()
        assertAnchorMarked(0, 0)

        // The app goes to the background: ON_STOP. The Compose hierarchy
        // is not observable while the Activity is stopped, so the stable
        // state is read straight from the ViewModel and the view
        // assertions run once it is back in the foreground.
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

        // The stable state is untouched: the score and the turn survived
        // and the save does not depend on ON_STOP.
        assertEquals(2L, viewModel.state.value.points)
        assertEquals(1L, viewModel.state.value.turn)

        // Coming back to the foreground. ON_STOP cleared the transient
        // interaction and ON_START/ON_RESUME do not restore it, so the
        // clean view state is what we observe now.
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        // The transient interaction is cleared: no selection, no
        // marked anchor, no rejection.
        assertNotSlotSelected(1)
        val anchorDescription = descriptionOf("cell_0_0")
        assertFalse(
            "the anchor should be cleared at (0, 0), was: $anchorDescription",
            anchorDescription.contains(ANCHOR_MARKER),
        )
        composeTestRule.onAllNodesWithTag("rejection_message").assertCountEquals(0)

        // The placement survived and the view is clean after coming back.
        assertCellOccupied(0, 0)
        composeTestRule.onNodeWithText("Points: 2").assertIsDisplayed()
    }

    @Test
    fun endPanelShowsTheRecordOfTheFreeSession() {
        // AC-6: the Free end panel shows the result and the record —
        // the app-level maximum of points, which survives the restart.
        // The seam forces the terminal session (the fixture pattern of
        // this file): seed 0 plays normally, seed 1 is the LOST one.
        val viewModel = GameViewModel(SequenceSeedSource(0L, 1L)) { seed ->
            if (seed == 1L) {
                newGame(seed).copy(phase = GamePhase.LOST, points = 12)
            } else {
                newGame(seed)
            }
        }
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        // One accepted move grows the record to the points of the
        // session (the save is not involved: the record grows even
        // without a store, AC-2).
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        assertEquals(2L, viewModel.record.value)

        // The forced end: the panel shows the final score and the
        // record of the app, not the points of the new session.
        viewModel.restart()
        composeTestRule.onNodeWithTag("game_over").assertIsDisplayed()
        composeTestRule.onNodeWithText("Final score: 12").assertIsDisplayed()
        composeTestRule.onNodeWithTag("record_value").assertIsDisplayed()
        composeTestRule.onNodeWithText("Record: 2").assertIsDisplayed()
    }

    @Test
    fun saveFailureShowsTheBannerAndRetryClearsIt() {
        // AC-3 (D7): a refused write publishes SaveState.Failed and the
        // game shows the warning banner with its retry; the retry
        // re-enqueues the retained snapshot — the game state is
        // untouched and the action is not replayed.
        val store = FlakySaveStore()
        val viewModel = GameViewModel(FixedSeedSource(0L), saveStore = store)
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        // The accepted move triggers the save, which fails.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.saveState.value is SaveState.Failed
        }
        composeTestRule.onNodeWithTag("save_warning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("save_retry").assertIsDisplayed()
        val stateAfterFailure = viewModel.state.value

        // The retry rewrites the retained snapshot and the banner goes
        // away; the game state is exactly the one after the failure.
        composeTestRule.onNodeWithTag("save_retry").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.saveState.value is SaveState.Saved
        }
        composeTestRule.onAllNodesWithTag("save_warning").assertCountEquals(0)
        assertEquals(stateAfterFailure, viewModel.state.value)
        assertEquals(1, store.savedDocuments.size)
        assertEquals(1L, store.savedDocuments[0].revision)
    }

    @Test
    fun dailySessionShowsTheDateTheMirrorIndicatorAndTheGoalsCounter() {
        // T19: the daily session renders its identity — the start date
        // (data, never a clock reading) and the mirror indicator — and
        // the goals counter of the level of the day (the finite
        // batches). The geometry itself is never shown as data: the
        // board and the tray render the mirrored variant derived from
        // the mode by the engine.
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ ->
            newDailyGame(dailyCampaign(), dailyCampaignVersion(), dailyDate())
        }
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }

        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        // The goals counter (campaign HUD) of the level of the day.
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()
        // The daily identity bar: the challenge date and the mirror
        // indicator, stable test tags (T19).
        composeTestRule.onNodeWithTag("daily_info").assertIsDisplayed()
        composeTestRule.onNodeWithTag("daily_date").assertIsDisplayed()
        composeTestRule.onNodeWithText("Challenge: ${dailyDate()}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("daily_mirror").assertIsDisplayed()
        composeTestRule.onNodeWithText("Mirrored board").assertIsDisplayed()

        // The session is a daily one: mode, date and mirrored board
        // (the L01 top row mirrored to columns 2–7).
        val state = viewModel.state.value
        assertEquals(GameMode.DAILY, state.mode)
        assertEquals(dailyDate(), state.challengeDate)
        assertTrue("the mirrored top row must occupy column 7", state.board.contains(Cell(0, 7)))
        assertFalse("the mirrored top row must leave column 0 free", state.board.contains(Cell(0, 0)))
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

    /** The cell `(row, column)` is in the preview silhouette (T10). */
    private fun assertCellPreviewPiece(row: Int, column: Int) {
        val description = descriptionOf("cell_${row}_${column}")
        assertTrue(
            "cell ($row, $column) should be previewed as piece, was: $description",
            description.contains(PREVIEW_PIECE_MARKER),
        )
    }

    /** The cell `(row, column)` is in a candidate line (T10). */
    private fun assertCellCandidateLine(row: Int, column: Int) {
        val description = descriptionOf("cell_${row}_${column}")
        assertTrue(
            "cell ($row, $column) should be a candidate line, was: $description",
            description.contains(PREVIEW_LINE_MARKER),
        )
    }

    /** The cell `(row, column)` carries no preview marker (T10). */
    private fun assertCellClean(row: Int, column: Int) {
        val description = descriptionOf("cell_${row}_${column}")
        assertFalse(
            "cell ($row, $column) should be clean, was: $description",
            description.contains(PREVIEW_PIECE_MARKER) ||
                description.contains(PREVIEW_LINE_MARKER),
        )
    }

    /** The anchor `(row, column)` is previewed as placeable (T10). */
    private fun assertPreviewPlaceable(row: Int, column: Int) {
        val description = descriptionOf("cell_${row}_${column}")
        assertTrue(
            "the anchor ($row, $column) should be placeable, was: $description",
            description.contains(ANCHOR_MARKER) &&
                description.contains(PREVIEW_PLACEABLE_MARKER),
        )
    }

    /**
     * Drags on the board from the center of cell (fromRow, fromColumn)
     * to the center of cell (toRow, toColumn), in small steps so the
     * drag detector exceeds its slop (T10). The coordinates are local to
     * the grid node, the space where the drag computes the anchor.
     */
    private fun dragOnBoard(fromRow: Int, fromColumn: Int, toRow: Int, toColumn: Int) {
        val grid = composeTestRule.onNodeWithTag("board_grid").fetchSemanticsNode()
        val gridLeft = grid.boundsInRoot.left
        val gridTop = grid.boundsInRoot.top

        fun cellCenterLocal(row: Int, column: Int): Offset {
            val bounds = composeTestRule.onNodeWithTag("cell_${row}_${column}")
                .fetchSemanticsNode()
                .boundsInRoot
            return Offset(
                (bounds.left + bounds.right) / 2f - gridLeft,
                (bounds.top + bounds.bottom) / 2f - gridTop,
            )
        }

        val start = cellCenterLocal(fromRow, fromColumn)
        val end = cellCenterLocal(toRow, toColumn)
        val steps = 6
        val stepX = (end.x - start.x) / steps
        val stepY = (end.y - start.y) / steps
        composeTestRule.onNodeWithTag("board_grid").performTouchInput {
            down(start)
            repeat(steps) { moveBy(Offset(stepX, stepY)) }
            up()
        }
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

        /** Markers of the drag preview semantics (T10, strings.xml). */
        const val PREVIEW_PLACEABLE_MARKER = "placeable"
        const val PREVIEW_BLOCKED_MARKER = "blocked"
        const val PREVIEW_PIECE_MARKER = "piece"
        const val PREVIEW_LINE_MARKER = "line"

        /** English text of the overlap rejection (strings.xml). */
        const val OVERLAP_EXPLANATION = "The piece overlaps occupied cells."
    }
}

/**
 * Sequential seed source: each session creation asks for the next
 * seed, so a restart gets a new session identity (T09, point 3).
 */
private class SequenceSeedSource(vararg seeds: Long) : SeedSource {
    private val remaining = ArrayDeque(seeds.toList())

    override fun nextSeed(): Long = remaining.removeFirst()
}

/**
 * Save store that refuses the first write and accepts the rest,
 * counting the documents that reach it (the T18 AC-3 journey: the
 * banner appears, the retry rewrites the retained snapshot).
 */
private class FlakySaveStore : GameSaveStore {
    val savedDocuments = mutableListOf<SaveDocument>()
    private var failNext = true

    override suspend fun save(document: SaveDocument): SaveOutcome {
        if (failNext) {
            failNext = false
            return SaveOutcome.IoError(IOException("simulated write failure"))
        }
        savedDocuments += document
        return SaveOutcome.Saved
    }

    override suspend fun load(): LoadResult = LoadResult.Absent
}
/**
 * Daily fixtures of T19 (docs/tasks/T19.md): a single-level catalog of
 * the same shape as the real campaign and a fixed date, so the daily
 * session is reproducible data and the UI assertions do not depend on
 * the device clock.
 */
private fun dailyCampaignVersion(): Int = 1

private fun dailyDate(): LocalDate = LocalDate.of(2025, 6, 17)

private fun dailyCampaign(): Campaign = Campaign(
    version = dailyCampaignVersion(),
    shapes = ShapeCatalog.shapes.map { it.code },
    levels = listOf(
        CampaignLevel(
            id = "L01",
            chapter = 1,
            board = listOf(
                "XXXXXX..",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
            ),
            trays = listOf(listOf(PieceId(0), PieceId(1), PieceId(2))),
            goalLines = 1,
            goalGems = 0,
        ),
    ),
)
