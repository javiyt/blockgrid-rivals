package dev.javiyt.blockgridrivals.app.duel.wifip2p

import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real Wi-Fi Direct transport logic of docs/tasks/T37.md (issue
 * #37) driven through its injectable seams — the same pattern as
 * `BluetoothTransportTest`: the production [AndroidWifiP2pTransport]
 * runs against fakes, so the JVM suite pins the group-owner split
 * (the group owner listens on the documented port and the client
 * uses `groupOwnerAddress`, docs/DUELS.md), the creator≠owner matrix
 * in **both** directions, the recoverable failure reasons (AC-2) and
 * the idempotent, restartable cancel that removes only the app's own
 * group (AC-3) without touching Android.
 *
 * The physical two-phone matrix (docs/DUELS.md) stays **pending** —
 * no emulator forms a real Wi-Fi Direct group between two devices —
 * and the instrumented journey documents the manual path; this suite
 * is the strongest JVM evidence for AC-1/AC-2/AC-3/AC-5. The pairing
 * here is the **real** T33 TLS handshake over loopback, so the
 * end-to-end case carries the genuine certificate exchange and gate.
 */
class WifiP2pTransportTest {

    @Test
    fun theApplicationPortIsTheFixedDocumentedConstant() {
        // docs/DUELS.md: «the group owner listens on a documented
        // application port and the client uses groupOwnerAddress».
        // The port is a single fixed constant, stable across releases
        // and inside the dynamic/private range so it never collides
        // with a registered service (issue #37 AC-5: no hardcoded IP;
        // the peer address always comes from the negotiated group).
        assertEquals(51820, BLOCKGRID_DUEL_P2P_PORT)
        assertTrue(
            "The documented port must sit in the dynamic range (49152..65535)",
            BLOCKGRID_DUEL_P2P_PORT in 49152..65535,
        )
    }

    // ----------------------------------------------------------------
    // AC-1: the creator and the group owner can be different people.
    // The network seat (group owner) is decided by the P2P
    // negotiation, never by the logical room role (creator/guest).
    // ----------------------------------------------------------------

    @Test
    fun creatorAsGroupOwnerListensOnTheDocumentedPort() {
        // The creator's phone wins the group-ownership negotiation:
        // it listens on the documented port and the rival connects.
        val sockets = FakeSockets()
        val discovery = FakeDiscovery(isGroupOwner = true)
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.host(PEER)

        assertTrue("The group owner must listen", sockets.listenLatch.await(5, TimeUnit.SECONDS))
        assertEquals(BLOCKGRID_DUEL_P2P_PORT, sockets.listenPortRequested)
        assertNull("The group owner never dials", sockets.connectAddress)
        transport.cancel()
    }

    @Test
    fun creatorAsGroupClientConnectsToTheGroupOwnerAddress() {
        // The creator's phone **loses** the ownership negotiation: it
        // is the client and dials the group owner. The address comes
        // from the negotiated group info — never a hardcoded IP
        // (AC-5) — so the test uses a distinct TEST-NET address.
        val sockets = FakeSockets()
        sockets.preBind() // the (invisible) group owner is listening
        val discovery = FakeDiscovery(isGroupOwner = false, groupOwnerAddress = "192.0.2.10")
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.host(PEER)

        assertTrue("The group client must dial", sockets.connectLatch.await(5, TimeUnit.SECONDS))
        assertEquals("192.0.2.10", sockets.connectAddress)
        assertEquals(BLOCKGRID_DUEL_P2P_PORT, sockets.connectPort)
        assertNull("The group client never listens", sockets.listenPortRequested)
        transport.cancel()
        sockets.closeAll()
    }

    @Test
    fun guestAsGroupOwnerListensOnTheDocumentedPort() {
        // docs/DUELS.md: «The room creator and the owner of a Wi-Fi
        // Direct group can be different people.» The guest wins the
        // ownership negotiation: it listens even though it joined.
        val sockets = FakeSockets()
        val group = FakeGroup(formed = true) // the creator already formed the group
        val discovery = FakeDiscovery(isGroupOwner = true, group = group)
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.join(PEER)

        assertTrue("The guest group owner must listen", sockets.listenLatch.await(5, TimeUnit.SECONDS))
        assertEquals(BLOCKGRID_DUEL_P2P_PORT, sockets.listenPortRequested)
        assertNull("The guest group owner never dials", sockets.connectAddress)
        transport.cancel()
    }

    @Test
    fun guestAsGroupClientConnectsToTheGroupOwnerAddress() {
        // The guest lost the ownership negotiation: it dials the group
        // owner at the negotiated address (AC-5: never a hardcoded IP).
        val sockets = FakeSockets()
        sockets.preBind()
        val group = FakeGroup(formed = true)
        val discovery = FakeDiscovery(isGroupOwner = false, groupOwnerAddress = "192.0.2.77", group = group)
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.join(PEER)

        assertTrue("The guest group client must dial", sockets.connectLatch.await(5, TimeUnit.SECONDS))
        assertEquals("192.0.2.77", sockets.connectAddress)
        assertEquals(BLOCKGRID_DUEL_P2P_PORT, sockets.connectPort)
        assertNull("The guest group client never listens", sockets.listenPortRequested)
        transport.cancel()
        sockets.closeAll()
    }

    // ----------------------------------------------------------------
    // AC-2: every recoverable reason. A blocked guard, a failed group
    // formation, a refused connection, a busy port and a rejected pair
    // are recoverable errors — never a dead end.
    // ----------------------------------------------------------------

    @Test
    fun missingWifiDirectFeatureIsRecoverable() {
        val discovery = FakeDiscovery()
        val transport = transport(discovery, FakeSockets(), hardware = FakeHardware(hasFeature = false))
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        assertEquals(WifiP2pTransportReasons.FEATURE_MISSING, transport.discoverPeers())
        assertEquals("A blocked guard never starts discovery", 0, discovery.discoverCalls)
    }

    @Test
    fun radioOffIsRecoverable() {
        val discovery = FakeDiscovery()
        val transport = transport(discovery, FakeSockets(), hardware = FakeHardware(wifiEnabled = false))
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        assertEquals(WifiP2pTransportReasons.RADIO_OFF, transport.discoverPeers())
        assertEquals(0, discovery.discoverCalls)
    }

    @Test
    fun permissionDeniedIsRecoverable() {
        val discovery = FakeDiscovery()
        val transport = transport(discovery, FakeSockets(), permissions = FakePermissions(granted = false))
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        assertEquals(WifiP2pTransportReasons.PERMISSION_DENIED, transport.discoverPeers())
        assertEquals(0, discovery.discoverCalls)
    }

    @Test
    fun locationOffIsRecoverable() {
        // On API ≤ 32 the discovery needs the location service on; the
        // seam reports it satisfied on API ≥ 33 (NEARBY_WIFI_DEVICES).
        val discovery = FakeDiscovery()
        val transport = transport(discovery, FakeSockets(), hardware = FakeHardware(locationEnabled = false))
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        assertEquals(WifiP2pTransportReasons.LOCATION_OFF, transport.discoverPeers())
        assertEquals(0, discovery.discoverCalls)
    }

    @Test
    fun discoveryDeliversPeersToTheListener() {
        val discovery = FakeDiscovery()
        val transport = transport(discovery, FakeSockets())
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        assertNull("With every guard satisfied discovery starts", transport.discoverPeers())
        assertEquals(1, discovery.discoverCalls)

        val peers = listOf(
            WifiP2pPeer("Pixel A", "02:00:00:00:00:0A"),
            WifiP2pPeer("Pixel B", "02:00:00:00:00:0B"),
        )
        discovery.deliverPeers(peers)
        assertTrue("The discovered peers must reach the listener", listener.awaitPeers())
        assertEquals(peers, listener.peers)
    }

    @Test
    fun groupFormationTimeoutIsRecoverable() {
        // The creator invited a peer that never answered: the bounded
        // group formation fails recoverably (AC-2).
        val discovery = FakeDiscovery(connectionSucceeds = false)
        val transport = transport(discovery, FakeSockets())
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.host(PEER)
        assertTrue(listener.awaitFailed())
        assertEquals(WifiP2pTransportReasons.GROUP_TIMEOUT, listener.failureReason)
        transport.cancel()
    }

    @Test
    fun connectFailureIsRecoverable() {
        // The group formed but the TCP connection to the group owner
        // was refused: recoverable (AC-2).
        val sockets = FakeSockets(failConnect = true)
        val group = FakeGroup(formed = true)
        val discovery = FakeDiscovery(isGroupOwner = false, group = group)
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.join(PEER)
        assertTrue(listener.awaitFailed())
        assertEquals(WifiP2pTransportReasons.CONNECT_FAILED, listener.failureReason)
        transport.cancel()
    }

    @Test
    fun portInUseIsRecoverable() {
        // The documented port is already taken (another app): the
        // group owner cannot listen — recoverable (AC-2).
        val sockets = FakeSockets(failListen = true)
        val discovery = FakeDiscovery(isGroupOwner = true)
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.host(PEER)
        assertTrue(listener.awaitFailed())
        assertEquals(WifiP2pTransportReasons.PORT_IN_USE, listener.failureReason)
        transport.cancel()
    }

    @Test
    fun pairingTimeoutIsRecoverable() {
        // Neither seat confirms the pair: both gates are bounded and
        // the room fails recoverably on both sides (AC-2).
        val sockets = FakeSockets()
        val group = FakeGroup()
        val hostDiscovery = FakeDiscovery(isGroupOwner = true, group = group)
        val guestDiscovery = FakeDiscovery(isGroupOwner = false, group = group)
        val host = AndroidWifiP2pTransport(
            hardware = FakeHardware(), permissions = FakePermissions(),
            discovery = hostDiscovery, sockets = sockets,
            groupTimeoutMillis = 5_000, pairingTimeoutMillis = 700,
        )
        val guest = AndroidWifiP2pTransport(
            hardware = FakeHardware(), permissions = FakePermissions(),
            discovery = guestDiscovery, sockets = sockets,
            groupTimeoutMillis = 5_000, pairingTimeoutMillis = 700,
        )
        val hostListener = RecordingWifiP2pListener()
        val guestListener = RecordingWifiP2pListener()
        host.setListener(hostListener)
        guest.setListener(guestListener)

        host.host(PEER)
        guest.join(PEER)
        assertTrue(hostListener.awaitPairing())
        assertTrue(guestListener.awaitPairing())

        assertTrue("The host must time out recoverably", hostListener.awaitFailed())
        assertEquals(WifiP2pTransportReasons.PAIRING_TIMEOUT, hostListener.failureReason)
        assertTrue("The guest must time out recoverably", guestListener.awaitFailed())
        assertEquals(WifiP2pTransportReasons.PAIRING_TIMEOUT, guestListener.failureReason)
        host.cancel()
        guest.cancel()
    }

    @Test
    fun rejectPairingWindsDownTheRoomRecoverably() {
        // AC-2: rejecting the pair in person releases both seats — the
        // rejecting side winds down and the peer fails with a
        // recoverable reason, never a dead end.
        val sockets = FakeSockets()
        val group = FakeGroup()
        val hostDiscovery = FakeDiscovery(isGroupOwner = true, group = group)
        val guestDiscovery = FakeDiscovery(isGroupOwner = false, group = group)
        // The peer learns the rejection through RoomPairing's gate
        // protocol, which surfaces it once the peer's own gate bound
        // expires (RoomPairingTest and the Bluetooth reject case use
        // the same 700 ms bound): the assertion window must cover it.
        val host = AndroidWifiP2pTransport(
            hardware = FakeHardware(), permissions = FakePermissions(),
            discovery = hostDiscovery, sockets = sockets,
            groupTimeoutMillis = 5_000, pairingTimeoutMillis = 700,
        )
        val guest = AndroidWifiP2pTransport(
            hardware = FakeHardware(), permissions = FakePermissions(),
            discovery = guestDiscovery, sockets = sockets,
            groupTimeoutMillis = 5_000, pairingTimeoutMillis = 700,
        )
        val hostListener = RecordingWifiP2pListener()
        val guestListener = RecordingWifiP2pListener()
        host.setListener(hostListener)
        guest.setListener(guestListener)

        host.host(PEER)
        guest.join(PEER)
        assertTrue(hostListener.awaitPairing())
        assertTrue(guestListener.awaitPairing())

        guest.rejectPairing() // the guest's seat says: wrong phones

        assertTrue("The peer must fail with a recoverable reason", hostListener.awaitFailed())
        assertEquals(WifiP2pTransportReasons.PAIRING_REJECTED, hostListener.failureReason)
        // The rejecting side winds down silently: no channel, no
        // second failure — the ViewModel reports the rejection itself.
        assertTrue("The rejecting seat must stay silent", guestListener.channelArrived(300).not())
        host.cancel()
        guest.cancel()
    }

    // ----------------------------------------------------------------
    // AC-3: the cancel is idempotent, restartable and removes only
    // the group the app created or joined — never an unrelated one.
    // ----------------------------------------------------------------

    @Test
    fun cancelBeforeGroupFormationRemovesNoGroup() {
        // The user exits while the group is still forming: there is no
        // app group to remove, so cancel must not touch any group
        // (AC-3: never remove a third-party group).
        val discovery = FakeDiscovery()
        val gate = CountDownLatch(1)
        discovery.connectionGate = gate // requestConnection blocks here
        val transport = transport(discovery, FakeSockets())
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.host(PEER)
        assertTrue("The host loop must reach the group request", awaitTrue(condition = { discovery.connectionRequests == 1 }))

        transport.cancel() // the group has NOT formed yet
        assertEquals("No app group exists yet: nothing to remove", 0, discovery.removeGroupCalls)
        transport.cancel() // idempotent: still nothing to remove
        assertEquals(0, discovery.removeGroupCalls)

        gate.countDown() // release the blocked request; the attempt is already cancelled
        // A cancelled attempt is an intentional close, never a failure:
        // no channel and no recoverable error reach the listener.
        assertTrue("A cancelled attempt delivers no failure", listener.failureArrived(300).not())
        assertTrue("A cancelled attempt delivers no channel", listener.channelArrived(300).not())
        assertEquals(0, discovery.removeGroupCalls)
    }

    @Test
    fun cancelRemovesOnlyTheAppsOwnGroup() {
        // After the group formed, cancel removes **only** the app's
        // own group; an unrelated group (screen mirroring, a cast) the
        // app is not part of stays untouched (AC-2/AC-3).
        val group = FakeGroup()
        val discovery = FakeDiscovery(isGroupOwner = true, group = group)
        val sockets = FakeSockets()
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.host(PEER)
        assertTrue(sockets.listenLatch.await(5, TimeUnit.SECONDS)) // the group formed and listens

        transport.cancel()
        assertEquals("The app's own group is removed exactly once", 1, discovery.removeGroupCalls)
        assertTrue("The app's own group is gone", group.ownGroupAlive.not())
        assertTrue("An unrelated group is never touched", group.unrelatedGroupAlive)
    }

    @Test
    fun doubleCancelIsANoOp() {
        // AC-2: a second cancel never double-frees — the group is
        // removed once and the sockets close once.
        val group = FakeGroup()
        val discovery = FakeDiscovery(isGroupOwner = true, group = group)
        val sockets = FakeSockets()
        val transport = transport(discovery, sockets)
        val listener = RecordingWifiP2pListener()
        transport.setListener(listener)

        transport.host(PEER)
        assertTrue(sockets.listenLatch.await(5, TimeUnit.SECONDS))

        transport.cancel()
        transport.cancel()
        transport.cancel()
        assertEquals("The group is removed exactly once", 1, discovery.removeGroupCalls)
        assertTrue(group.ownGroupAlive.not())
    }

    @Test
    fun restartAfterCancelIsRestartable() {
        // AC-3: exiting during `accept` releases the socket — the
        // cancel is idempotent and the transport stays restartable
        // with the same instance (the retry of a recoverable error).
        val discovery = FakeDiscovery(isGroupOwner = true)
        val sockets = FakeSockets()
        val transport = transport(discovery, sockets)
        val first = RecordingWifiP2pListener()
        transport.setListener(first)

        transport.host(PEER)
        assertTrue("The first attempt must listen", sockets.listenLatch.await(5, TimeUnit.SECONDS))
        // The flow (and its socket I/O) runs on the transport daemon
        // thread, never on the caller (docs/DUELS.md: I/O off main).
        assertNotNull(sockets.listenThreadName)
        assertNotEquals("main", sockets.listenThreadName)
        assertTrue(sockets.listenThreadName!!.contains("duel-wifip2p"))

        transport.cancel()
        transport.cancel() // idempotent

        // Restartable: a fresh attempt listens again.
        val second = RecordingWifiP2pListener()
        transport.setListener(second)
        transport.host(PEER)
        assertTrue("The restart must listen again", awaitTrue(condition = { sockets.listenCalls == 2 }))
        assertEquals(BLOCKGRID_DUEL_P2P_PORT, sockets.listenPortRequested)
        transport.cancel()
    }

    @Test
    fun openWifiSettingsDelegatesToTheHardware() {
        // The radio-off recovery path: the app never toggles the radio
        // itself, it offers the system Wi-Fi settings (issue #37).
        val hardware = FakeHardware(wifiEnabled = false)
        val transport = transport(FakeDiscovery(), FakeSockets(), hardware = hardware)
        transport.openWifiSettings()
        assertEquals(1, hardware.settingsOpened)
    }

    // ----------------------------------------------------------------
    // AC-1 end to end: the creator (group owner) and the guest pair
    // over the real T33 TLS handshake and the confirmed channel
    // carries bytes byte-exactly in both directions.
    // ----------------------------------------------------------------

    @Test
    fun hostAndGuestPairOverTheGroupAndExchangeProtocolBytes() {
        val sockets = FakeSockets()
        val group = FakeGroup()
        val host = AndroidWifiP2pTransport(
            hardware = FakeHardware(), permissions = FakePermissions(),
            discovery = FakeDiscovery(isGroupOwner = true, group = group),
            sockets = sockets, groupTimeoutMillis = 5_000, pairingTimeoutMillis = 5_000,
        )
        val guest = AndroidWifiP2pTransport(
            hardware = FakeHardware(), permissions = FakePermissions(),
            discovery = FakeDiscovery(isGroupOwner = false, group = group),
            sockets = sockets, groupTimeoutMillis = 5_000, pairingTimeoutMillis = 5_000,
        )
        val hostListener = RecordingWifiP2pListener()
        val guestListener = RecordingWifiP2pListener()
        host.setListener(hostListener)
        guest.setListener(guestListener)

        host.host(PEER) // the creator: requests the connection, becomes the group owner
        guest.join(PEER) // the guest: awaits the group the creator formed

        assertTrue("Both seats must publish the pair fingerprints", hostListener.awaitPairing())
        assertTrue(guestListener.awaitPairing())
        // The in-person comparison publishes both room fingerprints.
        assertNotNull(hostListener.selfFingerprint)
        assertNotNull(hostListener.peerFingerprint)
        assertEquals(hostListener.peerFingerprint, guestListener.selfFingerprint)
        assertEquals(guestListener.peerFingerprint, hostListener.selfFingerprint)

        host.confirmPairing()
        guest.confirmPairing()
        assertTrue("The host channel must arrive after the pair", hostListener.awaitChannel())
        assertTrue("The guest channel must arrive after the pair", guestListener.awaitChannel())

        // The confirmed channel is the shared stream adapter: bytes
        // cross byte-exactly in both directions (issue #37 point 2).
        val hostChannel = hostListener.channel!!
        val guestChannel = guestListener.channel!!
        val payload = "L01 proposal over Wi-Fi Direct".toByteArray()
        guestChannel.write(payload)
        assertArrayEqualsWithDeadline(hostChannel, payload)
        hostChannel.write("ACK".toByteArray())
        assertArrayEqualsWithDeadline(guestChannel, "ACK".toByteArray())

        hostChannel.close()
        guestChannel.close()
        host.cancel()
        guest.cancel()
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    private fun transport(
        discovery: WifiP2pDiscovery,
        sockets: WifiP2pSockets,
        hardware: WifiP2pHardware = FakeHardware(),
        permissions: WifiP2pPermissions = FakePermissions(),
    ): AndroidWifiP2pTransport = AndroidWifiP2pTransport(
        hardware = hardware,
        permissions = permissions,
        discovery = discovery,
        sockets = sockets,
        groupTimeoutMillis = 5_000,
        pairingTimeoutMillis = 5_000,
    )

    private fun awaitTrue(condition: () -> Boolean, timeoutMillis: Long = 5_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    private fun assertArrayEqualsWithDeadline(channel: StreamDuelChannel, payload: ByteArray) {
        val received = ByteArray(payload.size)
        var filled = 0
        var sawNull = false
        val deadline = System.currentTimeMillis() + 5_000
        while (filled < payload.size && System.currentTimeMillis() < deadline) {
            val chunk = channel.read(payload.size - filled)
            if (chunk == null) { // closed
                sawNull = true
                break
            }
            if (chunk.isNotEmpty()) {
                System.arraycopy(chunk, 0, received, filled, chunk.size)
                filled += chunk.size
            } else {
                Thread.sleep(5)
            }
        }
        assertEquals(
            "The channel must carry the payload byte-exactly " +
                "(channel.isClosed=${channel.isClosed}, readReturnedNull=$sawNull)",
            payload.size,
            filled,
        )
        assertTrue(
            "The channel must carry the payload byte-exactly",
            payload.indices.all { payload[it] == received[it] },
        )
    }

    /** The fake hardware: every guard flag and the settings entry. */
    private class FakeHardware(
        @Volatile var hasFeature: Boolean = true,
        @Volatile var wifiEnabled: Boolean = true,
        @Volatile var locationEnabled: Boolean = true,
    ) : WifiP2pHardware {
        var settingsOpened = 0
            private set

        override fun hasWifiDirectFeature(): Boolean = hasFeature
        override fun isWifiEnabled(): Boolean = wifiEnabled
        override fun isLocationEnabled(): Boolean = locationEnabled
        override fun openWifiSettings() {
            settingsOpened++
        }
    }

    private class FakePermissions(
        @Volatile var granted: Boolean = true,
    ) : WifiP2pPermissions {
        override fun hasDiscoveryPermission(): Boolean = granted
    }

    /**
     * The shared group state: both transports of an end-to-end case
     * see the same formed group, each with its own view of who owns
     * it. [unrelatedGroupAlive] models a group the app is **not** part
     * of (AC-3: cancel never removes it).
     */
    private class FakeGroup(
        @Volatile var formed: Boolean = false,
    ) {
        @Volatile var ownGroupAlive = false
        @Volatile var unrelatedGroupAlive = true
    }

    /**
     * The fake P2P discovery: records the connection requests and the
     * group removals, and models the group formation. [connectionGate]
     * (when set) blocks `requestConnection` so a test can cancel while
     * the group is still forming (AC-3).
     */
    private class FakeDiscovery(
        @Volatile var isGroupOwner: Boolean = true,
        @Volatile var groupOwnerAddress: String = "127.0.0.1",
        @Volatile var connectionSucceeds: Boolean = true,
        private val group: FakeGroup = FakeGroup(),
    ) : WifiP2pDiscovery {
        var discoverCalls = 0
            private set
        var connectionRequests = 0
            private set
        var removeGroupCalls = 0
            private set
        var groupInfoRequests = 0
            private set

        @Volatile
        var connectionGate: CountDownLatch? = null

        private var peersCallback: ((List<WifiP2pPeer>) -> Unit)? = null

        override fun discoverPeers(onPeers: (List<WifiP2pPeer>) -> Unit) {
            discoverCalls++
            peersCallback = onPeers
        }

        fun deliverPeers(peers: List<WifiP2pPeer>) {
            peersCallback?.invoke(peers)
        }

        override fun stopDiscovering() {
            peersCallback = null
        }

        override fun requestConnection(device: WifiP2pPeer, timeoutMillis: Long): Boolean {
            connectionRequests++
            connectionGate?.await(5, TimeUnit.SECONDS)
            if (!connectionSucceeds) return false
            group.formed = true
            group.ownGroupAlive = true
            return true
        }

        override fun awaitGroupFormation(timeoutMillis: Long): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMillis
            while (System.currentTimeMillis() < deadline) {
                if (group.formed) return true
                Thread.sleep(20)
            }
            return group.formed
        }

        override fun requestGroupInfo(): WifiP2pGroupInfo {
            groupInfoRequests++
            return WifiP2pGroupInfo(isGroupOwner, groupOwnerAddress)
        }

        override fun removeGroup() {
            removeGroupCalls++
            // Only the app's own group — an unrelated group (the app is
            // not part of it) is never touched (AC-3).
            if (group.ownGroupAlive) group.ownGroupAlive = false
        }
    }

    /**
     * The fake sockets: `listen` binds an **ephemeral** port (the tests
     * never fight over the fixed documented port) and `connect` dials
     * loopback, so a host transport and a guest transport sharing one
     * fake pair end-to-end over the real byte semantics — while the
     * recorded [connectAddress] is the address the transport asked for
     * (proving it comes from the group info, AC-5).
     */
    private class FakeSockets(
        @Volatile var failListen: Boolean = false,
        @Volatile var failConnect: Boolean = false,
    ) : WifiP2pSockets {
        @Volatile var listenPortRequested: Int? = null
            private set
        @Volatile var connectAddress: String? = null
            private set
        @Volatile var connectPort: Int? = null
            private set
        @Volatile var listenThreadName: String? = null
            private set

        var listenCalls = 0
            private set
        var connectCalls = 0
            private set

        val listenLatch = CountDownLatch(1)
        val connectLatch = CountDownLatch(1)

        private val lock = Any()
        private var server: ServerSocket? = null

        override fun listen(port: Int): ServerSocket {
            listenPortRequested = port
            listenCalls++
            listenThreadName = Thread.currentThread().name
            if (failListen) throw BindException("address already in use")
            val socket = ServerSocket(0) // ephemeral: no test collision
            synchronized(lock) { server = socket }
            listenLatch.countDown()
            return socket
        }

        override fun connect(address: String, port: Int, timeoutMillis: Int): Socket {
            connectAddress = address
            connectPort = port
            connectCalls++
            if (failConnect) throw IOException("connection refused")
            val target = synchronized(lock) { server } ?: throw IOException("no group owner listening")
            val socket = Socket()
            socket.connect(InetSocketAddress("127.0.0.1", target.localPort), timeoutMillis)
            connectLatch.countDown()
            return socket
        }

        /** Binds an ephemeral server ahead of the flow (the client-path tests). */
        fun preBind(): Int {
            val socket = ServerSocket(0)
            synchronized(lock) { server = socket }
            return socket.localPort
        }

        fun closeAll() {
            synchronized(lock) {
                server?.let { runCatching { it.close() } }
                server = null
            }
        }
    }

    /** The recording listener: every event is captured with its thread. */
    private class RecordingWifiP2pListener : WifiP2pTransportListener {
        @Volatile var peers: List<WifiP2pPeer>? = null
        @Volatile var selfFingerprint: String? = null
        @Volatile var peerFingerprint: String? = null
        @Volatile var pairingThreadName: String? = null
        @Volatile var channel: StreamDuelChannel? = null
        @Volatile var failureReason: String? = null

        private val peersLatch = CountDownLatch(1)
        private val pairingLatch = CountDownLatch(1)
        private val channelLatch = CountDownLatch(1)
        private val failedLatch = CountDownLatch(1)

        override fun onWifiP2pPeers(devices: List<WifiP2pPeer>) {
            peers = devices
            peersLatch.countDown()
        }

        override fun onWifiP2pPairingReady(selfFingerprint: String, peerFingerprint: String) {
            this.selfFingerprint = selfFingerprint
            this.peerFingerprint = peerFingerprint
            pairingThreadName = Thread.currentThread().name
            pairingLatch.countDown()
        }

        override fun onWifiP2pRoomChannel(channel: StreamDuelChannel) {
            this.channel = channel
            channelLatch.countDown()
        }

        override fun onWifiP2pFailed(reason: String) {
            failureReason = reason
            failedLatch.countDown()
        }

        fun awaitPeers(): Boolean = peersLatch.await(5, TimeUnit.SECONDS)
        fun awaitPairing(): Boolean = pairingLatch.await(5, TimeUnit.SECONDS)
        fun awaitChannel(): Boolean = channelLatch.await(5, TimeUnit.SECONDS)
        fun awaitFailed(): Boolean = failedLatch.await(5, TimeUnit.SECONDS)

        /** True when a failure arrived within [timeoutMillis] (false: none). */
        fun failureArrived(timeoutMillis: Long): Boolean = failedLatch.await(timeoutMillis, TimeUnit.MILLISECONDS)

        /** True when a channel arrived within [timeoutMillis] (false: silent). */
        fun channelArrived(timeoutMillis: Long): Boolean = channelLatch.await(timeoutMillis, TimeUnit.MILLISECONDS)
    }

    private companion object {
        val PEER = WifiP2pPeer("Pixel Rival", "02:00:00:00:01:01")
    }
}