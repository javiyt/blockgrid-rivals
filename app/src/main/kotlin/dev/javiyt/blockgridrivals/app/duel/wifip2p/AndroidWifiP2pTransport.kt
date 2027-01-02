package dev.javiyt.blockgridrivals.app.duel.wifip2p

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.net.NetworkInfo
import android.os.Build
import android.os.Looper
import dev.javiyt.blockgridrivals.app.duel.lan.PairingGate
import dev.javiyt.blockgridrivals.app.duel.lan.RoomCertificate
import dev.javiyt.blockgridrivals.app.duel.lan.RoomPairing
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * T37 (docs/tasks/T37.md, issue #37): the production Wi-Fi Direct
 * transport — the [WifiP2pTransport] seam wired to the Android APIs.
 * This is the only file of the package that touches Android APIs: the
 * room ViewModel and the JVM tests drive the seam, never this class
 * directly (the T36 `AndroidBluetoothTransport` precedent).
 *
 * The flow mirrors T36 (classic Bluetooth) and T33 (LAN):
 * 1. [discoverPeers] starts the system discovery; the peers arrive
 *    through the [WifiP2pDiscovery] seam and the listener.
 * 2. Both seats pick a nearby phone: the creator requests the P2P
 *    connection with it ([WifiP2pDiscovery.requestConnection]), the
 *    guest awaits the group the rival forms
 *    ([WifiP2pDiscovery.awaitGroupFormation]). Either seat may end up
 *    as the group owner — the negotiation decides, never the lobby
 *    role (docs/DUELS.md: «The room creator and the owner of a
 *    Wi-Fi Direct group can be different people.»).
 * 3. The group owner listens on the documented port
 *    ([BLOCKGRID_DUEL_P2P_PORT]); the group client dials the
 *    negotiated `groupOwnerAddress` — never a hardcoded IP (AC-5).
 *    The TCP link carries the T33 pairing ([RoomPairing] +
 *    [RoomCertificate]): a fresh certificate per attempt and the two
 *    fingerprints published for the in-person confirmation.
 * 4. The confirmed channel reaches the listener exactly like the
 *    other transports; the room lifecycle is identical.
 *
 * Cancellation is idempotent, restartable and removes only the group
 * this app formed or joined (the own-group flag lives in the
 * [WifiP2pDiscovery] adapter): an unrelated group — screen mirroring,
 * a cast — is never torn down (AC-3).
 */
class AndroidWifiP2pTransport(
    private val hardware: WifiP2pHardware,
    private val permissions: WifiP2pPermissions,
    private val discovery: WifiP2pDiscovery,
    private val sockets: WifiP2pSockets,
    private val groupTimeoutMillis: Long = DEFAULT_GROUP_TIMEOUT_MILLIS,
    private val pairingTimeoutMillis: Long = RoomPairing.DEFAULT_TIMEOUT_MILLIS,
) : WifiP2pTransport {

    companion object {
        /** The bounded default wait for the P2P group formation (AC-2). */
        const val DEFAULT_GROUP_TIMEOUT_MILLIS: Long = 30_000L

        /** The TCP connect timeout of the group client, milliseconds. */
        const val CONNECT_TIMEOUT_MILLIS: Int = 10_000

        /** The bounded wait for the group-info callback of the system. */
        const val GROUP_INFO_TIMEOUT_MILLIS: Long = 2_000L

        /**
         * The group client dials inside this bounded window: the
         * group owner binds only once it learns its seat and both
         * seats read the group info independently, so the first
         * dials may race that bind — the retry absorbs it and a
         * vanished owner still fails recoverably (AC-2).
         */
        const val CONNECT_RETRY_WINDOW_MILLIS: Long = 3_000L

        /** Backoff between two dials of the retry window. */
        const val CONNECT_RETRY_BACKOFF_MILLIS: Long = 100L

        /**
         * The owner's bounded accept: the client's retry window plus
         * a margin, so a rival that never arrives fails both seats
         * instead of hanging the group owner forever (AC-2).
         */
        const val ACCEPT_TIMEOUT_MILLIS: Int = 5_000
    }

    private val lock = Any()

    @Volatile
    private var listener: WifiP2pTransportListener? = null

    /** The single in-flight attempt; a new one releases the previous. */
    private var attempt: Attempt? = null

    private class Attempt {
        @Volatile var cancelled: Boolean = false
        @Volatile var groupFormed: Boolean = false
        @Volatile var groupRemoved: Boolean = false
        @Volatile var server: ServerSocket? = null
        @Volatile var socket: Socket? = null
        @Volatile var pairingGate: PairingGate? = null
        @Volatile var thread: Thread? = null
    }

    override fun setListener(listener: WifiP2pTransportListener) {
        synchronized(lock) { this.listener = listener }
    }

    override fun discoverPeers(): String? {
        guardBlocked()?.let { return it }
        discovery.discoverPeers { peers ->
            val current = synchronized(lock) { listener }
            current?.onWifiP2pPeers(peers)
        }
        return null
    }

    override fun stopDiscovering() {
        discovery.stopDiscovering()
    }

    override fun host(device: WifiP2pPeer) {
        startAttempt("duel-wifip2p-host") { current -> hostLoop(current, device) }
    }

    override fun join(device: WifiP2pPeer) {
        startAttempt("duel-wifip2p-join") { current -> joinLoop(current, device) }
    }

    override fun confirmPairing() {
        val current = synchronized(lock) { attempt } ?: return
        current.pairingGate?.confirm()
    }

    /**
     * The rejection winds the room down like [cancel]: the rejecting
     * phone stays silent (its listener gets neither channel nor
     * failure — the ViewModel reports the rejection itself) and the
     * rival observes it through the pairing protocol (T36 precedent).
     */
    override fun rejectPairing() {
        cancel()
    }

    override fun openWifiSettings() {
        hardware.openWifiSettings()
    }

    override fun cancel() {
        val current = synchronized(lock) {
            val a = attempt ?: return
            if (a.cancelled) {
                // Idempotent: the second and later calls do nothing.
                return
            }
            a.cancelled = true
            a
        }
        release(current)
    }

    private fun startAttempt(name: String, body: (Attempt) -> Unit) {
        val current = Attempt()
        synchronized(lock) {
            attempt?.let { release(it) }
            attempt = current
        }
        val thread = Thread({
            try {
                body(current)
            } catch (_: Exception) {
                // Unexpected failure on the attempt thread: a
                // recoverable reason — unless the attempt was
                // cancelled (a cancelled attempt delivers nothing).
                deliver(current) { it.onWifiP2pFailed(WifiP2pTransportReasons.PAIRING_FAILED) }
            }
        }, name)
        thread.isDaemon = true
        current.thread = thread
        thread.start()
    }

    private fun release(a: Attempt) {
        a.server?.let { server -> closeQuietly { server.close() } }
        a.socket?.let { socket -> closeQuietly { socket.close() } }
        a.pairingGate?.reject()
        a.thread?.interrupt()
        removeOwnGroup(a)
    }

    /**
     * Removes the group this attempt formed or joined — at most once
     * per attempt, and never an unrelated group (the own-group flag
     * lives in the [WifiP2pDiscovery] adapter, AC-3).
     */
    private fun removeOwnGroup(a: Attempt) {
        synchronized(lock) {
            if (!a.groupFormed || a.groupRemoved) return
            a.groupRemoved = true
        }
        discovery.removeGroup()
    }

    private fun isActive(a: Attempt): Boolean = !a.cancelled

    private fun deliver(a: Attempt, action: (WifiP2pTransportListener) -> Unit) {
        val current = synchronized(lock) {
            if (!isActive(a)) null else listener
        } ?: return
        action(current)
    }

    /**
     * The guards of [discoverPeers], shared by [host] and [join]: the
     * recoverable reason of the first violated guard, `null` when the
     * hardware and the permission are ready (AC-2).
     */
    private fun guardBlocked(): String? = when {
        !hardware.hasWifiDirectFeature() -> WifiP2pTransportReasons.FEATURE_MISSING
        !hardware.isWifiEnabled() -> WifiP2pTransportReasons.RADIO_OFF
        !permissions.hasDiscoveryPermission() -> WifiP2pTransportReasons.PERMISSION_DENIED
        !hardware.isLocationEnabled() -> WifiP2pTransportReasons.LOCATION_OFF
        else -> null
    }

    private fun guardReady(a: Attempt): Boolean {
        val blocked = guardBlocked() ?: return true
        deliver(a) { it.onWifiP2pFailed(blocked) }
        return false
    }

    /**
     * The creator path: request the P2P connection with [device],
     * then serve the pairing when this phone owns the group or dial
     * the group owner otherwise (the creator can be the group client).
     */
    private fun hostLoop(a: Attempt, device: WifiP2pPeer) {
        if (!guardReady(a)) return
        val formed = discovery.requestConnection(device, groupTimeoutMillis)
        synchronized(lock) {
            if (!isActive(a)) return
            a.groupFormed = formed
        }
        if (!formed) {
            deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.GROUP_TIMEOUT) }
            return
        }
        runPairingOverGroup(a)
    }

    /**
     * The guest path: await the group the invited peer forms, then
     * run the same seat split, TCP link and pairing.
     */
    private fun joinLoop(a: Attempt, device: WifiP2pPeer) {
        if (!guardReady(a)) return
        val formed = discovery.awaitGroupFormation(groupTimeoutMillis)
        synchronized(lock) {
            if (!isActive(a)) return
            a.groupFormed = formed
        }
        if (!formed) {
            deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.GROUP_TIMEOUT) }
            return
        }
        runPairingOverGroup(a)
    }

    /**
     * Shared by both seats after the group formed: read the
     * negotiated group info, open the TCP link (the group owner
     * listens on the documented port, the group client dials the
     * negotiated `groupOwnerAddress` — AC-5) and run the T33 pairing
     * over it.
     */
    private fun runPairingOverGroup(a: Attempt) {
        val groupInfo = discovery.requestGroupInfo()
        synchronized(lock) {
            if (!isActive(a)) return
        }
        if (groupInfo == null) {
            deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.GROUP_TIMEOUT) }
            return
        }
        val socket: Socket = if (groupInfo.isGroupOwner) {
            // This seat owns the group: serve the documented port.
            val server = try {
                sockets.listen(BLOCKGRID_DUEL_P2P_PORT)
            } catch (_: BindException) {
                // A third party holds the documented port (AC-2).
                deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.PORT_IN_USE) }
                return
            } catch (_: IOException) {
                deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.PORT_IN_USE) }
                return
            }
            a.server = server
            // Bounded accept: the group client dials inside its own
            // retry window; a rival that never arrives fails this
            // seat too (AC-2: recoverable, never a hang).
            server.soTimeout = ACCEPT_TIMEOUT_MILLIS
            val peer = try {
                server.accept()
            } catch (_: java.net.SocketTimeoutException) {
                // The client's retry window ran out: the rival never
                // reached the group owner.
                closeQuietly { server.close() }
                synchronized(lock) { a.server = null }
                deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.CONNECT_FAILED) }
                return
            } catch (_: IOException) {
                // The server closed (cancel) or the rival vanished.
                closeQuietly { server.close() }
                synchronized(lock) { a.server = null }
                return
            }
            // One rival per room: the listener serves a single pairing.
            closeQuietly { server.close() }
            synchronized(lock) { a.server = null }
            peer
        } else {
            // The group client: dial the negotiated group owner address
            // — never a hardcoded IP (AC-5).
            if (groupInfo.groupOwnerAddress.isEmpty()) {
                deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.GROUP_TIMEOUT) }
                return
            }
            // The group owner binds only once it learns its seat and
            // both seats read the group info independently: the first
            // dials may race that bind. Retry with a small backoff
            // inside a bounded window (AC-2: a slow bind is not a
            // dead end; a vanished owner still fails recoverably).
            var peer: Socket? = null
            val deadline = System.currentTimeMillis() + CONNECT_RETRY_WINDOW_MILLIS
            while (peer == null && System.currentTimeMillis() < deadline) {
                synchronized(lock) {
                    if (!isActive(a)) return
                }
                peer = try {
                    sockets.connect(
                        groupInfo.groupOwnerAddress,
                        BLOCKGRID_DUEL_P2P_PORT,
                        CONNECT_TIMEOUT_MILLIS,
                    )
                } catch (_: IOException) {
                    null
                }
                if (peer == null) runCatching { Thread.sleep(CONNECT_RETRY_BACKOFF_MILLIS) }
            }
            if (peer == null) {
                deliver(a) { it.onWifiP2pFailed(WifiP2pTransportReasons.CONNECT_FAILED) }
                return
            }
            peer
        }
        a.socket = socket
        runPairing(
            a,
            socket,
            certificate = RoomCertificate.generate(),
            isServer = groupInfo.isGroupOwner,
        )
    }

    /**
     * The T33 pairing over the established socket: a fresh
     * certificate per attempt, the two fingerprints through the
     * listener, the confirmed channel delivered exactly once. On
     * failure the socket is closed and the mapped recoverable reason
     * delivered; on success the channel owns the socket (the attempt
     * stops holding it).
     */
    private fun runPairing(
        a: Attempt,
        socket: Socket,
        certificate: RoomCertificate,
        isServer: Boolean,
    ) {
        val gate = PairingGate()
        a.pairingGate = gate
        val result = RoomPairing(socket, isServer, certificate, pairingTimeoutMillis).run(gate) {
            selfFingerprint, peerFingerprint ->
            deliver(a) { it.onWifiP2pPairingReady(selfFingerprint, peerFingerprint) }
        }
        val channel = result.channel
        if (channel != null) {
            // The channel owns the socket from here on.
            synchronized(lock) { a.socket = null }
            deliver(a) { it.onWifiP2pRoomChannel(channel) }
        } else {
            closeQuietly { socket.close() }
            val reason = when (result.failureReason) {
                RoomPairing.REASON_PAIRING_REJECTED -> WifiP2pTransportReasons.PAIRING_REJECTED
                RoomPairing.REASON_PAIRING_TIMEOUT -> WifiP2pTransportReasons.PAIRING_TIMEOUT
                // «certificate-mismatch» and any unexpected failure
                // collapse into the generic recoverable pairing reason.
                else -> WifiP2pTransportReasons.PAIRING_FAILED
            }
            deliver(a) { it.onWifiP2pFailed(reason) }
        }
    }

    private inline fun closeQuietly(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            // Closing a socket twice is harmless.
        }
    }
}

