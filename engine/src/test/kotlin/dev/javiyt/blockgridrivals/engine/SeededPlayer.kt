package dev.javiyt.blockgridrivals.engine

import java.util.Random

/**
 * Seeded player of T11 (docs/tasks/T11.md, sheet point 1): a player of
 * seed and action list with slot, anchor and turn. Replaying a trace is
 * pure: the same inputs always produce the same [PlayResult] list, and a
 * rejection leaves the state (and the next draw) untouched, exactly as
 * [play] defines.
 */
object SeededPlayer {

    /**
     * Plays [actions] over [initial], returning one result per step. The
     * state advances only with accepted moves; a rejected result keeps
     * the input state (the engine returns it unmodified).
     */
    fun replay(initial: GameState, actions: List<TraceStep>): List<PlayResult> {
        var state = initial
        return actions.map { step ->
            val result = play(state, actionFor(state, step))
            state = result.resultState()
            result
        }
    }

    /** Plays [actions] over a fresh session created with [seed]. */
    fun replay(seed: Long, actions: List<TraceStep>): List<PlayResult> = replay(newGame(seed), actions)

    /** Builds the [PlayAction] that [step] means over [state]. */
    fun actionFor(state: GameState, step: TraceStep): PlayAction = PlayAction(
        sessionId = state.deal.seed,
        turn = step.turn,
        slot = step.slot,
        anchor = step.anchor,
    )

    /**
     * Deterministic action policy of the sweep (docs/tasks/T11.md,
     * sheet point 3): at each step, with probability 1/2 a fully random
     * action (slot 0..2 and anchor -1..8 on both axes, which may be
     * invalid to exercise rejection), and otherwise the first valid
     * action (slot ascending, anchors in row-major order). Stops at
     * [GamePhase.LOST] or after [maxMoves] actions. Fully deterministic
     * per seed: [Random] is specified and the board queries are pure.
     */
    fun actionsFor(seed: Long, maxMoves: Int): List<TraceStep> {
        val random = Random(seed)
        var state = newGame(seed)
        val actions = mutableListOf<TraceStep>()
        while (state.phase == GamePhase.PLAYING && actions.size < maxMoves) {
            val step = nextStep(state, random) ?: break
            actions += step
            state = play(state, actionFor(state, step)).resultState()
        }
        return actions
    }

    private fun nextStep(state: GameState, random: Random): TraceStep? {
        if (random.nextBoolean()) {
            return TraceStep(
                turn = state.turn,
                slot = random.nextInt(TRAY_SIZE),
                anchor = Anchor(
                    row = random.nextInt(-1, Board.SIZE + 1),
                    column = random.nextInt(-1, Board.SIZE + 1),
                ),
            )
        }
        return firstValidStep(state)
    }

    /**
     * First valid action: the lowest slot with a piece whose shape fits
     * at the first anchor in row-major order. Null when no piece fits
     * (the session must then be lost).
     */
    private fun firstValidStep(state: GameState): TraceStep? {
        state.deal.tray.pieces.forEachIndexed { slot, piece ->
            if (piece == null) return@forEachIndexed
            val shape = ShapeCatalog.byId(piece)
            for (row in 0 until Board.SIZE) {
                for (column in 0 until Board.SIZE) {
                    val anchor = Anchor(row, column)
                    if (inspect(state.board, shape, anchor).rejection == null) {
                        return TraceStep(state.turn, slot, anchor)
                    }
                }
            }
        }
        return null
    }
}

/**
 * The state carried by any result: the new one when accepted, the input
 * one when rejected (which [play] returns unmodified).
 */
fun PlayResult.resultState(): GameState = when (this) {
    is PlayResult.Accepted -> state
    is PlayResult.Rejected -> state
}