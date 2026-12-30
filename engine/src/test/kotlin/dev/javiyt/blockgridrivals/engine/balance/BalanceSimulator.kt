package dev.javiyt.blockgridrivals.engine.balance

import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play

/**
 * Pure core of the T26 balance simulation (docs/tasks/T26.md, sheet
 * point 1): a JVM simulation outside the APK, over the public engine
 * contract (`newGame(seed), play(state, action)` and
 * `newCampaignGame(level, contentVersion)`). No clock, no I/O, no
 * randomness: the same inputs always produce the same [BalanceGameResult].
 *
 * Classification of a session (sheet point 2):
 * - **terminal**: the phase is [GamePhase.LOST] before the turn limit
 *   (in Free mode, the only end reason is [EndReason.BLOCKED]);
 * - **truncated**: the phase is still [GamePhase.PLAYING] when the
 *   accepted turn count reaches the limit. The two classes are
 *   exclusive and exhaustive, so `terminal + truncated` counts every
 *   simulated game (acceptance criterion 1 of the issue).
 */

/**
 * Result of one Free simulation: the seed and strategy that produced
 * it, the accepted turn count, the final points, the terminal or
 * truncated classification with its exact end reason, and the session
 * aggregates the report needs (maximum streak, moves that completed at
 * least one line and total lines cleared).
 */
data class BalanceGameResult(
    val seed: Long,
    val strategy: BalanceStrategy,
    /** Accepted moves played (the final `state.turn`). */
    val turns: Long,
    val points: Long,
    /** True when the session ended in [GamePhase.LOST] before the limit. */
    val terminal: Boolean,
    /** True when the session was still [GamePhase.PLAYING] at the limit. */
    val truncated: Boolean,
    val endReason: EndReason,
    /** Maximum streak reached during the session. */
    val maxStreak: Int,
    /** Moves that completed one or more lines (the report's «combos»). */
    val clearingMoves: Int,
    /** Total lines completed during the session. */
    val totalLines: Int,
)

/**
 * Result of one Adventure simulation (sheet point 2: the deterministic
 * proxy of «attempts per level»): the outcome, the accepted turns, the
 * points, the batches from which at least one piece was played, and
 * the cumulative lines and gems at the end.
 */
data class CampaignSimResult(
    val levelId: String,
    val strategy: BalanceStrategy,
    /** `VICTORY`, `BLOCKED`, `OUT_OF_BATCHES` or `TRUNCATED`. */
    val outcome: String,
    val turns: Long,
    val points: Long,
    /** Batches of the level that received at least one accepted move. */
    val batchesPlayed: Int,
    val lines: Int,
    val gems: Int,
)

/**
 * Simulates one Free session: seeds `0..499` and a turn limit of 300
 * per the issue, but both are parameters so the tests can run at a
 * small scale. The loop plays [BalanceStrategy.nextStep] over the
 * public [play] contract; a rejected action would mean the strategy
 * geometry drifted from the engine and fails loudly (it never silently
 * counts as a move).
 *
 * A session with no legal move while [GamePhase.PLAYING] is recorded
 * as terminal [EndReason.BLOCKED] (defensive: the engine already
 * evaluates the blockage after every accepted move, so this branch is
 * unreachable in practice).
 */
