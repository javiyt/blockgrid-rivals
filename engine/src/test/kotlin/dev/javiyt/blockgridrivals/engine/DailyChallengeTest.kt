package dev.javiyt.blockgridrivals.engine

import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.contentFileText
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Criteria of docs/tasks/T19.md (issue #19) at the engine layer: the
 * local daily challenge picks the level of the day from the calendar
 * and builds the mirrored session, without a server and without a clock
 * inside the engine (docs/ARCHITECTURE.md: the date enters as a value).
 *
 * - The index of the day is `floorMod(epochDay, 24)` (docs/RULES.md
 *   «Local daily challenge»): stable across year and leap-year
 *   boundaries, defined for negative epoch days (pre-1970).
 * - [newDailyGame] is deterministic: the same document, content
 *   version and day always produce the same session, and two days 24
 *   apart play the same level.
 * - The session carries the mirrored board of the level of the day,
 *   its finite batches and goals, the deterministic identity
 *   [dailySessionId] — distinct from the campaign identity of the same
 *   level — and its [GameState.challengeDate].
 * - Free and campaign sessions carry no challenge date; a campaign
 *   without enough levels rejects the daily index instead of picking a
 *   wrong level.
 *
 * The mirrored geometry itself is verified in [MirrorTest] and the
 * end-to-end replay in the campaign package. No test is disabled.
 */
class DailyChallengeTest {

    // ----------------------------------------------------------------
    // The calendar index.
    // ----------------------------------------------------------------

    @Test
    fun `daily level index follows floorMod of the epoch day`() {
        assertEquals(0, dailyLevelIndex(0L))
        assertEquals(23, dailyLevelIndex(23L))
        assertEquals(0, dailyLevelIndex(24L))
        assertEquals(23, dailyLevelIndex(47L))
        assertEquals(0, dailyLevelIndex(48L))
        // Negative epoch days (pre-1970) map into the cycle: floorMod,
        // not remainder.
        assertEquals(23, dailyLevelIndex(-1L))
        assertEquals(0, dailyLevelIndex(-24L))
        assertEquals(23, dailyLevelIndex(-25L))
        // Every index is inside the cycle.
        (-100..100).forEach { epochDay ->
            assertTrue(
                "index of day $epochDay outside 0..23",
                dailyLevelIndex(epochDay.toLong()) in 0 until DAILY_CYCLE_DAYS,
            )
        }
    }

    @Test
    fun `the cycle is stable across year and leap-year boundaries`() {
        val dec31 = LocalDate.of(2023, 12, 31)
        val jan01 = LocalDate.of(2024, 1, 1)
        val feb28 = LocalDate.of(2024, 2, 28)
        val feb29 = LocalDate.of(2024, 2, 29)
        val mar01 = LocalDate.of(2024, 3, 1)
        val dec31_2024 = LocalDate.of(2024, 12, 31)
        val jan01_2025 = LocalDate.of(2025, 1, 1)

        // Consecutive days advance the index by one inside the cycle,
        // including the year boundary and the leap day.
        listOf(
            dec31 to jan01,
            feb28 to feb29,
            feb29 to mar01,
            dec31_2024 to jan01_2025,
        ).forEach { (from, to) ->
            assertEquals(
                "the day after $from did not advance the daily index",
                (dailyLevelIndex(from.toEpochDay()) + 1) % DAILY_CYCLE_DAYS,
                dailyLevelIndex(to.toEpochDay()),
            )
        }

        // The leap day is a valid day of the cycle.
        assertTrue(dailyLevelIndex(feb29.toEpochDay()) in 0 until DAILY_CYCLE_DAYS)
    }

    // ----------------------------------------------------------------
    // The session of the day.
    // ----------------------------------------------------------------

    @Test
    fun `newDailyGame builds the mirrored session of the level of the day`() {
        val campaign = realCampaign()
        val version = campaign.version
        val date = LocalDate.ofEpochDay(5L) // index 5 -> the sixth level
        val index = dailyLevelIndex(date.toEpochDay())
        val level = campaign.levels[index]

        val game = newDailyGame(campaign, version, date)

        assertEquals(GameMode.DAILY, game.mode)
        assertEquals(GamePhase.PLAYING, game.phase)
        assertEquals(EndReason.NONE, game.endReason)
        assertEquals(0L, game.turn)
        assertEquals(0L, game.points)
        assertEquals(0, game.streak)

        // The challenge date travels with the session (T19: the start
        // date is respected and saved).
        assertEquals(date, game.challengeDate)

        // Content identity: the level of the day, its finite batches
        // and its goals, untouched (docs/RULES.md: the daily reuses the
        // campaign level).
        val progress = requireNotNull(game.campaign) { "a daily session carries its progress" }
        assertEquals(level.id, progress.levelId)
        assertEquals(version, progress.contentVersion)
        assertEquals(level.trays, progress.trays)
        assertEquals(level.goalLines, progress.goalLines)
        assertEquals(level.goalGems, progress.goalGems)
        assertEquals(0, progress.batchIndex)
        assertEquals(0, progress.lines)
        assertEquals(0, progress.gems)
        assertEquals(Tray(level.trays.first()), game.deal.tray)

        // The board is the mirrored rows of the level: cell (r, c)
        // becomes (r, 7 - c). Gems mirror too.
        assertEquals(Board.of(occupancyOf(level)).mirrored(), game.board)
        assertEquals(Board.of(gemsOf(level)).mirrored().occupied, progress.remainingGems)

        // Deterministic identity: dailySessionId, distinct from the
        // campaign identity of the same level (a campaign action is
        // rejected by the daily session and vice versa).
        assertEquals(
            dailySessionId(version, level.id, date.toEpochDay()),
            game.deal.seed,
        )
        assertNotEquals(campaignSessionId(version, level.id), game.deal.seed)

        // The fixed batches never draw from the Free generator.
        assertEquals(0L, game.deal.state)
    }

    @Test
    fun `the daily session is deterministic`() {
        val campaign = realCampaign()
        val date = LocalDate.of(2025, 6, 15)
        assertEquals(
            newDailyGame(campaign, campaign.version, date),
            newDailyGame(campaign, campaign.version, date),
        )
    }

    @Test
    fun `two dates 24 days apart play the same level`() {
        val campaign = realCampaign()
        val date = LocalDate.of(2025, 6, 15)
        val cycle = date.plusDays(DAILY_CYCLE_DAYS.toLong())
        assertEquals(
            dailyLevelIndex(date.toEpochDay()),
            dailyLevelIndex(cycle.toEpochDay()),
        )
        val first = newDailyGame(campaign, campaign.version, date)
        val second = newDailyGame(campaign, campaign.version, cycle)
        // The cycle repeats the level: board, batches and goals are
        // identical. The session identity and the challenge date carry
        // the day instead, so a stale action of the previous cycle is
        // rejected (SESSION_MISMATCH, T19).
        assertEquals(first.campaign!!.levelId, second.campaign!!.levelId)
        assertEquals(first.board, second.board)
        assertEquals(first.campaign!!.trays, second.campaign!!.trays)
        assertEquals(first.campaign!!.goalLines, second.campaign!!.goalLines)
        assertEquals(first.campaign!!.goalGems, second.campaign!!.goalGems)
        assertEquals(first.deal.tray, second.deal.tray)
        assertNotEquals(first.deal.seed, second.deal.seed)
        assertEquals(date, first.challengeDate)
        assertEquals(cycle, second.challengeDate)
    }

    @Test
    fun `every day of a cycle plays its level`() {
        val campaign = realCampaign()
        val base = LocalDate.of(2025, 1, 1)
        (0 until DAILY_CYCLE_DAYS).forEach { offset ->
            val date = base.plusDays(offset.toLong())
            val game = newDailyGame(campaign, campaign.version, date)
            assertEquals(
                "day $offset picked the wrong level",
                campaign.levels[dailyLevelIndex(date.toEpochDay())].id,
                game.campaign?.levelId,
            )
            assertEquals(date, game.challengeDate)
        }
    }

    // ----------------------------------------------------------------
    // Isolation and failures.
    // ----------------------------------------------------------------

    @Test
    fun `free and campaign sessions carry no challenge date`() {
        assertNull(newGame(0L).challengeDate)
        val campaign = realCampaign()
        assertNull(newCampaignGame(campaign.levels.first(), campaign.version).challengeDate)
    }

    @Test
    fun `a campaign action is rejected by the daily session and the state stays intact`() {
        val campaign = realCampaign()
        val date = LocalDate.ofEpochDay(0L) // index 0 -> L01
        val game = newDailyGame(campaign, campaign.version, date)

        // The campaign identity of the same level is a foreign identity.
        val rejected = play(
            game,
            PlayAction(
                sessionId = campaignSessionId(campaign.version, "L01"),
                turn = 0L,
                slot = 0,
                anchor = Anchor(0, 0),
            ),
        )
        assertTrue("expected a rejection, got $rejected", rejected is PlayResult.Rejected)
        assertEquals(
            PlayRejection.SESSION_MISMATCH,
            (rejected as PlayResult.Rejected).reason,
        )
        assertEquals(game, rejected.state)
    }

    @Test
    fun `a campaign without enough levels rejects the daily index`() {
        val tiny = Campaign(
            version = 1,
            shapes = ShapeCatalog.shapes.map { it.code },
            levels = listOf(
                handBuiltLevel(
                    board = List(Board.SIZE) { ".".repeat(Board.SIZE) },
                    trays = listOf(List(TRAY_SIZE) { PieceId.of(0) }),
                    goalLines = 1,
                    goalGems = 0,
                ),
            ),
        )
        try {
            // Day 1 needs index 1, but the campaign has one level.
            newDailyGame(tiny, 1, LocalDate.ofEpochDay(1L))
            fail("expected an IllegalArgumentException for a short campaign")
        } catch (expected: IllegalArgumentException) {
            assertTrue(
                "the message must localize the daily index: ${expected.message}",
                expected.message!!.contains("daily index"),
            )
        }
    }

    // ----------------------------------------------------------------
    // Mirrored geometry inside play(): the daily plays the mirrored
    // orientation of each piece, never the catalog one.
    // ----------------------------------------------------------------

    @Test
    fun `daily mode plays the mirrored geometry of each piece`() {
        // Hand-built level: one block at (0, 1) and an elbow as the
        // first piece. The elbow "X./XX" mirrors to the angle ".X/XX"
        // (width 2), so the same anchor plays different cells in each
        // mode and only the mirrored anchor is valid in the daily.
        val level = handBuiltLevel(
            id = "T19",
            board = listOf(
                ".X......",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
            ),
            trays = listOf(listOf(PieceId.of(5), PieceId.of(0), PieceId.of(0))),
            goalLines = 9, // unreachable: the session stays playing
            goalGems = 0,
        )
        val campaign = Campaign(
            version = 1,
            shapes = ShapeCatalog.shapes.map { it.code },
            levels = listOf(level),
        )
        val date = LocalDate.ofEpochDay(0L) // index 0 -> T19
        val daily = newDailyGame(campaign, 1, date)

        // Campaign mode: the elbow at (0, 5) covers (0, 5), (1, 5) and
        // (1, 6); the block at (0, 1) is untouched — accepted.
        val campaignGame = newCampaignGame(level, 1)
        val accepted = play(campaignGame, PlayAction(campaignGame.deal.seed, 0L, 0, Anchor(0, 5)))
        assertTrue("expected acceptance, got $accepted", accepted is PlayResult.Accepted)
        assertEquals(
            setOf(Cell(0, 5), Cell(1, 5), Cell(1, 6)),
            (accepted as PlayResult.Accepted).delta.placedCells,
        )

        // Daily mode: the mirrored board moves the block to (0, 6) and
        // the mirrored elbow at the same anchor (0, 5) covers (0, 6),
        // (1, 5) and (1, 6) — the block is overlapped: rejected.
        val rejected = play(daily, PlayAction(daily.deal.seed, 0L, 0, Anchor(0, 5)))
        assertTrue("expected a rejection, got $rejected", rejected is PlayResult.Rejected)
        assertEquals(PlayRejection.OVERLAP, (rejected as PlayResult.Rejected).reason)
        assertEquals(daily, rejected.state)

        // The mirrored anchor (0, 8-5-2 = 1) covers exactly the mirrored
        // cells of the campaign placement: accepted.
        val mirrored = play(daily, PlayAction(daily.deal.seed, 0L, 0, mirroredAnchor(Anchor(0, 5), 2)))
        assertTrue("expected acceptance, got $mirrored", mirrored is PlayResult.Accepted)
        assertEquals(
            setOf(Cell(0, 2), Cell(1, 1), Cell(1, 2)),
            (mirrored as PlayResult.Accepted).delta.placedCells,
        )
        assertEquals(GamePhase.PLAYING, (mirrored as PlayResult.Accepted).state.phase)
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

    /** Occupied cells of [level]'s board, as written (`X` and `*`). */
    private fun occupancyOf(level: CampaignLevel): Set<Cell> {
        val cells = HashSet<Cell>()
        level.board.forEachIndexed { row, text ->
            text.forEachIndexed { column, symbol ->
                if (symbol == 'X' || symbol == '*') cells += Cell(row, column)
            }
        }
        return cells
    }

    /** Gem cells of [level]'s board (`*`). */
    private fun gemsOf(level: CampaignLevel): Set<Cell> {
        val cells = HashSet<Cell>()
        level.board.forEachIndexed { row, text ->
            text.forEachIndexed { column, symbol ->
                if (symbol == '*') cells += Cell(row, column)
            }
        }
        return cells
    }

    /** Builds a hand-crafted level for the fixtures (id defaults to T19). */
    private fun handBuiltLevel(
        board: List<String>,
        trays: List<List<PieceId>>,
        goalLines: Int,
        goalGems: Int,
        id: String = "T19",
    ): CampaignLevel = CampaignLevel(
        id = id,
        chapter = 1,
        board = board,
        trays = trays,
        goalLines = goalLines,
        goalGems = goalGems,
    )
}