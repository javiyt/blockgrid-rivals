package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.duel.DuelChannelSource
import dev.javiyt.blockgridrivals.app.duel.DuelCountdown
import dev.javiyt.blockgridrivals.app.duel.DuelRoomUiState
import dev.javiyt.blockgridrivals.app.duel.DuelRoomViewModel
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.ScreenshotOnFailureRule
import dev.javiyt.blockgridrivals.app.harness.assertCellEmpty
import dev.javiyt.blockgridrivals.app.harness.assertCellOccupied
import dev.javiyt.blockgridrivals.app.harness.assertSlotSelected
import dev.javiyt.blockgridrivals.app.harness.descriptionOf
import dev.javiyt.blockgridrivals.app.harness.progressStoreFor
import dev.javiyt.blockgridrivals.app.harness.realCampaign
import dev.javiyt.blockgridrivals.app.harness.textOf
import dev.javiyt.blockgridrivals.duel.ChallengeSpec
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelSession
import dev.javiyt.blockgridrivals.duel.InMemoryDuelChannel
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The instrumented journeys of docs/tasks/T34.md (issue #34): the
 * simultaneous duel played on one phone against the simulated peer of
 * the T32 journeys. The room runs over the in-memory channel pair of
 * `:duel` (decision D2) and the peer is a raw `:duel` session driven
 * from the test thread — the pump is synchronous and deterministic,
 * the countdown is manual (no wall-clock, decision D6).
 *
 * The three journeys pin the acceptance criteria the unit suite
 * cannot see: the remote events never move the piece being dragged
 * (AC-2), the own board is the only board on screen and the rival
 * score is the derived one (AC-4), and the result panel differentiates
 * the provisional state from the confirmed one (AC-5). Every assertion
 * is semantics and test tags — never colors, never invented
 * connections.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DuelPlayJourneyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Best-effort screenshot when a journey fails (T25, point 3). */
    @get:Rule
    val screenshotOnFailure = ScreenshotOnFailureRule()

    @Test
    fun remoteEventsDoNotMoveTheDraggedPiece() {
        // AC-2: a verified remote event arrives while the own piece
        // is being dragged — the rival score updates, but the dragged
        // piece keeps its anchor and the release commits exactly the
        // shown placement (never a duplicate, never a reset).
        val campaign = realCampaign()
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val peer = peerSession(campaign, peerEndpoint)
        val countdown = ManualCountdown()
        val duelVm = duelRoom(hostEndpoint, countdown)
        setAppRoot(campaign, duelVm)
        openRound(duelVm, peer, countdown)

        // Select the pair (slot 0) and start a drag over the empty
        // rows: the finger ends at the center of cell (4, 4) and the
        // anchor stays there while the drag is live.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.assertSlotSelected(0)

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

        composeTestRule.onNodeWithTag("board_grid").performTouchInput {
            val start = cellCenterLocal(4, 1)
            val end = cellCenterLocal(4, 4)
            down(start)
            repeat(DRAG_STEPS) {
                moveBy(Offset((end.x - start.x) / DRAG_STEPS, (end.y - start.y) / DRAG_STEPS))
            }
            // Mid-drag: the rival's verified MOVE arrives and the room
            // pump applies it (the pair at (5, 5), never winning). The
            // dragged piece must not move with the remote events.
            assertNotNull(peer.playLocal(0, 5, 5))
            duelVm.pump()
            // The release: the shown anchor is the one committed.
            up()
        }

        val session = requireNotNull(duelVm.session)
        assertEquals(1L, session.mirror().state(session.localPlayer).turn)
        composeTestRule.assertCellOccupied(4, 4)
        val running = duelVm.uiState.value as DuelRoomUiState.Running
        assertTrue("the own move scored", running.ownPoints > 0)
        assertTrue("the rival move scored", running.rivalPoints > 0)
        // The accepted action cleared the selection, exactly like the
        // single-player board.
        assertFalse(
            "the slot must be deselected after the accepted action",
            composeTestRule.descriptionOf("tray_slot_0").contains(SELECTED_MARKER),
        )
        // The rival score on screen is the derived one.
        assertTrue(composeTestRule.textOf("duel_rival_score").startsWith(RIVAL_SCORE_PREFIX))
    }

    @Test
    fun showsOwnBoardPriorityAndRivalScoreOnly() {
        // AC-4: the own board is the only board on the screen; the
        // rival contributes points (derived from the verified actions)
        // but never a live board.
        val campaign = realCampaign()
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val peer = peerSession(campaign, peerEndpoint)
        val countdown = ManualCountdown()
        val duelVm = duelRoom(hostEndpoint, countdown)
        setAppRoot(campaign, duelVm)
        openRound(duelVm, peer, countdown)

        // The peer occupies cells of its own board (the pair at
        // (5, 5), never winning).
        assertNotNull(peer.playLocal(0, 5, 5))
        duelVm.pump()

        // The own board is the only board in the composition…
        composeTestRule.onNodeWithTag("duel_own_board").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("duel_own_board").assertCountEquals(1)
        // …and the rival's occupied cells are not rendered on it.
        composeTestRule.assertCellEmpty(5, 5)
        composeTestRule.assertCellEmpty(5, 6)

        // The scores: the own 0 and the rival's derived points.
        assertEquals("You: 0", composeTestRule.textOf("duel_own_score"))
        val rivalText = composeTestRule.textOf("duel_rival_score")
        assertTrue(rivalText.startsWith(RIVAL_SCORE_PREFIX))
        assertTrue(
            "the rival score must be derived from the verified actions",
            rivalText.removePrefix(RIVAL_SCORE_PREFIX).toLong() > 0,
        )

        // The own tap-to-place is the only action that paints the
        // board: the square at the anchor (2, 2).
        composeTestRule.onNodeWithTag("tray_slot_1").performClick()
        composeTestRule.assertSlotSelected(1)
        composeTestRule.onNodeWithTag("cell_2_2").performClick()
        composeTestRule.assertCellOccupied(2, 2)
        composeTestRule.assertCellOccupied(2, 3)
        composeTestRule.assertCellOccupied(3, 2)
        composeTestRule.assertCellOccupied(3, 3)
        // The rival cells stay empty: the rival's live board never
        // appears on the own screen.
        composeTestRule.assertCellEmpty(5, 5)
        val running = duelVm.uiState.value as DuelRoomUiState.Running
        assertTrue("the own move scored", running.ownPoints > 0)
    }

    @Test
    fun resultPanelDifferentiatesConfirmedAndProvisional() {
        // AC-5: the result panel differentiates the provisional state
        // (resolved, pending, never presented as confirmed) from the
        // checked one (compared on both phones).
        val campaign = realCampaign()
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val peer = peerSession(campaign, peerEndpoint)
        val countdown = ManualCountdown()
        val duelVm = duelRoom(hostEndpoint, countdown)
        setAppRoot(campaign, duelVm)
        openRound(duelVm, peer, countdown)

        // The own board solves L01 with the pair (14 points, the
        // reference case of docs/RULES.md): the board freezes and the
        // room waits for the rival.
        composeTestRule.onNodeWithTag("tray_slot_0").performClick()
        composeTestRule.onNodeWithTag("cell_0_6").performClick()
        composeTestRule.onNodeWithTag("duel_finish_waiting").assertIsDisplayed()

        // The peer solves L01 with the square (16 points) and
        // announces its own end.
        assertNotNull(peer.playLocal(1, 0, 6))
        peer.sendFinish()
        duelVm.pump()

        // The exchange closed both boards and emitted the canonical
        // RESULT — but the peer's comparison has not arrived: the
        // result is provisional, pending, never confirmed.
        composeTestRule.onNodeWithTag("duel_result").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_result_pending").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("duel_result_confirmed").assertCountEquals(0)
        assertEquals("Winner: the rival", composeTestRule.textOf("duel_result_winner"))
        assertEquals("Score: 14 · 16", composeTestRule.textOf("duel_result_scores"))

        // The comparison arrives on both phones: the checked result
        // replaces the provisional one.
        peer.pump()
        duelVm.pump()
        composeTestRule.onNodeWithTag("duel_result_confirmed").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("duel_result_pending").assertCountEquals(0)
        assertEquals("Winner: the rival", composeTestRule.textOf("duel_result_winner"))
        assertEquals("Score: 14 · 16", composeTestRule.textOf("duel_result_scores"))
    }

    // region Helpers.

    /**
     * Composes [AppRoot] with the given catalog and the room ViewModel
     * (the [DuelRoomJourneyTest] precedent, duplicated here so the
     * merged T32 journeys stay untouched).
     */
    private fun setAppRoot(
        campaign: Campaign,
        duelRoomViewModel: DuelRoomViewModel,
    ) {
        val viewModel = GameViewModel(FixedSeedSource(FIXED_SEED), progressStoreFor(campaign))
        composeTestRule.setContent {
            MaterialTheme {
                AppRoot(
                    viewModel = viewModel,
                    campaignResult = CampaignLoadResult.Success(campaign),
                    duelRoomViewModel = duelRoomViewModel,
                )
            }
        }
    }

    /** The room ViewModel over the in-memory endpoint (decision D2). */
    private fun duelRoom(
        endpoint: InMemoryDuelChannel,
        countdown: DuelCountdown = ManualCountdown(),
    ): DuelRoomViewModel = DuelRoomViewModel(
        channelSource = DuelChannelSource { endpoint },
        campaign = realCampaign(),
        countdown = countdown,
        roundIdProvider = { "round-1" },
    )

    /** The raw peer session of the L01 room (the T32 peer pattern). */
    private fun peerSession(
        campaign: Campaign,
        endpoint: InMemoryDuelChannel,
    ): DuelSession = DuelSession(
        spec = ChallengeSpec.of(campaign, campaign.levels.first { it.id == "L01" }, "round-1"),
        localPlayer = DuelPlayer.B,
        channel = endpoint,
    )

    /**
     * Opens the room from Home to the running round (the T32
     * handshake pattern): the host is the composed room, the peer is
     * the raw session and the countdown is manual.
     */
    private fun openRound(
        duelVm: DuelRoomViewModel,
        peer: DuelSession,
        countdown: ManualCountdown,
    ) {
        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick() // L01 by default
        composeTestRule.onNodeWithTag("duel_waiting").assertIsDisplayed()

        // The handshake: HELLO, the host's OFFER, the peer's READY
        // and the single START — the same frames as the T32 journeys.
        peer.sendHello()
        duelVm.pump() // HELLO ⇒ PROPOSING
        composeTestRule.onNodeWithTag("duel_propose").performClick() // the OFFER
        peer.pump() // the peer confirms readiness (READY)
        duelVm.pump() // READY ⇒ PLAYING + the single START ⇒ countdown
        peer.pump() // the peer applies the START ⇒ PLAYING
        countdown.finish() // the manual ticker opens the round
        composeTestRule.onNodeWithTag("duel_running").assertIsDisplayed()
    }

    /**
     * The manual countdown of the journeys (decision D6): records the
     * start and lets the test drive the seconds — no wall-clock
     * dependency, the repo norm of deterministic dispatchers (the
     * [DuelRoomJourneyTest] precedent, duplicated here).
     */
    private class ManualCountdown : DuelCountdown {

        var startCount = 0
            private set

        private var onTick: ((Int) -> Unit)? = null
        private var onFinished: (() -> Unit)? = null

        override fun start(onTick: (Int) -> Unit, onFinished: () -> Unit) {
            startCount++
            this.onTick = onTick
            this.onFinished = onFinished
        }

        override fun cancel() {
            onTick = null
            onFinished = null
        }

        fun tick(seconds: Int) {
            onTick?.invoke(seconds)
        }

        fun finish() {
            onFinished?.invoke()
        }
    }

    // endregion

    private companion object {
        /** The fixed seed of the suite: reproducible deals. */
        const val FIXED_SEED = 0L

        /** The drag resolution of the journeys (the harness precedent). */
        const val DRAG_STEPS = 6

        /** The semantics marker of the selected tray slot (strings.xml). */
        const val SELECTED_MARKER = "Selected"

        /** The prefix of the rival score text (strings.xml). */
        const val RIVAL_SCORE_PREFIX = "Rival: "
    }
}