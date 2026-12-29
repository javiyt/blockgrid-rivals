package dev.javiyt.blockgridrivals.engine

/**
 * Free mode session (docs/tasks/T07.md): the stable state, the move
 * transition and the pure move query of the technical contracts in
 * docs/ARCHITECTURE.md (`newGame(seed), play(state, action)` and
 * `hasMove(state)`).
 *
 * The transition follows docs/RULES.md «Resolving a move» in order:
 *
 * 1. Validate session, phase, turn, slot, bounds and collisions. An
 *    invalid action returns a reason without spending piece, turn or
 *    streak: a rejection never modifies the input state nor the next
 *    draw (docs/ARCHITECTURE.md). Identity, turn and tray are checked
 *    before touching the board (point 1 of the sheet).
 * 2. Mark the piece, compute the complete rows and columns before
 *    emptying them and clear their union ([resolve], T05).
 * 3. With `n` the placed size and `L` the total number of lines: if `L`
 *    is zero the streak resets to 0 and `n` is added; if `L` is
 *    positive the streak increments and `n + 12 * L^2 + 4 * (streak - 1)`
 *    is added, in `Long` (docs/RULES.md).
 * 4. Consume the slot ([consume], T06) and advance the turn. The tray is
 *    replenished by [consume] itself when it empties, so the game is
 *    never lost when emptying the tray without trying the next one.
 *    Defeat is then evaluated over the remaining pieces: if no remaining
 *    piece fits in any of the 64 anchors, the game is lost even with
 *    free cells (point 3 of the sheet; docs/RULES.md step 4). This
 *    replenish-then-evaluate order is the documented reading of the
 *    rules: the next batch is always tried before declaring defeat.
 *
 * The visual data of the move ([MoveDelta]) travels separately from the
 * stable [GameState]: dialogs, animations and previews are never stored
 * (docs/ARCHITECTURE.md). The engine is pure: no Context, clock, I/O or
 * global generators.
 */

/** Game mode of the session. T07 covers Free mode only (docs/tasks/T07.md). */
enum class GameMode { FREE }

/**
 * Phase of the session. `WON` and `PAUSED` belong to later tasks: in
 * Free mode the only terminal phase is [LOST] (docs/RULES.md step 4).
 */
enum class GamePhase { PLAYING, LOST }

/**
 * Stable state of a Free mode session (docs/ARCHITECTURE.md): the mode,
 * the phase, the board, the dealing fragment (seed identity, current `s`
 * and tray), the turn, the points and the streak. Immutable and compared
 * by content; it carries no visual data.
 */
data class GameState(
    val mode: GameMode,
    val phase: GamePhase,
    val board: Board,
    val deal: DealState,
    val turn: Long,
    val points: Long,
    val streak: Int,
)

/**
 * User intent to place a piece (docs/ARCHITECTURE.md, unidirectional
 * flow): it carries the session identity and the turn the user saw, so a
 * stale or foreign attempt is rejected before any effect.
 */
data class PlayAction(
    /** Identity of the session: the seed with which it was created. */
    val sessionId: Long,

    /** The turn the user saw when building the action. */
    val turn: Long,

    /** Tray slot to spend: 0 = A, 1 = B, 2 = C. */
    val slot: Int,

    /** Anchor of the placement: top-left corner of the shape's box. */
    val anchor: Anchor,
)

/**
 * Rejection reasons of [play], in contractual order: the session,
 * identity, turn and tray checks run before the board checks, so an
 * action that fails several checks reports the first one (docs/RULES.md
 * step 1; point 1 of the sheet).
 */
enum class PlayRejection {
    /** The session is finished: a finished game accepts no inputs. */
    NOT_PLAYING,

    /** The action belongs to another session. */
    SESSION_MISMATCH,

    /** The action was built on a previous turn (stale callback). */
    STALE_TURN,

    /** The slot is out of range or already spent. */
    INVALID_SLOT,

    /** Some cell of the shape falls outside the board. */
    OUT_OF_BOUNDS,

    /** Some cell of the shape falls on an occupied cell. */
    OVERLAP,
}

/**
 * Visual delta of an accepted move (docs/ARCHITECTURE.md: «An accepted
 * result includes the visual delta of that move»). Transient data for
 * rendering: it is never stored in [GameState].
 */
data class MoveDelta(
    /** Slot that was spent. */
    val slot: Int,

    /** Cells added by the placed piece. */
    val placedCells: Set<Cell>,

    /** Union of the cells of the complete lines, cleared once each. */
    val clearedCells: Set<Cell>,

    /** Indices of the complete rows, in ascending order. */
    val clearedRows: List<Int>,

    /** Indices of the complete columns, in ascending order. */
    val clearedColumns: List<Int>,

    /** Points earned by this move (docs/RULES.md step 3). */
    val pointsEarned: Long,

    /** Streak after applying the move. */
    val newStreak: Int,

    /** True when the move ended the game with a defeat. */
    val defeated: Boolean,
)

