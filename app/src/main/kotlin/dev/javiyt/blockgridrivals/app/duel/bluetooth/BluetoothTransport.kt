package dev.javiyt.blockgridrivals.app.duel.bluetooth

import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel

/**
 * The events the Bluetooth transport delivers to the room, from the
 * transport threads (never the main thread — docs/DUELS.md: «I/O
 * waits stay off the main thread»). The method names are **disjoint**
 * from [dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener]
 * so the room ViewModel can implement both interfaces without an
 * override conflict (issue #36).
 */
interface BluetoothTransportListener {

    /**
     * The room is listening on the fixed RFCOMM service and waits for
     * a paired rival; [deviceName] is this phone's own name (shown in
     * the pair confirmation).
     */
    fun onBluetoothHosting(deviceName: String)

    /** The joiner is connecting to the paired device [deviceName]. */
    fun onBluetoothJoining(deviceName: String)

    /**
     * The name exchange finished: both phones publish their names for
     * the in-person comparison (issue #36 point 2: «Check the pair
     * chosen by both»). No certificates of its own are exchanged —
     * the secure link is the system pairing (docs/DUELS.md).
     */
    fun onBluetoothPairingReady(selfName: String, peerName: String)

    /**
     * The pair was confirmed on both phones: the room takes over this
     * channel (the session is built in the ViewModel, never in the
     * transport — the `onRoomChannel` precedent). The channel is the
     * shared stream adapter of T36 (issue #36 point 2: «Adapt the
     * streams to T31 without duplicating the logic»).
     */
    fun onBluetoothRoomChannel(channel: StreamDuelChannel)

    /** The connection failed; [reason] is recoverable (AC-2). */
    fun onBluetoothFailed(reason: String)
}

/**
 * The result of the paired-device listing: the names plus the reason
 * the list could not be produced (`radio-off`, `permission-denied`).
 * An empty list with no blocked reason is a valid state — the UI
 * explains how to pair from Settings (issue #36 point 1).
 */
data class BluetoothDeviceList(
    val devices: List<String>,
    val blocked: String?,
)

/**
 * The Bluetooth transport seam of docs/tasks/T36.md (issue #36): the
 * room ViewModel depends on this interface;
 * [AndroidBluetoothTransport] is the production implementation
 * (paired devices + secure RFCOMM over the system link), and the tests
 * inject a fake. Every operation is asynchronous and every failure
 * surfaces as a recoverable error (AC-2).
 */
interface BluetoothTransport {

    /** Registers the room as listener (the ViewModel does it at init). */
    fun setListener(listener: BluetoothTransportListener)

    /**
     * The paired devices for the picker. [BluetoothDeviceList.blocked]
     * carries the recoverable reason when the radio is off or the
     * permission is denied (AC-2: never a dead end); an empty list
     * with no blocked reason means «pair the phones from Settings».
     */
    fun pairedDevices(): BluetoothDeviceList

    /** Starts listening on the fixed RFCOMM service and awaits one rival. */
    fun host()

    /** Connects to the paired device [deviceName] (already linked). */
    fun join(deviceName: String)

    /** Confirms the pair chosen by both (releases the name gate). */
    fun confirmPairing()

    /** Rejects the pair: the room winds down (AC-2, recoverable). */
    fun rejectPairing()

    /** Offers the system activation of the radio; true when launched. */
    fun requestRadioEnable(): Boolean

    /** Opens the system Bluetooth settings (pairing explanation). */
    fun openRadioSettings()

    /**
     * Cancels everything — server socket, client socket, name gate and
     * transport threads — idempotently, and leaves the transport
     * restartable (the retry of a recoverable error reuses the same
     * instance; AC-3: exiting during `accept` releases the socket).
     */
    fun cancel()
}

/**
 * The runtime-permission gate of issue #36 point 1: the prompt of
 * `BLUETOOTH_CONNECT` (API ≥ 31 only) happens **when the user selects
 * the Bluetooth duel mode**, never before (the T33 precedent: no
 * permission prompt outside the duel mode). Optional with a null
 * default so the instrumented tests keep compiling; production
 * injects the Activity launcher (MainActivity).
 */
fun interface BluetoothPermissionRequest {

    /**
     * Runs the request when applicable and reports the outcome:
     * `granted` is true when the app may list the paired devices.
     */
    fun request(onResult: (granted: Boolean) -> Unit)
}

/** The recoverable reasons of the Bluetooth transport (AC-2). */
object BluetoothTransportReasons {

    /** The classic radio is off: the UI offers the system activation. */
    const val RADIO_OFF: String = "radio-off"

    /** BLUETOOTH_CONNECT (API ≥ 31) is denied: the UI explains and keeps the way out. */
    const val PERMISSION_DENIED: String = "permission-denied"

    /** The device is no longer paired (it vanished between picker and join). */
    const val DEVICE_NOT_PAIRED: String = "device-not-paired"

    /** The host could not open the service record. */
    const val HOST_UNAVAILABLE: String = "host-unavailable"

    /** The connection to the paired device failed. */
    const val CONNECT_FAILED: String = "connect-failed"

    /** The pair was rejected in person (AC-2, recoverable). */
    const val PAIRING_REJECTED: String = "pairing-rejected"

    /** The pair confirmation timed out. */
    const val PAIRING_TIMEOUT: String = "pairing-timeout"

    /** The name exchange or the gate failed for an unknown reason. */
    const val PAIRING_FAILED: String = "pairing-failed"
}