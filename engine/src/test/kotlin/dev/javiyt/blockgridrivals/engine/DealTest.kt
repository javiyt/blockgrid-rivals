package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Criterios de aceptación de docs/tareas/T06.md (issue #6):
 *
 * - AC-1: con semilla 0 los tres estados son 1013904223, 1196435762 y
 *   3519870697, con índices 2, 3 y 9 (docs/REGLAS.md, «Modo Libre»).
 * - AC-2: gastar los huecos B y A deja solo C sin avanzar el generador;
 *   la reposición de tres extracciones ocurre solo al vaciarse la bandeja.
 * - AC-3: restaurar tras gastar un hueco produce la misma tanda siguiente.
 *
 * Además cubre los requisitos de prueba del punto 3 de la ficha:
 * 100 tandas reproducibles, duplicados permitidos y semilla máxima sin
 * desbordamiento. Todos los datos son constantes fijas y reproducibles
 * (norma de AGENTS.md); ningún test se desactiva.
 */
class DealTest {

    @Test
    fun `seed_cero_produce_los_estados_e_indices_del_contrato`() {
        // AC-1: cadena de extracciones con semilla 0; los números son el
        // estado DESPUÉS de cada extracción (fila draw(state) de ARQUITECTURA).
        val first = draw(0L)
        assertEquals(PieceId.of(2), first.piece)
        assertEquals(1013904223L, first.nextState)

        val second = draw(1013904223L)
        assertEquals(PieceId.of(3), second.piece)
        assertEquals(1196435762L, second.nextState)

        val third = draw(1196435762L)
        assertEquals(PieceId.of(9), third.piece)
        assertEquals(3519870697L, third.nextState)

        // Los índices corresponden a piezas del catálogo v1.
        assertEquals("parV", ShapeCatalog.byIndex(2).name)
        assertEquals("tríoH", ShapeCatalog.byIndex(3).name)
        assertEquals("escalón", ShapeCatalog.byIndex(9).name)

        // newDeal consume las tres extracciones en orden A, B, C.
        val deal = newDeal(0L)
        assertEquals(0L, deal.seed)
        assertEquals(3519870697L, deal.state)
        assertEquals(listOf(PieceId.of(2), PieceId.of(3), PieceId.of(9)), deal.tray.pieces)
        assertTrue(deal.tray.isFull)
    }

    @Test
    fun `usar_B_y_A_deja_solo_C_sin_avanzar_el_generador`() {
        // AC-2: gastar solo huecos confirmados no adelanta el generador.
        val deal = newDeal(0L)
        val afterBA = consume(consume(deal, 1), 0)

        assertEquals(Tray(listOf(null, null, PieceId.of(9))), afterBA.tray)
        assertEquals(deal.state, afterBA.state)
        assertEquals(deal.seed, afterBA.seed)
        assertFalse(afterBA.tray.isEmpty)
    }

    @Test
    fun `usar_C_repone_tres_extracciones`() {
        // AC-2: gastar el último hueco vacía la bandeja y la reposición
        // consume exactamente tres extracciones (tanda nueva en A, B, C).
        // Cadena de referencia desde semilla 0:
        //   s3 = 3519870697 (estado tras newDeal)
        //   s4 = 2868466484 -> índice 8
        //   s5 = 1649599747 -> índice 4
        //   s6 = 2670642822 -> índice 7
        val deal = newDeal(0L)
        val refilled = consume(consume(consume(deal, 1), 0), 2)

        assertEquals(2670642822L, refilled.state)
        assertEquals(Tray(listOf(PieceId.of(8), PieceId.of(4), PieceId.of(7))), refilled.tray)
        assertTrue(refilled.tray.isFull)
    }

    @Test
    fun `reponer_solo_al_vaciarse`() {
        // AC-2 (complemento): consumir un único hueco no repone ni avanza.
        val deal = newDeal(0L)
        val afterA = consume(deal, 0)
        assertEquals(Tray(listOf(null, PieceId.of(3), PieceId.of(9))), afterA.tray)
        assertEquals(deal.state, afterA.state)

        val afterB = consume(afterA, 1)
        assertEquals(Tray(listOf(null, null, PieceId.of(9))), afterB.tray)
        assertEquals(deal.state, afterB.state)
    }

    @Test
    fun `consulta_no_avanza_el_generador`() {
        // Separación extracción/consulta: leer la bandeja repetidamente
        // (previsualizar, rotar, reabrir) no altera tray, estado ni semilla.
        val deal = newDeal(0L)
        val expectedPieces = deal.tray.pieces.toList()
        repeat(10) {
            assertEquals(expectedPieces, deal.tray.pieces)
            assertEquals(3519870697L, deal.state)
            assertEquals(0L, deal.seed)
        }
        // La misma semilla reproduce la misma tanda: no hay mezcla oculta.
        assertEquals(newDeal(0L), deal)
    }

    @Test
    fun `restaurar_tras_gastar_un_hueco_reproduce_la_misma_tanda`() {
        // AC-3: tras gastar un hueco, restaurar desde datos primitivos
        // (semilla, estado s y los tres huecos con IDs opcionales) y seguir
        // jugando produce la misma tanda siguiente que la partida continua.
        val seed = 7L

        // Control: misma sesión sin interrumpir, gastando A, B y C.
        val control = consume(consume(consume(newDeal(seed), 0), 1), 2)

        // Partida que gasta el hueco A y «reabre» la app serializando a
        // primitivos y reconstruyendo el estado.
        val half = consume(newDeal(seed), 0)
        val restored = DealState(
            seed = half.seed,
            state = half.state,
            tray = Tray(half.tray.pieces.map { piece -> piece?.let { PieceId.of(it.id) } }),
        )
        assertEquals(half, restored)

        val resumed = consume(consume(restored, 1), 2)
        assertEquals(control, resumed)
    }

    @Test
    fun `cien_tandas_completas_son_reproducibles`() {
        // Ficha punto 3: 100 tandas consumidas por completo, dos ejecuciones
        // con la misma semilla dan secuencias idénticas; el estado avanza
        // exactamente tres extracciones por tanda.
        val seed = 1234567L
        val runA = playHundredTandas(seed)
        val runB = playHundredTandas(seed)
        assertEquals(runA, runB)

        runA.forEach { tray ->
            assertEquals(TRAY_EXPECTED_SIZE, tray.size)
            tray.forEach { id ->
                assertTrue("id fuera de rango: $id", id == null || id in PieceId.MIN_ID..PieceId.MAX_ID)
            }
        }
    }

    @Test
    fun `duplicados_en_una_tanda_son_validos`() {
        // Ficha punto 3: «Puede haber duplicados» (docs/REGLAS.md). La semilla
        // 2 produce en la primera tanda los índices 2, 5 y 2 (parV, codo,
        // parV); dato fijado por escaneo determinista, no aleatorio.
        val deal = newDeal(2L)
        assertEquals(
            listOf(PieceId.of(2), PieceId.of(5), PieceId.of(2)),
            deal.tray.pieces,
        )
        assertEquals(811535379L, deal.state)

        // La tanda con duplicado se consume y repone sin problema; la tanda
        // siguiente también trae un duplicado (índices 8, 8 y 1) y se acepta.
        val refilled = consume(consume(consume(deal, 0), 1), 2)
        assertEquals(503495672L, refilled.state)
        assertEquals(
            listOf(PieceId.of(8), PieceId.of(8), PieceId.of(1)),
            refilled.tray.pieces,
        )
        assertTrue(refilled.tray.isFull)
    }

    @Test
    fun `semilla_maxima_no_desborda`() {
        // Ficha punto 3: semilla 0xFFFFFFFF; todos los estados permanecen en
        // 0..0xFFFFFFFF (Long sin signo de 32 bits) y los índices en 0..11.
        val maxSeed = 0xffffffffL
        var state = maxSeed
        repeat(50) {
            val drawn = draw(state)
            assertTrue("estado negativo: ${drawn.nextState}", drawn.nextState >= 0L)
            assertTrue("estado fuera de rango: ${drawn.nextState}", drawn.nextState <= maxSeed)
            assertTrue(drawn.piece.id in PieceId.MIN_ID..PieceId.MAX_ID)
            state = drawn.nextState
        }

        val deal = newDeal(maxSeed)
        assertEquals(maxSeed, deal.seed)
        assertEquals(3, deal.tray.pieces.size)
        assertTrue(deal.tray.isFull)
        deal.tray.pieces.forEach { assertTrue(it!!.id in PieceId.MIN_ID..PieceId.MAX_ID) }
    }

    @Test
    fun `consume_rechaza_hueco_fuera_de_rango_o_ya_vacio`() {
        // Norma de ARQUITECTURA: una acción inválida no gasta nada.
        val deal = newDeal(0L)
        assertRejected { consume(deal, -1) }
        assertRejected { consume(deal, TRAY_EXPECTED_SIZE) }

        val emptyA = consume(deal, 0)
        assertRejected { consume(emptyA, 0) }

        // Las acciones rechazadas no modificaron el estado de entrada.
        assertEquals(newDeal(0L), deal)
    }

    private companion object {
        const val TRAY_EXPECTED_SIZE = 3
    }

    /**
     * Consume por completo 100 tandas desde [seed] y devuelve los IDs de
     * pieza (o null) de cada tanda en el orden en que se repartieron. El
     * estado del generador avanza tres extracciones por tanda; se verifica
     * con la cadena [nextDrawState] como control independiente.
     */
    private fun playHundredTandas(seed: Long): List<List<Int?>> {
        var deal = newDeal(seed)
        var expectedState = deal.state
        val trays = mutableListOf<List<Int?>>()
        repeat(100) {
            trays += deal.tray.pieces.map { piece -> piece?.id }
            deal = consume(consume(consume(deal, 0), 1), 2)
            repeat(TRAY_EXPECTED_SIZE) { expectedState = nextDrawState(expectedState) }
            assertEquals("el estado debe avanzar tres extracciones por tanda", expectedState, deal.state)
        }
        return trays
    }

    private inline fun assertRejected(block: () -> DealState) {
        try {
            block()
            fail("se esperaba IllegalArgumentException por acción inválida")
        } catch (expected: IllegalArgumentException) {
            // Rechazo esperado: la acción inválida no modifica nada.
        }
    }
}