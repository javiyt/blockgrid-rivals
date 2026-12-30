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
import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveOutcome
import dev.javiyt.blockgridrivals.app.save.SaveValidation
import dev.javiyt.blockgridrivals.app.save.SaveValidator
import dev.javiyt.blockgridrivals.app.save.SavedSession
import dev.javiyt.blockgridrivals.app.save.ValidatedSave
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignError
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.newGame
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
 *
 * T18 (docs/tasks/T18.md) adds the resume UI journeys (AC-5/AC-7):
 * «Continue» replaces the plain Free entry only with a saved playing
 * session, the campaign session offers its own «Continue», and
 * cancelling the discard confirmation of «New game» writes nothing
 * (the fake store counts the documents).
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

        // Home offers Free, Adventure and Daily (T15 point 1, T19
        // owns the Daily integration): with the catalog loaded the
        // Daily entry is enabled and opens the challenge of the day.
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed().assertIsEnabled()
        composeTestRule.onNodeWithTag("home_adventure").assertIsDisplayed().assertIsEnabled()
        composeTestRule.onNodeWithTag("home_daily").assertIsDisplayed().assertIsEnabled()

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
        // Daily needs the catalog (the level of the day comes from it,
        // T19): a broken catalog keeps it out, like Adventure.
        composeTestRule.onNodeWithTag("home_daily").assertIsNotEnabled()

        // Free stays available and playable.
        composeTestRule.onNodeWithTag("home_free").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
    }

    @Test
    fun continueReplacesFreeOnlyWithASavedPlayingSession() {
        // AC-5/AC-7 (T18): with a saved playing Free session, Home
        // offers «Continue» and «New game» instead of the plain «Free»
        // entry, and the saved campaign session offers its own
        // «Continue». «Continue» resumes the saved Free session and
        // the route changes only when it is actually restored.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val level = campaign.levels.first { it.id == "L01" }
        val saveStore = CountingSaveStore(
            LoadResult.Success(
                validated(
                    SaveDocument.fromEngine(newGame(0L)).copy(
                        campaignSession = SavedSession.fromEngine(
                            newCampaignGame(level, campaign.version),
                        ),
                    ),
                ),
            ),
        )
        val viewModel = setAppRoot(
            CampaignLoadResult.Success(campaign),
            store,
            saveStore,
        )

        // The load lands: both sessions are offered (AC-1/AC-5/AC-7).
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.savedSessions.value.canContinueFree
        }
        composeTestRule.onNodeWithTag("home_continue_free").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_new_game_free").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_continue_campaign").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("home_free").assertCountEquals(0)

        // «Continue» resumes the saved Free session (AC-1/AC-5).
        composeTestRule.onNodeWithTag("home_continue_free").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
    }

    @Test
    fun dailyEntryOpensTheChallengeOfTheDayAndBackReturnsHome() {
        // T19: the Daily entry opens the local daily challenge of the
        // day — the session shows the campaign goals counter and the
        // daily identity (date + mirror indicator) — and the system
        // Back returns to Home like every other game route.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = setAppRoot(CampaignLoadResult.Success(campaign), store)

        composeTestRule.onNodeWithTag("home_daily").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        // The goals counter of the level of the day (T19).
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()
        // The daily identity: the challenge date and the mirror
        // indicator, stable test tags (T19).
        composeTestRule.onNodeWithTag("daily_info").assertIsDisplayed()
        composeTestRule.onNodeWithTag("daily_date").assertIsDisplayed()
        composeTestRule.onNodeWithTag("daily_mirror").assertIsDisplayed()
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        assertEquals(dev.javiyt.blockgridrivals.engine.GameMode.DAILY, viewModel.state.value.mode)

        // Back returns to Home (T15 point 1: the Back behavior is kept).
        pressBack()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()
    }

    @Test
    fun dailyContinueResumesTheSavedSessionWithItsStoredDate() {
        // T19 + RULES: «If the day changes during a game the start date
        // is respected». A saved playing daily session offers «Continue»
        // on Home and restores the session with the date it was saved
        // with — the clock of the device is irrelevant here.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val savedDate = java.time.LocalDate.of(2025, 6, 15)
        val dailyState = dev.javiyt.blockgridrivals.engine.newDailyGame(
            campaign, campaign.version, savedDate,
        )
        val saveStore = CountingSaveStore(
            LoadResult.Success(
                validated(
                    SaveDocument.fromEngine(dailyState).copy(freeSession = null),
                ),
            ),
        )
        val viewModel = setAppRoot(
            CampaignLoadResult.Success(campaign),
            store,
            saveStore,
        )

        // The load lands: the daily session is offered (T19).
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.savedSessions.value.daily != null
        }
        composeTestRule.onNodeWithTag("home_continue_daily").assertIsDisplayed()
        assertEquals(savedDate.toString(), viewModel.savedSessions.value.daily?.challengeDate)

        // «Continue» restores the session with its stored date.
        composeTestRule.onNodeWithTag("home_continue_daily").performClick()
        composeTestRule.onNodeWithTag("daily_info").assertIsDisplayed()
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        assertEquals(savedDate, viewModel.state.value.challengeDate)
    }

    @Test
    fun cancellingTheNewGameDialogWritesNothing() {
        // AC-5 (T18): «New game» asks for a discard confirmation and
        // cancelling the dialog writes nothing — the fake store counts
        // the documents. The confirmed choice discards the saved
        // session (a document without the slot) and starts a fresh one.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val saveStore = CountingSaveStore(
            LoadResult.Success(validated(SaveDocument.fromEngine(newGame(0L)))),
        )
        val viewModel = setAppRoot(
            CampaignLoadResult.Success(campaign),
            store,
            saveStore,
        )
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.savedSessions.value.canContinueFree
        }

        // The dialog asks for confirmation; cancelling writes nothing
        // and keeps the offer intact.
        composeTestRule.onNodeWithTag("home_new_game_free").performClick()
        composeTestRule.onNodeWithText(DISCARD_DIALOG_TITLE).assertIsDisplayed()
        composeTestRule.onNodeWithTag("discard_cancel").performClick()
        composeTestRule.onAllNodesWithTag("discard_cancel").assertCountEquals(0)
        assertEquals("cancelling must write nothing", 0, saveStore.saveCount)
        assertTrue(viewModel.savedSessions.value.canContinueFree)

        // The confirmed choice discards and starts a fresh session.
        composeTestRule.onNodeWithTag("home_new_game_free").performClick()
        composeTestRule.onNodeWithTag("discard_confirm").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) { saveStore.saveCount == 1 }
        assertEquals(1, saveStore.saveCount)
        assertEquals(0L, viewModel.state.value.turn)
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
    }

    // region Helpers.

    /**
     * Composes [AppRoot] with the given catalog result, store and save
     * store; returns the view model so a test can wait for the async
     * load of the saved sessions.
     */
    private fun setAppRoot(
        campaignResult: CampaignLoadResult,
        progressStore: CampaignProgressStore?,
        saveStore: GameSaveStore? = null,
    ): GameViewModel {
        val viewModel = GameViewModel(SeedSource { 0L }, progressStore, saveStore = saveStore)
        composeTestRule.setContent {
            MaterialTheme {
                AppRoot(viewModel = viewModel, campaignResult = campaignResult)
            }
        }
        return viewModel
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

    /** The validated form of [document]; fails the test if it is not valid. */
    private fun validated(document: SaveDocument): ValidatedSave {
        val result = SaveValidator.validate(document)
        assertTrue("expected Success but got $result", result is SaveValidation.Success)
        return (result as SaveValidation.Success).save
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
        const val DISCARD_DIALOG_TITLE = "Start a new game?"
    }
}

/**
 * Fake save store with a programmable load result and a counter of
 * the documents that reach it (the T18 AC-5 journey: cancelling the
 * discard dialog writes nothing, confirming writes the discard).
 */
private class CountingSaveStore(
    private val result: LoadResult,
) : GameSaveStore {
    var saveCount = 0
        private set

    override suspend fun save(document: SaveDocument): SaveOutcome {
        saveCount++
        return SaveOutcome.Saved
    }

    override suspend fun load(): LoadResult = result
}