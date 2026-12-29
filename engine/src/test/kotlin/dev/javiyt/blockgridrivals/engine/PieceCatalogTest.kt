package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * AC-1 (docs/tareas/T03.md): el catálogo expone las doce formas del contrato
 * en el orden explícito de índices 0–11, con la geometría documentada en la
 * tabla «Catálogo v1» de docs/REGLAS.md y los tamaños
 * 1,2,2,3,3,3,3,4,4,4,4,4.
 *
 * Cada fila del parámetro ancla índice, identificador, código, desplazamientos
 * y tamaño de una forma concreta; las filas están en el orden contractual.
 */
@RunWith(Parameterized::class)
class PieceCatalogTest(
    private val index: Int,
    private val expectedName: String,
    private val expectedCode: String,
    private val expectedSize: Int,
    private val expectedOffsets: List<Offset>,
) {

    @Test
    fun `la forma del contrato tiene indice nombre codigo geometria y tamano esperados`() {
        val shape = ShapeCatalog.shapes[index]

        assertEquals(index, shape.id.id)
        assertEquals(expectedName, shape.name)
        assertEquals(expectedCode, shape.code)
        assertEquals(expectedOffsets, shape.offsets)
        assertEquals(expectedSize, shape.size)
        assertEquals(expectedOffsets.maxOf { it.column } + 1, shape.width)
        assertEquals(expectedOffsets.maxOf { it.row } + 1, shape.height)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} {1}")
        fun params(): List<Array<Any>> = listOf(
            arrayOf<Any>(0, "punto", "X", 1, listOf(Offset(0, 0))),
            arrayOf<Any>(1, "parH", "XX", 2, listOf(Offset(0, 0), Offset(0, 1))),
            arrayOf<Any>(2, "parV", "X/X", 2, listOf(Offset(0, 0), Offset(1, 0))),
            arrayOf<Any>(3, "tríoH", "XXX", 3, listOf(Offset(0, 0), Offset(0, 1), Offset(0, 2))),
            arrayOf<Any>(4, "tríoV", "X/X/X", 3, listOf(Offset(0, 0), Offset(1, 0), Offset(2, 0))),
            arrayOf<Any>(5, "codo", "X./XX", 3, listOf(Offset(0, 0), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(6, "ángulo", ".X/XX", 3, listOf(Offset(0, 1), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(7, "cuadro", "XX/XX", 4, listOf(Offset(0, 0), Offset(0, 1), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(8, "te", "XXX/.X.", 4, listOf(Offset(0, 0), Offset(0, 1), Offset(0, 2), Offset(1, 1))),
            arrayOf<Any>(9, "escalón", ".XX/XX.", 4, listOf(Offset(0, 1), Offset(0, 2), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(10, "vara", "XXXX", 4, listOf(Offset(0, 0), Offset(0, 1), Offset(0, 2), Offset(0, 3))),
            arrayOf<Any>(11, "silla", "X./X./XX", 4, listOf(Offset(0, 0), Offset(1, 0), Offset(2, 0), Offset(2, 1))),
        )
    }
}