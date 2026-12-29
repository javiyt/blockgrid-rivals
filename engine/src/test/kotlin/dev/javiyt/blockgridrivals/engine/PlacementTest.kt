package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance of docs/tasks/T04.md: AC-1 (square at (6,6)/(6,7)/(-1,0)),
 * AC-2 (angle with the corner occupied), AC-3 (occupancy delta and
 * determinism of inspect) and AC-4 (out of bounds before overlap).
 * The data are the reference cases of docs/RULES.md.
 */
class PlacementTest {

    private val square: Shape = ShapeCatalog.byIndex(7) // "XX/XX", 2×2
    private val angle: Shape = ShapeCatalog.byIndex(6) // ".X/XX"

    @Test
    fun `AC-1a square anchored at (6,6) on empty adds four cells`() {
        val board = Board.empty()

        val result = place(board, square, Anchor(6, 6))

        assertTrue("expected acceptance, got $result", result is Placement.Success)
        val success = result as Placement.Success
        val expected = setOf(Cell(6, 6), Cell(6, 7), Cell(7, 6), Cell(7, 7))
        assertEquals(expected, success.addedCells)
        // AC-3a: the increase in occupancy matches the size of the shape.
        assertEquals(board.count + square.size, success.board.count)
        expected.forEach { assertTrue("missing cell $it", success.board.contains(it)) }
    }

    @Test
    fun `AC-1b square anchored at (6,7) is rejected for out of bounds without partial effect`() {
        val board = Board.of(setOf(Cell(3, 3)))

        val result = place(board, square, Anchor(6, 7))

        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
        // The original board is immutable and stays identical: zero cells added.
        assertEquals(Board.of(setOf(Cell(3, 3))), board)
        assertEquals(1, board.count)
    }

    @Test
    fun `AC-1c square anchored at (-1,0) is rejected for out of bounds without partial effect`() {
        val board = Board.empty()

        val result = place(board, square, Anchor(-1, 0))

        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
        assertEquals(Board.empty(), board)
    }

    @Test
    fun `AC-1 square at (7,7) is rejected entirely without cropping`() {
        val board = Board.empty()

        val result = place(board, square, Anchor(7, 7))

        // A shape that goes off is not cropped: it is rejected completely (AC-6).
        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
        assertEquals(0, board.count)
    }

    @Test
    fun `AC-2a angle at (0,0) fits if only the corner is occupied`() {
        val board = Board.of(setOf(Cell(0, 0)))

        val result = place(board, angle, Anchor(0, 0))

        assertTrue("expected acceptance, got $result", result is Placement.Success)
        val success = result as Placement.Success
        val expected = setOf(Cell(0, 1), Cell(1, 0), Cell(1, 1))
        assertEquals(expected, success.addedCells)
        assertEquals(board.count + angle.size, success.board.count)
        assertTrue(success.board.contains(Cell(0, 0)))
    }

    @Test
    fun `AC-2b angle at (0,0) fails if (0,1) is occupied`() {
        val board = Board.of(setOf(Cell(0, 0), Cell(0, 1)))

        val result = place(board, angle, Anchor(0, 0))

        assertEquals(Placement.Failure(RejectionReason.OVERLAP), result)
        assertEquals(2, board.count)
    }

    @Test
    fun `AC-3b inspecting twice with the same input gives the same result`() {
        val emptyBoard = Board.empty()
        val successInspection = inspect(emptyBoard, square, Anchor(0, 0))
        val repeatSuccess = inspect(emptyBoard, square, Anchor(0, 0))
        assertEquals(successInspection, repeatSuccess)
        assertNull(successInspection.rejection)
        assertEquals(
            setOf(Cell(0, 0), Cell(0, 1), Cell(1, 0), Cell(1, 1)),
            successInspection.cells.toSet(),
        )

        val occupiedBoard = Board.of(setOf(Cell(0, 0)))
        val overlapInspection = inspect(occupiedBoard, square, Anchor(0, 0))
        val repeatOverlap = inspect(occupiedBoard, square, Anchor(0, 0))
        assertEquals(overlapInspection, repeatOverlap)
        assertEquals(RejectionReason.OVERLAP, overlapInspection.rejection)

        val outOfBoundsInspection = inspect(emptyBoard, square, Anchor(7, 7))
        val repeatOutOfBounds = inspect(emptyBoard, square, Anchor(7, 7))
        assertEquals(outOfBoundsInspection, repeatOutOfBounds)
        assertEquals(RejectionReason.OUT_OF_BOUNDS, outOfBoundsInspection.rejection)
    }

    @Test
    fun `AC-4 out of bounds is reported before overlap`() {
        // Checkerboard: (0,0) is occupied, but the anchor (-1,-1) also takes
        // the shape off the board; the contractual reason is OUT_OF_BOUNDS.
        val board = TestFixtures.checkerboard()

        val result = place(board, angle, Anchor(-1, -1))

        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
    }
}
