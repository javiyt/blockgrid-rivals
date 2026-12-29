package dev.javiyt.blockgridrivals.engine

/**
 * Fixtures de prueba de T03 (docs/tareas/T03.md): tableros construidos a
 * partir de filas (ocho cadenas de ocho caracteres, como las del nivel en
 * content/campaign.json) y dameros.
 *
 * Solo se aceptan `.` (casilla libre) y `X` (bloque); las gemas `*` pertenecen
 * a tareas posteriores y se rechazan aquí de forma explícita.
 */
object TestFixtures {

    /**
     * Construye un tablero desde ocho filas de ocho caracteres (`.` libre,
     * `X` ocupado). Rechaza un número de filas distinto de [Board.SIZE],
     * filas de longitud incorrecta o caracteres distintos de `.`/`X`.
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
     * Damero de referencia: casilla ocupada cuando `(fila + columna)` es par,
     * el mismo patrón que describen los casos de referencia de docs/REGLAS.md.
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