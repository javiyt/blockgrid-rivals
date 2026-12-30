package dev.javiyt.blockgridrivals.engine.balance

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.TraceStep

/**
 * Reviewed reference traces of T26 (docs/tasks/T26.md, acceptance
 * criterion 2: «Preserve at least one short reproducible trace, if it
 * exists»): fixed, reproducible data — seed (or level identity) plus
 * action list plus result — following the precedent of
 * [dev.javiyt.blockgridrivals.engine.ReferenceGameTraces] (T11). The
 * traces are Kotlin constants, not engine resources: the engine has no
 * I/O (docs/ARCHITECTURE.md), so the data travels with the test source
 * set.
 *
 * Both traces were reviewed against the engine: each action list is
 * exactly what the strategy plays at every step (the trace test
 * re-derives it), and the recorded results match the replay through
 * [dev.javiyt.blockgridrivals.engine.SeededPlayer.replay] and the
 * simulator. If the strategies or the rules change, these tests fail
 * and the traces must be re-reviewed, exactly as in T11.
 */
object BalanceReferenceTraces {

    /**
     * Free trace: seed 111 with [BalanceStrategy.FIRST_LEGAL_MOVE], the
     * shortest game of the 500-seed sweep (14 accepted turns). The game
     * ends blocked at turn 14 with 56 points; the single line cleared
     * during the session keeps the streak at 1. Reviewed row of the
     * sweep: `111 14 56 TERMINAL 1 1 1 BLOCKED`.
     */
    val freeTrace: FreeTrace = FreeTrace(
        name = "free-seed-111-first-legal",
        seed = 111L,
        strategy = BalanceStrategy.FIRST_LEGAL_MOVE,
        actions = listOf(
            TraceStep(turn = 0L, slot = 0, anchor = Anchor(0, 0)),
            TraceStep(turn = 1L, slot = 1, anchor = Anchor(0, 3)),
            TraceStep(turn = 2L, slot = 2, anchor = Anchor(0, 4)),
            TraceStep(turn = 3L, slot = 0, anchor = Anchor(1, 0)),
            TraceStep(turn = 4L, slot = 1, anchor = Anchor(0, 7)),
            TraceStep(turn = 5L, slot = 2, anchor = Anchor(2, 4)),
            TraceStep(turn = 6L, slot = 0, anchor = Anchor(1, 6)),
            TraceStep(turn = 7L, slot = 1, anchor = Anchor(3, 0)),
            TraceStep(turn = 8L, slot = 2, anchor = Anchor(3, 3)),
            TraceStep(turn = 9L, slot = 0, anchor = Anchor(3, 6)),
            TraceStep(turn = 10L, slot = 1, anchor = Anchor(4, 0)),
            TraceStep(turn = 11L, slot = 2, anchor = Anchor(5, 0)),
            TraceStep(turn = 12L, slot = 0, anchor = Anchor(0, 4)),
            TraceStep(turn = 13L, slot = 1, anchor = Anchor(5, 4)),
        ),
        expected = BalanceGameResult(
            seed = 111L,
            strategy = BalanceStrategy.FIRST_LEGAL_MOVE,
            turns = 14L,
            points = 56L,
            terminal = true,
            truncated = false,
            endReason = EndReason.BLOCKED,
            maxStreak = 1,
            clearingMoves = 1,
            totalLines = 1,
        ),
    )

    /**
     * Adventure trace: level L01 of content/campaign.json (content
     * version 1) with [BalanceStrategy.HIGHEST_IMMEDIATE_SCORE]. The
     * square in slot B at G1 completes row 0 and wins in one turn with
     * 16 points — the reference solution route documented in
     * docs/RULES.md «Reference cases» and content/solutions.json.
     */
    val campaignTrace: CampaignTrace = CampaignTrace(
        name = "campaign-L01-highest-score",
        levelId = "L01",
        contentVersion = 1,
        strategy = BalanceStrategy.HIGHEST_IMMEDIATE_SCORE,
        actions = listOf(
            TraceStep(turn = 0L, slot = 1, anchor = Anchor(0, 6)),
        ),
        expected = CampaignSimResult(
            levelId = "L01",
            strategy = BalanceStrategy.HIGHEST_IMMEDIATE_SCORE,
            outcome = "VICTORY",
            turns = 1L,
            points = 16L,
            batchesPlayed = 1,
            lines = 1,
            gems = 0,
        ),
    )

    /** All reviewed traces: one Free and one Adventure. */
    val all: List<Any> get() = listOf(freeTrace, campaignTrace)
}

/**
 * A reviewed Free trace: the seed, the strategy, the action list and
 * the expected [BalanceGameResult] (terminal or truncated classification
 * included). The action list is what the strategy plays at every step,
 * in order.
 */
data class FreeTrace(
    val name: String,
    val seed: Long,
    val strategy: BalanceStrategy,
    val actions: List<TraceStep>,
    val expected: BalanceGameResult,
)

/**
 * A reviewed Adventure trace: the level identity and content version
 * (the session seed is derived from them, docs/tasks/T13.md), the
 * strategy, the action list and the expected [CampaignSimResult].
 */
data class CampaignTrace(
    val name: String,
    val levelId: String,
    val contentVersion: Int,
    val strategy: BalanceStrategy,
    val actions: List<TraceStep>,
    val expected: CampaignSimResult,
)