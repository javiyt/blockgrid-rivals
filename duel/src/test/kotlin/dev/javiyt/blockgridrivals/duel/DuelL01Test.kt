package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T29.md points 2–3 through the real
 * engine (issue #29):
 *
 * - AC-2a: L01 with pair and square at G1 produces 14 versus 16; both
 *   close the goal of one line and win (docs/DUELS.md «Acceptance test
 *   with two phones», docs/RULES.md «Reference cases»).
 * - AC-2b: swapping who creates the room does not alter the winner —
 *   the square player (16) wins over the pair player (14) in both
 *   seat orientations, and two pairs at G1 draw 14–14 (docs/DUELS.md
 *   manual matrix rows «Basic duel», «Draw» and «Host swap»).
 * - AC-3e: the points fed to [resolveDuel] come from the T07 scoring
 *   of the engine ([GameState.points]); the duel never recomputes them.
 *
 * The sessions start from the duel challenge ([ChallengeSpec]) built
 * on the real campaign content, so the whole chain — content, canonical
 * fingerprint, initial state, engine play and victory rules — is
 * exercised end to end.
 */
class DuelL01Test {

    private val campaign = realCampaign()
    private val l01 = realLevel(campaign, "L01")

    /** Plays [slot] at the G1 anchor (0, 6) of a fresh duel session. */
    private fun playAtG1(slot: Int): GameState {
        val spec = ChallengeSpec.of(campaign, l01, "round-l01-acceptance")
        val state = spec.initialState()
        val result = play(
            state,
            PlayAction(
                sessionId = state.deal.seed,
                turn = state.turn,
                slot = slot,
                anchor = Anchor(0, 6),
            ),
        )
        assertTrue("expected the engine to accept the move, got $result", result is PlayResult.Accepted)
        return (result as PlayResult.Accepted).state
    }

    /** The engine-derived outcome of a finished session (AC-3e). */
    private fun outcomeOf(state: GameState) = PlayerOutcome(
        solved = state.endReason == EndReason.VICTORY,
        points = state.points,
        endReason = state.endReason,
    )

    // ----------------------------------------------------------------
    // AC-2a: 14 versus 16 at G1.
    // ----------------------------------------------------------------

    @Test
    fun `pairH at G1 wins with 14 points`() {
        val state = playAtG1(slot = 0) // slot 0 is the horizontal pair (piece 1).
        assertEquals(14L, state.points)
        assertEquals(GamePhase.WON, state.phase)
        assertEquals(EndReason.VICTORY, state.endReason)
        assertEquals(1, state.campaign!!.lines)
    }

    @Test
    fun `square at G1 wins with 16 points`() {
        val state = playAtG1(slot = 1) // slot 1 is the 2x2 square (piece 7).
        assertEquals(16L, state.points)
        assertEquals(GamePhase.WON, state.phase)
        assertEquals(EndReason.VICTORY, state.endReason)
        assertEquals(1, state.campaign!!.lines)
    }

    // ----------------------------------------------------------------
    // AC-2b: host-swap invariant and draw.
    // ----------------------------------------------------------------

    @Test
    fun `square player wins regardless of seat order`() {
        // Engine-derived outcomes (T07 points, exact end reason).
        val square = outcomeOf(playAtG1(slot = 1)) // 16 points, solved.
        val pair = outcomeOf(playAtG1(slot = 0)) // 14 points, solved.
        assertEquals(16L, square.points)
        assertEquals(14L, pair.points)

        // Seat A holds the square: A wins 16–14.
        val squareInA = resolveDuel(DuelReport(a = square, b = pair))
        assertEquals(DuelOutcome.VICTORY, squareInA.outcome)
        assertEquals(DuelReason.HIGHER_SCORE, squareInA.reason)
        assertEquals(DuelPlayer.A, squareInA.winner)

        // Swap the host: the same pieces in the opposite seats. The
        // square player wins again (docs/DUELS.md manual matrix).
        val squareInB = resolveDuel(DuelReport(a = pair, b = square))
        assertEquals(DuelOutcome.VICTORY, squareInB.outcome)
        assertEquals(DuelReason.HIGHER_SCORE, squareInB.reason)
        assertEquals(DuelPlayer.B, squareInB.winner)
    }

    @Test
    fun `both pairs at G1 draw 14-14`() {
        val first = outcomeOf(playAtG1(slot = 0))
        val second = outcomeOf(playAtG1(slot = 0))
        val result = resolveDuel(DuelReport(a = first, b = second))
        assertEquals(DuelOutcome.DRAW, result.outcome)
        assertEquals(DuelReason.TIED_SCORE, result.reason)
        assertNull(result.winner)
        assertTrue(result.offerRetry)
    }
}