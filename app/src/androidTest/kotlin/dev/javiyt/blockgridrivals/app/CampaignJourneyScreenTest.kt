package dev.javiyt.blockgridrivals.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaignSessionId
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Acceptance criteria of docs/tasks/T16.md (issue #16), instrumented
 * against the real packaged campaign and the real navigation of
 * [AppRoot] (the same catalog the APK ships, read through
 * [AssetCampaignTextSource] like `HomeAndMapScreenTest`): the campaign
 * is played and continued after each victory.
 *
 * - AC-1: L01 is won by drag (the reference case of docs/RULES.md),
 *   the map button returns to the chapter map and L02 is entered.
 * - AC-2: a campaign defeat records and unlocks nothing and its panel
 *   offers retry and map but no next level; winning L08 offers the
 *   next level (L09, the crossing to chapter 2) with the gem HUD; the
 *   last level L24 shows the campaign close without a next-level
 *   button («L24 does not point to L25»).
 * - AC-3: at the end of the session no intent is dispatched — taps and
 *   drags on the blocked board change nothing and never explain a
 *   rejection (the guard of [GameRoot] stops them before the engine).
 *
 * The late screens (the victory of L08 and of L24 without replaying
 * nine or twenty-four levels) use the `newCampaignSession` seam with
 * injected fixtures — the pattern of `GameScreenTest` — and the
 * progress fixtures use the `initialCompleted` constructor of
 * [CampaignProgressStore] (the T15 AC-2 pattern). The drag geometry,
 * the tap/drag helpers and the semantics markers are the ones of
 * `GameScreenTest` (reproducible data, norm of AGENTS.md). No network,
 * no permissions, no device-specific data: the journeys run in
 * airplane mode. No test is disabled.
 */
@RunWith(AndroidJUnit4::class)
class CampaignJourneyScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun winningL01ByDragShowsTheVictoryPanelAndEntersL02FromTheMap() {
        // AC-1: the full journey Home -> Adventure -> L01 -> drag ->
        // victory -> map -> L02, with the campaign HUD of point 1 and
        // the blocked board of AC-3 after the end.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = GameViewModel(SeedSource { 0L }, store)
        setAppRoot(viewModel, CampaignLoadResult.Success(campaign))

        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L01").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()

        // The campaign HUD (T16, point 1): L01 of the real JSON has
        // goalLines 1, goalGems 0 and two finite batches.
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines pending: 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gems pending: 0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Batches left: 2").assertIsDisplayed()

        // Select A (pairH) and drag to the anchor (0, 6): pairH is 1
        // tall, so the finger on cell (0, 6) shows the box exactly at
        // (0, 6) and closes the top row — the reference case of
        // docs/RULES.md, 14 points in one turn.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        dragOnBoard(fromRow = 1, fromColumn = 6, toRow = 0, toColumn = 6)

        // The victory panel (T16, point 2): result, final score, retry,
        // map and the next level (L02 exists).
        composeTestRule.onNodeWithTag("campaign_won").assertIsDisplayed()
        composeTestRule.onNodeWithText("Final score: 14").assertIsDisplayed()
        composeTestRule.onNodeWithTag("retry_level").assertIsDisplayed()
        composeTestRule.onNodeWithTag("back_to_map").assertIsDisplayed()
        composeTestRule.onNodeWithTag("next_level").assertIsDisplayed()

        val won = viewModel.state.value
        assertEquals(GamePhase.WON, won.phase)
        assertEquals(EndReason.VICTORY, won.endReason)
        assertEquals(14L, won.points)
        assertEquals(1L, won.turn)
        // The victory is recorded once (T15): L01 completed with its
        // score, L02 open, L03 locked.
        assertTrue(store.progress.value.getValue("L01").completed)
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)
        assertTrue(store.isUnlocked("L02"))
        assertFalse(store.isUnlocked("L03"))

        // AC-3: at the end of the session no intent is dispatched. The
        // selection is still allowed (it is not a game intent) but the
        // tap on the board changes nothing and never explains a
        // rejection — the guard of GameRoot stops it.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_3_3").performClick()
        assertEquals(14L, viewModel.state.value.points)
        assertEquals(1L, viewModel.state.value.turn)
        assertFalse(viewModel.state.value.board.contains(Cell(3, 3)))
        composeTestRule.onAllNodesWithTag("rejection_message").assertCountEquals(0)
        // A drag is blocked too: the drag detector is not even active
        // at the end of the session (T10).
        dragOnBoard(fromRow = 4, fromColumn = 3, toRow = 3, toColumn = 3)
        assertEquals(14L, viewModel.state.value.points)
        assertEquals(1L, viewModel.state.value.turn)

        // The map button returns to the chapter map with the recorded
        // progress (AC-1: «continue after each victory»).
        composeTestRule.onNodeWithTag("back_to_map").performClick()
        assertCompleted("L01")
        assertOpen("L02")
        assertBlocked("L03")

        // L02 is entered from the map: a fresh campaign session with
        // its own HUD (L02: goalLines 1, goalGems 0, two batches).
        composeTestRule.onNodeWithTag("level_L02").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()
        val l02 = viewModel.state.value
        assertEquals(GameMode.CAMPAIGN, l02.mode)
        assertEquals("L02", l02.campaign?.levelId)
        assertEquals(GamePhase.PLAYING, l02.phase)
        assertEquals(0L, l02.points)
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines pending: 1").assertIsDisplayed()
    }

    @Test
    fun campaignDefeatShowsRetryAndMapButNoNextLevelAndRecordsNothing() {
        // AC-2: «On a defeat no tile is added». Six legal taps on the
        // real L01 that never complete row 0 — the only completable
        // line of the level — exhaust the two finite batches and lose
        // with OUT_OF_BATCHES through the real engine (docs/RULES.md
        // step 4). The defeat panel offers retry and map, never a next
        // level, and the store records nothing.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = GameViewModel(SeedSource { 0L }, store)
        setAppRoot(viewModel, CampaignLoadResult.Success(campaign))

        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L01").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()

        val defeatMoves = listOf(
            Triple(0, 2, 0), // pairH at (2, 0): row 2 and columns 0-1 partial.
            Triple(1, 4, 0), // square at (4, 0): rows 4-5 and columns 0-1 partial.
            Triple(2, 6, 0), // step at (6, 0): the tray empties, batch 2 loads.
            Triple(0, 6, 3), // step at (6, 3).
            Triple(1, 5, 4), // step at (5, 4).
            Triple(2, 2, 3), // the 4-cell piece at (2, 3): no batch is left.
        )
        defeatMoves.forEach { (slot, row, column) ->
            composeTestRule.onNodeWithTag("tray_slot_$slot").performClick()
            composeTestRule.onNodeWithTag("cell_${row}_${column}").performClick()
        }

        val lost = viewModel.state.value
        assertEquals(GamePhase.LOST, lost.phase)
        assertEquals(EndReason.OUT_OF_BATCHES, lost.endReason)
        // 19 points: the exact sum of the six piece sizes (2+4+3+3+3+4),
        // so no line closed on the way to the defeat.
        assertEquals(19L, lost.points)

        // AC-2: no tile is added on a defeat — nothing recorded,
        // nothing unlocked.
        assertTrue("a defeat must record nothing", store.progress.value.isEmpty())
        assertFalse("a defeat must unlock nothing", store.isUnlocked("L02"))

        // The defeat panel: defeat, final score, retry and map — and no
        // next level; the Free terminal panel stays out of the campaign.
        composeTestRule.onNodeWithTag("campaign_lost").assertIsDisplayed()
        composeTestRule.onNodeWithText("Final score: 19").assertIsDisplayed()
        composeTestRule.onNodeWithTag("retry_level").assertIsDisplayed()
        composeTestRule.onNodeWithTag("back_to_map").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("next_level").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("game_over").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("another_game").assertCountEquals(0)

        // AC-3: the board is blocked at the defeat like at any end.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_3_3").performClick()
        assertEquals(19L, viewModel.state.value.points)
        assertEquals(GamePhase.LOST, viewModel.state.value.phase)
        composeTestRule.onAllNodesWithTag("rejection_message").assertCountEquals(0)

        // Repetition (sheet point 3): «Retry» recreates the same level
        // deterministically — the campaign session identity is a pure
        // function of the content (docs/RULES.md «Restarting a level
        // restores its batches and board»).
        composeTestRule.onNodeWithTag("retry_level").performClick()
        val retried = viewModel.state.value
        assertEquals(GameMode.CAMPAIGN, retried.mode)
        assertEquals("L01", retried.campaign?.levelId)
        assertEquals(GamePhase.PLAYING, retried.phase)
        assertEquals(0L, retried.points)
        assertEquals(0L, retried.turn)
        assertEquals(campaignSessionId(campaign.version, "L01"), retried.deal.seed)
        composeTestRule.onNodeWithText("Points: 0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines pending: 1").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("campaign_lost").assertCountEquals(0)
    }

    @Test
    fun winningL08OffersTheNextLevelAndEntersL09WithTheGemHud() {
        // AC-2: winning L08 opens L09 — the crossing between chapters 1
        // and 2 — and not L10. The victory of L08 is an injected
        // fixture (the `newCampaignSession` seam, the pattern of
        // GameScreenTest): the late screens do not require replaying
        // nine levels on a device. The L08-completed fixture is the T15
        // AC-2 pattern.
        val campaign = realCampaign()
        val store = CampaignProgressStore(
            campaign.levels.map { level -> level.id },
            initialCompleted = setOf("L08"),
        )
        val viewModel = GameViewModel(
            SeedSource { 0L },
            store,
            newCampaignSession = { level, version ->
                val session = newCampaignGame(level, version)
                if (level.id == "L08") {
                    session.copy(
                        phase = GamePhase.WON,
                        endReason = EndReason.VICTORY,
                        points = 40L,
                    )
                } else {
                    session
                }
            },
        )
        setAppRoot(viewModel, CampaignLoadResult.Success(campaign))

        composeTestRule.onNodeWithTag("home_adventure").performClick()
        // The chapter crossing is visible on the map: L08 (chapter 1)
        // completed, L09 (chapter 2) open, L10 locked.
        assertCompleted("L08")
        assertOpen("L09")
        assertBlocked("L10")

        composeTestRule.onNodeWithTag("level_L08").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()

        // The victory panel of L08 offers the next level (L09).
        composeTestRule.onNodeWithTag("campaign_won").assertIsDisplayed()
        composeTestRule.onNodeWithText("Final score: 40").assertIsDisplayed()
        composeTestRule.onNodeWithTag("next_level").assertIsDisplayed()

        // «Next level» enters L09 with its gem goals (chapter 2:
        // goalLines 0, goalGems 1, four finite batches).
        composeTestRule.onNodeWithTag("next_level").performClick()
        val l09 = viewModel.state.value
        assertEquals(GamePhase.PLAYING, l09.phase)
        assertEquals("L09", l09.campaign?.levelId)
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines pending: 0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gems pending: 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Batches left: 4").assertIsDisplayed()

        // The gem mark (T16, point 1): the gem cell of L09 — (2, 3) in
        // the real JSON — carries the word «gem» in its description; a
        // normal block and a free cell do not. The tests never depend
        // on colors.
        val gemDescription = descriptionOf("cell_2_3")
        assertTrue(
            "cell (2, 3) should be marked as gem, was: $gemDescription",
            gemDescription.contains(GEM_MARKER) &&
                gemDescription.contains(OCCUPIED_MARKER),
        )
        val blockDescription = descriptionOf("cell_0_1")
        assertTrue(
            "cell (0, 1) should be occupied without the gem mark, was: $blockDescription",
            blockDescription.contains(OCCUPIED_MARKER) &&
                !blockDescription.contains(GEM_MARKER),
        )
        val emptyDescription = descriptionOf("cell_0_0")
        assertTrue(
            "cell (0, 0) should be empty without the gem mark, was: $emptyDescription",
            emptyDescription.contains(EMPTY_MARKER) &&
                !emptyDescription.contains(GEM_MARKER),
        )

        // Entering the next level records nothing: L09 is open but not
        // completed, and L10 stays locked (the victory of L08 was the
        // only recorded event).
        assertFalse(store.progress.value.containsKey("L09"))
        assertFalse(store.isUnlocked("L10"))
    }

    @Test
    fun completingL24ShowsTheCampaignCloseWithoutANextLevel() {
        // AC-2: «L24 does not point to L25». The last level of the
        // included campaign has no successor (CampaignProgressStoreTest
        // covers nextLevelId("L24") == null), so its victory panel shows
        // the campaign close instead of the next-level button. The
        // victory is an injected fixture (the seam), like the L08 one.
        val campaign = realCampaign()
        val store = CampaignProgressStore(
            campaign.levels.map { level -> level.id },
            initialCompleted = setOf("L24"),
        )
        val viewModel = GameViewModel(
            SeedSource { 0L },
            store,
            newCampaignSession = { level, version ->
                val session = newCampaignGame(level, version)
                if (level.id == "L24") {
                    session.copy(
                        phase = GamePhase.WON,
                        endReason = EndReason.VICTORY,
                        points = 120L,
                    )
                } else {
                    session
                }
            },
        )
        setAppRoot(viewModel, CampaignLoadResult.Success(campaign))

        composeTestRule.onNodeWithTag("home_adventure").performClick()
        assertCompleted("L24")

        composeTestRule.onNodeWithTag("level_L24").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()

        // The campaign close: the result and the closing text, retry
        // and map — and no next-level button anywhere.
        composeTestRule.onNodeWithTag("campaign_won").assertIsDisplayed()
        composeTestRule.onNodeWithText("Final score: 120").assertIsDisplayed()
        composeTestRule.onNodeWithTag("campaign_complete").assertIsDisplayed()
        composeTestRule.onNodeWithTag("retry_level").assertIsDisplayed()
        composeTestRule.onNodeWithTag("back_to_map").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("next_level").assertCountEquals(0)
    }

    @Test
    fun l24ShowsItsHudAndMarksEveryGemCell() {
        // T16, point 1 on a late screen (sheet point 3: injected test
        // inputs): L24 of the real JSON has goalLines 7, goalGems 6,
        // seven finite batches and six gem cells. A completed level
        // stays startable (docs/RULES.md), so the fixture
        // initialCompleted = {L24} opens a real playing session.
        val campaign = realCampaign()
        val store = CampaignProgressStore(
            campaign.levels.map { level -> level.id },
            initialCompleted = setOf("L24"),
        )
        val viewModel = GameViewModel(SeedSource { 0L }, store)
        setAppRoot(viewModel, CampaignLoadResult.Success(campaign))

        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L24").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()

        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines pending: 7").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gems pending: 6").assertIsDisplayed()
        composeTestRule.onNodeWithText("Batches left: 7").assertIsDisplayed()

        // The six gem cells of L24 in the real JSON: (2, 6), (3, 2),
        // (4, 5), (5, 5), (6, 0) and (7, 1) carry the «gem» mark; a
        // normal block and a free cell do not.
        listOf(2 to 6, 3 to 2, 4 to 5, 5 to 5, 6 to 0, 7 to 1).forEach { (row, column) ->
            val description = descriptionOf("cell_${row}_${column}")
            assertTrue(
                "cell ($row, $column) should be marked as gem, was: $description",
                description.contains(GEM_MARKER),
            )
        }
        val blockDescription = descriptionOf("cell_0_1")
        assertTrue(
            "cell (0, 1) should be occupied without the gem mark, was: $blockDescription",
            blockDescription.contains(OCCUPIED_MARKER) &&
                !blockDescription.contains(GEM_MARKER),
        )
        val emptyDescription = descriptionOf("cell_0_0")
        assertTrue(
            "cell (0, 0) should be empty without the gem mark, was: $emptyDescription",
            emptyDescription.contains(EMPTY_MARKER) &&
                !emptyDescription.contains(GEM_MARKER),
        )
    }

    @Test
    fun backFromCampaignPausesTheSessionAndReenteringResumesIt() {
        // AC-7 (T18, D6): the system Back leaves the campaign session
        // for Home — it pauses it, it does not discard it — and
        // re-entering the same level resumes the paused session: the
        // same points, the same turn and the same board, instead of
        // recreating it. The map stays the explicit new-game path
        // (choosing another level recreates).
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = GameViewModel(SeedSource { 0L }, store)
        setAppRoot(viewModel, CampaignLoadResult.Success(campaign))

        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L01").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()
        composeTestRule.onNodeWithTag("campaign_hud").assertIsDisplayed()

        // A safe move: pairH at (2, 0) — row 2 and columns 0-1 stay
        // partial and row 0 (the goal of L01) is untouched, so the
        // session stays playing (the defeat journey of this file uses
        // the same first move).
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_2_0").performClick()
        val paused = viewModel.state.value
        assertEquals(GamePhase.PLAYING, paused.phase)
        assertEquals(2L, paused.points)
        assertEquals(1L, paused.turn)

        pressBack()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()

        // Re-entering L01 resumes the paused session (AC-7).
        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L01").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()
        val reentered = viewModel.state.value
        assertEquals("L01", reentered.campaign?.levelId)
        assertEquals(GamePhase.PLAYING, reentered.phase)
        assertEquals(paused.points, reentered.points)
        assertEquals(paused.turn, reentered.turn)
        assertEquals(paused.board, reentered.board)
        composeTestRule.onNodeWithText("Points: 2").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines pending: 1").assertIsDisplayed()
    }

    @Test
    fun retryAfterVictoryRecreatesTheLevelDeterministically() {
        // Sheet point 3, «repetition»: «Retry» after a victory recreates
        // the same level — fresh session at zero points with the
        // deterministic campaign identity, not a new level.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = GameViewModel(SeedSource { 0L }, store)
        setAppRoot(viewModel, CampaignLoadResult.Success(campaign))

        composeTestRule.onNodeWithTag("home_adventure").performClick()
        composeTestRule.onNodeWithTag("level_L01").performClick()
        composeTestRule.onNodeWithTag("level_detail_play").performClick()

        // Win L01 with the reference case of docs/RULES.md.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_6").performClick()
        assertEquals(GamePhase.WON, viewModel.state.value.phase)

        composeTestRule.onNodeWithTag("retry_level").performClick()
        val retried = viewModel.state.value
        assertEquals("L01", retried.campaign?.levelId)
        assertEquals(GamePhase.PLAYING, retried.phase)
        assertEquals(0L, retried.points)
        assertEquals(0L, retried.turn)
        assertEquals(campaignSessionId(campaign.version, "L01"), retried.deal.seed)
        composeTestRule.onNodeWithText("Points: 0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lines pending: 1").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("campaign_won").assertCountEquals(0)
        // The victory of the first session is kept (T15 AC-2).
        assertTrue(store.progress.value.getValue("L01").completed)
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)
    }

    // region Helpers.

    /** Composes [AppRoot] with the given view model and catalog result. */
    private fun setAppRoot(
        viewModel: GameViewModel,
        campaignResult: CampaignLoadResult,
    ) {
        composeTestRule.setContent {
            MaterialTheme {
                AppRoot(viewModel = viewModel, campaignResult = campaignResult)
            }
        }
    }

    /**
     * Triggers the system Back the way the Activity does (the pattern
     * of `HomeAndMapScreenTest`): the dispatcher invokes the enabled
     * BackHandler, which returns to Home on every route but Home.
     */
    private fun pressBack() {
        composeTestRule.activity.onBackPressedDispatcher.onBackPressed()
    }

    /**
     * Drags on the board from the center of cell (fromRow, fromColumn)
     * to the center of cell (toRow, toColumn), in small steps so the
     * drag detector exceeds its slop (the helper of GameScreenTest,
     * duplicated instead of modifying already merged code).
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

        /** Markers of the cell semantics published by the app. */
        const val OCCUPIED_MARKER = "occupied"
        const val EMPTY_MARKER = "empty"

        /** The gem mark of the campaign cells (T16, strings.xml). */
        const val GEM_MARKER = "gem"
    }
}