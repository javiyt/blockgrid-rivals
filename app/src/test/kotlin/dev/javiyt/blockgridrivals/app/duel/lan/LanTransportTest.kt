package dev.javiyt.blockgridrivals.app.duel.lan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The production [AndroidLanTransport] driven on real localhost
 * sockets with the [NsdService]/[LocalNetworkProbe]/[NetworkWatcher]
 * seams faked: host + join over the manual path (AC-3), the verified
 * TLS pairing, one rival per room, the recoverable errors of AC-2
 * (unavailable host, no local network, rejection, network loss) and
 * the AC-3 invariant — after closing, the room stops being announced
 * and the listener stops accepting.
 */
class LanTransportTest {

    @Test
    fun hostAnnouncesAndManualJoinPairsOverTls() {
        // AC-3 (manual path) + AC-1 minus the physical devices: the
        // two sides reach a TLS channel and exchange protocol bytes.
        val nsdHost = FakeNsdService()
        val hostTransport = AndroidLanTransport(nsdHost, AlwaysLocalNetwork, FakeNetworkWatcher())
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()

        assertTrue("The host must announce", hostListener.awaitHosting())
        assertFalse(hostListener.discoveryBlocked.get())
        assertNotNull(hostListener.manualAddress.get())
        assertEquals(64, hostListener.selfFingerprint.get()!!.length)

        val port = nsdHost.firstPort()
        assertTrue("The dynamic port must be announced", port > 0)
        assertTrue(
            "The manual address must carry the dynamic port",
            hostListener.manualAddress.get()!!.endsWith(":$port"),
        )

        // The joiner types the manual address (the AC-3 path).
        val joinTransport = AndroidLanTransport(FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher())
        val joinListener = RecordingLanTransportListener()
        joinTransport.setListener(joinListener)
        joinTransport.joinManual(ManualAddress("127.0.0.1", port))

        assertTrue("Both sides must reach the pairing verification", hostListener.awaitPairingReady())
        assertTrue(joinListener.awaitPairingReady())
        // In-person comparison: each side sees the peer's fingerprint.
        assertEquals(hostListener.selfFingerprint.get(), joinListener.peerFingerprint.get())
        assertEquals(joinListener.selfFingerprint.get(), hostListener.peerFingerprint.get())

        hostTransport.confirmPairing()
        joinTransport.confirmPairing()

        assertTrue("The host must receive the TLS channel", hostListener.awaitChannel())
        assertTrue("The joiner must receive the TLS channel", joinListener.awaitChannel())

        val payload = "L01 proposal over the LAN".toByteArray()
        hostListener.channelRef.get()!!.write(payload)
        assertArrayEquals(payload, awaitRead(joinListener.channelRef.get()!!))
        val reply = "confirm over the LAN".toByteArray()
        joinListener.channelRef.get()!!.write(reply)
        assertArrayEquals(reply, awaitRead(hostListener.channelRef.get()!!))

        hostTransport.cancel()
        joinTransport.cancel()
    }

    @Test
    fun discoveryBlockedStillHostsAndManualJoinWorks() {
        // AC-3: NSD blocked (conflicts exhausted) but local connectivity
        // available — the room keeps listening with discoveryBlocked and
        // the manual path connects through the address the host shows.
        val nsdHost = FakeNsdService().apply { alwaysFail = true }
        val hostTransport = AndroidLanTransport(nsdHost, AlwaysLocalNetwork, FakeNetworkWatcher())
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()

        assertTrue("The host must report the blocked discovery", hostListener.awaitHosting())
        assertTrue(
            "Blocked discovery must be explained to the UI",
            hostListener.discoveryBlocked.get(),
        )
        assertEquals(
            "No registration may survive the conflicts",
            -1,
            nsdHost.firstPort(),
        )

        // The manual path: the address the host publishes carries the
        // bound port; joining it works even with NSD blocked.
        val manual = ManualAddress.parse(hostListener.manualAddress.get()!!)
        assertNotNull("The hosted address must be a manual ip:port", manual)
        val joinTransport = AndroidLanTransport(FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher())
        val joinListener = RecordingLanTransportListener()
        joinTransport.setListener(joinListener)
        joinTransport.joinManual(manual!!)
        assertTrue(joinListener.awaitPairingReady())
        joinTransport.confirmPairing()
        hostTransport.confirmPairing()
        assertTrue(hostListener.awaitChannel())
        assertTrue(joinListener.awaitChannel())
        hostTransport.cancel()
        joinTransport.cancel()
    }

