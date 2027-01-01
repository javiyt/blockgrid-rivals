package dev.javiyt.blockgridrivals.app.duel.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.util.UUID

/**
 * The NSD/DNS-SD seam of docs/tasks/T33.md point 1: «announce an NSD
 * service with a dynamic port and an ephemeral name. Resolve it».
 *
 * The interface mirrors the four NsdManager operations the room needs
 * (register, unregister, resolve, browse) with plain types, so the
 * announcer logic below is tested on the JVM with a fake and the
 * Android wrapper is a thin adapter (the `:app` boundary of
 * docs/ARCHITECTURE.md: Android API stays in `:app`, and the room
 * logic stays testable without radios).
 */
interface NsdService {

    /**
     * Registers [serviceName] of [serviceType] on [port] for
     * announcement. [listener] learns the outcome; a registration
     * failure (including a name conflict already on the network) is
     * reported so the announcer can retry with a fresh ephemeral name.
     */
    fun registerAnnouncement(
        serviceType: String,
        serviceName: String,
        port: Int,
        listener: AnnouncementListener,
    )

    /** Stops announcing [serviceName]; idempotent and safe after [shutdown]. */
    fun unregisterAnnouncement(serviceType: String, serviceName: String)

    /** Resolves [serviceName] to the current `host:port` of its provider. */
    fun resolve(serviceType: String, serviceName: String, listener: ResolveListener)

    /** Browses for the available services of [serviceType]. */
    fun browse(serviceType: String, listener: BrowseListener)

    /** Releases every registration and listener (idempotent). */
    fun shutdown()
}

/** Outcome of an announcement registration. */
interface AnnouncementListener {

    /** The service is announced on the network. */
    fun onAnnounced()

    /**
     * The registration failed. [nameConflict] hints that the ephemeral
     * name is already taken (the announcer retries with a new name);
     * any other failure ends the announcement.
     */
    fun onRegisterFailed(nameConflict: Boolean)
}

/** Outcome of a service resolution. */
interface ResolveListener {

    /** The provider of the service is reachable at `host:port`. */
    fun onResolved(host: String, port: Int)

    /** The service could not be resolved (vanished or unreachable). */
    fun onResolveFailed()
}

/** Lifecycle of the browsed services of one type. */
interface BrowseListener {

    /** A service of the type appeared. */
    fun onServiceAdded(serviceName: String)

    /** A previously announced service disappeared. */
    fun onServiceLost(serviceName: String)
}

/**
 * The ephemeral announcement logic of docs/tasks/T33.md point 1, on
 * top of the [NsdService] seam: a `duel-<random>` name (never a
 * personal name or a permanent address), a dynamic port, retry with a
 * fresh name on conflict and a full stop on exit — «Do not keep a
 * permanent discovery service» (docs/DUELS.md) and «After closing,
 * the room stops being announced» (AC-3).
 *
 * Pure logic: the JVM tests drive it with a fake [NsdService]; the
 * Android adapter below is the only NsdManager touchpoint.
 */
class NsdAnnouncer(
    private val nsd: NsdService,
    private val serviceType: String = SERVICE_TYPE,
    private val maxNameAttempts: Int = MAX_NAME_ATTEMPTS,
) {

    private var announcedName: String? = null
    private var stopped = false

    /** The service type of the duel rooms (documented in MANUAL-TESTS). */
    companion object {
        const val SERVICE_TYPE: String = "_blockgrid._tcp."
        const val MAX_NAME_ATTEMPTS: Int = 3
    }

    /**
     * Announces the room on [port] with a fresh ephemeral name;
     * [onAnnounced] receives the final `name` and [port],
     * [onFailed] runs when the announcement could not start (all
     * attempts conflicted or the registration failed).
     */
    fun announce(port: Int, onAnnounced: (name: String, port: Int) -> Unit, onFailed: () -> Unit) {
        if (stopped) {
            onFailed()
            return
        }
        attemptAnnouncement(port, 1, onAnnounced, onFailed)
    }

    private fun attemptAnnouncement(
        port: Int,
        attempt: Int,
        onAnnounced: (name: String, port: Int) -> Unit,
        onFailed: () -> Unit,
    ) {
        if (stopped) {
            onFailed()
            return
        }
        val name = ephemeralName()
        nsd.registerAnnouncement(
            serviceType,
            name,
            port,
            object : AnnouncementListener {
                override fun onAnnounced() {
                    if (stopped) {
                        nsd.unregisterAnnouncement(serviceType, name)
                        return
                    }
                    announcedName = name
                    onAnnounced(name, port)
                }

                override fun onRegisterFailed(nameConflict: Boolean) {
                    if (stopped) return
                    if (nameConflict && attempt < maxNameAttempts) {
                        // A name conflict is recoverable with a fresh
                        // ephemeral name; anything else ends the room's
                        // announcement (the caller reports a recoverable
                        // error — AC-2).
                        attemptAnnouncement(port, attempt + 1, onAnnounced, onFailed)
                    } else {
                        onFailed()
                    }
                }
            },
        )
    }

    /** Resolves a discovered service; failure is reported, never thrown. */
    fun resolve(serviceName: String, onResolved: (host: String, port: Int) -> Unit, onFailed: () -> Unit) {
        if (stopped) {
            onFailed()
            return
        }
        nsd.resolve(
            serviceType,
            serviceName,
            object : ResolveListener {
                override fun onResolved(host: String, port: Int) {
                    if (!stopped) onResolved(host, port)
                }

                override fun onResolveFailed() {
                    if (!stopped) onFailed()
                }
            },
        )
    }

    /** Browses for rooms; the listener stops receiving events after [stop]. */
    fun browse(onServiceAdded: (String) -> Unit, onServiceLost: (String) -> Unit) {
        if (stopped) return
        nsd.browse(
            serviceType,
            object : BrowseListener {
                override fun onServiceAdded(serviceName: String) {
                    if (!stopped) onServiceAdded(serviceName)
                }

                override fun onServiceLost(serviceName: String) {
                    if (!stopped) onServiceLost(serviceName)
                }
            },
        )
    }

    /**
     * Stops the announcement and releases the service (AC-3: «After
     * closing, the room stops being announced»). Idempotent: the room
     * exit, the rejection and the cleanup paths all call it and a
     * second call never double-frees.
     */
    fun stop() {
        if (stopped) return
        stopped = true
        announcedName?.let { nsd.unregisterAnnouncement(serviceType, it) }
        announcedName = null
        nsd.shutdown()
    }

    /** A fresh ephemeral name: `duel-` plus 12 random hex characters. */
    private fun ephemeralName(): String =
        "duel-" + UUID.randomUUID().toString().replace("-", "").take(12)
}

