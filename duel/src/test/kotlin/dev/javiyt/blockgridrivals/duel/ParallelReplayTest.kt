package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

/**
 * Acceptance criterion 1 of docs/tasks/T30.md (issue #30): «The 24
 * levels replayed in parallel end with the same result in both
 * instances.»
 *
 * Every verified solution of T14 (content/solutions.json, L01–L24,
 * 195 actions) is replayed by both seats of the duel — each seat runs
 * the same trace on its own mirrored board, the draw scenario of
 * docs/DUELS.md «Acceptance test with two phones» — in independent
 * [DuelMirror] instances fed with **different interleavings**:
 *
 * - instance 1: strict alternation A-first;
 * - instance 2: pseudo-random greedy merge with a fixed seed (the
 *   order is reproducible, plan risk R3);
 * - instance 3: batch-reversed merge (chunks of TRAY_SIZE events,
 *   starting with B and alternating per chunk).
 *
 * The board state ([GameState], compared by content), the outcomes and
 * the summary ([DuelResult]) are computed independently per instance
 * and must be identical; each mirror is also cross-checked against the
 * raw engine contract, and the instances use **different round
 * identifiers** to prove the result never depends on the round label
 * (docs/DUELS.md: the round id never enters the canonical bytes).
 *
 * The data are the real, reproducible content files; the solutions
 * parser is the strict scanner of [SolutionsReader] (fails loudly on
 * any drift). No test is disabled.
 */
class ParallelReplayTest {

    private val campaign = realCampaign()
    private val solutions = readSolutions()

    // ----------------------------------------------------------------
    // Reproducible data (T14 baseline echoed by this reader).
    // ----------------------------------------------------------------

    @Test
    fun `the solutions document holds the 24 levels and 195 actions`() {
        assertEquals(campaign.levels.map { it.id }, solutions.keys.toList())
        assertEquals(24, solutions.size)
        assertEquals(195, solutions.values.sumOf { it.size })
        solutions.forEach { (levelId, trace) ->
            assertTrue("trace of $levelId is empty", trace.isNotEmpty())
        }
    }

    // ----------------------------------------------------------------
    // AC-1: identical results across independent instances.
    // ----------------------------------------------------------------

    @Test
    fun `the 24 levels replayed in parallel end with the same result in both instances`() {
        campaign.levels.forEach { level ->
            val trace = solutions.getValue(level.id)

            // Both seats replay the same verified solution: identical
            // boards, identical scores, victory at the last action.
            val instance1 = replay(level, trace, "round-t30-p1") { a, b -> interleaveAlternating(a, b) }
            val instance2 = replay(level, trace, "round-t30-p2") { a, b -> interleaveSeeded(a, b, SEED) }
            val instance3 = replay(level, trace, "round-t30-p3") { a, b -> interleaveBatchReversed(a, b) }

            val stateA1 = instance1.state(DuelPlayer.A)
            val stateA2 = instance2.state(DuelPlayer.A)
            val stateA3 = instance3.state(DuelPlayer.A)

            // Same board state in every independent instance.
            assertEquals("A state of ${level.id} differs across instances", stateA1, stateA2)
            assertEquals("A state of ${level.id} differs across instances", stateA1, stateA3)
            assertEquals("B state of ${level.id} differs across instances", instance1.state(DuelPlayer.B), instance2.state(DuelPlayer.B))
            assertEquals("B state of ${level.id} differs across instances", instance1.state(DuelPlayer.B), instance3.state(DuelPlayer.B))

            // Same result in both seats: the same trace on the same
            // level always produces the same board.
            assertEquals("seats differ on ${level.id}", stateA1, instance1.state(DuelPlayer.B))

            // Victory exactly at the last action, in every instance.
            assertEquals(GamePhase.WON, stateA1.phase)
            assertEquals(EndReason.VICTORY, stateA1.endReason)
            assertEquals(trace.size.toLong(), stateA1.turn)
            assertTrue("expected points on ${level.id}", stateA1.points > 0)

            // Outcomes and summary computed independently and equal.
            assertEquals(instance1.outcome(DuelPlayer.A), instance2.outcome(DuelPlayer.A))
            assertEquals(instance1.outcome(DuelPlayer.B), instance3.outcome(DuelPlayer.B))
            assertEquals(instance1.summary(), instance2.summary())
            assertEquals(instance1.summary(), instance3.summary())
            // Both seats solved with the same score: a draw (docs/DUELS.md).
            assertEquals(DuelOutcome.DRAW, instance1.summary().outcome)
            assertEquals(DuelReason.TIED_SCORE, instance1.summary().reason)

            // Cross-check against the raw engine contract: the mirror
            // reproduces the engine exactly (points never come from a
            // remote event; the state is the engine's).
            val engineState = engineReplay(level, trace)
            assertEquals("mirror state of ${level.id} differs from the engine", engineState, stateA1)
        }
    }

