package dev.javiyt.blockgridrivals.engine.balance

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.Shape
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.TraceStep

/**
 * Reproducible strategies of T26 (docs/tasks/T26.md, sheet point 1):
 * two deterministic policies that play any session (Free or Adventure)
 * without randomness, so two runs always agree.
 *
 * - [FIRST_LEGAL_MOVE]: the first legal move, following the documented
 *   order of ties — slot A(0) → B(1) → C(2), then row, then column
 *   (row-major anchors). The same order as `SeededPlayer.firstValidStep`
 *   (T11).
 * - [HIGHEST_IMMEDIATE_SCORE]: the legal move with the highest immediate
 *   score, following the formula of docs/RULES.md step 3
 *   (`n + 12 * L^2 + 4 * (streak - 1)` with `n` the placed size, `L`
 *   the completed lines and `streak` the streak before the move). Ties
 *   are broken with the same documented order: slot A → B → C, then
 *   row, then column.
 *
 * The candidate geometry is recalculated here with pure integer
 * arithmetic (the oracle pattern of T11, precedent [MoveOracle]): the
 * occupancy becomes a 64-bit mask and the tentative placement is
 * tested without calling `inspect`, `place` nor `resolve`. The tests
 * contrast this geometry against the engine for fixed states, so a
 * drift between the two fails the suite instead of the report.
 */
enum class BalanceStrategy {

    /** First legal move: slot ascending, anchors row-major. */
    FIRST_LEGAL_MOVE,

    /** Highest immediate score, ties broken by slot then row then column. */
    HIGHEST_IMMEDIATE_SCORE,
    ;

    /**
     * Next intent of the strategy over [state], or `null` when no
     * remaining piece of the tray fits in any of the 64 anchors. Pure
     * and deterministic: the same state always produces the same step.
     */
    fun nextStep(state: GameState): TraceStep? {
        val occupied = boardMask(state.board)
        val pieces = state.deal.tray.pieces
        var bestScore = Long.MIN_VALUE
        var bestStep: TraceStep? = null
        // Slots ascending (A, B, C); anchors row-major (row, then column).
        // A strict `>` keeps the first candidate on ties, which is
        // exactly the documented tie order (slot A -> B -> C, row, column).
        for (slot in pieces.indices) {
            val piece = pieces[slot] ?: continue
            val shape = ShapeCatalog.byId(piece)
            for (row in 0 until Board.SIZE) {
                for (column in 0 until Board.SIZE) {
                    val anchor = Anchor(row, column)
                    val shapeMask = shapeMask(shape, anchor) ?: continue
                    if (shapeMask and occupied != 0L) continue
                    if (this == FIRST_LEGAL_MOVE) {
                        return TraceStep(state.turn, slot, anchor)
                    }
                    val score = immediateScore(shapeMask or occupied, shape.size, state.streak)
                    if (score > bestScore) {
                        bestScore = score
                        bestStep = TraceStep(state.turn, slot, anchor)
                    }
                }
            }
        }
        return bestStep
    }
}

/**
 * Occupancy of [board] as a 64-bit mask: bit `row * 8 + column` is set
 * for every occupied cell. Pure geometry, no engine query.
 */
internal fun boardMask(board: Board): Long {
    var mask = 0L
    for (cell in board.occupied) {
        mask = mask or (1L shl (cell.row * Board.SIZE + cell.column))
    }
    return mask
}

/**
 * Mask of the cells [shape] would occupy at [anchor], or `null` when
 * any cell falls outside the 8x8 board (bounds before overlap, the
 * contractual order of docs/tasks/T04.md).
 */
internal fun shapeMask(shape: Shape, anchor: Anchor): Long? {
    if (anchor.row + shape.height - 1 > Board.SIZE - 1) return null
    if (anchor.column + shape.width - 1 > Board.SIZE - 1) return null
    var mask = 0L
    for (offset in shape.offsets) {
        mask = mask or (1L shl ((anchor.row + offset.row) * Board.SIZE + anchor.column + offset.column))
    }
    return mask
}

/** Row masks: row `r` occupies bits `r * 8` to `r * 8 + 7`. */
private val ROW_MASKS: LongArray = LongArray(Board.SIZE) { row -> 0xFFL shl (row * Board.SIZE) }

/** Column masks: column `c` occupies bits `c`, `8 + c`, ..., `56 + c`. */
private val COLUMN_MASKS: LongArray = LongArray(Board.SIZE) { column ->
    var mask = 0L
    for (row in 0 until Board.SIZE) {
        mask = mask or (1L shl (row * Board.SIZE + column))
    }
    mask
}

/**
 * Immediate score of a tentative placement (docs/RULES.md step 3):
 * `n` when no line completes and `n + 12 * L^2 + 4 * streak` when `L`
 * lines do, with `n` the placed size, `L` the completed lines of the
 * tentative board and `streak` the streak before the move (the engine
 * adds `4 * (newStreak - 1)` and `newStreak = streak + 1`).
 *
 * @param tentativeMask occupancy after placing, without clearing.
 * @param placedSize `n`, the size of the placed shape.
 * @param streak the streak of the state before the move.
 */
internal fun immediateScore(tentativeMask: Long, placedSize: Int, streak: Int): Long {
    var lines = 0
    for (rowMask in ROW_MASKS) {
        if (tentativeMask and rowMask == rowMask) lines++
    }
    for (columnMask in COLUMN_MASKS) {
        if (tentativeMask and columnMask == columnMask) lines++
    }
    val n = placedSize.toLong()
    return if (lines == 0) n else n + 12L * lines * lines + 4L * streak
}