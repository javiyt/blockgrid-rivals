package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.EndReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T29.md point 3 (issue #29) and the
 * rules table of docs/DUELS.md «Proposed rules»:
 *
 * - AC-3a: a level solved with 14 beats a failed attempt with 25 — the
 *   solver wins even with fewer points («25» is illustrative, never a
 *   level constant).
 * - AC-3b: two failures give no victory and offer a retry.
 * - AC-3c: two successes with 14 draw.
 * - AC-3d: explicit reasons for confirmed abandonment, unconfirmed
 *   abandonment (not adjudicated by silence) and interruption, with the
 *   documented precedence interruption > abandonment > score rules.
 * - AC-2b: the function takes no room-creation/host input and the
 *   result is symmetric under a player swap.
 */
class DuelResultTest {

    private fun solved(points: Long) = PlayerOutcome(solved = true, points = points, endReason = EndReason.VICTORY)

    private fun failed(points: Long) = PlayerOutcome(solved = false, points = points, endReason = EndReason.OUT_OF_BATCHES)

    // ----------------------------------------------------------------
    // AC-3a: the solver wins even with fewer points.
    // ----------------------------------------------------------------

    @Test
    fun `solved 14 beats failed 25`() {
        val result = resolveDuel(DuelReport(a = solved(14), b = failed(25)))
        assertEquals(DuelOutcome.VICTORY, result.outcome)
        assertEquals(DuelReason.SOLVER_WINS, result.reason)
        assertEquals(DuelPlayer.A, result.winner)
        assertTrue(result.offerRetry.not())

        // The same in the other seat.
        val swapped = resolveDuel(DuelReport(a = failed(25), b = solved(14)))
        assertEquals(DuelPlayer.B, swapped.winner)
        assertEquals(DuelReason.SOLVER_WINS, swapped.reason)
    }

    // ----------------------------------------------------------------
    // AC-3b: two failures give no victory and offer a retry.
    // ----------------------------------------------------------------

    @Test
    fun `two failures give no victory and offer retry`() {
        val result = resolveDuel(DuelReport(a = failed(25), b = failed(30)))
        assertEquals(DuelOutcome.NO_VICTORY, result.outcome)
        assertEquals(DuelReason.NO_SOLVER, result.reason)
        assertNull(result.winner)
        assertTrue(result.offerRetry)
    }

    // ----------------------------------------------------------------
    // AC-3c: two successes with the same score draw.
    // ----------------------------------------------------------------

    @Test
    fun `two successes with 14 draw`() {
        val result = resolveDuel(DuelReport(a = solved(14), b = solved(14)))
        assertEquals(DuelOutcome.DRAW, result.outcome)
        assertEquals(DuelReason.TIED_SCORE, result.reason)
        assertNull(result.winner)
        assertTrue(result.offerRetry)
    }

    @Test
    fun `higher score wins between solvers`() {
        val result = resolveDuel(DuelReport(a = solved(16), b = solved(14)))
        assertEquals(DuelOutcome.VICTORY, result.outcome)
        assertEquals(DuelReason.HIGHER_SCORE, result.reason)
        assertEquals(DuelPlayer.A, result.winner)
    }

    // ----------------------------------------------------------------
    // AC-3d: explicit reasons for the room events.
    // ----------------------------------------------------------------

    @Test
    fun `confirmed abandonment awards victory by abandonment`() {
        // Separate from the score: the abandoner leads on points.
        val result = resolveDuel(
            DuelReport(
                a = solved(40),
                b = solved(10),
                abandonment = Abandonment(by = DuelPlayer.B, confirmed = true),
            ),
        )
        assertEquals(DuelOutcome.VICTORY, result.outcome)
        assertEquals(DuelReason.ABANDONMENT_CONFIRMED, result.reason)
        assertEquals(DuelPlayer.A, result.winner)
        assertTrue(result.offerRetry.not())
    }

    @Test
    fun `unconfirmed abandonment is not adjudicated`() {
        // «Without adjudicating by silence»: no winner even though the
        // scores would award one.
        val result = resolveDuel(
            DuelReport(
                a = solved(40),
                b = failed(0),
                abandonment = Abandonment(by = DuelPlayer.B, confirmed = false),
            ),
        )
        assertEquals(DuelOutcome.NO_VICTORY, result.outcome)
        assertEquals(DuelReason.UNCONFIRMED_ABANDONMENT, result.reason)
        assertNull(result.winner)
        assertTrue(result.offerRetry)
    }

    @Test
    fun `interruption awards no victory and takes precedence`() {
        // Precedence over the score rules and over a confirmed
        // abandonment (docs/DUELS.md: «The connection drops and does
        // not recover | Game interrupted, no victory awarded»).
        val byScore = resolveDuel(DuelReport(a = failed(0), b = failed(0), interrupted = true))
        assertEquals(DuelOutcome.NO_VICTORY, byScore.outcome)
        assertEquals(DuelReason.INTERRUPTED, byScore.reason)
        assertNull(byScore.winner)
        assertTrue(byScore.offerRetry)

        val byAbandonment = resolveDuel(
            DuelReport(
                a = solved(14),
                b = failed(0),
                abandonment = Abandonment(by = DuelPlayer.B, confirmed = true),
                interrupted = true,
            ),
        )
        assertEquals(DuelReason.INTERRUPTED, byAbandonment.reason)
        assertNull(byAbandonment.winner)
    }

    // ----------------------------------------------------------------
    // AC-2b: symmetry under a player swap (host-swap invariant at the
    // pure-function level: no room-creation input exists).
    // ----------------------------------------------------------------

    @Test
    fun `result is symmetric under player swap`() {
        val reports = listOf(
            DuelReport(a = solved(16), b = solved(14)),
            DuelReport(a = solved(14), b = failed(25)),
            DuelReport(a = failed(25), b = solved(14)),
            DuelReport(a = solved(14), b = solved(14)),
            DuelReport(a = failed(3), b = failed(7)),
            DuelReport(
                a = solved(14),
                b = failed(0),
                abandonment = Abandonment(by = DuelPlayer.B, confirmed = true),
            ),
        )
        reports.forEach { report ->
            val direct = resolveDuel(report)
            // The mirror swaps the seats: the outcomes exchange seats
            // and the abandonment follows the player who abandons.
            val mirrored = resolveDuel(
                report.copy(
                    a = report.b,
                    b = report.a,
                    abandonment = report.abandonment?.let { it.copy(by = it.by.opponent()) },
                ),
            )
            assertEquals(direct.outcome, mirrored.outcome)
            assertEquals(direct.reason, mirrored.reason)
            assertEquals(direct.offerRetry, mirrored.offerRetry)
            val expectedWinner = direct.winner?.opponent()
            assertEquals(expectedWinner, mirrored.winner)
        }
    }

    // ----------------------------------------------------------------
    // Input contract: engine-consistent outcomes only.
    // ----------------------------------------------------------------

    @Test
    fun `inconsistent solved and endReason is rejected`() {
        // solved=true with a defeat end reason.
        rejection("solved with OUT_OF_BATCHES") {
            PlayerOutcome(solved = true, points = 14, endReason = EndReason.OUT_OF_BATCHES)
        }
        // solved=false with a victory end reason.
        rejection("unsolved with VICTORY") {
            PlayerOutcome(solved = false, points = 16, endReason = EndReason.VICTORY)
        }
        // Negative points.
        rejection("negative points") {
            PlayerOutcome(solved = false, points = -1, endReason = EndReason.BLOCKED)
        }
    }

    private fun rejection(what: String, block: () -> Any?) {
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            return
        }
        throw AssertionError("expected an IllegalArgumentException for: $what")
    }
}