package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.app.duel.lan.LanDuelChannel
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The LAN room state machine of docs/tasks/T33.md (issue #33) driven
 * through the [LanTransport] seam with a synchronous fake: every
 * state of [DuelRoomUiState] the transport produces, every recoverable
 * error (AC-2), the in-person pairing gate and — the strongest JVM
 * evidence for AC-1 — the full room flow over two paired channels:
 * host creates, joiner joins manually, both confirm the pairing and
 * the L01 proposal crosses the channel to a READY round.
 *
 * The T32 tests keep their simulated-channel construction untouched
 * (no transport): this suite only adds the LAN paths.
 */
class DuelRoomViewModelLanTest {

    @Test
    fun createRoomOpensTheLanRoom() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        assertTrue(vm.lanBacked)
        assertTrue(vm.createRoom("L01"))
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
        assertEquals(1, transport.hostCalls)
        assertTrue("The ViewModel must register as the transport listener", transport.listenerSet)
    }

    @Test
    fun hostingPublishesTheManualAddressAndFingerprint() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        transport.deliverHosting("192.168.1.23:45678", "a".repeat(64), discoveryBlocked = false)
        val state = vm.uiState.value
        assertTrue(state is DuelRoomUiState.Hosting)
        state as DuelRoomUiState.Hosting
        assertEquals("192.168.1.23:45678", state.manualAddress)
        assertEquals("a".repeat(64), state.fingerprint)
        assertEquals(false, state.discoveryBlocked)
    }

    @Test
    fun blockedDiscoveryIsExplainedInTheHostingState() {
        // AC-3: NSD blocked but local connectivity available — the
        // hosting state explains it and the manual path stays.
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        transport.deliverHosting("192.168.1.23:45678", "b".repeat(64), discoveryBlocked = true)
        val state = vm.uiState.value as DuelRoomUiState.Hosting
        assertEquals(true, state.discoveryBlocked)
    }

    @Test
    fun joinRoomStartsTheDiscovery() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        assertTrue(vm.joinRoom())
        assertEquals(DuelRoomUiState.Discovering(discoveryBlocked = false), vm.uiState.value)
        assertEquals(1, transport.discoverCalls)
    }

    @Test
    fun blockedDiscoveryKeepsTheManualPath() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.joinRoom()
        transport.deliverDiscoveryBlocked()
        assertEquals(DuelRoomUiState.Discovering(discoveryBlocked = true), vm.uiState.value)
    }

    @Test
    fun invalidManualAddressIsARecoverableError() {
        // AC-2: garbage is never guessed — the room reports the error
        // and keeps the way out; the transport is never called.
        val transport = FakeLanTransport()
        val vm = room(transport)
        assertEquals(false, vm.joinRoomManually("not-an-address"))
        assertEquals(
            DuelRoomUiState.ConnectionFailed(REASON_INVALID_ADDRESS),
            vm.uiState.value,
        )
        assertNull(transport.manualJoin)
        assertEquals(0, transport.cancelCalls) // nothing to cancel yet
    }

    @Test
    fun validManualAddressStartsTheJoin() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        assertEquals(true, vm.joinRoomManually(" 10.0.2.15:9000 "))
        assertEquals(DuelRoomUiState.PreparingRoom, vm.uiState.value)
        assertEquals(ManualAddress("10.0.2.15", 9000), transport.manualJoin)
    }

    @Test
    fun pairingConfirmationPublishesTheFingerprintsAndBuildsTheHostSession() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        transport.deliverPairingReady("self-fp", "peer-fp")
        assertEquals(
            DuelRoomUiState.VerifyingPairing("self-fp", "peer-fp"),
            vm.uiState.value,
        )
        vm.confirmPairing()
        assertEquals(1, transport.confirmCalls)

        val (hostChannel, _) = lanPipePair()
        transport.deliverChannel(hostChannel)
        assertEquals(DuelRoomUiState.WaitingForPeer, vm.uiState.value)
        assertNotNull("The host session must be built from the paired channel", vm.session)
        assertEquals("L01", vm.session!!.spec.level.id)
        hostChannel.close()
    }

    @Test
    fun joiningTheRoomBootstrapsTheJoinerOverThePairedChannel() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.joinRoomManually("10.0.2.15:9000")
        transport.deliverPairingReady("self-fp", "peer-fp")
        vm.confirmPairing()
        val (_, joinerChannel) = lanPipePair()
        transport.deliverChannel(joinerChannel)
        // D5 bootstrap: the raw HELLO(v1) crosses the paired channel
        // and the room waits for the OFFER (the session is built by it).
        assertEquals(DuelRoomUiState.Joining, vm.uiState.value)
        assertNull("The joiner session is built by the OFFER, not before", vm.session)
        joinerChannel.close()
    }

    @Test
    fun fullLanRoomFlowCarriesTheL01ProposalToAReadyRound() {
        // AC-1 minus the physical phones: two rooms over two paired
        // channels — create, manual join, in-person pairing, the L01
        // proposal crosses and both seats reach the round.
        val campaign = realCampaign()
        val hostTransport = FakeLanTransport()
        val joinerTransport = FakeLanTransport()
        val hostCountdown = ManualCountdown()
        val joinerCountdown = ManualCountdown()
        val host = DuelRoomViewModel(
            channelSource = null,
            campaign = campaign,
            countdown = hostCountdown,
            roundIdProvider = { "round-lan" },
            lanTransport = hostTransport,
        )
        val joiner = DuelRoomViewModel(
            channelSource = null,
            campaign = campaign,
            countdown = joinerCountdown,
            roundIdProvider = { "round-lan" },
            lanTransport = joinerTransport,
        )

        assertTrue(host.createRoom("L01"))
        hostTransport.deliverHosting("192.168.1.23:45678", "host-fp", discoveryBlocked = false)
        assertTrue(joiner.joinRoomManually("192.168.1.23:45678"))

        // The pairing reaches both seats: the fingerprints cross and
        // both confirm in person.
        hostTransport.deliverPairingReady("host-fp", "joiner-fp")
        joinerTransport.deliverPairingReady("joiner-fp", "host-fp")
        host.confirmPairing()
        joiner.confirmPairing()
        assertEquals(1, hostTransport.confirmCalls)
        assertEquals(1, joinerTransport.confirmCalls)

        // The paired channels deliver the rooms.
        val (hostChannel, joinerChannel) = lanPipePair()
        hostTransport.deliverChannel(hostChannel)
        joinerTransport.deliverChannel(joinerChannel)
        assertEquals(DuelRoomUiState.WaitingForPeer, host.uiState.value)
        assertEquals(DuelRoomUiState.Joining, joiner.uiState.value)

        // The joiner HELLO reaches the host (D5 bootstrap).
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
        // T34: Running carries the derived scores — before any move
        // both boards are at zero points, lines and gems.
        assertEquals(DuelRoomUiState.Running(0, 0, 0, 0, 0, 0), host.uiState.value)
        assertEquals(DuelRoomUiState.Running(0, 0, 0, 0, 0, 0), joiner.uiState.value)

        // AC-1: the L01 proposal crossed the LAN channel — both seats
        // pinned the same fingerprint of the same level.
        assertEquals("L01", host.session!!.spec.level.id)
        assertEquals(host.session!!.spec.fingerprint, joiner.session!!.spec.fingerprint)

        hostChannel.close()
        joinerChannel.close()
    }

    @Test
    fun rejectingThePairingIsARecoverableError() {
        // AC-2: the rejection winds the room down — never a dead end.
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        transport.deliverPairingReady("self-fp", "peer-fp")
        vm.rejectPairing()
        assertEquals(
            DuelRoomUiState.ConnectionFailed(dev.javiyt.blockgridrivals.app.duel.lan.RoomPairing.REASON_PAIRING_REJECTED),
            vm.uiState.value,
        )
        assertEquals(1, transport.rejectCalls)
        assertEquals("The rejection must release the transport", 1, transport.cancelCalls)
    }

    @Test
    fun transportFailureIsRecoverableAndRetryable() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        transport.deliverFailed("host-unavailable")
        assertEquals(DuelRoomUiState.ConnectionFailed("host-unavailable"), vm.uiState.value)
        assertEquals(1, transport.cancelCalls)
        // The recoverable retry: recreate returns to the lobby and the
        // transport is released for a fresh attempt.
        vm.recreate()
        assertEquals(DuelRoomUiState.Lobby, vm.uiState.value)
        assertEquals(2, transport.cancelCalls)
        assertTrue(vm.createRoom("L01")) // restartable
        assertEquals(2, transport.hostCalls)
    }

    @Test
    fun networkLostIsRecoverable() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        transport.deliverLost("network-lost")
        assertEquals(DuelRoomUiState.ConnectionFailed("network-lost"), vm.uiState.value)
        assertEquals(1, transport.cancelCalls)
    }

    @Test
    fun exitRoomCancelsTheLanTransportOnce() {
        // AC-3/AC-7: closing the room releases the transport (the
        // announcement stops) and the exit is idempotent.
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        vm.exitRoom()
        assertEquals(DuelRoomUiState.Closed, vm.uiState.value)
        assertEquals(1, transport.cancelCalls)
        vm.exitRoom() // idempotent
        assertEquals(1, transport.cancelCalls)
    }

    @Test
    fun channelArrivingAfterTheRoomEndedIsReleased() {
        // The room ended while the pairing ran (exit): the channel is
        // closed, never opened into a dead room.
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        vm.exitRoom()
        val (channel, _) = lanPipePair()
        transport.deliverChannel(channel)
        assertTrue("A late channel must be released, not opened", channel.isClosed)
    }

    @Test
    fun hostingFailedIsRecoverable() {
        val transport = FakeLanTransport()
        val vm = room(transport)
        vm.createRoom("L01")
        transport.deliverHostingFailed("no-local-network")
        assertEquals(DuelRoomUiState.ConnectionFailed("no-local-network"), vm.uiState.value)
        assertEquals(1, transport.cancelCalls)
    }

    // ----------------------------------------------------------------
    // Helpers (the patterns of DuelRoomViewModelTest, duplicated).
    // ----------------------------------------------------------------

    private fun room(transport: FakeLanTransport): DuelRoomViewModel = DuelRoomViewModel(
        channelSource = null,
        campaign = realCampaign(),
        countdown = ManualCountdown(),
        roundIdProvider = { "round-lan" },
        lanTransport = transport,
    )

    /** A paired LAN channel pair over piped streams (byte-exact). */
    private fun lanPipePair(): Pair<LanDuelChannel, LanDuelChannel> {
        val hostOut = PipedOutputStream()
        val joinerIn = PipedInputStream(hostOut)
        val joinerOut = PipedOutputStream()
        val hostIn = PipedInputStream(joinerOut)
        return LanDuelChannel(hostIn, hostOut) to LanDuelChannel(joinerIn, joinerOut)
    }

    /**
     * Pumps [vm] until [condition] holds or the timeout expires: the
     * LAN channels deliver asynchronously (the writer threads), so the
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
     * The synchronous [LanTransport] fake: every call is recorded and
     * every transport event is delivered straight into the ViewModel
     * on the test thread — the room state machine under test.
     */
    private class FakeLanTransport : LanTransport {
        var listenerSet = false
            private set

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

        private var listener: dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener? = null

        override fun setListener(listener: dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener) {
            this.listener = listener
            listenerSet = true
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
            // The real transport winds the attempt down on a rejection:
            // the fake mirrors that so the room contract stays honest.
            cancelCalls++
        }

        override fun cancel() {
            cancelCalls++
        }

        fun deliverHosting(address: String, fingerprint: String, discoveryBlocked: Boolean) {
            listener?.onHosting(address, fingerprint, discoveryBlocked)
        }

        fun deliverHostingFailed(reason: String) {
            listener?.onHostingFailed(reason)
        }

        fun deliverDiscovering() {
            listener?.onDiscovering()
        }

        fun deliverDiscoveryBlocked() {
            listener?.onDiscoveryBlocked()
        }

        fun deliverPairingReady(selfFingerprint: String, peerFingerprint: String) {
            listener?.onPairingReady(selfFingerprint, peerFingerprint)
        }

        fun deliverChannel(channel: LanDuelChannel) {
            listener?.onRoomChannel(channel)
        }

        fun deliverFailed(reason: String) {
            listener?.onConnectionFailed(reason)
        }

        fun deliverLost(reason: String) {
            listener?.onConnectionLost(reason)
        }
    }
}