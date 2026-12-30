package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveOutcome
import dev.javiyt.blockgridrivals.app.save.SaveSchema
import dev.javiyt.blockgridrivals.app.save.SaveValidation
import dev.javiyt.blockgridrivals.app.save.SaveValidator
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import java.io.File
import java.time.LocalDate
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reward orchestration of docs/tasks/T20.md (issue #20), headless and
 * fully deterministic against the real packaged campaign (reproducible
 * data, norm of AGENTS.md): the clock is injected through
 * [GameViewModel.todayProvider], so the tests never read the system
 * clock. The criteria:
 *
 * - AC-1: two daily victories on the same day stamp once; a skipped day
 *   preserves the prior stamps; the stamp date is the event date
 *   ([GameState.challengeDate]), never a clock reading — a clock
 *   rewind, a midnight crossing nor a restart cannot move, duplicate
 *   nor lose the stamp.
 * - AC-3: the stamp is written in the same save transaction as the
 *   victory; an immediate close after the win loses nothing, and
 *   reopening twice over the same store is idempotent (union/max
 *   merge).
 * - AC-4: daily victories unlock no level and change no Free record,
 *   and campaign victories stamp nothing.
 *
 * Determinism: [TestDispatcher] is the hand-rolled stand-in of
 * `kotlinx-coroutines-test` (T18 precedent: the dependency is not
 * added). No test is disabled.
 */
class GameViewModelRewardsTest {

    /** Fixed seed source (the T08 AC-3 convention). */
    private class CountingSeedSource(private val seed: Long) : SeedSource {
        override fun nextSeed(): Long = seed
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
     * The reproducible victory of the mirrored L01 (the reference case
     * of docs/RULES.md): the pair at the mirrored anchor (0, 0) closes
     * the mirrored top row with the same 14 points. The day 1970-01-01
     * (epochDay 0) picks L01.
     */
    private fun winTheDailyOfToday(viewModel: GameViewModel) {
        val result = viewModel.submit(
            GameIntent.Place(slot = 0, anchor = Anchor(0, 0)),
        )
        assertTrue("the mirrored reference move must be accepted but got $result",
            result is PlayResult.Accepted)
        assertEquals(GamePhase.WON, viewModel.state.value.phase)
    }

    @Test
    fun `two daily victories on the same day stamp once`() {
        // AC-1: one stamp per date — winning the same day twice (two
        // sessions of the same day) adds one stamp, never two.
        val campaign = realCampaign()
        val dailyDate = LocalDate.ofEpochDay(0)
        val stampStore = StampStore()
        val viewModel = GameViewModel(
            CountingSeedSource(0L),
            stampStore = stampStore,
            todayProvider = { dailyDate },
        )

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        winTheDailyOfToday(viewModel)
        assertEquals(listOf(0L), stampStore.stamps.value)

        // The same day offers a fresh session; winning it again must
        // not add a second stamp for the date.
        assertTrue(viewModel.startDaily(campaign, campaign.version))
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        winTheDailyOfToday(viewModel)
        assertEquals("two victories on one day stamp once", listOf(0L), stampStore.stamps.value)
    }

    @Test
    fun `a skipped day preserves the prior stamps`() {
        // AC-1: no penalty for missing a day — the calendar keeps the
        // prior stamp when the clock moves past an unstamped day. The
        // victory uses the reference day (epochDay 0, the mirrored
        // L01); the skip lands on an unstamped day the test only
        // starts (no victory scripted for it).
        val campaign = realCampaign()
        val dayOne = LocalDate.ofEpochDay(0)
        var today = dayOne
        val stampStore = StampStore()
        val viewModel = GameViewModel(
            CountingSeedSource(0L),
            stampStore = stampStore,
            todayProvider = { today },
        )

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        winTheDailyOfToday(viewModel)
        assertEquals(listOf(0L), stampStore.stamps.value)

        // The clock moves two days ahead: day 1 is skipped and the
        // prior stamp survives untouched.
        today = dayOne.plusDays(2)
        assertTrue(viewModel.startDaily(campaign, campaign.version))
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        assertEquals(today, viewModel.state.value.challengeDate)
        assertEquals(
            "a skipped day preserves the prior stamps",
            listOf(0L),
            stampStore.stamps.value,
        )
    }

    @Test
    fun `the stamp is the event date, not the clock`() {
        // AC-1 clock-rewind safety: the session started on day one
        // stamps the date of the event, even when the clock has moved
        // to day two before the victory (a restart keeps the start
        // date, T19).
        val campaign = realCampaign()
        val dayOne = LocalDate.ofEpochDay(0)
        var today = dayOne
        val stampStore = StampStore()
        val viewModel = GameViewModel(
            CountingSeedSource(0L),
            stampStore = stampStore,
            todayProvider = { today },
        )

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        assertEquals(dayOne, viewModel.state.value.challengeDate)

        // The clock crosses midnight before the victory; the restart
        // recreates the day-one session (the start date is remembered).
        today = dayOne.plusDays(1)
        viewModel.restart()
        assertEquals(dayOne, viewModel.state.value.challengeDate)

        winTheDailyOfToday(viewModel)
        assertEquals(
            "the stamp is the event date, not the clock",
            listOf(dayOne.toEpochDay()),
            stampStore.stamps.value,
        )
    }

    @Test
    fun `a clock rewind neither duplicates nor loses the stamp`() {
        // AC-1: a clock that moves backwards (a rewind) cannot move,
        // duplicate nor lose the stamp — the day after the win keeps
        // its stamp and the rewind day stays unstamped.
        val campaign = realCampaign()
        val dailyDate = LocalDate.ofEpochDay(0)
        var today = dailyDate
        val stampStore = StampStore()
        val viewModel = GameViewModel(
            CountingSeedSource(0L),
            stampStore = stampStore,
            todayProvider = { today },
        )

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        winTheDailyOfToday(viewModel)
        assertEquals(listOf(0L), stampStore.stamps.value)

        // The clock rewinds one day before the win: the stamp stays on
        // the event date and the rewind day carries none.
        today = dailyDate.minusDays(1)
        assertEquals(listOf(0L), stampStore.stamps.value)
        assertTrue(viewModel.startDaily(campaign, campaign.version))
        assertEquals(today, viewModel.state.value.challengeDate)
        assertEquals(
            "a rewind cannot move the stamp",
            listOf(0L),
            stampStore.stamps.value,
        )
    }

    @Test
    fun `the daily win stamps in the same save transaction and reopening is idempotent`() {
        // AC-3: the stamp rides the same document as the victory — the
        // save after the winning move already carries the stamp; an
        // immediate close loses nothing; reopening twice over the same
        // store restores the same calendar (union/max merge).
        val campaign = realCampaign()
        val dailyDate = LocalDate.ofEpochDay(0)
        val stampStore = StampStore()
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val scope = newScope(dispatcher)
        val viewModel = GameViewModel(
            CountingSeedSource(0L),
            stampStore = stampStore,
            saveStore = store,
            scope = scope,
            todayProvider = { dailyDate },
        )
        dispatcher.runCurrent() // the load lands: nothing on disk yet

        assertTrue(viewModel.startDaily(campaign, campaign.version))
        winTheDailyOfToday(viewModel)
        dispatcher.runCurrent() // the writer drains

        val written = requireNotNull(store.saves.lastOrNull())
        assertEquals(
            "the victory document must carry the stamp in the same transaction",
            listOf(0L),
            written.stamps,
        )
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, written.schemaVersion)
        assertNotNull("the daily slot carries the won session", written.dailySession)
        // AC-4: the daily win unlocks nothing and grows no record.
        assertTrue("the daily win must not unlock levels", written.unlocks.isEmpty())
        assertEquals(0L, written.record)

        // Process death: reopen twice over the same store — the stamp
        // survives and the union is idempotent.
        val validation = SaveValidator.validate(written)
        assertTrue("the written document must be valid but got $validation",
            validation is SaveValidation.Success)
        store.loadResult = LoadResult.Success((validation as SaveValidation.Success).save)

        val firstStore = StampStore()
        val first = GameViewModel(
            CountingSeedSource(0L),
            stampStore = firstStore,
            saveStore = store,
            scope = scope,
            todayProvider = { dailyDate },
        )
        dispatcher.runCurrent()
        assertEquals(listOf(0L), firstStore.stamps.value)

        val secondStore = StampStore()
        val second = GameViewModel(
            CountingSeedSource(0L),
            stampStore = secondStore,
            saveStore = store,
            scope = scope,
            todayProvider = { dailyDate },
        )
        dispatcher.runCurrent()
        assertEquals("reopening twice is idempotent", listOf(0L), secondStore.stamps.value)
    }

    @Test
    fun `a campaign victory stamps nothing`() {
        // AC-4: the stamps are daily-only data — a campaign victory
        // records the level and grows its best score, never the
        // calendar.
        val campaign = realCampaign()
        val stampStore = StampStore()
        val progressStore = CampaignProgressStore(campaign.levels.map { it.id })
        val viewModel = GameViewModel(
            CountingSeedSource(0L),
            progressStore,
            stampStore,
            todayProvider = { LocalDate.ofEpochDay(0) },
        )

        assertTrue(viewModel.startCampaign(campaign.levels[0], campaign.version))
        val result = viewModel.submit(
            GameIntent.Place(slot = 0, anchor = Anchor(0, 6)),
        )
        assertTrue("the campaign reference move must be accepted", result is PlayResult.Accepted)
        assertEquals(GamePhase.WON, viewModel.state.value.phase)
        assertEquals(14L, progressStore.progress.value.getValue("L01").bestScore)
        assertTrue("a campaign victory must not stamp the calendar", stampStore.stamps.value.isEmpty())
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