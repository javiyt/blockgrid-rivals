package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.app.save.SaveSchema
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Criteria of docs/tasks/T20.md (issue #20) for the stamp calendar
 * model, headless and fully deterministic: every date enters the store
 * as a value (no clock reading, the norm of AGENTS.md), so the tests
 * use reproducible epoch days.
 *
 * - AC-1: one stamp per date — two victories on the same day add one
 *   stamp, and a skipped day keeps the prior stamps (no penalty).
 * - AC-3: restore is a union — reopening with a document that already
 *   holds the stamps changes nothing and the result never shrinks.
 * - The observable list is sorted ascending and deduplicated, which is
 *   what the codec and the validator rely on.
 * - The retention policy keeps the most recent [SaveSchema.MAX_STAMPS]
 *   stamps: the store trims what it is handed, never guessing.
 */
class StampStoreTest {

    @Test
    fun `two victories on the same day add one stamp`() {
        // AC-1: recording the same date twice is idempotent.
        val store = StampStore()
        val date = LocalDate.of(2025, 6, 15)

        store.recordDailyVictory(date)
        store.recordDailyVictory(date)

        assertEquals(listOf(date.toEpochDay()), store.stamps.value)
        assertTrue(store.isStamped(date))
    }

    @Test
    fun `stamps are sorted ascending and deduplicated`() {
        // The calendar order of the store is the order the codec writes
        // and the validator accepts: ascending, unique.
        val store = StampStore()

        store.recordDailyVictory(LocalDate.ofEpochDay(5))
        store.recordDailyVictory(LocalDate.ofEpochDay(2))
        store.recordDailyVictory(LocalDate.ofEpochDay(5)) // duplicate

        assertEquals(listOf(2L, 5L), store.stamps.value)
    }

    @Test
    fun `a skipped day keeps the prior stamps`() {
        // AC-1: no penalty for missing a day — the store never invents
        // nor removes stamps by itself; only victories add stamps.
        val store = StampStore()
        val dayOne = LocalDate.ofEpochDay(100)

        store.recordDailyVictory(dayOne)
        // The clock moves two days ahead (day 101 skipped); the store
        // is not told about the skip and keeps the prior stamp.
        assertFalse(store.isStamped(dayOne.plusDays(1)))
        assertTrue(store.isStamped(dayOne))
        assertEquals(listOf(dayOne.toEpochDay()), store.stamps.value)
    }

    @Test
    fun `restore unions idempotently and never shrinks`() {
        // AC-3: reopening with a document that already holds the
        // stamps changes nothing; a document with new dates joins them.
        val store = StampStore(initialStamps = listOf(2L, 5L))

        store.restore(listOf(2L, 5L)) // the same document reopened
        assertEquals(listOf(2L, 5L), store.stamps.value)

        store.restore(listOf(1L)) // a new date joins
        assertEquals(listOf(1L, 2L, 5L), store.stamps.value)

        store.restore(emptyList()) // an empty document changes nothing
        assertEquals(listOf(1L, 2L, 5L), store.stamps.value)
    }

    @Test
    fun `the retention policy keeps the most recent stamps`() {
        // The policy is [SaveSchema.MAX_STAMPS] stamps, the most
        // recent: restoring a document above the limit drops the oldest.
        val count = SaveSchema.MAX_STAMPS + 5
        val initial = (0L until count).toList()
        val store = StampStore(initial)

        val kept = store.stamps.value
        assertEquals(SaveSchema.MAX_STAMPS, kept.size)
        assertEquals((count - SaveSchema.MAX_STAMPS).toLong(), kept.first())
        assertEquals(count - 1L, kept.last())
    }

    @Test
    fun `recording beyond the policy drops the oldest stamp`() {
        // Recording the 367th distinct day drops the oldest stamp.
        val store = StampStore()
        for (epochDay in 0L..SaveSchema.MAX_STAMPS.toLong()) {
            store.recordDailyVictory(LocalDate.ofEpochDay(epochDay))
        }

        val kept = store.stamps.value
        assertEquals(SaveSchema.MAX_STAMPS, kept.size)
        assertEquals(1L, kept.first()) // epoch day 0 was dropped
        assertEquals(SaveSchema.MAX_STAMPS.toLong(), kept.last())
    }
}