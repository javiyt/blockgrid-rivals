package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Aceptación de docs/tareas/T04.md: AC-1 (cuadro en (6,6)/(6,7)/(-1,0)),
 * AC-2 (ángulo con la esquina ocupada), AC-3 (delta de ocupación y
 * determinismo de inspect) y AC-4 (fuera de límites antes que solapamiento).
 * Los datos son los casos de referencia de docs/REGLAS.md.
 */
class PlacementTest {

    private val cuadro: Shape = ShapeCatalog.byIndex(7) // "XX/XX", 2×2
    private val angulo: Shape = ShapeCatalog.byIndex(6) // ".X/XX"

    @Test
    fun `AC-1a cuadro anclado en (6,6) sobre vacio anade cuatro casillas`() {
        val board = Board.empty()

        val result = place(board, cuadro, Anchor(6, 6))

        assertTrue("se esperaba aceptación, fue $result", result is Placement.Success)
        val success = result as Placement.Success
        val expected = setOf(Cell(6, 6), Cell(6, 7), Cell(7, 6), Cell(7, 7))
        assertEquals(expected, success.addedCells)
        // AC-3a: el aumento de ocupación coincide con el tamaño de la forma.
        assertEquals(board.count + cuadro.size, success.board.count)
        expected.forEach { assertTrue("falta la casilla $it", success.board.contains(it)) }
    }

    @Test
    fun `AC-1b cuadro anclado en (6,7) se rechaza por fuera de limites sin efecto parcial`() {
        val board = Board.of(setOf(Cell(3, 3)))

        val result = place(board, cuadro, Anchor(6, 7))

        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
        // El tablero original es inmutable y queda idéntico: cero celdas añadidas.
        assertEquals(Board.of(setOf(Cell(3, 3))), board)
        assertEquals(1, board.count)
    }

    @Test
    fun `AC-1c cuadro anclado en (-1,0) se rechaza por fuera de limites sin efecto parcial`() {
        val board = Board.empty()

        val result = place(board, cuadro, Anchor(-1, 0))

        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
        assertEquals(Board.empty(), board)
    }

    @Test
    fun `AC-1 cuadro en (7,7) se rechaza entero sin recortar`() {
        val board = Board.empty()

        val result = place(board, cuadro, Anchor(7, 7))

        // Una forma que se sale no se recorta: se rechaza completa (AC-6).
        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
        assertEquals(0, board.count)
    }

    @Test
    fun `AC-2a angulo en (0,0) cabe si solo esta ocupada la esquina`() {
        val board = Board.of(setOf(Cell(0, 0)))

        val result = place(board, angulo, Anchor(0, 0))

        assertTrue("se esperaba aceptación, fue $result", result is Placement.Success)
        val success = result as Placement.Success
        val expected = setOf(Cell(0, 1), Cell(1, 0), Cell(1, 1))
        assertEquals(expected, success.addedCells)
        assertEquals(board.count + angulo.size, success.board.count)
        assertTrue(success.board.contains(Cell(0, 0)))
    }

    @Test
    fun `AC-2b angulo en (0,0) falla si esta ocupada (0,1)`() {
        val board = Board.of(setOf(Cell(0, 0), Cell(0, 1)))

        val result = place(board, angulo, Anchor(0, 0))

        assertEquals(Placement.Failure(RejectionReason.OVERLAP), result)
        assertEquals(2, board.count)
    }

    @Test
    fun `AC-3b consultar inspect dos veces con la misma entrada da el mismo resultado`() {
        val emptyBoard = Board.empty()
        val successInspection = inspect(emptyBoard, cuadro, Anchor(0, 0))
        val repeatSuccess = inspect(emptyBoard, cuadro, Anchor(0, 0))
        assertEquals(successInspection, repeatSuccess)
        assertNull(successInspection.rejection)
        assertEquals(
            setOf(Cell(0, 0), Cell(0, 1), Cell(1, 0), Cell(1, 1)),
            successInspection.cells.toSet(),
        )

        val occupiedBoard = Board.of(setOf(Cell(0, 0)))
        val overlapInspection = inspect(occupiedBoard, cuadro, Anchor(0, 0))
        val repeatOverlap = inspect(occupiedBoard, cuadro, Anchor(0, 0))
        assertEquals(overlapInspection, repeatOverlap)
        assertEquals(RejectionReason.OVERLAP, overlapInspection.rejection)

        val outOfBoundsInspection = inspect(emptyBoard, cuadro, Anchor(7, 7))
        val repeatOutOfBounds = inspect(emptyBoard, cuadro, Anchor(7, 7))
        assertEquals(outOfBoundsInspection, repeatOutOfBounds)
        assertEquals(RejectionReason.OUT_OF_BOUNDS, outOfBoundsInspection.rejection)
    }

    @Test
    fun `AC-4 fuera de limites se reporta antes que solapamiento`() {
        // Damero: (0,0) está ocupada, pero el ancla (-1,-1) también saca la
        // forma del tablero; el motivo contractual es OUT_OF_BOUNDS.
        val board = TestFixtures.checkerboard()

        val result = place(board, angulo, Anchor(-1, -1))

        assertEquals(Placement.Failure(RejectionReason.OUT_OF_BOUNDS), result)
    }
}