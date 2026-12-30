package dev.javiyt.blockgridrivals.engine.balance

import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.SeededPlayer
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import dev.javiyt.blockgridrivals.engine.resultState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-2 of docs/tasks/T26.md (issue #26): the reviewed reference traces
 * of [BalanceReferenceTraces] are reproducible. Each trace is replayed
 * through [SeededPlayer.replay] (the documented replay contract of
 * T11), the simulator reproduces the recorded result at the trace
 * length, and the strategy re-derives the recorded action list step by
 * step — so a drift in the strategies, the rules or the content fails
 * here instead of silently changing the report data.
 */
class BalanceReferenceTracesTest {

    @Test
    fun `the free trace replays and reproduces its recorded result`() {
        val trace = BalanceReferenceTraces.freeTrace

        // Replay through the documented contract: every action accepted,
        // final state equal to the recorded result.
        val results = SeededPlayer.replay(trace.seed, trace.actions)
        assertTrue("trace ${trace.name}: every action must be accepted",
            results.all { it is PlayResult.Accepted })
        val final = results.last().resultState()
        assertEquals(trace.expected.turns, final.turn)
        assertEquals(trace.expected.points, final.points)
        assertEquals(GamePhase.LOST, final.phase)
        assertEquals(trace.expected.endReason, final.endReason)

        // The simulator reproduces the recorded result at the trace length.
        assertEquals(trace.expected, simulateFree(trace.seed, trace.strategy, trace.actions.size))

        // The strategy re-derives the recorded actions at every step.
        var state = newGame(trace.seed)
        for (step in trace.actions) {
            assertEquals("trace ${trace.name}: turn ${step.turn}", step, trace.strategy.nextStep(state))
            val result = play(state, dev.javiyt.blockgridrivals.engine.PlayAction(
                state.deal.seed, state.turn, step.slot, step.anchor,
            ))
            state = (result as PlayResult.Accepted).state
        }
        assertEquals(trace.expected.turns, state.turn)
    }

    @Test
    fun `the campaign trace replays and reproduces its recorded result`() {
        val trace = BalanceReferenceTraces.campaignTrace
        val (_, levels) = loadCampaign()
        val level = levels.first { it.id == trace.levelId }

        // Replay through the documented contract over the real level.
        val initial = newCampaignGame(level, trace.contentVersion)
        val results = SeededPlayer.replay(initial, trace.actions)
        assertTrue("trace ${trace.name}: every action must be accepted",
            results.all { it is PlayResult.Accepted })
        val final = results.last().resultState()
        assertEquals(GamePhase.WON, final.phase)
        assertEquals(trace.expected.outcome, final.endReason.name)
        assertEquals(trace.expected.turns, final.turn)
        assertEquals(trace.expected.points, final.points)
        assertEquals(trace.expected.lines, final.campaign!!.lines)
        assertEquals(trace.expected.gems, final.campaign!!.gems)

        // The simulator reproduces the recorded result at the trace length.
        assertEquals(trace.expected, simulateCampaign(level, trace.contentVersion, trace.strategy, trace.actions.size))

        // The strategy re-derives the recorded actions at every step.
        var state = initial
        for (step in trace.actions) {
            assertEquals("trace ${trace.name}: turn ${step.turn}", step, trace.strategy.nextStep(state))
            val result = play(state, dev.javiyt.blockgridrivals.engine.PlayAction(
                state.deal.seed, state.turn, step.slot, step.anchor,
            ))
            state = (result as PlayResult.Accepted).state
        }
        assertEquals(trace.expected.turns, state.turn)
    }

    @Test
    fun `both reviewed traces exist and cover both strategies`() {
        assertEquals(2, BalanceReferenceTraces.all.size)
        assertEquals(
            setOf(BalanceStrategy.FIRST_LEGAL_MOVE, BalanceStrategy.HIGHEST_IMMEDIATE_SCORE),
            setOf(BalanceReferenceTraces.freeTrace.strategy, BalanceReferenceTraces.campaignTrace.strategy),
        )
        assertTrue(BalanceReferenceTraces.freeTrace.actions.isNotEmpty())
        assertTrue(BalanceReferenceTraces.campaignTrace.actions.isNotEmpty())
    }
}