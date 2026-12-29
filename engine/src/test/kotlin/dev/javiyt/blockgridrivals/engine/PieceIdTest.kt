package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * R-1 (docs/tasks/T03.md): the twelve identifiers of catalog v1 are
 * stable and independent of the ordinal of an enum. The pinned table
 * reproduces the «ID» column of docs/RULES.md («Catalog v1 and dealing») and
 * the «shapes» strings of content/campaign.json.
 */
class PieceIdTest {

    @Test
    fun `twelve identifiers in the explicit order of the contract`() {
        val expectedNames = listOf(
            "dot", "pairH", "pairV", "trioH", "trioV", "elbow",
            "angle", "square", "tee", "step", "bar", "chair",
        )

        assertEquals(12, ShapeCatalog.shapes.size)
        assertEquals(expectedNames, ShapeCatalog.shapes.map { it.name })
        assertEquals((0..11).toList(), ShapeCatalog.shapes.map { it.id.id })
    }

    @Test
    fun `catalog sizes are 1 2 2 3 3 3 3 4 4 4 4 4 and sum 37`() {
        val sizes = ShapeCatalog.shapes.map { it.size }

        // The sum derived from the documented list is 37 (1+2+2+4×3+5×4);
        // neither the issue nor docs/RULES.md pin a different total.
        assertEquals(listOf(1, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 4), sizes)
        assertEquals(37, sizes.sum())
    }

    @Test
    fun `PieceId of accepts the catalog range and rejects the rest`() {
        (0..11).forEach { id ->
            assertEquals(id, PieceId.of(id).id)
        }
        assertThrows(IllegalArgumentException::class.java) { PieceId.of(-1) }
        assertThrows(IllegalArgumentException::class.java) { PieceId.of(12) }
    }

    @Test
    fun `the catalog codes match the strings of campaign json`() {
        // Literal strings from content/campaign.json (key «shapes»), copied
        // here to keep :engine without I/O (docs/ARCHITECTURE.md). If the JSON
        // or docs/RULES.md change, this test must be updated at the same time.
        val campaignShapes = listOf(
            "X", "XX", "X/X", "XXX", "X/X/X", "X./XX",
            ".X/XX", "XX/XX", "XXX/.X.", ".XX/XX.", "XXXX", "X./X./XX",
        )

        assertEquals(campaignShapes, ShapeCatalog.shapes.map { it.code })
    }
}
