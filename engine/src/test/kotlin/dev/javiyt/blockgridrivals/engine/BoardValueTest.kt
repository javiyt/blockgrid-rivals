package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * AC-3 (docs/tasks/T03.md): two boards created with the same cells in
 * a different order are equal and have the same hash. Equality depends only
 * on the content, not on the insertion order.
 */
class BoardValueTest {

    @Test
    fun `same cells in a different order are equal and with the same hash`() {
        val cells = listOf(Cell(1, 2), Cell(5, 6), Cell(0, 7), Cell(7, 0))
        val reordered = listOf(cells[3], cells[1], cells[0], cells[2])

        val first = Board.of(cells)
        val reversed = Board.of(cells.reversed())
        val permuted = Board.of(reordered)

        assertEquals(first, reversed)
        assertEquals(first, permuted)
        assertEquals(first.hashCode(), reversed.hashCode())
        assertEquals(first.hashCode(), permuted.hashCode())
    }

    @Test
    fun `boards with different cells are not equal`() {
        val first = Board.of(listOf(Cell(0, 0)))
        val second = Board.of(listOf(Cell(0, 1)))

        assertNotEquals(first, second)
    }

    @Test
    fun `repeated cells collapse when building the board`() {
        val board = Board.of(listOf(Cell(2, 2), Cell(2, 2), Cell(2, 2)))

        assertEquals(1, board.count)
        assertEquals(board, Board.of(listOf(Cell(2, 2))))
    }
}