/**
 * The Android wiring of [WifiP2pHardware]: the feature, the radio and
 * the location availability, plus the system settings intent (the app
 * never toggles the radio itself — AC-2).
 */
class AndroidWifiP2pHardware(private val context: Context) : WifiP2pHardware {

    override fun hasWifiDirectFeature(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)

    override fun isWifiEnabled(): Boolean = runCatching {
        val manager = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        manager?.isWifiEnabled == true
    }.getOrDefault(false)

    /**
     * On API ≥ 33 `NEARBY_WIFI_DEVICES` replaces the location
     * requirement for the discovery, so this is always true there; on
     * API ≤ 32 the discovery needs the location service on (AC-4).
     */
    override fun isLocationEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return true
        return runCatching {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            manager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true ||
                manager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        }.getOrDefault(false)
    }

    override fun openWifiSettings() {
        runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/**
 * The Android wiring of [WifiP2pPermissions] (AC-4): the runtime
 * permission of the running API level — NEARBY_WIFI_DEVICES on
 * API ≥ 33, ACCESS_FINE_LOCATION below (the manifest caps the location
 * permission at SDK 32).
 */
class AndroidWifiP2pPermissions(private val context: Context) : WifiP2pPermissions {

    override fun hasDiscoveryPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            android.Manifest.permission.ACCESS_FINE_LOCATION
        }
        return runCatching {
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }
}

