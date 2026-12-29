package dev.javiyt.blockgridrivals.engine

import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T13.md (issue #13): Adventure
 * sessions reuse the Free machinery with finite batches, cumulative line
 * and gem goals and an exact end reason (docs/RULES.md step 4).
 *
 * - AC-1: L01 wins with piece A (`pairH`, slot 0) at G1 adding 14 or
 *   with piece B (`square`, slot 1) at G1 adding 16; both routes win the
 *   goal of one line. The fixed constants mirror content/campaign.json
 *   (row 0 `XXXXXX..`, `trays[0] = [1, 7, 5]`, `goalLines: 1`,
 *   `goalGems: 0`) and content/solutions.json (`"L01": [[1, 0, 6]]`);
 *   the real content is also replayed at the end of the class.
 * - AC-2: a gem in a cross counts once (collection by intersection with
 *   the cleared union) and a double goal requires both thresholds at the
 *   same time; a zero threshold is satisfied from the start.
 * - AC-3: retrying restores board and batches; on the last move victory
 *   prevails over an empty tray; blockage defeats even with future
 *   batches and exhausting the batches is defeat.
 * - Free regression: the existing suites are untouched and a Free
 *   session keeps `campaign = null` with a coherent `endReason`.
 *
 * All data are fixed reproducible constants (norm of AGENTS.md); the
 * scoring reuses the documented formula of docs/RULES.md step 3. No test
 * is disabled.
 */
class CampaignGameTest {

    // ----------------------------------------------------------------
    // AC-1: L01 wins with A at G1 by 14 or with B by 16.
    // ----------------------------------------------------------------

    @Test
    fun `L01 wins with pairH at G1 adding 14`() {
        // Piece A (slot 0, pairH) at G1 = anchor (0, 6): covers (0,6)
        // and (0,7), completes row 0. n = 2, L = 1, streak 0 -> 1:
        // 2 + 12 * 1^2 + 4 * 0 = 14 (docs/RULES.md «Reference cases»).
        val game = newCampaignGame(l01Level(), 1)
        assertEquals(GameMode.CAMPAIGN, game.mode)
        assertEquals(GamePhase.PLAYING, game.phase)
        assertEquals(EndReason.NONE, game.endReason)
        assertEquals(campaignSessionId(1, "L01"), game.deal.seed)
        assertEquals(
            listOf(PieceId.of(1), PieceId.of(7), PieceId.of(5)),
            game.deal.tray.pieces,
        )
        assertEquals(0, game.campaign!!.batchIndex)
        assertEquals(emptySet<Cell>(), game.campaign!!.remainingGems)

        val accepted = accepted(game, slot = 0, anchor = Anchor(0, 6))
        assertEquals(14L, accepted.delta.pointsEarned)
        assertEquals(1, accepted.delta.newStreak)
        assertEquals(listOf(0), accepted.delta.clearedRows)
        assertEquals(emptyList<Int>(), accepted.delta.clearedColumns)
        assertEquals(1, accepted.delta.completedLines)
        assertEquals(0, accepted.delta.collectedGems)
        assertEquals(EndReason.VICTORY, accepted.delta.endReason)
        assertTrue(!accepted.delta.defeated)

        assertEquals(GamePhase.WON, accepted.state.phase)
        assertEquals(EndReason.VICTORY, accepted.state.endReason)
        assertEquals(14L, accepted.state.points)
        assertEquals(1L, accepted.state.turn)
        // The goal of one line is met; the gem goal is zero (satisfied
        // from the start) and L01 has no gem on the board.
        assertEquals(1, accepted.state.campaign!!.lines)
        assertEquals(0, accepted.state.campaign!!.gems)
        assertEquals(emptySet<Cell>(), accepted.state.campaign!!.remainingGems)
        // Row 0 cleared completely: nothing survives.
        assertEquals(Board.empty(), accepted.state.board)
    }

    @Test
    fun `L01 wins with square at G1 adding 16`() {
        // Piece B (slot 1, square) at G1: covers (0,6), (0,7), (1,6)
        // and (1,7); only row 0 completes (columns 6 and 7 stay open).
        // n = 4, L = 1, streak 0 -> 1: 4 + 12 * 1^2 + 0 = 16, the route
        // of content/solutions.json ("L01": [[1, 0, 6]]).
        val game = newCampaignGame(l01Level(), 1)
        val accepted = accepted(game, slot = 1, anchor = Anchor(0, 6))

        assertEquals(16L, accepted.delta.pointsEarned)
        assertEquals(
            setOf(Cell(0, 6), Cell(0, 7), Cell(1, 6), Cell(1, 7)),
            accepted.delta.placedCells,
        )
        assertEquals(1, accepted.delta.completedLines)
        assertEquals(GamePhase.WON, accepted.state.phase)
        assertEquals(EndReason.VICTORY, accepted.state.endReason)
        assertEquals(16L, accepted.state.points)
        assertEquals(1, accepted.state.campaign!!.lines)
        assertEquals(0, accepted.state.campaign!!.gems)
        // The square cells below row 0 survive the cleanup.
        assertEquals(
            Board.of(listOf(Cell(1, 6), Cell(1, 7))),
            accepted.state.board,
        )
    }

    // ----------------------------------------------------------------
    // AC-2: gems in a cross count once; double goals need both.
    // ----------------------------------------------------------------

    @Test
    fun `gem at the cross of a row and a column is collected once`() {
        // Row 0 and column 0 complete with one step at (0, 0): the union
        // is 15 cells (the intersection (0, 0) appears once) and the gem
        // at the cross is collected once, never twice (docs/RULES.md
        // step 2: «If a gem belongs to two lines it is collected once»).
        val rows = listOf(
            "*..XXXXX",
            "........",
            "X.......",
            "X.......",
            "X.......",
            "X.......",
            "X.......",
            "X.......",
        )
        // The gem fixture marks the intersection as marked occupancy.
        val (fixtureBoard, fixtureGems) = TestFixtures.boardAndGemsFromRows(rows)
        assertEquals(setOf(Cell(0, 0)), fixtureGems)
        assertEquals(
            Board.of(
                (0 until Board.SIZE).flatMap { row ->
                    (0 until Board.SIZE).filter { column -> rows[row][column] != '.' }
                        .map { column -> Cell(row, column) }
                },
            ),
            fixtureBoard,
        )
        val level = level(
            board = rows,
            trays = listOf(listOf(PieceId.of(9), PieceId.of(0), PieceId.of(0))),
            goalLines = 2,
            goalGems = 1,
        )
        val game = newCampaignGame(level, 1)
        assertEquals(setOf(Cell(0, 0)), game.campaign!!.remainingGems)

        // Step (.XX/XX.) at (0, 0): cells (0,1), (0,2), (1,0), (1,1).
        // n = 4, L = 2, streak 0 -> 1: 4 + 12 * 2^2 + 0 = 52.
        val accepted = accepted(game, slot = 0, anchor = Anchor(0, 0))
        assertEquals(52L, accepted.delta.pointsEarned)
        assertEquals(listOf(0), accepted.delta.clearedRows)
        assertEquals(listOf(0), accepted.delta.clearedColumns)
        assertEquals(15, accepted.delta.clearedCells.size)
        assertEquals(2, accepted.delta.completedLines)
        assertEquals(1, accepted.delta.collectedGems)
        assertTrue(Cell(0, 0) in accepted.delta.clearedCells)

        // Both goals met at once: victory with one collection, not two.
        assertEquals(GamePhase.WON, accepted.state.phase)
        assertEquals(EndReason.VICTORY, accepted.state.endReason)
        assertEquals(2, accepted.state.campaign!!.lines)
        assertEquals(1, accepted.state.campaign!!.gems)
        assertEquals(emptySet<Cell>(), accepted.state.campaign!!.remainingGems)
    }

    @Test
    fun `double goal requires both thresholds`() {
        // goalLines = 1 and goalGems = 1: closing the row alone leaves
        // the session playing (the gem goal is not met); collecting the
        // gem on the next move meets both thresholds and wins.
        // Column 0 holds seven cells with (1, 0) free; the row 0 cleanup
        // frees (0, 0), so the column completes only with the pairV of
        // move 2, which also collects the gem at (5, 0).
        val level = level(
            board = listOf(
                "X..XXXXX",
                "........",
                "X.......",
                "X.......",
                "X.......",
                "*.......",
                "X.......",
                "X.......",
            ),
            trays = listOf(
                listOf(PieceId.of(1), PieceId.of(2), PieceId.of(0)),
            ),
            goalLines = 1,
            goalGems = 1,
        )
        val game = newCampaignGame(level, 1)

        // Move 1: pairH at (0, 1) covers (0, 1) and (0, 2) and completes
        // row 0. One line, no gem: the gem at (5, 0) is in column 0 and
        // survives.
        val first = accepted(game, slot = 0, anchor = Anchor(0, 1))
        assertEquals(1, first.delta.completedLines)
        assertEquals(0, first.delta.collectedGems)
        assertEquals(GamePhase.PLAYING, first.state.phase)
        assertEquals(EndReason.NONE, first.state.endReason)
        assertEquals(1, first.state.campaign!!.lines)
        assertEquals(0, first.state.campaign!!.gems)
        assertEquals(setOf(Cell(5, 0)), first.state.campaign!!.remainingGems)
        // n = 2, L = 1, streak 0 -> 1: 2 + 12 = 14.
        assertEquals(14L, first.delta.pointsEarned)

        // Move 2: pairV at (0, 0) covers (0, 0) and (1, 0) and completes
        // column 0 (six occupied cells plus the pair): lines 2 >= 1 and
        // gems 1 >= 1 -> victory. The gem at (5, 0) is collected once.
        val second = accepted(first.state, slot = 1, anchor = Anchor(0, 0))
        assertEquals(1, second.delta.completedLines)
        assertEquals(1, second.delta.collectedGems)
        assertTrue(Cell(5, 0) in second.delta.clearedCells)
        assertEquals(GamePhase.WON, second.state.phase)
        assertEquals(EndReason.VICTORY, second.state.endReason)
        assertEquals(2, second.state.campaign!!.lines)
        assertEquals(1, second.state.campaign!!.gems)
        assertEquals(emptySet<Cell>(), second.state.campaign!!.remainingGems)
        // n = 2, L = 1, streak 1 -> 2: 2 + 12 + 4 * 1 = 18.
        assertEquals(18L, second.delta.pointsEarned)
    }

    @Test
    fun `zero goal threshold is satisfied from the start`() {
        // goalGems = 0 (L01 style): the gem goal is satisfied from the
        // start, so closing the line wins even with a gem left on the
        // board (docs/RULES.md «Included campaign»).
        val level = level(
            board = listOf(
                "XXXXXX..",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                ".......*",
            ),
            trays = listOf(listOf(PieceId.of(1), PieceId.of(0), PieceId.of(0))),
            goalLines = 1,
            goalGems = 0,
        )
        val game = newCampaignGame(level, 1)
        assertEquals(setOf(Cell(7, 7)), game.campaign!!.remainingGems)

        val accepted = accepted(game, slot = 0, anchor = Anchor(0, 6))
        assertEquals(GamePhase.WON, accepted.state.phase)
        assertEquals(EndReason.VICTORY, accepted.state.endReason)
        assertEquals(1, accepted.state.campaign!!.lines)
        assertEquals(0, accepted.state.campaign!!.gems)
        // The uncollected gem stays marked in the state.
        assertEquals(setOf(Cell(7, 7)), accepted.state.campaign!!.remainingGems)
    }

    // ----------------------------------------------------------------
    // AC-3: retry, last move and defeat reasons.
    // ----------------------------------------------------------------

    @Test
    fun `victory on the last move prevails over an empty tray`() {
        // Single-batch level: the winning move spends the third slot, so
        // the tray empties with no batches left. Victory takes priority
        // (docs/RULES.md step 4): the result is WON/VICTORY, never
        // LOST/OUT_OF_BATCHES.
        val level = level(
            board = listOf(
                "........",
                "........",
                "........",
                "*XXXXX..",
                "........",
                "........",
                "........",
                "........",
            ),
            trays = listOf(listOf(PieceId.of(1), PieceId.of(0), PieceId.of(0))),
            goalLines = 0,
            goalGems = 1,
        )
        val game = newCampaignGame(level, 1)

        // Moves 1 and 2 place dots without lines: the gem goal stays open.
        val first = accepted(game, slot = 1, anchor = Anchor(0, 0))
        assertEquals(GamePhase.PLAYING, first.state.phase)
        assertEquals(0, first.state.campaign!!.gems)
        val second = accepted(first.state, slot = 2, anchor = Anchor(5, 5))
        assertEquals(GamePhase.PLAYING, second.state.phase)

        // Move 3: pairH at (3, 6) completes row 3 and collects the gem;
        // the tray empties and the batches are exhausted, but victory
        // prevails. n = 2, L = 1, streak 0 -> 1: 2 + 12 = 14.
        val third = accepted(second.state, slot = 0, anchor = Anchor(3, 6))
        assertTrue(third.state.deal.tray.isEmpty)
        assertEquals(1, third.state.campaign!!.batchIndex)
        assertEquals(GamePhase.WON, third.state.phase)
        assertEquals(EndReason.VICTORY, third.state.endReason)
        assertTrue(!third.delta.defeated)
        assertEquals(1, third.state.campaign!!.gems)
        assertEquals(14L, third.delta.pointsEarned)
        assertEquals(16L, third.state.points)
    }

    @Test
    fun `blockage defeats even with future batches`() {
        // Reference checkerboard of docs/RULES.md: pairH, square and
        // pairV are blocked. The level has a future batch, but future
        // batches load only when the tray empties, so spending the dot
        // defeats with BLOCKED even with future batches.
        val level = level(
            board = checkerRows(),
            trays = listOf(
                listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
                listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7)),
            ),
            goalLines = 1,
            goalGems = 0,
        )
        assertEquals(2, level.trays.size)
        val game = newCampaignGame(level, 1)

        val accepted = accepted(game, slot = 0, anchor = Anchor(0, 1))
        assertEquals(GamePhase.LOST, accepted.state.phase)
        assertEquals(EndReason.BLOCKED, accepted.state.endReason)
        assertTrue(accepted.delta.defeated)
        assertEquals(0, accepted.state.campaign!!.lines)
        // The tray is not empty: the future batch was not loaded.
        assertEquals(
            Tray(listOf(null, PieceId.of(1), PieceId.of(7))),
            accepted.state.deal.tray,
        )
        assertEquals(0, accepted.state.campaign!!.batchIndex)
    }

    @Test
    fun `exhausting the batches without victory is defeat`() {
        // Single batch of three dots over the L01-style board with
        // goalLines = 2: the row completes (one line) but the goal needs
        // two; the third slot empties the tray with no batches left ->
        // LOST/OUT_OF_BATCHES.
        val level = level(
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
        )
        val game = newCampaignGame(level, 1)

        val first = accepted(game, slot = 0, anchor = Anchor(0, 6))
        assertEquals(GamePhase.PLAYING, first.state.phase)
        val second = accepted(first.state, slot = 1, anchor = Anchor(0, 7))
        // Row 0 completed: one line, below the goal of two.
        assertEquals(1, second.state.campaign!!.lines)
        assertEquals(GamePhase.PLAYING, second.state.phase)

        val third = accepted(second.state, slot = 2, anchor = Anchor(1, 0))
        assertTrue(third.state.deal.tray.isEmpty)
        assertEquals(1, third.state.campaign!!.batchIndex)
        assertEquals(GamePhase.LOST, third.state.phase)
        assertEquals(EndReason.OUT_OF_BATCHES, third.state.endReason)
        assertTrue(third.delta.defeated)
        assertEquals(1, third.state.campaign!!.lines)
    }

    @Test
    fun `retry restores board and batches`() {
        // docs/RULES.md step 5: «Restarting a level restores its batches
        // and board». Recreating the session from the same CampaignLevel
        // is deterministic and restores every counter; the defeated
        // session is not mistaken for the fresh one.
        val level = level(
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
        )
        val game = newCampaignGame(level, 1)
        val first = accepted(game, slot = 0, anchor = Anchor(0, 6))
        val second = accepted(first.state, slot = 1, anchor = Anchor(0, 7))
        val defeated = accepted(second.state, slot = 2, anchor = Anchor(1, 0)).state
        assertEquals(GamePhase.LOST, defeated.phase)

        // The retry equals a freshly created session: board, first tray,
        // batch index and counters restored, phase PLAYING.
        val retry = newCampaignGame(level, 1)
        assertEquals(retry, newCampaignGame(level, 1))
        assertNotEquals(defeated, retry)
        assertEquals(GamePhase.PLAYING, retry.phase)
        assertEquals(EndReason.NONE, retry.endReason)
        assertEquals(0L, retry.turn)
        assertEquals(0L, retry.points)
        assertEquals(0, retry.streak)
        assertEquals(TestFixtures.boardFromRows(level.board), retry.board)
        assertEquals(Tray(level.trays[0]), retry.deal.tray)
        assertEquals(0, retry.campaign!!.batchIndex)
        assertEquals(0, retry.campaign!!.lines)
        assertEquals(0, retry.campaign!!.gems)
        assertEquals(campaignSessionId(1, "T13"), retry.deal.seed)

        // The fresh session accepts input again.
        val resumed = accepted(retry, slot = 0, anchor = Anchor(0, 6))
        assertEquals(1L, resumed.state.turn)
    }

    @Test
    fun `finished campaign accepts no input`() {
        // docs/RULES.md step 5: «A finished game accepts no game
        // inputs» — NOT_PLAYING covers WON and LOST (T13 AC-3a).
        val won = accepted(newCampaignGame(l01Level(), 1), slot = 0, anchor = Anchor(0, 6)).state
        assertEquals(GamePhase.WON, won.phase)
        val wonAfter = play(won, PlayAction(sessionId = won.deal.seed, turn = 1L, slot = 1, anchor = Anchor(1, 1)))
        assertTrue(wonAfter is PlayResult.Rejected)
        assertEquals(PlayRejection.NOT_PLAYING, (wonAfter as PlayResult.Rejected).reason)
        assertEquals(won, wonAfter.state)

        val level = level(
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
        )
        val lost = exhaustedBatch(level)
        assertEquals(GamePhase.LOST, lost.phase)
        val lostAfter = play(lost, PlayAction(sessionId = lost.deal.seed, turn = 3L, slot = 0, anchor = Anchor(1, 1)))
        assertTrue(lostAfter is PlayResult.Rejected)
        assertEquals(PlayRejection.NOT_PLAYING, (lostAfter as PlayResult.Rejected).reason)
        assertEquals(lost, lostAfter.state)
    }

    // ----------------------------------------------------------------
    // Free regression and real content.
    // ----------------------------------------------------------------

    @Test
    fun `free sessions keep campaign fields empty`() {
        // The Free mode is untouched by T13: campaign stays null and the
        // end reason is coherent (NONE while playing, BLOCKED on defeat).
        val fresh = newGame(0L)
        assertEquals(GameMode.FREE, fresh.mode)
        assertNull(fresh.campaign)
        assertEquals(EndReason.NONE, fresh.endReason)

        val placed = accepted(fresh, slot = 0, anchor = Anchor(0, 0))
        assertEquals(GamePhase.PLAYING, placed.state.phase)
        assertEquals(EndReason.NONE, placed.state.endReason)
        assertNull(placed.state.campaign)
        // Free deltas keep the campaign fields coherent: the pairV
        // closes no line and there are no gems.
        assertEquals(0, placed.delta.completedLines)
        assertEquals(0, placed.delta.collectedGems)

        // Defeat over the reference checkerboard: BLOCKED, no campaign.
        val blocked = GameState(
            mode = GameMode.FREE,
            phase = GamePhase.PLAYING,
            board = TestFixtures.checkerboard(),
            deal = DealState(
                seed = 0L,
                state = 3519870697L,
                tray = Tray(listOf(PieceId.of(0), PieceId.of(1), PieceId.of(7))),
            ),
            turn = 0L,
            points = 0L,
            streak = 0,
        )
        val defeated = accepted(blocked, slot = 0, anchor = Anchor(0, 1))
        assertEquals(GamePhase.LOST, defeated.state.phase)
        assertEquals(EndReason.BLOCKED, defeated.state.endReason)
        assertEquals(EndReason.BLOCKED, defeated.delta.endReason)
        assertTrue(defeated.delta.defeated)
        assertNull(defeated.state.campaign)
    }

    @Test
    fun `real L01 content and solution win in one move`() {
        // Reinforcement of AC-1 with the real content (pattern of
        // RealCampaignTest): the L01 level of content/campaign.json and
        // its solution of content/solutions.json ([slot 1, row 0,
        // column 6] = the square at G1) win in one move with 16 points.
        // The replay of the 24 solutions is T14, not this task.
        val campaign = (parseCampaign(campaignText()) as CampaignLoadResult.Success).campaign
        val level = campaign.levels.first { it.id == "L01" }
        val solution = firstSolutionOf("L01")

        val game = newCampaignGame(level, campaign.version)
        assertEquals(campaignSessionId(campaign.version, "L01"), game.deal.seed)
        val accepted = play(
            game,
            PlayAction(
                sessionId = game.deal.seed,
                turn = 0L,
                slot = solution.slot,
                anchor = Anchor(solution.row, solution.column),
            ),
        )
        assertTrue("expected acceptance, got $accepted", accepted is PlayResult.Accepted)
        val result = accepted as PlayResult.Accepted
        assertEquals(16L, result.delta.pointsEarned)
        assertEquals(GamePhase.WON, result.state.phase)
        assertEquals(EndReason.VICTORY, result.state.endReason)
        assertEquals("L01", result.state.campaign!!.levelId)
        assertEquals(campaign.version, result.state.campaign!!.contentVersion)
    }

    @Test
    fun `hand-built levels are validated`() {
        // Defensive validation of newCampaignGame for levels built by
        // hand that skip the loader (T13 risk 6): shape, symbols and
        // batches are required; a valid hand-built level is accepted.
        val valid = listOf(
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXX.",
        )
        assertThrows(IllegalArgumentException::class.java) {
            newCampaignGame(
                level(board = valid.take(7), trays = listOf(listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0))), goalLines = 1, goalGems = 0),
                1,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            newCampaignGame(
                level(
                    board = valid.mapIndexed { index, row -> if (index == 7) "XXXXXXX Y" else row },
                    trays = listOf(listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0))),
                    goalLines = 1,
                    goalGems = 0,
                ),
                1,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            newCampaignGame(level(board = valid, trays = emptyList(), goalLines = 1, goalGems = 0), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            newCampaignGame(
                level(board = valid, trays = listOf(listOf(PieceId.of(0), PieceId.of(0))), goalLines = 1, goalGems = 0),
                1,
            )
        }

        // A valid hand-built level (a dot level, no gems) starts fine.
        val game = newCampaignGame(
            level(board = valid, trays = listOf(listOf(PieceId.of(0), PieceId.of(0), PieceId.of(0))), goalLines = 1, goalGems = 0),
            1,
        )
        assertEquals(GamePhase.PLAYING, game.phase)
        assertEquals(63, game.board.count)
        assertEquals(emptySet<Cell>(), game.campaign!!.remainingGems)
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    /** Applies an action over [state] and asserts acceptance. */
    private fun accepted(state: GameState, slot: Int, anchor: Anchor): PlayResult.Accepted {
        val result = play(
            state,
            PlayAction(sessionId = state.deal.seed, turn = state.turn, slot = slot, anchor = anchor),
        )
        assertTrue("expected acceptance, got $result", result is PlayResult.Accepted)
        return result as PlayResult.Accepted
    }

    /** Plays the three dots of the single-batch level until exhaustion. */
    private fun exhaustedBatch(level: CampaignLevel): GameState {
        val game = newCampaignGame(level, 1)
        val first = accepted(game, slot = 0, anchor = Anchor(0, 6))
        val second = accepted(first.state, slot = 1, anchor = Anchor(0, 7))
        return accepted(second.state, slot = 2, anchor = Anchor(1, 0)).state
    }

    /** Builds a hand-crafted level with the fixed content version 1. */
    private fun level(
        board: List<String>,
        trays: List<List<PieceId>>,
        goalLines: Int,
        goalGems: Int,
    ): CampaignLevel = CampaignLevel(
        id = "T13",
        chapter = 1,
        board = board,
        trays = trays,
        goalLines = goalLines,
        goalGems = goalGems,
    )

    /** L01 exactly as written in content/campaign.json (reproducible). */
    private fun l01Level(): CampaignLevel = CampaignLevel(
        id = "L01",
        chapter = 1,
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
        trays = listOf(
            listOf(PieceId.of(1), PieceId.of(7), PieceId.of(5)),
            listOf(PieceId.of(5), PieceId.of(5), PieceId.of(11)),
        ),
        goalLines = 1,
        goalGems = 0,
    )

    /** The reference checkerboard of docs/RULES.md as row strings. */
    private fun checkerRows(): List<String> =
        (0 until Board.SIZE).map { row ->
            (0 until Board.SIZE).joinToString("") { column ->
                if ((row + column) % 2 == 0) "X" else "."
            }
        }

    private data class Solution(val slot: Int, val row: Int, val column: Int)

    /**
     * Extracts the first solution action of [levelId] from
     * content/solutions.json with a minimal pattern (the engine has no
     * JSON dependency): `"L01": [ [slot, row, column], ... ]`.
     */
    private fun firstSolutionOf(levelId: String): Solution {
        val text = solutionsText()
        val match = Regex("\"$levelId\"\\s*:\\s*\\[\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\]")
            .find(text)
        assertTrue("no solution found for $levelId", match != null)
        val (slot, row, column) = match!!.destructured
        return Solution(slot.toInt(), row.toInt(), column.toInt())
    }

    /** Reads content/solutions.json by walking up to the repository root. */
    private fun solutionsText(): String = contentFileText("content/solutions.json")

    /** Reads content/campaign.json by walking up to the repository root. */
    private fun campaignText(): String = contentFileText("content/campaign.json")

    private fun contentFileText(relativePath: String): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw AssertionError("$relativePath not found from ${System.getProperty("user.dir")}")
    }
}