package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-2 y R-3 (docs/tareas/T03.md): el decodificador acepta códigos `X`/`.` por
 * filas separadas por `/`, produce desplazamientos únicos y normalizados
 * (ancla en la esquina superior izquierda de la ocupación) y rechaza formas
 * vacías y datos inválidos con un error explícito.
 */
class ShapeDecodeTest {

    @Test
    fun `decodifica filas X y punto separadas por barra`() {
        val offsets = ShapeDecoder.decode("X./XX")

        assertEquals(listOf(Offset(0, 0), Offset(1, 0), Offset(1, 1)), offsets)
    }

    @Test
    fun `normaliza anclando la esquina superior izquierda de la ocupacion`() {
        // El mínimo de fila y columna pasa a 0 sin alterar la geometría relativa.
        val offsets = ShapeDecoder.decode(".X/.X")

        assertEquals(listOf(Offset(0, 0), Offset(1, 0)), offsets)
    }

    @Test
    fun `una forma ya normalizada no cambia al decodificar`() {
        val offsets = ShapeDecoder.decode(".X/XX")

        assertEquals(listOf(Offset(0, 1), Offset(1, 0), Offset(1, 1)), offsets)
    }

    @Test
    fun `la forma decodificada expone tamano anchura altura y ocupacion`() {
        val shape = Shape(
            id = PieceId.of(6),
            name = "ángulo",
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
    fun `rechaza codigos vacios y sin casillas ocupadas`() {
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode(".") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("../..") }
    }

    @Test
    fun `rechaza filas vacias`() {
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("X//X") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("/X") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("X/") }
    }

    @Test
    fun `rechaza caracteres distintos de X y punto`() {
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("XO") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("x/x") }
        assertThrows(IllegalArgumentException::class.java) { ShapeDecoder.decode("*") }
    }
}