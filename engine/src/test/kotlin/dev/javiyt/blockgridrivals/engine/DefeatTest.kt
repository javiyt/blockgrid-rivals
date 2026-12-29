package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T07.md (issue #7), defeat and
 * replenishment:
 *
 * - AC-2: in a blocked checkerboard the game is lost unless a compatible
 *   piece remains, and the game is never lost when emptying the tray
 *   without trying the next one (docs/RULES.md step 4: the tray is
 *   replenished by [consume] before the defeat check).
 * - Sheet point 3: partial and total blockages, replenishment and
 *   repeated actions, checking the 64 anchors per remaining piece
 *   ([hasMove] and the defeat check sweep every anchor).
 *
 * The reference chain of seed 0 is the one documented in docs/RULES.md
 * and verified by DealTest: the state after the first batch is
 * 3519870697 and the batch after spending it completely is
 * [tee, trioV, square] with state 2670642822 («using C refills»). The
 * games reuse that chain with a hand-built tray, the same documented
 * pattern as GameTest. No test is disabled.
 */
class DefeatTest {

    @Test
    fun `checkerboard without compatible piece is lost after the last placement`() {
        // AC-2 total blockage: on the reference checkerboard pairH,
        // square and pairV are blocked; spending the dot leaves nothing
        // that fits and the game is lost even with free cells.
        val state = game(
            board = TestFixtures.checkerboard(),
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 1)))

        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        assertTrue(accepted.delta.defeated)
        assertEquals(GamePhase.LOST, accepted.state.phase)
        assertEquals(1L, accepted.state.points)
        assertEquals(Tray(listOf(null, PieceId.of(1), PieceId.of(7))), accepted.state.deal.tray)
        // A finished game accepts no game inputs.
        val after = play(
            accepted.state,
            PlayAction(sessionId = 0L, turn = 1L, slot = 1, anchor = Anchor(0, 3)),
        )
        assertTrue(after is PlayResult.Rejected)
        assertEquals(PlayRejection.NOT_PLAYING, (after as PlayResult.Rejected).reason)
    }

    @Test
    fun `checkerboard with a dot remaining keeps the game playing`() {
        // AC-2 «salvo pieza compatible»: the same checkerboard keeps a
        // dot in the tray, so after spending one dot a move remains.
        val state = game(
            board = TestFixtures.checkerboard(),
            tray = listOf(PieceId.of(0), PieceId.of(0), PieceId.of(1)),
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 1)))

        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        assertFalse(accepted.delta.defeated)
        assertEquals(GamePhase.PLAYING, accepted.state.phase)
        assertTrue(hasMove(accepted.state))
    }

    @Test
    fun `partially blocked board keeps playing when a remaining piece fits`() {
        // Sheet point 3, partial blockage: a board with scattered free
        // cells (no row or column is complete, before or after the move).
        // The pairH completes its pair (3,3)-(3,4) without closing a line,
        // the square finds no 2x2 block, but the remaining dot still fits
        // at (0,0), so the game continues.
        val state = game(
            board = TestFixtures.boardFromRows(
                listOf(
                    ".XXXXXXX",
                    "X.XXXXXX",
                    "XX.XXXXX",
                    "XXX..XX.",
                    "XXXXX.XX",
                    "XXXXXX.X",
                    "XXXXXX.X",
                    "XXX..XXX",
                )
            ),
            tray = listOf(PieceId.of(1), PieceId.of(0), PieceId.of(7)),
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(3, 3)))

        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        assertFalse(accepted.delta.defeated)
        assertEquals(GamePhase.PLAYING, accepted.state.phase)
        // No line was closed: every row and column keeps a free cell.
        assertEquals(emptyList<Int>(), accepted.delta.clearedRows)
        assertEquals(emptyList<Int>(), accepted.delta.clearedColumns)
        assertEquals(2L, accepted.delta.pointsEarned)
        assertEquals(0, accepted.delta.newStreak)
        // The placed pair occupies its cells and (0,0) stays free for the dot.
        assertTrue(accepted.state.board.contains(Cell(3, 3)))
        assertTrue(accepted.state.board.contains(Cell(3, 4)))
        assertFalse(accepted.state.board.contains(Cell(0, 0)))
        assertTrue(hasMove(accepted.state))
    }

    @Test
    fun `emptying the tray refills the next batch before any defeat check`() {
        // AC-2: spending the three dots empties the tray, the documented
        // batch [tee, trioV, square] (state 2670642822) is loaded and the
        // game is NOT lost on the emptying: the pieces fit the board.
        val state = game(
            tray = listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0)),
        )
        val first = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0)))
        assertTrue(first is PlayResult.Accepted)
        val second = play(
            (first as PlayResult.Accepted).state,
            PlayAction(sessionId = 0L, turn = 1L, slot = 1, anchor = Anchor(0, 2)),
        )
        assertTrue(second is PlayResult.Accepted)
        val third = play(
            (second as PlayResult.Accepted).state,
            PlayAction(sessionId = 0L, turn = 2L, slot = 2, anchor = Anchor(0, 4)),
        )

        assertTrue(third is PlayResult.Accepted)
        val accepted = third as PlayResult.Accepted
        assertFalse(accepted.delta.defeated)
        assertEquals(GamePhase.PLAYING, accepted.state.phase)
        // The replenishment consumed the three documented draws.
        assertEquals(2670642822L, accepted.state.deal.state)
        assertEquals(
            listOf(PieceId.of(8), PieceId.of(4), PieceId.of(7)),
            accepted.state.deal.tray.pieces,
        )
    }

    @Test
    fun `defeat is evaluated on the refilled batch`() {
        // AC-2: the same sequence over the reference checkerboard shows
        // that the next batch was really tried: the replenished
        // [tee, trioV, square] fits nowhere on the checkerboard, so the
        // defeat is declared on the refilled batch.
        val state = game(
            board = TestFixtures.checkerboard(),
            tray = listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0)),
        )
        val first = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 1)))
        assertTrue(first is PlayResult.Accepted)
        assertEquals(GamePhase.PLAYING, (first as PlayResult.Accepted).state.phase)

        val second = play(
            first.state,
            PlayAction(sessionId = 0L, turn = 1L, slot = 1, anchor = Anchor(0, 3)),
        )
        assertTrue(second is PlayResult.Accepted)
        assertEquals(GamePhase.PLAYING, (second as PlayResult.Accepted).state.phase)

        val third = play(second.state, PlayAction(sessionId = 0L, turn = 2L, slot = 2, anchor = Anchor(0, 5)))
        assertTrue(third is PlayResult.Accepted)
        val accepted = third as PlayResult.Accepted
        assertTrue(accepted.delta.defeated)
        assertEquals(GamePhase.LOST, accepted.state.phase)
        // The refilled batch was evaluated and rejected by the blockage.
        assertEquals(2670642822L, accepted.state.deal.state)
        assertEquals(
            listOf(PieceId.of(8), PieceId.of(4), PieceId.of(7)),
            accepted.state.deal.tray.pieces,
        )
    }

    @Test
    fun `has move scans 64 anchors per remaining piece and ignores phase`() {
        // Sheet point 3: the query sweeps every anchor of every remaining
        // piece and does not depend on the stored phase.
        val checker = TestFixtures.checkerboard()

        // BLOCKED: pairH, square and pairV fit nowhere on the checkerboard.
        val blocked = game(
            board = checker,
            tray = listOf(PieceId.of(1), PieceId.of(7), PieceId.of(2)),
        )
        assertFalse(hasMove(blocked))

        // A dot remains: there is a move (RULES «Reference cases»).
        val withDot = game(
            board = checker,
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        )
        assertTrue(hasMove(withDot))

        // FULL BOARD: no anchor accepts anything.
        val full = game(
            board = Board.of((0 until Board.SIZE).flatMap { row ->
                (0 until Board.SIZE).map { column -> Cell(row, column) }
            }),
            tray = listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0)),
        )
        assertFalse(hasMove(full))

        // The query ignores the stored phase: a lost session with a
        // fitting tray still reports a move.
        val lost = withDot.copy(phase = GamePhase.LOST)
        assertTrue(hasMove(lost))

        // An empty tray has no move.
        val emptyTray = game(tray = listOf(null, null, null))
        assertFalse(hasMove(emptyTray))

        // Corner sweep: with only (7,7) free, the dot fits exactly at the
        // last anchor, proving the full 8x8 sweep per piece.
        val corner = game(
            board = TestFixtures.boardFromRows(
                listOf(
                    "XXXXXXXX",
                    "XXXXXXXX",
                    "XXXXXXXX",
                    "XXXXXXXX",
                    "XXXXXXXX",
                    "XXXXXXXX",
                    "XXXXXXXX",
                    "XXXXXXX.",
                )
            ),
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        )
        assertTrue(hasMove(corner))
    }

    private companion object {
        /**
         * Builds a free mode session with a hand-built tray over the
         * documented chain of seed 0 (state 3519870697 after the first
         * batch; DealTest), so the replenishment tests reuse the known
         * next batch [tee, trioV, square] with state 2670642822.
         */
        fun game(
            board: Board = Board.empty(),
            tray: List<PieceId?> = listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0)),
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
}