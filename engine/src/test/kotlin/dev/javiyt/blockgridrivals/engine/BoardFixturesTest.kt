package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-4 (docs/tareas/T03.md): fixtures de filas (estilo L01 de
 * content/campaign.json) y dameros; derivar una copia no altera el original y
 * el tablero nunca expone estado mutable compartido.
 */
class BoardFixturesTest {

    private fun l01StyleBoard(): Board = TestFixtures.boardFromRows(
        listOf(
            "XXXXXX..",
            "........",
            "........",
            "........",
            "........",
            "........",
            "........",
            "........",
        )
    )

    @Test
    fun `la fixture de fila reconstruye el tablero de seis bloques estilo L01`() {
        val board = l01StyleBoard()

        assertEquals(6, board.count)
        (0 until 6).forEach { column -> assertTrue(board.contains(Cell(0, column))) }
        assertTrue(!board.contains(Cell(0, 6)))
        assertTrue(!board.contains(Cell(1, 0)))
    }

    @Test
    fun `la fixture de damero ocupa las casillas con suma par`() {
        val board = TestFixtures.checkerboard()

        assertEquals(32, board.count)
        (0 until Board.SIZE).forEach { row ->
            (0 until Board.SIZE).forEach { column ->
                assertEquals((row + column) % 2 == 0, board.contains(Cell(row, column)))
            }
        }
    }

    @Test
    fun `editar una copia no altera el original`() {
        val original = l01StyleBoard()
        val derived = original.with(Cell(7, 7))

        assertNotEquals(original, derived)
        assertEquals(6, original.count)
        assertTrue(!original.contains(Cell(7, 7)))
        assertEquals(7, derived.count)
        // Una segunda derivación del mismo original equivale a la primera:
        // no hay estado oculto ni mutación compartida.
        assertEquals(derived, original.with(Cell(7, 7)))
        assertEquals(original, l01StyleBoard())
    }

    @Test
    fun `la fixture de fila rechaza datos invalidos`() {
        assertThrows(IllegalArgumentException::class.java) {
            TestFixtures.boardFromRows(listOf("XXXXXX.."))
        }
        assertThrows(IllegalArgumentException::class.java) {
            TestFixtures.boardFromRows(List(8) { "......." })
        }
        assertThrows(IllegalArgumentException::class.java) {
            TestFixtures.boardFromRows(List(8) { ".......*" })
        }
    }
}