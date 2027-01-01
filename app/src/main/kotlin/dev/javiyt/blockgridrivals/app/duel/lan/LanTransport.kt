package dev.javiyt.blockgridrivals.app.duel.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The events the LAN transport delivers to the room, from the
 * transport threads (never the main thread — docs/DUELS.md: «I/O waits
 * stay off the main thread»). The room ViewModel implements this
 * interface and turns every event into a [DuelRoomUiState]: hosting,
 * verification, channel, or a **recoverable** error (AC-2).
 */
interface LanTransportListener {

    /**
     * The room is listening on [manualAddress] (`ip:port`) with the
     * room certificate [selfFingerprint]. [discoveryBlocked] is true
     * when NSD could not announce (conflicts exhausted or NSD
     * unavailable): the manual path still works — AC-3: «With
     * discovery blocked but local connectivity available the manual
     * path works».
     */
    fun onHosting(manualAddress: String, selfFingerprint: String, discoveryBlocked: Boolean)

    /** The hosting could not start; [reason] is recoverable (AC-2). */
    fun onHostingFailed(reason: String)

    /** The joiner is browsing for rooms (NSD discovery started). */
    fun onDiscovering()

    /**
     * NSD discovery is blocked (nothing resolvable); the joiner keeps
     * the manual address path (AC-3).
     */
    fun onDiscoveryBlocked()

    /**
     * The certificate exchange finished: publish both fingerprints
     * for the in-person comparison (docs/DUELS.md pairing).
     */
    fun onPairingReady(selfFingerprint: String, peerFingerprint: String)

    /**
     * The pairing was confirmed on both phones and the TLS channel is
     * up: the room takes over this channel (the session is built here,
     * never in the transport).
     */
    fun onRoomChannel(channel: LanDuelChannel)

    /** The connection failed; [reason] is recoverable (AC-2). */
    fun onConnectionFailed(reason: String)

    /**
     * The local network went away while the room was open (network
     * change): the transport released everything and the room reports
     * a recoverable error.
     */
    fun onConnectionLost(reason: String)
}

/**
 * The LAN transport seam of docs/tasks/T33.md (issue #33): the room
 * ViewModel depends on this interface; [AndroidLanTransport] is the
 * production implementation (NSD + TCP + TLS pairing), and the tests
 * inject a fake. Every operation is asynchronous and every failure
 * surfaces as a recoverable error (AC-2).
 */
interface LanTransport {

    /** Registers the room as listener (the ViewModel does it at init). */
    fun setListener(listener: LanTransportListener)

    /** Binds an ephemeral port, announces the room and awaits one rival. */
    fun host()

    /** Browses for rooms via NSD and joins the first resolvable one. */
    fun discover()

    /** Joins the room at the manual `ip:port` (the path of AC-3). */
    fun joinManual(address: ManualAddress)

    /** Confirms the pairing in person (releases the handshake gate). */
    fun confirmPairing()

    /** Rejects the pairing: the room winds down (AC-2, recoverable). */
    fun rejectPairing()

    /**
     * Cancels everything — listener socket, NSD registration, sockets,
     * pairing gate and watcher jobs — idempotently, and leaves the
     * transport restartable (the retry of a recoverable error reuses
     * the same instance).
     */
    fun cancel()
}

/**
 * The local-network check of docs/DUELS.md: «On shared WiFi check the
 * local network and avoid going out through mobile data. The INTERNET
 * socket permission does not imply dependence on the Internet». A
 * false answer maps to the recoverable «no-local-network» error (AC-2:
 * denying local access never blocks the app).
 */
interface LocalNetworkProbe {

    /** True when a local (WiFi or Ethernet) network is available. */
    fun isLocalNetworkAvailable(): Boolean
}

/**
 * The network-change watcher of docs/tasks/T33.md point 3: «close
 * listeners, NSD registrations and I/O jobs on rejection,
 * cancellation, network change and exit». The transport watches while
 * a room is open; a lost network cancels everything and reports the
 * recoverable «network-lost» error.
 */
interface NetworkWatcher {

    /** Starts watching; [onLocalNetworkLost] fires on the watcher thread. */
    fun watch(onLocalNetworkLost: () -> Unit)

