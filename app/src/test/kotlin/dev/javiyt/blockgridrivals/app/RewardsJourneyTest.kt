package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.harness.descriptionOf
import dev.javiyt.blockgridrivals.app.harness.pressBack
import dev.javiyt.blockgridrivals.app.harness.realCampaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Acceptance criteria of docs/tasks/T20.md (issue #20), instrumented
 * against the real packaged campaign: the calendar of daily stamps and
 * the mosaic gallery are reachable from Home (AC-5), and the journey
 * never depends on colors — every state word is published as a content
 * description (stamped/no stamp, revealed/locked), the precedent of
 * [HomeAndMapScreenTest].
 *
 * The clock is injected through [GameViewModel.todayProvider]: the day
 * won is 1970-01-01 (epochDay 0), the reproducible reference day whose
 * mirrored L01 victory is the reference case of docs/RULES.md («piece A
 * at G1 closes the top row, adds 14» — mirrored: slot 0 at the anchor
 * (0, 0)). The calendar window is anchored on the same injected date,
 * so the stamped cell always exists in the window. The completed
 * chapter-1 mosaic is injected through the progress model constructor,
 * never through the UI (the [HomeAndMapScreenTest] precedent).
 *
 * No network, no permissions, no device-specific data. The journeys run
 * in airplane mode. No test is disabled.
 *
 * T44 (docs/tasks/T44.md): this file is the JVM/Robolectric copy of the
 * instrumented [RewardsJourneyTest] — the same 3 journeys, the same
 * fixtures and assertions, running on the JVM in the fast gate (no
 * device or emulator). The androidTest original stays untouched as the
 * on-demand device tier. The harness [realCampaign], [descriptionOf]
 * and [pressBack] replace the local duplicates; the state-word markers
 * and the English texts stay local (the original pattern — the harness
 * publishes the stamped/no-stamp words only). The `SeedSource { 0L }`
 * fixture is behaviour-identical to the harness [dev.javiyt.blockgridrivals.app.harness.FixedSeedSource].
 *
 * The class runs on the pixel_5 reference display (docs/MANUAL-TESTS.md:
 * 1080x2340 px at 440 dpi, about 393x846 dp) via the Robolectric
 * qualifier — the T43 precedent for the journeys that enter the game
 * screen. T44 evidence: the default display gives the daily game screen
 * (HUD + info + board) no space for the 8x8 board (BoardGeometry
 * throws «no space for an 8x8 board in 0.0 dp»), while the reference
 * display composes it exactly as the device tier does. The other two
 * migrated journey classes pass without a qualifier (T44 evidence); the
 * qualifier sweep is T45.
 */
@Config(qualifiers = "w393dp-h846dp-440dpi")
@RunWith(AndroidJUnit4::class)
class RewardsJourneyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun homeOpensTheRewardsScreenAndTheDailyVictoryStampsTheCalendar() {
        // AC-1 + AC-5: the rewards screen is reachable from Home; the
        // calendar starts empty (no invented stamp) and the daily
        // victory of the injected day stamps its date — one stamp per
        // date, visible in the calendar right after the win.
        val campaign = realCampaign()
        val dailyDate = LocalDate.ofEpochDay(0) // 1970-01-01, the reference day
        val stampStore = StampStore()
        val progressStore = CampaignProgressStore(campaign.levels.map { it.id })
        val viewModel = GameViewModel(
            SeedSource { 0L },
            progressStore,
            stampStore,
            todayProvider = { dailyDate },
        )
        setAppRoot(CampaignLoadResult.Success(campaign), viewModel)

        // AC-5: the entry is on Home, regardless of the catalog state.
        composeTestRule.onNodeWithTag("home_rewards").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_rewards").performClick()

        // The calendar and the gallery of the fresh install: the
        // calendar explains the absence, the gallery derives the locked
        // mosaics from the empty unlocks (AC-2).
        composeTestRule.onNodeWithTag("rewards_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("rewards_calendar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("rewards_no_stamps").assertIsDisplayed()
        composeTestRule.onNodeWithTag("rewards_gallery").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mosaic_chapter_1").assertExists()
        composeTestRule.onNodeWithTag("mosaic_progress_1").assertExists()
        assertTrue(composeTestRule.descriptionOf("mosaic_tile_1_0").contains(LOCKED))
        assertTrue(composeTestRule.descriptionOf("mosaic_tile_1_7").contains(LOCKED))

        // The daily journey: the challenge of the day is the mirrored
        // L01; the reference move closes the top row and wins.
        composeTestRule.pressBack() // Rewards -> Home
        composeTestRule.onNodeWithTag("home_daily").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("daily_info").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_0").performClick()

        // The victory panel announces the stamp of the event date
        // (the injected clock, never a device reading).
        composeTestRule.onNodeWithTag("daily_won").assertIsDisplayed()
        composeTestRule.onNodeWithTag("daily_stamp").assertIsDisplayed()
            .assertTextEquals(DAILY_STAMP_TEXT)

        // Back to Home, the calendar now carries the stamp of the day
        // won and the «no stamps» explanation is gone (AC-1, AC-5).
        composeTestRule.pressBack() // Game -> Home
        composeTestRule.onNodeWithTag("home_rewards").performClick()
        composeTestRule.onAllNodesWithTag("rewards_no_stamps").assertCountEquals(0)
        composeTestRule.onNodeWithTag("stamp_cell_1970-01-01").assertExists()
        val stampedDescription = composeTestRule.descriptionOf("stamp_cell_1970-01-01")
        assertTrue(
            "the day won must be stamped but got: $stampedDescription",
            stampedDescription.contains(STAMPED),
        )
        // The neighbour days of the window stay unstamped: one stamp
        // per date, no penalty for missing a day (docs/RULES.md).
        assertTrue(composeTestRule.descriptionOf("stamp_cell_1969-12-31").contains(NO_STAMP))
        assertTrue(composeTestRule.descriptionOf("stamp_cell_1969-12-25").contains(NO_STAMP))
    }

    @Test
    fun theGalleryShowsTheCompletedChapterMosaicAndLockedChapters() {
        // AC-2 + AC-5: the eight distinct levels of chapter 1 complete
        // its mosaic — the gallery shows the complete card with every
        // tile revealed — while the other chapters stay locked. The
        // fixture is injected through the model constructor, never
        // through the UI.
        val campaign = realCampaign()
        val chapterOne = campaign.levels.filter { it.chapter == 1 }.map { it.id }
        assertEquals(8, chapterOne.size)
        val progressStore = CampaignProgressStore(
            campaign.levels.map { it.id },
            initialCompleted = chapterOne.toSet(),
        )
        val viewModel = GameViewModel(
            SeedSource { 0L },
            progressStore,
            StampStore(),
            todayProvider = { LocalDate.ofEpochDay(0) },
        )
        setAppRoot(CampaignLoadResult.Success(campaign), viewModel)

        composeTestRule.onNodeWithTag("home_rewards").performClick()

        // The complete mosaic: the card announces completion and every
        // tile of the chapter is revealed.
        composeTestRule.onNodeWithTag("mosaic_complete_1").assertExists()
        for (tile in 0 until 8) {
            val description = composeTestRule.descriptionOf("mosaic_tile_1_$tile")
            assertTrue(
                "tile $tile of chapter 1 must be revealed but got: $description",
                description.contains(REVEALED),
            )
        }

        // The other chapters stay locked: repeating a level reveals no
        // more pieces, and no chapter completes itself (AC-2).
        composeTestRule.onNodeWithTag("mosaic_progress_2").assertExists()
            .assertTextEquals(TILES_0_OF_8)
        composeTestRule.onNodeWithTag("mosaic_progress_3").assertExists()
            .assertTextEquals(TILES_0_OF_8)
        assertTrue(composeTestRule.descriptionOf("mosaic_tile_2_0").contains(LOCKED))
        assertTrue(composeTestRule.descriptionOf("mosaic_tile_3_7").contains(LOCKED))
    }

    @Test
    fun theBrokenCatalogKeepsTheCalendarAliveAndExplainsTheGallery() {
        // The catalog failure path (docs/tasks/T12.md, point 3): the
        // stamps are win data, never catalog data — the calendar stays
        // alive and the gallery explains the error (T20, AC-5).
        val viewModel = GameViewModel(
            SeedSource { 0L },
            null,
            StampStore(initialStamps = listOf(0L)),
            todayProvider = { LocalDate.ofEpochDay(0) },
        )
        setAppRoot(CampaignLoadResult.Failure(emptyList()), viewModel)

        composeTestRule.onNodeWithTag("home_rewards").assertIsDisplayed().performClick()

        composeTestRule.onNodeWithTag("rewards_calendar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stamp_cell_1970-01-01").assertExists()
        assertTrue(composeTestRule.descriptionOf("stamp_cell_1970-01-01").contains(STAMPED))
        composeTestRule.onNodeWithTag("campaign_error").assertExists()
        composeTestRule.onAllNodesWithTag("rewards_gallery").assertCountEquals(0)
    }

    // region Helpers.

    /**
     * Composes [AppRoot] with the given catalog result and the
     * view model built by the test (the [HomeAndMapScreenTest]
     * precedent: the stores enter through the constructor, never
     * through the UI).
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
        /** State words published as content descriptions by the app. */
        const val STAMPED = "stamped"
        const val NO_STAMP = "no stamp"
        const val REVEALED = "revealed"
        const val LOCKED = "locked"

        /** English texts of the app (strings.xml). */
        const val DAILY_STAMP_TEXT = "Daily stamp saved: 1970-01-01"
        const val TILES_0_OF_8 = "Tiles: 0/8"
    }
}