    @Test
    fun `the interleavings are reproducible with the fixed seed`() {
        val trace = solutions.getValue("L21") // the longest trace (20 actions).
        val events = trace.mapIndexed { index, step ->
            MoveEvent(DuelPlayer.A, "round-t30-repro", index + 1L, step.slot, step.row, step.column)
        }
        val first = interleaveSeeded(events, events.reversed(), SEED)
        val second = interleaveSeeded(events, events.reversed(), SEED)
        assertEquals(first, second)
        // The seeded merge really differs from strict alternation.
        assertTrue(first != interleaveAlternating(events, events.reversed()))
    }

    // ----------------------------------------------------------------
    // Harness: one independent mirror instance per interleaving.
    // ----------------------------------------------------------------

    /**
     * Replays the trace of [level] for both seats in one fresh
     * [DuelMirror] built on [roundId]; [interleave] merges the two
     * per-player event streams (each one keeps its own sequence order)
     * into the delivery order. Every delivery must be ACCEPTED: the
     * per-player sequences arrive in order regardless of the merge.
     */
    private fun replay(
        level: dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel,
        trace: List<ReplayStep>,
        roundId: String,
        interleave: (List<MoveEvent>, List<MoveEvent>) -> List<MoveEvent>,
    ): DuelMirror {
        val spec = ChallengeSpec.of(campaign, level, roundId)
        val mirror = DuelMirror(spec)
        mirror.admit(DuelPlayer.A, ChannelId("chan-a"))
        mirror.admit(DuelPlayer.B, ChannelId("chan-b"))

        val eventsA = trace.mapIndexed { index, step ->
            MoveEvent(DuelPlayer.A, roundId, index + 1L, step.slot, step.row, step.column)
        }
        val eventsB = trace.mapIndexed { index, step ->
            MoveEvent(DuelPlayer.B, roundId, index + 1L, step.slot, step.row, step.column)
        }

        interleave(eventsA, eventsB).forEach { event ->
            val origin = checkNotNull(mirror.channelOf(event.player)) {
                "player ${event.player} must be admitted before delivering its events"
            }
            val classification = mirror.apply(origin, event)
            assertEquals(
                "event ${event.player}#${event.sequence} of ${level.id}",
                MoveClassification.ACCEPTED,
                classification,
            )
        }
        return mirror
    }

    /** Replays [trace] over a fresh session through the raw engine contract. */
    private fun engineReplay(
        level: dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel,
        trace: List<ReplayStep>,
    ): GameState {
        var state = newCampaignGame(level, campaign.version)
        trace.forEach { step ->
            when (val played = play(
                state,
                PlayAction(
                    sessionId = state.deal.seed,
                    turn = state.turn,
                    slot = step.slot,
                    anchor = Anchor(step.row, step.column),
                ),
            )) {
                is PlayResult.Accepted -> state = played.state
                is PlayResult.Rejected ->
                    fail("expected the engine to accept slot ${step.slot} at (${step.row}, ${step.column}), got $played")
            }
        }
        return state
    }

    // ----------------------------------------------------------------
    // Interleavings (deterministic, reproducible — plan risk R3).
    // ----------------------------------------------------------------

    /** Strict alternation starting with A: A1 B1 A2 B2 ... */
    private fun interleaveAlternating(a: List<MoveEvent>, b: List<MoveEvent>): List<MoveEvent> {
        val out = mutableListOf<MoveEvent>()
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            if (i < a.size) out += a[i++]
            if (j < b.size) out += b[j++]
        }
        return out
    }

    /**
     * Pseudo-random greedy merge with the fixed [seed]: each remaining
     * stream is picked by a seeded coin, so the order is reproducible
     * across runs while differing from strict alternation. Per-player
     * order is preserved by construction (events are consumed from the
     * head of each stream).
     */
    private fun interleaveSeeded(a: List<MoveEvent>, b: List<MoveEvent>, seed: Long): List<MoveEvent> {
        val random = Random(seed)
        val out = mutableListOf<MoveEvent>()
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            val takeA = when {
                i >= a.size -> false
                j >= b.size -> true
                else -> random.nextBoolean()
            }
            if (takeA) out += a[i++] else out += b[j++]
        }
        return out
    }

    /**
     * Batch-reversed merge: the two streams are consumed in chunks of
     * TRAY_SIZE events and the chunk order is reversed relative to the
     * alternation (B's chunk first, then alternating per chunk), while
     * each player's sequence order stays intact.
     */
    private fun interleaveBatchReversed(a: List<MoveEvent>, b: List<MoveEvent>): List<MoveEvent> {
        val out = mutableListOf<MoveEvent>()
        var i = 0
        var j = 0
        var bFirst = true
        while (i < a.size || j < b.size) {
            if (bFirst) {
                val endB = minOf(j + TRAY_SIZE, b.size)
                out += b.subList(j, endB)
                j = endB
                val endA = minOf(i + TRAY_SIZE, a.size)
                out += a.subList(i, endA)
                i = endA
            } else {
                val endA = minOf(i + TRAY_SIZE, a.size)
                out += a.subList(i, endA)
                i = endA
                val endB = minOf(j + TRAY_SIZE, b.size)
                out += b.subList(j, endB)
                j = endB
            }
            bFirst = !bFirst
        }
        return out
    }

    companion object {
        /** Fixed seed of the pseudo-random interleaving (reproducible). */
        private const val SEED: Long = 30L
    }
}