    @Test
    fun manualJoinReadsTheAnnouncedPort() {
        // The joiner does not need NSD at all: the host announces the
        // port, the test reads it from the fake and joins manually.
        val nsdHost = FakeNsdService()
        val hostTransport = AndroidLanTransport(nsdHost, AlwaysLocalNetwork, FakeNetworkWatcher())
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()
        assertTrue(hostListener.awaitHosting())
        val port = nsdHost.firstPort()

        val joinTransport = AndroidLanTransport(FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher())
        val joinListener = RecordingLanTransportListener()
        joinTransport.setListener(joinListener)
        joinTransport.joinManual(ManualAddress("127.0.0.1", port))
        assertTrue(joinListener.awaitPairingReady())
        joinTransport.confirmPairing()
        hostTransport.confirmPairing()
        assertTrue(hostListener.awaitChannel())
        assertTrue(joinListener.awaitChannel())
        hostTransport.cancel()
        joinTransport.cancel()
    }

    @Test
    fun unavailableHostIsRecoverableAndTheTransportIsRestartable() {
        // AC-2: an unavailable host is a recoverable error — and the
        // retry path works: the same transport hosts afterwards.
        val dead = ServerSocket(0)
        val deadPort = dead.localPort
        dead.close() // nothing listens anymore

        val transport = AndroidLanTransport(FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher())
        val listener = RecordingLanTransportListener()
        transport.setListener(listener)
        transport.joinManual(ManualAddress("127.0.0.1", deadPort))
        assertTrue("The failure must be reported", listener.awaitConnectionFailed())
        assertEquals("host-unavailable", listener.connectionFailedReason.get())

        // The recoverable retry: host() on the same instance.
        val hostListener = RecordingLanTransportListener()
        transport.setListener(hostListener)
        transport.host()
        assertTrue("The transport must be restartable after a failure", hostListener.awaitHosting())
        transport.cancel()
    }

    @Test
    fun noLocalNetworkIsRecoverableForHostAndJoin() {
        // AC-2: denying local access never blocks the app — both paths
        // report the recoverable reason.
        val probe = object : LocalNetworkProbe {
            override fun isLocalNetworkAvailable(): Boolean = false
        }
        val hostTransport = AndroidLanTransport(FakeNsdService(), probe, FakeNetworkWatcher())
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()
        assertTrue(hostListener.awaitHostingFailed())
        assertEquals("no-local-network", hostListener.hostingFailedReason.get())

        val joinTransport = AndroidLanTransport(FakeNsdService(), probe, FakeNetworkWatcher())
        val joinListener = RecordingLanTransportListener()
        joinTransport.setListener(joinListener)
        joinTransport.joinManual(ManualAddress("10.0.0.1", 9000))
        assertTrue(joinListener.awaitConnectionFailed())
        assertEquals("no-local-network", joinListener.connectionFailedReason.get())
    }

    @Test
    fun cancelStopsTheAnnouncementAndTheListener() {
        // AC-3: after closing, the room stops being announced and the
        // listener stops accepting (a late joiner gets host-unavailable).
        val nsdHost = FakeNsdService()
        val watcher = FakeNetworkWatcher()
        val hostTransport = AndroidLanTransport(nsdHost, AlwaysLocalNetwork, watcher)
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()
        assertTrue(hostListener.awaitHosting())
        val port = nsdHost.firstPort()
        assertTrue(nsdHost.unregistered.isEmpty()) // still announced while open

        hostTransport.cancel()

        assertTrue("Closing must unregister the room (AC-3)", nsdHost.unregistered.contains(nsdHost.firstName()))
        assertTrue("Closing must shut the service down", nsdHost.shutdownCount >= 1)
        assertFalse("Closing must stop the watcher", watcher.watching)

        // The listener is closed: a late joiner cannot connect.
        val joinTransport = AndroidLanTransport(FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher())
        val joinListener = RecordingLanTransportListener()
        joinTransport.setListener(joinListener)
        joinTransport.joinManual(ManualAddress("127.0.0.1", port))
        assertTrue(joinListener.awaitConnectionFailed())
        assertEquals("host-unavailable", joinListener.connectionFailedReason.get())
        joinTransport.cancel()
    }

