package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.duel.DuelChannelSource
import dev.javiyt.blockgridrivals.app.duel.DuelCountdown
import dev.javiyt.blockgridrivals.app.duel.DuelRoomUiState
import dev.javiyt.blockgridrivals.app.duel.DuelRoomViewModel
import dev.javiyt.blockgridrivals.app.duel.REASON_INVALID_ADDRESS
import dev.javiyt.blockgridrivals.app.duel.lan.LanDuelChannel
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransport
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener
import dev.javiyt.blockgridrivals.app.duel.lan.ManualAddress
import dev.javiyt.blockgridrivals.app.duel.lan.RoomPairing
import dev.javiyt.blockgridrivals.app.harness.ScreenshotOnFailureRule
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.progressStoreFor
import dev.javiyt.blockgridrivals.app.harness.realCampaign
import dev.javiyt.blockgridrivals.app.harness.textOf
import dev.javiyt.blockgridrivals.duel.DUEL_PROTOCOL_VERSION
import dev.javiyt.blockgridrivals.duel.DuelFrameCodec
import dev.javiyt.blockgridrivals.duel.DuelMessage
import dev.javiyt.blockgridrivals.duel.DuelMessageCodec
import dev.javiyt.blockgridrivals.duel.DuelSessionPhase
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * The instrumented journeys of docs/tasks/T33.md (issue #33): the LAN
 * room states of the Compose room screen, driven through the real UI
 * with a fake [LanTransport] (the NSD/JSSE adapters need two physical
 * phones — docs/MANUAL-TESTS.md records the pending manual cases, AC-1
 * of the issue).
 *
 * The journeys pin what the JVM suite cannot: the LAN panels render
 * the address, the fingerprints and the recoverable reasons; the
 * manual `ip:port` field of AC-3 works end to end; and the screen's
 * automatic pump loop ([DuelRoomScreen] `lanBacked`) drains the
 * socket-backed channel on its own — no manual `pump()` here, the
 * T32 determinism lives in [DuelRoomJourneyTest].
 *
 * Every assertion is semantics and test tags — never colors, never
 * wall-clock pauses: bounded condition waits and bounded virtual-time
 * advances (the JourneyHarness contract).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DuelLanJourneyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Best-effort screenshot when a journey fails (T25, point 3). */
    @get:Rule
    val screenshotOnFailure = ScreenshotOnFailureRule()

    @Test
    fun createRoomPreparesAndThenHostsTheLanRoom() {
        // AC-1/AC-3: creating a LAN room prepares it, then hosts it:
        // the manual address and the room fingerprint are published
        // for the in-person comparison, and cancel returns Home.
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_level_L01").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()

        // The bounded preparation (the announcement is not up yet).
        composeTestRule.onNodeWithTag("duel_preparing").assertIsDisplayed()
        assertEquals(1, transport.hostCalls)

        // The transport announces: the room shows the address and the
        // fingerprint the rival will compare in person.
        transport.deliverHosting("192.168.1.42:51234", FINGERPRINT, discoveryBlocked = false)
        composeTestRule.onNodeWithTag("duel_hosting").assertIsDisplayed()
        assertTrue(
            "The hosting panel must carry the manual address",
            composeTestRule.textOf("duel_hosting_address").contains("192.168.1.42:51234"),
        )
        assertTrue(
            "The hosting panel must carry the room fingerprint",
            composeTestRule.textOf("duel_hosting_fingerprint").contains(FINGERPRINT),
        )

        // Cancel returns to Home and cancels the attempt (AC-3: the
        // room stops being announced once it is closed).
        composeTestRule.onNodeWithTag("duel_cancel").performClick()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()
        assertTrue("Closing the room must cancel the attempt", transport.cancelCalls >= 1)
    }

    @Test
    fun blockedDiscoveryStillHostsAndExplainsTheManualPath() {
        // AC-3: when discovery is blocked the room still hosts — the
        // panel explains that the rival must type the address by hand.
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()
        transport.deliverHosting("192.168.1.42:51234", FINGERPRINT, discoveryBlocked = true)

        composeTestRule.onNodeWithTag("duel_hosting").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_discovery_blocked").assertIsDisplayed()
    }

    @Test
    fun joinRoomDiscoversAndOffersTheManualPath() {
        // AC-3: the joiner browses for rooms and keeps the manual
        // `ip:port` field — the path that works when NSD is blocked.
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()

        composeTestRule.onNodeWithTag("duel_discovering").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_discovering_explanation").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_manual_address_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_manual_join").assertIsDisplayed()
        assertEquals(1, transport.discoverCalls)
    }

    @Test
    fun invalidManualAddressIsARecoverableErrorAndRetryReturnsToTheLobby() {
        // AC-2/AC-3: a malformed address is a recoverable error with
        // the reason and the way out — never a dead end; «Try again»
        // returns to the lobby.
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        composeTestRule.onNodeWithTag("duel_manual_address_input")
            .performTextReplacement("not-an-address")
        composeTestRule.onNodeWithTag("duel_manual_join").performClick()

        composeTestRule.onNodeWithTag("duel_connection_failed").assertIsDisplayed()
        assertTrue(
            "The reason must name the invalid address",
            composeTestRule.textOf("duel_connection_failed_reason").contains(REASON_INVALID_ADDRESS),
        )

        // «Try again»: the room returns to the lobby, recoverable.
        composeTestRule.onNodeWithTag("duel_try_again").performClick()
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
        assertEquals(DuelRoomUiState.Lobby, duelVm.uiState.value)
    }

    @Test
    fun validManualAddressStartsTheJoinAttempt() {
        // AC-3: the typed `ip:port` reaches the transport and the room
        // prepares the join (the pairing verification follows on the
        // transport thread — the JVM suite pins the whole flow).
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        composeTestRule.onNodeWithTag("duel_manual_address_input")
            .performTextReplacement("192.168.1.42:51234")
        composeTestRule.onNodeWithTag("duel_manual_join").performClick()

        composeTestRule.onNodeWithTag("duel_preparing").assertIsDisplayed()
        assertEquals(ManualAddress("192.168.1.42", 51234), transport.manualJoin)
    }

    @Test
    fun verifyingPairingComparesTheFingerprintsInPerson() {
        // The in-person comparison (docs/DUELS.md): the panel carries
        // both full fingerprints and the two decisions; confirming
        // releases the handshake gate on the transport.
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        transport.deliverPairingReady(PEER_FINGERPRINT, FINGERPRINT)

        composeTestRule.onNodeWithTag("duel_verifying_pairing").assertIsDisplayed()
        assertTrue(
            composeTestRule.textOf("duel_self_fingerprint").contains(PEER_FINGERPRINT),
        )
        assertTrue(
            composeTestRule.textOf("duel_peer_fingerprint").contains(FINGERPRINT),
        )

        composeTestRule.onNodeWithTag("duel_confirm_pairing").performClick()
        assertEquals(1, transport.confirmCalls)
    }

    @Test
    fun pairedChannelDrivesTheRoomThroughTheAutomaticPumpLoop() {
        // The screen pump loop (decision D6, LAN rooms only): once the
        // pairing delivers the socket-backed channel, the rival HELLO
        // crosses it and the room reaches the proposal phase **without
        // a single manual pump()** — the loop drains the channel on
        // its own (the T32 determinism lives in DuelRoomJourneyTest).
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        val (roomChannel, rivalChannel) = pipePair()
        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick() // L01 by default
        transport.deliverHosting("192.168.1.42:51234", FINGERPRINT, discoveryBlocked = false)
        transport.deliverChannel(roomChannel)

        // The host seat waits for the rival HELLO (D5 bootstrap).
        composeTestRule.onNodeWithTag("duel_waiting").assertIsDisplayed()

        // The rival writes the raw HELLO(v1): the automatic pump loop
        // must deliver it to the session without any manual pump().
        rivalChannel.write(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)))

        // The pump loop suspends on `delay` — in a Compose test that
        // delay runs on the **test frame clock** (virtual time), so the
        // wait advances the clock instead of sleeping: bounded virtual
        // time, bounded real time, never an arbitrary pause (the
        // JourneyHarness contract). From here on autoAdvance is off:
        // every step is explicit.
        composeTestRule.mainClock.autoAdvance = false
        var virtualDeadline = 10_000L // 10s of virtual time: generous
        val realDeadline = android.os.SystemClock.uptimeMillis() + 10_000
        var reached = false
        while (
            virtualDeadline > 0 &&
                android.os.SystemClock.uptimeMillis() < realDeadline &&
                !reached
        ) {
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()
            reached =
                duelVm.uiState.value is DuelRoomUiState.Confirming &&
                duelVm.session?.phase == DuelSessionPhase.PROPOSING
            if (!reached) virtualDeadline -= 100
        }
        assertTrue(
            "The automatic pump loop must drive the room to the proposal phase " +
                "(state=${duelVm.uiState.value}, session=${duelVm.session?.phase})",
            reached,
        )
        composeTestRule.onNodeWithTag("duel_confirming").assertIsDisplayed()
        assertEquals(level.id, duelVm.session?.spec?.level?.id)

        rivalChannel.close()
        roomChannel.close()
    }

    @Test
    fun rejectingPairingIsARecoverableError() {
        // AC-2: rejecting the pairing winds the attempt down — the
        // reason is published, the transport is cancelled and «Try
        // again» returns to the lobby: never a dead end.
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        transport.deliverPairingReady(PEER_FINGERPRINT, FINGERPRINT)
        composeTestRule.onNodeWithTag("duel_reject_pairing").performClick()

        composeTestRule.onNodeWithTag("duel_connection_failed").assertIsDisplayed()
        assertTrue(
            composeTestRule.textOf("duel_connection_failed_reason").contains(RoomPairing.REASON_PAIRING_REJECTED),
        )
        assertEquals(1, transport.rejectCalls)
        assertTrue("The rejected attempt must be cancelled", transport.cancelCalls >= 1)

        composeTestRule.onNodeWithTag("duel_try_again").performClick()
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
    }

    @Test
    fun transportFailureIsRecoverableAndRetryable() {
        // AC-2: a transport failure (host unavailable, network lost)
        // is a recoverable error with the reason — the room never
        // hangs and «Try again» returns to the lobby.
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()
        transport.deliverHosting("192.168.1.42:51234", FINGERPRINT, discoveryBlocked = false)
        transport.deliverConnectionFailed("host-unavailable")

        composeTestRule.onNodeWithTag("duel_connection_failed").assertIsDisplayed()
        assertTrue(
            composeTestRule.textOf("duel_connection_failed_reason").contains("host-unavailable"),
        )

        // The network can drop mid-attempt: the same recoverable path.
        composeTestRule.onNodeWithTag("duel_try_again").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()
        transport.deliverHosting("192.168.1.42:51234", FINGERPRINT, discoveryBlocked = false)
        transport.deliverConnectionLost("network-lost")
        composeTestRule.onNodeWithTag("duel_connection_failed").assertIsDisplayed()
        assertTrue(
            composeTestRule.textOf("duel_connection_failed_reason").contains("network-lost"),
        )
        composeTestRule.onNodeWithTag("duel_try_again").performClick()
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
    }

    @Test
    fun exitReleasesTheLanAttemptOnce() {
        // AC-7: leaving the room cancels the attempt exactly once —
        // the release is idempotent, the announcement stops (AC-3).
        val campaign = realCampaign()
        val transport = FakeLanTransport()
        val duelVm = lanRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()
        transport.deliverHosting("192.168.1.42:51234", FINGERPRINT, discoveryBlocked = false)

        composeTestRule.onNodeWithTag("duel_cancel").performClick()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()
        val cancelsAfterExit = transport.cancelCalls

        // A second exit changes nothing: the release is idempotent.
        duelVm.exitRoom()
        assertEquals(cancelsAfterExit, transport.cancelCalls)
    }

    // region Helpers.

    /**
     * Composes [AppRoot] with the given catalog and the LAN room
     * ViewModel; returns the game ViewModel (the isolation precedent
     * of [DuelRoomJourneyTest]).
     */
    private fun setAppRoot(
        campaign: Campaign,
        duelRoomViewModel: DuelRoomViewModel,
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

    /** The LAN room ViewModel over the fake transport (no channel source). */
    private fun lanRoom(
        campaign: Campaign,
        transport: FakeLanTransport,
        countdown: DuelCountdown = ManualCountdown(),
    ): DuelRoomViewModel = DuelRoomViewModel(
        channelSource = null,
        campaign = campaign,
        countdown = countdown,
        roundIdProvider = { "round-1" },
        lanTransport = transport,
    )

    /** A socket-like channel pair over piped streams (the JVM precedent). */
    private fun pipePair(): Pair<LanDuelChannel, LanDuelChannel> {
        val roomOut = PipedOutputStream()
        val rivalIn = PipedInputStream(roomOut)
        val rivalOut = PipedOutputStream()
        val roomIn = PipedInputStream(rivalOut)
        return LanDuelChannel(roomIn, roomOut) to LanDuelChannel(rivalIn, rivalOut)
    }

    /** One protocol message as a framed payload (the T31 test pattern). */
    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))

    /**
     * The fake [LanTransport] of the instrumented journeys: records
     * every call and delivers the listener callbacks from the test
     * thread (the transport thread in production). Test-only code —
     * production goes through [dev.javiyt.blockgridrivals.app.duel.lan.AndroidLanTransport].
     */
    private class FakeLanTransport : LanTransport {

        var hostCalls = 0
            private set
        var discoverCalls = 0
            private set
        var confirmCalls = 0
            private set
        var rejectCalls = 0
            private set
        var cancelCalls = 0
            private set
        var manualJoin: ManualAddress? = null
            private set

        private var listener: LanTransportListener? = null

        override fun setListener(listener: LanTransportListener) {
            this.listener = listener
        }

        override fun host() {
            hostCalls++
        }

        override fun discover() {
            discoverCalls++
        }

        override fun joinManual(address: ManualAddress) {
            manualJoin = address
        }

        override fun confirmPairing() {
            confirmCalls++
        }

        override fun rejectPairing() {
            rejectCalls++
            // The real transport winds the attempt down on a rejection.
            cancelCalls++
        }

        override fun cancel() {
            cancelCalls++
        }

        fun deliverHosting(address: String, fingerprint: String, discoveryBlocked: Boolean) {
            listener?.onHosting(address, fingerprint, discoveryBlocked)
        }

        fun deliverPairingReady(selfFingerprint: String, peerFingerprint: String) {
            listener?.onPairingReady(selfFingerprint, peerFingerprint)
        }

        fun deliverChannel(channel: LanDuelChannel) {
            listener?.onRoomChannel(channel)
        }

        fun deliverConnectionFailed(reason: String) {
            listener?.onConnectionFailed(reason)
        }

        fun deliverConnectionLost(reason: String) {
            listener?.onConnectionLost(reason)
        }
    }

    /**
     * The manual countdown of the journeys (decision D6): the LAN
     * journeys never reach the countdown, but the room requires one.
     */
    private class ManualCountdown : DuelCountdown {

        override fun start(onTick: (Int) -> Unit, onFinished: () -> Unit) = Unit

        override fun cancel() = Unit
    }

    // endregion

    private companion object {
        /** The fixed seed of the suite: reproducible deals. */
        const val FIXED_SEED = 0L

        /** The room fingerprint of the journeys (64 hex, SHA-256). */
        const val FINGERPRINT =
            "9f2c1a7e5b3d8460f1e2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8"

        /** The peer fingerprint of the journeys (different, same shape). */
        const val PEER_FINGERPRINT =
            "1e2f3a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f607"
    }
}