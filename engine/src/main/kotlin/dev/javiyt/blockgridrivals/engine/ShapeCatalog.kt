package dev.javiyt.blockgridrivals.engine

/**
 * Catalog v1 of shapes (docs/RULES.md, «Catalog v1 and dealing»): twelve
 * shapes in the contractual order of indices 0–11. The codes are the only
 * source of geometry and [ShapeDecoder] normalizes them when building the catalog.
 * The same strings appear in content/campaign.json (key «shapes»).
 */
object ShapeCatalog {

    /** The twelve shapes in the explicit order of the contract (index = position). */
    val shapes: List<Shape> = listOf(
        Shape(PieceId.of(0), "dot", "X", ShapeDecoder.decode("X")),
        Shape(PieceId.of(1), "pairH", "XX", ShapeDecoder.decode("XX")),
        Shape(PieceId.of(2), "pairV", "X/X", ShapeDecoder.decode("X/X")),
        Shape(PieceId.of(3), "trioH", "XXX", ShapeDecoder.decode("XXX")),
        Shape(PieceId.of(4), "trioV", "X/X/X", ShapeDecoder.decode("X/X/X")),
        Shape(PieceId.of(5), "elbow", "X./XX", ShapeDecoder.decode("X./XX")),
        Shape(PieceId.of(6), "angle", ".X/XX", ShapeDecoder.decode(".X/XX")),
        Shape(PieceId.of(7), "square", "XX/XX", ShapeDecoder.decode("XX/XX")),
        Shape(PieceId.of(8), "tee", "XXX/.X.", ShapeDecoder.decode("XXX/.X.")),
        Shape(PieceId.of(9), "step", ".XX/XX.", ShapeDecoder.decode(".XX/XX.")),
        Shape(PieceId.of(10), "bar", "XXXX", ShapeDecoder.decode("XXXX")),
        Shape(PieceId.of(11), "chair", "X./X./XX", ShapeDecoder.decode("X./X./XX")),
    )

    /**
     * Catalog entry by contractual index 0–11; rejects indices
     * out of range.
     */
    fun byIndex(index: Int): Shape {
        require(index in shapes.indices) { "catalog index $index outside 0..${shapes.lastIndex}" }
        return shapes[index]
    }

    /**
     * Catalog entry by stable identifier; rejects IDs that do not
     * belong to the catalog.
     */
    fun byId(id: PieceId): Shape =
        shapes.firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("unknown piece id ${id.id}")
}
