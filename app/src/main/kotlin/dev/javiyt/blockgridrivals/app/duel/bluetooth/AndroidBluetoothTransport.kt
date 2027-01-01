package dev.javiyt.blockgridrivals.app.duel.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel
import dev.javiyt.blockgridrivals.app.duel.lan.PairingDecision
import dev.javiyt.blockgridrivals.app.duel.lan.PairingGate
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The production Bluetooth transport of docs/tasks/T36.md (issue
 * #36):
 *
 * - **host**: listens on the fixed RFCOMM service record
 *   ([BLOCKGRID_DUEL_SERVICE_UUID]) and accepts exactly one rival —
 *   the server closes with the first rival, so a second connection
 *   can never steal the seat (one rival per room, the LAN precedent);
 * - **join**: only **paired** devices from the system list — no
 *   scanning, no BLE, no silent pairing (out-of-scope clause);
 * - **pairing**: the names of both phones cross before any game data
 *   and the seats confirm the pair chosen by both in person (the
 *   secure link is the system pairing, docs/DUELS.md: «RFCOMM must
 *   use the system secure link» — the app adds no certificates of its
 *   own);
 * - **bounds**: `accept`/`connect` run on daemon threads off the main
 *   thread, the cancel is idempotent and restartable (AC-3: exiting
 *   during `accept` releases the socket), every failure is a
 *   recoverable [BluetoothTransportReasons] error (AC-2) and no
 *   persistent identifier is ever recorded (issue #36 point 3).
 *
 * The class touches no Android API directly — [BluetoothRadio],
 * [BluetoothPermissions], [PairedDeviceSource] and [BluetoothRfcomm]
 * are injectable seams — so the JVM tests drive the real transport
 * logic with fakes; only the adapters below need a device.
 */
class AndroidBluetoothTransport(
    private val radio: BluetoothRadio,
    private val permissions: BluetoothPermissions,
    private val devices: PairedDeviceSource,
    private val rfcomm: BluetoothRfcomm,
    private val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    /** Bound of the in-person pair gate (testability knob). */
    private val pairingTimeoutMillis: Long = DEFAULT_PAIRING_TIMEOUT_MILLIS,
) : BluetoothTransport {

    /** One room attempt: hosting or joining. */
    private inner class Attempt {
        val cancelled = AtomicBoolean(false)
        var server: RfcommServer? = null
        var socket: RfcommSocket? = null
        var pairingGate: PairingGate? = null
        var thread: Thread? = null
    }

    private var listener: BluetoothTransportListener? = null
    private val lock = Any()
    private var attempt: Attempt? = null

    override fun setListener(listener: BluetoothTransportListener) {
        synchronized(lock) { this.listener = listener }
    }

    override fun pairedDevices(): BluetoothDeviceList {
        if (!radio.isEnabled()) {
            return BluetoothDeviceList(emptyList(), BluetoothTransportReasons.RADIO_OFF)
        }
        if (!permissions.hasConnectPermission()) {
            return BluetoothDeviceList(emptyList(), BluetoothTransportReasons.PERMISSION_DENIED)
        }
        return BluetoothDeviceList(devices.list().map { it.name }, null)
    }

    // ----------------------------------------------------------------
    // Host.
    // ----------------------------------------------------------------

    override fun host() {
        val current = startAttempt()
        val thread = thread("duel-bt-host") { hostLoop(current) }
        synchronized(lock) { current.thread = thread }
        thread.start()
    }

    private fun hostLoop(current: Attempt) {
        if (!guardReady(current)) return
        val server = try {
            rfcomm.listen()
        } catch (_: IOException) {
            deliver(current) { it.onBluetoothFailed(BluetoothTransportReasons.HOST_UNAVAILABLE) }
            return
        }
        synchronized(lock) {
            if (!isActive(current)) {
                server.close()
                return
            }
            current.server = server
        }
        deliver(current) { it.onBluetoothHosting(radio.localName()) }
        // One rival per room: the first accepted connection ends the
        // listening; a late second joiner can never steal the seat.
        val peer = try {
            server.accept()
        } catch (_: IOException) {
            return // cancelled or the server closed: the room ends (AC-3)
        }
        if (!isActive(current)) {
            peer.close()
            return
        }
        synchronized(lock) { current.server = null }
        server.close()
        runPairing(current, peer, isServer = true)
    }

    // ----------------------------------------------------------------
    // Join (the paired-device path only).
    // ----------------------------------------------------------------

    override fun join(deviceName: String) {
        val current = startAttempt()
        val thread = thread("duel-bt-join") { joinLoop(current, deviceName) }
        synchronized(lock) { current.thread = thread }
        thread.start()
    }

    private fun joinLoop(current: Attempt, deviceName: String) {
        if (!guardReady(current)) return
        val device = devices.list().firstOrNull { it.name == deviceName }
        if (device == null) {
            // The device vanished between the picker and the join:
            // recoverable, never a dead end (AC-2).
            deliver(current) { it.onBluetoothFailed(BluetoothTransportReasons.DEVICE_NOT_PAIRED) }
            return
        }
        val socket = try {
            rfcomm.open(device)
        } catch (_: IOException) {
            deliver(current) { it.onBluetoothFailed(BluetoothTransportReasons.CONNECT_FAILED) }
            return
        }
        synchronized(lock) {
            if (!isActive(current)) {
                socket.close()
                return
            }
            current.socket = socket
        }
        try {
            socket.connect(connectTimeoutMillis)
        } catch (_: IOException) {
            failConnect(current, socket, BluetoothTransportReasons.CONNECT_FAILED)
            return
        }
        deliver(current) { it.onBluetoothJoining(deviceName) }
        runPairing(current, socket, isServer = false)
    }

    private fun failConnect(current: Attempt, socket: RfcommSocket, reason: String) {
        socket.close()
        synchronized(lock) {
            if (current.socket === socket) current.socket = null
        }
        deliver(current) { it.onBluetoothFailed(reason) }
    }

    /** The radio/permission guard shared by host and join (AC-2). */
    private fun guardReady(current: Attempt): Boolean {
        if (!radio.isEnabled()) {
            deliver(current) { it.onBluetoothFailed(BluetoothTransportReasons.RADIO_OFF) }
            return false
        }
        if (!permissions.hasConnectPermission()) {
            deliver(current) { it.onBluetoothFailed(BluetoothTransportReasons.PERMISSION_DENIED) }
            return false
        }
        return true
    }

    // ----------------------------------------------------------------
    // The pair confirmation (issue #36 point 2).
    // ----------------------------------------------------------------

    /**
     * Runs the name exchange and the in-person gate on the calling
     * (transport) thread and delivers the channel. The streams are
     * handed to the shared stream adapter afterwards — one
     * implementation of the T31/T33 channel logic, never duplicated.
     */
    private fun runPairing(current: Attempt, socket: RfcommSocket, isServer: Boolean) {
        val gate = PairingGate()
        synchronized(lock) {
            if (!isActive(current)) {
                gate.reject()
                socket.close()
                return
            }
            current.pairingGate = gate
        }
        val failure = try {
            val input = DataInputStream(socket.inputStream)
            val output = DataOutputStream(socket.outputStream)
            val selfName = radio.localName()
            // 1. The names cross before any game data (bounded: a
            //    device name is short; an impossible size is a failed
            //    pairing, never game data).
            writeName(output, selfName)
            val peerName = readName(input)
            // 2. The room publishes both names for the in-person
            //    comparison (the UI turns this into the pair panel).
            deliver(current) { it.onBluetoothPairingReady(selfName, peerName) }
            // 3. The human gate, bounded. While it is pending the
            //    socket is **not** read: the peer's gate byte waits
            //    safely in the buffer.
            when (gate.await(pairingTimeoutMillis)) {
                PairingDecision.CONFIRM -> {
                    writeGateByte(output, CONFIRM_BYTE)
                    null
                }
                PairingDecision.REJECT -> {
                    // Tell the peer at once: it fails with
                    // pairing-rejected instead of waiting out its own
                    // gate (AC-2: recoverable, never a dead end).
                    writeGateByte(output, REJECT_BYTE)
                    BluetoothTransportReasons.PAIRING_REJECTED
                }
                null -> {
                    // The local seat ran out of time: announce it
                    // best-effort; the peer byte decides the mapping.
                    runCatching { writeGateByte(output, TIMEOUT_BYTE) }
                    BluetoothTransportReasons.PAIRING_TIMEOUT
                }
            }.let { own ->
                // 4. The peer's gate byte: confirm, reject, vanish or
                //    timeout. The channel starts only after **both**
                //    seats exchanged their gate bytes.
                val peerGate = try {
                    input.read()
                } catch (_: IOException) {
                    -1 // the peer went silent: treat it as vanished
                }
                when {
                    // Both confirmed: the room starts; a local timeout
                    // wins over the peer's confirmation.
                    peerGate == CONFIRM_BYTE -> own
                    // The peer rejected or vanished: the room winds
                    // down recoverably (the RoomPairing precedent maps
                    // a vanished peer to pairing-rejected).
                    peerGate == REJECT_BYTE || peerGate == -1 ->
                        BluetoothTransportReasons.PAIRING_REJECTED
                    peerGate == TIMEOUT_BYTE -> BluetoothTransportReasons.PAIRING_TIMEOUT
                    else -> BluetoothTransportReasons.PAIRING_FAILED
                }
            }
        } catch (_: IOException) {
            BluetoothTransportReasons.PAIRING_FAILED
        } catch (_: Exception) {
            BluetoothTransportReasons.PAIRING_FAILED
        }
        synchronized(lock) {
            if (current.pairingGate === gate) current.pairingGate = null
        }
        if (!isActive(current)) {
            socket.close()
            return
        }
        if (failure != null) {
            socket.close()
            deliver(current) { it.onBluetoothFailed(failure) }
            return
        }
        synchronized(lock) {
            if (current.socket === socket) current.socket = null
        }
        // The confirmed pair becomes the room channel: the shared
        // stream adapter (T36, issue #36 point 2).
        deliver(current) { it.onBluetoothRoomChannel(StreamDuelChannel(socket.inputStream, socket.outputStream)) }
    }

    override fun confirmPairing() {
        synchronized(lock) { attempt?.pairingGate?.confirm() }
    }

    override fun rejectPairing() {
        // The user rejected the pair in person: the attempt winds
        // down — the gate releases the handshake and the sockets
        // close (AC-2: a recoverable error, never a dead end). The
        // ViewModel reports the rejection itself.
        cancel()
    }

    override fun requestRadioEnable(): Boolean = radio.requestEnable()

    override fun openRadioSettings() = radio.openSettings()

    // ----------------------------------------------------------------
    // Cancellation (idempotent, restartable — AC-3).
    // ----------------------------------------------------------------

    override fun cancel() {
        val current = synchronized(lock) {
            val currentAttempt = attempt ?: return
            currentAttempt.cancelled.set(true)
            currentAttempt
        }
        // Released outside the lock: closing a socket blocked in
        // accept/connect never holds the transport lock.
        current.server?.let { server -> closeQuietly { server.close() } }
        current.socket?.let { socket -> closeQuietly { socket.close() } }
        current.pairingGate?.reject() // a blocked gate wakes as a rejection
        current.thread?.interrupt()
    }

    /** Starts a fresh attempt and releases the previous one's resources. */
    private fun startAttempt(): Attempt = synchronized(lock) {
        val previous = attempt
        val fresh = Attempt()
        attempt = fresh
        previous?.let { release(it) }
        fresh
    }

    private fun release(a: Attempt) {
        a.cancelled.set(true)
        a.server?.let { server -> closeQuietly { server.close() } }
        a.server = null
        a.socket?.let { socket -> closeQuietly { socket.close() } }
        a.socket = null
        a.pairingGate?.reject()
        a.pairingGate = null
        a.thread?.interrupt()
    }

    /** True while [a] is the live, non-cancelled attempt. */
    private fun isActive(a: Attempt): Boolean =
        synchronized(lock) { attempt === a && !a.cancelled.get() }

    /** Delivers [block] to the listener only while [a] is live. */
    private fun deliver(a: Attempt, block: (BluetoothTransportListener) -> Unit) {
        val currentListener = synchronized(lock) { listener } ?: return
        if (isActive(a)) block(currentListener)
    }

    private fun thread(name: String, body: () -> Unit): Thread = Thread(body, name).apply { isDaemon = true }

    /** Closes without throwing: the cleanup paths never fail. */
    private inline fun closeQuietly(close: () -> Unit) {
        runCatching { close() }
    }

    private companion object {

        /** The connect phase is bounded (the LAN precedent). */
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Int = 10_000

        /** Every pairing phase is bounded (the RoomPairing precedent). */
        const val DEFAULT_PAIRING_TIMEOUT_MILLIS: Long = 10_000L

        /** Upper bound of a device name on the wire (256 bytes). */
        const val MAX_NAME_BYTES: Int = 256

        /** The gate bytes: each seat announces its in-person decision. */
        const val CONFIRM_BYTE: Int = 'C'.code
        const val REJECT_BYTE: Int = 'R'.code
        const val TIMEOUT_BYTE: Int = 'T'.code

        /** Writes one bounded, length-prefixed UTF-8 name. */
        fun writeName(output: DataOutputStream, name: String) {
            val bytes = name.toByteArray()
            require(bytes.size in 1..MAX_NAME_BYTES) { "device name size out of bounds" }
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
        }

        /** Reads one bounded, length-prefixed UTF-8 name; zero size rejected. */
        fun readName(input: DataInputStream): String {
            val declared = input.readInt()
            if (declared <= 0 || declared > MAX_NAME_BYTES) {
                throw IOException("peer name size $declared is outside [1, $MAX_NAME_BYTES]")
            }
            val bytes = ByteArray(declared)
            input.readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        /** Writes one gate byte, tolerating a peer that already left. */
        fun writeGateByte(output: DataOutputStream, byte: Int) {
            output.write(byte)
            output.flush()
        }
    }
}

// ------------------------------------------------------------------
// The Android adapters of the seams (the only Android API touchpoints
// of the transport; everything above stays JVM-testable).
//
// The `MissingPermission` suppressions below are honest, not hidden
// errors: the runtime gate of issue #36 point 1 lives in the
// injectable [BluetoothPermissions] seam — the transport consults it
// (`guardReady`/`pairedDevices`) **before** any of these adapters is
// reached — and every call degrades to a recoverable state instead of
// throwing (AC-2). Lint cannot see the seam, hence the annotation.
// ------------------------------------------------------------------

/**
 * The classic Bluetooth radio via [BluetoothManager] (issue #36
 * point 1): the system activation request (`ACTION_REQUEST_ENABLE`)
 * and the system settings entry — the app never toggles the radio
 * itself. Every call is defensive: a device without the hardware or a
 * revoked permission degrades to a recoverable state, never a crash.
 */
class AndroidBluetoothRadio(private val context: Context) : BluetoothRadio {

    private val adapter: BluetoothAdapter?
        get() = runCatching {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        }.getOrNull()

    override fun isEnabled(): Boolean =
        runCatching { adapter?.isEnabled == true }.getOrDefault(false)

    @SuppressLint("MissingPermission") // guarded by the BluetoothPermissions seam before any call
    override fun localName(): String =
        // BLUETOOTH_CONNECT (API ≥ 31) guards the name; an unreadable
        // name degrades to an empty label — the pair confirmation
        // still shows the peer's name.
        runCatching { adapter?.name ?: "" }.getOrDefault("")

    override fun requestEnable(): Boolean =
        runCatching {
            context.startActivity(
                Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)

    override fun openSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/**
 * The applicable-permissions check of docs/DUELS.md: `BLUETOOTH_CONNECT`
 * is a runtime permission from API 31; on API ≤ 30 the install-time
 * legacy permissions (scoped in the manifest with `maxSdkVersion="30"`)
 * cover the paired-device path, so no prompt is ever needed there.
 * The prompt itself lives in the Activity (MainActivity) and only
 * runs when the user selects the Bluetooth duel mode.
 */
class AndroidBluetoothPermissions(private val context: Context) : BluetoothPermissions {

    override fun hasConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true // install-time legacy permissions up to API 30
        }
}

/**
 * The system list of paired devices ([BluetoothAdapter.getBondedDevices]):
 * no scanning is ever performed (the out-of-scope clause of issue
 * #36). The handle is in-memory only — no persistent identifier is
 * recorded (issue #36 point 3).
 */
class AndroidPairedDeviceSource(private val context: Context) : PairedDeviceSource {

    @SuppressLint("MissingPermission") // guarded by the BluetoothPermissions seam before any call
    override fun list(): List<PairedDevice> =
        runCatching {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter?.bondedDevices.orEmpty().map { AndroidPairedDevice(it) }
        }.getOrDefault(emptyList())
}

/** One paired device handle: the opaque reference the RFCOMM factory consumes. */
class AndroidPairedDevice(internal val device: BluetoothDevice) : PairedDevice {

    override val name: String
        // BLUETOOTH_CONNECT (API ≥ 31) guards the name; an unreadable
        // name degrades to a placeholder — the picker stays usable.
        @SuppressLint("MissingPermission") // guarded by the BluetoothPermissions seam before any call
        get() = runCatching { device.name ?: "" }.getOrDefault("").ifEmpty { UNKNOWN_DEVICE }

    private companion object {
        const val UNKNOWN_DEVICE: String = "(unknown)"
    }
}

/** The RFCOMM port via the system APIs of issue #36 point 2. */
class AndroidBluetoothRfcomm(private val context: Context) : BluetoothRfcomm {

    private val adapter: BluetoothAdapter?
        get() = runCatching {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        }.getOrNull()

    @SuppressLint("MissingPermission") // guarded by the BluetoothPermissions seam before any call
    override fun listen(): RfcommServer {
        val server: BluetoothServerSocket = adapter
            ?.listenUsingRfcommWithServiceRecord(BLOCKGRID_DUEL_SERVICE_NAME, BLOCKGRID_DUEL_SERVICE_UUID)
            ?: throw IOException("the classic Bluetooth radio is unavailable")
        return AndroidRfcommServer(server)
    }

    @SuppressLint("MissingPermission") // guarded by the BluetoothPermissions seam before any call
    override fun open(device: PairedDevice): RfcommSocket {
        val paired = device as? AndroidPairedDevice
            ?: throw IOException("the device is not a paired Bluetooth device")
        val socket: BluetoothSocket = paired.device.createRfcommSocketToServiceRecord(BLOCKGRID_DUEL_SERVICE_UUID)
        return AndroidRfcommSocket(socket)
    }
}

/** The server side over [BluetoothServerSocket]: accept blocks, close releases it (AC-3). */
private class AndroidRfcommServer(private val server: BluetoothServerSocket) : RfcommServer {

    @SuppressLint("MissingPermission") // guarded by the BluetoothPermissions seam before any call
    override fun accept(): RfcommSocket = AndroidRfcommSocket(server.accept())

    override fun close() {
        runCatching { server.close() }
    }
}

/** The client side over [BluetoothSocket]: connect is bounded by the OS; closing releases it. */
private class AndroidRfcommSocket(private val socket: BluetoothSocket) : RfcommSocket {

    override val inputStream
        get() = socket.inputStream

    override val outputStream
        get() = socket.outputStream

    @SuppressLint("MissingPermission") // guarded by the BluetoothPermissions seam before any call
    override fun connect(timeoutMillis: Int) {
        // BluetoothSocket.connect() has no timeout parameter; the
        // bound comes from the OS and from the transport cancel,
        // which closes the socket from another thread (AC-3).
        socket.connect()
    }

    override fun close() {
        runCatching { socket.close() }
    }
}