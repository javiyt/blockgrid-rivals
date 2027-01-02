package dev.javiyt.blockgridrivals.app.harness

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AC-4 evidence of T42 (docs/tasks/T42.md): the JVM [awaitCondition]
 * fails with a diagnostic on a condition that never becomes true and
 * never hangs — the bounded wait of the Robolectric harness (the
 * PAUSED-looper adaptation of T25's `awaitCondition`). Runs under
 * Robolectric: the helper idles the main looper on every poll, so the
 * sandbox must be the one AndroidJUnit4 sets up.
 */
@RunWith(AndroidJUnit4::class)
class JourneyHarnessTest {

    @Test
    fun aNeverTrueConditionFailsWithADiagnosticAndNeverHangs() {
        val startNanos = System.nanoTime()
        var failure: Throwable? = null
        try {
            awaitCondition("the condition that never becomes true", timeoutMillis = 200) { false }
        } catch (expected: AssertionError) {
            failure = expected
        }
        assertNotNull(
            "awaitCondition must fail on a never-true condition",
            failure,
        )
        val message = failure!!.message.orEmpty()
        assertTrue(
            "the diagnostic must name the timeout and the description, was: $message",
            message.contains("timed out after 200ms waiting for:") &&
                message.contains("the condition that never becomes true"),
        )
        // The bounded wait must return near the timeout, never hang:
        // a well-bounded 200ms wait stays far below this ceiling.
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000
        assertTrue(
            "the bounded wait must not hang, took ${elapsedMillis}ms",
            elapsedMillis < 5_000,
        )
    }

    @Test
    fun aConditionThatBecomesTrueReturnsNormally() {
        var polls = 0
        awaitCondition(
            "the condition that becomes true on the second poll",
            timeoutMillis = 2_000,
        ) {
            polls += 1
            polls >= 2
        }
        assertTrue(
            "the condition must be polled at least twice, was $polls",
            polls >= 2,
        )
    }
}