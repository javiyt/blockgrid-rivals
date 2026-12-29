package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/**
 * Per-step invariant checks shared by the T11 tests
 * (docs/tasks/T11.md acceptance criteria). Every check takes a [label]
 * so a failure points to the seed, trace or step under test; the sweep
 * passes the seed and the minimum action prefix in that label.
 */
object InvariantChecks {

    /**
     * AC-2a: the placed cells are the whole shape (never cropped), the
     * final occupancy is `(initial + placed) - cleared` and the spent
     * slot stays empty while the tray still has pieces (AC-2c, first
     * half). When the move empties the tray, the documented replenishment
     * deals a full batch and the generator advances (Deal.consume, T06).
     */
    fun assertOccupancy(label: String, initial: GameState, delta: MoveDelta, final: GameState) {
        val piece = initial.deal.tray.pieces[delta.slot]
        require(piece != null) { "$label: slot ${delta.slot} was empty before the move" }
        val shape = ShapeCatalog.byId(piece)
        assertEquals("$label: the shape is never cropped", shape.size, delta.placedCells.size)
        val expected = (initial.board.occupied + delta.placedCells) - delta.clearedCells
        assertEquals("$label: occupancy invariant", expected, final.board.occupied)
        val remains = initial.deal.tray.pieces.withIndex().any { (index, other) ->
            index != delta.slot && other != null
        }
        if (remains) {
            assertNull("$label: the spent slot stays null", final.deal.tray.pieces[delta.slot])
        } else {
            // Tray emptied: the replenishment deals a full batch from the
            // generator state before the move (docs/RULES.md, T06).
            assertTrue("$label: the refilled tray is full", final.deal.tray.isFull)
            val refilled = (1..TRAY_SIZE).fold(initial.deal.state) { state, _ -> draw(state).nextState }
            assertNotEquals("$label: the replenishment advances the generator", initial.deal.state, refilled)
            assertEquals("$label: the refilled generator state", refilled, final.deal.state)
        }
    }

    /**
     * AC-2b: the cleared rows, columns and cells of the delta match the
     * independent oracle over the board before resolving, and no full
     * row or column remains in the final board.
     */
    fun assertLines(label: String, initial: GameState, delta: MoveDelta, final: GameState) {
        val beforeResolve = Board(initial.board.occupied + delta.placedCells)
        val rows = MoveOracle.completeRows(beforeResolve)
        val columns = MoveOracle.completeColumns(beforeResolve)
        assertEquals("$label: cleared rows", rows, delta.clearedRows)
        assertEquals("$label: cleared columns", columns, delta.clearedColumns)
        assertEquals("$label: cleared union", MoveOracle.completeCells(beforeResolve), delta.clearedCells)
        assertTrue("$label: no full row remains", MoveOracle.completeRows(final.board).isEmpty())
        assertTrue("$label: no full column remains", MoveOracle.completeColumns(final.board).isEmpty())
    }

    /**
     * AC-3a: [hasMove] matches the independent oracle in every reached
     * state, and a terminal state ([GamePhase.LOST], the only one in
     * Free mode) lacks a move according to the oracle.
     */
    fun assertOracleContrast(label: String, state: GameState) {
        val oracle = MoveOracle.hasMove(state.board, state.deal.tray)
        assertEquals("$label: hasMove must match the oracle", hasMove(state), oracle)
        if (state.phase == GamePhase.LOST) {
            assertFalse("$label: the terminal state must lack a move per the oracle", oracle)
        }
    }

    /**
     * AC-1b: a rejection reports its reason, preserves every field of
     * the input state (data-class equality) and does not advance the
     * next draw (the LCG state is untouched).
     */
    fun assertRejected(label: String, input: GameState, result: PlayResult, reason: PlayRejection) {
        assertTrue("$label: expected rejection $reason, got $result", result is PlayResult.Rejected)
        val rejected = result as PlayResult.Rejected
        assertEquals("$label: rejection reason", reason, rejected.reason)
        assertEquals("$label: the input state is intact", input, rejected.state)
        assertEquals(
            "$label: the next draw did not advance",
            draw(input.deal.state),
            draw(rejected.state.deal.state),
        )
    }
}