    /** Stops watching (idempotent). */
    fun unwatch()
}

/**
 * The production LAN transport (docs/tasks/T33.md, issue #33):
 *
 * - **host**: binds a dynamic port (`ServerSocket(0)`), announces an
 *   ephemeral NSD service ([NsdAnnouncer]), and accepts exactly one
 *   rival — a second connection is refused (one rival per room,
 *   docs/tasks/T33.md point 3);
 * - **join**: NSD browse + resolve, or the manual `ip:port` path
 *   (AC-3); no subnet scanning, ever (out-of-scope clause);
 * - **pairing**: [RoomPairing] — certificate exchange, in-person
 *   fingerprint confirmation and TLS upgrade before any game data;
 * - **bounds**: bounded connect and pairing phases, one rival, and a
 *   full idempotent [cancel] that closes the listener, the NSD
 *   registration, the sockets, the gate and the watcher (AC-3: after
 *   closing, the room stops being announced).
 *
 * Every attempt owns an [Attempt] token: a retry (the recoverable
 * error of AC-2) starts a fresh token and releases the previous one,
 * so a stale thread from an old attempt can never deliver into the
 * new one. The class touches no Android API directly — [NsdService],
 * [LocalNetworkProbe] and [NetworkWatcher] are injectable seams — so
 * the JVM tests drive the real sockets, the real pairing and the real
 * TLS on localhost; only the three adapters below need a device.
 */
