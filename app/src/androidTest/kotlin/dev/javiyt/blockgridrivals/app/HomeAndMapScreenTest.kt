package dev.javiyt.blockgridrivals.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignError
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Acceptance criteria of docs/tasks/T15.md (issue #15), instrumented
 * against the real packaged campaign: the catalog is read through
 * [AssetCampaignTextSource] from the app assets (the same file the
 * APK ships), so the assertions compare the UI with the content of
 * `content/campaign.json` (AC-3). The «L08 completed» fixture (AC-2)
 * is injected through the progress model constructor, never through
 * the UI. No network, no permissions, no device-specific data.
 *
 * The UI is verified through the test tags of [HomeScreen],
 * [ChapterMapScreen] and [AppRoot] and through the content descriptions
 * of the tiles (blocked/open/completed), so the assertions do not
 * depend on colors. The marker words and the texts come from the single
 * English language of the app (norm of strings.xml, pending
 * localization). The journeys run in airplane mode.
 */
@RunWith(AndroidJUnit4::class)
class HomeAndMapScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /**
     * Triggers the system Back the way the Activity does: the
     * dispatcher invokes the enabled [androidx.activity.compose.BackHandler]
     * callback, which returns to Home on every route but Home
     * (docs/tasks/T15.md, point 1). No Espresso dependency is needed.
     */
    private fun pressBack() {
        composeTestRule.activity.onBackPressedDispatcher.onBackPressed()
    }

    @Test
    fun freshInstallOnlyL01StartableAndL02ExplainsRequirement() {
        // AC-1: on a fresh install only L01 can be started and L02
        // explains the requirement.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        setAppRoot(CampaignLoadResult.Success(campaign), store)

        // Home offers Free and Adventure (T15, point 1); Daily stays
        // reserved and disabled (T19).
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed().assertIsEnabled()
        composeTestRule.onNodeWithTag("home_adventure").assertIsDisplayed().assertIsEnabled()
        composeTestRule.onNodeWithTag("home_daily").assertIsNotEnabled()
        composeTestRule.onNodeWithText("coming soon").assertIsDisplayed()

        composeTestRule.onNodeWithTag("home_adventure").performClick()

        // Only L01 is open; L02 is blocked and explains its requirement.
        assertOpen("L01")
        assertBlocked("L02")
        composeTestRule.onNodeWithText(LEVEL_02_REQUIREMENT).assertIsDisplayed()

        // Tapping the blocked tile never opens the detail (point 3).
        composeTestRule.onNodeWithTag("level_L02").performClick()
        composeTestRule.onAllNodesWithTag("level_detail").assertCountEquals(0)

        // L01 opens its detail with the goals before entering (point 2):
        // L01 of the real JSON has goalLines 1 and goalGems 0.
        val l01 = campaign.levels.first { level -> level.id == "L01" }
        assertEquals(1, l01.goalLines)
        assertEquals(0, l01.goalGems)
        composeTestRule.onNodeWithTag("level_L01").performClick()
        composeTestRule.onNodeWithTag("level_detail").assertIsDisplayed()
        composeTestRule.onNodeWithText("Level L01").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines: 1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("level_detail_play").assertIsDisplayed()
    }

    @Test
    fun l08FixtureOpensL09Tile() {
        // AC-2: with an L08 completed fixture L09 opens; L10 stays
        // blocked (replaying L08 must not open L10 — covered headless
        // by CampaignProgressStoreTest and GameViewModelCampaignTest).
        val campaign = realCampaign()
        val store = CampaignProgressStore(
            campaign.levels.map { level -> level.id },
            initialCompleted = setOf("L08"),
        )
        setAppRoot(CampaignLoadResult.Success(campaign), store)

        composeTestRule.onNodeWithTag("home_adventure").performClick()

        assertCompleted("L08")
        assertOpen("L09")
        assertBlocked("L10")
        // The rest of the chain stays as on a fresh install.
        assertOpen("L01")
        assertBlocked("L02")
    }

    @Test
    fun levelDetailMatchesPackagedCampaignJson() {
        // AC-3: the description of each level matches the JSON. The
        // fixture completes L01–L16 so the Observatory L17 is open.
        val campaign = realCampaign()
        val store = CampaignProgressStore(
            campaign.levels.map { level -> level.id },
            initialCompleted = (1..16).map { index -> "L%02d".format(index) }.toSet(),
        )
        setAppRoot(CampaignLoadResult.Success(campaign), store)

        composeTestRule.onNodeWithTag("home_adventure").performClick()

        // L17 of the real JSON: chapter 3 (Observatory), goalLines 4,
        // goalGems 3 — the loader preserves the content (T12).
        val l17 = campaign.levels.first { level -> level.id == "L17" }
        assertEquals(3, l17.chapter)
        assertEquals(4, l17.goalLines)
        assertEquals(3, l17.goalGems)

        composeTestRule.onNodeWithTag("level_L17").performClick()
        composeTestRule.onNodeWithTag("level_detail").assertIsDisplayed()
        composeTestRule.onNodeWithText("Level L17").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines: 4").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gems: 3").assertIsDisplayed()
        // The chapter name comes from the app strings (docs/RULES.md).
        composeTestRule.onNodeWithText("Observatory").assertIsDisplayed()
        composeTestRule.onNodeWithTag("level_detail_best_score").assertIsDisplayed()
        composeTestRule.onNodeWithTag("level_detail_play").assertIsDisplayed()

        // The panel header of the chapter shows the global numbering.
        composeTestRule.onNodeWithText("Chapter 3 — Observatory").assertIsDisplayed()
    }

    @Test
    fun backFromMapAndGameReturnsHome() {
        // T15 point 1 «Keep the Back behavior»: from Home the system
        // Back exits the app (unchanged); from every other route the
        // system Back returns to Home.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        setAppRoot(CampaignLoadResult.Success(campaign), store)

        // Home -> map -> Back -> Home.
        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L01").assertIsDisplayed()
        pressBack()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()

        // Home -> Free game -> Back -> Home (Free keeps its rules).
        composeTestRule.onNodeWithTag("home_free").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        pressBack()
        composeTestRule.onNodeWithTag("home_adventure").assertIsDisplayed()

        // Home -> map -> L01 detail -> Play -> campaign game -> Back -> Home.
        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L01").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        pressBack()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()
    }

    @Test
    fun campaignLoadFailureKeepsFreeAvailable() {
        // docs/tasks/T12.md, point 3: an error must leave Free
        // available. Adventure explains the error and stays disabled;
        // Free never consults the catalog.
        val failure = CampaignLoadResult.Failure(
            listOf(CampaignError(levelId = null, field = "json", detail = "broken")),
        )
        setAppRoot(failure, progressStore = null)

        composeTestRule.onNodeWithTag("home_adventure").assertIsNotEnabled()
        composeTestRule.onNodeWithText(CAMPAIGN_UNAVAILABLE).assertIsDisplayed()

        // Free stays available and playable.
        composeTestRule.onNodeWithTag("home_free").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
    }

    // region Helpers.

    /** Composes [AppRoot] with the given catalog result and store. */
    private fun setAppRoot(
        campaignResult: CampaignLoadResult,
        progressStore: CampaignProgressStore?,
    ) {
        val viewModel = GameViewModel(SeedSource { 0L }, progressStore)
        composeTestRule.setContent {
            MaterialTheme {
                AppRoot(viewModel = viewModel, campaignResult = campaignResult)
            }
        }
    }

    /** The tile [levelId] must be open (not blocked, not completed). */
    private fun assertOpen(levelId: String) {
        val description = descriptionOf("level_$levelId")
        assertTrue(
            "level $levelId should be open, was: $description",
            description.contains(OPEN_MARKER) && !description.contains(BLOCKED_MARKER),
        )
    }

    /** The tile [levelId] must be blocked. */
    private fun assertBlocked(levelId: String) {
        val description = descriptionOf("level_$levelId")
        assertTrue(
            "level $levelId should be blocked, was: $description",
            description.contains(BLOCKED_MARKER),
        )
    }

    /** The tile [levelId] must be completed. */
    private fun assertCompleted(levelId: String) {
        val description = descriptionOf("level_$levelId")
        assertTrue(
            "level $levelId should be completed, was: $description",
            description.contains(COMPLETED_MARKER),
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

    /** The real packaged campaign, read through the app assets. */
    private fun realCampaign(): Campaign {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val result = loadCampaign(AssetCampaignTextSource(context))
        assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
        return (result as CampaignLoadResult.Success).campaign
    }

    // endregion

    private companion object {
        /** Markers of the tile semantics published by the app. */
        const val OPEN_MARKER = "open"
        const val BLOCKED_MARKER = "blocked"
        const val COMPLETED_MARKER = "completed"

        /** English texts of the app (strings.xml). */
        const val LEVEL_02_REQUIREMENT = "Complete L01 to open"
        const val CAMPAIGN_UNAVAILABLE = "Adventure is unavailable right now."
    }
}