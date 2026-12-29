package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-2 (docs/tasks/T03.md): the empty board counts zero, admits the four
 * corners `(0,0)`, `(0,7)`, `(7,0)`, `(7,7)` and the coordinates `(0,8)` and
 * `(-1,0)` are not converted into valid indices.
 */
class BoardTest {

    @Test
    fun `the empty board counts zero`() {
        assertEquals(0, Board.empty().count)
        assertTrue(Board.empty().occupied.isEmpty())
    }

    @Test
    fun `it admits the four corners of the board`() {
        val corners = listOf(Cell(0, 0), Cell(0, 7), Cell(7, 0), Cell(7, 7))

        val board = corners.fold(Board.empty()) { acc, cell -> acc.with(cell) }

        assertEquals(4, board.count)
        corners.forEach { assertTrue(board.contains(it)) }
    }

    @Test
    fun `coordinates outside 0 to 7 do not produce valid cells`() {
        assertNull(Cell.of(0, 8))
        assertNull(Cell.of(-1, 0))
        assertNull(Cell.of(8, 0))
        assertNull(Cell.of(0, -1))
        assertThrows(IllegalArgumentException::class.java) { Cell(0, 8) }
        assertThrows(IllegalArgumentException::class.java) { Cell(-1, 0) }
    }

    @Test
    fun `the 64 cells of the board are valid`() {
        assertEquals(64, Board.SIZE * Board.SIZE)
        (0 until Board.SIZE).forEach { row ->
            (0 until Board.SIZE).forEach { column ->
                assertNotNull(Cell.of(row, column))
            }
        }
    }

    @Test
    fun `with rejects already occupied cells without mutating the board`() {
        val board = Board.empty().with(Cell(3, 3))

        assertThrows(IllegalArgumentException::class.java) { board.with(Cell(3, 3)) }
        assertEquals(1, board.count)
        assertTrue(board.contains(Cell(3, 3)))
    }

    @Test
    fun `without removes the indicated cell`() {
        val board = Board.of(listOf(Cell(1, 1), Cell(1, 2))).without(Cell(1, 1))

        assertEquals(1, board.count)
        assertFalse(board.contains(Cell(1, 1)))
        assertTrue(board.contains(Cell(1, 2)))
    }

    @Test
    fun `without on a free cell is equivalent to the original`() {
        val board = Board.of(listOf(Cell(2, 2)))

        assertEquals(board, board.without(Cell(5, 5)))
    }
}
