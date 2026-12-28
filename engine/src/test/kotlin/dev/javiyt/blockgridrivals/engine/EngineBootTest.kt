package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM boot test (T01). Deterministic and reproducible behavior:
 * [boot] does not depend on the clock, the file system nor the call order.
 */
class EngineBootTest {

    @Test
    fun `boot returns deterministic information`() {
        val first = boot()
        val second = boot()

        // Equality by content between two successive boots.
        assertEquals(first, second)
        assertEquals(EngineInfo(name = "blockgrid-rivals-engine", version = ENGINE_VERSION), first)
    }

    @Test
    fun `boot exposes a non-empty version`() {
        val info = boot()

        assertTrue(info.version.isNotBlank())
        assertTrue(info.name.isNotBlank())
    }
}