/**
 * The Android wiring of [WifiP2pDiscovery]: the [WifiP2pManager]
 * channel with lazily registered receivers (a rotation never
 * duplicates them — an unused transport instance registers nothing)
 * and bounded latches for the group formation and the group info.
 * Every operation is bounded (AC-2): a group that never forms fails
 * with the recoverable «group-timeout», never blocks forever.
 */
class AndroidWifiP2pDiscovery(private val context: Context) : WifiP2pDiscovery {

    private val manager: WifiP2pManager? = runCatching {
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    }.getOrNull()

    private val channel: WifiP2pManager.Channel? = manager?.let { mgr ->
        runCatching {
            mgr.initialize(context, Looper.getMainLooper()) { /* disconnect: no-op */ }
        }.getOrNull()
    }

    @Volatile
    private var peersListener: ((List<WifiP2pPeer>) -> Unit)? = null

    @Volatile
    private var receiverRegistered: Boolean = false

    /**
     * The own-group flag: set when the group this app formed or joined
     * is alive; [removeGroup] never touches an unrelated group (AC-3).
     */
    @Volatile
    private var ownGroupActive: Boolean = false

    @Volatile
    private var groupLatch: CountDownLatch? = null

    @Volatile
    private var groupFormed: Boolean = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> onConnectionChanged(intent)
            }
        }
    }

    @SuppressLint("MissingPermission") // guarded by the WifiP2pPermissions seam before any call
    override fun discoverPeers(onPeers: (List<WifiP2pPeer>) -> Unit) {
        peersListener = onPeers
        ensureReceiver()
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching { mgr.discoverPeers(ch, null) }
    }

    override fun stopDiscovering() {
        peersListener = null
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching { mgr.stopPeerDiscovery(ch, null) }
    }

    @SuppressLint("MissingPermission") // guarded by the WifiP2pPermissions seam before any call
    override fun requestConnection(device: WifiP2pPeer, timeoutMillis: Long): Boolean {
        val mgr = manager ?: return false
        val ch = channel ?: return false
        ensureReceiver()
        groupFormed = false
        val latch = CountDownLatch(1)
        groupLatch = latch
        val accepted = runCatching {
            mgr.connect(
                ch,
                WifiP2pConfig().apply { deviceAddress = device.deviceAddress },
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        // The group formation arrives through the
                        // connection-changed receiver.
                    }

                    override fun onFailure(reason: Int) {
                        // The system refused the request: release the
                        // bounded wait without a formed group (AC-2).
                        groupFormed = false
                        groupLatch?.countDown()
                    }
                },
            )
            true
        }.getOrDefault(false)
        if (!accepted) {
            groupLatch = null
            return false
        }
        return awaitGroupLatch(latch, timeoutMillis)
    }

    override fun awaitGroupFormation(timeoutMillis: Long): Boolean {
        val mgr = manager ?: return false
        val ch = channel ?: return false
        ensureReceiver()
        groupFormed = false
        val latch = CountDownLatch(1)
        groupLatch = latch
        return awaitGroupLatch(latch, timeoutMillis)
    }

    private fun awaitGroupLatch(latch: CountDownLatch, timeoutMillis: Long): Boolean {
        val formed = try {
            latch.await(timeoutMillis, TimeUnit.MILLISECONDS) && groupFormed
        } catch (_: InterruptedException) {
            false
        }
        groupLatch = null
        return formed
    }

    override fun requestGroupInfo(): WifiP2pGroupInfo? {
        val mgr = manager ?: return null
        val ch = channel ?: return null
        ensureReceiver()
        val latch = CountDownLatch(1)
        val result = arrayOfNulls<WifiP2pGroupInfo>(1)
        val invoked = runCatching {
            mgr.requestConnectionInfo(ch) { info ->
                result[0] = info?.let {
                    WifiP2pGroupInfo(
                        isGroupOwner = it.isGroupOwner,
                        // The only source the client dials (AC-5).
                        groupOwnerAddress = it.groupOwnerAddress?.hostAddress.orEmpty(),
                    )
                }
                latch.countDown()
            }
            true
        }.getOrDefault(false)
        if (!invoked) return null
        val delivered = try {
            latch.await(AndroidWifiP2pTransport.GROUP_INFO_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        return if (delivered) result[0] else null
    }

    override fun removeGroup() {
        if (!ownGroupActive) return
        ownGroupActive = false
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching { mgr.removeGroup(ch, null) }
    }

    private fun onConnectionChanged(intent: Intent) {
        val info: NetworkInfo? = readNetworkInfo(intent)
        if (info?.isConnected == true) {
            // The group this app formed or joined is alive.
            ownGroupActive = true
            groupFormed = true
            groupLatch?.countDown()
        }
    }

    /**
     * Reads the network extra of the connection broadcast; a malformed
     * parcel never crashes the receiver (the discovery keeps working
     * with the next broadcast — AC-2).
     */
    @Suppress("DEPRECATION")
    private fun readNetworkInfo(intent: Intent): NetworkInfo? = try {
        intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
    } catch (_: RuntimeException) {
        null
    }

    @SuppressLint("MissingPermission") // guarded by the WifiP2pPermissions seam before any call
    private fun requestPeers() {
        val mgr = manager ?: return
        val ch = channel ?: return
        val listener = peersListener ?: return
        runCatching {
            mgr.requestPeers(ch) { list ->
                val devices: Collection<WifiP2pDevice> = list?.deviceList ?: emptyList()
                val peers = devices.map { device ->
                    WifiP2pPeer(
                        deviceName = device.deviceName.orEmpty(),
                        deviceAddress = device.deviceAddress.orEmpty(),
                    )
                }
                listener(peers)
            }
        }
    }

    private fun ensureReceiver() {
        if (receiverRegistered) return
        synchronized(this) {
            if (receiverRegistered) return
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            // Protected system broadcasts: not exported is the safe
            // flag on targetSdk 34 and a no-op below it.
            runCatching {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            }
            receiverRegistered = true
        }
    }
}

/**
 * The Android wiring of [WifiP2pSockets]: plain TCP over the group
 * link. The documented port is the seam constant; the bind failure
 * surfaces as [BindException] for the transport to map to the
 * recoverable «port-in-use» (AC-2).
 */
class AndroidWifiP2pSockets : WifiP2pSockets {

    override fun listen(port: Int): ServerSocket = ServerSocket(port)

    override fun connect(address: String, port: Int, timeoutMillis: Int): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(address, port), timeoutMillis)
        return socket
    }
}