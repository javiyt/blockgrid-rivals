package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * AC-1 (docs/tasks/T03.md): the catalog exposes the twelve shapes of the
 * contract in the explicit order of indices 0–11, with the geometry documented
 * in the «Catalog v1» table of docs/RULES.md and the sizes
 * 1,2,2,3,3,3,3,4,4,4,4,4.
 *
 * Each row of the parameter pins the index, identifier, code, offsets
 * and size of a specific shape; the rows are in the contractual order.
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
    fun `the shape of the contract has the expected index name code geometry and size`() {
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
            arrayOf<Any>(0, "dot", "X", 1, listOf(Offset(0, 0))),
            arrayOf<Any>(1, "pairH", "XX", 2, listOf(Offset(0, 0), Offset(0, 1))),
            arrayOf<Any>(2, "pairV", "X/X", 2, listOf(Offset(0, 0), Offset(1, 0))),
            arrayOf<Any>(3, "trioH", "XXX", 3, listOf(Offset(0, 0), Offset(0, 1), Offset(0, 2))),
            arrayOf<Any>(4, "trioV", "X/X/X", 3, listOf(Offset(0, 0), Offset(1, 0), Offset(2, 0))),
            arrayOf<Any>(5, "elbow", "X./XX", 3, listOf(Offset(0, 0), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(6, "angle", ".X/XX", 3, listOf(Offset(0, 1), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(7, "square", "XX/XX", 4, listOf(Offset(0, 0), Offset(0, 1), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(8, "tee", "XXX/.X.", 4, listOf(Offset(0, 0), Offset(0, 1), Offset(0, 2), Offset(1, 1))),
            arrayOf<Any>(9, "step", ".XX/XX.", 4, listOf(Offset(0, 1), Offset(0, 2), Offset(1, 0), Offset(1, 1))),
            arrayOf<Any>(10, "bar", "XXXX", 4, listOf(Offset(0, 0), Offset(0, 1), Offset(0, 2), Offset(0, 3))),
            arrayOf<Any>(11, "chair", "X./X./XX", 4, listOf(Offset(0, 0), Offset(1, 0), Offset(2, 0), Offset(2, 1))),
        )
    }
}