fun simulateFree(seed: Long, strategy: BalanceStrategy, turnLimit: Int): BalanceGameResult {
    var state = newGame(seed)
    var maxStreak = 0
    var clearingMoves = 0
    var totalLines = 0
    while (state.phase == GamePhase.PLAYING && state.turn < turnLimit) {
        val step = strategy.nextStep(state)
            ?: return BalanceGameResult(
                seed = seed,
                strategy = strategy,
                turns = state.turn,
                points = state.points,
                terminal = true,
                truncated = false,
                endReason = EndReason.BLOCKED,
                maxStreak = maxStreak,
                clearingMoves = clearingMoves,
                totalLines = totalLines,
            )
        val action = PlayAction(
            sessionId = state.deal.seed,
            turn = state.turn,
            slot = step.slot,
            anchor = step.anchor,
        )
        val result = play(state, action)
        val accepted = result as? PlayResult.Accepted
            ?: error("seed $seed turn ${state.turn}: ${strategy} chose an illegal move: $result")
        if (accepted.delta.completedLines > 0) {
            clearingMoves++
            totalLines += accepted.delta.completedLines
        }
        if (accepted.delta.newStreak > maxStreak) maxStreak = accepted.delta.newStreak
        state = accepted.state
    }
    val terminal = state.phase == GamePhase.LOST
    val truncated = state.phase == GamePhase.PLAYING
    check(terminal || truncated) { "seed $seed: unexpected phase ${state.phase}" }
    return BalanceGameResult(
        seed = seed,
        strategy = strategy,
        turns = state.turn,
        points = state.points,
        terminal = terminal,
        truncated = truncated,
        endReason = state.endReason,
        maxStreak = maxStreak,
        clearingMoves = clearingMoves,
        totalLines = totalLines,
    )
}

/**
 * Simulates one Adventure level with [strategy] over the finite
 * batches of [level] (docs/tasks/T13.md): the same loop as [simulateFree]
 * with [newCampaignGame] as the initial state. The batches are finite,
 * so a real level ends in `VICTORY`, `BLOCKED` or `OUT_OF_BATCHES`
 * before any reasonable limit; [turnLimit] is a safety net and a level
 * still [GamePhase.PLAYING] at the limit is reported as `TRUNCATED`.
 *
 * [batchesPlayed] counts the batches that received at least one
 * accepted move: the deterministic proxy of the consumption the report
 * uses for «attempts per level» (the human attempts need the test with
 * people and stay pending, per the issue).
 */
fun simulateCampaign(
    level: CampaignLevel,
    contentVersion: Int,
    strategy: BalanceStrategy,
    turnLimit: Int,
): CampaignSimResult {
    var state = newCampaignGame(level, contentVersion)
    val batchesPlayed = HashSet<Int>()
    while (state.phase == GamePhase.PLAYING && state.turn < turnLimit) {
        val step = strategy.nextStep(state) ?: break
        val action = PlayAction(
            sessionId = state.deal.seed,
            turn = state.turn,
            slot = step.slot,
            anchor = step.anchor,
        )
        val result = play(state, action)
        val accepted = result as? PlayResult.Accepted
            ?: error("level ${level.id} turn ${state.turn}: ${strategy} chose an illegal move: $result")
        batchesPlayed += state.campaign!!.batchIndex
        state = accepted.state
    }
    val outcome = when {
        state.phase == GamePhase.WON -> "VICTORY"
        state.phase == GamePhase.LOST -> state.endReason.name
        else -> "TRUNCATED"
    }
    return CampaignSimResult(
        levelId = level.id,
        strategy = strategy,
        outcome = outcome,
        turns = state.turn,
        points = state.points,
        batchesPlayed = batchesPlayed.size,
        lines = state.campaign!!.lines,
        gems = state.campaign!!.gems,
    )
}

/**
 * Nearest-rank percentile with exact integer arithmetic (no floating
 * point, so the report is byte-identical across runs — acceptance
 * criterion 2 of the issue): the value at rank
 * `ceil(percent * n / 100)` of the ascending-sorted array, clamped to
 * the valid ranks. `percent` is an integer in `0..100`; the median is
 * `percentile(sorted, 50)`.
 *
 * @param sorted ascending-sorted sample; the caller sorts it.
 * @throws IllegalArgumentException when empty or out of range.
 */
fun percentile(sorted: LongArray, percent: Int): Long {
    require(sorted.isNotEmpty()) { "percentile of an empty sample" }
    require(percent in 0..100) { "percent $percent outside 0..100" }
    val rank = ((percent.toLong() * sorted.size + 99) / 100).coerceIn(1L, sorted.size.toLong())
    return sorted[(rank - 1).toInt()]
}

/**
 * Ascending-sorted copy of [values], the input contract of [percentile].
 */
fun sortedValues(values: Collection<Long>): LongArray = values.toLongArray().also { it.sort() }