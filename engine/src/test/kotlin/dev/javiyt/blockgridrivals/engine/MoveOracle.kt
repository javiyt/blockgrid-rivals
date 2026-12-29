package dev.javiyt.blockgridrivals.engine

/**
 * Independent oracle of T11 (docs/tasks/T11.md, sheet point 2): an
 * enumerator per grid that contrasts [hasMove] and the set of complete
 * lines. Following the precedent of PlacementSweepTest, the oracle does
 * not call inspect, place, resolve, hasMove nor the defeat check of
 * [play]: it recalculates the geometry from the normalized offsets of
 * the catalog and the occupancy of the board, and decides the expected
 * answer by itself.
 */
object MoveOracle {

    /**
     * True when some non-null piece of [tray] fits in at least one of
     * the 64 anchors of [board]. Recalculated per grid: for each piece
     * and each anchor, every shape offset must fall inside the board
     * and on a free cell.
     */
    fun hasMove(board: Board, tray: Tray): Boolean {
        val pieces = tray.pieces.filterNotNull()
        if (pieces.isEmpty()) return false
        return pieces.any { piece -> fits(board, ShapeCatalog.byId(piece)) }
    }

    /** Indices of the complete rows of [board], in ascending order. */
    fun completeRows(board: Board): List<Int> =
        (0 until Board.SIZE).filter { row ->
            (0 until Board.SIZE).all { column -> Cell(row, column) in board.occupied }
        }

    /** Indices of the complete columns of [board], in ascending order. */
    fun completeColumns(board: Board): List<Int> =
        (0 until Board.SIZE).filter { column ->
            (0 until Board.SIZE).all { row -> Cell(row, column) in board.occupied }
        }

    /** Union of the cells of the complete rows and columns of [board]. */
    fun completeCells(board: Board): Set<Cell> =
        (completeRows(board).flatMap { row -> (0 until Board.SIZE).map { column -> Cell(row, column) } } +
            completeColumns(board).flatMap { column -> (0 until Board.SIZE).map { row -> Cell(row, column) } }
        ).toSet()

    private fun fits(board: Board, shape: Shape): Boolean =
        (0 until Board.SIZE).any { anchorRow ->
            (0 until Board.SIZE).any { anchorColumn ->
                shape.offsets.all { offset ->
                    val row = anchorRow + offset.row
                    val column = anchorColumn + offset.column
                    row in 0 until Board.SIZE &&
                        column in 0 until Board.SIZE &&
                        Cell(row, column) !in board.occupied
                }
            }
        }
}