package dev.javiyt.blockgridrivals.engine

/**
 * Reviewed reference traces of T11 (docs/tasks/T11.md, sheet point 1):
 * fixed, reproducible data covering rejection, cross, dealing and end.
 * The traces are Kotlin constants, not engine resources: the engine has
 * no I/O (docs/ARCHITECTURE.md), so the data travels with the test
 * source set.
 *
 * The artificial states reuse the documented chain of seed 0 (state
 * 3519870697 after the first batch; docs/RULES.md «Free mode», verified
 * by DealTest), the same pattern as GameTest and DefeatTest. The seed 0
 * batch is [pairV, trioH, step], so the hand-built trays below replace
 * it with the pieces each scenario needs.
 */

/** One recorded intent of a trace: the turn, the slot and the anchor. */
data class TraceStep(val turn: Long, val slot: Int, val anchor: Anchor)

/**
 * A reviewed game: an optional explicit initial state (null means
 * [newGame] with [seed]) and the action list. Immutable data; the same
 * trace always produces the same results.
 */
data class GameTrace(
    val name: String,
    val seed: Long,
    val initialState: GameState?,
    val actions: List<TraceStep>,
)

object ReferenceGameTraces {

    /**
     * docs/RULES.md «Reference cases»: row 1 and column 5 full except
     * the intersection (1,5); the rest of the board is empty.
     * Declared first: object properties initialize in declaration order.
     */
    private val CROSS_BOARD: Board = TestFixtures.boardFromRows(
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

    /** All reviewed traces: rejection, cross, dealing and end. */
    val all: List<GameTrace>
        get() = listOf(rejectionTrace, crossTrace, dealingTrace, endTrace)

    /**
     * Rejection: over a seeded session, the dot is accepted at (0,0)
     * and the following actions exercise the rejections reachable by
     * replay: a spent slot (INVALID_SLOT), an overlap of the pairH over
     * the dot (OVERLAP), the square out of bounds at (7,7)
     * (OUT_OF_BOUNDS) and a stale turn (STALE_TURN). The remaining
     * reasons (SESSION_MISMATCH, NOT_PLAYING) need a foreign session or
     * a finished game and are covered by the matrix of
     * GameInvariantsTest.
     */
    val rejectionTrace: GameTrace = GameTrace(
        name = "rejection",
        seed = 0L,
        initialState = game(
            board = Board.empty(),
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        ),
        actions = listOf(
            TraceStep(turn = 0L, slot = 0, anchor = Anchor(0, 0)), // accepted dot.
            TraceStep(turn = 1L, slot = 0, anchor = Anchor(2, 2)), // INVALID_SLOT: slot spent.
            TraceStep(turn = 1L, slot = 1, anchor = Anchor(0, 0)), // OVERLAP: pairH over the dot.
            TraceStep(turn = 1L, slot = 2, anchor = Anchor(7, 7)), // OUT_OF_BOUNDS: square 2x2.
            TraceStep(turn = 0L, slot = 2, anchor = Anchor(0, 0)), // STALE_TURN.
        ),
    )

    /**
     * Cross: the reference board of docs/RULES.md (row 1 and column 5
     * full except the intersection (1,5); precedent CROSS_BOARD of
     * GameTest). The dot at the intersection clears 15 cells and adds
     * 49; the following pairH plays over the cleared board.
     */
    val crossTrace: GameTrace = GameTrace(
        name = "cross",
        seed = 0L,
        initialState = game(
            board = CROSS_BOARD,
            tray = listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
        ),
        actions = listOf(
            TraceStep(turn = 0L, slot = 0, anchor = Anchor(1, 5)), // clears row 1 and column 5.
            TraceStep(turn = 1L, slot = 1, anchor = Anchor(0, 0)), // pairH over the cleared board.
        ),
    )

    /**
     * Dealing: spending the three dots empties the tray, which is
     * replenished by the documented batch [tee, trioV, square] with
     * state 2670642822 (precedent of DefeatTest, «using C refills»).
     */
    val dealingTrace: GameTrace = GameTrace(
        name = "dealing",
        seed = 0L,
        initialState = game(
            board = Board.empty(),
            tray = listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0)),
        ),
        actions = listOf(
            TraceStep(turn = 0L, slot = 0, anchor = Anchor(0, 0)),
            TraceStep(turn = 1L, slot = 1, anchor = Anchor(0, 2)),
            TraceStep(turn = 2L, slot = 2, anchor = Anchor(0, 4)), // empties the tray.
        ),
    )

    /**
     * End: the same sequence over the reference checkerboard. The
     * replenished [tee, trioV, square] fits nowhere on the checkerboard,
     * so the game is lost on the refilled batch (precedent of DefeatTest,
     * «defeat is evaluated on the refilled batch»).
     */
    val endTrace: GameTrace = GameTrace(
        name = "end",
        seed = 0L,
        initialState = game(
            board = TestFixtures.checkerboard(),
            tray = listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0)),
        ),
        actions = listOf(
            TraceStep(turn = 0L, slot = 0, anchor = Anchor(0, 1)),
            TraceStep(turn = 1L, slot = 1, anchor = Anchor(0, 3)),
            TraceStep(turn = 2L, slot = 2, anchor = Anchor(0, 5)), // defeat on the refilled batch.
        ),
    )

    /**
     * Builds a free mode session with a hand-built tray over the
     * documented chain of seed 0 (state 3519870697 after the first
     * batch), the same pattern as GameTest and DefeatTest.
     */
    private fun game(
        board: Board,
        tray: List<PieceId?>,
        dealState: Long = 3519870697L,
        seed: Long = 0L,
    ): GameState = GameState(
        mode = GameMode.FREE,
        phase = GamePhase.PLAYING,
        board = board,
        deal = DealState(seed = seed, state = dealState, tray = Tray(tray)),
        turn = 0L,
        points = 0L,
        streak = 0,
    )
}