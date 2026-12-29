package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T11.md (issue #11), over the
 * reviewed reference traces of [ReferenceGameTraces] (rejection, cross,
 * dealing and end) and artificial states:
 *
 * - AC-1: two repetitions of the same trace give the same complete
 *   state at each step; every rejection preserves all fields, including
 *   the next draw (the matrix of the six [PlayRejection] reasons).
 * - AC-2: at each accepted step the occupancy invariant holds, no full
 *   line remains and a consumed slot is never re-playable.
 * - AC-3: every reached state contrasts [hasMove] with the independent
 *   [MoveOracle], and the terminal state of the end trace lacks a move.
 *
 * The artificial games reuse the documented chain of seed 0 (state
 * 3519870697; the replenished batch is [tee, trioV, square] with state
 * 2670642822), the same pattern as GameTest and DefeatTest. No test is
 * disabled.
 */
class GameInvariantsTest {

    @Test
    fun `every reviewed trace replays identically twice at each step`() {
        // AC-1: two independent repetitions of the same (seed, actions)
        // produce the same complete state at each step.
        ReferenceGameTraces.all.forEach { trace ->
            val initial = trace.initialState ?: newGame(trace.seed)
            val first = SeededPlayer.replay(initial, trace.actions)
            val second = SeededPlayer.replay(initial, trace.actions)

            assertEquals(trace.name, first.size, second.size)
            assertEquals(
                trace.name,
                first.map { it.resultState() },
                second.map { it.resultState() },
            )
            assertEquals(trace.name, first, second)
        }
    }

    @Test
    fun `accepted steps preserve the occupancy and line invariants`() {
        // AC-2a and AC-2b over every accepted step of every trace, with
        // the independent oracle (not resolve) for the lines.
        ReferenceGameTraces.all.forEach { trace ->
            val initial = trace.initialState ?: newGame(trace.seed)
            var state = initial
            SeededPlayer.replay(initial, trace.actions).forEachIndexed { index, result ->
                val label = "${trace.name} step $index"
                when (result) {
                    is PlayResult.Rejected ->
                        InvariantChecks.assertRejected(label, state, result, result.reason)
                    is PlayResult.Accepted -> {
                        InvariantChecks.assertOccupancy(label, state, result.delta, result.state)
                        InvariantChecks.assertLines(label, state, result.delta, result.state)
                        InvariantChecks.assertOracleContrast(label, result.state)
                        state = result.state
                    }
                }
            }
            InvariantChecks.assertOracleContrast("${trace.name} final", state)
        }
    }

    @Test
    fun `spent slots are never re-playable`() {
        // AC-2c: after an accepted move in slot s, the slot stays null
        // while the tray still has pieces, and re-sending it while the
        // session is playing is rejected with INVALID_SLOT, preserving
        // the state. A move that empties the tray refills every slot
        // (T06 replenishment), so the spent slot is no longer null and
        // the invariant does not apply there.
        ReferenceGameTraces.all.forEach { trace ->
            val initial = trace.initialState ?: newGame(trace.seed)
            SeededPlayer.replay(initial, trace.actions).forEachIndexed { index, result ->
                val accepted = result as? PlayResult.Accepted ?: return@forEachIndexed
                val slot = accepted.delta.slot
                val spent = accepted.state.deal.tray.pieces[slot]
                if (accepted.state.phase != GamePhase.PLAYING || spent != null) return@forEachIndexed
                val repeated = SeededPlayer.replay(
                    accepted.state,
                    listOf(TraceStep(turn = accepted.state.turn, slot = slot, anchor = Anchor(0, 0))),
                )
                InvariantChecks.assertRejected(
                    "${trace.name} step $index slot $slot",
                    accepted.state,
                    repeated.single(),
                    PlayRejection.INVALID_SLOT,
                )
            }
        }
    }

    @Test
    fun `every rejection reason preserves the state and the next draw`() {
        // AC-1b matrix: the six reasons of PlayRejection. Each rejection
        // reports its reason, keeps every field of the input state and
        // does not advance the LCG state.
        val base = game(tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)))
        val valid = PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0))
        val covered = mutableSetOf<PlayRejection>()

        fun reject(state: GameState, action: PlayAction, reason: PlayRejection) {
            InvariantChecks.assertRejected("$reason on $state", state, play(state, action), reason)
            covered += reason
        }

        reject(base.copy(phase = GamePhase.LOST), valid, PlayRejection.NOT_PLAYING)
        reject(base, valid.copy(sessionId = 77L), PlayRejection.SESSION_MISMATCH)
        reject(base, valid.copy(turn = 5L), PlayRejection.STALE_TURN)
        reject(base, valid.copy(slot = 3), PlayRejection.INVALID_SLOT)
        reject(base, valid.copy(slot = -1), PlayRejection.INVALID_SLOT)
        reject(
            game(tray = listOf(null, PieceId.of(1), PieceId.of(7))),
            valid,
            PlayRejection.INVALID_SLOT,
        )
        reject(
            game(tray = listOf(PieceId.of(7), PieceId.of(0), PieceId.of(0))),
            PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(7, 7)),
            PlayRejection.OUT_OF_BOUNDS,
        )
        reject(
            game(board = Board.of(listOf(Cell(0, 0)))),
            valid,
            PlayRejection.OVERLAP,
        )

        // The matrix covers the whole enum: no reason is left untested.
        assertEquals(PlayRejection.entries.toSet(), covered)
    }

    @Test
    fun `rejection trace reports the reviewed reasons in order`() {
        // The reviewed trace is verifiable data: the expected outcome of
        // each step is a fixed constant (docs/RULES.md step 1 order:
        // identity, turn and tray are checked before the board).
        val trace = ReferenceGameTraces.rejectionTrace
        val results = SeededPlayer.replay(trace.initialState!!, trace.actions)
        val expected = listOf(
            null,
            PlayRejection.INVALID_SLOT,
            PlayRejection.OVERLAP,
            PlayRejection.OUT_OF_BOUNDS,
            PlayRejection.STALE_TURN,
        )
        assertEquals(expected.size, results.size)
        results.forEachIndexed { index, result ->
            assertEquals("rejection step $index", expected[index], (result as? PlayResult.Rejected)?.reason)
        }
    }

    @Test
    fun `cross trace clears the reference cross`() {
        // The cross is reviewed reproducible data: row 1 and column 5
        // clear 15 cells and add 49 from streak zero (docs/RULES.md
        // «Reference cases», precedent of GameTest).
        val trace = ReferenceGameTraces.crossTrace
        val results = SeededPlayer.replay(trace.initialState!!, trace.actions)
        val first = results[0] as PlayResult.Accepted

        assertEquals(setOf(Cell(1, 5)), first.delta.placedCells)
        assertEquals(listOf(1), first.delta.clearedRows)
        assertEquals(listOf(5), first.delta.clearedColumns)
        assertEquals(15, first.delta.clearedCells.size)
        assertEquals(49L, first.delta.pointsEarned)
        assertEquals(1, first.delta.newStreak)
        assertEquals(Board.empty(), first.state.board)
        assertEquals(49L, first.state.points)
    }

    @Test
    fun `dealing trace refills the documented batch`() {
        // AC-2 / dealing: spending the three dots empties the tray and
        // the documented batch [tee, trioV, square] with state
        // 2670642822 is loaded before any defeat check (DefeatTest).
        val trace = ReferenceGameTraces.dealingTrace
        val results = SeededPlayer.replay(trace.initialState!!, trace.actions)
        val third = results[2] as PlayResult.Accepted

        assertEquals(2670642822L, third.state.deal.state)
        assertEquals(
            listOf(PieceId.of(8), PieceId.of(4), PieceId.of(7)),
            third.state.deal.tray.pieces,
        )
        assertEquals(GamePhase.PLAYING, third.state.phase)
        assertFalse(third.delta.defeated)
    }

    @Test
    fun `end trace reaches the terminal phase without a move`() {
        // AC-3: the only terminal phase of Free mode is LOST; the
        // terminal state lacks a move according to the independent
        // oracle, and the refilled batch was really tried (DefeatTest).
        val trace = ReferenceGameTraces.endTrace
        val results = SeededPlayer.replay(trace.initialState!!, trace.actions)
        val third = results[2] as PlayResult.Accepted

        assertTrue(third.delta.defeated)
        assertEquals(GamePhase.LOST, third.state.phase)
        assertEquals(2670642822L, third.state.deal.state)
        assertEquals(
            listOf(PieceId.of(8), PieceId.of(4), PieceId.of(7)),
            third.state.deal.tray.pieces,
        )
        assertFalse(MoveOracle.hasMove(third.state.board, third.state.deal.tray))
        assertFalse(hasMove(third.state))
    }

    @Test
    fun `oracle contrasts hasMove on the reference boards`() {
        // Smoke of the independent enumerator against the documented
        // reference cases of DefeatTest, without calling the engine
        // move query inside MoveOracle.
        val empty = game(tray = listOf(PieceId.of(1), PieceId.of(7), PieceId.of(2)))
        assertTrue(MoveOracle.hasMove(empty.board, empty.deal.tray))
        assertTrue(hasMove(empty))

        val blocked = game(
            board = TestFixtures.checkerboard(),
            tray = listOf(PieceId.of(1), PieceId.of(7), PieceId.of(2)),
        )
        assertFalse(MoveOracle.hasMove(blocked.board, blocked.deal.tray))
        assertFalse(hasMove(blocked))

        val full = game(
            board = Board.of((0 until Board.SIZE).flatMap { row ->
                (0 until Board.SIZE).map { column -> Cell(row, column) }
            }),
        )
        assertFalse(MoveOracle.hasMove(full.board, full.deal.tray))

        val emptyTray = game(tray = listOf(null, null, null))
        assertFalse(MoveOracle.hasMove(emptyTray.board, emptyTray.deal.tray))

        // The oracle sees the same complete lines as resolve: on a
        // board with a full row and a full column sharing the corner,
        // rows and columns are [0] and the union is 15 cells.
        val lines = TestFixtures.boardFromRows(
            listOf(
                "XXXXXXXX",
                "X.......",
                "X.......",
                "X.......",
                "X.......",
                "X.......",
                "X.......",
                "X.......",
            )
        )
        assertEquals(listOf(0), MoveOracle.completeRows(lines))
        assertEquals(listOf(0), MoveOracle.completeColumns(lines))
        assertEquals(15, MoveOracle.completeCells(lines).size)
        // The reference cross board has no complete line before the dot.
        val cross = ReferenceGameTraces.crossTrace.initialState!!.board
        assertEquals(emptyList<Int>(), MoveOracle.completeRows(cross))
        assertEquals(emptyList<Int>(), MoveOracle.completeColumns(cross))
    }

    /**
     * Builds a free mode session with a hand-built tray over the
     * documented chain of seed 0, the same pattern as GameTest,
     * DefeatTest and ReferenceGameTraces.
     */
    private fun game(
        board: Board = Board.empty(),
        tray: List<PieceId?> = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        dealState: Long = 3519870697L,
        seed: Long = 0L,
        turn: Long = 0L,
        points: Long = 0L,
        streak: Int = 0,
        phase: GamePhase = GamePhase.PLAYING,
    ): GameState = GameState(
        mode = GameMode.FREE,
        phase = phase,
        board = board,
        deal = DealState(seed = seed, state = dealState, tray = Tray(tray)),
        turn = turn,
        points = points,
        streak = streak,
    )
}