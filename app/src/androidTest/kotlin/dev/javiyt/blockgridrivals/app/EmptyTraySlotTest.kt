package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.harness.MARKER_EMPTY
import dev.javiyt.blockgridrivals.app.harness.MARKER_SELECTED
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.assertCellEmpty
import dev.javiyt.blockgridrivals.app.harness.assertSlotSelected
import dev.javiyt.blockgridrivals.app.harness.descriptionOf
import dev.javiyt.blockgridrivals.app.harness.placeFirstAcceptedMove
import dev.javiyt.blockgridrivals.app.harness.settle
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.Tray
import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Acceptance criteria of docs/tasks/T49.md (issue #82): a tray slot
 * without a piece is fully inert — not clickable, never selected,
 * never highlighted, never producing a rejection, and announced to
 * TalkBack as empty. When the batch is replenished (Free) or the
 * finite batches continue (campaign and daily), today's semantics
 * resume.
 *
 * The fixtures are the seams the suite already uses: the `newSession`
 * factory seam of [GameViewModel] injects a tray with a spent slot
 * (the [GameScreenFeedbackTest] precedent), and the real seed-0 Free
 * session spends the three pieces through the engine probe
 * ([placeFirstAcceptedMove]) so the joint replenishment of
 * docs/RULES.md «Free mode» is reproducible data. The assertions are
 * the published state words and the semantics config — never colors
 * (the harness convention, T25).
 *
 * The gap is tapped with `down(center); up()` instead of
 * `performClick()`: after the fix the node publishes no click action
 * and `performClick` throws on a non-clickable node — the inertness
 * itself is asserted through the semantics config
 * (`SemanticsActions.OnClick`, the click key of this Compose version).
 */
@RunWith(AndroidJUnit4::class)
class EmptyTraySlotTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun emptySlotIgnoresTheTapAndTheFollowingBoardTap() {
        // The injected tray spends slot A: the gap stays until the
        // batch is replenished (docs/RULES.md «Free mode»).
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ -> emptySlotFreeState() }
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        composeTestRule.settle()

        // The gap is announced as empty and never selected, before the tap.
        val before = composeTestRule.descriptionOf("tray_slot_0")
        assertTrue("slot A must read as empty but got: $before", before.contains(MARKER_EMPTY))
        assertFalse("slot A must not be selected but got: $before", before.contains(MARKER_SELECTED))

        // Tapping the gap changes nothing (AC-1 of the sheet): the
        // touch lands on an inert node.
        tapInertGap()
        composeTestRule.settle()

        // No selection, no cursor, no rejection: the state words are the
        // same and the model never moved (no turn, no points).
        val after = composeTestRule.descriptionOf("tray_slot_0")
        assertTrue("slot A must still read as empty but got: $after", after.contains(MARKER_EMPTY))
        assertFalse("slot A must not become selected but got: $after", after.contains(MARKER_SELECTED))
        composeTestRule.onAllNodesWithTag("cursor_controls").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("rejection_message").assertCountEquals(0)
        assertEquals(0L, viewModel.state.value.turn)
        assertEquals(0L, viewModel.state.value.points)

        // The following board tap behaves as with no selection: the cell
        // stays empty and no INVALID_SLOT message appears — the intent is
        // never dispatched, so the engine guard is never reached (the
        // UI guard is defence in depth, the engine stays the last line).
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        composeTestRule.settle()
        composeTestRule.assertCellEmpty(0, 0)
        composeTestRule.onAllNodesWithTag("rejection_message").assertCountEquals(0)
        assertEquals(0L, viewModel.state.value.turn)
        assertEquals(0L, viewModel.state.value.points)
    }

    @Test
    fun emptySlotPublishesNoClickActionAndNeverTheSelectedDescription() {
        // AC-2 of the sheet: the semantics check — the empty slot is
        // announced as empty, is not clickable, and never shows the
        // selected description while empty.
        val viewModel = GameViewModel(FixedSeedSource(0L)) { _ -> emptySlotFreeState() }
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        composeTestRule.settle()

        // The gap is not an action for TalkBack: no click semantics.
        val gap = composeTestRule.onNodeWithTag("tray_slot_0").fetchSemanticsNode()
        assertNull(
            "the empty slot must not publish a click action",
            gap.config.getOrElseNullable(SemanticsActions.OnClick) { null },
        )
        // The occupied slots keep the click action (the contrast that
        // proves the assertion is meaningful).
        val occupied = composeTestRule.onNodeWithTag("tray_slot_1").fetchSemanticsNode()
        assertNotNull(
            "the occupied slot must keep the click action",
            occupied.config.getOrElseNullable(SemanticsActions.OnClick) { null },
        )

        // The description reads «Slot A: empty» — never the selected one.
        val before = composeTestRule.descriptionOf("tray_slot_0")
        assertTrue("slot A must read as empty but got: $before", before.contains(MARKER_EMPTY))
        assertFalse("slot A must not be selected but got: $before", before.contains(MARKER_SELECTED))

        // Tapping the gap (inert) never applies the selected description.
        tapInertGap()
        composeTestRule.settle()
        val after = composeTestRule.descriptionOf("tray_slot_0")
        assertTrue("slot A must still read as empty but got: $after", after.contains(MARKER_EMPTY))
        assertFalse(
            "slot A must never show the selected description but got: $after",
            after.contains(MARKER_SELECTED),
        )
        assertNull(
            "the empty slot must not publish a click action after the tap",
            composeTestRule.onNodeWithTag("tray_slot_0")
                .fetchSemanticsNode()
                .config
                .getOrElseNullable(SemanticsActions.OnClick) { null },
        )
    }

    @Test
    fun spendingTheThreePiecesRefillsTheTrayAndTheSlotsBecomeInteractive() {
        // AC-3 of the sheet: the real seed-0 Free session spends the
        // three pieces through the engine probe; the joint replenishment
        // deals the next batch and the slots become interactive again
        // with today's semantics.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        composeTestRule.setContent {
            MaterialTheme { GameRoot(viewModel) }
        }
        composeTestRule.settle()

        placeFirstAcceptedMove(viewModel, 0)
        composeTestRule.settle()
        placeFirstAcceptedMove(viewModel, 1)
        composeTestRule.settle()
        placeFirstAcceptedMove(viewModel, 2)
        composeTestRule.settle()

        // The tray refilled: no slot reads as empty any more.
        for (slot in 0..2) {
            val description = composeTestRule.descriptionOf("tray_slot_$slot")
            assertFalse(
                "slot $slot must be refilled but reads: $description",
                description.contains(MARKER_EMPTY),
            )
        }

        // Tapping slot A selects it again (the selection marker is back:
        // the gap became an occupied slot).
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.settle()
        composeTestRule.assertSlotSelected(0)
    }

    // region Interactions and fixtures (reproducible data).

    /**
     * Taps the inert gap of slot A: the node publishes no click action,
     * so the touch is injected directly (`down` at the node center and
     * `up`) — `performClick` would throw on a non-clickable node.
     */
    private fun tapInertGap() {
        composeTestRule.onNodeWithTag("tray_slot_0").performTouchInput {
            down(center)
            up()
        }
    }

    /**
     * A Free session with slot A spent: the gap stays until the batch
     * is replenished, exactly like a real session after placing the
     * first piece (the `newSession` seam of [GameViewModel], the
     * [GameScreenFeedbackTest] precedent).
     */
    private fun emptySlotFreeState(): GameState {
        val game = newGame(0L)
        return game.copy(
            deal = game.deal.copy(tray = Tray(listOf(null, PAIR_H, PAIR_H))),
        )
    }

    /** The piece IDs of the fixtures, from the catalog order. */
    private companion object {
        val PAIR_H: PieceId = PieceId.of(1)
    }

    // endregion
}
