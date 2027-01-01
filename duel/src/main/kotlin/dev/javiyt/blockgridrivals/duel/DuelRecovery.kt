package dev.javiyt.blockgridrivals.duel

/**
 * Monotonic time source of the T35 recovery layer (docs/tasks/T35.md
 * decision D1). `:duel` stays deterministic: the class never reads a
 * real clock itself — [DuelSession] only consults an injected instance,
 * so tests drive time with a fake clock and production injects a
 * `System.nanoTime()`-based adapter. Implementations must be monotonic
 * (a backwards jump must never pause or expire a room).
 */
fun interface DuelClock {

    /** Current time in milliseconds; only differences are meaningful. */
    fun nowMillis(): Long
}

/**
 * Recovery timing of docs/DUELS.md («A prolonged cut ... 3 s heartbeat,
 * 10 s silence, 30 s recovery window») as T35 decision D1. The three
 * limits are ordered (`heartbeat < silence < recovery`) and strictly
 * positive; [DuelRecoveryLimits] validates the ordering in its init so
 * an impossible configuration fails at construction, never at runtime.
 *
 * @property heartbeatMillis idle time before a PING is emitted.
 * @property silenceMillis time without any traffic before the room
 *   pauses (LINK_PAUSED) and inputs are suspended.
 * @property recoveryMillis time without recovery inside a pause before
 *   the round is interrupted (no winner, retry offered).
 */
data class DuelRecoveryLimits(
    val heartbeatMillis: Long = DEFAULT_HEARTBEAT_MILLIS,
    val silenceMillis: Long = DEFAULT_SILENCE_MILLIS,
    val recoveryMillis: Long = DEFAULT_RECOVERY_MILLIS,
) {

    init {
        require(heartbeatMillis > 0) { "heartbeatMillis must be positive, got $heartbeatMillis" }
        require(silenceMillis > heartbeatMillis) {
            "silenceMillis ($silenceMillis) must exceed heartbeatMillis ($heartbeatMillis)"
        }
        require(recoveryMillis > silenceMillis) {
            "recoveryMillis ($recoveryMillis) must exceed silenceMillis ($silenceMillis)"
        }
    }

    companion object {

        /** The 3 s heartbeat of docs/DUELS.md. */
        const val DEFAULT_HEARTBEAT_MILLIS: Long = 3_000L

        /** The 10 s silence threshold of docs/DUELS.md. */
        const val DEFAULT_SILENCE_MILLIS: Long = 10_000L

        /** The 30 s recovery window of docs/DUELS.md. */
        const val DEFAULT_RECOVERY_MILLIS: Long = 30_000L

        /** The docs/DUELS.md defaults (3 s / 10 s / 30 s). */
        val DEFAULT: DuelRecoveryLimits = DuelRecoveryLimits()
    }
}