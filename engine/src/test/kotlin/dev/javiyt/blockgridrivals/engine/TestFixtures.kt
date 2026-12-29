package dev.javiyt.blockgridrivals.engine

/**
 * Test fixtures of T03 (docs/tasks/T03.md): boards built from
 * rows (eight strings of eight characters, like the level in
 * content/campaign.json) and checkerboards.
 *
 * [boardFromRows] only accepts `.` (free cell) and `X` (block): the
 * gems `*` are rejected there explicitly (its regression contract).
 * [boardAndGemsFromRows] adds the gem variant of T13
 * (docs/tasks/T13.md, point 1): gems are marked occupancy, returned
 * both as occupied cells and as the gem marker set.
 */
object TestFixtures {

    /**
     * Builds a board from eight rows of eight characters (`.` free,
     * `X` occupied). Rejects a number of rows different from [Board.SIZE],
     * rows of incorrect length or characters other than `.`/`X`.
     */
    fun boardFromRows(rows: List<String>): Board {
        require(rows.size == Board.SIZE) { "expected ${Board.SIZE} rows, got ${rows.size}" }
        rows.forEachIndexed { index, row ->
            require(row.length == Board.SIZE) {
                "row $index has length ${row.length}, expected ${Board.SIZE}"
            }
        }
        val cells = ArrayList<Cell>(32)
        rows.forEachIndexed { row, text ->
            text.forEachIndexed { column, symbol ->
                when (symbol) {
                    'X' -> cells += Cell(row, column)
                    '.' -> Unit
                    else -> throw IllegalArgumentException(
                        "row $row has invalid character '$symbol' (only . and X allowed)"
                    )
                }
            }
        }
        return Board.of(cells)
    }

    /**
     * Builds a board and its gem cells from eight rows of eight
     * characters (`.` free, `X` occupied, `*` gem). A gem is marked
     * occupancy (docs/tasks/T13.md, point 1): its cell is returned both
     * inside the board and inside the gem set. Rejects a number of rows
     * different from [Board.SIZE], rows of incorrect length or
     * characters other than `.`/`X`/`*`.
     */
    fun boardAndGemsFromRows(rows: List<String>): Pair<Board, Set<Cell>> {
        require(rows.size == Board.SIZE) { "expected ${Board.SIZE} rows, got ${rows.size}" }
        rows.forEachIndexed { index, row ->
            require(row.length == Board.SIZE) {
                "row $index has length ${row.length}, expected ${Board.SIZE}"
            }
        }
        val cells = ArrayList<Cell>(32)
        val gems = ArrayList<Cell>(8)
        rows.forEachIndexed { row, text ->
            text.forEachIndexed { column, symbol ->
                when (symbol) {
                    'X' -> cells += Cell(row, column)
                    '*' -> {
                        cells += Cell(row, column)
                        gems += Cell(row, column)
                    }
                    '.' -> Unit
                    else -> throw IllegalArgumentException(
                        "row $row has invalid character '$symbol' (only . X and * allowed)"
                    )
                }
            }
        }
        return Board.of(cells) to gems.toSet()
    }

    /**
     * Reference checkerboard: cell occupied when `(row + column)` is even,
     * the same pattern that the reference cases of docs/RULES.md describe.
     */
    fun checkerboard(): Board {
        val cells = (0 until Board.SIZE).flatMap { row ->
            (0 until Board.SIZE)
                .filter { column -> (row + column) % 2 == 0 }
                .map { column -> Cell(row, column) }
        }
        return Board.of(cells)
    }
}
