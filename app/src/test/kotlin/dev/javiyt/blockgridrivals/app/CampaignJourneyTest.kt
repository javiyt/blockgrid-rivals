package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T16.md (issue #16), headless with
 * the real packaged campaign and the real recorded solutions
 * (reproducible data, norm of AGENTS.md): the catalog is read from
 * `content/campaign.json` and the traces from `content/solutions.json`
 * walking up from the working directory, exactly like the engine
 * `SolutionReplayTest` does.
 *
 * - AC-2: a campaign defeat records nothing and unlocks nothing (the
 *   progress keys on WON + VICTORY only); winning L08 with its recorded
 *   route opens L09 — the crossing to chapter 2 — and not L10.
 * - AC-3: each mode preserves its score across mode switches — the
 *   Free session is its own (fresh, zero points) and the campaign best
 *   score survives Free sessions and replays (max, idempotent).
 *
 * The existing Free regressions (`GameViewModelTest`, `GameScreenTest`)
 * and the T15 ones (`GameViewModelCampaignTest`,
 * `CampaignProgressStoreTest`) stay untouched: the new model method
 * `nextLevelId` is additive (AC-2: L24 has no successor) and the
 * ViewModel contract is unchanged. No test is disabled.
 */
class CampaignJourneyTest {

    /** Fixed seed source with a request counter (T08 AC-3). */
    private class CountingSeedSource(private val seed: Long) : SeedSource {
        var requestCount = 0
            private set

        override fun nextSeed(): Long {
            requestCount++
            return seed
        }
    }

    /** One action of a solution trace: tray slot and anchor of the piece. */
    private data class Step(val slot: Int, val row: Int, val column: Int)

    @Test
    fun `winning L08 with its recorded route opens L09 and not L10`() {
        // AC-2: the recorded L08 route wins the level through the
        // ViewModel (the same engine path as SolutionReplayTest) and
        // the victory opens L09 — the crossing between chapters 1 and 2
        // — while L10 stays locked.
        val campaign = realCampaign()
        // The L07-completed fixture (the T15 AC-2 pattern: injected,
        // reproducible test input) makes L08 startable; the rest of
        // the store stays fresh.
        val store = CampaignProgressStore(
            campaign.levels.map { level -> level.id },
            initialCompleted = setOf("L07"),
        )
        val viewModel = GameViewModel(CountingSeedSource(0L), store)
        val level = campaign.levels.first { level -> level.id == "L08" }
        assertTrue(viewModel.startCampaign(level, campaign.version))

        val trace = parseLevelTrace(solutionText(), "L08")
        assertEquals(9, trace.size)
        trace.forEach { step ->
            val result = viewModel.submit(
                GameIntent.Place(slot = step.slot, anchor = Anchor(step.row, step.column)),
            )
            assertTrue(
                "L08 action (${step.slot}, ${step.row}, ${step.column}) must be accepted",
                result is PlayResult.Accepted,
            )
        }

        val won = viewModel.state.value
        assertEquals(GamePhase.WON, won.phase)
        assertEquals(EndReason.VICTORY, won.endReason)
        assertTrue("the victory must be recorded", store.progress.value.getValue("L08").completed)
        assertEquals(won.points, store.progress.value.getValue("L08").bestScore)
        assertTrue("L09 must open with the victory of L08", store.isUnlocked("L09"))
        assertFalse("L10 must stay locked", store.isUnlocked("L10"))
        // The next level of the won session is exactly L09 (T16 point 2).
        assertEquals("L09", store.nextLevelId("L08"))
    }

    @Test
    fun `a campaign defeat records nothing and unlocks nothing`() {
        // AC-2: «On a defeat no tile is added». Six legal placements on
        // the real L01 that never complete row 0 — the only completable
        // line of the level — exhaust the two finite batches and lose
        // with OUT_OF_BATCHES through the real engine (docs/RULES.md
        // step 4). The store keys victories on WON + VICTORY only, so a
        // defeat records nothing and unlocks nothing.
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val viewModel = GameViewModel(CountingSeedSource(0L), store)
        val level = campaign.levels.first { level -> level.id == "L01" }
        assertTrue(viewModel.startCampaign(level, campaign.version))

        val defeatMoves = listOf(
            Triple(0, 2, 0), // pairH at (2, 0): row 2 and columns 0-1 partial.
            Triple(1, 4, 0), // square at (4, 0): rows 4-5 and columns 0-1 partial.
            Triple(2, 6, 0), // step at (6, 0): the tray empties, batch 2 loads.
            Triple(0, 6, 3), // step at (6, 3).
            Triple(1, 5, 4), // step at (5, 4).
            Triple(2, 2, 3), // the 4-cell piece at (2, 3): no batch is left.
        )
        defeatMoves.forEach { (slot, row, column) ->
            val result = viewModel.submit(
                GameIntent.Place(slot = slot, anchor = Anchor(row, column)),
            )
            assertTrue(
                "L01 defeat move ($slot, $row, $column) must be accepted",
                result is PlayResult.Accepted,
            )
        }

        val lost = viewModel.state.value
        assertEquals(GamePhase.LOST, lost.phase)
        assertEquals(EndReason.OUT_OF_BATCHES, lost.endReason)
        // 19 points: the exact sum of the six piece sizes (2+4+3+3+3+4),
        // so no line closed on the way to the defeat.
        assertEquals(19L, lost.points)
        // AC-2: no tile is added on a defeat.
        assertTrue("a defeat must record nothing", store.progress.value.isEmpty())
        assertFalse("a defeat must unlock nothing", store.isUnlocked("L02"))
    }

    @Test
    fun `each mode preserves its score across mode switches`() {
        // AC-3: «Each mode preserves its score». The campaign victory is
        // recorded once (max, idempotent); a Free session is its own
        // fresh session at zero points and a Free move never touches the
        // campaign store; returning to the campaign keeps the recorded
        // best score and the unlocks (T15 AC-2).
        val campaign = realCampaign()
        val store = CampaignProgressStore(campaign.levels.map { level -> level.id })
        val source = CountingSeedSource(7L)
        val viewModel = GameViewModel(source, store)

        // Win L01 with the reference case of docs/RULES.md: 14 points.
        val l01 = campaign.levels.first { level -> level.id == "L01" }
        assertTrue(viewModel.startCampaign(l01, campaign.version))
        assertTrue(
            viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 6))) is PlayResult.Accepted,
        )
        assertEquals(GamePhase.WON, viewModel.state.value.phase)
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)

        // The Free session is its own: fresh, zero points, no campaign
        // data; the campaign progress is untouched by the switch.
        viewModel.startFree()
        val free = viewModel.state.value
        assertEquals(GameMode.FREE, free.mode)
        assertNull("Free keeps its own rules", free.campaign)
        assertEquals(0L, free.points)
        assertEquals(GamePhase.PLAYING, free.phase)
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)

        // A Free move scores for Free only (the board is empty, so any
        // piece fits at (3, 2) and closes no line): the campaign store
        // stays untouched.
        assertTrue(
            viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(3, 2))) is PlayResult.Accepted,
        )
        assertTrue(viewModel.state.value.points > 0L)
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)
        assertTrue(store.isUnlocked("L02"))

        // Back to the campaign: the completed level stays startable and
        // the replay keeps the maximum; nothing beyond L02 unlocks.
        assertTrue(viewModel.startCampaign(l01, campaign.version))
        assertTrue(
            viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 6))) is PlayResult.Accepted,
        )
        assertEquals(GamePhase.WON, viewModel.state.value.phase)
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)
        assertTrue(store.isUnlocked("L02"))
        assertFalse("replaying L01 must not open L03", store.isUnlocked("L03"))
    }

    /**
     * Reads the real packaged campaign, walking up from the working
     * directory like the engine `RealCampaignTest` (Gradle runs the
     * `:app` tests with `app/` as the working directory).
     */
    private fun realCampaign(): Campaign {
        val result = parseCampaign(contentFileText("content/campaign.json"))
        assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
        return (result as CampaignLoadResult.Success).campaign
    }

    /** The text of content/solutions.json (the recorded solution traces). */
    private fun solutionText(): String = contentFileText("content/solutions.json")

    /**
     * Reads [relativePath] under the repository root by walking up from
     * the working directory until the file is found (pattern of
     * `GameViewModelCampaignTest` and the engine test readers).
     */
    private fun contentFileText(relativePath: String): String {
        val workingDir = System.getProperty("user.dir")
        require(workingDir != null) { "the JVM does not define user.dir" }
        var dir: File? = File(workingDir)
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw IllegalStateException(
            "$relativePath not found from the working directory $workingDir",
        )
    }

    /**
     * Extracts the trace of [levelId] from the text of
     * content/solutions.json — an object mapping level IDs to traces of
     * `[slot, row, column]` triples. Minimal scanner of the document: a
     * local copy of the pattern of the engine test reader
     * (`SolutionTraces.kt`), duplicated instead of modifying already
     * merged code (AGENTS.md: «Respect others' changes»).
     */
    private fun parseLevelTrace(text: String, levelId: String): List<Step> {
        val keyIndex = text.indexOf("\"$levelId\"")
        require(keyIndex >= 0) { "solutions.json has no trace for $levelId" }
        var i = text.indexOf('[', keyIndex)
        require(i >= 0) { "solutions.json: no trace array for $levelId" }
        i++
        val steps = mutableListOf<Step>()
        while (true) {
            while (i < text.length && (text[i].isWhitespace() || text[i] == ',')) i++
            require(i < text.length) { "solutions.json: unterminated trace for $levelId" }
            if (text[i] == ']') {
                i++
                break
            }
            require(text[i] == '[') {
                "solutions.json: expected an action array for $levelId but found '${text[i]}'"
            }
            i++
            val numbers = mutableListOf<Int>()
            while (true) {
                while (i < text.length && text[i].isWhitespace()) i++
                val start = i
                if (i < text.length && text[i] == '-') i++
                while (i < text.length && text[i].isDigit()) i++
                require(i > start) { "solutions.json: expected a number in an action of $levelId" }
                numbers += text.substring(start, i).toInt()
                while (i < text.length && text[i].isWhitespace()) i++
                if (i < text.length && text[i] == ',') {
                    i++
                } else {
                    break
                }
            }
            while (i < text.length && text[i].isWhitespace()) i++
            require(text.getOrNull(i) == ']') {
                "solutions.json: expected the closing bracket of an action of $levelId"
            }
            i++
            require(numbers.size == 3) {
                "the action $numbers of $levelId has ${numbers.size} numbers, " +
                    "expected 3 (slot, row, column)"
            }
            steps += Step(numbers[0], numbers[1], numbers[2])
        }
        return steps
    }
}