/**
 * Result of [play]: accepted with the new state and the visual delta, or
 * rejected with a reason and the input state intact (a rejected result
 * never spends piece, turn, streak nor draw).
 */
sealed class PlayResult {

    /** Accepted move: new stable state and its visual delta. */
    data class Accepted(val state: GameState, val delta: MoveDelta) : PlayResult()

    /** Rejected move: the reason; [state] is the input state, unmodified. */
    data class Rejected(val reason: PlayRejection, val state: GameState) : PlayResult()
}

/**
 * Creates an empty Free mode session from [seed] (docs/RULES.md «Free
 * mode»): empty board, turn, points and streak at zero, phase [PLAYING]
 * and the first batch dealt in the order A, B and C. Deterministic: the
 * same seed always produces the same session.
 */
fun newGame(seed: Long): GameState = GameState(
    mode = GameMode.FREE,
    phase = GamePhase.PLAYING,
    board = Board.empty(),
    deal = newDeal(seed),
    turn = 0L,
    points = 0L,
    streak = 0,
)

/**
 * Applies the user intent [action] to [state] (docs/RULES.md «Resolving a
 * move»). On rejection the input state and the next draw are untouched;
 * on acceptance the new state and the visual delta are returned
 * separately (docs/ARCHITECTURE.md).
 */
fun play(state: GameState, action: PlayAction): PlayResult {
    // Step 1: validate identity, turn and tray before touching the board.
    if (state.phase != GamePhase.PLAYING) {
        return PlayResult.Rejected(PlayRejection.NOT_PLAYING, state)
    }
    if (action.sessionId != state.deal.seed) {
        return PlayResult.Rejected(PlayRejection.SESSION_MISMATCH, state)
    }
    if (action.turn != state.turn) {
        return PlayResult.Rejected(PlayRejection.STALE_TURN, state)
    }
    val piece = state.deal.tray.pieces.getOrNull(action.slot)
        ?: return PlayResult.Rejected(PlayRejection.INVALID_SLOT, state)

    // Step 2: place the piece; bounds before overlap (T04 contract).
    val shape = ShapeCatalog.byId(piece)
    val placement = place(state.board, shape, action.anchor)
    val placed = when (placement) {
        is Placement.Success -> placement
        is Placement.Failure -> {
            val reason = when (placement.reason) {
                RejectionReason.OUT_OF_BOUNDS -> PlayRejection.OUT_OF_BOUNDS
                RejectionReason.OVERLAP -> PlayRejection.OVERLAP
            }
            return PlayResult.Rejected(reason, state)
        }
    }

    // Step 3: resolve the lines and score the move (docs/RULES.md).
    val resolution = resolve(placed.board)
    val lineCount = resolution.rows.size + resolution.columns.size
    val placedSize = shape.size.toLong()
    val newStreak: Int
    val pointsEarned: Long
    if (lineCount == 0) {
        newStreak = 0
        pointsEarned = placedSize
    } else {
        newStreak = state.streak + 1
        pointsEarned = placedSize + 12L * lineCount * lineCount + 4L * (newStreak - 1)
    }

    // Step 4: consume the slot (replenishing the tray if it empties) and
    // evaluate defeat over the remaining pieces across the 64 anchors.
    val consumed = consume(state.deal, action.slot)
    val defeated = !anyRemainingPieceFits(resolution.board, consumed.tray)
    val nextState = state.copy(
        phase = if (defeated) GamePhase.LOST else state.phase,
        board = resolution.board,
        deal = consumed,
        turn = state.turn + 1,
        points = state.points + pointsEarned,
        streak = newStreak,
    )
    val delta = MoveDelta(
        slot = action.slot,
        placedCells = placed.addedCells,
        clearedCells = resolution.clearedCells,
        clearedRows = resolution.rows,
        clearedColumns = resolution.columns,
        pointsEarned = pointsEarned,
        newStreak = newStreak,
        defeated = defeated,
    )
    return PlayResult.Accepted(nextState, delta)
}

/**
 * Pure query: true when some remaining piece of the tray fits in at
 * least one of the 64 anchors of [state.board] (point 3 of the sheet).
 * Independent of the stored phase (docs/ARCHITECTURE.md): a finished
 * session can still be queried. An empty tray has no move.
 */
fun hasMove(state: GameState): Boolean =
    anyRemainingPieceFits(state.board, state.deal.tray)

/**
 * Sweeps the 64 anchors for each non-null piece of [tray] over [board]
 * and reports whether any placement is accepted. Pure query shared by
 * [hasMove] and the defeat check of [play].
 */
private fun anyRemainingPieceFits(board: Board, tray: Tray): Boolean {
    val pieces = tray.pieces.filterNotNull()
    if (pieces.isEmpty()) return false
    return pieces.any { piece ->
        val shape = ShapeCatalog.byId(piece)
        (0 until Board.SIZE).any { row ->
            (0 until Board.SIZE).any { column ->
                inspect(board, shape, Anchor(row, column)).rejection == null
            }
        }
    }
}