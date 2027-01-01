package dev.javiyt.blockgridrivals.app.duel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The recovery ticker interval of T35 (issue #35): the session's
 *  silence detection is driven by this tick — one step per second is
 *  fine-grained enough for the 3 s / 10 s / 30 s limits of
 *  docs/DUELS.md and cheap on the main thread (the step is a
 *  non-blocking comparison inside [dev.javiyt.blockgridrivals.duel.DuelSession]). */
const val DUEL_RECOVERY_TICK_INTERVAL_MS: Long = 1_000L

/**
 * The injectable recovery ticker seam of docs/tasks/T35.md (decision
 * D7), the [DuelCountdown] precedent: the production ticker runs on
 * the ViewModel scope ([CoroutineDuelRecoveryTicker]); the tests
 * inject a manual ticker and drive the ticks, so no test depends on
 * wall-clock time (the repo norm: deterministic dispatchers, never
 * arbitrary pauses).
 *
 * The ticker owns no time of its own: each tick steps the session's
 * recovery state machine ([dev.javiyt.blockgridrivals.duel.DuelSession.tick])
 * under the room lock, which compares the injected [dev.javiyt.blockgridrivals.duel.DuelClock]
 * against the [dev.javiyt.blockgridrivals.duel.DuelRecoveryLimits].
 */
interface DuelRecoveryTicker {

    /** Starts ticking: [onTick] runs once per interval until [cancel]. */
    fun start(onTick: () -> Unit)

    /** Cancels a running ticker (idempotent). */
    fun cancel()
}

/**
 * The production ticker: one coroutine on the injected scope that
 * steps the session recovery every [DUEL_RECOVERY_TICK_INTERVAL_MS]
 * milliseconds. The scope carries the dispatcher; production passes
 * the ViewModel scope (main thread).
 */
class CoroutineDuelRecoveryTicker(
    private val scope: CoroutineScope,
    private val intervalMillis: Long = DUEL_RECOVERY_TICK_INTERVAL_MS,
) : DuelRecoveryTicker {

    private var job: Job? = null

    override fun start(onTick: () -> Unit) {
        cancel()
        job = scope.launch {
            while (isActive) {
                delay(intervalMillis)
                onTick()
            }
        }
    }

    override fun cancel() {
        job?.cancel()
        job = null
    }
}