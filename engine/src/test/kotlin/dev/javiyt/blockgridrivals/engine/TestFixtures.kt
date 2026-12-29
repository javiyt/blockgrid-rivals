package dev.javiyt.blockgridrivals.engine

/**
 * Test fixtures of T03 (docs/tasks/T03.md): boards built from
 * rows (eight strings of eight characters, like the level in
 * content/campaign.json) and checkerboards.
 *
 * Only `.` (free cell) and `X` (block) are accepted; the gems `*` belong
 * to later tasks and are rejected here explicitly.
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
