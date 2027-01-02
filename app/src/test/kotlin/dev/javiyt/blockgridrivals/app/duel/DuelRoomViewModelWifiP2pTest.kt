package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransport
import dev.javiyt.blockgridrivals.app.duel.lan.ManualAddress
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPeer
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransport
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransportListener
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransportReasons
import dev.javiyt.blockgridrivals.duel.DuelSessionPhase
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Wi-Fi Direct room state machine of docs/tasks/T37.md (issue
 * #37) driven through the [WifiP2pTransport] seam with a synchronous
 * fake — the same pattern as `DuelRoomViewModelBluetoothTest`: every
 * state the transport produces, every recoverable failure (AC-2), the
 * in-person fingerprint gate (the T33 verified pairing over the P2P
 * group link), the transport independence (a Wi-Fi Direct room never
 * touches the LAN or Bluetooth paths and vice-versa) and — the
 * strongest JVM evidence for AC-1 — the full room flow over two P2P
 * channels: the creator pins the level and requests the connection
 * with the chosen phone, the guest joins, both confirm the fingerprints
 * and the L01 proposal crosses the channel to a READY round.
 *
 * The physical two-phone matrix stays **pending** (an emulator has no
 * second P2P radio); the instrumented journey documents the manual
 * path. The T32/T33/T35/T36 constructions keep compiling untouched:
 * the Wi-Fi Direct seam is an optional parameter (decision D2).
 */
class DuelRoomViewModelWifiP2pTest {

    @Test
    fun createRoomWifiP2pPinsTheLevelAndOpensThePicker() {
        // Issue #37 point 2: the creator pins the level at creation
        // (decision D4) and the picker of nearby phones opens; the P2P
        // connection is requested later, with the phone chosen there.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        assertTrue(vm.wifiP2pBacked)
        assertTrue(vm.transportBacked)
        assertTrue(vm.createRoomWifiP2p("L01"))
        assertEquals(1, transport.discoverCalls)
        assertEquals(
            DuelRoomUiState.SelectingWifiP2pDevice(devices = emptyList(), empty = true),
            vm.uiState.value,
        )
        assertTrue("The ViewModel must register as the transport listener", transport.listenerSet)
    }

    @Test
    fun createRoomWifiP2pWithAnUnknownLevelIsRejected() {
        // Decision D4: the level is pinned at creation — an unknown
        // level never reaches the transport and the state never
        // changes.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        assertEquals(false, vm.createRoomWifiP2p("L99"))
        assertEquals(0, transport.discoverCalls)
        assertEquals(DuelRoomUiState.Lobby, vm.uiState.value)
    }

    @Test
    fun pickerPublishesTheNearbyPhones() {
        // Issue #37 point 1: the system P2P discovery produces the
        // nearby phones; the picker lists them.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        assertTrue(vm.openWifiP2pDevicePicker())
        val peers = listOf(
            WifiP2pPeer("Pixel Host", "aa:bb:cc:dd:ee:ff"),
            WifiP2pPeer("Pixel Guest", "11:22:33:44:55:66"),
        )
        transport.deliverPeers(peers)
        assertEquals(
            DuelRoomUiState.SelectingWifiP2pDevice(devices = peers, empty = false),
            vm.uiState.value,
        )
    }

    @Test
    fun pickerWithoutNearbyPhonesIsNotAnError() {
        // AC-2: an empty picker is a valid state — no phone is nearby
        // **yet** — never a dead end.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        assertTrue(vm.openWifiP2pDevicePicker())
        transport.deliverPeers(emptyList())
        assertEquals(
            DuelRoomUiState.SelectingWifiP2pDevice(devices = emptyList(), empty = true),
            vm.uiState.value,
        )
    }

    @Test
    fun pickerBlockedByTheRadioIsRecoverable() {
        // AC-2: a blocked discovery (feature missing, radio off,
        // permission denied, location off) is a recoverable error —
        // the UI offers the system path, never a dead end.
        val transport = FakeWifiP2pTransport(blockedReason = WifiP2pTransportReasons.RADIO_OFF)
        val vm = room(transport)
        assertEquals(false, vm.openWifiP2pDevicePicker())
        assertEquals(
            DuelRoomUiState.ConnectionFailed(WifiP2pTransportReasons.RADIO_OFF),
            vm.uiState.value,
        )
        // The creator path reports the same recoverable guard.
        val creator = room(FakeWifiP2pTransport(blockedReason = WifiP2pTransportReasons.PERMISSION_DENIED))
        assertEquals(false, creator.createRoomWifiP2p("L01"))
        assertEquals(
            DuelRoomUiState.ConnectionFailed(WifiP2pTransportReasons.PERMISSION_DENIED),
            creator.uiState.value,
        )
    }

    @Test
    fun guestJoinPublishesTheConnectingState() {
        // Issue #37 point 2: the guest picks a nearby phone — the P2P
        // group forms and this seat dials the negotiated
        // groupOwnerAddress (docs/DUELS.md).
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        assertTrue(vm.openWifiP2pDevicePicker())
        val peer = WifiP2pPeer("Pixel Host", "aa:bb:cc:dd:ee:ff")
        assertTrue(vm.joinRoomWifiP2p(peer))
        assertEquals(DuelRoomUiState.WifiP2pConnecting("Pixel Host"), vm.uiState.value)
        assertEquals(peer, transport.joinedDevice)
        assertTrue("The picker closes once a phone is chosen", transport.stopDiscoverCalls >= 1)
    }

    @Test
    fun creatorPathRequestsTheConnectionWithTheChosenPhone() {
        // Issue #37 point 2 + docs/DUELS.md: the creator can be the
        // group owner **or** the group client — the negotiation
        // decides, never the lobby role. The ViewModel only requests
        // the connection with the chosen phone; the transport splits
        // the seats after the group info.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        assertTrue(vm.createRoomWifiP2p("L01"))
        val peer = WifiP2pPeer("Pixel Guest", "11:22:33:44:55:66")
        assertTrue(vm.joinRoomWifiP2p(peer))
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
        assertEquals(peer, transport.hostedDevice)
        assertTrue(transport.stopDiscoverCalls >= 1)
    }

    @Test
    fun pairingReadyPublishesBothFingerprintsForTheInPersonComparison() {
        // Issue #37 point 2: the T33 verified pairing runs over the
        // P2P group link — both fingerprints are published for the
        // in-person comparison (the shared VerifyingPairing panel).
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        vm.openWifiP2pDevicePicker()
        vm.joinRoomWifiP2p(WifiP2pPeer("Pixel Host", "aa:bb:cc:dd:ee:ff"))
        transport.deliverPairingReady("self-fp", "peer-fp")
        assertEquals(
            DuelRoomUiState.VerifyingPairing(
                selfFingerprint = "self-fp",
                peerFingerprint = "peer-fp",
            ),
            vm.uiState.value,
        )
    }

    @Test
    fun confirmWifiP2pPairingDelegatesToTheTransport() {
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        vm.openWifiP2pDevicePicker()
        vm.joinRoomWifiP2p(WifiP2pPeer("Pixel Host", "aa:bb:cc:dd:ee:ff"))
        transport.deliverPairingReady("self-fp", "peer-fp")
        vm.confirmWifiP2pPairing()
        assertEquals(1, transport.confirmCalls)
    }

    @Test
    fun rejectingTheP2pPairIsRecoverable() {
        // AC-2: the rejection winds the room down — the group the app
        // formed or joined is removed, the sockets close and the
        // failure is recoverable, never a dead end.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        vm.createRoomWifiP2p("L01")
        vm.joinRoomWifiP2p(WifiP2pPeer("Pixel Guest", "11:22:33:44:55:66"))
        transport.deliverPairingReady("self-fp", "peer-fp")
        vm.rejectWifiP2pPairing()
        assertEquals(
            DuelRoomUiState.ConnectionFailed(WifiP2pTransportReasons.PAIRING_REJECTED),
            vm.uiState.value,
        )
        assertEquals(1, transport.rejectCalls)
        assertTrue("The rejection must release the transport", transport.cancelCalls >= 1)
    }

    @Test
    fun theSharedPairingButtonsServeTheWifiP2pRoom() {
        // The VerifyingPairing panel is shared (T33): the buttons call
        // the generic confirmPairing/rejectPairing, which must reach
        // the Wi-Fi Direct gate of the active room.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        vm.openWifiP2pDevicePicker()
        vm.joinRoomWifiP2p(WifiP2pPeer("Pixel Host", "aa:bb:cc:dd:ee:ff"))
        transport.deliverPairingReady("self-fp", "peer-fp")
        vm.confirmPairing()
        assertEquals(1, transport.confirmCalls)
        vm.rejectPairing()
        assertEquals(1, transport.rejectCalls)
        assertEquals(
            DuelRoomUiState.ConnectionFailed(WifiP2pTransportReasons.PAIRING_REJECTED),
            vm.uiState.value,
        )
    }

    @Test
    fun p2pFailureIsRecoverableAndRetryable() {
        // AC-2 + AC-3: the failure ends the room, the retry returns to
        // the lobby and the same transport restarts.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        vm.createRoomWifiP2p("L01")
        vm.joinRoomWifiP2p(WifiP2pPeer("Pixel Guest", "11:22:33:44:55:66"))
        transport.deliverFailed(WifiP2pTransportReasons.CONNECT_FAILED)
        assertEquals(
            DuelRoomUiState.ConnectionFailed(WifiP2pTransportReasons.CONNECT_FAILED),
            vm.uiState.value,
        )
        assertEquals(1, transport.cancelCalls)
        vm.recreate()
        assertEquals(DuelRoomUiState.Lobby, vm.uiState.value)
        assertEquals(2, transport.cancelCalls)
        assertTrue(vm.createRoomWifiP2p("L01")) // restartable
        assertEquals(2, transport.discoverCalls)
    }

    @Test
    fun exitRoomCancelsTheP2pTransportOnce() {
        // AC-3/AC-7: closing the room releases the transport — the
        // group this app formed or joined is removed (never an
        // unrelated one) — and the exit is idempotent.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        vm.createRoomWifiP2p("L01")
        vm.exitRoom()
        assertEquals(DuelRoomUiState.Closed, vm.uiState.value)
        assertEquals(1, transport.cancelCalls)
        vm.exitRoom() // idempotent
        assertEquals(1, transport.cancelCalls)
    }

    @Test
    fun channelArrivingAfterTheRoomEndedIsReleased() {
        // AC-3: the room ended while the pairing ran (exit): the
        // channel is closed, never opened into a dead room.
        val transport = FakeWifiP2pTransport()
        val vm = room(transport)
        vm.createRoomWifiP2p("L01")
        vm.exitRoom()
        val (channel, _) = streamPipePair()
        transport.deliverChannel(channel)
        assertTrue("A late channel must be released, not opened", channel.isClosed)
    }

    @Test
    fun theTransportsStayIndependent() {
        // Issue #37: opening a LAN or Bluetooth room deactivates the
        // Wi-Fi Direct path and vice-versa — a late callback from
        // another transport is ignored, never published.
        val lan = FakeLanTransport()
        val wifiP2p = FakeWifiP2pTransport()
        val vm = DuelRoomViewModel(
            channelSource = null,
            campaign = realCampaign(),
            countdown = ManualCountdown(),
            roundIdProvider = { "round-p2p" },
            lanTransport = lan,
            wifiP2pTransport = wifiP2p,
        )

        vm.createRoomWifiP2p("L01")
        assertEquals(
            DuelRoomUiState.SelectingWifiP2pDevice(devices = emptyList(), empty = true),
            vm.uiState.value,
        )
        assertTrue(vm.createRoom("L01")) // the LAN room opens: P2P steps aside
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
        wifiP2p.deliverPeers(listOf(WifiP2pPeer("Pixel Host", "aa:bb:cc:dd:ee:ff"))) // late P2P callback
        assertEquals("The LAN room keeps its state", DuelRoomUiState.PreparingRoom, vm.uiState.value)

        vm.recreate()
        wifiP2p.deliverPeers(emptyList()) // no room: ignored
        assertEquals(DuelRoomUiState.Lobby, vm.uiState.value)

        // And the other direction: a LAN room ignores the P2P picker.
        assertTrue(vm.createRoomWifiP2p("L01"))
        vm.joinRoomWifiP2p(WifiP2pPeer("Pixel Guest", "11:22:33:44:55:66"))
        assertTrue(vm.createRoom("L01")) // the LAN room opens
        lan.deliverHosting("192.168.1.23:45678", "fp", discoveryBlocked = false)
        assertTrue(vm.uiState.value is DuelRoomUiState.Hosting)
        vm.recreate()
        vm.openWifiP2pDevicePicker()
        lan.deliverHosting("192.168.1.23:45678", "fp", discoveryBlocked = false) // late LAN callback
        assertEquals(
            DuelRoomUiState.SelectingWifiP2pDevice(devices = emptyList(), empty = true),
            vm.uiState.value,
        )
    }

    @Test
    fun fullWifiP2pRoomFlowCarriesTheL01ProposalToAReadyRound() {
        // AC-1 minus the physical phones: two rooms over two P2P
        // channels — the creator pins L01 and requests the connection
        // with the chosen phone, the guest joins, the in-person
        // fingerprints confirm and the L01 proposal crosses the
        // channel to a READY round (the D5 bootstrap runs over the
        // TLS channel of the group link).
        val campaign = realCampaign()
        val hostTransport = FakeWifiP2pTransport()
        val joinerTransport = FakeWifiP2pTransport()
        val hostCountdown = ManualCountdown()
        val joinerCountdown = ManualCountdown()
        val host = DuelRoomViewModel(
            channelSource = null,
            campaign = campaign,
            countdown = hostCountdown,
            roundIdProvider = { "round-p2p" },
            wifiP2pTransport = hostTransport,
        )
        val joiner = DuelRoomViewModel(
            channelSource = null,
            campaign = campaign,
            countdown = joinerCountdown,
            roundIdProvider = { "round-p2p" },
            wifiP2pTransport = joinerTransport,
        )

        // The creator pins L01 and picks the guest phone; the guest
        // picks the host phone. Either seat may end up as the group
        // owner: the transport negotiation decides (docs/DUELS.md).
        assertTrue(host.createRoomWifiP2p("L01"))
        assertTrue(host.joinRoomWifiP2p(WifiP2pPeer("Pixel Guest", "11:22:33:44:55:66")))
        assertTrue(joiner.openWifiP2pDevicePicker())
        assertTrue(joiner.joinRoomWifiP2p(WifiP2pPeer("Pixel Host", "aa:bb:cc:dd:ee:ff")))

        // The fingerprints cross and both seats confirm in person
        // (the T33 verified pairing over the group link).
        hostTransport.deliverPairingReady("host-fp", "guest-fp")
        joinerTransport.deliverPairingReady("guest-fp", "host-fp")
        host.confirmWifiP2pPairing()
        joiner.confirmWifiP2pPairing()
        assertEquals(1, hostTransport.confirmCalls)
        assertEquals(1, joinerTransport.confirmCalls)

        // The confirmed TLS channels deliver the rooms.
        val (hostChannel, joinerChannel) = streamPipePair()
        hostTransport.deliverChannel(hostChannel)
        joinerTransport.deliverChannel(joinerChannel)
        assertEquals(DuelRoomUiState.WaitingForPeer, host.uiState.value)
        assertEquals(DuelRoomUiState.Joining, joiner.uiState.value)

        // The joiner HELLO reaches the host (D5 bootstrap over TLS).
        assertTrue(
            "The host must process the joiner HELLO",
            pumpUntil(host) { it.session?.phase == DuelSessionPhase.PROPOSING },
        )
        // The host proposes the pinned L01 (D3/D4).
        host.propose()
        // The joiner receives the OFFER: the session is built from the
        // offered fingerprint and confirms automatically (D3).
        assertTrue("The joiner must build its session from the OFFER", pumpUntil(joiner) { it.session != null })
        val joinerState = joiner.uiState.value
        assertTrue("The joiner must confirm automatically", joinerState is DuelRoomUiState.Confirming)
        (joinerState as DuelRoomUiState.Confirming).let {
            assertEquals("L01", it.levelId)
            assertTrue("The joiner confirms without a button (D3)", it.selfConfirmed)
        }

        // The READY crosses: both seats confirm and the round starts.
        assertTrue("The host must process the READY", pumpUntil(host) { it.session?.phase == DuelSessionPhase.PLAYING })
        assertTrue("The joiner must process the START", pumpUntil(joiner) { it.session?.phase == DuelSessionPhase.PLAYING })
        hostCountdown.finish()
        joinerCountdown.finish()
        assertEquals(DuelRoomUiState.Running(0, 0, 0, 0, 0, 0), host.uiState.value)
        assertEquals(DuelRoomUiState.Running(0, 0, 0, 0, 0, 0), joiner.uiState.value)

        // AC-1: the L01 proposal crossed the Wi-Fi Direct channel —
        // both seats pinned the same fingerprint of the same level.
        assertEquals("L01", host.session!!.spec.level.id)
        assertEquals(host.session!!.spec.fingerprint, joiner.session!!.spec.fingerprint)

        hostChannel.close()
        joinerChannel.close()
    }

    // ----------------------------------------------------------------
    // Helpers (the patterns of DuelRoomViewModelBluetoothTest, duplicated).
    // ----------------------------------------------------------------

    private fun room(wifiP2p: FakeWifiP2pTransport): DuelRoomViewModel =
        DuelRoomViewModel(
            channelSource = null,
            campaign = realCampaign(),
            countdown = ManualCountdown(),
            roundIdProvider = { "round-p2p" },
            wifiP2pTransport = wifiP2p,
        )

    /** A paired channel pair over piped streams (byte-exact). */
    private fun streamPipePair(): Pair<StreamDuelChannel, StreamDuelChannel> {
        val hostOut = PipedOutputStream()
        val joinerIn = PipedInputStream(hostOut)
        val joinerOut = PipedOutputStream()
        val hostIn = PipedInputStream(joinerOut)
        return StreamDuelChannel(hostIn, hostOut) to StreamDuelChannel(joinerIn, joinerOut)
    }

    /**
     * Pumps [vm] until [condition] holds or the timeout expires: the
     * channels deliver asynchronously (the writer threads), so the
     * test pumps with a bounded wait instead of a single synchronous
     * pass.
     */
    private fun pumpUntil(vm: DuelRoomViewModel, condition: (DuelRoomViewModel) -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            vm.pump()
            if (condition(vm)) return true
            Thread.sleep(5)
        }
        return condition(vm)
    }

    private fun realCampaign(): Campaign {
        val result = parseCampaign(contentFileText("content/campaign.json"))
        check(result is CampaignLoadResult.Success) { "expected Success but got $result" }
        return result.campaign
    }

    private fun contentFileText(relativePath: String): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw AssertionError("$relativePath not found from ${System.getProperty("user.dir")}")
    }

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

        fun finish() {
            onFinished?.invoke()
        }
    }

    /**
     * The synchronous [WifiP2pTransport] fake: every call is recorded
     * and every transport event is delivered straight into the
     * ViewModel on the test thread — the room state machine under test.
     */
    private class FakeWifiP2pTransport(
        var blockedReason: String? = null,
    ) : WifiP2pTransport {
        var listenerSet = false
            private set

        var discoverCalls = 0
            private set
        var stopDiscoverCalls = 0
            private set
        var hostedDevice: WifiP2pPeer? = null
            private set
        var joinedDevice: WifiP2pPeer? = null
            private set
        var confirmCalls = 0
            private set
        var rejectCalls = 0
            private set
        var cancelCalls = 0
            private set
        var settingsOpened = 0
            private set

        private var listener: WifiP2pTransportListener? = null

        override fun setListener(listener: WifiP2pTransportListener) {
            this.listener = listener
            listenerSet = true
        }

        override fun discoverPeers(): String? {
            discoverCalls++
            return blockedReason
        }

        override fun stopDiscovering() {
            stopDiscoverCalls++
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
            // The real transport winds the attempt down on a rejection:
            // the fake mirrors that so the room contract stays honest.
            cancelCalls++
        }

        override fun openWifiSettings() {
            settingsOpened++
        }

        override fun cancel() {
            cancelCalls++
        }

        fun deliverPeers(devices: List<WifiP2pPeer>) {
            listener?.onWifiP2pPeers(devices)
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
     * The synchronous [LanTransport] fake (the pattern of
     * `DuelRoomViewModelLanTest`): only the calls the independence
     * test records are kept.
     */
    private class FakeLanTransport : LanTransport {
        private var listener: dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener? = null

        override fun setListener(listener: dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener) {
            this.listener = listener
        }

        override fun host() = Unit

        override fun discover() = Unit

        override fun joinManual(address: ManualAddress) = Unit

        override fun confirmPairing() = Unit

        override fun rejectPairing() = Unit

        override fun cancel() = Unit

        fun deliverHosting(address: String, fingerprint: String, discoveryBlocked: Boolean) {
            listener?.onHosting(address, fingerprint, discoveryBlocked)
        }
    }
}