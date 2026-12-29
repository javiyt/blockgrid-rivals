package dev.javiyt.blockgridrivals.engine

/**
 * Desplazamiento de una forma respecto a su ancla: la esquina superior
 * izquierda de su caja, aunque dicha esquina esté vacía (docs/REGLAS.md).
 * Tras normalizar, fila y columna son mayores o iguales que cero y el mínimo
 * de cada eje es 0.
 */
data class Offset(val row: Int, val column: Int)

/**
 * Forma normalizada del catálogo: desplazamientos únicos anclados en la
 * esquina superior izquierda de la ocupación. Expone tamaño, anchura, altura
 * y ocupación. La construcción exige offsets no vacíos, únicos y normalizados;
 * los códigos se decodifican con [ShapeDecoder].
 */
data class Shape(
    val id: PieceId,
    val name: String,
    val code: String,
    val offsets: List<Offset>,
) {

    init {
        require(offsets.isNotEmpty()) { "shape $name has no occupied cells" }
        require(offsets.toSet().size == offsets.size) { "shape $name has duplicated offsets" }
        require(offsets.minOf { it.row } == 0 && offsets.minOf { it.column } == 0) {
            "shape $name is not normalized to the top-left anchor"
        }
    }

    /** Número de casillas ocupadas de la forma. */
    val size: Int get() = offsets.size

    /** Anchura de la caja de la forma, en casillas. */
    val width: Int get() = offsets.maxOf { it.column } + 1

    /** Altura de la caja de la forma, en casillas. */
    val height: Int get() = offsets.maxOf { it.row } + 1

    /** Verdadero si [offset] es una casilla ocupada de la forma. */
    fun contains(offset: Offset): Boolean = offset in offsets
}

/**
 * Decodificador de códigos de forma: filas de `X` (ocupado) y `.` (hueco)
 * separadas por `/`, como en la tabla «Catálogo v1» de docs/REGLAS.md.
 */
object ShapeDecoder {

    /**
     * Decodifica [code] a desplazamientos únicos y normalizados (mínimos de
     * fila y columna a 0). Rechaza con [IllegalArgumentException] códigos
     * vacíos, filas vacías, caracteres distintos de `X`/`.` u ocupación vacía;
     * nunca produce una forma vacía en silencio.
     */
    fun decode(code: String): List<Offset> {
        require(code.isNotEmpty()) { "shape code is empty" }
        val rows = code.split('/')
        require(rows.none { it.isEmpty() }) { "shape code has empty rows" }
        rows.forEach { row ->
            require(row.all { it == 'X' || it == '.' }) {
                "shape code has invalid character (only X and . allowed)"
            }
        }
        val occupied = ArrayList<Offset>(code.length)
        rows.forEachIndexed { row, text ->
            text.forEachIndexed { column, symbol ->
                if (symbol == 'X') occupied += Offset(row, column)
            }
        }
        require(occupied.isNotEmpty()) { "shape code has no occupied cells" }
        val minRow = occupied.minOf { it.row }
        val minColumn = occupied.minOf { it.column }
        return occupied.map { Offset(it.row - minRow, it.column - minColumn) }
    }
}