class AndroidLanTransport(
    private val nsd: NsdService,
    private val networkProbe: LocalNetworkProbe,
    private val networkWatcher: NetworkWatcher,
    private val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    /** Bound of the in-person pairing gate (testability knob). */
    private val pairingTimeoutMillis: Long = RoomPairing.DEFAULT_TIMEOUT_MILLIS,
    /**
     * The room certificate factory, called once per attempt (testability
     * seam, like [pairingTimeoutMillis]): the default generates a fresh
     * RSA-2048 certificate, exactly as before. Tests may inject a
     * pre-generated or deliberately slow factory to control the timing
     * of the key generation relative to the bounded pairing window.
     */
    private val certificateFactory: () -> RoomCertificate = { RoomCertificate.generate() },
) : LanTransport {

    /** One room attempt: hosting, discovery or a manual join. */
    private inner class Attempt {
        val cancelled = AtomicBoolean(false)
        var serverSocket: ServerSocket? = null
        var pairingSocket: Socket? = null
        var pairingGate: PairingGate? = null
        var serverThread: Thread? = null
        var joinThread: Thread? = null

        /**
         * The NSD announcer of the attempt (host and join): stopped on
         * cancel so the room stops being announced (AC-3) and the
         * browse registration is released (point 3).
         */
        var announcer: NsdAnnouncer? = null
    }

    private var listener: LanTransportListener? = null
    private val lock = Any()
    private var attempt: Attempt? = null

    override fun setListener(listener: LanTransportListener) {
        synchronized(lock) { this.listener = listener }
    }

    // ----------------------------------------------------------------
    // Host.
    // ----------------------------------------------------------------

    override fun host() {
        val current = startAttempt()
        // The host generates its certificate before hosting: the bounded
        // pairing window of the joiner must never wait for a key
        // generation (issue #103). The joiner does the same before
        // connecting (see connectAndPair).
        val certificate = certificateFactory()
        val thread = thread("duel-lan-host") { hostLoop(current, certificate) }
        synchronized(lock) { current.serverThread = thread }
        thread.start()
    }

    private fun hostLoop(current: Attempt, certificate: RoomCertificate) {
        if (!networkProbe.isLocalNetworkAvailable()) {
            deliver(current) { it.onHostingFailed(REASON_NO_LOCAL_NETWORK) }
            return
        }
        val server = try {
            ServerSocket(0).apply { reuseAddress = true }
        } catch (_: IOException) {
            deliver(current) { it.onHostingFailed(REASON_BIND_FAILED) }
            return
        }
        val manualAddress = try {
            localManualAddress(server.localPort)
        } catch (_: IOException) {
            closeQuietly(server)
            deliver(current) { it.onHostingFailed(REASON_NO_LOCAL_NETWORK) }
            return
        }
        synchronized(lock) {
            if (!isActive(current)) {
                closeQuietly(server)
                return
            }
            current.serverSocket = server
        }
        networkWatcher.watch {
            if (isActive(current)) {
                deliver(current) { it.onConnectionLost(REASON_NETWORK_LOST) }
                cancel()
            }
        }
        val announcer = NsdAnnouncer(nsd)
        synchronized(lock) {
            if (!isActive(current)) {
                announcer.stop()
                return
            }
            current.announcer = announcer
        }
        announcer.announce(
            server.localPort,
            onAnnounced = { _, _ ->
                if (!isActive(current)) {
                    announcer.stop()
                    return@announce
                }
                deliver(current) {
                    it.onHosting(manualAddress.toString(), certificate.fingerprint, discoveryBlocked = false)
                }
            },
            onFailed = {
                if (!isActive(current)) {
                    announcer.stop()
                    return@announce
                }
                // Discovery blocked but local connectivity available:
                // the room keeps listening and the manual path works
                // (AC-3) — the flag tells the UI to explain it.
                deliver(current) {
                    it.onHosting(manualAddress.toString(), certificate.fingerprint, discoveryBlocked = true)
                }
            },
        )
        awaitRival(current, server, certificate)
    }

    /** Accepts the single rival and runs its pairing; extra peers are refused. */
    private fun awaitRival(current: Attempt, server: ServerSocket, certificate: RoomCertificate) {
        while (!current.cancelled.get()) {
            val peer = try {
                server.accept()
            } catch (_: IOException) {
                return // cancelled or the listener closed: the room ends
            }
            if (!isActive(current)) {
                closeQuietly(peer)
                return
            }
            val first = synchronized(lock) {
                if (current.pairingSocket != null) false
                else {
                    current.pairingSocket = peer
                    true
                }
            }
            if (!first) {
                // One rival per room (point 3): later connections are
                // refused while the room is pairing.
                closeQuietly(peer)
                continue
            }
            // The listener socket closes with the first rival: the
            // room is no longer discoverable for a second joiner,
            // which surfaces as a recoverable «host-unavailable».
            closeQuietly(server)
            runPairing(current, peer, certificate, isServer = true)
            return
        }
    }

    // ----------------------------------------------------------------
    // Join (NSD discovery and the manual path).
    // ----------------------------------------------------------------

    override fun discover() {
        val current = startAttempt()
        val thread = thread("duel-lan-discover") { discoverLoop(current) }
        synchronized(lock) { current.joinThread = thread }
        thread.start()
    }

    private fun discoverLoop(current: Attempt) {
        if (!networkProbe.isLocalNetworkAvailable()) {
            deliver(current) { it.onConnectionFailed(REASON_NO_LOCAL_NETWORK) }
            return
        }
        deliver(current) { it.onDiscovering() }
        networkWatcher.watch {
            if (isActive(current)) {
                deliver(current) { it.onConnectionLost(REASON_NETWORK_LOST) }
                cancel()
            }
        }
        val announcer = NsdAnnouncer(nsd)
        synchronized(lock) {
            if (!isActive(current)) {
                announcer.stop()
                return
            }
            current.announcer = announcer
        }
        var blockedReported = false
        announcer.browse(
            onServiceAdded = { serviceName ->
                if (!isActive(current)) return@browse
                announcer.resolve(
                    serviceName,
                    onResolved = { host, port ->
                        if (isActive(current)) connectAndPair(current, host, port)
                    },
                    onFailed = {
                        if (isActive(current) && !blockedReported) {
                            blockedReported = true
                            deliver(current) { it.onDiscoveryBlocked() }
                        }
                    },
                )
            },
            onServiceLost = {},
        )
    }

    override fun joinManual(address: ManualAddress) {
        val current = startAttempt()
        val thread = thread("duel-lan-join") {
            if (!networkProbe.isLocalNetworkAvailable()) {
                deliver(current) { it.onConnectionFailed(REASON_NO_LOCAL_NETWORK) }
                return@thread
            }
            networkWatcher.watch {
                if (isActive(current)) {
                    deliver(current) { it.onConnectionLost(REASON_NETWORK_LOST) }
                    cancel()
                }
            }
            connectAndPair(current, address.host, address.port)
        }
        synchronized(lock) { current.joinThread = thread }
        thread.start()
    }

    /** Connects to `host:port`, bounds the connect and runs the pairing. */
    private fun connectAndPair(current: Attempt, host: String, port: Int) {
        val socket = Socket()
        synchronized(lock) {
            if (!isActive(current)) {
                closeQuietly(socket)
                return
            }
            current.pairingSocket = socket
        }
        // The joiner generates its certificate BEFORE connecting
        // (issue #103): the host's bounded read of our DER (RoomPairing
        // sets soTimeout = pairingTimeoutMillis before the exchange) is
        // the only clock-bound step the joiner can stall, and an
        // RSA-2048 key generation is load-dependent — generating it
        // after the connect put it INSIDE the host's window: a slow
        // key generation made the host time out with «pairing-timeout»
        // while both phones were healthy (the CI flake of issue #103,
        // and a real failure mode on slow devices with the 10 s
        // default). Generating it before the connect keeps every step
        // inside the window event-driven, symmetric with the host.
        val certificate = certificateFactory()
        try {
            socket.connect(InetSocketAddress(host, port), connectTimeoutMillis)
        } catch (_: SocketTimeoutException) {
            failConnect(current, socket, REASON_HOST_UNAVAILABLE)
            return
        } catch (_: ConnectException) {
            failConnect(current, socket, REASON_HOST_UNAVAILABLE)
            return
        } catch (_: IOException) {
            failConnect(current, socket, REASON_HOST_UNAVAILABLE)
            return
        }
        runPairing(current, socket, certificate, isServer = false)
    }

    private fun failConnect(current: Attempt, socket: Socket, reason: String) {
        closeQuietly(socket)
        synchronized(lock) {
            if (current.pairingSocket === socket) current.pairingSocket = null
        }
        deliver(current) { it.onConnectionFailed(reason) }
    }

    // ----------------------------------------------------------------
    // Pairing and the gate.
    // ----------------------------------------------------------------

    /** Runs the verified pairing on the calling thread; delivers the channel. */
    private fun runPairing(current: Attempt, socket: Socket, certificate: RoomCertificate, isServer: Boolean) {
        val gate = PairingGate()
        synchronized(lock) {
            if (!isActive(current)) {
                gate.reject()
                closeQuietly(socket)
                return
            }
            current.pairingGate = gate
        }
        val result = RoomPairing(socket, isServer, certificate, pairingTimeoutMillis).run(gate) { selfFp, peerFp ->
            deliver(current) { it.onPairingReady(selfFp, peerFp) }
        }
        synchronized(lock) {
            if (current.pairingGate === gate) current.pairingGate = null
        }
        if (!isActive(current)) {
            closeQuietly(socket)
            return
        }
        val channel = result.channel
        if (channel == null) {
            closeQuietly(socket)
            deliver(current) { it.onConnectionFailed(result.failureReason ?: RoomPairing.REASON_PAIRING_FAILED) }
            return
        }
        synchronized(lock) {
            if (current.pairingSocket === socket) current.pairingSocket = null
        }
        deliver(current) { it.onRoomChannel(channel) }
    }

    override fun confirmPairing() {
        synchronized(lock) { attempt?.pairingGate?.confirm() }
    }

    override fun rejectPairing() {
        // The user rejected the pairing in person: the attempt winds
        // down — the gate releases the handshake, the sockets and the
        // announcement stop (AC-2: a recoverable error, never a dead
        // end). The ViewModel reports the rejection itself.
        cancel()
    }

    // ----------------------------------------------------------------
    // Cancellation (idempotent, restartable).
    // ----------------------------------------------------------------

    override fun cancel() {
        val current = synchronized(lock) {
            val currentAttempt = attempt ?: run {
                networkWatcher.unwatch()
                return
            }
            currentAttempt.cancelled.set(true)
            currentAttempt
        }
        // Released outside the lock: closing a socket blocked in
        // accept/read never holds the transport lock.
        current.serverSocket?.let { closeQuietly(it) }
        current.pairingSocket?.let { closeQuietly(it) }
        current.pairingGate?.reject() // a blocked handshake wakes as a rejection
        current.announcer?.stop() // AC-3: the room stops being announced
        current.serverThread?.interrupt()
        current.joinThread?.interrupt()
        networkWatcher.unwatch()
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
        a.serverSocket?.let { closeQuietly(it) }
        a.serverSocket = null
        a.pairingSocket?.let { closeQuietly(it) }
        a.pairingSocket = null
        a.pairingGate?.reject()
        a.pairingGate = null
        // AC-3: the room stops being announced — the NSD registration
        // (and the browse) is released with the attempt.
        a.announcer?.stop()
        a.announcer = null
    }

    /** True while [a] is the live, non-cancelled attempt. */
    private fun isActive(a: Attempt): Boolean =
        synchronized(lock) { attempt === a && !a.cancelled.get() }

    /** Delivers [block] to the listener only while [a] is live. */
    private fun deliver(a: Attempt, block: (LanTransportListener) -> Unit) {
        val currentListener = synchronized(lock) { listener } ?: return
        if (isActive(a)) block(currentListener)
    }

    /**
     * The manual address of the room: the first site-local IPv4 of the
     * device and the dynamic port. No subnet is scanned (the
     * out-of-scope clause of the issue).
     */
    private fun localManualAddress(port: Int): ManualAddress {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces.hasMoreElements()) {
            val networkInterface = interfaces.nextElement()
            if (!networkInterface.isUp || networkInterface.isLoopback) continue
            val addresses = networkInterface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address is Inet4Address && !address.isLoopbackAddress &&
                    address.isSiteLocalAddress
                ) {
                    val hostAddress = address.hostAddress ?: continue
                    return ManualAddress(hostAddress, port)
                }
            }
        }
        throw IOException("no site-local IPv4 address available")
    }

    private fun thread(name: String, body: () -> Unit): Thread = Thread(body, name).apply { isDaemon = true }

    /** Closes a socket without throwing: the cleanup paths never fail. */
    private fun closeQuietly(closeable: java.io.Closeable?) {
        if (closeable != null) runCatching { closeable.close() }
    }

    private companion object {

        /** The connect phase is bounded (point 3 of the sheet). */
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Int = 10_000

        const val REASON_NO_LOCAL_NETWORK: String = "no-local-network"
        const val REASON_HOST_UNAVAILABLE: String = "host-unavailable"
        const val REASON_NETWORK_LOST: String = "network-lost"
        const val REASON_BIND_FAILED: String = "bind-failed"
    }
}

