package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavior tests for [resolve] (docs/tasks/T05.md): detection of
 * complete rows and columns before clearing anything, union of coordinates without
 * duplicating intersections, immutability of the input, and absence of gravity.
 *
 * Reproducible fixtures built with [TestFixtures.boardFromRows]; the
 * counts in the assertions come from the task's acceptance criteria,
 * not from the implementation itself.
 */
class ResolveTest {

    /** Row 2 complete and column 5 complete, with a free witness at (6, 7). */
    private val rowTwoPlusColumnFive: Board = TestFixtures.boardFromRows(
        listOf(
            ".....X..",
            ".....X..",
            "XXXXXXXX",
            ".....X..",
            ".....X..",
            ".....X..",
            ".....X.X", // witness (6, 7), outside row 2 and column 5
            ".....X..",
        )
    )

    /** Rows 1 and 4, column 6, and a free witness at (7, 0). */
    private val twoRowsOneColumn: Board = TestFixtures.boardFromRows(
        listOf(
            "......X.",
            "XXXXXXXX", // row 1
            "......X.",
            "......X.",
            "XXXXXXXX", // row 4
            "......X.",
            "......X.",
            "X.....X.", // witness (7, 0) and column 6 in row 7
        )
    )

    /** Rows 1 and 5, columns 1 and 5, and a free witness at (3, 3). */
    private val twoCrossings: Board = TestFixtures.boardFromRows(
        listOf(
            ".X...X..",
            "XXXXXXXX", // row 1 complete
            ".X...X..",
            ".X.X.X..", // witness (3, 3)
            ".X...X..",
            "XXXXXXXX", // row 5 complete
            ".X...X..",
            ".X...X..",
        )
    )

    @Test
    fun `no complete lines clears no cells`() {
        val board = TestFixtures.checkerboard()

        val result = resolve(board)

        assertEquals(emptyList<Int>(), result.rows)
        assertEquals(emptyList<Int>(), result.columns)
        assertEquals(emptySet<Cell>(), result.clearedCells)
        assertEquals(board, result.board)
    }

    @Test
    fun `resolve of the empty board returns zero lines and zero cells`() {
        val result = resolve(Board.empty())

        assertEquals(emptyList<Int>(), result.rows)
        assertEquals(emptyList<Int>(), result.columns)
        assertEquals(emptySet<Cell>(), result.clearedCells)
        assertEquals(Board.empty(), result.board)
    }

    @Test
    fun `a complete row is cleared entirely`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "........",
                "........",
                "........",
                "XXXXXXXX", // row 3
                "........",
                "..X.....", // witness (5, 2)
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
    fun `a complete column is cleared entirely`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.....",
                "..X.X...", // witness (6, 4)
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
    fun `two complete rows are cleared together`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "........",
                "XXXXXXXX", // row 1
                "........",
                "........",
                "........",
                "XXXXXXXX", // row 5
                "........",
                "...X....", // witness (7, 3)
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
    fun `a row and column crossing subtracts 15 and keeps the witness`() {
        val board = rowTwoPlusColumnFive
        assertEquals(16, board.count) // 8 + 8 - 1 intersection + 1 witness

        val result = resolve(board)

        assertEquals(listOf(2), result.rows)
        assertEquals(listOf(5), result.columns)
        assertEquals(15, result.clearedCells.size) // AC-1a: 8 + 8 - 1
        assertTrue(Cell(2, 5) in result.clearedCells) // the intersection counts once
        assertEquals(Board.of(listOf(Cell(6, 7))), result.board) // witness kept
    }

    @Test
    fun `two rows and one column subtract 22 and keep the witness`() {
        val board = twoRowsOneColumn
        assertEquals(23, board.count) // 8 + 8 + 8 - 2 intersections + 1 witness

        val result = resolve(board)

        assertEquals(listOf(1, 4), result.rows) // ascending
        assertEquals(listOf(6), result.columns)
        assertEquals(22, result.clearedCells.size) // AC-1b: 8 + 8 + 8 - 2
        assertTrue(Cell(1, 6) in result.clearedCells)
        assertTrue(Cell(4, 6) in result.clearedCells)
        assertEquals(Board.of(listOf(Cell(7, 0))), result.board) // witness kept
    }

    @Test
    fun `two crossings clear the union without duplicating intersections`() {
        val board = twoCrossings
        assertEquals(29, board.count) // 8*4 - 4 intersections + 1 witness

        val result = resolve(board)

        assertEquals(listOf(1, 5), result.rows)
        assertEquals(listOf(1, 5), result.columns)
        assertEquals(28, result.clearedCells.size) // 32 - 4 intersections
        assertEquals(Board.of(listOf(Cell(3, 3))), result.board) // witness kept
    }

    @Test
    fun `full board returns 16 lines and 64 cells`() {
        val board = TestFixtures.boardFromRows(List(Board.SIZE) { "XXXXXXXX" })
        assertEquals(64, board.count)

        val result = resolve(board)

        assertEquals((0 until Board.SIZE).toList(), result.rows) // 8 rows
        assertEquals((0 until Board.SIZE).toList(), result.columns) // + 8 columns = 16 lines
        assertEquals(16, result.rows.size + result.columns.size)
        assertEquals(64, result.clearedCells.size)
        assertEquals(Board.empty(), result.board)
    }

    @Test
    fun `a second resolve on the empty board clears nothing`() {
        val first = resolve(TestFixtures.boardFromRows(List(Board.SIZE) { "XXXXXXXX" }))

        val second = resolve(first.board)

        assertEquals(emptyList<Int>(), second.rows)
        assertEquals(emptyList<Int>(), second.columns)
        assertEquals(emptySet<Cell>(), second.clearedCells)
        assertEquals(Board.empty(), second.board)
    }

    @Test
    fun `resolve does not alter the input board`() {
        val board = twoRowsOneColumn
        val snapshot = board.occupied.toList()

        resolve(board)

        assertEquals(snapshot, board.occupied.toList()) // content intact
        assertEquals(23, board.count) // the original reference is still valid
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
    fun `resolve does not apply gravity the cells keep their coordinates`() {
        val board = TestFixtures.boardFromRows(
            listOf(
                "X.......", // block at (0, 0), on row 7
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                "XXXXXXXX", // row 7 complete
            )
        )

        val result = resolve(board)

        assertEquals(8, result.clearedCells.size)
        assertTrue(Cell(0, 0) in result.board.occupied) // stays at (0, 0), does not fall
        assertEquals(Board.of(listOf(Cell(0, 0))), result.board)
    }
}