package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-4 (docs/tasks/T03.md): row fixtures (L01 style of
 * content/campaign.json) and checkerboards; deriving a copy does not alter the
 * original and the board never exposes shared mutable state.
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
    fun `the row fixture rebuilds the six-block L01-style board`() {
        val board = l01StyleBoard()

        assertEquals(6, board.count)
        (0 until 6).forEach { column -> assertTrue(board.contains(Cell(0, column))) }
        assertTrue(!board.contains(Cell(0, 6)))
        assertTrue(!board.contains(Cell(1, 0)))
    }

    @Test
    fun `the checkerboard fixture occupies the cells with an even sum`() {
        val board = TestFixtures.checkerboard()

        assertEquals(32, board.count)
        (0 until Board.SIZE).forEach { row ->
            (0 until Board.SIZE).forEach { column ->
                assertEquals((row + column) % 2 == 0, board.contains(Cell(row, column)))
            }
        }
    }

    @Test
    fun `editing a copy does not alter the original`() {
        val original = l01StyleBoard()
        val derived = original.with(Cell(7, 7))

        assertNotEquals(original, derived)
        assertEquals(6, original.count)
        assertTrue(!original.contains(Cell(7, 7)))
        assertEquals(7, derived.count)
        // A second derivation of the same original equals the first:
        // there is no hidden state nor shared mutation.
        assertEquals(derived, original.with(Cell(7, 7)))
        assertEquals(original, l01StyleBoard())
    }

    @Test
    fun `the row fixture rejects invalid data`() {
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
