package dev.javiyt.blockgridrivals.engine.campaign

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayRejection
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaignSessionId
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T14.md (issue #14): replay the 24
 * solutions of content/solutions.json over the real campaign engine of
 * T13 in the JVM suite, so CI detects any change that leaves a level
 * without its verified solution.
 *
 * - AC-1: the initial set has 24 victories and 195 actions, verified
 *   here by parsing the document (keys L01–L24 of the real campaign,
 *   195 triples) and by replaying every trace: each level wins exactly
 *   at its last action, never before, never without.
 * - AC-2: corrupting an in-memory copy of the L01 route produces a
 *   localized failure (level, action, previous board) without touching
 *   the originals; regressions for an outside anchor and an already
 *   spent slot in campaign mode; and the harness classifier over
 *   rejection, premature victory, defeat and end without victory.
 * - AC-3: the real L01 content accepts the valid alternative pairH at
 *   G1 even though solutions.json only records the square route.
 *
 * The engine is pure and content is read-only here: no production code,
 * no content file and no build script is modified (the JVM suite is
 * already part of scripts/check.sh and of the Android CI workflow).
 * All data are fixed and reproducible (norm of AGENTS.md); no test is
 * disabled.
 */
class SolutionReplayTest {

    // ----------------------------------------------------------------
    // AC-1: 24 victories and 195 actions, verified by both readers.
    // ----------------------------------------------------------------

    @Test
    fun `all 24 solutions parse to 24 victories and 195 actions`() {
        val campaign = realCampaign()
        val solutions = readSolutions()

        // The keys are exactly the level IDs of the real campaign, in
        // the same order (the document maps one trace per level).
        assertEquals(campaign.levels.map { it.id }, solutions.keys.toList())
        assertEquals(24, solutions.size)

        // The initial set: 195 actions in total, echoed by the Python
        // validator (content/validate_levels.py prints «24 levels
        // solved, 195 placements verified»).
        val total = solutions.values.sumOf { it.size }
        assertEquals(195, total)

        // Every trace is non-empty (docs/tasks/T12.md: a level without
        // a trace carries no verified solution).
        solutions.forEach { (levelId, trace) ->
            assertTrue("trace of $levelId is empty", trace.isNotEmpty())
        }
    }

    @Test
    fun `every real solution wins exactly at its last action`() {
        val campaign = realCampaign()
        val solutions = readSolutions()

        campaign.levels.forEach { level ->
            val trace = solutions.getValue(level.id)
            val result = replayCampaign(level, campaign.version, trace)
            val failure = result.failure
            if (failure != null) {
                fail("replay of ${level.id} failed: ${describeFailure(level.id, failure, result.state)}")
            }
            // Victory exactly at the last action: the session ended in
            // WON/VICTORY after applying the whole trace, and the turn
            // counter equals the number of actions.
            assertEquals(GamePhase.WON, result.state.phase)
            assertEquals(EndReason.VICTORY, result.state.endReason)
            assertEquals(trace.size.toLong(), result.state.turn)
        }
    }

    // ----------------------------------------------------------------
    // AC-2: corrupted copy, localized failure, originals intact.
    // ----------------------------------------------------------------

    @Test
    fun `corrupting a copy of the L01 route fails localized and leaves the originals intact`() {
        val campaign = realCampaign()
        val solutions = readSolutions()
        val level = campaign.levels.first { it.id == "L01" }
        val original = solutions.getValue("L01")

        // Snapshot both originals before corrupting anything.
        val campaignBefore = contentFileText("content/campaign.json")
        val solutionsBefore = contentFileText("content/solutions.json")

        // Corrupt an in-memory copy of the L01 route: the recorded
        // action [1, 0, 6] (the square at G1) becomes [1, 0, 7], so the
        // 2x2 square leaves the board through column 7. The originals
        // on disk are never written.
        val corruptTrace = listOf(ReplayStep(original.first().slot, original.first().row, 7))
        val result = replayCampaign(level, campaign.version, corruptTrace)
        val failure = result.failure
        assertTrue("expected a localized failure, got $result", failure != null)
        assertTrue(
            "expected an OUT_OF_BOUNDS rejection, got $failure",
            failure is ReplayFailure.Rejected && failure.reason == PlayRejection.OUT_OF_BOUNDS,
        )

        // The failure message localizes level, action and previous board.
        val message = describeFailure("L01", failure!!, result.state)
        assertTrue("message lacks the level: $message", message.contains("L01"))
        assertTrue("message lacks the action index: $message", message.contains("action 0"))
        assertTrue("message lacks the slot: $message", message.contains("slot 1"))
        assertTrue("message lacks the row: $message", message.contains("row 0"))
        assertTrue("message lacks the column: $message", message.contains("column 7"))
        assertTrue("message lacks the board: $message", message.contains("board before the action"))
        // The previous board of the fresh L01 session, rendered.
        assertTrue("message lacks the rendered rows: $message", message.contains("XXXXXX.."))

        // The originals are untouched, byte for byte.
        assertEquals(campaignBefore, contentFileText("content/campaign.json"))
        assertEquals(solutionsBefore, contentFileText("content/solutions.json"))
    }

    @Test
    fun `campaign rejects an anchor outside the board`() {
        // Regression of the corrupted route at the contract level: in
        // campaign mode an anchor whose cells leave the board is
        // rejected with OUT_OF_BOUNDS and the state stays intact
        // (docs/RULES.md step 1: a rejection never modifies the input).
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val game = newCampaignGame(level, campaign.version)

        // The square (slot 1) at (7, 7) covers (7, 8): outside the board.
        val rejected = play(
            game,
            PlayAction(
                sessionId = campaignSessionId(campaign.version, "L01"),
                turn = 0L,
                slot = 1,
                anchor = Anchor(7, 7),
            ),
        )
        assertTrue("expected a rejection, got $rejected", rejected is PlayResult.Rejected)
        assertEquals(PlayRejection.OUT_OF_BOUNDS, (rejected as PlayResult.Rejected).reason)
        assertEquals(game, rejected.state)
    }

    @Test
    fun `campaign rejects an already spent slot`() {
        // Regression: once a slot of the finite batch is spent it
        // cannot be replayed, even while the session is playing
        // (docs/RULES.md step 1: INVALID_SLOT).
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val game = newCampaignGame(level, campaign.version)

        // Slot 2 (piece 5, `X./XX`) at (3, 3): cells (3, 3), (4, 3) and
        // (4, 4) are free and no line completes, so the move is accepted
        // without victory (goalLines = 1 stays open).
        val first = play(
            game,
            PlayAction(
                sessionId = campaignSessionId(campaign.version, "L01"),
                turn = 0L,
                slot = 2,
                anchor = Anchor(3, 3),
            ),
        )
        assertTrue("expected acceptance, got $first", first is PlayResult.Accepted)
        val afterFirst = (first as PlayResult.Accepted).state
        assertEquals(GamePhase.PLAYING, afterFirst.phase)
        assertEquals(1L, afterFirst.turn)

        // The spent slot is rejected and the state is untouched.
        val rejected = play(
            afterFirst,
            PlayAction(
                sessionId = campaignSessionId(campaign.version, "L01"),
                turn = afterFirst.turn,
                slot = 2,
                anchor = Anchor(5, 5),
            ),
        )
        assertTrue("expected a rejection, got $rejected", rejected is PlayResult.Rejected)
        assertEquals(PlayRejection.INVALID_SLOT, (rejected as PlayResult.Rejected).reason)
        assertEquals(afterFirst, rejected.state)
    }

    @Test
    fun `harness classifies rejection, premature victory, defeat and end without victory`() {
        val campaign = realCampaign()
        val solutions = readSolutions()
        val l02 = campaign.levels.first { it.id == "L02" }
        val l02Trace = solutions.getValue("L02") // 4 actions, wins at the last.

        // REJECTED: corrupt the first action to [0, 0, 0] — the 4-cell
        // line at row 0 overlaps the existing blocks at (0, 2) and (0, 4).
        val rejected = replayCampaign(l02, campaign.version, listOf(ReplayStep(0, 0, 0)) + l02Trace.drop(1))
        assertTrue(
            "expected an OVERLAP rejection, got ${rejected.failure}",
            rejected.failure is ReplayFailure.Rejected &&
                rejected.failure.reason == PlayRejection.OVERLAP,
        )
        val rejectedMessage = describeFailure("L02", rejected.failure!!, rejected.state)
        assertTrue("message lacks the level: $rejectedMessage", rejectedMessage.contains("L02"))
        assertTrue("message lacks the board: $rejectedMessage", rejectedMessage.contains("board before the action"))

        // NO_VICTORY: the truncated copy of the L02 route (2 of 4
        // actions) ends with the session still playing.
        val truncated = replayCampaign(l02, campaign.version, l02Trace.take(2))
        assertTrue(
            "expected end without victory, got ${truncated.failure}",
            truncated.failure is ReplayFailure.NoVictory,
        )

        // EARLY_VICTORY: repeating the winning action after the session
        // is WON. The harness stops at the first non-playing phase, so a
        // win before the end of the trace is a premature victory even
        // when the corrupted trace carries more actions; the engine
        // contract behind the classification (a finished game accepts no
        // inputs) is asserted directly with play().
        val afterWin = replayCampaign(l02, campaign.version, l02Trace + l02Trace.last())
        assertTrue(
            "expected a premature victory, got ${afterWin.failure}",
            afterWin.failure is ReplayFailure.EarlyVictory,
        )
        val wonState = replayCampaign(l02, campaign.version, l02Trace).state
        assertEquals(GamePhase.WON, wonState.phase)
        val repeated = play(
            wonState,
            PlayAction(
                sessionId = wonState.deal.seed,
                turn = wonState.turn,
                slot = l02Trace.last().slot,
                anchor = Anchor(l02Trace.last().row, l02Trace.last().column),
            ),
        )
        assertTrue("expected a rejection, got $repeated", repeated is PlayResult.Rejected)
        assertEquals(
            PlayRejection.NOT_PLAYING,
            (repeated as PlayResult.Rejected).reason,
        )

        // EARLY_VICTORY: a hand-built single-batch level whose first
        // action already wins (goalLines = 1 closed by pairH at G1) but
        // the trace has two more actions: the victory is premature
        // relative to the recorded trace.
        val premature = replayCampaign(
            handBuiltLevel(
                board = listOf(
                    "XXXXXX..",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                ),
                trays = listOf(listOf(PieceId.of(1), PieceId.of(0), PieceId.of(0))),
                goalLines = 1,
                goalGems = 0,
            ),
            1,
            listOf(
                ReplayStep(0, 0, 6),
                ReplayStep(1, 2, 0),
                ReplayStep(2, 4, 0),
            ),
        )
        assertTrue(
            "expected a premature victory, got ${premature.failure}",
            premature.failure is ReplayFailure.EarlyVictory,
        )
        assertEquals(0, (premature.failure as ReplayFailure.EarlyVictory).stepIndex)

        // DEFEAT: a hand-built single-batch level of three dots with
        // goalLines = 2 — the trace exhausts the finite batches without
        // ever meeting the goal (OUT_OF_BATCHES), the defeat branch of
        // the classifier (docs/RULES.md step 4).
        val defeat = replayCampaign(
            handBuiltLevel(
                board = listOf(
                    "XXXXXX..",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                ),
                trays = listOf(listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0))),
                goalLines = 2,
                goalGems = 0,
            ),
            1,
            listOf(
                ReplayStep(0, 0, 6),
                ReplayStep(1, 1, 0),
                ReplayStep(2, 3, 0),
            ),
        )
        assertTrue(
            "expected an OUT_OF_BATCHES defeat, got ${defeat.failure}",
            defeat.failure is ReplayFailure.Defeat &&
                defeat.failure.endReason == EndReason.OUT_OF_BATCHES,
        )
    }

    // ----------------------------------------------------------------
    // AC-3: a valid alternative move in L01 wins off the recorded route.
    // ----------------------------------------------------------------

    @Test
    fun `real L01 content accepts the valid alternative pairH at G1`() {
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }

        // The recorded route of L01 is the square at G1 ([1, 0, 6]);
        // the alternative below is NOT in solutions.json, yet the real
        // content accepts it: pairH (slot 0) at (0, 6) completes row 0
        // and wins the goal of one line (+14 points, docs/RULES.md
        // «Reference cases»).
        assertEquals(listOf(ReplayStep(1, 0, 6)), readSolutions().getValue("L01"))

        val game = newCampaignGame(level, campaign.version)
        val accepted = play(
            game,
            PlayAction(
                sessionId = campaignSessionId(campaign.version, "L01"),
                turn = 0L,
                slot = 0,
                anchor = Anchor(0, 6),
            ),
        )
        assertTrue("expected acceptance, got $accepted", accepted is PlayResult.Accepted)
        val result = accepted as PlayResult.Accepted
        assertEquals(14L, result.delta.pointsEarned)
        assertEquals(GamePhase.WON, result.state.phase)
        assertEquals(EndReason.VICTORY, result.state.endReason)
        assertEquals(1, result.state.campaign!!.lines)
    }

    // ----------------------------------------------------------------
    // Harness (docs/tasks/T14.md, point 2) and helpers.
    // ----------------------------------------------------------------

    /** Replays [trace] over a fresh session of [level]; null failure means success. */
    private fun replayCampaign(
        level: CampaignLevel,
        contentVersion: Int,
        trace: List<ReplayStep>,
    ): ReplayResult {
        var state = newCampaignGame(level, contentVersion)
        val last = trace.size - 1
        trace.forEachIndexed { index, step ->
            val result = play(
                state,
                PlayAction(
                    sessionId = state.deal.seed,
                    turn = state.turn,
                    slot = step.slot,
                    anchor = Anchor(step.row, step.column),
                ),
            )
            when (result) {
                is PlayResult.Rejected -> {
                    return ReplayResult(
                        state = result.state,
                        failure = ReplayFailure.Rejected(result.reason, index, step),
                    )
                }

                is PlayResult.Accepted -> state = result.state
            }
            if (state.phase != GamePhase.PLAYING) {
                val failure = when (state.phase) {
                    GamePhase.WON -> if (index == last) null else ReplayFailure.EarlyVictory(index)
                    GamePhase.LOST -> ReplayFailure.Defeat(state.endReason, index)
                    GamePhase.PLAYING -> null
                }
                if (failure != null) return ReplayResult(state, failure)
            }
        }
        val failure = when {
            state.phase == GamePhase.WON && state.endReason == EndReason.VICTORY -> null
            state.phase == GamePhase.LOST -> ReplayFailure.Defeat(state.endReason, last)
            else -> ReplayFailure.NoVictory(trace.size)
        }
        return ReplayResult(state, failure)
    }

    /**
     * Localized description of a replay failure (docs/tasks/T14.md,
     * point 2: «Report level, action and previous board»): the level ID,
     * the failing action (index, slot, row, column), the classification
     * and the board rendered before the action (`X` block, `*` gem).
     */
    fun describeFailure(levelId: String, failure: ReplayFailure, state: GameState): String = buildString {
        append("level ").append(levelId).append(" failed: ")
        when (failure) {
            is ReplayFailure.Rejected -> {
                append("action ${failure.stepIndex} (slot ${failure.step.slot}, ")
                    .append("row ${failure.step.row}, column ${failure.step.column}) ")
                    .append("rejected with ").append(failure.reason)
            }

            is ReplayFailure.EarlyVictory -> {
                append("the session won at action ${failure.stepIndex}, before the end of the trace")
            }

            is ReplayFailure.Defeat -> {
                append("the session ended at action ${failure.stepIndex} with defeat ")
                    .append(failure.endReason)
            }

            is ReplayFailure.NoVictory -> {
                append("the trace of ${failure.appliedSteps} actions ended without victory")
            }
        }
        append("\nboard before the action:\n")
        append(renderBoard(state))
    }

    /** Renders [state]'s board as 8 rows: `X` block, `*` gem, `.` free. */
    private fun renderBoard(state: GameState): String {
        val gems = state.campaign?.remainingGems ?: emptySet()
        return (0 until Board.SIZE).joinToString("\n") { row ->
            (0 until Board.SIZE).joinToString("") { column ->
                val cell = Cell(row, column)
                when {
                    cell in gems -> "*"
                    cell in state.board.occupied -> "X"
                    else -> "."
                }
            }
        }
    }

    /** Outcome of a replay: the last state reached and the failure, if any. */
    data class ReplayResult(val state: GameState, val failure: ReplayFailure?)

    /**
     * Classification of a failed replay (docs/tasks/T14.md, point 2:
     * «Fail on rejection, premature victory, defeat or end without
     * victory»).
     */
    sealed class ReplayFailure {

        /** The engine rejected an action of the trace. */
        data class Rejected(val reason: PlayRejection, val stepIndex: Int, val step: ReplayStep) : ReplayFailure()

        /** The session won before the last action of the trace. */
        data class EarlyVictory(val stepIndex: Int) : ReplayFailure()

        /** The session ended in defeat ([EndReason.OUT_OF_BATCHES] or [EndReason.BLOCKED]). */
        data class Defeat(val endReason: EndReason, val stepIndex: Int) : ReplayFailure()

        /** The whole trace was applied and the session never won. */
        data class NoVictory(val appliedSteps: Int) : ReplayFailure()
    }

    /** Parses the real content/campaign.json (pattern of RealCampaignTest). */
    private fun realCampaign(): Campaign =
        parseCampaign(contentFileText("content/campaign.json"))
            .let { result ->
                assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
                (result as CampaignLoadResult.Success).campaign
            }

    /** Builds a hand-crafted level for the classifier fixtures (id T14). */
    private fun handBuiltLevel(
        board: List<String>,
        trays: List<List<PieceId>>,
        goalLines: Int,
        goalGems: Int,
    ): CampaignLevel = CampaignLevel(
        id = "T14",
        chapter = 1,
        board = board,
        trays = trays,
        goalLines = goalLines,
        goalGems = goalGems,
    )
}