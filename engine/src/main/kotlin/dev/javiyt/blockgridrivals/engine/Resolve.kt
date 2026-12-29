package dev.javiyt.blockgridrivals.engine

/**
 * Result of [resolve]: the clean board, the ascending indices of the
 * complete rows and columns, and the union of the removed cells. Pure
 * data, independent of rendering and scoring
 * (docs/ARCHITECTURE.md, `resolve` contract; docs/tasks/T05.md).
 *
 * It includes no points or animation effects: they are out of scope
 * for T05. Gems are occupied cells; collecting them belongs to
 * later tasks (the test fixtures already reject `*` explicitly).
 */
data class Resolution(
    /** Resulting board after removing the union of complete cells. */
    val board: Board,

    /** Indices of complete rows, in ascending order. */
    val rows: List<Int>,

    /** Indices of complete columns, in ascending order. */
    val columns: List<Int>,

    /**
     * Union of the cells of all complete lines. A cell in
     * two lines at once (intersection) appears only once.
     */
    val clearedCells: Set<Cell>,
)

/**
 * Resolves complete rows and columns on [board] (docs/RULES.md,
 * "Resolving a move"; docs/tasks/T05.md).
 *
 * It detects the complete indices on both axes **before** emptying anything and
 * then removes their union: a cell located in a complete row and column
 * is subtracted only once. Returns the final board, the
 * indices, and the removed cells as data (see [Resolution]).
 *
 * Pure function without effects: it does not mutate [board] (the engine models are
 * by value), it does not apply gravity — surviving cells keep their
 * `(row, column)` coordinates — and it does not add points or start animations.
 * Any [Board] is valid input, including empty ones and ones with
 * no complete line, in which case the result is empty.
 */
fun resolve(board: Board): Resolution {
    val rows = (0 until Board.SIZE).filter { row ->
        (0 until Board.SIZE).all { column -> Cell(row, column) in board.occupied }
    }
    val columns = (0 until Board.SIZE).filter { column ->
        (0 until Board.SIZE).all { row -> Cell(row, column) in board.occupied }
    }
    val clearedCells =
        (rows.flatMap { row -> (0 until Board.SIZE).map { column -> Cell(row, column) } } +
            columns.flatMap { column -> (0 until Board.SIZE).map { row -> Cell(row, column) } }
        ).toSet()
    return Resolution(
        board = Board(board.occupied - clearedCells),
        rows = rows,
        columns = columns,
        clearedCells = clearedCells,
    )
}