    @Test
    fun oneRivalPerRoomRefusesTheSecond() {
        // docs/tasks/T33.md point 3: one rival per room — the listener
        // closes with the first rival, so the second gets a recoverable
        // host-unavailable, never a seat theft.
        val nsdHost = FakeNsdService()
        val hostTransport = AndroidLanTransport(nsdHost, AlwaysLocalNetwork, FakeNetworkWatcher())
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()
        assertTrue(hostListener.awaitHosting())
        val port = nsdHost.firstPort()

        val first = AndroidLanTransport(FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher())
        val firstListener = RecordingLanTransportListener()
        first.setListener(firstListener)
        first.joinManual(ManualAddress("127.0.0.1", port))
        assertTrue(firstListener.awaitPairingReady())
        first.confirmPairing()
        hostTransport.confirmPairing()
        assertTrue(firstListener.awaitChannel())
        assertTrue(hostListener.awaitChannel())

        val second = AndroidLanTransport(FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher())
        val secondListener = RecordingLanTransportListener()
        second.setListener(secondListener)
        second.joinManual(ManualAddress("127.0.0.1", port))
        assertTrue(secondListener.awaitConnectionFailed())
        assertEquals("host-unavailable", secondListener.connectionFailedReason.get())

        hostTransport.cancel()
        first.cancel()
        second.cancel()
    }

    @Test
    fun networkLostCancelsTheRoomAndStopsTheAnnouncement() {
        // docs/tasks/T33.md point 3: the network change closes the
        // listeners, the NSD registration and the I/O jobs, and the
        // room reports the recoverable network-lost error.
        val nsdHost = FakeNsdService()
        val watcher = FakeNetworkWatcher()
        val hostTransport = AndroidLanTransport(nsdHost, AlwaysLocalNetwork, watcher)
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()
        assertTrue(hostListener.awaitHosting())

        watcher.fireLost()

        assertTrue("The room must report the network loss", hostListener.awaitConnectionLost())
        assertEquals("network-lost", hostListener.connectionLostReason.get())
        assertTrue("The announcement must stop with the network", nsdHost.unregistered.contains(nsdHost.firstName()))
        assertFalse(watcher.watching)
        hostTransport.cancel() // idempotent
    }

