package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Prueba JVM de arranque (T01). Comportamiento determinista y reproducible:
 * [boot] no depende del reloj, del sistema de ficheros ni del orden de llamadas.
 */
class EngineBootTest {

    @Test
    fun `boot devuelve informacion determinista`() {
        val first = boot()
        val second = boot()

        // Igualdad por contenido entre dos arranques sucesivos.
        assertEquals(first, second)
        assertEquals(EngineInfo(name = "blockgrid-rivals-engine", version = ENGINE_VERSION), first)
    }

    @Test
    fun `boot expone una version no vacia`() {
        val info = boot()

        assertTrue(info.version.isNotBlank())
        assertTrue(info.name.isNotBlank())
    }
}
