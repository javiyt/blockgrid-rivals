package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore
import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveOutcome
import dev.javiyt.blockgridrivals.app.save.SaveSchema
import dev.javiyt.blockgridrivals.app.save.SaveState
import dev.javiyt.blockgridrivals.app.save.SaveValidation
import dev.javiyt.blockgridrivals.app.save.SaveValidator
import dev.javiyt.blockgridrivals.app.save.SaveWriter
import dev.javiyt.blockgridrivals.app.save.SavedLevelProgress
import dev.javiyt.blockgridrivals.app.save.SavedSession
import dev.javiyt.blockgridrivals.app.save.ValidatedSave
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Save orchestration criteria of docs/tasks/T18.md (issue #18) at the
 * ViewModel layer, headless and fully deterministic:
 *
 * - AC-1: a brand-new ViewModel over the same store restores the board,
 *   the streak, the turn, the points, the tray and the generator state
 *   (the process-death simulation); the real `DataStoreGameSaveStore`
 *   over a `TemporaryFolder` drives the headline case.
 * - AC-2/AC-3/AC-6: one document per accepted move carries the session
 *   and the record of the same transaction; the revision grows
 *   monotonically and a stale write is dropped; a refused write keeps
 *   the snapshot and `retrySave()` rewrites it without replaying the
 *   game action; the Free record only grows and survives `restart()`.
 * - AC-4/AC-5/AC-7/AC-8: one session per mode, the discard journey,
 *   the «Continue» offers per mode, the generation guard against late
 *   loads, the corrupted explanation with its explicit reset and the
 *   future version that keeps the write block.
 *
 * Determinism (§8 risk 2 of the plan): `kotlinx-coroutines-test` is not
 * a dependency and T18 adds none, so [TestDispatcher] is the hand-rolled
 * stand-in for `runTest` — nothing runs until [TestDispatcher.runCurrent]
 * drains the queue, there are no real delays, and the fake store is
 * programmable (latency, failures, future versions). The `ViewModelProvider`
 * recreation pattern of `GameViewModelTest` cannot be used here: the
 * `Factory` resolves without an injected scope and `viewModelScope`
 * needs the Android Main dispatcher, absent from plain JVM tests; a new
 * ViewModel over the same store is the process-death equivalent the AC
 * asks for. No test is disabled.
 */
class GameViewModelSaveTest {

    @Rule
    @JvmField
    val temporaryFolder = TemporaryFolder()

    /**
     * Deterministic dispatcher: every coroutine resumption is queued and
     * only runs inside [runCurrent], which also drains work queued while
     * draining (a writer resumption that publishes a state the collector
     * forwards, for example). The role `kotlinx-coroutines-test` plays,
     * without adding the dependency.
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

    /** Fixed seed source (the T08 AC-3 convention): seed 0, counted. */
    private class FixedSeedSource(private val seed: Long) : SeedSource {
        var requestCount = 0
            private set

        override fun nextSeed(): Long {
            requestCount++
            return seed
        }
    }

    /**
     * Programmable [GameSaveStore]: records the documents that reached
     * the «disk» in arrival order, reports a programmed [loadResult],
     * fails the next write on demand, can emulate a future-version file
     * that blocks overwrites, and — like the real store — never writes a
     * document a later load would reject.
     */
    private class FakeSaveStore : GameSaveStore {
        val saves = mutableListOf<SaveDocument>()
        var loadResult: LoadResult = LoadResult.Absent
        var failNextSave = false
        var futureStoredVersion: Int? = null

        override suspend fun save(document: SaveDocument): SaveOutcome {
            futureStoredVersion?.let { version ->
                return SaveOutcome.Rejected(
                    "stored schema version $version is newer than supported " +
                        "${SaveSchema.SUPPORTED_SCHEMA_VERSION}; the file is preserved",
                )
            }
            if (failNextSave) {
                failNextSave = false
                return SaveOutcome.IoError(IOException("simulated write failure"))
            }
            // Self-consistent store, like the real one.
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

    /**
     * The real [DataStoreGameSaveStore] driven synchronously on the
     * caller's thread: the nested [runBlocking] completes the DataStore
     * exchange inside the deterministic drain, so the ViewModel tests
     * never race the file IO (the plan's «store real sobre
     * `TemporaryFolder`» without real delays, §8 risk 2).
     */
    private class SynchronousSaveStore(
        private val delegate: DataStoreGameSaveStore,
    ) : GameSaveStore {
        override suspend fun save(document: SaveDocument): SaveOutcome =
            runBlocking { delegate.save(document) }

        override suspend fun load(): LoadResult = runBlocking { delegate.load() }
    }

    /** A fresh deterministic scope for one ViewModel. */
    private fun newScope(dispatcher: TestDispatcher): CoroutineScope =
        CoroutineScope(dispatcher + Job())

    /** The validated form of [document]; fails the test if it is not valid. */
    private fun validated(document: SaveDocument): ValidatedSave {
        val result = SaveValidator.validate(document)
        assertTrue("expected Success but got $result", result is SaveValidation.Success)
        return (result as SaveValidation.Success).save
    }

    /**
     * Plays tray slot [slot] through the ViewModel at the first anchor
     * the pure engine accepts (the scan the serializer tests use): the
     * probe guarantees the submit is accepted without hardcoding anchors.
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

    @Test
    fun `a new process restores the board streak turn tray and deal state from the real store`() {
        // AC-1: the real DataStoreGameSaveStore over a TemporaryFolder;
        // the second ViewModel is the new process over the same store.
        val store = SynchronousSaveStore(DataStoreGameSaveStore(temporaryFolder.root))
        val dispatcher = TestDispatcher()
        val scope = newScope(dispatcher)

        val first = GameViewModel(FixedSeedSource(0L), saveStore = store, scope = scope)
        dispatcher.runCurrent() // the load reports Absent
        repeat(3) { slot -> place(first, slot) }
        dispatcher.runCurrent() // the writer drains: three documents on disk
        assertEquals(SaveState.Saved(3L), first.saveState.value)

        val finalState = first.state.value
        assertEquals(3L, finalState.turn)

        // Process death: a brand-new ViewModel over the same store.
        val second = GameViewModel(FixedSeedSource(0L), saveStore = store, scope = scope)
        dispatcher.runCurrent() // the load lands
        assertTrue(second.savedSessions.value.canContinueFree)
        assertTrue(second.resumeFree())

        val restored = second.state.value
        assertEquals(finalState.board, restored.board)
        assertEquals(finalState.streak, restored.streak)
        assertEquals(finalState.turn, restored.turn)
        assertEquals(finalState.points, restored.points)
        assertEquals(finalState.deal.tray, restored.deal.tray)
        assertEquals(finalState.deal.state, restored.deal.state)
        assertEquals(finalState, restored)
        assertEquals(first.record.value, second.record.value)

        // The revision counter is seeded from the loaded document: the
        // next save is newer than anything already on disk (AC-3).
        place(second, 0)
        dispatcher.runCurrent()
        assertEquals(SaveState.Saved(4L), second.saveState.value)
    }

    @Test
    fun `every accepted move saves one document carrying the session and the record`() {
        // AC-1/AC-2/AC-3 (D3): the save transaction runs inside the
        // move's lock — one document per accepted move with the session
        // of the mode and the record of the same transaction.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        place(viewModel, 0)
        dispatcher.runCurrent()
        assertEquals(1, store.saves.size)
        val first = store.saves[0]
        assertEquals(1L, first.revision)
        assertEquals(SavedSession.fromEngine(viewModel.state.value), first.freeSession)
        assertEquals(viewModel.state.value.points, first.record)

        place(viewModel, 1)
        place(viewModel, 2)
        dispatcher.runCurrent()
        assertEquals(3, store.saves.size)
        assertEquals(listOf(1L, 2L, 3L), store.saves.map { it.revision })
        assertEquals(3L, requireNotNull(store.saves[2].freeSession).turn)
        assertEquals(viewModel.record.value, store.saves[2].record)
    }

    @Test
    fun `a rejected move saves nothing`() {
        // The engine rejects an invalid slot without spending piece, turn
        // or draw (docs/RULES.md step 1): no state, no save transaction.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        val result = viewModel.submit(GameIntent.Place(slot = 9, anchor = Anchor(0, 0)))
        assertTrue(result is PlayResult.Rejected)

        dispatcher.runCurrent()
        assertEquals(0, store.saves.size)
        assertEquals(SaveState.Idle, viewModel.saveState.value)
    }

    @Test
    fun `a refused write keeps the snapshot and retry rewrites it without replaying`() {
        // AC-3/D7: a refused write publishes SaveState.Failed and retains
        // the document; retrySave() re-enqueues that snapshot — the game
        // state is untouched, the record is not doubled and the game
        // action is never replayed.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        store.failNextSave = true
        place(viewModel, 0)
        dispatcher.runCurrent()
        assertTrue(
            "the failed write must be published: ${viewModel.saveState.value}",
            viewModel.saveState.value is SaveState.Failed,
        )
        assertEquals(0, store.saves.size)
        val stateAfterFailure = viewModel.state.value
        val recordAfterFailure = viewModel.record.value
        assertEquals(1L, stateAfterFailure.turn)

        // The retry: same snapshot, no new game action.
        store.failNextSave = false
        viewModel.retrySave()
        dispatcher.runCurrent()
        assertEquals(1, store.saves.size)
        assertEquals(1L, store.saves[0].revision)
        assertEquals(
            SavedSession.fromEngine(stateAfterFailure),
            store.saves[0].freeSession,
        )
        assertEquals(stateAfterFailure, viewModel.state.value)
        assertEquals(recordAfterFailure, viewModel.record.value)
        assertEquals(SaveState.Saved(1L), viewModel.saveState.value)
    }

    @Test
    fun `a newer revision wins and a refused write never regresses the file`() {
        // AC-3/D2 at the ViewModel level: when a refused revision is
        // superseded by a newer accepted move, the file keeps the newest
        // document — the refused snapshot can never write over it.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        store.failNextSave = true
        place(viewModel, 0) // revision 1 fails
        dispatcher.runCurrent()
        store.failNextSave = false
        place(viewModel, 1) // revision 2 succeeds
        dispatcher.runCurrent()
        assertEquals(SaveState.Saved(2L), viewModel.saveState.value)
        assertEquals(listOf(2L), store.saves.map { it.revision })

        // The file holds the newest revision and nothing else.
        viewModel.retrySave()
        dispatcher.runCurrent()
        assertEquals(listOf(2L), store.saves.map { it.revision })
        assertEquals(SaveState.Saved(2L), viewModel.saveState.value)
    }

    @Test
    fun `the free record only grows and survives restart`() {
        // AC-2/AC-6: the record is app-level data — it grows with the
        // points of the Free session, survives a full reset and is never
        // lowered by a weaker session. It grows even without a store, so
        // the end panel always shows it.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()
        repeat(3) { slot -> place(viewModel, slot) }
        dispatcher.runCurrent()
        val record = viewModel.record.value
        assertTrue("the record must grow with the points", record > 0)
        assertEquals(viewModel.state.value.points, record)

        viewModel.restart()
        assertEquals("the record survives the restart", record, viewModel.record.value)
        assertEquals(0L, viewModel.state.value.points)

        // A fresh session below the record does not lower it.
        place(viewModel, 0)
        dispatcher.runCurrent()
        assertEquals(record, viewModel.record.value)

        // Without a store there is no writer, but the record still grows.
        val headless = GameViewModel(FixedSeedSource(0L))
        place(headless, 0)
        place(headless, 1)
        assertEquals(headless.state.value.points, headless.record.value)
    }

    @Test
    fun `a won campaign session is saved but never offered as continue`() {
        // AC-2: a finished session is not a pause. The document keeps the
        // terminal slot (it is data), but no «Continue» offer exists —
        // in this process or in a new one — while the victory merges into
        // a fresh progress store.
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val progressStore = CampaignProgressStore(campaign.levels.map { it.id })
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val scope = newScope(dispatcher)
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            progressStore,
            saveStore = store,
            scope = scope,
        )
        dispatcher.runCurrent()
        assertTrue(viewModel.startCampaign(level, campaign.version))

        // docs/RULES.md reference case: piece A (pair) at G1 (0, 6)
        // closes the top row and wins L01 in one turn, adding 14.
        val result = viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertTrue(result is PlayResult.Accepted)
        dispatcher.runCurrent()

        val won = store.saves.single()
        assertEquals(GamePhase.WON, requireNotNull(won.campaignSession).phase)
        assertEquals(EndReason.VICTORY, won.campaignSession?.endReason)
        assertNull("a won session is not a pause", viewModel.savedSessions.value.campaign)

        // A new process does not offer it either, but the victory merges.
        store.loadResult = LoadResult.Success(validated(won))
        val freshProgress = CampaignProgressStore(campaign.levels.map { it.id })
        val second = GameViewModel(
            FixedSeedSource(0L),
            freshProgress,
            saveStore = store,
            scope = scope,
        )
        dispatcher.runCurrent()
        assertNull(second.savedSessions.value.campaign)
        assertFalse(second.resumeCampaign(level))
        val l01 = freshProgress.progress.value.getValue("L01")
        assertTrue(l01.completed)
        assertEquals(14L, l01.bestScore)
    }

    @Test
    fun `one session per mode, both slots survive and are offered independently`() {
        // AC-4/AC-7: a campaign move preserves the Free slot; a new
        // process offers both sessions independently and each resumes
        // its own mode.
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        val progressStore = CampaignProgressStore(campaign.levels.map { it.id })
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            progressStore,
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        place(viewModel, 0) // a Free move
        dispatcher.runCurrent()
        val freeDoc = store.saves.single()
        assertNotNull(freeDoc.freeSession)
        assertNull(freeDoc.campaignSession)

        // Entering the campaign keeps the Free slot (one session per mode).
        assertTrue(viewModel.startCampaign(level, campaign.version))
        // A safe move: the 2x2 square (piece id 7) at (1, 0) touches
        // neither of the two empty cells of row 0 — L01's goal is that
        // single line, so the probe's first anchor would win the level
        // and a WON session is not a pause (AC-2). The engine probe
        // guarantees the anchor is legal.
        val safeAnchor = Anchor(1, 0)
        val campaignState = viewModel.state.value
        val probe = play(
            campaignState,
            PlayAction(campaignState.deal.seed, campaignState.turn, 1, safeAnchor),
        )
        assertTrue("the safe anchor must be accepted by the engine", probe is PlayResult.Accepted)
        val move = viewModel.submit(GameIntent.Place(slot = 1, anchor = safeAnchor))
        assertTrue(move is PlayResult.Accepted)
        assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        dispatcher.runCurrent()
        val both = store.saves[1]
        assertEquals("the campaign move must preserve the Free slot", freeDoc.freeSession, both.freeSession)
        assertEquals("L01", requireNotNull(both.campaignSession).campaign?.levelId)
        assertEquals(2L, both.revision)

        // A new process offers both sessions independently.
        val validatedBoth = validated(both)
        assertNotNull("campaignState must be restored", validatedBoth.campaignState)
        assertEquals(GamePhase.PLAYING, validatedBoth.campaignState?.phase)
        assertNotNull("campaign progress must survive", validatedBoth.campaignState?.campaign)
        store.loadResult = LoadResult.Success(validatedBoth)
        val freshProgress = CampaignProgressStore(campaign.levels.map { it.id })
        val second = GameViewModel(
            FixedSeedSource(0L),
            freshProgress,
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()
        assertTrue(second.savedSessions.value.canContinueFree)
        assertEquals(CampaignResume("L01", campaign.version), second.savedSessions.value.campaign)
        assertTrue(second.resumeFree())
        assertEquals(GameMode.FREE, second.state.value.mode)
        assertTrue(second.resumeCampaign(level))
        assertEquals(GameMode.CAMPAIGN, second.state.value.mode)
        assertEquals(1L, second.state.value.turn)
    }

    @Test
    fun `discard removes the slot and is a no-op when it is empty`() {
        // AC-5: the confirmed «New game» discards the saved session — a
        // document without that slot, stamped with the next revision.
        // Cancelling never reaches here (the dialog is view state, D5).
        var state = newGame(0L)
        val probe = play(state, PlayAction(state.deal.seed, state.turn, 0, Anchor(0, 0)))
        assertTrue(probe is PlayResult.Accepted)
        state = (probe as PlayResult.Accepted).state
        val document = SaveDocument.fromEngine(state).copy(revision = 2L, record = 9L)

        val store = FakeSaveStore()
        store.loadResult = LoadResult.Success(validated(document))
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()
        assertTrue(viewModel.savedSessions.value.canContinueFree)

        viewModel.discardSave(GameMode.FREE)
        dispatcher.runCurrent()
        val discarded = store.saves.single()
        assertNull(discarded.freeSession)
        assertEquals("the counter is seeded from the loaded revision", 3L, discarded.revision)
        assertEquals("the record is document-level data", 9L, discarded.record)
        assertFalse(viewModel.savedSessions.value.canContinueFree)

        // The Home «New game» journey continues with a brand-new session.
        viewModel.startFree(forceNew = true)
        assertEquals(0L, viewModel.state.value.turn)

        // A discard with no slot writes nothing.
        viewModel.discardSave(GameMode.CAMPAIGN)
        dispatcher.runCurrent()
        assertEquals(1, store.saves.size)
    }

    @Test
    fun `a late load never overwrites a session the user started`() {
        // D8: the generation guard. The user enters Free (or restarts)
        // before the load lands: the sessions are dropped, while the
        // progress — app-level data — still merges.
        var state = newGame(0L)
        val probe = play(state, PlayAction(state.deal.seed, state.turn, 0, Anchor(0, 0)))
        assertTrue(probe is PlayResult.Accepted)
        state = (probe as PlayResult.Accepted).state
        val document = SaveDocument.fromEngine(state).copy(revision = 5L, record = 49L)

        val store = FakeSaveStore()
        store.loadResult = LoadResult.Success(validated(document))
        val dispatcher = TestDispatcher()

        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        // The user enters Free before the load lands.
        viewModel.startFree()
        dispatcher.runCurrent() // the load lands with a stale generation
        assertFalse(
            "the loaded session must be dropped",
            viewModel.savedSessions.value.canContinueFree,
        )
        assertEquals(0L, viewModel.state.value.turn) // the user's session is untouched
        assertEquals(49L, viewModel.record.value) // progress merges unconditionally

        // The same guard protects restart.
        val second = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        second.restart()
        dispatcher.runCurrent()
        assertFalse(second.savedSessions.value.canContinueFree)
        assertEquals(49L, second.record.value)
    }

    @Test
    fun `a corrupted save is explained and an explicit reset enables the next save`() {
        // AC-8: the damaged load publishes a Corrupted issue (the store
        // already replaced the file on read, T17 AC-2); the reset
        // acknowledges it and the next save works silently.
        val store = FakeSaveStore()
        store.loadResult = LoadResult.Corrupted("simulated damage")
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        val issue = viewModel.saveIssue.value
        assertTrue("expected Corrupted but got $issue", issue is SaveIssue.Corrupted)
        assertEquals("simulated damage", (issue as SaveIssue.Corrupted).detail)
        assertFalse(viewModel.savedSessions.value.canContinueFree)

        viewModel.resetCorruptedSave()
        assertNull(viewModel.saveIssue.value)

        place(viewModel, 0)
        dispatcher.runCurrent()
        assertEquals(1, store.saves.size)
        assertEquals(SaveState.Saved(1L), viewModel.saveState.value)
    }

    @Test
    fun `a future version is never offered, never reset and keeps the write block`() {
        // AC-8: a newer build's file is preserved — the issue explains
        // it, only a reset of the corrupted kind is offered, and writes
        // stay blocked until the cause changes. The future version is
        // computed from the supported schema (T20 bumped it to v4), so
        // the test keeps its meaning across format bumps.
        val future = SaveSchema.SUPPORTED_SCHEMA_VERSION + 1
        val store = FakeSaveStore()
        store.loadResult = LoadResult.FutureVersion(future)
        store.futureStoredVersion = future
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        assertEquals(SaveIssue.FutureVersion(future), viewModel.saveIssue.value)
        assertFalse(viewModel.savedSessions.value.canContinueFree)

        // The future issue is not resettable: it describes a condition
        // that persists until the cause changes.
        viewModel.resetCorruptedSave()
        assertEquals(SaveIssue.FutureVersion(future), viewModel.saveIssue.value)

        // The write is refused: the newer file survives untouched.
        place(viewModel, 0)
        dispatcher.runCurrent()
        assertTrue(
            "the write must stay blocked: ${viewModel.saveState.value}",
            viewModel.saveState.value is SaveState.Failed,
        )
        assertEquals(0, store.saves.size)
    }

    @Test
    fun `loaded progress merges into a fresh campaign store`() {
        // AC-4: the unlocks of the loaded document restore idempotently
        // into a fresh progress store; unknown content is ignored.
        val document = SaveDocument.fromEngine(newGame(0L)).copy(
            unlocks = listOf(
                SavedLevelProgress("L01", completed = true, bestScore = 16L),
                SavedLevelProgress("L99", completed = true, bestScore = 5L),
            ),
        )
        val store = FakeSaveStore()
        store.loadResult = LoadResult.Success(validated(document))
        val progressStore = CampaignProgressStore(listOf("L01", "L02", "L03"))
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            progressStore,
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        val l01 = progressStore.progress.value.getValue("L01")
        assertTrue(l01.completed)
        assertEquals(16L, l01.bestScore)
        assertTrue("the successor opens with the completed level", progressStore.isUnlocked("L02"))
        assertFalse("unknown content is ignored", progressStore.progress.value.containsKey("L99"))
        assertTrue(viewModel.savedSessions.value.canContinueFree)
    }

    @Test
    fun `the writer keeps the arrival order and drops stale revisions`() {
        // D2 at the writer level: one consumer, FIFO arrival, and a
        // revision guard — a document at or below the last written
        // revision never touches the file.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val writer = SaveWriter(store, newScope(dispatcher))
        val base = SaveDocument.fromEngine(newGame(0L))

        writer.enqueue(base.copy(revision = 1L))
        writer.enqueue(base.copy(revision = 2L))
        writer.enqueue(base.copy(revision = 3L))
        dispatcher.runCurrent()
        assertEquals(listOf(1L, 2L, 3L), store.saves.map { it.revision })
        assertEquals(SaveState.Saved(3L), writer.state.value)

        // An out-of-order document is stale: its revision is at or below
        // the last written one, so it is dropped and never touches the
        // file (the revision is compared before writing, D2).
        writer.enqueue(base.copy(revision = 2L))
        dispatcher.runCurrent()
        assertEquals(listOf(1L, 2L, 3L), store.saves.map { it.revision })
        assertEquals(SaveState.Saved(3L), writer.state.value)
    }

    @Test
    fun `the writer retains a refused document and retry rewrites it idempotently`() {
        // AC-3/D2 at the writer level: a refused write keeps the snapshot
        // and publishes Failed; retrySave() re-enqueues that same
        // document (never a new game action) and a second retry is a
        // no-op because the retained snapshot is cleared on success.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val writer = SaveWriter(store, newScope(dispatcher))
        val base = SaveDocument.fromEngine(newGame(0L))

        store.failNextSave = true
        writer.enqueue(base.copy(revision = 1L))
        dispatcher.runCurrent()
        assertEquals(SaveState.Failed("simulated write failure"), writer.state.value)
        assertEquals(0, store.saves.size)

        store.failNextSave = false
        writer.retrySave()
        dispatcher.runCurrent()
        assertEquals(1, store.saves.size)
        assertEquals(1L, store.saves[0].revision)
        assertEquals(SaveState.Saved(1L), writer.state.value)

        // The retained snapshot is cleared: a second retry is a no-op.
        writer.retrySave()
        dispatcher.runCurrent()
        assertEquals(1, store.saves.size)
        assertEquals(SaveState.Saved(1L), writer.state.value)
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