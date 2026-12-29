package dev.javiyt.blockgridrivals.app

import java.util.Random

/**
 * Injectable source of session seeds (docs/tasks/T08.md): the
 * [GameViewModel] requests exactly one seed per session, at creation
 * time, and never during a recomposition (AC-3). Tests inject a fixed
 * source with a request counter; production injects [RandomSeedSource].
 *
 * The engine normalizes the seed to an unsigned 32-bit value when the
 * session is created (docs/RULES.md, «Free mode»), so any Long is valid
 * here. There is no network, no permissions and no global state in the
 * engine (docs/ARCHITECTURE.md): the RNG is local to the app process.
 */
fun interface SeedSource {
    /** Returns the next session seed. Called exactly once per session. */
    fun nextSeed(): Long
}

/**
 * Production seed source: a local random generator. No network, no
 * permissions, no telemetry (AGENTS.md; out of scope of T08).
 */
class RandomSeedSource : SeedSource {

    private val random = Random()

    override fun nextSeed(): Long = random.nextLong()
}