package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criterion 1 of docs/tasks/T30.md: a bounded log per
 * player with at most three moves per batch (TRAY_SIZE, the finite
 * batches of T13). The event carries player, round, sequence, slot and
 * anchor (asserted through [MoveEvent]); the overflow of a full batch
 * is reported by [BoundedMoveLog.append] returning `false` instead of
 * growing the log, and the batches are finite and immutable views.
 */
class BoundedMoveLogTest {

    private fun event(
        sequence: Long,
        slot: Int = 0,
        row: Int = 0,
        column: Int = 0,
        player: DuelPlayer = DuelPlayer.A,
    ) = MoveEvent(player, "round-t30-log", sequence, slot, row, column)

    @Test
    fun `the default limit is the tray size`() {
        assertEquals(TRAY_SIZE, BoundedMoveLog().limit)
        assertEquals(3, TRAY_SIZE)
    }

    @Test
    fun `a batch holds at most the limit and the overflow is reported`() {
        val log = BoundedMoveLog()
        assertTrue(log.append(event(1L)))
        assertTrue(log.append(event(2L)))
        assertTrue(log.append(event(3L)))
        // The batch is full: the fourth event is discarded and reported.
        assertFalse(log.append(event(4L)))
        assertEquals(3, log.size)
        assertEquals(3, log.batches()[0].size)

        // Sealing frees a fresh batch; the overflowed event can then join.
        assertTrue(log.sealBatch())
        assertTrue(log.append(event(4L)))
        assertEquals(4, log.size)
        val batches = log.batches()
        assertEquals(2, batches.size)
        assertEquals(3, batches[0].size)
        assertEquals(1, batches[1].size)
        assertEquals(4L, batches[1][0].sequence)
    }

    @Test
    fun `sealing an empty log reports false and never emits empty batches`() {
        val log = BoundedMoveLog()
        assertFalse(log.sealBatch())
        assertTrue(log.batches().isEmpty())
        assertTrue(log.append(event(1L)))
        assertTrue(log.sealBatch())
        assertFalse(log.sealBatch())
        assertEquals(1, log.batches().size)
    }

    @Test
    fun `a custom limit bounds every batch`() {
        val log = BoundedMoveLog(limit = 2)
        assertTrue(log.append(event(1L)))
        assertTrue(log.append(event(2L)))
        assertFalse(log.append(event(3L)))
        log.sealBatch()
        assertTrue(log.append(event(3L)))
        log.batches().forEach { batch -> assertTrue("batch of ${batch.size}", batch.size <= 2) }
    }

    @Test
    fun `the limit must be positive`() {
        try {
            BoundedMoveLog(limit = 0)
            throw AssertionError("expected a non-positive limit to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("limit"))
        }
    }

    @Test
    fun `the event carries the five contractual fields`() {
        val log = BoundedMoveLog()
        val original = MoveEvent(
            player = DuelPlayer.B,
            roundId = "round-t30-fields",
            sequence = 7L,
            slot = 2,
            row = 5,
            column = 3,
        )
        assertTrue(log.append(original))
        val stored = log.batches()[0][0]
        assertEquals(DuelPlayer.B, stored.player)
        assertEquals("round-t30-fields", stored.roundId)
        assertEquals(7L, stored.sequence)
        assertEquals(2, stored.slot)
        assertEquals(5, stored.row)
        assertEquals(3, stored.column)
        // The player association survives the log (one log per player).
        assertEquals(DuelPlayer.B, stored.player)
    }

    @Test
    fun `batches are defensive copies`() {
        val log = BoundedMoveLog()
        assertTrue(log.append(event(1L)))
        val first = log.batches()
        val second = log.batches()
        assertNotSame(first, second)
        assertNotSame(first[0], second[0])
        // Mutating the returned view never touches the log.
        (first[0] as MutableList).clear()
        assertEquals(1, log.size)
        assertEquals(1, log.batches()[0].size)
    }
}