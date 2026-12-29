package dev.javiyt.blockgridrivals.engine

/**
 * Catálogo v1 de formas (docs/REGLAS.md, «Catálogo v1 y reparto»): doce
 * formas en el orden contractual de índices 0–11. Los códigos son la única
 * fuente de geometría y [ShapeDecoder] los normaliza al construir el catálogo.
 * Las mismas cadenas aparecen en content/campaign.json (clave «shapes»).
 */
object ShapeCatalog {

    /** Las doce formas en el orden explícito del contrato (índice = posición). */
    val shapes: List<Shape> = listOf(
        Shape(PieceId.of(0), "punto", "X", ShapeDecoder.decode("X")),
        Shape(PieceId.of(1), "parH", "XX", ShapeDecoder.decode("XX")),
        Shape(PieceId.of(2), "parV", "X/X", ShapeDecoder.decode("X/X")),
        Shape(PieceId.of(3), "tríoH", "XXX", ShapeDecoder.decode("XXX")),
        Shape(PieceId.of(4), "tríoV", "X/X/X", ShapeDecoder.decode("X/X/X")),
        Shape(PieceId.of(5), "codo", "X./XX", ShapeDecoder.decode("X./XX")),
        Shape(PieceId.of(6), "ángulo", ".X/XX", ShapeDecoder.decode(".X/XX")),
        Shape(PieceId.of(7), "cuadro", "XX/XX", ShapeDecoder.decode("XX/XX")),
        Shape(PieceId.of(8), "te", "XXX/.X.", ShapeDecoder.decode("XXX/.X.")),
        Shape(PieceId.of(9), "escalón", ".XX/XX.", ShapeDecoder.decode(".XX/XX.")),
        Shape(PieceId.of(10), "vara", "XXXX", ShapeDecoder.decode("XXXX")),
        Shape(PieceId.of(11), "silla", "X./X./XX", ShapeDecoder.decode("X./X./XX")),
    )

    /**
     * Entrada del catálogo por índice contractual 0–11; rechaza índices
     * fuera de rango.
     */
    fun byIndex(index: Int): Shape {
        require(index in shapes.indices) { "catalog index $index outside 0..${shapes.lastIndex}" }
        return shapes[index]
    }

    /**
     * Entrada del catálogo por identificador estable; rechaza IDs que no
     * pertenezcan al catálogo.
     */
    fun byId(id: PieceId): Shape =
        shapes.firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("unknown piece id ${id.id}")
}