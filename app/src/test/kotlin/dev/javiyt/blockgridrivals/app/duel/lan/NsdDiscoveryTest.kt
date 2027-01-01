package dev.javiyt.blockgridrivals.app.duel.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The ephemeral announcement logic of docs/tasks/T33.md point 1 on
 * the [NsdService] seam: a `duel-<random>` name, a dynamic port, a
 * bounded retry on name conflict and — the AC-3 invariant — a full
 * stop that unregisters the room and shuts the service down, so
 * «after closing, the room stops being announced».
 */
class NsdDiscoveryTest {

    @Test
    fun announceSucceedsWithAnEphemeralNameAndThePort() {
        val nsd = FakeNsdService()
        val announcer = NsdAnnouncer(nsd)
        val announced = CountDownLatch(1)
        val name = AtomicReference<String>()
        val port = AtomicInteger(-1)
        announcer.announce(
            45678,
            onAnnounced = { n, p ->
                name.set(n)
                port.set(p)
                announced.countDown()
            },
            onFailed = { },
        )
        assertTrue(announced.await(5, TimeUnit.SECONDS))
        assertEquals(45678, port.get())
        assertTrue("The name must be ephemeral: ${name.get()}", name.get().startsWith("duel-"))
        assertEquals(1, nsd.registrations.size)
        assertEquals(name.get(), nsd.registrations.first().name)
    }

    @Test
    fun nameConflictRetriesWithAFreshName() {
        val nsd = FakeNsdService().apply { conflictCount = 2 }
        val announcer = NsdAnnouncer(nsd)
        val announced = CountDownLatch(1)
        announcer.announce(
            9000,
            onAnnounced = { _, _ -> announced.countDown() },
            onFailed = { },
        )
        assertTrue("The announcer must recover from the conflict", announced.await(5, TimeUnit.SECONDS))
        assertEquals("Every attempt registers a name", 3, nsd.attemptCount())
        assertEquals("Only the last attempt succeeds", 1, nsd.registrations.size)
        val names = nsd.attemptNames.toList()
        assertEquals("The retry must use fresh ephemeral names", names.size, names.toSet().size)
        assertTrue(names.all { it.startsWith("duel-") })
    }

    @Test
    fun exhaustedConflictsFailTheAnnouncement() {
        val nsd = FakeNsdService().apply { conflictCount = Int.MAX_VALUE }
        val announcer = NsdAnnouncer(nsd, maxNameAttempts = 3)
        val failed = CountDownLatch(1)
        announcer.announce(
            9000,
            onAnnounced = { _, _ -> },
            onFailed = { failed.countDown() },
        )
        assertTrue("Bounded conflicts must end the announcement", failed.await(5, TimeUnit.SECONDS))
        assertEquals("The retry is bounded by MAX_NAME_ATTEMPTS", 3, nsd.attemptCount())
        assertEquals(0, nsd.registrations.size) // no success registered
    }

    @Test
    fun nonConflictFailureEndsTheAnnouncementAtOnce() {
        val nsd = FakeNsdService().apply {
            alwaysFail = true
            failWithConflict = false
        }
        val announcer = NsdAnnouncer(nsd)
        val failed = CountDownLatch(1)
        announcer.announce(
            9000,
            onAnnounced = { _, _ -> },
            onFailed = { failed.countDown() },
        )
        assertTrue(failed.await(5, TimeUnit.SECONDS))
        assertEquals("A non-conflict failure must not retry", 1, nsd.attemptCount())
    }

    @Test
    fun stopUnregistersAndShutsDownAfterAnnounce() {
        // AC-3: after closing, the room stops being announced.
        val nsd = FakeNsdService()
        val announcer = NsdAnnouncer(nsd)
        announcer.announce(
            9000,
            onAnnounced = { _, _ -> },
            onFailed = { },
        )
        announcer.stop()
        assertEquals(listOf(nsd.firstName()), nsd.unregistered.toList())
        assertEquals(1, nsd.shutdownCount)
    }

