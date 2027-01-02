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
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.MARKER_STAMPED
import dev.javiyt.blockgridrivals.app.harness.awaitCondition
import dev.javiyt.blockgridrivals.app.harness.assertCellOccupied
import dev.javiyt.blockgridrivals.app.harness.dailyDate
import dev.javiyt.blockgridrivals.app.harness.descriptionOf
import dev.javiyt.blockgridrivals.app.harness.placeFirstAcceptedMove
import dev.javiyt.blockgridrivals.app.harness.progressStoreFor
import dev.javiyt.blockgridrivals.app.harness.realCampaign
import dev.javiyt.blockgridrivals.app.harness.tempSaveStore
import dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveState
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * The persistence journeys of docs/tasks/T25.md (issue #25), run
 * against the real production classes: the real
 * [DataStoreGameSaveStore] over a per-test temporary directory (the
 * [org.junit.rules.TemporaryFolder] isolates the preferences between
 * tests, implementation point 1), the real [GameViewModel] with an
 * injected seed, and the real [AppRoot] composed through
 * [createAndroidComposeRule]. The stores enter through the model
 * constructor, never through the UI (the [RewardsJourneyTest] and
 * [GameViewModelSaveTest] precedents).
 *
 * Covered journeys (docs/tasks/T25.md, implementation point 2):
 *
 * - **first opening**: an empty store reports [LoadResult.Absent] and
 *   Home offers the plain Free entry — never «Continue», never «New
 *   game», never a save-issue notice.
 * - **load from disk**: a move of the first process reaches the real
 *   DataStore document; a brand-new ViewModel over the same directory
 *   (the instrumented analogue of a process death) offers «Continue»
 *   and restores the session through it.
 * - **daily stamp**: the daily victory of the reference day records the
 *   stamp in the same save transaction; a second process restores the
 *   calendar by union and the rewards screen shows the restored stamp.
 *
 * The distinction between recreating the Activity and killing the
 * process (implementation point 2) lives in [RecreationJourneyTest];
 * the true process death in the background is the documented manual
 * journey of docs/MANUAL-TESTS.md (`adb shell am kill`).
 *
 * `MainActivity` is never launched here: it hard-wires the process
 * singletons (`DataStoreGameSaveStore.shared`, `StampStore()`, …) and
 * would break the preference isolation of the suite; its wiring is
 * covered by construction (the seams of [GameViewModel]) and by the
 * JVM tests. No test is disabled; no retry masks a flake (issue
 * out-of-scope).
 *
 * T44 (docs/tasks/T44.md): this file is the JVM/Robolectric copy of the
 * instrumented [PersistenceJourneyTest] — the same 3 journeys, the same
 * fixtures and assertions, running on the JVM in the fast gate (no
 * device or emulator) on top of the shared harness. The androidTest
 * original stays untouched as the on-demand device tier. The JVM
 * [awaitCondition] replaces the instrumented wait: under Robolectric's
 * PAUSED main looper the deadline is bounded with the real monotonic
 * clock and every poll idles the looper, so the async DataStore
 * transactions (real background dispatchers) and the posted StateFlow
 * updates make progress, and a stalled save fails with a diagnostic
 * instead of hanging. The instrumentation-only screenshot rule is
 * dropped: a JVM failure is reported through the Gradle HTML/XML
 * reports. The single [tempSaveStore] instance of each test is shared
 * by every ViewModel of that test (DataStore forbids two live
 * instances over one file — the original pattern).
 */
@RunWith(AndroidJUnit4::class)
class PersistenceJourneyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** One save directory per test: the preferences never leak. */
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun firstOpeningOnAnEmptyStoreOffersFreeAndTheFirstMoveReachesTheDisk() {
        // The first-opening precondition: the store directory is empty,
        // so the load reports Absent before any DataStore access.
        val store = tempSaveStore(temporaryFolder.root)
        val absent = runBlocking { store.load() }
        assertTrue("expected Absent but got $absent", absent is LoadResult.Absent)

        val campaign = realCampaign()
        val viewModel = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
            saveStore = store,
        )
        setAppRoot(CampaignLoadResult.Success(campaign), viewModel)

        // First opening: no saved session and no save issue — Home
        // offers the plain Free entry, never «Continue» nor «New game»
        // and never a corrupt/future/IO notice.
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("home_continue_free").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("home_new_game_free").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("save_corrupted_notice").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("save_future_notice").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("save_io_notice").assertCountEquals(0)

        // The first move of the first opening reaches the real store on
        // disk: the save transaction runs inside the move (D3) and the
        // document exists in the store directory.
        composeTestRule.onNodeWithTag("home_free").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()

        awaitCondition("the first move to be saved") {
            viewModel.saveState.value is SaveState.Saved
        }
        assertTrue(
            "the save document must exist in the store directory",
            File(temporaryFolder.root, DataStoreGameSaveStore.FILE_NAME).exists(),
        )
    }

    @Test
    fun loadFromDiskRestoresTheSessionThroughTheContinueJourney() {
        val store = tempSaveStore(temporaryFolder.root)
        val campaign = realCampaign()

        // The first process: one move through the engine probe (no UI),
        // saved through the real store.
        val first = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
            saveStore = store,
        )
        val anchor = placeFirstAcceptedMove(first, slot = 0)
        awaitCondition("the first process to save the move") {
            first.saveState.value is SaveState.Saved
        }
        assertEquals(1L, first.state.value.turn)

        // The second process: a brand-new ViewModel over the same
        // directory. Nothing is restored until the user chooses
        // «Continue» (the offer comes from the loaded document).
        val second = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
            saveStore = store,
        )
        awaitCondition("the loaded document to offer «Continue»") {
            second.savedSessions.value.canContinueFree
        }

        setAppRoot(CampaignLoadResult.Success(campaign), second)
        composeTestRule.onNodeWithTag("home_continue_free").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_continue_free").performClick()

        // The saved session is restored: the Free game opens with the
        // board, the points and the turn of the first process.
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("Points: ${second.state.value.points}").assertIsDisplayed()
        composeTestRule.assertCellOccupied(anchor.row, anchor.column)
        assertEquals(
            "the restored session must equal the saved one",
            first.state.value,
            second.state.value,
        )
        assertEquals(1L, second.state.value.turn)
    }

    @Test
    fun theDailyStampSurvivesProcessDeathAndShowsInTheCalendar() {
        val store = tempSaveStore(temporaryFolder.root)
        val campaign = realCampaign()
        val date = dailyDate()
        val stamps = StampStore()

        // The first process wins the daily challenge of the reference
        // day: the reference move of the mirrored L01 (docs/RULES.md,
        // the RewardsJourneyTest precedent) — slot 0 at the anchor
        // (0, 0) closes the top row and wins.
        val first = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
            stamps,
            store,
            todayProvider = { date },
        )
        assertTrue("the daily challenge of the reference day must start", first.startDaily(campaign, campaign.version))
        val result = first.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 0)))
        assertTrue("the reference move must be accepted but got $result", result is PlayResult.Accepted)

        // The victory records the stamp in the same transaction as the
        // save document (T20, AC-3).
        awaitCondition("the daily victory to record the stamp") {
            stamps.stamps.value == listOf(0L)
        }
        awaitCondition("the victory document to be saved") {
            first.saveState.value is SaveState.Saved
        }

        // The second process: a fresh stamp store over the same
        // directory. The load restores the calendar by union
        // (applyLoadedProgress), so the stamp of the day won comes
        // back from the disk, not from memory.
        val secondStamps = StampStore()
        val second = GameViewModel(
            FixedSeedSource(FIXED_SEED),
            progressStoreFor(campaign),
            secondStamps,
            store,
            todayProvider = { date },
        )
        awaitCondition("the loaded document to restore the stamp") {
            secondStamps.stamps.value == listOf(0L)
        }

        // The rewards calendar of the second process shows the
        // restored stamp: one stamp per date, visible after the win.
        setAppRoot(CampaignLoadResult.Success(campaign), second)
        composeTestRule.onNodeWithTag("home_rewards").performClick()
        composeTestRule.onNodeWithTag("stamp_cell_1970-01-01").assertExists()
        val description = composeTestRule.descriptionOf("stamp_cell_1970-01-01")
        assertTrue(
            "the day won must be stamped but got: $description",
            description.contains(MARKER_STAMPED),
        )
    }

    // region Helpers.

    /**
     * Composes [AppRoot] with the given catalog result and the view
     * model built by the test (the [RewardsJourneyTest] precedent: the
     * stores enter through the constructor, never through the UI).
     */
    private fun setAppRoot(campaignResult: CampaignLoadResult, viewModel: GameViewModel) {
        composeTestRule.setContent {
            MaterialTheme {
                AppRoot(viewModel = viewModel, campaignResult = campaignResult)
            }
        }
    }

    // endregion

    private companion object {
        /** The fixed seed of the suite: reproducible deals. */
        const val FIXED_SEED = 0L
    }
}