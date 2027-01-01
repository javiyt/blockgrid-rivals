package dev.javiyt.blockgridrivals.app.duel.bluetooth

import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real Bluetooth transport logic of docs/tasks/T36.md (issue
 * #36) driven through its injectable seams — the same pattern as
 * `LanTransportTest`: the production [AndroidBluetoothTransport]
 * runs against fakes, so the JVM suite pins the host/join state
 * machine, the fixed service UUID, the one-rival-per-room bound, the
 * in-person pair gate and every recoverable failure (AC-2) without
 * touching Android.
 *
 * The physical two-phone matrix (docs/DUELS.md) stays **pending** —
 * no emulator pairs two RFCOMM radios — and the instrumented journey
 * documents the manual path; this suite is the strongest JVM evidence
 * for AC-1/AC-2/AC-3.
 */
class BluetoothTransportTest {

    @Test
    fun theServiceUuidIsTheFixedSharedConstant() {
        // Issue #36 point 2: «a fixed service UUID» — server and
        // client always share the single constant, stable across
        // releases (derived from a fixed application string).
        assertEquals(
            UUID.nameUUIDFromBytes("blockgrid-rivals/duel-rfcomm-v1".toByteArray()),
            BLOCKGRID_DUEL_SERVICE_UUID,
        )
        assertEquals("BlockGridDuel", BLOCKGRID_DUEL_SERVICE_NAME)
    }

    @Test
    fun hostAndJoinPairOverTheFixedUuidAndExchangeProtocolBytes() {
        // AC-1 minus the physical phones: the host listens, the joiner
        // picks the paired device, the names cross, both seats confirm
        // the pair and the confirmed channel carries bytes byte-exactly.
        val rfcomm = FakeRfcomm()
        val host = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Pixel Host"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Pixel Join"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 5_000,
        )
        val join = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Pixel Join"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Pixel Host"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 5_000,
        )
        val hostListener = RecordingBluetoothListener()
        val joinListener = RecordingBluetoothListener()
        host.setListener(hostListener)
        join.setListener(joinListener)

        host.host()
        assertTrue("The host must publish the hosting state", hostListener.awaitHosting())
        assertEquals("Pixel Host", hostListener.hostingDeviceName)

        join.join("Pixel Host") // the paired rival
        assertTrue("Both seats must publish the pair names", hostListener.awaitPairing())
        assertEquals("Pixel Host", hostListener.selfName)
        assertEquals("Pixel Join", hostListener.peerName)
        assertTrue(joinListener.awaitPairing())
        assertEquals("Pixel Join", joinListener.selfName)
        assertEquals("Pixel Host", joinListener.peerName)
        // The joiner opened the RFCOMM socket to the paired device.
        assertEquals(listOf("Pixel Host"), rfcomm.openedDeviceNames)

        host.confirmPairing()
        join.confirmPairing()
        assertTrue("The host channel must arrive after the pair", hostListener.awaitChannel())
        assertTrue("The joiner channel must arrive after the pair", joinListener.awaitChannel())

        // The confirmed channel is the shared stream adapter: bytes
        // cross byte-exactly in both directions.
        val hostChannel = hostListener.channel!!
        val joinChannel = joinListener.channel!!
        val payload = "L01 proposal over RFCOMM".toByteArray()
        joinChannel.write(payload)
        assertArrayEqualsWithDeadline(hostChannel, payload)
        hostChannel.write("ACK".toByteArray())
        assertArrayEqualsWithDeadline(joinChannel, "ACK".toByteArray())

        hostChannel.close()
        joinChannel.close()
        host.cancel()
        join.cancel()
    }

    @Test
    fun radioOffIsRecoverableForHostJoinAndPicker() {
        // AC-2: a radio that is off is a recoverable error, never a
        // dead end — and the picker reports it so the UI can offer the
        // system activation (issue #36 point 1).
        val rfcomm = FakeRfcomm()
        val transport = AndroidBluetoothTransport(
            radio = FakeRadio(enabled = false),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Pixel"),
            rfcomm = rfcomm,
        )
        val listener = RecordingBluetoothListener()
        transport.setListener(listener)

        transport.host()
        assertTrue(listener.awaitFailed())
        assertEquals(BluetoothTransportReasons.RADIO_OFF, listener.failureReason)

        transport.join("Pixel")
        assertTrue(listener.awaitFailed())
        assertEquals(BluetoothTransportReasons.RADIO_OFF, listener.failureReason)

        val list = transport.pairedDevices()
        assertTrue(list.devices.isEmpty())
        assertEquals(BluetoothTransportReasons.RADIO_OFF, list.blocked)
    }

    @Test
    fun permissionDeniedIsRecoverableForHostJoinAndPicker() {
        // AC-2: BLUETOOTH_CONNECT denied (API ≥ 31) is recoverable —
        // the picker reports the reason and the UI explains it.
        val transport = AndroidBluetoothTransport(
            radio = FakeRadio(),
            permissions = FakePermissions(granted = false),
            devices = FakeDeviceSource("Pixel"),
            rfcomm = FakeRfcomm(),
        )
        val listener = RecordingBluetoothListener()
        transport.setListener(listener)

        transport.host()
        assertTrue(listener.awaitFailed())
        assertEquals(BluetoothTransportReasons.PERMISSION_DENIED, listener.failureReason)

        val list = transport.pairedDevices()
        assertTrue(list.devices.isEmpty())
        assertEquals(BluetoothTransportReasons.PERMISSION_DENIED, list.blocked)
    }

    @Test
    fun emptyPairedListIsReportedAsEmptyNotBlocked() {
        // Issue #36 point 1: no paired phone is a valid state — the
        // panel explains how to pair from Settings; it is never an
        // error (AC-2) nor a scan (out-of-scope clause).
        val transport = AndroidBluetoothTransport(
            radio = FakeRadio(),
            permissions = FakePermissions(),
            devices = FakeDeviceSource(),
            rfcomm = FakeRfcomm(),
        )
        val list = transport.pairedDevices()
        assertTrue(list.devices.isEmpty())
        assertNull(list.blocked)
    }

    @Test
    fun unknownDeviceIsRecoverable() {
        // The device vanished between the picker and the join (or was
        // never paired): recoverable, never a dead end (AC-2).
        val transport = AndroidBluetoothTransport(
            radio = FakeRadio(),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Pixel"),
            rfcomm = FakeRfcomm(),
        )
        val listener = RecordingBluetoothListener()
        transport.setListener(listener)
        transport.join("Nope")
        assertTrue(listener.awaitFailed())
        assertEquals(BluetoothTransportReasons.DEVICE_NOT_PAIRED, listener.failureReason)
    }

    @Test
    fun acceptRunsOffTheCallerThreadAndCancelDuringAcceptIsRestartable() {
        // AC-3: exiting during `accept` releases the socket — the
        // cancel is idempotent and the transport stays restartable
        // with the same instance.
        val rfcomm = FakeRfcomm()
        val transport = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Pixel"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Pixel"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 5_000,
        )
        val first = RecordingBluetoothListener()
        transport.setListener(first)
        transport.host()
        assertTrue(first.awaitHosting())
        // The listener callbacks arrive on the transport daemon
        // thread, never on the caller (docs/DUELS.md: I/O off main).
        assertNotNull(first.hostingThreadName)
        assertNotEquals("main", first.hostingThreadName)
        assertTrue("The host loop must run off main", first.hostingThreadName!!.contains("duel-bt-host"))

        transport.cancel()
        transport.cancel() // idempotent

        // Restartable: a fresh attempt listens again and pairs.
        val second = RecordingBluetoothListener()
        transport.setListener(second)
        transport.host()
        assertTrue("The restart must publish the hosting state", second.awaitHosting())

        val join = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Rival"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Pixel"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 5_000,
        )
        val joinListener = RecordingBluetoothListener()
        join.setListener(joinListener)
        join.join("Pixel")
        // Actionable failure: when a seat times out waiting for the
        // pairing, the message reports where the fake and both listeners
        // are (server liveness, failures, transport threads), so a CI
        // red is diagnosable instead of a bare AssertionError. The await
        // runs first and the snapshot is built afterwards: Kotlin
        // evaluates assertTrue arguments left to right, so describing the
        // state inside the message expression would capture it BEFORE
        // the wait that is about to fail — i.e. before the race shows
        // (issue #103).
        val hostPairingReady = second.awaitPairing()
        assertTrue(
            "the host never published the pairing ready: ${describePairingState(rfcomm, second, joinListener)}",
            hostPairingReady,
        )
        val joinerPairingReady = joinListener.awaitPairing()
        assertTrue(
            "the joiner never published the pairing ready: ${describePairingState(rfcomm, second, joinListener)}",
            joinerPairingReady,
        )
        transport.confirmPairing()
        join.confirmPairing()
        assertTrue(second.awaitChannel())
        assertTrue(joinListener.awaitChannel())
        transport.cancel()
        join.cancel()
    }

    @Test
    fun oneRivalPerRoomRefusesASecondJoiner() {
        // docs/DUELS.md: one rival per room — the server closes with
        // the first rival, so a late second joiner can never steal the
        // seat; it fails recoverably (AC-2).
        val rfcomm = FakeRfcomm()
        val host = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Host"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Rival"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 5_000,
        )
        val hostListener = RecordingBluetoothListener()
        host.setListener(hostListener)
        host.host()
        assertTrue(hostListener.awaitHosting())

        val first = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Rival"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Host"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 5_000,
        )
        val firstListener = RecordingBluetoothListener()
        first.setListener(firstListener)
        first.join("Host")
        assertTrue(hostListener.awaitPairing())
        assertTrue(firstListener.awaitPairing())
        host.confirmPairing()
        first.confirmPairing()
        assertTrue(hostListener.awaitChannel())
        assertTrue(firstListener.awaitChannel())

        // The second joiner: the service record is gone — the open
        // fails recoverably, the first room keeps its seat.
        val second = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Late"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Host"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 5_000,
        )
        val secondListener = RecordingBluetoothListener()
        second.setListener(secondListener)
        second.join("Host")
        assertTrue("The second joiner must fail recoverably", secondListener.awaitFailed())
        assertEquals(BluetoothTransportReasons.CONNECT_FAILED, secondListener.failureReason)
        assertTrue("The first channel must stay open", !firstListener.channel!!.isClosed)

        host.cancel()
        first.cancel()
        second.cancel()
    }

    @Test
    fun rejectPairingWindsDownTheRoomRecoverably() {
        // AC-2: rejecting the pair in person releases both seats — the
        // rejecting side winds down and the peer fails with a
        // recoverable reason, never a dead end.
        val rfcomm = FakeRfcomm()
        val host = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Host"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Rival"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 700,
        )
        val join = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Rival"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Host"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 700,
        )
        val hostListener = RecordingBluetoothListener()
        val joinListener = RecordingBluetoothListener()
        host.setListener(hostListener)
        join.setListener(joinListener)

        host.host()
        assertTrue(hostListener.awaitHosting())
        join.join("Host")
        assertTrue(hostListener.awaitPairing())
        assertTrue(joinListener.awaitPairing())

        join.rejectPairing() // the rival's seat says: wrong phones

        assertTrue("The peer must fail with a recoverable reason", hostListener.awaitFailed())
        assertEquals(BluetoothTransportReasons.PAIRING_REJECTED, hostListener.failureReason)
        // The rejecting side winds down silently: no channel, no
        // second failure — the ViewModel reports the rejection itself.
        assertTrue("The rejecting seat must stay silent", joinListener.channelArrived(300).not())
        host.cancel()
        join.cancel()
    }

    @Test
    fun pairingTimeoutIsRecoverable() {
        // AC-2: neither seat confirms — both gates are bounded and the
        // room fails recoverably on both sides (never a dead end).
        val rfcomm = FakeRfcomm()
        val host = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Host"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Rival"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 700,
        )
        val join = AndroidBluetoothTransport(
            radio = FakeRadio(name = "Rival"),
            permissions = FakePermissions(),
            devices = FakeDeviceSource("Host"),
            rfcomm = rfcomm,
            pairingTimeoutMillis = 700,
        )
        val hostListener = RecordingBluetoothListener()
        val joinListener = RecordingBluetoothListener()
        host.setListener(hostListener)
        join.setListener(joinListener)

        host.host()
        assertTrue(hostListener.awaitHosting())
        join.join("Host")
        assertTrue(hostListener.awaitPairing())
        assertTrue(joinListener.awaitPairing())

        assertTrue("The host must time out recoverably", hostListener.awaitFailed())
        assertEquals(BluetoothTransportReasons.PAIRING_TIMEOUT, hostListener.failureReason)
        assertTrue("The joiner must time out recoverably", joinListener.awaitFailed())
        assertEquals(BluetoothTransportReasons.PAIRING_TIMEOUT, joinListener.failureReason)
        host.cancel()
        join.cancel()
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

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

    /**
     * The fake radio: the activation request and the settings entry
     * are recorded (issue #36 point 1: the system offers them, the
     * app never toggles the radio itself).
     */
    private class FakeRadio(
        @Volatile var enabled: Boolean = true,
        private val name: String = "Phone",
    ) : BluetoothRadio {
        var enableRequests = 0
            private set
        var settingsOpened = 0
            private set

        override fun isEnabled(): Boolean = enabled
        override fun localName(): String = name
        override fun requestEnable(): Boolean {
            enableRequests++
            return true
        }

        override fun openSettings() {
            settingsOpened++
        }
    }

    private class FakePermissions(
        @Volatile var granted: Boolean = true,
    ) : BluetoothPermissions {
        override fun hasConnectPermission(): Boolean = granted
    }

    private class FakePairedDevice(override val name: String) : PairedDevice

    private class FakeDeviceSource(private val names: List<String>) : PairedDeviceSource {

        constructor(vararg names: String) : this(names.toList())

        override fun list(): List<PairedDevice> = names.map { FakePairedDevice(it) }
    }

    /**
     * The fake RFCOMM port: `open` offers the server end of a piped
     * pair to the listening `accept`, so a host transport and a join
     * transport sharing one fake pair end-to-end — the byte semantics
     * of the real sockets (docs/DUELS.md: bounded, off-main I/O).
     *
     * Each listening server owns its own inbox and `open` offers to
     * the live server's inbox: a cancelled server can never observe
     * (let alone consume) a socket offered to a restarted one, which
     * is what a shared inbox got wrong across cancel/restart cycles.
     */
    private class FakeRfcomm : BluetoothRfcomm {
        @Volatile
        private var liveInbox: LinkedBlockingQueue<RfcommSocket> = LinkedBlockingQueue()

        /** Millisecond-stamped timeline of the fake, for failure messages. */
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())

        private val t0 = System.nanoTime()

        fun note(what: String) {
            events.add("${(System.nanoTime() - t0) / 1_000_000}ms $what")
        }

        @Volatile
        var serverLive = false
            private set

        val openedDeviceNames = mutableListOf<String>()

        override fun listen(): RfcommServer {
            serverLive = true
            val inbox = LinkedBlockingQueue<RfcommSocket>()
            liveInbox = inbox
            note("listen(live=true)")
            return object : RfcommServer {
                // Per-instance liveness: close() ends this server's
                // poll loop even though a newer server has already set
                // serverLive back to true (the shared flag alone would
                // keep the cancelled thread polling forever).
                @Volatile
                var closed = false
                    private set

                override fun accept(): RfcommSocket {
                    note("accept-start")
                    while (!closed && serverLive) {
                        inbox.poll(5, TimeUnit.MILLISECONDS)?.let {
                            note("accept-got")
                            return it
                        }
                    }
                    note("accept-exit(closed=$closed, live=$serverLive)")
                    throw IOException("the server closed")
                }

                override fun close() {
                    closed = true
                    serverLive = false
                    note("close(closed=true, live=false)")
                }
            }
        }

        override fun open(device: PairedDevice): RfcommSocket {
            synchronized(openedDeviceNames) { openedDeviceNames += device.name }
            if (!serverLive) {
                // The service record is gone (one rival per room):
                // the real socket factory fails the same way.
                note("open-dead(live=false)")
                throw IOException("no service record listening")
            }
            val toServer = BytePipe() // joiner writes, host reads
            val fromServer = BytePipe() // host writes, joiner reads
            val client = FakeSocket(toServer.writer(), fromServer.reader())
            val serverSide = FakeSocket(fromServer.writer(), toServer.reader())
            liveInbox.put(serverSide)
            note("open-put(queueSize=${liveInbox.size})")
            return client
        }
    }

    /**
     * Thread-agnostic byte pipe for the fake RFCOMM. Unlike the JDK's
     * piped streams it does not track the last reader/writer *thread*,
     * so the socket streams stay usable after the thread that ran the
     * pairing handshake exits — the real BluetoothSocket does not care
     * about thread identity either (issue #36 flake root cause).
     */
    private class BytePipe {
        // java.lang.Object (not Any) so wait/notifyAll are available.
        private val lock = Object()
        private val buffer = ArrayDeque<Byte>()
        @Volatile
        private var writeClosed = false
        @Volatile
        private var readClosed = false

        fun writer(): OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) = synchronized(lock) {
                if (writeClosed || readClosed) throw IOException("Pipe closed")
                for (i in 0 until len) buffer.addLast(b[off + i])
                lock.notifyAll()
            }

            override fun flush() {}

            override fun close() = synchronized(lock) {
                writeClosed = true
                lock.notifyAll()
            }
        }

        fun reader(): InputStream = object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n == -1) -1 else one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
                while (buffer.isEmpty()) {
                    if (writeClosed) return -1 // EOF once the peer stops writing
                    if (readClosed) throw IOException("Pipe closed")
                    lock.wait()
                }
                val n = minOf(len, buffer.size)
                for (i in 0 until n) b[off + i] = buffer.removeFirst()
                n
            }

            override fun close() = synchronized(lock) {
                readClosed = true
                lock.notifyAll()
            }
        }
    }

    private class FakeSocket(
        private val output: OutputStream,
        private val input: InputStream,
    ) : RfcommSocket {
        override val inputStream: InputStream = input
        override val outputStream: OutputStream = output

        override fun connect(timeoutMillis: Int) {
            // The piped pair is already linked (the fake has no
            // connect phase); the real socket is bounded by the OS.
        }

        override fun close() {
            runCatching { input.close() }
            runCatching { output.close() }
        }
    }

    /** Snapshot of the pairing state for the failure messages above. */
    private fun describePairingState(
        rfcomm: FakeRfcomm,
        host: RecordingBluetoothListener,
        joiner: RecordingBluetoothListener,
    ): String {
        val threads = Thread.getAllStackTraces().entries
            .filter { it.key.name.startsWith("duel-bt") || it.key.name == "Test worker" }
            .joinToString(" | ") { entry ->
                val frames = entry.value.take(12).joinToString(" <- ") { frame ->
                    "${frame.methodName}:${frame.lineNumber}"
                }
                "${entry.key.name}=${entry.key.state}[$frames]"
            }
        val timeline = synchronized(rfcomm.events) { rfcomm.events.takeLast(14).joinToString("; ") }
        return "rfcommServerLive=${rfcomm.serverLive}; " +
            "host(failure=${host.failureReason}, self=${host.selfName}, peer=${host.peerName}); " +
            "joiner(failure=${joiner.failureReason}, joining=${joiner.joiningDeviceName}, self=${joiner.selfName}); " +
            "threads=[${threads.ifEmpty { "none" }}]; timeline=[$timeline]"
    }

    /** The recording listener: every event is captured with its thread. */
    private class RecordingBluetoothListener : BluetoothTransportListener {
        @Volatile
        var hostingDeviceName: String? = null

        @Volatile
        var hostingThreadName: String? = null

        @Volatile
        var joiningDeviceName: String? = null

        @Volatile
        var selfName: String? = null

        @Volatile
        var peerName: String? = null

        @Volatile
        var channel: StreamDuelChannel? = null

        @Volatile
        var failureReason: String? = null

        private val hosted = CountDownLatch(1)
        private val joined = CountDownLatch(1)
        private val pairing = CountDownLatch(1)
        private val channelLatch = CountDownLatch(1)
        private val failed = CountDownLatch(1)

        override fun onBluetoothHosting(deviceName: String) {
            hostingDeviceName = deviceName
            hostingThreadName = Thread.currentThread().name
            hosted.countDown()
        }

        override fun onBluetoothJoining(deviceName: String) {
            joiningDeviceName = deviceName
            joined.countDown()
        }

        override fun onBluetoothPairingReady(selfName: String, peerName: String) {
            this.selfName = selfName
            this.peerName = peerName
            pairing.countDown()
        }

        override fun onBluetoothRoomChannel(channel: StreamDuelChannel) {
            this.channel = channel
            channelLatch.countDown()
        }

        override fun onBluetoothFailed(reason: String) {
            failureReason = reason
            failed.countDown()
        }

        fun awaitHosting(): Boolean = hosted.await(5, TimeUnit.SECONDS)
        fun awaitJoining(): Boolean = joined.await(5, TimeUnit.SECONDS)
        fun awaitPairing(): Boolean = pairing.await(5, TimeUnit.SECONDS)
        fun awaitChannel(): Boolean = channelLatch.await(5, TimeUnit.SECONDS)
        fun awaitFailed(): Boolean = failed.await(5, TimeUnit.SECONDS)

        /** True when a channel arrived within [timeoutMillis] (false: silent). */
        fun channelArrived(timeoutMillis: Long): Boolean = channelLatch.await(timeoutMillis, TimeUnit.MILLISECONDS)
    }
}