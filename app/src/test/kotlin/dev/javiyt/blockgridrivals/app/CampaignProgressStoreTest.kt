package dev.javiyt.blockgridrivals.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T15.md (issue #15) at the model
 * layer (point 3): «Model progress in memory with a stable ID and best
 * score per level». The unlocking semantics live here, not in the UI:
 *
 * - AC-1: on a fresh install only L01 is unlocked (docs/RULES.md:
 *   «At the start only L01 is available»).
 * - AC-2: the «L08 completed» fixture opens L09 and not L10; replaying
 *   L08 keeps the best score (max) and opens nothing beyond L09.
 *
 * The fixture is injected by the constructor
 * (`initialCompleted = setOf("L08")`): reproducible data, no UI and no
 * persistence (T17 owns it). No test is disabled.
 */
class CampaignProgressStoreTest {

    /** The global order of the included campaign (L01–L24). */
    private val order = (1..24).map { index -> "L%02d".format(index) }

    @Test
    fun `fresh store unlocks only L01`() {
        // AC-1: at the start only L01 is available.
        val store = CampaignProgressStore(order)

        assertTrue("L01 must be unlocked on a fresh install", store.isUnlocked("L01"))
        (2..24).forEach { index ->
            assertFalse(
                "L%02d must stay locked on a fresh install".format(index),
                store.isUnlocked("L%02d".format(index)),
            )
        }
        // Unknown IDs are never unlocked: direct navigation cannot open them.
        assertFalse(store.isUnlocked("L99"))
        assertFalse(store.isUnlocked(""))
        // A fresh store publishes no progress at all.
        assertTrue("a fresh store has no progress", store.progress.value.isEmpty())
        // The requirement source for the blocked tiles (AC-1).
        assertEquals(null, store.previousLevelId("L01"))
        assertEquals("L01", store.previousLevelId("L02"))
        assertEquals(null, store.previousLevelId("L99"))
    }

    @Test
    fun `first victory completes the level and unlocks the next`() {
        // docs/RULES.md: «Each first campaign victory opens the next level».
        val store = CampaignProgressStore(order)

        store.recordVictory("L01", 14L)

        val progress = store.progress.value.getValue("L01")
        assertTrue(progress.completed)
        assertEquals(14L, progress.bestScore)
        assertTrue(store.isUnlocked("L02"))
        assertFalse("only the successor unlocks", store.isUnlocked("L03"))
    }

    @Test
    fun `L08 fixture opens L09 but not L10`() {
        // AC-2: with an L08 completed fixture L09 opens.
        val store = CampaignProgressStore(order, initialCompleted = setOf("L08"))

        assertTrue(store.isUnlocked("L01"))
        // L08 itself stays startable: a completed level is replayable
        // (docs/RULES.md «Repeating levels ... is allowed»).
        assertTrue(store.isUnlocked("L08"))
        assertTrue("L09 must open with the L08 fixture", store.isUnlocked("L09"))
        assertFalse("L10 must stay locked with the L08 fixture", store.isUnlocked("L10"))
        assertFalse(store.isUnlocked("L07"))
        assertTrue(store.progress.value.getValue("L08").completed)
        // The fixture records no score by default.
        assertEquals(0L, store.progress.value.getValue("L08").bestScore)
    }

    @Test
    fun `replay keeps the best score and does not unlock beyond the successor`() {
        // AC-2: replaying L08 does not open L10; the best score is the
        // max of the replays (docs/RULES.md: «Repeating levels and
        // saving the best score per level is allowed»).
        val store = CampaignProgressStore(
            order,
            initialCompleted = setOf("L08"),
            initialBestScores = mapOf("L08" to 40L),
        )

        // A replay with a lower score keeps the best one.
        store.recordVictory("L08", 30L)
        assertEquals(40L, store.progress.value.getValue("L08").bestScore)
        assertTrue(store.progress.value.getValue("L08").completed)

        // A replay with a higher score improves it.
        store.recordVictory("L08", 55L)
        assertEquals(55L, store.progress.value.getValue("L08").bestScore)

        // The successor stays open and nothing beyond unlocks.
        assertTrue(store.isUnlocked("L09"))
        assertFalse("replaying L08 must not open L10", store.isUnlocked("L10"))
    }

    @Test
    fun `unknown levels are never unlocked and never recorded`() {
        val store = CampaignProgressStore(order)

        store.recordVictory("L99", 9L)

        assertFalse(store.isUnlocked("L99"))
        assertTrue("unknown content records nothing", store.progress.value.isEmpty())
    }

    @Test
    fun `nextLevelId reports the successor and none for the last level`() {
        // T16 point 2: the victory panel offers «retry, map and the next
        // level if applicable»; the model decides when there is none.
        // L24 is the last level of the included campaign (AC-2: «L24
        // does not point to L25»), so it has no successor, and unknown
        // IDs are never playable (T15 point 3).
        val store = CampaignProgressStore(order)

        assertEquals("L02", store.nextLevelId("L01"))
        assertEquals("L09", store.nextLevelId("L08"))
        assertEquals("L23", store.nextLevelId("L22"))
        assertEquals("L24", store.nextLevelId("L23"))
        // AC-2: L24 has no successor — the panel shows the campaign
        // close instead of the next-level button.
        assertEquals(null, store.nextLevelId("L24"))
        assertEquals(null, store.nextLevelId("L25"))
        assertEquals(null, store.nextLevelId("L99"))
        assertEquals(null, store.nextLevelId(""))
    }
}