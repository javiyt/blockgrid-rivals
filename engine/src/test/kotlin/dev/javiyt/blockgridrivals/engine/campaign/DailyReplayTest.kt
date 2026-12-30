package dev.javiyt.blockgridrivals.engine.campaign

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import dev.javiyt.blockgridrivals.engine.dailyLevelIndex
import dev.javiyt.blockgridrivals.engine.mirroredAnchor
import dev.javiyt.blockgridrivals.engine.newDailyGame
import dev.javiyt.blockgridrivals.engine.play
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * End-to-end verification of the local daily challenge (docs/tasks/T19.md):
 * the 24 verified solutions of content/solutions.json, transformed into
 * their mirrored anchors, win the mirrored daily session of the matching
 * day — exactly at the last action, never before (the T14 replay pattern,
 * mirrored).
 *
 * The transformation is the geometric contract of [MirrorTest] applied
 * to a trace: the action `[slot, row, column]` of step `k` consumes the
 * piece `trays[k / 3][slot]` (the engine loads the next batch only when
 * the tray empties, so three actions consume each batch in order), and
 * its anchor becomes `(row, 8 - column - width)` on the mirrored board,
 * where `width` is the box width of the piece in the catalog.
 *
 * content/ is read-only here: no production code, no content file and
 * no build script is modified (AGENTS.md). All data are fixed and
 * reproducible; no test is disabled.
 */
class DailyReplayTest {

    @Test
    fun `every real solution wins the mirrored daily variant at its last action`() {
        val campaign = realCampaign()
        val solutions = readSolutions()

        campaign.levels.forEachIndexed { index, level ->
            val trace = solutions.getValue(level.id)
            // The daily of that day picks this very level (the cycle is
            // the file order of the 24 levels).
            val date = LocalDate.ofEpochDay(index.toLong())
            val fresh = newDailyGame(campaign, campaign.version, date)
            assertEquals(
                "day $index did not pick ${level.id}",
                level.id,
                fresh.campaign?.levelId,
            )

            var state = fresh
            val last = trace.size - 1
            trace.forEachIndexed { stepIndex, step ->
                // The piece consumed at step k comes from batch k/3,
                // slot step.slot: the tray empties exactly every three
                // actions (consumeCampaign, docs/RULES.md step 4).
                val piece: PieceId = level.trays[stepIndex / TRAY_SIZE][step.slot]
                val width = ShapeCatalog.byId(piece).width
                val anchor = mirroredAnchor(Anchor(step.row, step.column), width)

                val result = play(
                    state,
                    PlayAction(
                        sessionId = state.deal.seed,
                        turn = state.turn,
                        slot = step.slot,
                        anchor = anchor,
                    ),
                )
                if (result is PlayResult.Rejected) {
                    fail(
                        "step $stepIndex of ${level.id} (slot ${step.slot}, " +
                            "mirrored anchor $anchor) rejected with ${result.reason}",
                    )
                }
                state = (result as PlayResult.Accepted).state
                if (stepIndex < last) {
                    assertEquals(
                        "step $stepIndex of ${level.id} ended the session early " +
                            "(${state.phase}/${state.endReason})",
                        GamePhase.PLAYING,
                        state.phase,
                    )
                }
            }

            // Victory exactly at the last action, like the campaign
            // replay (T14): the mirrored session wins and never before.
            assertEquals(GamePhase.WON, state.phase)
            assertEquals(EndReason.VICTORY, state.endReason)
            assertEquals(trace.size.toLong(), state.turn)
            assertEquals(date, state.challengeDate)
        }
    }

    @Test
    fun `the mirrored replay covers the whole cycle of days`() {
        // Regression of the day-to-level mapping across the full cycle:
        // 24 consecutive days play the 24 levels in file order, and the
        // day 24 after the first plays the first level again.
        val campaign = realCampaign()
        val solutions = readSolutions()
        val base = LocalDate.of(2025, 1, 1)

        (0 until 24).forEach { offset ->
            val date = base.plusDays(offset.toLong())
            val index = dailyLevelIndex(date.toEpochDay())
            val level = campaign.levels[index]
            val game = newDailyGame(campaign, campaign.version, date)
            assertEquals(level.id, game.campaign?.levelId)

            // The first action of the verified solution is accepted on
            // the mirrored board with the mirrored anchor. The first
            // action consumes batch 0.
            val step = solutions.getValue(level.id).first()
            val piece = level.trays[0][step.slot]
            val result = play(
                game,
                PlayAction(
                    sessionId = game.deal.seed,
                    turn = 0L,
                    slot = step.slot,
                    anchor = mirroredAnchor(Anchor(step.row, step.column), ShapeCatalog.byId(piece).width),
                ),
            )
            assertTrue(
                "first action of ${level.id} rejected on day $offset",
                result is PlayResult.Accepted,
            )
        }

        // The cycle repeats after 24 days: the same level, board and
        // batches; the identity and the challenge date carry the day.
        val first = newDailyGame(campaign, campaign.version, base)
        val repeated = newDailyGame(campaign, campaign.version, base.plusDays(24))
        assertEquals(first.campaign!!.levelId, repeated.campaign!!.levelId)
        assertEquals(first.board, repeated.board)
        assertEquals(first.campaign!!.trays, repeated.campaign!!.trays)
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    /** Parses the real content/campaign.json (pattern of RealCampaignTest). */
    private fun realCampaign(): Campaign =
        parseCampaign(contentFileText("content/campaign.json"))
            .let { result ->
                assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
                (result as CampaignLoadResult.Success).campaign
            }
}