    @Test
    fun stopIsIdempotentAndBlocksLaterAnnounce() {
        val nsd = FakeNsdService()
        val announcer = NsdAnnouncer(nsd)
        announcer.stop()
        announcer.stop() // idempotent: never double-frees
        assertEquals(1, nsd.shutdownCount)
        val failed = CountDownLatch(1)
        announcer.announce(
            9000,
            onAnnounced = { _, _ -> },
            onFailed = { failed.countDown() },
        )
        assertTrue("announce after stop must fail, never register", failed.await(5, TimeUnit.SECONDS))
        assertEquals(0, nsd.registrations.size)
    }

    @Test
    fun lateAnnouncementAfterStopUnregistersTheName() {
        // The race guard: the registration answers after the room
        // closed — the announcer must release it immediately, the room
        // never stays announced (AC-3).
        val nsd = FakeNsdService().apply { manualRegistration = true }
        val announcer = NsdAnnouncer(nsd)
        announcer.announce(
            9000,
            onAnnounced = { _, _ -> },
            onFailed = { },
        )
        announcer.stop()
        nsd.deliverAnnounced() // the stale callback arrives after stop
        assertEquals("A late announcement must be unregistered at once", 1, nsd.unregistered.size)
        assertEquals(nsd.pendingName(), nsd.unregistered.first())
    }

    @Test
    fun resolveFailureIsReportedNeverThrown() {
        val nsd = FakeNsdService() // resolvedHost == null → resolve fails
        val announcer = NsdAnnouncer(nsd)
        val failed = CountDownLatch(1)
        announcer.resolve(
            "duel-x",
            onResolved = { _, _ -> },
            onFailed = { failed.countDown() },
        )
        assertTrue(failed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun resolveSuccessDeliversHostAndPort() {
        val nsd = FakeNsdService().apply {
            resolvedHost = "10.0.2.15"
            resolvedPort = 45678
        }
        val announcer = NsdAnnouncer(nsd)
        val resolved = CountDownLatch(1)
        val host = AtomicReference<String>()
        val port = AtomicInteger(-1)
        announcer.resolve(
            "duel-x",
            onResolved = { h, p ->
                host.set(h)
                port.set(p)
                resolved.countDown()
            },
            onFailed = { },
        )
        assertTrue(resolved.await(5, TimeUnit.SECONDS))
        assertEquals("10.0.2.15", host.get())
        assertEquals(45678, port.get())
    }

    @Test
    fun browseEventsPassThroughAndStopAfterStop() {
        val nsd = FakeNsdService()
        val announcer = NsdAnnouncer(nsd)
        val added = AtomicReference<String>()
        announcer.browse(
            onServiceAdded = { added.set(it) },
            onServiceLost = { },
        )
        nsd.browseListener!!.onServiceAdded("duel-room")
        assertEquals("duel-room", added.get())
        announcer.stop()
        // After stop the browse listener is released: a stale event
        // must not reach the room (the transport shuts the browse down).
        nsd.browseListener!!.onServiceAdded("duel-stale")
        assertEquals("duel-room", added.get())
    }

    @Test
    fun serviceTypeIsTheDocumentedDuelType() {
        assertEquals("_blockgrid._tcp.", NsdAnnouncer.SERVICE_TYPE)
        assertEquals(3, NsdAnnouncer.MAX_NAME_ATTEMPTS)
    }

    @Test
    fun namesAreRandomPerAnnouncer() {
        val a = FakeNsdService()
        val b = FakeNsdService()
        NsdAnnouncer(a).announce(9000, onAnnounced = { _, _ -> }, onFailed = { })
        NsdAnnouncer(b).announce(9000, onAnnounced = { _, _ -> }, onFailed = { })
        assertNotEquals(a.firstName(), b.firstName())
    }
}