/**
 * The Android adapter of [NsdService] over [NsdManager] (the official
 * NSD API, docs/DUELS.md «Official references»). The only place of
 * `:app` that touches `android.net.nsd`; the announcer logic above
 * stays pure and JVM-testable.
 *
 * Android exposes no dedicated «name conflict» error code, so every
 * registration failure is reported with a conflict hint — the
 * announcer retries with a fresh ephemeral name (bounded) and then
 * gives up, which maps to the recoverable error of AC-2.
 */
class AndroidNsdService(private val context: Context) : NsdService {

    private val manager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager

    /** The live registrations, by service name (shutdown releases them). */
    private val registrations = mutableMapOf<String, Pair<NsdServiceInfo, NsdManager.RegistrationListener>>()

    /** The live discovery listener (stopped on shutdown). */
    private var discoveryListener: Pair<String, NsdManager.DiscoveryListener>? = null

    override fun registerAnnouncement(
        serviceType: String,
        serviceName: String,
        port: Int,
        listener: AnnouncementListener,
    ) {
        val manager = manager
        if (manager == null) {
            listener.onRegisterFailed(nameConflict = false)
            return
        }
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = serviceType
            this.port = port
        }
        val registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                listener.onAnnounced()
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                // Android exposes no dedicated name-conflict code;
                // every failure hints a conflict so the announcer
                // retries with a fresh ephemeral name (bounded).
                listener.onRegisterFailed(nameConflict = true)
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        runCatching {
            manager.registerService(info, 0, registrationListener)
            registrations[serviceName] = info to registrationListener
        }.onFailure {
            listener.onRegisterFailed(nameConflict = false)
        }
    }

    override fun unregisterAnnouncement(serviceType: String, serviceName: String) {
        val manager = manager ?: return
        val (info, listener) = registrations.remove(serviceName) ?: return
        runCatching { manager.unregisterService(listener) }
        // `info` keys the registration on the platform side; dropping
        // both references releases it (AC-3: the room stops being
        // announced after closing).
        check(info.serviceName == serviceName)
    }

    override fun resolve(serviceType: String, serviceName: String, listener: ResolveListener) {
        val manager = manager
        if (manager == null) {
            listener.onResolveFailed()
            return
        }
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = serviceType
        }
        runCatching {
            manager.resolveService(
                info,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) =
                        listener.onResolveFailed()

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host?.hostAddress
                        if (host == null) {
                            listener.onResolveFailed()
                        } else {
                            listener.onResolved(host, info.port)
                        }
                    }
                },
            )
        }.onFailure { listener.onResolveFailed() }
    }

    override fun browse(serviceType: String, listener: BrowseListener) {
        val manager = manager ?: return
        stopDiscovery()
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onServiceFound(info: NsdServiceInfo) =
                listener.onServiceAdded(info.serviceName)

            override fun onServiceLost(info: NsdServiceInfo) =
                listener.onServiceLost(info.serviceName)

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        runCatching {
            manager.discoverServices(serviceType, 0, discovery)
            discoveryListener = serviceType to discovery
        }
    }

    override fun shutdown() {
        val manager = manager ?: return
        // «Do not keep a permanent discovery service» (docs/DUELS.md):
        // every registration and the browse stop when the room closes.
        registrations.values.forEach { (_, registrationListener) ->
            runCatching { manager.unregisterService(registrationListener) }
        }
        registrations.clear()
        discoveryListener?.let { (type, discovery) ->
            runCatching { manager.stopServiceDiscovery(discovery) }
        }
        discoveryListener = null
    }

    private fun stopDiscovery() {
        val manager = manager ?: return
        discoveryListener?.let { (_, discovery) ->
            runCatching { manager.stopServiceDiscovery(discovery) }
        }
        discoveryListener = null
    }
}