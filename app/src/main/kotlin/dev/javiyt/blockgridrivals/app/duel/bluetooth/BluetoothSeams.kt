package dev.javiyt.blockgridrivals.app.duel.bluetooth

import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * The injectable ports of docs/tasks/T36.md (issue #36) — the same
 * seam pattern as the LAN transport's `NsdService`/`LocalNetworkProbe`/
 * `NetworkWatcher`: the production class touches no Android API
 * directly, so the JVM tests drive the real transport logic with
 * fakes and only the adapters at the bottom of
 * `AndroidBluetoothTransport.kt` need a device.
 *
 * Scope of the issue (out-of-scope clause): no BLE, no scanning, no
 * silent pairing, no search of unpaired devices — only the already
 * **paired** devices of the system and secure RFCOMM over the system
 * link (docs/DUELS.md: «RFCOMM must use the system secure link»).
 */

/**
 * The fixed RFCOMM service of the duel (issue #36 point 2: «Open
 * secure RFCOMM … with a fixed service UUID»). The UUID is derived
 * from a fixed application string, so server and client always share
 * the single constant and the service record is stable across
 * releases; the name is the service record label.
 */
const val BLOCKGRID_DUEL_SERVICE_NAME: String = "BlockGridDuel"

/** The single service UUID shared by [BluetoothRfcomm.listen] and [BluetoothRfcomm.open]. */
val BLOCKGRID_DUEL_SERVICE_UUID: UUID =
    UUID.nameUUIDFromBytes("blockgrid-rivals/duel-rfcomm-v1".toByteArray())

/**
 * One already-paired device (docs/DUELS.md: «Two phones previously
 * paired in Android settings»). The handle is opaque to the transport
 * and lives **in memory only** — the issue forbids recording
 * persistent identifiers (names or addresses never reach DataStore).
 */
interface PairedDevice {

    /** The name shown in the picker and in the pair confirmation. */
    val name: String
}

/**
 * The list of paired devices of the system
 * ([android.bluetooth.BluetoothAdapter.getBondedDevices] on device):
 * no scanning is ever performed (out-of-scope clause).
 */
interface PairedDeviceSource {

    /** The currently paired devices, in system order. */
    fun list(): List<PairedDevice>
}

/**
 * The classic Bluetooth radio of the device (issue #36 point 1:
 * «Check classic Bluetooth support and offer activation through the
 * system»): the adapter state, the system activation request
 * (`ACTION_REQUEST_ENABLE`) and the system settings entry.
 */
interface BluetoothRadio {

    /** True when the classic radio is on. */
    fun isEnabled(): Boolean

    /** The name this phone advertises (shown in the pair confirmation); empty when unknown. */
    fun localName(): String

    /**
     * Offers the system activation dialog; returns true when the
     * request was launched. The app never toggles the radio itself.
     */
    fun requestEnable(): Boolean

    /** Opens the system Bluetooth settings (the pairing explanation path). */
    fun openSettings()
}

/**
 * The applicable Bluetooth permissions per SDK (docs/DUELS.md: «On
 * Bluetooth request BLUETOOTH_CONNECT from API 31 when applicable and
 * declare scoped legacy permissions up to API 30»): on API ≤ 30 the
 * install-time legacy permissions cover the paired-device path; on
 * API ≥ 31 [BLUETOOTH_CONNECT] is a runtime permission — the check
 * here only reports the state, the Activity owns the prompt (never
 * before the user selects the duel mode, the T33 precedent).
 */
interface BluetoothPermissions {

    /** True when the app may use the paired-device path on this SDK. */
    fun hasConnectPermission(): Boolean
}

/**
 * One connected RFCOMM socket. The transport never touches
 * `BluetoothSocket` directly: the streams are the seam the shared
 * [dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel]
 * adapter consumes.
 */
interface RfcommSocket {

    val inputStream: InputStream

    val outputStream: OutputStream

    /**
     * Connects the socket, bounded by [timeoutMillis]; a no-op on a
     * socket the server already accepted. Closing the socket from
     * another thread (the transport cancel) releases the block.
     */
    fun connect(timeoutMillis: Int)

    /** Closes the socket; idempotent. */
    fun close()
}

/**
 * The server side of the room: one accepted rival per room
 * (docs/DUELS.md: one rival per room; a second connection is refused
 * by closing the server, the LAN precedent).
 */
interface RfcommServer {

    /**
     * Blocks until one rival connects; throws when the server is
     * closed (the cancel of AC-3 releases the socket).
     */
    fun accept(): RfcommSocket

    /** Closes the server; idempotent. */
    fun close()
}

/**
 * The RFCOMM port of issue #36 point 2: `listenUsingRfcommWithServiceRecord`
 * on the host and `createRfcommSocketToServiceRecord` on the joiner,
 * both over [BLOCKGRID_DUEL_SERVICE_UUID]. The system secure link
 * (the pairing done in Android settings) protects the connection —
 * the app adds no certificates of its own (docs/DUELS.md).
 */
interface BluetoothRfcomm {

    /** Starts listening on the fixed service record. */
    fun listen(): RfcommServer

    /** Opens an RFCOMM socket to the paired device [device] (unconnected). */
    fun open(device: PairedDevice): RfcommSocket
}