package dev.javiyt.blockgridrivals.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.app.duel.DuelChannelSource
import dev.javiyt.blockgridrivals.app.duel.DuelCountdown
import dev.javiyt.blockgridrivals.app.duel.DuelRoomUiState
import dev.javiyt.blockgridrivals.app.duel.DuelRoomViewModel
import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPeer
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransport
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransportListener
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransportReasons
import dev.javiyt.blockgridrivals.app.harness.FixedSeedSource
import dev.javiyt.blockgridrivals.app.harness.ScreenshotOnFailureRule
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
 * The instrumented journeys of docs/tasks/T37.md (issue #37): the
 * Wi-Fi Direct room states of the Compose room screen, driven through
 * the real UI with a fake [WifiP2pTransport] (the WifiP2pManager and
 * the P2P group need two physical phones without a router —
 * docs/MANUAL-TESTS.md records the pending manual cases, AC-1 of the
 * issue).
 *
 * The journeys pin what the JVM suite cannot: the three-way transport
 * selector offers Wi-Fi Direct; the nearby-phone picker lists the
 * discovered devices and the choice reaches the transport (creator or
 * guest path); the connecting state renders the chosen phone; the
 * in-person comparison reuses the shared fingerprint panel; and every
 * recoverable reason (blocked discovery, radio-off settings path,
 * transport failure, pairing rejection) renders with its way out —
 * never a dead end.
 *
 * Every assertion is semantics and test tags — never colors, never
 * wall-clock pauses: bounded condition waits and bounded virtual-time
 * advances (the JourneyHarness contract).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DuelWifiP2pJourneyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Best-effort screenshot when a journey fails (T25, point 3). */
    @get:Rule
    val screenshotOnFailure = ScreenshotOnFailureRule()

    @Test
    fun wifiP2pJoinerPicksANearbyPhoneAndConnects() {
        // AC-1: the joiner selects the Wi-Fi Direct mode, browses the
        // nearby phones and the choice reaches the transport: the room
        // shows the connecting state with the chosen device.
        val campaign = realCampaign()
        val transport = FakeWifiP2pTransport()
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()

        // The picker opens: discovery started, no peer announced yet.
        composeTestRule.onNodeWithTag("duel_p2p_select_device").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_p2p_no_devices").assertIsDisplayed()
        assertEquals(1, transport.discoverCalls)

        // The discovered phones arrive and list in the picker.
        transport.deliverPeers(listOf(PEER, OTHER_PEER))
        composeTestRule.onNodeWithTag("duel_p2p_device_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_p2p_device_1").assertIsDisplayed()

        // The choice: the guest path dials the chosen peer.
        composeTestRule.onNodeWithTag("duel_p2p_device_0").performClick()
        composeTestRule.onNodeWithTag("duel_p2p_connecting").assertIsDisplayed()
        assertTrue(
            "The connecting panel must name the chosen phone",
            composeTestRule.textOf("duel_p2p_connecting").contains(PEER.deviceName),
        )
        assertEquals(PEER, transport.joinedDevice)
        assertTrue("Discovery must stop once the room starts", transport.stopDiscoveringCalls >= 1)
    }

    @Test
    fun wifiP2pBlockedDiscoveryIsARecoverableErrorWithTheRadioPath() {
        // AC-2: a blocked discovery (radio off) is a recoverable error
        // with the reason and the system Wi-Fi settings — the app never
        // toggles the radio itself; «Try again» returns to the lobby.
        val campaign = realCampaign()
        val transport = FakeWifiP2pTransport(blocked = WifiP2pTransportReasons.RADIO_OFF)
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()

        composeTestRule.onNodeWithTag("duel_connection_failed").assertIsDisplayed()
        assertTrue(
            "The reason must name the blocked radio",
            composeTestRule.textOf("duel_connection_failed_reason").contains(WifiP2pTransportReasons.RADIO_OFF),
        )

        // The radio-off recovery path: the system Wi-Fi settings.
        composeTestRule.onNodeWithTag("duel_p2p_open_settings").assertIsDisplayed()
        composeTestRule.onNodeWithTag("duel_p2p_open_settings").performClick()
        assertEquals(1, transport.openWifiSettingsCalls)

        // «Try again»: the room returns to the lobby, recoverable.
        composeTestRule.onNodeWithTag("duel_try_again").performClick()
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
        assertEquals(DuelRoomUiState.Lobby, duelVm.uiState.value)
    }

    @Test
    fun wifiP2pCreatorPinsTheLevelAndHostsWithTheChosenPhone() {
        // AC-1: the creator pins the level at creation (decision D4),
        // picks the phone in the picker and the P2P connection is
        // requested with it — the creator may be the group owner or
        // the group client: the negotiation decides, never the lobby
        // role (docs/DUELS.md).
        val campaign = realCampaign()
        val transport = FakeWifiP2pTransport()
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick()

        // The level is pinned and the picker opens (empty until the
        // discovery announces a peer).
        composeTestRule.onNodeWithTag("duel_p2p_select_device").assertIsDisplayed()
        assertEquals(1, transport.discoverCalls)

        transport.deliverPeers(listOf(PEER))
        composeTestRule.onNodeWithTag("duel_p2p_device_0").performClick()

        // The creator path: the room prepares and requests the P2P
        // connection with the chosen phone.
        composeTestRule.onNodeWithTag("duel_preparing").assertIsDisplayed()
        assertEquals(PEER, transport.hostedDevice)
        assertEquals("L01", duelVm.session?.spec?.level?.id)
    }

    @Test
    fun wifiP2pPairingComparesTheFingerprintsInPerson() {
        // The in-person comparison (docs/DUELS.md): the Wi-Fi Direct
        // room reuses the shared T33 fingerprint panel — both full
        // fingerprints and the two decisions; confirming releases the
        // handshake gate on the transport.
        val campaign = realCampaign()
        val transport = FakeWifiP2pTransport()
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        transport.deliverPeers(listOf(PEER))
        composeTestRule.onNodeWithTag("duel_p2p_device_0").performClick()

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
    fun wifiP2pRejectingPairingIsARecoverableError() {
        // AC-2: rejecting the pair in person winds the attempt down —
        // the reason is published, the transport is cancelled and
        // «Try again» returns to the lobby: never a dead end.
        val campaign = realCampaign()
        val transport = FakeWifiP2pTransport()
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        transport.deliverPeers(listOf(PEER))
        composeTestRule.onNodeWithTag("duel_p2p_device_0").performClick()
        transport.deliverPairingReady(PEER_FINGERPRINT, FINGERPRINT)

        composeTestRule.onNodeWithTag("duel_reject_pairing").performClick()

        composeTestRule.onNodeWithTag("duel_connection_failed").assertIsDisplayed()
        assertTrue(
            composeTestRule.textOf("duel_connection_failed_reason")
                .contains(WifiP2pTransportReasons.PAIRING_REJECTED),
        )
        assertEquals(1, transport.rejectCalls)
        assertTrue("The rejected attempt must be cancelled", transport.cancelCalls >= 1)

        composeTestRule.onNodeWithTag("duel_try_again").performClick()
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
    }

    @Test
    fun wifiP2pTransportFailureIsRecoverable() {
        // AC-2: a transport failure (the group collapsed, the peer
        // vanished) is a recoverable error with the reason — the room
        // never hangs and «Try again» returns to the lobby.
        val campaign = realCampaign()
        val transport = FakeWifiP2pTransport()
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        transport.deliverPeers(listOf(PEER))
        composeTestRule.onNodeWithTag("duel_p2p_device_0").performClick()
        composeTestRule.onNodeWithTag("duel_p2p_connecting").assertIsDisplayed()

        transport.deliverFailed(WifiP2pTransportReasons.CONNECT_FAILED)

        composeTestRule.onNodeWithTag("duel_connection_failed").assertIsDisplayed()
        assertTrue(
            composeTestRule.textOf("duel_connection_failed_reason")
                .contains(WifiP2pTransportReasons.CONNECT_FAILED),
        )

        composeTestRule.onNodeWithTag("duel_try_again").performClick()
        composeTestRule.onNodeWithTag("duel_lobby_title").assertIsDisplayed()
    }

    @Test
    fun wifiP2pConfirmedChannelDrivesTheRoomThroughTheAutomaticPumpLoop() {
        // The screen pump loop (transport-backed rooms, T33/T37): once
        // the pairing delivers the TLS channel, the rival HELLO crosses
        // it and the room reaches the proposal phase **without a
        // single manual pump()** — the loop drains the channel on its
        // own (the T32 determinism lives in DuelRoomJourneyTest).
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val transport = FakeWifiP2pTransport()
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        val (roomChannel, rivalChannel) = pipePair()
        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_create").performClick() // L01 by default
        transport.deliverPeers(listOf(PEER))
        composeTestRule.onNodeWithTag("duel_p2p_device_0").performClick() // creator path
        transport.deliverPairingReady(PEER_FINGERPRINT, FINGERPRINT)
        composeTestRule.onNodeWithTag("duel_confirm_pairing").performClick()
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
    fun exitFromWifiP2pConnectingCancelsTheAttempt() {
        // AC-3: leaving the connecting room cancels the attempt — the
        // group the app formed or joined is withdrawn and the room
        // returns Home (idempotent: a second exit changes nothing).
        val campaign = realCampaign()
        val transport = FakeWifiP2pTransport()
        val duelVm = wifiP2pRoom(campaign, transport)
        setAppRoot(campaign, duelVm)

        composeTestRule.onNodeWithTag("home_duel").performClick()
        composeTestRule.onNodeWithTag("duel_transport_wifi_p2p").performClick()
        composeTestRule.onNodeWithTag("duel_join").performClick()
        transport.deliverPeers(listOf(PEER))
        composeTestRule.onNodeWithTag("duel_p2p_device_0").performClick()
        composeTestRule.onNodeWithTag("duel_p2p_connecting").assertIsDisplayed()

        composeTestRule.onNodeWithTag("duel_cancel").performClick()
        composeTestRule.onNodeWithTag("home_free").assertIsDisplayed()
        val cancelsAfterExit = transport.cancelCalls
        assertTrue("Closing the room must cancel the attempt", cancelsAfterExit >= 1)

        // A second exit changes nothing: the release is idempotent.
        duelVm.exitRoom()
        assertEquals(cancelsAfterExit, transport.cancelCalls)
    }

    // region Helpers.

    /**
     * Composes [AppRoot] with the given catalog and the Wi-Fi Direct
     * room ViewModel; returns the game ViewModel (the isolation
     * precedent of [DuelLanJourneyTest]).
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

    /** The Wi-Fi Direct room ViewModel over the fake transport. */
    private fun wifiP2pRoom(
        campaign: Campaign,
        transport: FakeWifiP2pTransport,
        countdown: DuelCountdown = ManualCountdown(),
    ): DuelRoomViewModel = DuelRoomViewModel(
        channelSource = null,
        campaign = campaign,
        countdown = countdown,
        roundIdProvider = { "round-1" },
        wifiP2pTransport = transport,
    )

    /** A socket-like channel pair over piped streams (the LAN precedent). */
    private fun pipePair(): Pair<StreamDuelChannel, StreamDuelChannel> {
        val roomOut = PipedOutputStream()
        val rivalIn = PipedInputStream(roomOut)
        val rivalOut = PipedOutputStream()
        val roomIn = PipedInputStream(rivalOut)
        return StreamDuelChannel(roomIn, roomOut) to StreamDuelChannel(rivalIn, rivalOut)
    }

    /** One protocol message as a framed payload (the T31 test pattern). */
    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))

    /**
     * The fake [WifiP2pTransport] of the instrumented journeys: records
     * every call and delivers the listener callbacks from the test
     * thread (the transport thread in production). Test-only code —
     * production goes through
     * [dev.javiyt.blockgridrivals.app.duel.wifip2p.AndroidWifiP2pTransport].
     */
    private class FakeWifiP2pTransport(
        private val blocked: String? = null,
    ) : WifiP2pTransport {

        var discoverCalls = 0
            private set
        var stopDiscoveringCalls = 0
            private set
        var confirmCalls = 0
            private set
        var rejectCalls = 0
            private set
        var cancelCalls = 0
            private set
        var openWifiSettingsCalls = 0
            private set
        var hostedDevice: WifiP2pPeer? = null
            private set
        var joinedDevice: WifiP2pPeer? = null
            private set

        private var listener: WifiP2pTransportListener? = null

        override fun setListener(listener: WifiP2pTransportListener) {
            this.listener = listener
        }

        override fun discoverPeers(): String? {
            discoverCalls++
            return blocked
        }

        override fun stopDiscovering() {
            stopDiscoveringCalls++
        }

        override fun host(device: WifiP2pPeer) {
            hostedDevice = device
        }

        override fun join(device: WifiP2pPeer) {
            joinedDevice = device
        }

        override fun confirmPairing() {
            confirmCalls++
        }

        override fun rejectPairing() {
            rejectCalls++
            // The real transport winds the attempt down on a rejection.
            cancelCalls++
        }

        override fun openWifiSettings() {
            openWifiSettingsCalls++
        }

        override fun cancel() {
            cancelCalls++
        }

        fun deliverPeers(peers: List<WifiP2pPeer>) {
            listener?.onWifiP2pPeers(peers)
        }

        fun deliverPairingReady(selfFingerprint: String, peerFingerprint: String) {
            listener?.onWifiP2pPairingReady(selfFingerprint, peerFingerprint)
        }

        fun deliverChannel(channel: StreamDuelChannel) {
            listener?.onWifiP2pRoomChannel(channel)
        }

        fun deliverFailed(reason: String) {
            listener?.onWifiP2pFailed(reason)
        }
    }

    /**
     * The manual countdown of the journeys: the Wi-Fi Direct journeys
     * never reach the countdown, but the room requires one.
     */
    private class ManualCountdown : DuelCountdown {

        override fun start(onTick: (Int) -> Unit, onFinished: () -> Unit) = Unit

        override fun cancel() = Unit
    }

    // endregion

    private companion object {
        /** The fixed seed of the suite: reproducible deals. */
        const val FIXED_SEED = 0L

        /** The nearby phones of the journeys. */
        val PEER = WifiP2pPeer(deviceName = "Pixel-Rival", deviceAddress = "aa:bb:cc:dd:ee:01")
        val OTHER_PEER = WifiP2pPeer(deviceName = "Galaxy-Other", deviceAddress = "aa:bb:cc:dd:ee:02")

        /** The room fingerprint of the journeys (64 hex, SHA-256). */
        const val FINGERPRINT =
            "9f2c1a7e5b3d8460f1e2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8"

        /** The peer fingerprint of the journeys (different, same shape). */
        const val PEER_FINGERPRINT =
            "1e2f3a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f607"
    }
}