package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-2 and R-3 (docs/tasks/T03.md): the decoder accepts `X`/`.` codes by
 * rows separated by `/`, produces unique and normalized offsets
 * (anchor at the top-left corner of the occupancy) and rejects shapes
 * empty and invalid data with an explicit error.
 */
class ShapeDecodeTest {

    @Test
    fun `it decodes X and dot rows separated by slash`() {
        val offsets = ShapeDecoder.decode("X./XX")

        assertEquals(listOf(Offset(0, 0), Offset(1, 0), Offset(1, 1)), offsets)
    }

    @Test
    fun `it normalizes anchoring the top-left corner of the occupancy`() {
        // The row and column minimum become 0 without altering the relative geometry.
        val offsets = ShapeDecoder.decode(".X/.X")

        assertEquals(listOf(Offset(0, 0), Offset(1, 0)), offsets)
    }

    @Test
    fun `an already normalized shape does not change when decoded`() {
        val offsets = ShapeDecoder.decode(".X/XX")

        assertEquals(listOf(Offset(0, 1), Offset(1, 0), Offset(1, 1)), offsets)
    }

    @Test
    fun `the decoded shape exposes size width height and occupancy`() {
        val shape = Shape(
            id = PieceId.of(6),
            name = "angle",
            code = ".X/XX",
            offsets = ShapeDecoder.decode(".X/XX"),
        )

        assertEquals(3, shape.size)
        assertEquals(2, shape.width)
        assertEquals(2, shape.height)
        assertTrue(shape.contains(Offset(0, 1)))
        assertTrue(shape.contains(Offset(1, 0)))
        assertFalse(shape.contains(Offset(0, 0)))
    }

    @Test
    fun `it rejects empty codes and codes without occupied cells`() {
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode(".") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("../..") }
    }

    @Test
    fun `it rejects empty rows`() {
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("X//X") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("/X") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("X/") }
    }

    @Test
    fun `it rejects characters other than X and dot`() {
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("XO") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("x/x") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("*") }
    }
}
