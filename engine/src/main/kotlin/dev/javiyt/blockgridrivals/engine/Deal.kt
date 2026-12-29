package dev.javiyt.blockgridrivals.engine

/**
 * Reproducible dealing of batches of three pieces (docs/tasks/T06.md).
 *
 * The generator is a pure LCG over an unsigned 32-bit state stored in a
 * [Long] (docs/RULES.md, «Free mode»): `s = (1664525 * s + 1013904223) and
 * 0xffffffff` and the piece index is `(s * 12) / 2^32` by integer division.
 * There are no global generators nor shared state (norm of
 * docs/ARCHITECTURE.md): every function is pure and the state travels
 * explicitly in [DealState], which can be serialized and restored from
 * primitive data to resume a game.
 *
 * The tray has three fixed slots A, B and C (indices 0, 1 and 2) with
 * optional piece identifiers: a spent slot stays `null` until the
 * replenishment. Spending a slot does not advance the generator; a new
 * batch is dealt only when the tray empties ("Another batch is only dealt
 * after spending the three pieces", docs/RULES.md). Duplicates within a
 * batch are allowed.
 *
 * Drawing and querying are separated: [draw] and [newDeal]/[consume] change
 * the generator state; reading [DealState.tray] is a pure query. The engine
 * never reshuffles when previewing, rotating the screen or reopening the
 * app (docs/RULES.md).
 */

/** LCG multiplier of the dealing (docs/RULES.md, «Free mode»). */
const val DRAW_MULTIPLIER: Long = 1664525L

/** LCG increment of the dealing (docs/RULES.md, «Free mode»). */
const val DRAW_INCREMENT: Long = 1013904223L

/** Mask of the unsigned 32-bit state stored in a [Long]. */
const val DRAW_MASK: Long = 0xffffffffL

/** Number of tray slots: the fixed positions A, B and C. */
const val TRAY_SIZE: Int = 3

private const val CATALOG_SIZE = 12
private const val TWO_POW_32 = 4294967296L

/**
 * One draw of the generator: the chosen piece identifier and the next
 * generator state (the `draw(state)` row of docs/ARCHITECTURE.md). Pure
 * function; the state is passed explicitly.
 */
data class Draw(val piece: PieceId, val nextState: Long)

/**
 * Takes one LCG step of the dealing over [state] and returns the new state
 * in the range `0..0xffffffff`. No side effects and no global state; [state]
 * can be any value in the 32-bit range.
 */
fun nextDrawState(state: Long): Long {
    // The product fits in a Long: 1664525 * 0xffffffff < Long.MAX_VALUE.
    return (DRAW_MULTIPLIER * state + DRAW_INCREMENT) and DRAW_MASK
}

/**
 * Performs one draw from [state]: applies an LCG step and translates the
 * state to the catalog index `(s * 12) / 2^32` (integer division). Mutates
 * nothing; returns the piece and the next state as a [Draw].
 */
fun draw(state: Long): Draw {
    val nextState = nextDrawState(state)
    val index = (nextState * CATALOG_SIZE) / TWO_POW_32
    return Draw(PieceId.of(index.toInt()), nextState)
}

/**
 * Tray of three fixed slots A, B and C (indices 0, 1 and 2) with optional
 * piece identifiers. A spent slot is represented with `null` and stays
 * empty until the joint replenishment. Immutable with equality by content,
 * like the rest of the engine models.
 */
data class Tray(val pieces: List<PieceId?>) {

    init {
        require(pieces.size == TRAY_SIZE) { "tray must have exactly $TRAY_SIZE slots" }
    }

    /** True when the three slots have a piece (a freshly dealt batch). */
    val isFull: Boolean
        get() = pieces.all { it != null }

    /** True when the three slots are spent. */
    val isEmpty: Boolean
        get() = pieces.all { it == null }
}

/**
 * Fragment of the stable state of docs/ARCHITECTURE.md relative to the
 * dealing (docs/tasks/T06.md): the seed with which the session was created,
 * the current generator state `s` and the tray of three slots with optional
 * IDs. Being an immutable data class, it can be serialized to primitives
 * and restored as is to resume the game (AC-3 of T06).
 */
data class DealState(
    /** Seed chosen by the app when creating the session (docs/RULES.md). */
    val seed: Long,

    /** Current generator state, in the range `0..0xffffffff`. */
    val state: Long,

    /** Current tray with the three fixed slots; the spent ones are `null`. */
    val tray: Tray,
)

/**
 * Creates a new batch from [seed]: consumes three draws in the order of
 * slots A, B and C ("Each batch consumes three draws, in order A, B, C",
 * docs/RULES.md, «Free mode»). The seed is normalized to an unsigned 32-bit
 * value before drawing. Deterministic: the same seed always produces the
 * same batch and the same state.
 */
fun newDeal(seed: Long): DealState {
    val (state, tray) = dealThree(seed and DRAW_MASK)
    return DealState(seed = seed, state = state, tray = tray)
}

/**
 * Spends the slot [slot] (0 = A, 1 = B, 2 = C) of [deal]. Only the
 * indicated slot stays empty; the generator state does not advance unless
 * the tray empties, in which case a complete new batch is replenished
 * (three draws in the order A, B and C) — "Another batch is only dealt
 * after spending the three pieces" (docs/RULES.md).
 *
 * Pure function: an invalid action (slot out of range or already spent)
 * throws [IllegalArgumentException] without modifying the input nor the
 * next draw (norm of docs/ARCHITECTURE.md).
 */
fun consume(deal: DealState, slot: Int): DealState {
    require(slot in 0 until TRAY_SIZE) { "tray slot $slot outside 0..${TRAY_SIZE - 1}" }
    require(deal.tray.pieces[slot] != null) { "tray slot $slot is already empty" }

    val remaining = deal.tray.pieces.toMutableList().also { it[slot] = null }
    if (remaining.any { it != null }) {
        // A piece remains in the tray: no replenishment and the generator
        // does not advance.
        return deal.copy(tray = Tray(remaining))
    }
    val (state, tray) = dealThree(deal.state)
    return deal.copy(state = state, tray = tray)
}

/**
 * Replenishes a complete batch from [state]: three draws in the order of
 * slots A, B and C. Returns the final generator state and the new tray.
 * Private helper shared by [newDeal] and [consume].
 */
private fun dealThree(state: Long): Pair<Long, Tray> {
    var current = state
    val pieces = ArrayList<PieceId?>(TRAY_SIZE)
    repeat(TRAY_SIZE) {
        val drawn = draw(current)
        current = drawn.nextState
        pieces += drawn.piece
    }
    return current to Tray(pieces)
}