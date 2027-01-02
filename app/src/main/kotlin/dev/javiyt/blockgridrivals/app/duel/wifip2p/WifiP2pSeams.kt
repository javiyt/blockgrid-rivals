package dev.javiyt.blockgridrivals.app.duel.wifip2p

import java.net.ServerSocket
import java.net.Socket

/**
 * The documented fixed TCP port of the duel inside a Wi-Fi Direct
 * group (docs/tasks/T37.md, issue #37; docs/DUELS.md: «WifiP2pManager
 * and TCP. The group owner listens on a documented application port
 * and the client uses groupOwnerAddress»).
 *
 * The constant is fixed and stable across releases so both seats of a
 * room always agree on the port without any negotiation. It sits in
 * the dynamic/private range (49152..65535) so it never collides with
 * a registered service; a collision with a third party is still
 * possible and maps to the recoverable «port-in-use» reason (AC-2).
 *
 * The **peer address is never a constant** (AC-5): the client always
 * dials the address negotiated in the P2P group info
 * ([WifiP2pGroupInfo.groupOwnerAddress], the system `groupOwnerAddress`).
 */
const val BLOCKGRID_DUEL_P2P_PORT: Int = 51820

/**
 * A peer discovered through Wi-Fi Direct: the picker entry of the
 * room. [deviceAddress] is the system P2P device address used to
 * request the connection; [deviceName] is the friendly name shown in
 * the picker and the connecting state.
 */
data class WifiP2pPeer(val deviceName: String, val deviceAddress: String)

/**
 * The negotiated P2P group info (the system `WifiP2pInfo`): the
 * network seat of **this** device. [isGroupOwner] decides whether the
 * app listens (the group owner) or dials (the group client);
 * [groupOwnerAddress] is the address the client dials — always taken
 * from the negotiated group, never hardcoded (AC-5).
 */
data class WifiP2pGroupInfo(val isGroupOwner: Boolean, val groupOwnerAddress: String)

/**
 * The device hardware guards of the Wi-Fi Direct path (issue #37).
 * Every guard maps to a **recoverable** reason (AC-2): the app never
 * toggles the radio itself, it offers the system settings.
 */
interface WifiP2pHardware {

    /** True when the device declares `android.hardware.wifi.direct`. */
    fun hasWifiDirectFeature(): Boolean

    /** True when the Wi-Fi radio is on (the P2P discovery needs it). */
    fun isWifiEnabled(): Boolean

    /**
     * True when the system location requirement for the discovery is
     * satisfied. On API ≥ 33 `NEARBY_WIFI_DEVICES` replaces the
     * location, so this is always true there; on API ≤ 32 the
     * discovery needs the location service on.
     */
    fun isLocationEnabled(): Boolean

    /** Opens the system Wi-Fi settings — the radio-off recovery path. */
    fun openWifiSettings()
}

/**
 * The discovery permission of the Wi-Fi Direct path (issue #37
 * AC-4): `NEARBY_WIFI_DEVICES` on API ≥ 33, `ACCESS_FINE_LOCATION` on
 * API ≤ 32. Denied maps to the recoverable «permission-denied» reason.
 */
interface WifiP2pPermissions {

    /** True when the app may discover peers on this SDK. */
    fun hasDiscoveryPermission(): Boolean
}

/**
 * The P2P group operations of the Wi-Fi Direct path (issue #37): the
 * discovery of nearby phones, the group formation and the group
 * removal. The production implementation wraps `WifiP2pManager`; the
 * tests inject a fake.
 *
 * Every operation is bounded: a group that never forms fails with the
 * recoverable «group-timeout» reason (AC-2), never blocks forever.
 */
interface WifiP2pDiscovery {

    /**
     * Starts the peer discovery; the results arrive through [onPeers]
     * (possibly several times while the discovery runs). The callback
     * runs on a system thread — the listener must not block it.
     */
    fun discoverPeers(onPeers: (List<WifiP2pPeer>) -> Unit)

    /** Stops the discovery and releases its receiver; idempotent. */
    fun stopDiscovering()

    /**
     * The creator path: requests the P2P connection with [device] and
     * waits for the group to form. Returns false when the group did
     * not form within [timeoutMillis] (the recoverable
     * «group-timeout», AC-2).
     */
    fun requestConnection(device: WifiP2pPeer, timeoutMillis: Long): Boolean

    /**
     * The guest path: awaits the group that the invited peer forms.
     * Returns false when the group did not form within
     * [timeoutMillis] (the recoverable «group-timeout», AC-2).
     */
    fun awaitGroupFormation(timeoutMillis: Long): Boolean

    /**
     * Reads the negotiated group info ([WifiP2pGroupInfo]); null when
     * the info is unavailable (the recoverable «group-timeout»,
     * AC-2). The address it carries is the only source the client
     * dials — never a hardcoded IP (AC-5).
     */
    fun requestGroupInfo(): WifiP2pGroupInfo?

    /**
     * Removes the P2P group **this app created or joined** — never an
     * unrelated group (screen mirroring, a cast) the app is not part
     * of (issue #37 AC-3). Idempotent.
     */
    fun removeGroup()
}

/**
 * The TCP sockets of the duel inside the P2P group (issue #37): the
 * group owner listens on the documented port and the client dials the
 * group owner address (docs/DUELS.md). The production implementation
 * uses plain `java.net` sockets; the tests inject a fake that keeps
 * the real byte semantics over loopback.
 */
interface WifiP2pSockets {

    /**
     * Listens on [port] inside the P2P group; one rival per room.
     * Throws when the port is already taken (the recoverable
     * «port-in-use», AC-2).
     */
    fun listen(port: Int): ServerSocket

    /**
     * Connects to [address]:[port] inside the group, bounded by
     * [timeoutMillis]. Throws when the connection fails (the
     * recoverable «connect-failed», AC-2). [address] is always the
     * negotiated group owner address (AC-5).
     */
    fun connect(address: String, port: Int, timeoutMillis: Int): Socket
}