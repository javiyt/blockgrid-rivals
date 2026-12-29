package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T06.md (issue #6):
 *
 * - AC-1: with seed 0 the three states are 1013904223, 1196435762 and
 *   3519870697, with indices 2, 3 and 9 (docs/RULES.md, «Free mode»).
 * - AC-2: spending slots B and A leaves only C without advancing the
 *   generator; the three-draw replenishment happens only when the tray
 *   empties.
 * - AC-3: restoring after spending a slot produces the same next batch.
 *
 * It also covers the test requirements of point 3 of the sheet: 100
 * reproducible batches, allowed duplicates and the maximum seed without
 * overflow. All data are fixed reproducible constants (norm of
 * AGENTS.md); no test is disabled.
 */
class DealTest {

    @Test
    fun `seed zero produces the contract states and indices`() {
        // AC-1: draw chain with seed 0; the numbers are the state AFTER
        // each draw (the draw(state) row of docs/ARCHITECTURE.md).
        val first = draw(0L)
        assertEquals(PieceId.of(2), first.piece)
        assertEquals(1013904223L, first.nextState)

        val second = draw(1013904223L)
        assertEquals(PieceId.of(3), second.piece)
        assertEquals(1196435762L, second.nextState)

        val third = draw(1196435762L)
        assertEquals(PieceId.of(9), third.piece)
        assertEquals(3519870697L, third.nextState)

        // The indices correspond to pieces of catalog v1 (docs/RULES.md).
        assertEquals("pairV", ShapeCatalog.byIndex(2).name)
        assertEquals("trioH", ShapeCatalog.byIndex(3).name)
        assertEquals("step", ShapeCatalog.byIndex(9).name)

        // newDeal consumes the three draws in the order A, B and C.
        val deal = newDeal(0L)
        assertEquals(0L, deal.seed)
        assertEquals(3519870697L, deal.state)
        assertEquals(listOf(PieceId.of(2), PieceId.of(3), PieceId.of(9)), deal.tray.pieces)
        assertTrue(deal.tray.isFull)
    }

    @Test
    fun `using B and A leaves only C without advancing the generator`() {
        // AC-2: spending only confirmed slots does not advance the generator.
        val deal = newDeal(0L)
        val afterBA = consume(consume(deal, 1), 0)

        assertEquals(Tray(listOf(null, null, PieceId.of(9))), afterBA.tray)
        assertEquals(deal.state, afterBA.state)
        assertEquals(deal.seed, afterBA.seed)
        assertFalse(afterBA.tray.isEmpty)
    }

    @Test
    fun `using C refills with three draws`() {
        // AC-2: spending the last slot empties the tray and the replenishment
        // consumes exactly three draws (new batch in A, B and C).
        // Reference chain from seed 0:
        //   s3 = 3519870697 (state after newDeal)
        //   s4 = 2868466484 -> index 8
        //   s5 = 1649599747 -> index 4
        //   s6 = 2670642822 -> index 7
        val deal = newDeal(0L)
        val refilled = consume(consume(consume(deal, 1), 0), 2)

        assertEquals(2670642822L, refilled.state)
        assertEquals(Tray(listOf(PieceId.of(8), PieceId.of(4), PieceId.of(7))), refilled.tray)
        assertTrue(refilled.tray.isFull)
    }

    @Test
    fun `refill happens only when the tray empties`() {
        // AC-2 (complement): spending a single slot does not replenish nor
        // advance the generator.
        val deal = newDeal(0L)
        val afterA = consume(deal, 0)
        assertEquals(Tray(listOf(null, PieceId.of(3), PieceId.of(9))), afterA.tray)
        assertEquals(deal.state, afterA.state)

        val afterB = consume(afterA, 1)
        assertEquals(Tray(listOf(null, null, PieceId.of(9))), afterB.tray)
        assertEquals(deal.state, afterB.state)
    }

    @Test
    fun `querying does not advance the generator`() {
        // Separation of drawing and querying: reading the tray repeatedly
        // (previewing, rotating, reopening) does not alter tray, state or
        // seed.
        val deal = newDeal(0L)
        val expectedPieces = deal.tray.pieces.toList()
        repeat(10) {
            assertEquals(expectedPieces, deal.tray.pieces)
            assertEquals(3519870697L, deal.state)
            assertEquals(0L, deal.seed)
        }
        // The same seed reproduces the same batch: no hidden shuffle.
        assertEquals(newDeal(0L), deal)
    }

    @Test
    fun `restoring after spending a slot reproduces the same next batch`() {
        // AC-3: after spending a slot, restoring from primitive data
        // (seed, state s and the three slots with optional IDs) and
        // continuing to play produces the same next batch as the
        // uninterrupted game.
        val seed = 7L

        // Control: same session without interruption, spending A, B and C.
        val control = consume(consume(consume(newDeal(seed), 0), 1), 2)

        // Game that spends slot A and «reopens» the app by serializing to
        // primitives and rebuilding the state.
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
    fun `one hundred full batches are reproducible`() {
        // Sheet point 3: 100 batches consumed completely; two runs with the
        // same seed give identical sequences; the state advances exactly
        // three draws per batch.
        val seed = 1234567L
        val runA = playHundredBatches(seed)
        val runB = playHundredBatches(seed)
        assertEquals(runA, runB)

        runA.forEach { tray ->
            assertEquals(TRAY_EXPECTED_SIZE, tray.size)
            tray.forEach { id ->
                assertTrue("id out of range: $id", id == null || id in PieceId.MIN_ID..PieceId.MAX_ID)
            }
        }
    }

    @Test
    fun `duplicates in a batch are valid`() {
        // Sheet point 3: «Duplicates are allowed» (docs/RULES.md). Seed 2
        // produces in the first batch the indices 2, 5 and 2 (pairV, elbow,
        // pairV); data fixed by deterministic scan, not random.
        val deal = newDeal(2L)
        assertEquals(
            listOf(PieceId.of(2), PieceId.of(5), PieceId.of(2)),
            deal.tray.pieces,
        )
        assertEquals(811535379L, deal.state)

        // The batch with duplicates is consumed and replenished without
        // problem; the next batch also brings a duplicate (indices 8, 8 and
        // 1) and it is accepted.
        val refilled = consume(consume(consume(deal, 0), 1), 2)
        assertEquals(503495672L, refilled.state)
        assertEquals(
            listOf(PieceId.of(8), PieceId.of(8), PieceId.of(1)),
            refilled.tray.pieces,
        )
        assertTrue(refilled.tray.isFull)
    }

    @Test
    fun `maximum seed does not overflow`() {
        // Sheet point 3: seed 0xFFFFFFFF; all states remain in
        // 0..0xFFFFFFFF (unsigned 32-bit Long) and the indices in 0..11.
        val maxSeed = 0xffffffffL
        var state = maxSeed
        repeat(50) {
            val drawn = draw(state)
            assertTrue("negative state: ${drawn.nextState}", drawn.nextState >= 0L)
            assertTrue("state out of range: ${drawn.nextState}", drawn.nextState <= maxSeed)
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
    fun `consume rejects slots out of range or already empty`() {
        // Norm of docs/ARCHITECTURE.md: an invalid action spends nothing.
        val deal = newDeal(0L)
        assertRejected { consume(deal, -1) }
        assertRejected { consume(deal, TRAY_EXPECTED_SIZE) }

        val emptyA = consume(deal, 0)
        assertRejected { consume(emptyA, 0) }

        // The rejected actions did not modify the input state.
        assertEquals(newDeal(0L), deal)
    }

    private companion object {
        const val TRAY_EXPECTED_SIZE = 3
    }

    /**
     * Consumes 100 batches completely from [seed] and returns the piece IDs
     * (or null) of each batch in the order they were dealt. The generator
     * state advances three draws per batch; verified with the
     * [nextDrawState] chain as an independent control.
     */
    private fun playHundredBatches(seed: Long): List<List<Int?>> {
        var deal = newDeal(seed)
        var expectedState = deal.state
        val trays = mutableListOf<List<Int?>>()
        repeat(100) {
            trays += deal.tray.pieces.map { piece -> piece?.id }
            deal = consume(consume(consume(deal, 0), 1), 2)
            repeat(TRAY_EXPECTED_SIZE) { expectedState = nextDrawState(expectedState) }
            assertEquals("the state must advance three draws per batch", expectedState, deal.state)
        }
        return trays
    }

    private inline fun assertRejected(block: () -> DealState) {
        try {
            block()
            fail("expected IllegalArgumentException for an invalid action")
        } catch (expected: IllegalArgumentException) {
            // Expected rejection: the invalid action modifies nothing.
        }
    }
}