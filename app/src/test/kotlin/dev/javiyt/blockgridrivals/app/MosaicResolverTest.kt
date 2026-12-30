package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Criteria of docs/tasks/T20.md (issue #20) for the chapter mosaics,
 * headless and fully deterministic: the tiles are a pure function of
 * the unlocks, so the tests build reproducible progress maps (no
 * clock, no random state).
 *
 * - AC-2: eight distinct levels of a chapter complete an eight-piece
 *   mosaic; repeating a level reveals only one piece (the reveal reads
 *   the `completed` flag, never the score).
 * - The mosaic is derived, never persisted: unknown levels in the
 *   progress never reveal tiles, and a chapter of another size is
 *   never reported complete.
 * - The art of [MosaicArt] is deterministic: the same chapter and tile
 *   always produce the same fragments, and different inputs produce
 *   different compositions (original art, docs/RULES.md).
 */
class MosaicResolverTest {

    /** Eight reproducible levels of chapter 1 (the mosaic shape). */
    private val chapterLevels: List<CampaignLevel> = (1..8).map { k ->
        CampaignLevel(
            id = "L%02d".format(k),
            chapter = 1,
            board = List(8) { "........" },
            trays = listOf(listOf(PieceId(0), PieceId(1), PieceId(2))),
            goalLines = 1,
            goalGems = 0,
        )
    }

    private fun progressOf(vararg ids: String): Map<String, LevelProgress> =
        ids.associateWith { id -> LevelProgress(id, completed = true, bestScore = 16L) }

    @Test
    fun `eight distinct levels complete the mosaic`() {
        // AC-2: the eight distinct levels of the chapter complete the
        // eight-piece mosaic.
        val progress = progressOf(*chapterLevels.map { it.id }.toTypedArray())

        assertEquals(MosaicResolver.MOSAIC_TILES, MosaicResolver.revealedCount(progress, chapterLevels))
        assertTrue(MosaicResolver.revealedTiles(progress, chapterLevels).all { it })
        assertTrue(MosaicResolver.isComplete(progress, chapterLevels))
    }

    @Test
    fun `one completed level reveals exactly one tile`() {
        // AC-2: the reveal is per level — one completed level reveals
        // its tile and nothing else.
        val progress = progressOf("L01")

        assertEquals(1, MosaicResolver.revealedCount(progress, chapterLevels))
        val tiles = MosaicResolver.revealedTiles(progress, chapterLevels)
        assertTrue(tiles[0])
        assertFalse(tiles.drop(1).any { it })
        assertFalse(MosaicResolver.isComplete(progress, chapterLevels))
    }

    @Test
    fun `repeating a level reveals no more pieces`() {
        // AC-2: repeating a level changes bestScore only, never the
        // completed flag — the reveal reads the flag, so a better score
        // reveals nothing new.
        val once = mapOf(
            "L01" to LevelProgress("L01", completed = true, bestScore = 16L),
        )
        val again = mapOf(
            "L01" to LevelProgress("L01", completed = true, bestScore = 999L),
        )

        assertEquals(
            MosaicResolver.revealedTiles(once, chapterLevels),
            MosaicResolver.revealedTiles(again, chapterLevels),
        )
        assertEquals(1, MosaicResolver.revealedCount(again, chapterLevels))
        assertFalse(MosaicResolver.isComplete(again, chapterLevels))
    }

    @Test
    fun `unknown levels in the progress never reveal tiles`() {
        // The mosaic is derived from the chapter levels only: a
        // progress entry outside the chapter (a future content version,
        // for example) reveals nothing.
        val progress = progressOf("L99", "L100")

        assertEquals(0, MosaicResolver.revealedCount(progress, chapterLevels))
        assertTrue(MosaicResolver.revealedTiles(progress, chapterLevels).none { it })
        assertFalse(MosaicResolver.isComplete(progress, chapterLevels))
    }

    @Test
    fun `a chapter of another size is never complete`() {
        // The mosaic is the eight-piece art of docs/RULES.md: a
        // seven-level chapter never reports complete, even with every
        // level won.
        val seven = chapterLevels.take(7)
        val progress = progressOf(*seven.map { it.id }.toTypedArray())

        assertEquals(7, MosaicResolver.revealedCount(progress, seven))
        assertFalse(MosaicResolver.isComplete(progress, seven))
    }

    @Test
    fun `the art is deterministic and pure`() {
        // Same chapter and tile always produce the same fragments; the
        // coordinates stay in the unit square and the sizes in the
        // documented range.
        val first = MosaicArt.fragments(1, 0)
        val again = MosaicArt.fragments(1, 0)
        assertEquals(first, again)

        first.forEach { fragment ->
            assertTrue("x ${fragment.x} out of the unit square", fragment.x in 0f..1f)
            assertTrue("y ${fragment.y} out of the unit square", fragment.y in 0f..1f)
            assertTrue(
                "size ${fragment.size} out of the documented range",
                fragment.size in 0.10f..0.29f,
            )
        }

        // Different chapters and different tiles compose differently.
        assertNotEquals(first, MosaicArt.fragments(2, 0))
        assertNotEquals(first, MosaicArt.fragments(1, 1))
    }
}