// ------------------------------------------------------------------
// The Android adapters of the seams (the only Android API touchpoints
// of the transport; everything above stays JVM-testable).
// ------------------------------------------------------------------

/**
 * The local-network check of docs/DUELS.md via [ConnectivityManager]:
 * the room only opens on a local (WiFi or Ethernet) network and never
 * depends on the Internet (the INTERNET permission is a socket
 * permission, not an Internet dependency). Uses the install-time
 * ACCESS_NETWORK_STATE permission — no runtime prompt, and no prompt
 * ever happens before the user selects the duel mode (docs/tasks/T33.md
 * point 2).
 */
class AndroidLocalNetworkProbe(private val context: Context) : LocalNetworkProbe {

    override fun isLocalNetworkAvailable(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}

/**
 * The [NetworkWatcher] over a [ConnectivityManager] callback: the room
 * watches the default network while it is open; a lost network cancels
 * the transport and reports the recoverable «network-lost» error
 * (docs/tasks/T33.md point 3).
 */
class AndroidNetworkWatcher(private val context: Context) : NetworkWatcher {

    private var callback: ConnectivityManager.NetworkCallback? = null

    override fun watch(onLocalNetworkLost: () -> Unit) {
        unwatch()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                onLocalNetworkLost()
            }
        }
        runCatching {
            manager.registerDefaultNetworkCallback(networkCallback)
            callback = networkCallback
        }
    }

    override fun unwatch() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val networkCallback = callback
        callback = null
        if (manager != null && networkCallback != null) {
            runCatching { manager.unregisterNetworkCallback(networkCallback) }
        }
    }
}