    @Test
    fun rejectingThePairingWindsTheRoomDownRecoverably() {
        // AC-2: the rejection releases the handshake gate and closes
        // everything — the host side reports a recoverable failure,
        // never a hang.
        val nsdHost = FakeNsdService()
        // Short pairing bound: the host seat waits out its gate and
        // then reads the joiner's rejection byte — the test stays fast
        // and the production default (10s) is untouched.
        val hostTransport = AndroidLanTransport(
            nsdHost, AlwaysLocalNetwork, FakeNetworkWatcher(), pairingTimeoutMillis = 700,
        )
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()
        assertTrue(hostListener.awaitHosting())
        val port = nsdHost.firstPort()

        val joinTransport = AndroidLanTransport(
            FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher(), pairingTimeoutMillis = 700,
        )
        val joinListener = RecordingLanTransportListener()
        joinTransport.setListener(joinListener)
        joinTransport.joinManual(ManualAddress("127.0.0.1", port))
        // Actionable failure (issue #103): the await runs first and the
        // message is built afterwards — Kotlin evaluates assertTrue
        // arguments left to right, so a message expression would read
        // the reasons before the wait that is about to fail. When the
        // key-generation race of issue #103 bites, both seats report a
        // failure (host «pairing-timeout»; joiner «pairing-rejected»
        // or «pairing-failed» depending on how the host's close lands)
        // instead of a bare AssertionError.
        val joinPairingReady = joinListener.awaitPairingReady()
        assertTrue(
            "the joiner never published the pairing ready " +
                "(joiner failure=${joinListener.connectionFailedReason.get()}, " +
                "host failure=${hostListener.connectionFailedReason.get()})",
            joinPairingReady,
        )
        val hostPairingReady = hostListener.awaitPairingReady()
        assertTrue(
            "the host never published the pairing ready " +
                "(host failure=${hostListener.connectionFailedReason.get()}, " +
                "joiner failure=${joinListener.connectionFailedReason.get()})",
            hostPairingReady,
        )

        joinTransport.rejectPairing() // the joiner seat rejects in person

        // The rejecting side winds down at once; the peer side is
        // released by the closed socket and its bounded gate wait —
        // either way the host reports a recoverable pairing failure,
        // never a hang (AC-2).
        assertTrue(
            "The host side must fail recoverably after the rejection",
            hostListener.awaitConnectionFailed(),
        )
        val reason = hostListener.connectionFailedReason.get()
        assertTrue(
            "The host failure must be a recoverable pairing reason, got $reason",
            reason == RoomPairing.REASON_PAIRING_REJECTED || reason == RoomPairing.REASON_PAIRING_TIMEOUT,
        )
        hostTransport.cancel()
        joinTransport.cancel()
    }

    @Test
    fun slowJoinerCertificateGenerationStaysOutsideTheHostPairingWindow() {
        // Regression for issue #103 (the CI flake of
        // rejectingThePairingWindsTheRoomDownRecoverably): the joiner
        // used to generate its RSA-2048 room certificate AFTER the TCP
        // connect — inside the host's bounded pairing window, because
        // RoomPairing sets soTimeout = pairingTimeoutMillis before the
        // certificate exchange. A load-dependent key generation slower
        // than the window made the host fail with «pairing-timeout»
        // while both phones were healthy, and the joiner died at the
        // phase byte (peer closed) before publishing the pairing ready.
        // The fix generates the certificate before the connect, so the
        // window only holds event-driven steps. The slow factory below
        // (a delay far longer than the window) makes the old race
        // deterministic: with the old ordering the host times out
        // mid-generation and this test fails; with the fix the
        // generation precedes the connect and the pairing completes
        // inside the same 700 ms bound the flake used to blow.
        val joinerCertificate = RoomCertificate.generate()
        val nsdHost = FakeNsdService()
        val hostTransport = AndroidLanTransport(
            nsdHost, AlwaysLocalNetwork, FakeNetworkWatcher(), pairingTimeoutMillis = 700,
        )
        val hostListener = RecordingLanTransportListener()
        hostTransport.setListener(hostListener)
        hostTransport.host()
        assertTrue(hostListener.awaitHosting())
        val port = nsdHost.firstPort()

        val joinTransport = AndroidLanTransport(
            FakeNsdService(), AlwaysLocalNetwork, FakeNetworkWatcher(),
            pairingTimeoutMillis = 700,
            certificateFactory = {
                // Stands in for a load-dependent RSA-2048 key
                // generation: far slower than the 700 ms window.
                Thread.sleep(1_500)
                joinerCertificate
            },
        )
        val joinListener = RecordingLanTransportListener()
        joinTransport.setListener(joinListener)
        joinTransport.joinManual(ManualAddress("127.0.0.1", port))

        val joinPairingReady = joinListener.awaitPairingReady()
        assertTrue(
            "the joiner must reach the pairing ready despite the slow key generation " +
                "(joiner failure=${joinListener.connectionFailedReason.get()})",
            joinPairingReady,
        )
        val hostPairingReady = hostListener.awaitPairingReady()
        assertTrue(
            "the host must reach the pairing ready despite the slow key generation " +
                "(host failure=${hostListener.connectionFailedReason.get()})",
            hostPairingReady,
        )
        joinTransport.confirmPairing()
        hostTransport.confirmPairing()
        assertTrue("the joiner must receive the TLS channel", joinListener.awaitChannel())
        assertTrue("the host must receive the TLS channel", hostListener.awaitChannel())
        hostTransport.cancel()
        joinTransport.cancel()
    }

