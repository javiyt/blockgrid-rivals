package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveOutcome
import dev.javiyt.blockgridrivals.app.save.SaveSchema
import dev.javiyt.blockgridrivals.app.save.SaveValidation
import dev.javiyt.blockgridrivals.app.save.SaveValidator
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import dev.javiyt.blockgridrivals.engine.dailyLevelIndex
import dev.javiyt.blockgridrivals.engine.dailySessionId
import dev.javiyt.blockgridrivals.engine.newDailyGame
import dev.javiyt.blockgridrivals.engine.play
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Daily challenge layer of docs/tasks/T19.md (issue #19), headless and
 * fully deterministic against the real packaged campaign (reproducible
 * data, norm of AGENTS.md): the catalog is read from `content/campaign.json`
 * walking up from the working directory, like `GameViewModelCampaignTest`.
 *
 * The clock is injected through [GameViewModel.todayProvider]: the engine
 * stays pure (the date enters `newDailyGame` as a value) and the tests
 * never read the system clock. The criteria:
 *
 * - The level of the day is `dailyLevelIndex(epochDay)` over the injected
 *   date, never a clock reading inside the engine; the session identity is
 *   `dailySessionId(contentVersion, levelId, epochDay)`.
 * - A daily victory records nothing and unlocks nothing
 *   (docs/RULES.md: «The challenge does not unlock levels»): the campaign
 *   store stays untouched and the Free record stays at zero, while the
 *   campaign mode keeps recording (the regression the task asks for).
 * - Crossing midnight mid-game respects the start date: the session keeps
 *   `challengeDate` of the day it started; when the challenge ends, the
 *   Daily entry offers the challenge of the current day.
 * - A saved daily session survives midnight: the «Continue» offer carries
 *   the stored date and [GameViewModel.resumeDaily] restores the session
 *   with its start date, not the clock.
 * - Two time zones on the same instant resolve different local dates (the
 *   task's time-zone criterion) and therefore different daily levels.
 *
 * Determinism: [TestDispatcher] is the hand-rolled stand-in of
 * `kotlinx-coroutines-test` (T18 precedent: the dependency is not added).
 * No test is disabled.
 */
class GameViewModelDailyTest {

    /** Fixed seed source with a request counter (the T08 AC-3 convention). */
    private class CountingSeedSource(private val seed: Long) : SeedSource {
        var requestCount = 0
            private set

        override fun nextSeed(): Long {
            requestCount++
            return seed
        }
    }

    /**
     * Deterministic dispatcher: every coroutine resumption is queued and
     * only runs inside [runCurrent] (the T18 precedent, no new
     * dependency).
     */
    private class TestDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.add(block)
        }

        fun runCurrent() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }

    /** Programmable [GameSaveStore] for the save/restore journey (T18 pattern). */
    private class FakeSaveStore : GameSaveStore {
        val saves = mutableListOf<SaveDocument>()
        var loadResult: LoadResult = LoadResult.Absent

        override suspend fun save(document: SaveDocument): SaveOutcome {
            when (val validation = SaveValidator.validate(document)) {
                is SaveValidation.Success -> Unit
                is SaveValidation.Corrupted ->
                    return SaveOutcome.Rejected("invalid document: ${validation.reason}")
                is SaveValidation.FutureVersion ->
                    return SaveOutcome.Rejected(
                        "document schema version ${validation.storedVersion} is newer",
                    )
            }
            saves += document
            return SaveOutcome.Saved
        }

        override suspend fun load(): LoadResult = loadResult
    }

    /** A fresh deterministic scope for one ViewModel. */
    private fun newScope(dispatcher: TestDispatcher): CoroutineScope =
        CoroutineScope(dispatcher + Job())

    /**
     * Plays tray slot [slot] through the ViewModel at the first anchor
     * the pure engine accepts (the probe the T18 tests use): the submit
     * is accepted without hardcoding anchors.
     */
    private fun place(viewModel: GameViewModel, slot: Int) {
        val state = viewModel.state.value
        for (row in 0 until Board.SIZE) {
            for (column in 0 until Board.SIZE) {
                val probe = play(
                    state,
                    PlayAction(state.deal.seed, state.turn, slot, Anchor(row, column)),
                )
                if (probe is PlayResult.Accepted) {
                    val result = viewModel.submit(
                        GameIntent.Place(slot = slot, anchor = Anchor(row, column)),
                    )
                    assertTrue(
                        "the accepted probe must be accepted by the ViewModel",
                        result is PlayResult.Accepted,
                    )
                    return
                }
            }
        }
        throw AssertionError("no accepted move for slot $slot")
    }

    /**
     * The reproducible victory of the mirrored L01: the reference case of
     * docs/RULES.md is «piece A at G1 closes the top row, adds 14»; the
     * daily board is the horizontal mirror, so the pair at the mirrored
     * anchor (0, 0) — `mirroredAnchor((0, 6), width 2)` — closes the
     * mirrored top row with the same 14 points.
     */
    private fun winTheDailyOfToday(viewModel: GameViewModel) {
        val result = viewModel.submit(
            GameIntent.Place(slot = 0, anchor = Anchor(0, 0)),
        )
        assertTrue("the mirrored reference move must be accepted but got $result",
            result is PlayResult.Accepted)
        val state = viewModel.state.value
        assertEquals("the mirrored reference move adds 14", 14, state.points)
        assertEquals(GamePhase.WON, state.phase)
    }

    @Test
    fun `startDaily publishes the mirrored session of the injected day`() {
        // The level of the day comes from the injected date and the
        // catalog: index floorMod(epochDay, 24), identity derived from
        // content version, level and epoch day. The seed source is not
        // asked: the daily session never consumes a random seed.
        val campaign = realCampaign()
        val date = LocalDate.of(2025, 6, 15)
        val index = dailyLevelIndex(date.toEpochDay())
        val level = campaign.levels[index]
        val source = CountingSeedSource(0L)
        val viewModel = GameViewModel(source, todayProvider = { date })

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        val state = viewModel.state.value
        assertEquals(GameMode.DAILY, state.mode)
        assertEquals(GamePhase.PLAYING, state.phase)
        assertEquals(date, state.challengeDate)
        assertEquals(level.id, state.campaign?.levelId)
        assertEquals(
            dailySessionId(campaign.version, level.id, date.toEpochDay()),
            state.deal.seed,
        )
        // The init free session asked the seed source once; the daily
        // start must not add a request (the identity is derived).
        assertEquals(1, source.requestCount)

        // The daily session carries the finite batches and goals of the
        // level (the goals counter the task asks for).
        assertNotNull(state.campaign)
    }

    @Test
    fun `a daily victory records nothing unlocks nothing and the campaign mode still records`() {
        // docs/RULES.md: «The challenge does not unlock levels». The day
        // 1970-01-01 (epochDay 0) picks L01, the reference level: the
        // mirrored victory must leave the campaign store and the Free
        // record untouched, and the campaign mode keeps recording.
        val campaign = realCampaign()
        val dailyDate = LocalDate.ofEpochDay(0)
        val store = CampaignProgressStore(campaign.levels.map { it.id })
        val viewModel = GameViewModel(CountingSeedSource(0L), store, todayProvider = { dailyDate })

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        assertEquals("L01", viewModel.state.value.campaign?.levelId)
        winTheDailyOfToday(viewModel)

        assertTrue("a daily victory must not record progress", store.progress.value.isEmpty())
        assertFalse("a daily victory must not unlock L02", store.isUnlocked("L02"))
        assertEquals("the Free record never grows in a daily session", 0L, viewModel.record.value)

        // The regression the task asks for: the campaign mode of the very
        // same level still records its victory.
        assertTrue(viewModel.startCampaign(campaign.levels[0], campaign.version))
        val campaignResult = viewModel.submit(
            GameIntent.Place(slot = 0, anchor = Anchor(0, 6)),
        )
        assertTrue("the campaign reference move must be accepted", campaignResult is PlayResult.Accepted)
        assertEquals(14L, store.progress.value.getValue("L01").bestScore)
        assertTrue(store.isUnlocked("L02"))
    }

    @Test
    fun `crossing midnight mid-game respects the start date`() {
        // docs/RULES.md: «If the day changes during a game the start date
        // is respected». The session started on day one keeps its date
        // and its identity when the injected clock moves to day two; the
        // moves keep flowing into the same session.
        val campaign = realCampaign()
        val dayOne = LocalDate.ofEpochDay(0)
        val dayTwo = LocalDate.ofEpochDay(1)
        var today = dayOne
        val viewModel = GameViewModel(CountingSeedSource(0L), todayProvider = { today })

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        val firstSeed = viewModel.state.value.deal.seed
        assertEquals(dayOne, viewModel.state.value.challengeDate)

        // One accepted move that does not end the challenge: the pair
        // at row 4 closes no line (the goal of L01 is one line), so the
        // session stays playing; then midnight crosses.
        val first = viewModel.submit(
            GameIntent.Place(slot = 0, anchor = Anchor(4, 0)),
        )
        assertTrue("the first move must be accepted but got $first", first is PlayResult.Accepted)
        today = dayTwo
        val state = viewModel.state.value
        assertEquals("the start date survives midnight", dayOne, state.challengeDate)
        assertEquals(firstSeed, state.deal.seed)
        assertEquals(1L, state.turn)

        // A further move after midnight still belongs to the day-one
        // session: the square at (2, 2) closes no line either.
        val second = viewModel.submit(
            GameIntent.Place(slot = 1, anchor = Anchor(2, 2)),
        )
        assertTrue("the post-midnight move must be accepted but got $second", second is PlayResult.Accepted)
        assertEquals(dayOne, viewModel.state.value.challengeDate)
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        assertEquals(2L, viewModel.state.value.turn)
    }

    @Test
    fun `when the challenge ends the daily entry offers the current day`() {
        // docs/RULES.md: «When it ends the current challenge is
        // offered». After the day-one challenge is won, starting Daily
        // on day two publishes the session of day two: different
        // identity, different date, playing again.
        val campaign = realCampaign()
        val dayOne = LocalDate.ofEpochDay(0)
        val dayTwo = LocalDate.ofEpochDay(1)
        var today = dayOne
        val viewModel = GameViewModel(CountingSeedSource(0L), todayProvider = { today })

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        winTheDailyOfToday(viewModel)
        assertEquals(GamePhase.WON, viewModel.state.value.phase)

        today = dayTwo
        assertTrue(viewModel.startDaily(campaign, campaign.version))
        val state = viewModel.state.value
        assertEquals(GameMode.DAILY, state.mode)
        assertEquals(GamePhase.PLAYING, state.phase)
        assertEquals(dayTwo, state.challengeDate)
        assertNotEquals(
            "the new day is a new challenge with its own identity",
            dailySessionId(campaign.version, campaign.levels[dailyLevelIndex(dayOne.toEpochDay())].id, dayOne.toEpochDay()),
            state.deal.seed,
        )

        // Starting again on the very same day resumes the playing
        // session instead of recreating it (the pause contract).
        val seed = state.deal.seed
        assertTrue(viewModel.startDaily(campaign, campaign.version))
        assertEquals(seed, viewModel.state.value.deal.seed)
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
    }

    @Test
    fun `a saved daily session survives midnight and resumes with its stored date`() {
        // The save/restore journey of T19: a daily session saved on day
        // one is offered after midnight and [GameViewModel.resumeDaily]
        // restores it with the stored date (the clock says day two).
        val campaign = realCampaign()
        val dayOne = LocalDate.ofEpochDay(0)
        val dayTwo = LocalDate.ofEpochDay(1)
        val savedState = newDailyGame(campaign, campaign.version, dayOne)
        val document = SaveDocument.fromEngine(savedState)
        val validation = SaveValidator.validate(document)
        assertTrue("the daily document must be valid but got $validation",
            validation is SaveValidation.Success)

        val store = FakeSaveStore()
        store.loadResult = LoadResult.Success((validation as SaveValidation.Success).save)
        val dispatcher = TestDispatcher()
        val scope = newScope(dispatcher)
        val viewModel = GameViewModel(
            CountingSeedSource(0L),
            saveStore = store,
            scope = scope,
            todayProvider = { dayTwo },
        )
        dispatcher.runCurrent() // the load lands after midnight

        // The «Continue» offer carries the stored date, not the clock.
        val offer = viewModel.savedSessions.value.daily
        assertEquals("L01", offer?.levelId)
        assertEquals(dayOne.toString(), offer?.challengeDate)

        assertTrue(viewModel.resumeDaily(campaign))
        val state = viewModel.state.value
        assertEquals(GameMode.DAILY, state.mode)
        assertEquals(GamePhase.PLAYING, state.phase)
        assertEquals("the restored session keeps its start date", dayOne, state.challengeDate)
        assertEquals(savedState.deal.seed, state.deal.seed)
        assertEquals(savedState.board, state.board)
        assertEquals(savedState.turn, state.turn)

        // The next accepted move is saved with the stored date: the date
        // is data on the disk, never a clock reading (schema v3).
        place(viewModel, 0)
        dispatcher.runCurrent() // the writer drains
        val written = store.saves.lastOrNull()
        assertEquals("the written document must keep the day-one date", dayOne.toString(),
            requireNotNull(written?.dailySession)?.challengeDate)
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, requireNotNull(written).schemaVersion)
    }

    @Test
    fun `two time zones on the same instant resolve different daily levels`() {
        // The task's time-zone criterion: the same instant is two dates
        // in two zones, and the level of the day follows the local date
        // of the injected zone (the engine never reads a clock).
        val instant = Instant.parse("2025-06-15T23:30:00Z")
        val utc = instant.atZone(ZoneId.of("UTC")).toLocalDate()
        val kiritimati = instant.atZone(ZoneId.of("Pacific/Kiritimati")).toLocalDate()
        assertEquals(LocalDate.of(2025, 6, 15), utc)
        assertEquals(LocalDate.of(2025, 6, 16), kiritimati)

        val utcIndex = dailyLevelIndex(utc.toEpochDay())
        val kiritimatiIndex = dailyLevelIndex(kiritimati.toEpochDay())
        assertNotEquals(
            "consecutive local dates resolve different cycle positions",
            utcIndex,
            kiritimatiIndex,
        )

        // The seam mapping: the ViewModel picks the level of the local
        // date of each zone for the same instant.
        val campaign = realCampaign()
        val byUtc = GameViewModel(CountingSeedSource(0L), todayProvider = { utc })
        val byKiritimati = GameViewModel(CountingSeedSource(0L), todayProvider = { kiritimati })
        assertTrue(byUtc.startDaily(campaign, campaign.version))
        assertTrue(byKiritimati.startDaily(campaign, campaign.version))
        assertEquals(
            campaign.levels[utcIndex].id,
            byUtc.state.value.campaign?.levelId,
        )
        assertEquals(
            campaign.levels[kiritimatiIndex].id,
            byKiritimati.state.value.campaign?.levelId,
        )
        assertNotEquals(
            "the two zones play different levels on the same instant",
            byUtc.state.value.campaign?.levelId,
            byKiritimati.state.value.campaign?.levelId,
        )
    }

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