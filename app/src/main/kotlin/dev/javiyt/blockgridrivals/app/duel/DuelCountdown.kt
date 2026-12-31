package dev.javiyt.blockgridrivals.app.duel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The length of the pre-round countdown (docs/DUELS.md: «three-second
 *  countdown» between the single START and the first placement). */
const val DUEL_COUNTDOWN_SECONDS: Int = 3

/**
 * The injectable three-second countdown seam of docs/tasks/T32.md
 * (decision D6). The production ticker runs on the ViewModel scope
 * ([CoroutineDuelCountdown]); the JVM and instrumented tests inject a
 * manual ticker and drive the seconds, so no test depends on wall-clock
 * time (the repo norm: deterministic dispatchers, never arbitrary
 * pauses).
 *
 * The plan left «dispatcher vs ticker interface» as an open point; the
 * ticker interface is the resolved choice: `delay()` degrades to real
 * time on a dispatcher that is not a `Delay`, so a plain test dispatcher
 * cannot drive a coroutine countdown deterministically. T35 owns the
 * recovery clock — this seam only counts the pre-round seconds.
 */
interface DuelCountdown {

    /**
     * Starts the countdown: [onTick] receives the remaining seconds
     * (from [DUEL_COUNTDOWN_SECONDS] down to 1) and [onFinished] runs
     * once when the countdown ends.
     */
    fun start(onTick: (Int) -> Unit, onFinished: () -> Unit)

    /** Cancels a running countdown (idempotent). */
    fun cancel()
}

/**
 * The production ticker: one coroutine on the injected scope that
 * publishes the remaining seconds every second and finishes after
 * [DUEL_COUNTDOWN_SECONDS] seconds (docs/DUELS.md). The scope carries
 * the dispatcher; production passes the ViewModel scope (main thread).
 */
class CoroutineDuelCountdown(
    private val scope: CoroutineScope,
    private val seconds: Int = DUEL_COUNTDOWN_SECONDS,
) : DuelCountdown {

    private var job: Job? = null

    override fun start(onTick: (Int) -> Unit, onFinished: () -> Unit) {
        cancel()
        job = scope.launch {
            for (remaining in seconds downTo 1) {
                onTick(remaining)
                delay(1_000L)
            }
            onFinished()
        }
    }

    override fun cancel() {
        job?.cancel()
        job = null
    }
}