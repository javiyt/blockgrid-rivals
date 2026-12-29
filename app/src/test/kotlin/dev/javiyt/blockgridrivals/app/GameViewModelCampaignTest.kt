package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import dev.javiyt.blockgridrivals.engine.campaignSessionId
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Campaign session layer of docs/tasks/T15.md (issue #15), headless
 * with the real packaged campaign (reproducible data, norm of
 * AGENTS.md): the catalog is read from `content/campaign.json` walking
 * up from the working directory, exactly like the engine
 * `RealCampaignTest` does.
 *
 * The reproducible victory of L01 is the reference case of
 * docs/RULES.md («Reference cases»): «L01 has six blocks in the top
 * row. Piece A at G1 achieves the goal in one turn and adds 14.» The
 * first batch of L01 is [1, 7, 5] (pair, square, step): slot A is the
 * pair and the anchor G1 is (0, 6), which closes the top row.
 *
 * The existing Free regressions (`GameViewModelTest`, `GameScreenTest`)
 * stay untouched: the new constructor parameters carry defaults and the
 * trailing `newSession` lambda keeps binding (AC-3: Free keeps its own
 * rules and never consults the catalog).
 */
class GameViewModelCampaignTest {

    /** Fixed seed source with a request counter (T08 AC-3). */
    private class CountingSeedSource(private val seed: Long) : SeedSource {
        var requestCount = 0
            private set

        override fun nextSeed(): Long {
            requestCount++
            return seed
        }
    }

    @Test
    fun `startCampaign publishes the level session and rejects a locked level`() {
        // T15 point 3: selection integrates with the campaign session
        // start, and a locked level can never be opened, not even by
        // direct navigation (the model rejects it).
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val source = CountingSeedSource(0L)
        val viewModel = GameViewModel(source, store)

        val before = viewModel.state.value
        val locked = campaign.levels.first { level -> level.id == "L02" }
        assertFalse(
            "a locked level must be rejected",
            viewModel.startCampaign(locked, campaign.version),
        )
        assertEquals(
            "a rejected start must leave the state untouched",
            before,
            viewModel.state.value,
        )

        val level = campaign.levels.first { level -> level.id == "L01" }
        assertTrue(viewModel.startCampaign(level, campaign.version))
        val state = viewModel.state.value
        assertEquals(GameMode.CAMPAIGN, state.mode)
        assertEquals(GamePhase.PLAYING, state.phase)
        assertEquals("L01", state.campaign?.levelId)
        // AC-3: the session carries the goals exactly as written.
        assertEquals(level.goalLines, state.campaign?.goalLines)
        assertEquals(level.goalGems, state.campaign?.goalGems)
        assertEquals(campaignSessionId(campaign.version, "L01"), state.deal.seed)
        // A campaign session never asks the seed source (the batches
        // come from the level content, T13).
        assertEquals(1, source.requestCount)
    }

    @Test
    fun `first victory records the level and unlocks the next and replay does not`() {
        // AC-2 at the session layer: the victory is recorded once, the
        // replay keeps the best score and opens nothing new.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = GameViewModel(CountingSeedSource(0L), store)
        val level = campaign.levels.first { level -> level.id == "L01" }
        viewModel.startCampaign(level, campaign.version)

        // docs/RULES.md reference case: piece A (pair) at G1 (0, 6)
        // closes the top row and wins in one turn, adding 14 points.
        val result = viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertTrue(result is PlayResult.Accepted)
        val won = viewModel.state.value
        assertEquals(GamePhase.WON, won.phase)
        assertEquals(EndReason.VICTORY, won.endReason)
        assertEquals(14L, won.points)

        val progress = store.progress.value.getValue("L01")
        assertTrue("the first victory completes L01", progress.completed)
        assertEquals(14L, progress.bestScore)
        assertTrue("the first victory opens L02", store.isUnlocked("L02"))
        assertFalse(store.isUnlocked("L03"))

        // Replay of the already completed level: the store records the
        // victory again (idempotent) and nothing beyond L02 unlocks.
        assertTrue(
            "a completed level stays startable",
            viewModel.startCampaign(level, campaign.version),
        )
        viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)
        assertTrue(store.progress.value.getValue("L01").completed)
        assertTrue(store.isUnlocked("L02"))
        assertFalse("replaying L01 must not open L03", store.isUnlocked("L03"))
    }

    @Test
    fun `a non winning campaign move records nothing`() {
        // The progress records victories only: a move that does not
        // reach the goals leaves the store untouched.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = GameViewModel(CountingSeedSource(0L), store)
        val level = campaign.levels.first { level -> level.id == "L01" }
        viewModel.startCampaign(level, campaign.version)

        // The pair at (7, 0) closes no line: the session keeps playing.
        val result = viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(7, 0)))
        assertTrue(result is PlayResult.Accepted)
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        assertTrue("no victory means no progress", store.progress.value.isEmpty())
        assertFalse(store.isUnlocked("L02"))
    }

    @Test
    fun `campaign restart recreates the session and free restart asks a new seed`() {
        // T15 point 3 and docs/RULES.md: «Restarting a level restores
        // its batches and board» — a campaign restart recreates the
        // same level deterministically and never asks the seed source;
        // the Free path keeps its own seed rule (T08 AC-3).
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val source = CountingSeedSource(0L)
        val viewModel = GameViewModel(source, store)
        val level = campaign.levels.first { level -> level.id == "L01" }

        viewModel.startCampaign(level, campaign.version)
        viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertEquals(GamePhase.WON, viewModel.state.value.phase)

        viewModel.restart()
        val restarted = viewModel.state.value
        assertEquals(GameMode.CAMPAIGN, restarted.mode)
        assertEquals("L01", restarted.campaign?.levelId)
        assertEquals(0L, restarted.points)
        assertEquals(0L, restarted.turn)
        assertEquals(GamePhase.PLAYING, restarted.phase)
        assertEquals(
            "a campaign restart is deterministic",
            campaignSessionId(campaign.version, "L01"),
            restarted.deal.seed,
        )
        assertEquals("a campaign restart must not ask a seed", 1, source.requestCount)

        // Entering Free after a campaign starts a new Free session.
        viewModel.startFree()
        val free = viewModel.state.value
        assertEquals(GameMode.FREE, free.mode)
        assertNull("Free keeps its own rules", free.campaign)
        assertEquals(2, source.requestCount)

        // A Free session already playing is resumed without a new seed.
        viewModel.startFree()
        assertEquals(2, source.requestCount)
    }

    /**
     * Reads the real packaged campaign, walking up from the working
     * directory like the engine `RealCampaignTest` (Gradle runs the
     * `:app` tests with `app/` as the working directory).
     */
    private fun realCampaign(): Campaign {
        val result = parseCampaign(campaignText())
        assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
        return (result as CampaignLoadResult.Success).campaign
    }

    private fun campaignText(): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, "content/campaign.json")
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw IllegalStateException(
            "content/campaign.json not found from the working directory " +
                System.getProperty("user.dir"),
        )
    }
}