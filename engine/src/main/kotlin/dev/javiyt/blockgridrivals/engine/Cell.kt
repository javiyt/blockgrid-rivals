package dev.javiyt.blockgridrivals.engine

/**
 * Cell of the 8×8 board (docs/RULES.md, «Board and tray»).
 *
 * Coordinates `(row, column)` with origin at the top left and values
 * 0..7. Value model with equality by content; the construction validates
 * the bounds, so `(0, 8)` or `(-1, 0)` cannot exist as a cell.
 */
data class Cell(val row: Int, val column: Int) {

    init {
        require(row in 0 until Board.SIZE) { "row $row outside 0..${Board.SIZE - 1}" }
        require(column in 0 until Board.SIZE) { "column $column outside 0..${Board.SIZE - 1}" }
    }

    companion object {
        /**
         * Returns the cell `(row, column)` or `null` if it falls outside the
         * board; invalid coordinates are never converted into indices.
         */
        fun of(row: Int, column: Int): Cell? =
            if (row in 0 until Board.SIZE && column in 0 until Board.SIZE) {
                Cell(row, column)
            } else {
                null
            }
    }
}
