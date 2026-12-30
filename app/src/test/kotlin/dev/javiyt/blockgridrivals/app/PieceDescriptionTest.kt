package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * AC-4 of docs/tasks/T23.md (issue #23), in its unit-testable core: the
 * piece descriptions for screen readers carry the occupancy pattern of
 * every shape of the catalog, derived from the offsets — the same
 * geometry contract as the codes of docs/RULES.md («Catalog v1»), with
 * no new engine code. Pure JVM tests: the visual evidence (the tray
 * slots described in words) is the instrumented check registered by the
 * issue.
 *
 * Reproducible data: the twelve shapes of the catalog (indices 0–11),
 * whose codes are the contractual source of the geometry.
 */
class PieceDescriptionTest {

    @Test
    fun `the pattern of the twelve catalog shapes matches their codes`() {
        // The codes are the contractual source of the geometry
        // (docs/RULES.md, «Catalog v1»); the pattern derived from the
        // offsets must agree with them for every shape of the catalog.
        assertEquals(12, ShapeCatalog.shapes.size)
        for (shape in ShapeCatalog.shapes) {
            assertEquals(
                "pattern of ${shape.name}",
                shape.code,
                PieceDescription.patternOf(shape),
            )
        }
    }

    @Test
    fun `the pattern spells out the box of each shape`() {
        // Reproducible expectations for the twelve shapes: rows of X
        // and . joined by /. — the code of each shape, written out.
        val expected = mapOf(
            "dot" to "X",
            "pairH" to "XX",
            "pairV" to "X/X",
            "trioH" to "XXX",
            "trioV" to "X/X/X",
            "elbow" to "X./XX",
            "angle" to ".X/XX",
            "square" to "XX/XX",
            "tee" to "XXX/.X.",
            "step" to ".XX/XX.",
            "bar" to "XXXX",
            "chair" to "X./X./XX",
        )
        assertEquals(12, expected.size)
        for (shape in ShapeCatalog.shapes) {
            assertEquals(
                "pattern of ${shape.name}",
                expected[shape.name],
                PieceDescription.patternOf(shape),
            )
        }
    }

    @Test
    fun `the pattern dimensions agree with the box of the shape`() {
        // The pattern is a faithful rendering of the box: height rows
        // of width columns, carrying exactly the occupied cells of the
        // shape (no duplicated geometry, no re-parsing of the code).
        for (shape in ShapeCatalog.shapes) {
            val pattern = PieceDescription.patternOf(shape)
            val rows = pattern.split('/')
            assertEquals("rows of ${shape.name}", shape.height, rows.size)
            for (row in rows) {
                assertEquals("width of ${shape.name}", shape.width, row.length)
            }
            val occupied = rows.sumOf { row -> row.count { it == 'X' } }
            assertEquals("occupancy of ${shape.name}", shape.size, occupied)
        }
    }
}