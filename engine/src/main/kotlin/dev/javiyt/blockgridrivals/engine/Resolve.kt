package dev.javiyt.blockgridrivals.engine

/**
 * Resultado de [resolve]: el tablero limpio, los índices ascendentes de las
 * filas y columnas completas y la unión de las casillas retiradas. Datos
 * puros, independientes del renderizado y de la puntuación
 * (docs/ARQUITECTURA.md, contrato de `resolve`; docs/tareas/T05.md).
 *
 * No incluye puntos ni efectos de animación: quedan fuera del alcance de
 * T05. Las gemas son casillas ocupadas; su recogida corresponde a tareas
 * posteriores (los fixtures de prueba ya rechazan `*` de forma explícita).
 */
data class Resolution(
    /** Tablero resultante tras retirar la unión de casillas completas. */
    val board: Board,

    /** Índices de fila completas, en orden ascendente. */
    val rows: List<Int>,

    /** Índices de columna completa, en orden ascendente. */
    val columns: List<Int>,

    /**
     * Unión de las casillas de todas las líneas completas. Una casilla en
     * dos líneas a la vez (intersección) aparece una sola vez.
     */
    val clearedCells: Set<Cell>,
)

/**
 * Resuelve filas y columnas completas sobre [board] (docs/REGLAS.md,
 * «Resolver una jugada»; docs/tareas/T05.md).
 *
 * Detecta los índices completos en ambos ejes **antes** de vaciar nada y
 * retira después su unión: una casilla situada en una fila y una columna
 * completas se descuenta una sola vez. Devuelve el tablero final, los
 * índices y las celdas retiradas como datos (ver [Resolution]).
 *
 * Función pura sin efectos: no muta [board] (los modelos del motor son por
 * valor), no aplica gravedad — las celdas supervivientes conservan sus
 * coordenadas `(fila, columna)` — y no suma puntos ni inicia animaciones.
 * Todo [Board] es entrada válida, incluidas las vacías y las que no tienen
 * ninguna línea completa, en cuyo caso el resultado es vacío.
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