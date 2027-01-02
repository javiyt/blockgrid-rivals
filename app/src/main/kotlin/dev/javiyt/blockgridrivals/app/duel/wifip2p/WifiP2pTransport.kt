package dev.javiyt.blockgridrivals.app.duel.wifip2p

import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel

/**
 * The events the Wi-Fi Direct transport delivers to the room, from
 * the transport threads (never the main thread — docs/DUELS.md:
 * «I/O waits stay off the main thread»). The room ViewModel
 * implements this interface and turns every event into a
 * [DuelRoomUiState]: the discovered peers, the in-person verification,
 * the channel or a **recoverable** error (AC-2).
 *
 * The method names stay disjoint from the LAN and Bluetooth listener's
 * so one ViewModel can implement all three transports without
 * override conflicts (issue #37, mirroring the T36 precedent).
 */
interface WifiP2pTransportListener {

    /**
     * The peer discovery produced [devices]: the picker of nearby
     * phones. An empty list is a valid state (no phone is nearby
     * yet) — the panel keeps the way out, it is never an error
     * (AC-2). Arrives while the discovery runs, possibly several
     * times.
     */
    fun onWifiP2pPeers(devices: List<WifiP2pPeer>)

    /**
     * The certificate exchange finished: publish both fingerprints
     * for the in-person comparison (docs/DUELS.md pairing, reusing
     * the T33 verified pairing).
     */
    fun onWifiP2pPairingReady(selfFingerprint: String, peerFingerprint: String)

    /**
     * The pairing was confirmed on both phones and the TLS channel is
     * up: the room takes over this channel (the session is built in
     * the ViewModel, never in the transport).
     */
    fun onWifiP2pRoomChannel(channel: StreamDuelChannel)

    /** The connection failed; [reason] is recoverable (AC-2). */
    fun onWifiP2pFailed(reason: String)
}

/**
 * The Wi-Fi Direct transport seam of docs/tasks/T37.md (issue #37):
 * the room ViewModel depends on this interface; [AndroidWifiP2pTransport]
 * is the production implementation (`WifiP2pManager` + TCP + the T33
 * TLS pairing), and the tests inject a fake.
 *
 * The room creator and the guest pick a nearby phone; the P2P group
 * forms and the **group owner** listens on [BLOCKGRID_DUEL_P2P_PORT]
 * while the group client dials the negotiated `groupOwnerAddress`
 * (docs/DUELS.md). The logical room role (creator/guest) is
 * independent of the network seat (group owner/client): the creator
 * can be the group client and the guest the group owner
 * (docs/DUELS.md: «The room creator and the owner of a Wi-Fi Direct
 * group can be different people.»).
 */
interface WifiP2pTransport {

    /** Registers the room as listener (the ViewModel does it at init). */
    fun setListener(listener: WifiP2pTransportListener)

    /**
     * Starts the peer discovery of nearby phones; the peers arrive
     * through [WifiP2pTransportListener.onWifiP2pPeers].
     *
     * @return the recoverable blocking reason when a guard prevents
     *   the discovery (a missing feature, the radio off, a denied
     *   permission, the location off — AC-2), or `null` when the
     *   discovery started.
     */
    fun discoverPeers(): String?

    /** Stops the discovery; idempotent (the retry reuses the instance). */
    fun stopDiscovering()

    /**
     * The creator path: requests the P2P connection with [device] and
     * runs the room flow (group formation, group-info split, TCP and
     * the verified pairing).
     */
    fun host(device: WifiP2pPeer)

    /**
     * The guest path: awaits the group that [device] forms and runs
     * the room flow (the same split, pairing and channel).
     */
    fun join(device: WifiP2pPeer)

    /** Confirms the pairing in person (releases the handshake gate). */
    fun confirmPairing()

    /** Rejects the pairing: the attempt winds down (AC-2, recoverable). */
    fun rejectPairing()

    /** Opens the system Wi-Fi settings — the radio-off recovery path. */
    fun openWifiSettings()

    /**
     * Cancels everything — the discovery, the group this app created
     * or joined (never an unrelated one), the sockets and the pairing
     * gate — idempotently, and leaves the transport restartable (the
     * retry of a recoverable error reuses the same instance).
     */
    fun cancel()
}

/**
 * The recoverable failure reasons of the Wi-Fi Direct transport
 * (issue #37 AC-2): every one of them is a recoverable error with the
 * way out kept — never a dead end.
 */
object WifiP2pTransportReasons {

    /** The device has no `android.hardware.wifi.direct` feature. */
    const val FEATURE_MISSING: String = "feature-missing"

    /** The Wi-Fi radio is off: the UI offers the system settings. */
    const val RADIO_OFF: String = "radio-off"

    /** The discovery permission (NEARBY_WIFI_DEVICES / location) is denied (AC-4). */
    const val PERMISSION_DENIED: String = "permission-denied"

    /** On API ≤ 32 the discovery needs the location service on. */
    const val LOCATION_OFF: String = "location-off"

    /** The group never formed within the bounded window (AC-2). */
    const val GROUP_TIMEOUT: String = "group-timeout"

    /** The TCP connection to the group owner failed. */
    const val CONNECT_FAILED: String = "connect-failed"

    /** The documented port is already taken by a third party (AC-2). */
    const val PORT_IN_USE: String = "port-in-use"

    /** The pair was rejected in person (AC-2, recoverable). */
    const val PAIRING_REJECTED: String = "pairing-rejected"

    /** The pair confirmation timed out. */
    const val PAIRING_TIMEOUT: String = "pairing-timeout"

    /** The certificate exchange or the gate failed for an unknown reason. */
    const val PAIRING_FAILED: String = "pairing-failed"
}

/**
 * The runtime permission request of the Wi-Fi Direct path (issue #37
 * AC-4): the system prompt, resolved once with the grant. `null`-able
 * in the screen so the instrumented tests and the previews keep
 * compiling (the T36 `BluetoothPermissionRequest` precedent).
 */
fun interface WifiP2pPermissionRequest {

    /** Requests the discovery permission; [onResult] receives the grant. */
    fun request(onResult: (granted: Boolean) -> Unit)
}