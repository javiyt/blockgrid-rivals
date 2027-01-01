package dev.javiyt.blockgridrivals.app.duel.lan

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The fake [NsdService] of the JVM tests: records every registration
 * (the transport tests read the dynamic port from it) and delivers the
 * listener callbacks either synchronously (the default) or manually
 * (the race tests). It is test-only code — production goes through
 * [AndroidNsdService].
 */
class FakeNsdService : NsdService {

    /** One announcement registration: the ephemeral name and the dynamic port. */
    data class Registration(val name: String, val port: Int)

    /** Every registration the announcer made, in order (retry attempts included). */
    val registrations = CopyOnWriteArrayList<Registration>()

    /** Every name unregistered (AC-3: after closing, no announcement). */
    val unregistered = CopyOnWriteArrayList<String>()

    /** How many [shutdown] calls ran (idempotence check). */
    @Volatile
    var shutdownCount: Int = 0
        private set

    // -- registration behaviour --------------------------------------

    /**
     * When true, the first [conflictCount] registrations fail with a
     * name conflict and the rest succeed (the retry path). When
     * [alwaysFail] is true, every registration fails instead.
     */
    @Volatile
    var conflictCount: Int = 0

    @Volatile
    var alwaysFail: Boolean = false

    @Volatile
    var failWithConflict: Boolean = true

    /**
     * When true, registrations do not answer: the test delivers the
     * outcome through [deliverAnnounced]/[deliverRegisterFailed]
     * (the late-callback races).
     */
    @Volatile
    var manualRegistration: Boolean = false

    private val pendingAnnouncementListeners = CopyOnWriteArrayList<PendingAnnouncement>()

    /** Every registration attempt, including the failed ones. */
    private val attempts = java.util.concurrent.atomic.AtomicInteger(0)

    /** Every attempted name, in order (the conflict-retry assertions). */
    val attemptNames = CopyOnWriteArrayList<String>()

    private class PendingAnnouncement(val name: String, val listener: AnnouncementListener)

    // -- resolve behaviour --------------------------------------------

    /** When set, resolves answer with this host/port; otherwise they fail. */
    @Volatile
    var resolvedHost: String? = null

    @Volatile
    var resolvedPort: Int = -1

    // -- browse behaviour ----------------------------------------------

    /** The live browse listener (one browse per transport attempt). */
    @Volatile
    var browseListener: BrowseListener? = null

    override fun registerAnnouncement(
        serviceType: String,
        serviceName: String,
        port: Int,
        listener: AnnouncementListener,
    ) {
        if (manualRegistration) {
            pendingAnnouncementListeners += PendingAnnouncement(serviceName, listener)
            return
        }
        val attempt = attempts.incrementAndGet()
        attemptNames += serviceName
        if (alwaysFail) {
            listener.onRegisterFailed(nameConflict = failWithConflict)
            return
        }
        if (attempt <= conflictCount) {
            // The first [conflictCount] attempts fail with a name
            // conflict: the announcer retries with a fresh ephemeral
            // name (the retry path of NsdAnnouncer).
            listener.onRegisterFailed(nameConflict = true)
            return
        }
        registrations += Registration(serviceName, port)
        listener.onAnnounced()
    }

    override fun unregisterAnnouncement(serviceType: String, serviceName: String) {
        unregistered += serviceName
    }

    override fun resolve(serviceType: String, serviceName: String, listener: ResolveListener) {
        val host = resolvedHost
        if (host == null || resolvedPort <= 0) {
            listener.onResolveFailed()
        } else {
            listener.onResolved(host, resolvedPort)
        }
    }

    override fun browse(serviceType: String, listener: BrowseListener) {
        browseListener = listener
    }

    override fun shutdown() {
        shutdownCount++
    }

    // -- test-side delivery -------------------------------------------

    /** Delivers a successful announcement to the pending manual registration. */
    fun deliverAnnounced() {
        pendingAnnouncementListeners.getOrNull(0)?.listener?.onAnnounced()
    }

    /** Delivers a registration failure to the pending manual registration. */
    fun deliverRegisterFailed(nameConflict: Boolean) {
        pendingAnnouncementListeners.getOrNull(0)?.listener?.onRegisterFailed(nameConflict)
    }

    /** The name of the first pending manual registration (race tests). */
    fun pendingName(): String? = pendingAnnouncementListeners.getOrNull(0)?.name

    /** The first registration's port, or -1 when nothing was registered. */
    fun firstPort(): Int = registrations.firstOrNull()?.port ?: -1

    /** The first registration's name, or null. */
    fun firstName(): String? = registrations.firstOrNull()?.name

    /** Every registration attempt, including the failed ones. */
    fun attemptCount(): Int = attempts.get()
}