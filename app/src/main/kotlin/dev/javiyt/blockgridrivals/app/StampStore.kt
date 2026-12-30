package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.app.save.SaveSchema
import java.time.LocalDate
import java.util.TreeSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory model of the daily stamp calendar (docs/tasks/T20.md):
 * one stamp per calendar date won, with no penalty for missing a day
 * (docs/RULES.md: «One stamp per date, with no penalty for missing a
 * day»). The store is pure logic — no Android, no clock: the date of a
 * stamp is always supplied by the caller (the victory event carries it,
 * see [GameViewModel]), never read here.
 *
 * The set semantics make every operation idempotent: recording the same
 * date twice adds one stamp, and restoring a document that already holds
 * the stamps changes nothing (union/max merge, T20 AC-3). The observable
 * state is a sorted, deduplicated list of epoch days; persistence
 * serialization is [dev.javiyt.blockgridrivals.app.save.SaveSerializer].
 *
 * Retention policy: at most [SaveSchema.MAX_STAMPS] stamps — the most
 * recent ones. A document above the limit is damaged data and is
 * rejected by [dev.javiyt.blockgridrivals.app.save.SaveValidator] before
 * it ever reaches this store; the store itself only trims what it is
 * handed, never guessing at dates.
 */
class StampStore(initialStamps: List<Long> = emptyList()) {

    private val lock = Any()

    /** Sorted, deduplicated epoch days; the order is the calendar order. */
    private val entries: TreeSet<Long> = TreeSet<Long>().apply {
        addAll(initialStamps)
        trimToPolicy()
    }

    private val _stamps = MutableStateFlow(snapshot())

    /**
     * The observable stamp calendar: epoch days, sorted ascending and
     * deduplicated. Screens observe this; the save document is written
     * from it in the same transaction as the victory.
     */
    val stamps: StateFlow<List<Long>> = _stamps.asStateFlow()

    /** True when [date] carries a stamp. */
    fun isStamped(date: LocalDate): Boolean = synchronized(lock) {
        date.toEpochDay() in entries
    }

    /**
     * Records the victory of [date] as one stamp. Recording the same
     * date twice — two victories on one day, or a replay after a close —
     * adds nothing: one stamp per date (T20 AC-1).
     */
    fun recordDailyVictory(date: LocalDate) = synchronized(lock) {
        if (!entries.add(date.toEpochDay())) return@synchronized
        entries.trimToPolicy()
        _stamps.value = snapshot()
    }

    /**
     * Restores stamps from a validated document by union: stamps already
     * held survive, new dates join, and the result never shrinks (T20
     * AC-3 — reopening is idempotent, the union of a set with itself is
     * itself). The document has passed the validator, so its stamps are
     * ascending, unique and in range; the store re-sorts defensively.
     */
    fun restore(stamps: List<Long>) = synchronized(lock) {
        if (stamps.isEmpty()) return@synchronized
        entries.addAll(stamps)
        entries.trimToPolicy()
        _stamps.value = snapshot()
    }

    private fun snapshot(): List<Long> = entries.toList()

    /** Drops the oldest stamps above the retention policy. */
    private fun TreeSet<Long>.trimToPolicy() {
        while (size > SaveSchema.MAX_STAMPS) {
            remove(first())
        }
    }
}