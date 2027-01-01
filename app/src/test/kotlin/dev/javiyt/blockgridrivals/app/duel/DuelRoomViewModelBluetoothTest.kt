package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothDeviceList
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothTransport
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothTransportListener
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothTransportReasons
import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransport
import dev.javiyt.blockgridrivals.app.duel.lan.ManualAddress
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
 * The Bluetooth room state machine of docs/tasks/T36.md (issue #36)
 * driven through the [BluetoothTransport] seam with a synchronous
 * fake — the same pattern as `DuelRoomViewModelLanTest`: every state
 * the transport produces, every recoverable failure (AC-2), the
 * in-person name gate, the transport independence (a Bluetooth room
 * never touches the LAN path and vice-versa) and — the strongest JVM
 * evidence for AC-1 — the full room flow over two paired channels:
 * host creates, joiner joins the paired device, both confirm the
 * pair and the L01 proposal crosses the channel to a READY round.
 *
 * The physical two-phone matrix stays **pending** (no emulator pairs
 * two RFCOMM radios); the instrumented journey documents the manual
 * path. The T32/T33/T35 constructions keep compiling untouched: the
 * Bluetooth seam is an optional parameter (decision D2).
 */
class DuelRoomViewModelBluetoothTest {

    @Test
    fun createRoomBluetoothHostsTheRoom() {
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        assertTrue(vm.bluetoothBacked)
        assertTrue(vm.transportBacked)
        assertTrue(vm.createRoomBluetooth("L01"))
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
        assertEquals(1, transport.hostCalls)
        assertTrue("The ViewModel must register as the transport listener", transport.listenerSet)
    }

    @Test
    fun createRoomBluetoothWithAnUnknownLevelIsRejected() {
        // Decision D4: the level is pinned at creation — an unknown
        // level never reaches the transport and the state never
        // changes.
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        assertEquals(false, vm.createRoomBluetooth("L99"))
        assertEquals(0, transport.hostCalls)
        assertEquals(DuelRoomUiState.Lobby, vm.uiState.value)
    }

    @Test
    fun hostingPublishesTheBluetoothHostingState() {
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        vm.createRoomBluetooth("L01")
        transport.deliverHosting("Pixel Host")
        assertEquals(DuelRoomUiState.BluetoothHosting("Pixel Host"), vm.uiState.value)
    }

    @Test
    fun pickerPublishesThePairedDevices() {
        // Issue #36 point 1: the picker lists the paired phones; the
        // empty list is a valid state (pair from Settings), never an
        // error.
        val transport = FakeBluetoothTransport(paired = BluetoothDeviceList(listOf("Pixel A", "Pixel B"), null))
        val vm = room(transport)
        assertTrue(vm.openBluetoothDevicePicker())
        assertEquals(
            DuelRoomUiState.SelectingBluetoothDevice(devices = listOf("Pixel A", "Pixel B"), empty = false),
            vm.uiState.value,
        )
    }

    @Test
    fun pickerWithoutPairedDevicesIsNotEmptyAnError() {
        val transport = FakeBluetoothTransport(paired = BluetoothDeviceList(emptyList(), null))
        val vm = room(transport)
        assertTrue(vm.openBluetoothDevicePicker())
        assertEquals(
            DuelRoomUiState.SelectingBluetoothDevice(devices = emptyList(), empty = true),
            vm.uiState.value,
        )
    }

    @Test
    fun pickerBlockedByTheRadioIsRecoverable() {
        // AC-2: a blocked radio (off or denied permission) is a
        // recoverable error — the UI offers the system path, never a
        // dead end.
        val transport = FakeBluetoothTransport(
            paired = BluetoothDeviceList(emptyList(), BluetoothTransportReasons.RADIO_OFF),
        )
        val vm = room(transport)
        assertEquals(false, vm.openBluetoothDevicePicker())
        assertEquals(
            DuelRoomUiState.ConnectionFailed(BluetoothTransportReasons.RADIO_OFF),
            vm.uiState.value,
        )
    }

    @Test
    fun joinRoomBluetoothStartsTheJoin() {
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        assertTrue(vm.joinRoomBluetooth("Pixel Host"))
        assertEquals(DuelRoomUiState.BluetoothJoining("Pixel Host"), vm.uiState.value)
        assertEquals("Pixel Host", transport.joinedDevice)
    }

    @Test
    fun pairingReadyPublishesBothNamesForTheInPersonComparison() {
        // Issue #36 point 2: «Check the pair chosen by both» — both
        // phones publish their names; no certificates of its own.
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        vm.joinRoomBluetooth("Pixel Host")
        transport.deliverPairingReady("Pixel Join", "Pixel Host")
        assertEquals(
            DuelRoomUiState.BluetoothPairing(selfName = "Pixel Join", peerName = "Pixel Host"),
            vm.uiState.value,
        )
    }

    @Test
    fun confirmBluetoothPairingDelegatesToTheTransport() {
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        vm.joinRoomBluetooth("Pixel Host")
        transport.deliverPairingReady("Pixel Join", "Pixel Host")
        vm.confirmBluetoothPairing()
        assertEquals(1, transport.confirmCalls)
    }

    @Test
    fun rejectingTheBluetoothPairIsRecoverable() {
        // AC-2: the rejection winds the room down — the transport is
        // released and the failure is recoverable, never a dead end.
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        vm.createRoomBluetooth("L01")
        transport.deliverPairingReady("Pixel Host", "Pixel Join")
        vm.rejectBluetoothPairing()
        assertEquals(
            DuelRoomUiState.ConnectionFailed(BluetoothTransportReasons.PAIRING_REJECTED),
            vm.uiState.value,
        )
        assertEquals(1, transport.rejectCalls)
        assertTrue("The rejection must release the transport", transport.cancelCalls >= 1)
    }

    @Test
    fun bluetoothFailureIsRecoverableAndRetryable() {
        // AC-2 + AC-3: the failure ends the room, the retry returns to
        // the lobby and the same transport restarts.
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        vm.createRoomBluetooth("L01")
        transport.deliverFailed(BluetoothTransportReasons.CONNECT_FAILED)
        assertEquals(
            DuelRoomUiState.ConnectionFailed(BluetoothTransportReasons.CONNECT_FAILED),
            vm.uiState.value,
        )
        assertEquals(1, transport.cancelCalls)
        vm.recreate()
        assertEquals(DuelRoomUiState.Lobby, vm.uiState.value)
        assertEquals(2, transport.cancelCalls)
        assertTrue(vm.createRoomBluetooth("L01")) // restartable
        assertEquals(2, transport.hostCalls)
    }

    @Test
    fun exitRoomCancelsTheBluetoothTransportOnce() {
        // AC-3/AC-7: closing the room releases the transport (the
        // service stops listening) and the exit is idempotent.
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        vm.createRoomBluetooth("L01")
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
        val transport = FakeBluetoothTransport()
        val vm = room(transport)
        vm.createRoomBluetooth("L01")
        vm.exitRoom()
        val (channel, _) = streamPipePair()
        transport.deliverChannel(channel)
        assertTrue("A late channel must be released, not opened", channel.isClosed)
    }

    @Test
    fun theTransportsStayIndependent() {
        // Issue #36: opening a LAN room deactivates the Bluetooth path
        // and vice-versa — a late callback from the other transport is
        // ignored, never published.
        val lan = FakeLanTransport()
        val bluetooth = FakeBluetoothTransport()
        val vm = room(bluetooth, lan)

        vm.createRoomBluetooth("L01")
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
        vm.createRoom("L01") // the LAN room opens: Bluetooth steps aside
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
        bluetooth.deliverHosting("Pixel Host") // a late Bluetooth callback
        assertEquals("The LAN room keeps its state", DuelRoomUiState.PreparingRoom, vm.uiState.value)

        vm.recreate()
        bluetooth.deliverHosting("Pixel Host") // no room: ignored
        assertEquals(DuelRoomUiState.Lobby, vm.uiState.value)

        // And the other direction: a Bluetooth room ignores the LAN.
        assertTrue(vm.createRoom("L01"))
        lan.deliverHosting("192.168.1.23:45678", "fp", discoveryBlocked = false)
        assertTrue(vm.uiState.value is DuelRoomUiState.Hosting)
        vm.recreate()
        vm.createRoomBluetooth("L01")
        lan.deliverHosting("192.168.1.23:45678", "fp", discoveryBlocked = false) // late LAN callback
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
    }

    @Test
    fun fullBluetoothRoomFlowCarriesTheL01ProposalToAReadyRound() {
        // AC-1 minus the physical phones: two rooms over two paired
        // channels — create, join the paired device, in-person name
        // pair, the L01 proposal crosses and both seats reach the
        // round (the D5 bootstrap runs over the RFCOMM channel).
        val campaign = realCampaign()
        val hostTransport = FakeBluetoothTransport()
        val joinerTransport = FakeBluetoothTransport()
        val hostCountdown = ManualCountdown()
        val joinerCountdown = ManualCountdown()
        val host = DuelRoomViewModel(
            channelSource = null,
            campaign = campaign,
            countdown = hostCountdown,
            roundIdProvider = { "round-bt" },
            bluetoothTransport = hostTransport,
        )
        val joiner = DuelRoomViewModel(
            channelSource = null,
            campaign = campaign,
            countdown = joinerCountdown,
            roundIdProvider = { "round-bt" },
            bluetoothTransport = joinerTransport,
        )

        assertTrue(host.createRoomBluetooth("L01"))
        hostTransport.deliverHosting("Pixel Host")
        assertTrue(joiner.joinRoomBluetooth("Pixel Host"))

        // The names cross and both seats confirm the pair in person.
        hostTransport.deliverPairingReady("Pixel Host", "Pixel Join")
        joinerTransport.deliverPairingReady("Pixel Join", "Pixel Host")
        host.confirmBluetoothPairing()
        joiner.confirmBluetoothPairing()
        assertEquals(1, hostTransport.confirmCalls)
        assertEquals(1, joinerTransport.confirmCalls)

        // The paired channels deliver the rooms.
        val (hostChannel, joinerChannel) = streamPipePair()
        hostTransport.deliverChannel(hostChannel)
        joinerTransport.deliverChannel(joinerChannel)
        assertEquals(DuelRoomUiState.WaitingForPeer, host.uiState.value)
        assertEquals(DuelRoomUiState.Joining, joiner.uiState.value)

        // The joiner HELLO reaches the host (D5 bootstrap over RFCOMM).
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

        // AC-1: the L01 proposal crossed the Bluetooth channel — both
        // seats pinned the same fingerprint of the same level.
        assertEquals("L01", host.session!!.spec.level.id)
        assertEquals(host.session!!.spec.fingerprint, joiner.session!!.spec.fingerprint)

        hostChannel.close()
        joinerChannel.close()
    }

    // ----------------------------------------------------------------
    // Helpers (the patterns of DuelRoomViewModelLanTest, duplicated).
    // ----------------------------------------------------------------

    private fun room(bluetooth: FakeBluetoothTransport): DuelRoomViewModel = room(bluetooth, null)

    private fun room(bluetooth: FakeBluetoothTransport?, lan: FakeLanTransport?): DuelRoomViewModel =
        DuelRoomViewModel(
            channelSource = null,
            campaign = realCampaign(),
            countdown = ManualCountdown(),
            roundIdProvider = { "round-bt" },
            lanTransport = lan,
            bluetoothTransport = bluetooth,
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
     * The synchronous [BluetoothTransport] fake: every call is recorded
     * and every transport event is delivered straight into the
     * ViewModel on the test thread — the room state machine under test.
     */
    private class FakeBluetoothTransport(
        var paired: BluetoothDeviceList = BluetoothDeviceList(emptyList(), null),
    ) : BluetoothTransport {
        var listenerSet = false
            private set

        var hostCalls = 0
            private set
        var joinedDevice: String? = null
            private set
        var confirmCalls = 0
            private set
        var rejectCalls = 0
            private set
        var cancelCalls = 0
            private set
        var enableRequests = 0
            private set
        var settingsOpened = 0
            private set

        private var listener: BluetoothTransportListener? = null

        override fun setListener(listener: BluetoothTransportListener) {
            this.listener = listener
            listenerSet = true
        }

        override fun pairedDevices(): BluetoothDeviceList = paired

        override fun host() {
            hostCalls++
        }

        override fun join(deviceName: String) {
            joinedDevice = deviceName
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

        override fun requestRadioEnable(): Boolean {
            enableRequests++
            return true
        }

        override fun openRadioSettings() {
            settingsOpened++
        }

        override fun cancel() {
            cancelCalls++
        }

        fun deliverHosting(deviceName: String) {
            listener?.onBluetoothHosting(deviceName)
        }

        fun deliverJoining(deviceName: String) {
            listener?.onBluetoothJoining(deviceName)
        }

        fun deliverPairingReady(selfName: String, peerName: String) {
            listener?.onBluetoothPairingReady(selfName, peerName)
        }

        fun deliverChannel(channel: StreamDuelChannel) {
            listener?.onBluetoothRoomChannel(channel)
        }

        fun deliverFailed(reason: String) {
            listener?.onBluetoothFailed(reason)
        }
    }

    /**
     * The synchronous [LanTransport] fake (the pattern of
     * `DuelRoomViewModelLanTest`): only the calls the independence
     * test records are kept.
     */
    private class FakeLanTransport : LanTransport {
        var hostCalls = 0
            private set

        private var listener: dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener? = null

        override fun setListener(listener: dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener) {
            this.listener = listener
        }

        override fun host() {
            hostCalls++
        }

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