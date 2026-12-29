package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * R-1 (docs/tareas/T03.md): los doce identificadores del catálogo v1 son
 * estables e independientes del ordinal de un enum. La tabla anclada reproduce
 * la columna «ID» de docs/REGLAS.md («Catálogo v1 y reparto») y las cadenas
 * «shapes» de content/campaign.json.
 */
class PieceIdTest {

    @Test
    fun `doce identificadores en el orden explicito del contrato`() {
        val expectedNames = listOf(
            "punto", "parH", "parV", "tríoH", "tríoV", "codo",
            "ángulo", "cuadro", "te", "escalón", "vara", "silla",
        )

        assertEquals(12, ShapeCatalog.shapes.size)
        assertEquals(expectedNames, ShapeCatalog.shapes.map { it.name })
        assertEquals((0..11).toList(), ShapeCatalog.shapes.map { it.id.id })
    }

    @Test
    fun `tamanos del catalogo son 1 2 2 3 3 3 3 4 4 4 4 4 y suman 37`() {
        val sizes = ShapeCatalog.shapes.map { it.size }

        // La suma derivada de la lista documentada es 37 (1+2+2+4×3+5×4);
        // ni la issue ni docs/REGLAS.md fijan un total distinto.
        assertEquals(listOf(1, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 4), sizes)
        assertEquals(37, sizes.sum())
    }

    @Test
    fun `PieceId of acepta el rango del catalogo y rechaza el resto`() {
        (0..11).forEach { id ->
            assertEquals(id, PieceId.of(id).id)
        }
        assertThrows(IllegalArgumentException::class.java) { PieceId.of(-1) }
        assertThrows(IllegalArgumentException::class.java) { PieceId.of(12) }
    }

    @Test
    fun `los codigos del catalogo coinciden con las cadenas de campaign json`() {
        // Cadenas literales de content/campaign.json (clave «shapes»), copiadas
        // aquí para mantener :engine sin E/S (docs/ARQUITECTURA.md). Si el JSON
        // o docs/REGLAS.md cambian, esta prueba debe actualizarse a la vez.
        val campaignShapes = listOf(
            "X", "XX", "X/X", "XXX", "X/X/X", "X./XX",
            ".X/XX", "XX/XX", "XXX/.X.", ".XX/XX.", "XXXX", "X./X./XX",
        )

        assertEquals(campaignShapes, ShapeCatalog.shapes.map { it.code })
    }
}