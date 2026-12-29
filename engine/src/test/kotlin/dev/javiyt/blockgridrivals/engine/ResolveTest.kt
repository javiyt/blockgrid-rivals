package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de comportamiento de [resolve] (docs/tareas/T05.md): detección de
 * filas y columnas completas antes de vaciar nada, unión de coordenadas sin
 * duplicar intersecciones, inmutabilidad de la entrada y ausencia de gravedad.
 *
 * Fixtures reproducibles construidos con [TestFixtures.boardFromRows]; los
 * conteos de las aserciones proceden de los criterios de aceptación de la
 * ficha, no de la propia implementación.
 */
class ResolveTest {

    /** Fila 2 completa y columna 5 completa, con testigo libre en (6, 7). */
    private val rowTwoPlusColumnFive: Board = TestFixtures.boardFromRows(
        listOf(
            ".....X..",
            ".....X..",
            "XXXXXXXX",
            ".....X..",
            ".....X..",
            ".....X..",
            ".....X.X", // testigo (6, 7), fuera de la fila 2 y la columna 5
            ".....X..",
        )
    )

    /** Filas 1 y 4, columna 6 y testigo libre en (7, 0). */
    private val dosFilosUnaColumna: Board = TestFixtures.boardFromRows(
        listOf(
            "......X.",
            "XXXXXXXX", // fila 1
            "......X.",
            "......X.",
            "XXXXXXXX", // fila 4
            "......X.",
            "......X.",
            "X.....X.", // testigo (7, 0) y columna 6 en la fila 7
        )
    )

    /** Filas 1 y 5, columnas 1 y 5 y testigo libre en (3, 3). */
    private val dosCruces: Board = TestFixtures.boardFromRows(
        listOf(
            ".X...X..",
            "XXXXXXXX", // fila 1 completa
            ".X...X..",
            ".X.X.X..", // testigo (3, 3)
            ".X...X..",
            "XXXXXXXX", // fila 5 completa
            ".X...X..",
            ".X...X..",
        )
    )

    @Test
    fun `sin lineas completas no se borra ninguna celda`() {
        val board = TestFixtures.checkerboard()

        val result = resolve(board)

        assertEquals(emptyList<Int>(), result.rows)
        assertEquals(emptyList<Int>(), result.columns)
        assertEquals(emptySet<Cell>(), result.clearedCells)
        assertEquals(board, result.board)
    }

    @Test
    fun `resolve del tablero vacio devuelve cero lineas y cero celdas`() {
        val result = resolve(Board.empty())

        assertEquals(emptyList<Int>(), result.rows)
        assertEquals(emptyList<Int>(), result.columns)
        assertEquals(emptySet<Cell>(), result.clearedCells)
        assertEquals(Board.empty(), result.board)
    }

