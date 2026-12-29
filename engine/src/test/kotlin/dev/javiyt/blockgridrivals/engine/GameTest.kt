package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T07.md (issue #7), free mode:
 *
 * - AC-1: the cross adds 49, the following cleanup with a pair adds 18
 *   and a placement without lines cuts the streak (docs/RULES.md
 *   «Resolving a move» step 3 and «Reference cases»).
 * - AC-3: a rejection or a callback from the previous turn leaves the
 *   state and the next draw identical (docs/RULES.md step 1;
 *   docs/ARCHITECTURE.md «If an action fails, the engine modifies
 *   neither the input state nor the next draw»).
 * - Sheet points 1 and 2: identity, turn and tray are validated before
 *   touching the board, and the visual delta travels separately from the
 *   stable state.
 *
 * All data are fixed reproducible constants (norm of AGENTS.md): the
 * LCG chain of seed 0 is the one documented in docs/RULES.md and
 * verified by DealTest (state 3519870697 after the first batch). The
 * games with a hand-built tray follow the same documented pattern: the
 * seed-0 batch is [pairV, trioH, step], which contains no dot, so the
 * scoring tests build the GameState directly. No test is disabled.
 */
class GameTest {

    @Test
    fun `new game starts an empty free mode session`() {
        // Sheet contract: newGame(seed) deals the first batch in the order
        // A, B and C and starts turn, points and streak at zero.
        val game = newGame(0L)
        assertEquals(GameMode.FREE, game.mode)
        assertEquals(GamePhase.PLAYING, game.phase)
        assertEquals(Board.empty(), game.board)
        assertEquals(0L, game.turn)
        assertEquals(0L, game.points)
        assertEquals(0, game.streak)
        assertEquals(0L, game.deal.seed)
        assertEquals(3519870697L, game.deal.state)
        assertEquals(
            listOf(PieceId.of(2), PieceId.of(3), PieceId.of(9)),
            game.deal.tray.pieces,
        )
    }

    @Test
    fun `cross of row and column adds 49 and leaves streak one`() {
        // AC-1 / RULES «Reference cases»: row 1 and column 5 full except
        // (1,5); a dot at the intersection clears 15 cells, adds 49 from
        // streak zero (1 + 12 * 2^2 + 4 * 0) and leaves streak 1.
        val state = game(
            board = CROSS_BOARD,
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(1, 5)))

        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        assertEquals(49L, accepted.delta.pointsEarned)
        assertEquals(1, accepted.delta.newStreak)
        assertEquals(setOf(Cell(1, 5)), accepted.delta.placedCells)
        assertEquals(15, accepted.delta.clearedCells.size)
        assertTrue(Cell(1, 5) in accepted.delta.clearedCells)
        assertEquals(listOf(1), accepted.delta.clearedRows)
        assertEquals(listOf(5), accepted.delta.clearedColumns)
        assertFalse(accepted.delta.defeated)

        assertEquals(49L, accepted.state.points)
        assertEquals(1, accepted.state.streak)
        assertEquals(1L, accepted.state.turn)
        assertEquals(GamePhase.PLAYING, accepted.state.phase)
        // The intersection cleared both lines: nothing survives.
        assertEquals(Board.empty(), accepted.state.board)
    }

    @Test
    fun `pair closing a single line with streak one adds 18`() {
        // AC-1: with streak 1, a pair closing one line adds
        // 2 + 12 * 1^2 + 4 * (2 - 1) = 18 and the streak grows to 2.
        val state = game(
            board = TestFixtures.boardFromRows(
                listOf(
                    "XXXXXX..",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                )
            ),
            tray = listOf(PieceId.of(1), PieceId.of(0), PieceId.of(7)),
            streak = 1,
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 6)))

        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        assertEquals(18L, accepted.delta.pointsEarned)
        assertEquals(2, accepted.delta.newStreak)
        assertEquals(listOf(0), accepted.delta.clearedRows)
        assertEquals(emptyList<Int>(), accepted.delta.clearedColumns)
        assertEquals(8, accepted.delta.clearedCells.size)
        assertEquals(18L, accepted.state.points)
        assertEquals(2, accepted.state.streak)
        assertEquals(Board.empty(), accepted.state.board)
    }

    @Test
    fun `placement without lines resets the streak and adds only the piece size`() {
        // AC-1: a move without lines breaks the streak (docs/RULES.md
        // step 3): streak 3 -> 0 and only n = 1 point is added.
        val state = game(
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
            streak = 3,
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0)))

        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        assertEquals(1L, accepted.delta.pointsEarned)
        assertEquals(0, accepted.delta.newStreak)
        assertEquals(emptySet<Cell>(), accepted.delta.clearedCells)
        assertEquals(1L, accepted.state.points)
        assertEquals(0, accepted.state.streak)
    }

    @Test
    fun `square reference cases on an empty board`() {
        // RULES «Reference cases»: square at (6,6) adds 4 (n = 4, no
        // lines); at (6,7) it is rejected as out of bounds and nothing
        // is spent.
        val tray = listOf(PieceId.of(7), PieceId.of(0), PieceId.of(0))
        val state = game(tray = tray)

        val inside = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(6, 6)))
        assertTrue(inside is PlayResult.Accepted)
        val accepted = inside as PlayResult.Accepted
        assertEquals(4L, accepted.delta.pointsEarned)
        assertEquals(0, accepted.delta.newStreak)
        assertEquals(4L, accepted.state.points)
        assertEquals(
            setOf(Cell(6, 6), Cell(6, 7), Cell(7, 6), Cell(7, 7)),
            accepted.delta.placedCells,
        )

        val outside = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(6, 7)))
        assertTrue(outside is PlayResult.Rejected)
        assertEquals(PlayRejection.OUT_OF_BOUNDS, (outside as PlayResult.Rejected).reason)
        assertEquals(state, outside.state)
    }

    @Test
    fun `angle fits at corner when only 0,0 is occupied`() {
        // RULES «Reference cases»: the angle (.X/XX) does not use its own
        // anchor cell, so with only (0,0) occupied it fits at (0,0).
        val state = game(
            board = Board.of(listOf(Cell(0, 0))),
            tray = listOf(PieceId.of(6), PieceId.of(0), PieceId.of(0)),
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0)))

        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted
        assertEquals(setOf(Cell(0, 1), Cell(1, 0), Cell(1, 1)), accepted.delta.placedCells)
        assertEquals(3L, accepted.delta.pointsEarned)
        assertTrue(accepted.state.board.contains(Cell(0, 0)))
        assertTrue(accepted.state.board.contains(Cell(1, 1)))
    }

    @Test
    fun `accepted move returns visual delta separated from stable state`() {
        // Sheet point 2 / ARCHITECTURE: the accepted result includes the
        // visual delta, and the stable state carries no visual data. The
        // equality with a hand-built GameState proves the state holds
        // exactly the stable fields.
        val state = game(
            board = CROSS_BOARD,
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        )
        val result = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(1, 5)))
        assertTrue(result is PlayResult.Accepted)
        val accepted = result as PlayResult.Accepted

        val expected = GameState(
            mode = GameMode.FREE,
            phase = GamePhase.PLAYING,
            board = Board.empty(),
            deal = DealState(
                seed = 0L,
                state = 3519870697L,
                tray = Tray(listOf(null, PieceId.of(1), PieceId.of(7))),
            ),
            turn = 1L,
            points = 49L,
            streak = 1,
        )
        assertEquals(expected, accepted.state)
        // The delta is returned beside the state, not inside it.
        assertEquals(49L, accepted.delta.pointsEarned)
        assertEquals(15, accepted.delta.clearedCells.size)
    }

    @Test
    fun `stale turn action from the previous turn is rejected without effect`() {
        // AC-3: resending the action of turn 0 after the move advanced to
        // turn 1 is rejected and leaves the state and the next draw intact.
        val state = game(tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)))
        val action = PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0))

        val first = play(state, action)
        assertTrue(first is PlayResult.Accepted)
        val advanced = (first as PlayResult.Accepted).state
        assertEquals(1L, advanced.turn)

        val stale = play(advanced, action)
        assertTrue(stale is PlayResult.Rejected)
        val rejected = stale as PlayResult.Rejected
        assertEquals(PlayRejection.STALE_TURN, rejected.reason)
        assertEquals(advanced, rejected.state)
        // The next draw is identical: the generator did not advance.
        assertEquals(draw(advanced.deal.state), draw(rejected.state.deal.state))
    }

    @Test
    fun `repeated action after the slot is spent is rejected`() {
        // Sheet point 3: repeating the action on the same (now empty)
        // slot is rejected without effect.
        val state = game(tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)))
        val first = play(state, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0)))
        assertTrue(first is PlayResult.Accepted)
        val advanced = (first as PlayResult.Accepted).state

        val repeated = play(advanced, PlayAction(sessionId = 0L, turn = 1L, slot = 0, anchor = Anchor(2, 2)))
        assertTrue(repeated is PlayResult.Rejected)
        assertEquals(PlayRejection.INVALID_SLOT, (repeated as PlayResult.Rejected).reason)
        assertEquals(advanced, repeated.state)
    }

    @Test
    fun `every rejection leaves the state and the next draw identical`() {
        // AC-3 matrix: each invalid action reports its reason and keeps
        // the input state and the next draw untouched.
        val base = game(tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)))
        val valid = PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0))

        assertRejected(base.copy(phase = GamePhase.LOST), valid, PlayRejection.NOT_PLAYING)
        assertRejected(base, valid.copy(sessionId = 77L), PlayRejection.SESSION_MISMATCH)
        assertRejected(base, valid.copy(turn = 5L), PlayRejection.STALE_TURN)
        assertRejected(base, valid.copy(slot = 3), PlayRejection.INVALID_SLOT)
        assertRejected(base, valid.copy(slot = -1), PlayRejection.INVALID_SLOT)

        val emptySlot = game(tray = listOf(null, PieceId.of(1), PieceId.of(7)))
        assertRejected(emptySlot, PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0)), PlayRejection.INVALID_SLOT)

        val squareTray = game(tray = listOf(PieceId.of(7), PieceId.of(0), PieceId.of(0)))
        assertRejected(
            squareTray,
            PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(7, 7)),
            PlayRejection.OUT_OF_BOUNDS,
        )

        val overlapBoard = Board.of(listOf(Cell(0, 0)))
        assertRejected(
            base.copy(board = overlapBoard),
            PlayAction(sessionId = 0L, turn = 0L, slot = 0, anchor = Anchor(0, 0)),
            PlayRejection.OVERLAP,
        )
    }

    @Test
    fun `validation order checks identity turn and tray before the board`() {
        // Sheet point 1: identity, turn and tray are validated before
        // touching the board, so an action failing several checks reports
        // the first contractual reason.
        val lost = game(phase = GamePhase.LOST)
        assertRejected(
            lost,
            PlayAction(sessionId = 77L, turn = 9L, slot = 9, anchor = Anchor(9, 9)),
            PlayRejection.NOT_PLAYING,
        )

        val foreign = game()
        assertRejected(
            foreign,
            PlayAction(sessionId = 77L, turn = 9L, slot = 9, anchor = Anchor(9, 9)),
            PlayRejection.SESSION_MISMATCH,
        )

        val advanced = game(turn = 1L)
        assertRejected(
            advanced,
            PlayAction(sessionId = 0L, turn = 0L, slot = 9, anchor = Anchor(9, 9)),
            PlayRejection.STALE_TURN,
        )

        // Stale turn with an overlapping board still reports STALE_TURN:
        // the board is only inspected after identity, turn and tray.
        val overlapped = game(board = Board.of(listOf(Cell(0, 0))))
        assertRejected(
            overlapped,
            PlayAction(sessionId = 0L, turn = 5L, slot = 0, anchor = Anchor(0, 0)),
            PlayRejection.STALE_TURN,
        )
    }

    private fun assertRejected(state: GameState, action: PlayAction, reason: PlayRejection) {
        val result = play(state, action)
        assertTrue("expected rejection $reason, got $result", result is PlayResult.Rejected)
        val rejected = result as PlayResult.Rejected
        assertEquals(reason, rejected.reason)
        // The input state is intact and the next draw did not advance.
        assertEquals(state, rejected.state)
        assertEquals(draw(state.deal.state), draw(rejected.state.deal.state))
    }

    private companion object {
        /**
         * RULES «Reference cases»: row 1 and column 5 full except the
         * intersection (1,5); the rest of the board is empty.
         */
        val CROSS_BOARD: Board = TestFixtures.boardFromRows(
            listOf(
                ".....X..",
                "XXXXX.XX",
                ".....X..",
                ".....X..",
                ".....X..",
                ".....X..",
                ".....X..",
                ".....X..",
            )
        )

        /**
         * Builds a free mode session with a hand-built tray. The default
         * deal state 3519870697 is the documented chain of seed 0
         * (docs/RULES.md, «Free mode»; DealTest), so the replenishment
         * tests reuse the known next batch.
         */
        fun game(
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
}