    // ----------------------------------------------------------------

    private object AlwaysLocalNetwork : LocalNetworkProbe {
        override fun isLocalNetworkAvailable(): Boolean = true
    }

    /** The watcher fake: records watch/unwatch and fires the loss. */
    private class FakeNetworkWatcher : NetworkWatcher {
        @Volatile
        var watching: Boolean = false
            private set

        @Volatile
        private var onLost: (() -> Unit)? = null

        override fun watch(onLocalNetworkLost: () -> Unit) {
            watching = true
            onLost = onLocalNetworkLost
        }

        override fun unwatch() {
            watching = false
            onLost = null
        }

        fun fireLost() {
            onLost?.invoke()
        }
    }

    /** The listener fake: latches and references per transport event. */
    private class RecordingLanTransportListener : LanTransportListener {
        val hosting = CountDownLatch(1)
        val manualAddress = AtomicReference<String?>()
        val selfFingerprint = AtomicReference<String?>()
        val discoveryBlocked = java.util.concurrent.atomic.AtomicBoolean(false)

        val hostingFailed = CountDownLatch(1)
        val hostingFailedReason = AtomicReference<String?>()

        val discovering = CountDownLatch(1)
        val discoveryBlockedEvent = CountDownLatch(1)

        val pairingReady = CountDownLatch(1)
        val peerFingerprint = AtomicReference<String?>()

        val channel = CountDownLatch(1)
        val channelRef = AtomicReference<LanDuelChannel?>()

        val connectionFailed = CountDownLatch(1)
        val connectionFailedReason = AtomicReference<String?>()

        val connectionLost = CountDownLatch(1)
        val connectionLostReason = AtomicReference<String?>()

        override fun onHosting(manualAddress: String, selfFingerprint: String, discoveryBlocked: Boolean) {
            this.manualAddress.set(manualAddress)
            this.selfFingerprint.set(selfFingerprint)
            this.discoveryBlocked.set(discoveryBlocked)
            hosting.countDown()
        }

        override fun onHostingFailed(reason: String) {
            hostingFailedReason.set(reason)
            hostingFailed.countDown()
        }

        override fun onDiscovering() {
            discovering.countDown()
        }

        override fun onDiscoveryBlocked() {
            discoveryBlockedEvent.countDown()
        }

        override fun onPairingReady(selfFingerprint: String, peerFingerprint: String) {
            this.selfFingerprint.set(selfFingerprint)
            this.peerFingerprint.set(peerFingerprint)
            pairingReady.countDown()
        }

        override fun onRoomChannel(channel: LanDuelChannel) {
            channelRef.set(channel)
            this.channel.countDown()
        }

        override fun onConnectionFailed(reason: String) {
            connectionFailedReason.set(reason)
            connectionFailed.countDown()
        }

        override fun onConnectionLost(reason: String) {
            connectionLostReason.set(reason)
            connectionLost.countDown()
        }

        fun awaitHosting(): Boolean = hosting.await(15, TimeUnit.SECONDS)
        fun awaitHostingFailed(): Boolean = hostingFailed.await(15, TimeUnit.SECONDS)
        fun awaitPairingReady(): Boolean = pairingReady.await(15, TimeUnit.SECONDS)
        fun awaitChannel(): Boolean = channel.await(15, TimeUnit.SECONDS)
        fun awaitConnectionFailed(): Boolean = connectionFailed.await(15, TimeUnit.SECONDS)
        fun awaitConnectionLost(): Boolean = connectionLost.await(15, TimeUnit.SECONDS)
    }

    private fun awaitRead(channel: LanDuelChannel, maxBytes: Int = 4096): ByteArray {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val data = channel.read(maxBytes)
            if (data != null && data.isNotEmpty()) return data
            Thread.sleep(5)
        }
        fail("no data arrived within the timeout")
        return ByteArray(0)
    }
}