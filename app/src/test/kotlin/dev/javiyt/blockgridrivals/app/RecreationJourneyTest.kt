package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.assertCellOccupied
import dev.javiyt.blockgridrivals.app.harness.assertSlotSelected
import dev.javiyt.blockgridrivals.app.harness.awaitCondition
import dev.javiyt.blockgridrivals.app.harness.placeFirstAcceptedMove
import dev.javiyt.blockgridrivals.app.harness.progressStoreFor
import dev.javiyt.blockgridrivals.app.harness.realCampaign
import dev.javiyt.blockgridrivals.app.harness.tempSaveStore
import dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore
import dev.javiyt.blockgridrivals.app.save.SaveState
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * The recreation journeys of docs/tasks/T25.md (issue #25), which
 * distinguish — implementation point 2 — **recreating the Activity**
 * from **killing the process**:
 *
 * - **Recreation** (configuration change): the view state survives
 *   through the saveable registry — the route ([AppRoute] saved with
 *   `AppRouteSaver`) and the tray selection (`rememberSaveable` in
 *   [GameRoot]) come back — while the transient state (`remember`:
 *   the rejection, the live summary) is cleared. The session never
 *   leaves the [GameViewModel]: no disk is involved. The journey uses
 *   [StateRestorationTester], the sanctioned save/dispose/re-emit
 *   cycle of the Compose test library.
 * - **Process death**: a brand-new [GameViewModel] over the real
 *   [DataStoreGameSaveStore] of a per-test directory. The fresh
 *   process starts a new session; the saved one returns only from the
 *   store on disk and only through «Continue» ([PersistenceJourneyTest]
 *   walks the full UI journey of that restore). This is the
 *   instrumented analogue of the JVM process-death simulation of
 *   [GameViewModelSaveTest].
 *
 * The true process death in the background (the Activity stack torn
 * down by the system) cannot be produced from the instrumentation —
 * it is the documented manual journey of docs/MANUAL-TESTS.md
 * (`adb shell am kill` over a backgrounded app).
 *
 * No test is disabled; no retry masks a flake (issue out-of-scope).
 *
 * T44 (docs/tasks/T44.md): this file is the JVM/Robolectric copy of the
 * instrumented [RecreationJourneyTest] — the same 2 journeys, the same
 * fixtures and assertions, running on the JVM in the fast gate (no
 * device or emulator) on top of the shared harness. The androidTest
 * original stays untouched as the on-demand device tier. The JVM
 * [awaitCondition] replaces the instrumented wait: under Robolectric's
 * PAUSED main looper the deadline is bounded with the real monotonic
 * clock and every poll idles the looper, so the async DataStore
 * transactions (real background dispatchers) and the posted StateFlow
 * updates make progress, and a stalled save fails with a diagnostic
 * instead of hanging. [StateRestorationTester] is a pure Compose API
 * and the recreation journey runs as-is (T44, implementation point 3).
 * The instrumentation-only screenshot rule is dropped: a JVM failure
 * is reported through the Gradle HTML/XML reports.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RecreationJourneyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** One save directory per test: the preferences never leak. */
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun recreationKeepsTheRouteTheSelectionAndClearsTheTransientRejection() {
        // Recreation of the Activity: the session lives on in the same
        // ViewModel — no store is involved at all (saveStore = null).
        val restorationTester = StateRestorationTester(composeTestRule)
        val campaign = realCampaign()
        val viewModel = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
        )
        restorationTester.setContent {
            MaterialTheme {
                AppRoot(
                    viewModel = viewModel,
                    campaignResult = CampaignLoadResult.Success(campaign),
                )
            }
        }

        // Enter the Free game and place one piece (the reference tap
        // of the suite: slot 0 on an empty board is always accepted).
        composeTestRule.onNodeWithTag("home_free").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        composeTestRule.assertCellOccupied(0, 0)

        // Select the second slot and trigger a transient rejection on
        // the occupied cell: the reason is `remember` view state.
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        composeTestRule.onNodeWithTag("rejection_message").assertIsDisplayed()

        // Recreate: save the view state, dispose the composition and
        // re-emit it with the restored state.
        restorationTester.emulateSavedInstanceStateRestore()

        // The route survives (rememberSaveable): still in the Free game.
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        // The board is untouched: the session never left the ViewModel.
        composeTestRule.assertCellOccupied(0, 0)
        // The selection is saveable view state: it survives.
        composeTestRule.assertSlotSelected(1)
        // The rejection is transient view state (remember): cleared.
        composeTestRule.onAllNodesWithTag("rejection_message").assertCountEquals(0)
        // The session is exactly the one before the recreation.
        assertEquals(1L, viewModel.state.value.turn)
    }

    @Test
    fun processDeathRestoresOnlyThroughTheStoreWhileRecreationKeepsTheLiveSession() {
        // The distinction of implementation point 2, at the model
        // level: the live instance keeps its session untouched
        // (recreation needs no disk), while a brand-new instance over
        // the same directory restores only from the store and only
        // through the explicit «Continue».
        val store = tempSaveStore(temporaryFolder.root)
        val campaign = realCampaign()
        val live = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
            saveStore = store,
        )
        placeFirstAcceptedMove(live, slot = 0)
        awaitCondition("the live session to be saved") {
            live.saveState.value is SaveState.Saved
        }
        val finalState = live.state.value
        assertEquals(1L, finalState.turn)

        // Recreation: the same instance — the session is intact and
        // nothing was read from the disk.
        assertEquals(finalState, live.state.value)

        // Process death: the fresh process publishes a new session and
        // offers the saved one only after the load lands.
        val reborn = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
            saveStore = store,
        )
        awaitCondition("the reborn process to offer «Continue»") {
            reborn.savedSessions.value.canContinueFree
        }
        assertEquals("a fresh process starts a new session", 0L, reborn.state.value.turn)

        // «Continue» restores the session from the store: the whole
        // state — board, points, turn, streak, tray and deal — comes
        // back identical (the GameViewModelSaveTest precedent).
        assertTrue("«Continue» must restore the saved session", reborn.resumeFree())
        assertEquals(finalState, reborn.state.value)
        assertEquals(live.record.value, reborn.record.value)
    }

    // region Helpers.

    private companion object {
        /** The fixed seed of the suite: reproducible deals. */
        const val FIXED_SEED = 0L
    }

    // endregion
}