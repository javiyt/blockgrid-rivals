package dev.javiyt.blockgridrivals.engine

/**
 * Offset of a shape with respect to its anchor: the top-left corner of its
 * box, even if that corner is empty (docs/RULES.md).
 * After normalizing, row and column are greater than or equal to zero and the
 * minimum of each axis is 0.
 */
data class Offset(val row: Int, val column: Int)

/**
 * Normalized shape of the catalog: unique offsets anchored at the top-left
 * corner of the occupancy. Exposes size, width, height and occupancy.
 * Construction requires non-empty, unique and normalized offsets;
 * the codes are decoded with [ShapeDecoder].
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

    /** Number of occupied cells of the shape. */
    val size: Int get() = offsets.size

    /** Width of the shape's box, in cells. */
    val width: Int get() = offsets.maxOf { it.column } + 1

    /** Height of the shape's box, in cells. */
    val height: Int get() = offsets.maxOf { it.row } + 1

    /** True if [offset] is an occupied cell of the shape. */
    fun contains(offset: Offset): Boolean = offset in offsets
}

/**
 * Decoder of shape codes: rows of `X` (occupied) and `.` (empty)
 * separated by `/`, as in the «Catalog v1» table of docs/RULES.md.
 */
object ShapeDecoder {

    /**
     * Decodes [code] into unique and normalized offsets (row and column
     * minimums to 0). Rejects with [IllegalArgumentException] empty
     * codes, empty rows, characters other than `X`/`.` or empty occupancy;
     * it never silently produces an empty shape.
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
