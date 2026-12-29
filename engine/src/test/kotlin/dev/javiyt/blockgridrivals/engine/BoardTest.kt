package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-2 (docs/tareas/T03.md): el tablero vacío cuenta cero, admite las cuatro
 * esquinas `(0,0)`, `(0,7)`, `(7,0)`, `(7,7)` y las coordenadas `(0,8)` y
 * `(-1,0)` no se convierten en índices válidos.
 */
class BoardTest {

    @Test
    fun `el tablero vacio cuenta cero`() {
        assertEquals(0, Board.empty().count)
        assertTrue(Board.empty().occupied.isEmpty())
    }

    @Test
    fun `admite las cuatro esquinas del tablero`() {
        val corners = listOf(Cell(0, 0), Cell(0, 7), Cell(7, 0), Cell(7, 7))

        val board = corners.fold(Board.empty()) { acc, cell -> acc.with(cell) }

        assertEquals(4, board.count)
        corners.forEach { assertTrue(board.contains(it)) }
    }

    @Test
    fun `coordenadas fuera de 0 a 7 no producen celdas validas`() {
        assertNull(Cell.of(0, 8))
        assertNull(Cell.of(-1, 0))
        assertNull(Cell.of(8, 0))
        assertNull(Cell.of(0, -1))
        assertThrows(IllegalArgumentException::class.java) { Cell(0, 8) }
        assertThrows(IllegalArgumentException::class.java) { Cell(-1, 0) }
    }

    @Test
    fun `las 64 casillas del tablero son validas`() {
        assertEquals(64, Board.SIZE * Board.SIZE)
        (0 until Board.SIZE).forEach { row ->
            (0 until Board.SIZE).forEach { column ->
                assertNotNull(Cell.of(row, column))
            }
        }
    }

    @Test
    fun `with rechaza casillas ya ocupadas sin mutar el tablero`() {
        val board = Board.empty().with(Cell(3, 3))

        assertThrows(IllegalArgumentException::class.java) { board.with(Cell(3, 3)) }
        assertEquals(1, board.count)
        assertTrue(board.contains(Cell(3, 3)))
    }

    @Test
    fun `without elimina la casilla indicada`() {
        val board = Board.of(listOf(Cell(1, 1), Cell(1, 2))).without(Cell(1, 1))

        assertEquals(1, board.count)
        assertFalse(board.contains(Cell(1, 1)))
        assertTrue(board.contains(Cell(1, 2)))
    }

    @Test
    fun `without sobre casilla libre equivale al original`() {
        val board = Board.of(listOf(Cell(2, 2)))

        assertEquals(board, board.without(Cell(5, 5)))
    }
}