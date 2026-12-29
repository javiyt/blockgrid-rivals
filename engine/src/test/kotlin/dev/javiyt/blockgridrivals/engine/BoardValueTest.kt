package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * AC-3 (docs/tareas/T03.md): dos tableros creados con las mismas casillas en
 * distinto orden son iguales y tienen el mismo hash. La igualdad depende solo
 * del contenido, no del orden de inserción.
 */
class BoardValueTest {

    @Test
    fun `mismas casillas en distinto orden son iguales y con el mismo hash`() {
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
    fun `tableros con casillas distintas no son iguales`() {
        val first = Board.of(listOf(Cell(0, 0)))
        val second = Board.of(listOf(Cell(0, 1)))

        assertNotEquals(first, second)
    }

    @Test
    fun `celdas repetidas colapsan al construir el tablero`() {
        val board = Board.of(listOf(Cell(2, 2), Cell(2, 2), Cell(2, 2)))

        assertEquals(1, board.count)
        assertEquals(board, Board.of(listOf(Cell(2, 2))))
    }
}