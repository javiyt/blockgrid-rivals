package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.duel.DUEL_COUNTDOWN_SECONDS
import dev.javiyt.blockgridrivals.app.duel.DuelChannelSource
import dev.javiyt.blockgridrivals.app.duel.DuelCountdown
import dev.javiyt.blockgridrivals.app.duel.DuelRoomUiState
import dev.javiyt.blockgridrivals.app.duel.DuelRoomViewModel
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.ScreenshotOnFailureRule
import dev.javiyt.blockgridrivals.app.harness.descriptionOf
import dev.javiyt.blockgridrivals.app.harness.dragOnBoard
import dev.javiyt.blockgridrivals.app.harness.placeFirstAcceptedMove
import dev.javiyt.blockgridrivals.app.harness.progressStoreFor
import dev.javiyt.blockgridrivals.app.harness.realCampaign
import dev.javiyt.blockgridrivals.app.harness.textOf
import dev.javiyt.blockgridrivals.duel.ChallengeSpec
import dev.javiyt.blockgridrivals.duel.DUEL_PROTOCOL_VERSION
import dev.javiyt.blockgridrivals.duel.DuelFrameCodec
import dev.javiyt.blockgridrivals.duel.DuelMessage
import dev.javiyt.blockgridrivals.duel.DuelMessageCodec
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelSession
import dev.javiyt.blockgridrivals.duel.DuelSessionPhase
import dev.javiyt.blockgridrivals.duel.InMemoryDuelChannel
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The instrumented journeys of docs/tasks/T32.md (issue #32), against
 * the real packaged campaign read through the app assets (the
 * [HomeAndMapScreenTest] precedent): the room runs over the in-memory
 * channel pair of `:duel` — the simulated channel the issue asks for,
 * «Inject a simulated channel only for tests» (decision D2) — and the
 * peer is driven by raw `:duel` sessions and raw frames from the test
 * thread (the room pump is synchronous and deterministic, decision
 * D6; no wall-clock dependency, the manual countdown ticker).
 *
 * Every assertion is semantics and test tags — never colors, never
 * invented connections: production injects `null` until T33 (#33)
 * supplies the LAN transport, so the Home entry stays disabled with
 * its explanation (AC-1, the issue out-of-scope clause).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DuelRoomJourneyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Best-effort screenshot when a journey fails (T25, point 3). */
    @get:Rule
    val screenshotOnFailure = ScreenshotOnFailureRule()

    @Test
    fun duelEntryDisabledWithoutChannelSource() {
        // AC-1 (production honesty): without a channel source the
        // entry exists but stays disabled with its explanation — no
        // invented connection is shown as operative.
        val campaign = realCampaign()
        setAppRoot(campaign, duelRoomViewModel = null)

        composeTestRule.onNodeWithTag("home_duel").assertIsDisplayed().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("duel_unavailable").assertIsDisplayed()

        // The rest of Home is intact (AC-3b isolation).
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed().assertIsEnabled()
        composeTestRule.onNodeWithTag("home_adventure").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun duelEntryOpensLobbyAndCancelReturnsHome() {
        // AC-1/AC-2: with an injected source the entry is enabled,
        // opens the lobby with the T12 level selector (D4) and the
        // cancel returns to Home, releasing the room.
        val campaign = realCampaign()
        val (hostEndpoint, _) = InMemoryDuelChannel.createPair()
        val duelVm = duelRoom(hostEndpoint)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").assertIsDisplayed().assertIsEnabled()
        composeTestRule.onNodeWithTag("home_duel").performClick()

        // The lobby: the level selector of the T12 catalog.
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_level_L01").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_level_L01").performClick()

        // Create the room: the level is pinned at creation (D4).
        composeTestRule.onNodeWithTag("duel_create").performClick()
        composeTestRule.onNodeWithTag("duel_waiting").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_waiting_explanation").assertIsDisplayed()

        // Cancel returns to Home and releases the room (AC-3b).
        composeTestRule.onNodeWithTag("duel_cancel").performClick()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()
        assertTrue(hostEndpoint.isClosed)
        assertEquals(DuelRoomUiState.Closed, duelVm.uiState.value)
    }

    @Test
    fun cancelReturnsHomeAndFreeIntact() {
        // AC-3b: cancelling the room returns to Home and the single
        // games stay intact — the room ViewModel is isolated from the
        // game session (the Isolation row of the DUELS.md matrix).
        val campaign = realCampaign()
        val (hostEndpoint, _) = InMemoryDuelChannel.createPair()
        val duelVm = duelRoom(hostEndpoint)
        val gameVm = setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()
        composeTestRule.onNodeWithTag("duel_waiting").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_cancel").performClick()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()

        // Free is intact: a real move is accepted after the room.
        composeTestRule.onNodeWithTag("home_free").performClick()
        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        placeFirstAcceptedMove(gameVm, slot = 0)
        assertEquals(1L, gameVm.state.value.turn)

        // The duel channel stayed released; the VM survives the route
        // exit but the room is gone (AC-7), and the room never touched
        // the game session.
        assertTrue(hostEndpoint.isClosed)
        assertNull(duelVm.session)
    }

    @Test
    fun changedProposalAfterReadyForcesConfirmingAgain() {
        // AC-5: a content change forced on the wire after the first
        // confirmation is rejected by the protocol before any READY;
        // the room never continues in PLAYING with changed content and
        // the UI explains the rejection with «Create again». The host
        // is a raw `:duel` session (the peer pattern of the JVM suite);
        // the joiner room is the one composed.
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val (hostEndpoint, joinerEndpoint) = InMemoryDuelChannel.createPair()
        val host = DuelSession(
            spec = ChallengeSpec.of(campaign, level, "round-1"),
            localPlayer = DuelPlayer.A,
            channel = hostEndpoint,
        )
        val duelVm = duelRoom(joinerEndpoint)
        setAppRoot(campaign, duelVm)

        // The joiner enters the room (writes the raw HELLO, D5.1).
        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        composeTestRule.onNodeWithTag("duel_joining").assertIsDisplayed()

        host.pump() // HELLO ⇒ ACCEPT + PROPOSING (host side)
        duelVm.pump() // the ACCEPT is retained; the joiner waits for the OFFER
        host.sendOffer() // the immutable OFFER of L01
        duelVm.pump() // ACCEPT replay + OFFER ⇒ session built ⇒ Confirming

        // AC-4: the joiner sees the offered level and its goals.
        composeTestRule.onNodeWithTag("duel_confirming").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_level_label").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_goals").assertIsDisplayed()
        assertEquals(
            "Lines: ${level.goalLines} · Gems: ${level.goalGems}",
            composeTestRule.textOf("duel_goals"),
        )

        // AC-5: a different content is proposed after the first
        // confirmation — the protocol rejects it (fingerprint check
        // before any READY, issue #31 AC-2). The forced frame travels
        // from the host side: writing into the host endpoint delivers
        // the frame into the joiner's inbox (B.write ⇒ A.inbox is the
        // other direction).
        val changedFingerprint = ChallengeSpec.of(
            campaign,
            campaign.levels.first { it.id == "L02" },
            "round-changed",
        ).fingerprint
        hostEndpoint.write(
            rawFrame(DuelMessage.Offer("round-changed", changedFingerprint, DUEL_PROTOCOL_VERSION)),
        )
        duelVm.pump()

        // The rejection is explained and re-creation is available.
        composeTestRule.onNodeWithTag("duel_rejected").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_rejected_reason").assertIsDisplayed()
        val session = requireNotNull(duelVm.session)
        assertEquals(DuelSessionPhase.CLOSED, session.phase) // never PLAYING
        assertEquals("L01", session.spec.level.id) // the confirmed content is unchanged
        assertTrue(joinerEndpoint.isClosed)

        // «Create again» (AC-5): the room returns to the lobby.
        composeTestRule.onNodeWithTag("duel_recreate").performClick()
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
    }

    @Test
    fun countdownAccessibleAndBoardGated() {
        // AC-6: the countdown is visible and accessible (semantics +
        // test tag), launched by the single START of the round, and
        // nobody can place during it — the tap and the drag on the
        // board change nothing (T34 owns placement).
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val peer = DuelSession(
            spec = ChallengeSpec.of(campaign, level, "round-1"),
            localPlayer = DuelPlayer.B,
            channel = peerEndpoint,
        )
        val countdown = ManualCountdown()
        val duelVm = duelRoom(hostEndpoint, countdown)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick() // L01 selected by default
        composeTestRule.onNodeWithTag("duel_waiting").assertIsDisplayed()

        peer.sendHello()
        duelVm.pump() // HELLO ⇒ PROPOSING
        composeTestRule.onNodeWithTag("duel_confirming").assertIsDisplayed()
        // AC-4: the gate opens only for the host in PROPOSING.
        composeTestRule.onNodeWithTag("duel_propose").assertIsEnabled()
        composeTestRule.onNodeWithTag("duel_propose").performClick() // the OFFER
        peer.pump() // the peer confirms readiness (READY)
        duelVm.pump() // READY ⇒ PLAYING + the single START ⇒ countdown

        // AC-6: the countdown is visible and accessible.
        composeTestRule.onNodeWithTag("duel_countdown").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_countdown_explanation").assertIsDisplayed()
        assertEquals(
            "Countdown: $DUEL_COUNTDOWN_SECONDS seconds remaining",
            composeTestRule.descriptionOf("duel_countdown"),
        )

        // Nobody can place during the countdown: the tap and the drag
        // are no-ops (decision D7); the round state is untouched.
        composeTestRule.onNodeWithTag("cell_0_0").performClick()
        composeTestRule.dragOnBoard(0, 0, 1, 1)
        assertEquals(
            DuelRoomUiState.Countdown(DUEL_COUNTDOWN_SECONDS),
            duelVm.uiState.value,
        )
        val session = requireNotNull(duelVm.session)
        assertEquals(0L, session.mirror().state(session.localPlayer).turn)

        // The countdown ticks and the round starts (manual ticker).
        countdown.tick(2)
        composeTestRule.onNodeWithTag("duel_countdown").assertIsDisplayed()
        assertEquals(
            "Countdown: 2 seconds remaining",
            composeTestRule.descriptionOf("duel_countdown"),
        )
        countdown.finish()
        composeTestRule.onNodeWithTag("duel_running").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("duel_countdown").assertCountEquals(0)
    }

    @Test
    fun roomSurvivesRecreation() {
        // AC-7: the recreation of the Activity (configuration change)
        // keeps the route and the room — the release belongs to the
        // route exit (Back or the explicit exits), never to the mere
        // composition dispose (the JVM exitReleasesChannel pins the
        // idempotent release).
        val restorationTester = StateRestorationTester(composeTestRule)
        val campaign = realCampaign()
        val (hostEndpoint, _) = InMemoryDuelChannel.createPair()
        val duelVm = duelRoom(hostEndpoint)
        val gameVm = GameViewModel(FixedSeedSource(FIXED_SEED), progressStoreFor(campaign))
        restorationTester.setContent {
            MaterialTheme {
                AppRoot(
                    viewModel = gameVm,
                    campaignResult = CampaignLoadResult.Success(campaign),
                    duelRoomViewModel = duelVm,
                )
            }
        }

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()
        composeTestRule.onNodeWithTag("duel_waiting").assertIsDisplayed()

        // Recreate: save the view state, dispose the composition and
        // re-emit it with the restored state.
        restorationTester.emulateSavedInstanceStateRestore()

        // The route survives (rememberSaveable): still in the room.
        composeTestRule.onNodeWithTag("duel_waiting").assertIsDisplayed()
        // The room lives on in the ViewModel: the same session, the
        // same open channel, the same negotiation phase.
        val session = requireNotNull(duelVm.session)
        assertEquals(DuelSessionPhase.NEGOTIATING, session.phase)
        assertFalse(hostEndpoint.isClosed)
    }

    // region Helpers.

    /**
     * Composes [AppRoot] with the given catalog and the optional duel
     * room ViewModel; returns the game ViewModel so a journey can play
     * after the room (AC-3b isolation).
     */
    private fun setAppRoot(
        campaign: Campaign,
        duelRoomViewModel: DuelRoomViewModel?,
    ): GameViewModel {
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
        return viewModel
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

    /** One protocol message as a framed payload (the T31 test pattern). */
    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))

    /**
     * The manual countdown of the journeys (decision D6): records the
     * start and lets the test drive the seconds — no wall-clock
     * dependency, the repo norm of deterministic dispatchers.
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
    }
}