    @Test
    fun `una fila completa se borra entera`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "........",
                "........",
                "........",
                "XXXXXXXX", // fila 3
                "........",
                "..X.....", // testigo (5, 2)
                "........",
                "........",
            )
        )

        val result = resolve(board)

        assertEquals(listOf(3), result.rows)
        assertEquals(emptyList<Int>(), result.columns)
        assertEquals(
            (0 until Board.SIZE).map { Cell(3, it) }.toSet(),
            result.clearedCells,
        )
        assertEquals(Board.of(listOf(Cell(5, 2))), result.board)
    }

    @Test
    fun `una columna completa se borra entera`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.X...", // testigo (6, 4)
                "..X.....",
            )
        )

        val result = resolve(board)

        assertEquals(emptyList<Int>(), result.rows)
        assertEquals(listOf(2), result.columns)
        assertEquals(
            (0 until Board.SIZE).map { Cell(it, 2) }.toSet(),
            result.clearedCells,
        )
        assertEquals(Board.of(listOf(Cell(6, 4))), result.board)
    }

    @Test
    fun `dos filas completas se borran juntas`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "........",
                "XXXXXXXX", // fila 1
                "........",
                "........",
                "........",
                "XXXXXXXX", // fila 5
                "........",
                "...X....", // testigo (7, 3)
            )
        )

        val result = resolve(board)

        assertEquals(listOf(1, 5), result.rows)
        assertEquals(emptyList<Int>(), result.columns)
        assertEquals(
            (listOf(1, 5).flatMap { row -> (0 until Board.SIZE).map { col -> Cell(row, col) } })
                .toSet(),
            result.clearedCells,
        )
        assertEquals(16, result.clearedCells.size)
        assertEquals(Board.of(listOf(Cell(7, 3))), result.board)
    }

    @Test
    fun `un cruce de fila y columna descuenta 15 y conserva la testigo`() {
        val board = rowTwoPlusColumnFive
        assertEquals(16, board.count) // 8 + 8 - 1 interseccion + 1 testigo

        val result = resolve(board)

        assertEquals(listOf(2), result.rows)
        assertEquals(listOf(5), result.columns)
        assertEquals(15, result.clearedCells.size) // AC-1a: 8 + 8 - 1
        assertTrue(Cell(2, 5) in result.clearedCells) // la interseccion cuenta una vez
        assertEquals(Board.of(listOf(Cell(6, 7))), result.board) // testigo conservada
    }

    @Test
    fun `dos filas y una columna descuentan 22 y conservan la testigo`() {
        val board = dosFilosUnaColumna
        assertEquals(23, board.count) // 8 + 8 + 8 - 2 intersecciones + 1 testigo

        val result = resolve(board)

        assertEquals(listOf(1, 4), result.rows) // ascendente
        assertEquals(listOf(6), result.columns)
        assertEquals(22, result.clearedCells.size) // AC-1b: 8 + 8 + 8 - 2
        assertTrue(Cell(1, 6) in result.clearedCells)
        assertTrue(Cell(4, 6) in result.clearedCells)
        assertEquals(Board.of(listOf(Cell(7, 0))), result.board) // testigo conservada
    }

    @Test
    fun `dos cruces borran la union sin duplicar intersecciones`() {
        val board = dosCruces
        assertEquals(29, board.count) // 8*4 - 4 intersecciones + 1 testigo

        val result = resolve(board)

        assertEquals(listOf(1, 5), result.rows)
        assertEquals(listOf(1, 5), result.columns)
        assertEquals(28, result.clearedCells.size) // 32 - 4 intersecciones
        assertEquals(Board.of(listOf(Cell(3, 3))), result.board) // testigo conservada
    }

    @Test
    fun `tablero lleno devuelve 16 lineas y 64 celdas`() {
        val board = TestFixtures.boardFromRows(List(Board.SIZE) { "XXXXXXXX" })
        assertEquals(64, board.count)

        val result = resolve(board)

        assertEquals((0 until Board.SIZE).toList(), result.rows) // 8 filas
        assertEquals((0 until Board.SIZE).toList(), result.columns) // + 8 columnas = 16 lineas
        assertEquals(16, result.rows.size + result.columns.size)
        assertEquals(64, result.clearedCells.size)
        assertEquals(Board.empty(), result.board)
    }

    @Test
    fun `una segunda resolucion sobre el tablero vacio no borra nada`() {
        val first = resolve(TestFixtures.boardFromRows(List(Board.SIZE) { "XXXXXXXX" }))

        val second = resolve(first.board)

        assertEquals(emptyList<Int>(), second.rows)
        assertEquals(emptyList<Int>(), second.columns)
        assertEquals(emptySet<Cell>(), second.clearedCells)
        assertEquals(Board.empty(), second.board)
    }

    @Test
    fun `resolve no altera el tablero de entrada`() {
        val board = dosFilosUnaColumna
        val snapshot = board.occupied.toList()

        resolve(board)

        assertEquals(snapshot, board.occupied.toList()) // contenido intacto
        assertEquals(23, board.count) // la referencia original sigue valiendo
        assertEquals(
            TestFixtures.boardFromRows(
                listOf(
                    "......X.",
                    "XXXXXXXX",
                    "......X.",
                    "......X.",
                    "XXXXXXXX",
                    "......X.",
                    "......X.",
                    "X.....X.",
                )
            ),
            board,
        )
    }

    @Test
    fun `resolve no aplica gravedad las celdas conservan sus coordenadas`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "X.......", // bloque en (0, 0), sobre la fila 7
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                "XXXXXXXX", // fila 7 completa
            )
        )

        val result = resolve(board)

        assertEquals(8, result.clearedCells.size)
        assertTrue(Cell(0, 0) in result.board.occupied) // sigue en (0, 0), no cae
        assertEquals(Board.of(listOf(Cell(0, 0))), result.board)
    }
}