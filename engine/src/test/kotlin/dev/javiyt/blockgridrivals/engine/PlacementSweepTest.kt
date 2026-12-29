package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Full sweep of docs/tasks/T04.md (step 3): the 12 shapes of the
 * catalog at all anchors from -1 to 8 on both axes (inclusive),
 * compared against an independent reference grid. The oracle
 * of this test does not call inspect nor place: it recalculates the geometry
 * from the normalized offsets and decides the expected reason by itself.
 *
 * It also covers AC-3a (occupancy delta == size) and AC-6 (rejection adds
 * no cell: the shape that goes off is rejected entirely).
 */
class PlacementSweepTest {

    @Test
    fun `sweep of 12 shapes at anchors -1 to 8 against a reference grid on an empty board`() {
        assertSweepAgainstReference(Board.empty())
    }

    @Test
    fun `sweep of 12 shapes at anchors -1 to 8 against a reference grid on a checkerboard`() {
        assertSweepAgainstReference(TestFixtures.checkerboard())
    }

    private fun assertSweepAgainstReference(board: Board) {
        val boardLabel = if (board.count == 0) "empty" else "checkerboard(${board.count})"
        ShapeCatalog.shapes.forEach { shape ->
            (-1..Board.SIZE).forEach { anchorRow ->
                (-1..Board.SIZE).forEach { anchorColumn ->
                    val label = "${shape.name} @ ($anchorRow,$anchorColumn) on $boardLabel"
                    assertAnchor(board, shape, Anchor(anchorRow, anchorColumn), label)
                }
            }
        }
    }

    private fun assertAnchor(board: Board, shape: Shape, anchor: Anchor, label: String) {
        // Reference oracle: geometry recalculated without using inspect nor
        // place.
        val targets = shape.offsets.map { Offset(anchor.row + it.row, anchor.column + it.column) }
        val inside = targets.all {
            it.row in 0 until Board.SIZE && it.column in 0 until Board.SIZE
        }

        if (!inside) {
            // Out of bounds: full rejection, without cropping nor new cells.
            val inspection = inspect(board, shape, anchor)
            assertEquals(label, RejectionReason.OUT_OF_BOUNDS, inspection.rejection)
            assertEquals(
                label,
                Placement.Failure(RejectionReason.OUT_OF_BOUNDS),
                place(board, shape, anchor),
            )
            return
        }

        val cells = targets.map { Cell(it.row, it.column) }
        val overlaps = cells.any { it in board.occupied }

        if (overlaps) {
            val inspection = inspect(board, shape, anchor)
            assertEquals(label, RejectionReason.OVERLAP, inspection.rejection)
            assertEquals(
                label,
                Placement.Failure(RejectionReason.OVERLAP),
                place(board, shape, anchor),
            )
            return
        }

        val inspection = inspect(board, shape, anchor)
        assertNull(label, inspection.rejection)
        assertEquals(label, cells.toSet(), inspection.cells.toSet())

        val result = place(board, shape, anchor)
        assertTrue(label, result is Placement.Success)
        val success = result as Placement.Success
        assertEquals(label, cells.toSet(), success.addedCells)
        assertEquals(label, board.count + shape.size, success.board.count)
        assertEquals(label, board.occupied + cells, success.board.occupied)
    }
}
