package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.EndReason

/**
 * Pure victory rules of a local duel (docs/tasks/T29.md point 3,
 * docs/DUELS.md «Proposed rules»): a total function over the two
 * player outcomes with explicit reasons, including draw, lack of
 * winner, confirmed abandonment and interruption.
 *
 * The points are calculated with T07 (docs/RULES.md): the duel never
 * recomputes them, it consumes the `points` the engine already derived
 * from each session. The function takes no room-creation/host input:
 * swapping who creates the room never alters which player wins.
 *
 * Precedence (documented in docs/DUELS.md): interruption > confirmed
 * abandonment > score rules. An unconfirmed abandonment is never
 * adjudicated by silence: no winner is awarded (docs/DUELS.md
 * «Protocol v1»: «without adjudicating by silence»).
 */

/** The two seats of a duel room; identities are bound to the channel (T31+). */
enum class DuelPlayer {
    A,
    B;

    /** The other seat. */
    fun opponent(): DuelPlayer = when (this) {
        A -> B
        B -> A
    }
}

/**
 * Verified outcome of one player's board. [solved] must agree with the
 * engine end reason ([EndReason.VICTORY] is the only victory): the duel
 * consumes engine-consistent input and never trusts sent points alone
 * (docs/DUELS.md: «without trusting sent points»).
 */
data class PlayerOutcome(val solved: Boolean, val points: Long, val endReason: EndReason) {
    init {
        require(points >= 0) { "points must not be negative, got $points" }
        require(solved == (endReason == EndReason.VICTORY)) {
            "solved=$solved is inconsistent with endReason=$endReason " +
                "(only EndReason.VICTORY means solved)"
        }
    }
}

/**
 * Express surrender of one player (docs/DUELS.md: «One person forfeits
 * during the game and the other confirms receipt»). An unconfirmed
 * abandonment is not adjudicated.
 */
data class Abandonment(val by: DuelPlayer, val confirmed: Boolean)

/**
 * Inputs of [resolveDuel]: the two verified outcomes plus the room
 * events. No host/creator role appears here by design.
 */
data class DuelReport(
    val a: PlayerOutcome,
    val b: PlayerOutcome,
    val abandonment: Abandonment? = null,
    val interrupted: Boolean = false,
)

/** High-level result of the duel. */
enum class DuelOutcome {
    /** A winner is awarded. */
    VICTORY,

    /** Both players solved with the same score. */
    DRAW,

    /** No winner: neither solved, unconfirmed abandonment or interruption. */
    NO_VICTORY,
}

/** Explicit reason of the result (docs/tasks/T29.md point 3). */
enum class DuelReason {
    /** Only one player solved the challenge; the solver wins even with fewer points. */
    SOLVER_WINS,

    /** Both solved; the higher score wins. */
    HIGHER_SCORE,

    /** Both solved with the same score. */
    TIED_SCORE,

    /** Neither solved: no winner, offer a retry. */
    NO_SOLVER,

    /** Confirmed abandonment: victory by abandonment, separate from the score. */
    ABANDONMENT_CONFIRMED,

    /** Unconfirmed abandonment: not adjudicated, no winner. */
    UNCONFIRMED_ABANDONMENT,

    /** The connection dropped and did not recover: no victory awarded. */
    INTERRUPTED,
}

/**
 * Resolved duel. [offerRetry] is `true` exactly when no winner is
 * awarded (docs/DUELS.md: «No winner. Offer a retry»; a rematch can be
 * requested after any result).
 */
data class DuelResult(
    val outcome: DuelOutcome,
    val reason: DuelReason,
    val winner: DuelPlayer?,
    val offerRetry: Boolean,
)

/**
 * Resolves [report] into a [DuelResult]. Pure and total: interruption
 * wins over every other rule, then a confirmed abandonment, then the
 * score rules of docs/DUELS.md «Proposed rules».
 */
fun resolveDuel(report: DuelReport): DuelResult {
    if (report.interrupted) {
        return DuelResult(DuelOutcome.NO_VICTORY, DuelReason.INTERRUPTED, winner = null, offerRetry = true)
    }
    val abandonment = report.abandonment
    if (abandonment != null) {
        return if (abandonment.confirmed) {
            // Victory by abandonment, separate from the score result.
            DuelResult(
                outcome = DuelOutcome.VICTORY,
                reason = DuelReason.ABANDONMENT_CONFIRMED,
                winner = abandonment.by.opponent(),
                offerRetry = false,
            )
        } else {
            // Without adjudicating by silence: no winner.
            DuelResult(
                outcome = DuelOutcome.NO_VICTORY,
                reason = DuelReason.UNCONFIRMED_ABANDONMENT,
                winner = null,
                offerRetry = true,
            )
        }
    }
    return when {
        report.a.solved && !report.b.solved ->
            DuelResult(DuelOutcome.VICTORY, DuelReason.SOLVER_WINS, winner = DuelPlayer.A, offerRetry = false)

        report.b.solved && !report.a.solved ->
            DuelResult(DuelOutcome.VICTORY, DuelReason.SOLVER_WINS, winner = DuelPlayer.B, offerRetry = false)

        report.a.solved && report.b.solved -> when {
            report.a.points == report.b.points ->
                DuelResult(DuelOutcome.DRAW, DuelReason.TIED_SCORE, winner = null, offerRetry = true)

            report.a.points > report.b.points ->
                DuelResult(DuelOutcome.VICTORY, DuelReason.HIGHER_SCORE, winner = DuelPlayer.A, offerRetry = false)

            else ->
                DuelResult(DuelOutcome.VICTORY, DuelReason.HIGHER_SCORE, winner = DuelPlayer.B, offerRetry = false)
        }

        else ->
            DuelResult(DuelOutcome.NO_VICTORY, DuelReason.NO_SOLVER, winner = null, offerRetry = true)
    }
}