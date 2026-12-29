package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sweep of docs/tasks/T11.md (issue #11), sheet point 3: 100 seeds
 * (`0L..99L`, documented and deterministic) with up to 100 moves each,
 * played by [SeededPlayer] with the mixed random/first-fit policy.
 *
 * Every reached state must satisfy the acceptance criteria of T11:
 * identical replay of the same action list at each step (AC-1a),
 * rejection preservation (AC-1b), the occupancy invariant (AC-2a), no
 * residual full lines per the independent [MoveOracle] (AC-2b) and the
 * `hasMove`/oracle contrast with terminal states lacking a move
 * (AC-3a).
 *
 * On failure, every assertion message carries the seed and the minimum
 * prefix of actions that leads to the failing step (sheet: «Print the
 * seed and the minimum prefix that leads to the first failure»). No
 * test is disabled and the sweep runs inside `:engine:test`: the
 * measured cost is seconds, far below the 30-minute CI limit
 * (.github/workflows/android-ci.yml), so no separate task is needed.
 */
class SeedInvariantSweepTest {

    @Test
    fun `sweep of 100 seeds up to 100 moves preserves the invariants and replays identically`() {
        var lostSeeds = 0

        for (seed in 0L..99L) {
            val actions = SeededPlayer.actionsFor(seed, MAX_MOVES)
            val first = SeededPlayer.replay(seed, actions)
            val second = SeededPlayer.replay(seed, actions)

            // AC-1a: two repetitions give the same complete state at
            // each step.
            assertEquals("seed $seed: replay size", first.size, second.size)
            first.forEachIndexed { index, result ->
                assertEquals(
                    failureLabel(seed, actions, index),
                    result,
                    second[index],
                )
            }

            // Per-step invariants over the first replay.
            var state = newGame(seed)
            for (index in actions.indices) {
                val label = failureLabel(seed, actions, index)
                when (val result = first[index]) {
                    is PlayResult.Rejected ->
                        InvariantChecks.assertRejected(label, state, result, result.reason)
                    is PlayResult.Accepted -> {
                        InvariantChecks.assertOccupancy(label, state, result.delta, result.state)
                        InvariantChecks.assertLines(label, state, result.delta, result.state)
                        InvariantChecks.assertOracleContrast(label, result.state)
                        state = result.state
                    }
                }
            }
            InvariantChecks.assertOracleContrast(failureLabel(seed, actions, actions.lastIndex), state)
            if (state.phase == GamePhase.LOST) lostSeeds++
        }

        // Coverage guard (risk R3 of the plan): the mixed policy must
        // reach the terminal phase within the limit; otherwise the
        // terminal part of AC-3 would be unexercised by the sweep.
        assertTrue(
            "expected at least one seed to reach LOST within $MAX_MOVES moves, got none in 100",
            lostSeeds > 0,
        )
    }

    /**
     * The seed and the minimum prefix of actions that leads to the step
     * at [index] (inclusive): the reproducible context the sheet
     * requires in the first failure.
     */
    private fun failureLabel(seed: Long, actions: List<TraceStep>, index: Int): String =
        "seed $seed, prefix ${actions.take(index + 1)}"

    private companion object {
        /** Sheet point 3: up to 100 moves per seed. */
        const val MAX_MOVES = 100
    }
}