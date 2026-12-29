package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Barrido completo de docs/tareas/T04.md (paso 3): las 12 formas del
 * catálogo por todas las anclas de -1 a 8 en ambos ejes (inclusive),
 * comparadas contra una cuadrícula de referencia independiente. El oráculo
 * de este test no llama a inspect ni a place: recalcula la geometría desde
 * los offsets normalizados y decide el motivo esperado por sí mismo.
 *
 * Cubre además AC-3a (delta de ocupación == tamaño) y AC-6 (el rechazo no
 * añade ninguna casilla: la forma que se sale se rechaza entera).
 */
class PlacementSweepTest {

    @Test
    fun `barrido de 12 formas por anclas -1 a 8 contra cuadrícula de referencia en tablero vacio`() {
        assertSweepAgainstReference(Board.empty())
    }

    @Test
    fun `barrido de 12 formas por anclas -1 a 8 contra cuadrícula de referencia en damero`() {
        assertSweepAgainstReference(TestFixtures.checkerboard())
    }

    private fun assertSweepAgainstReference(board: Board) {
        val boardLabel = if (board.count == 0) "vacio" else "damero(${board.count})"
        ShapeCatalog.shapes.forEach { shape ->
            (-1..Board.SIZE).forEach { anchorRow ->
                (-1..Board.SIZE).forEach { anchorColumn ->
                    val label = "${shape.name} @ ($anchorRow,$anchorColumn) sobre $boardLabel"
                    assertAnchor(board, shape, Anchor(anchorRow, anchorColumn), label)
                }
            }
        }
    }

    private fun assertAnchor(board: Board, shape: Shape, anchor: Anchor, label: String) {
        // Oráculo de referencia: geometría recalculada sin usar inspect ni
        // place.
        val targets = shape.offsets.map { Offset(anchor.row + it.row, anchor.column + it.column) }
        val inside = targets.all {
            it.row in 0 until Board.SIZE && it.column in 0 until Board.SIZE
        }

        if (!inside) {
            // Fuera de límites: rechazo entero, sin recorte ni casillas nuevas.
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