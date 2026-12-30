package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveOutcome
import dev.javiyt.blockgridrivals.app.save.SaveSchema
import dev.javiyt.blockgridrivals.app.save.SaveValidation
import dev.javiyt.blockgridrivals.app.save.SaveValidator
import dev.javiyt.blockgridrivals.app.save.ValidatedSave
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Feedback preferences of docs/tasks/T24.md (issue #24) at the ViewModel
 * layer, headless and fully deterministic (the T18 test conventions:
 * [TestDispatcher] as the stand-in for `kotlinx-coroutines-test`, a
 * programmable [FakeSaveStore] and no real delays).
 *
 * - AC-2: the game never depends on the store to apply the switches —
 *   a flip updates the in-memory flow at once, and with everything off
 *   the game plays the same (the UI consumes the flow, never the file).
 * - AC-3: the four switches are independent — one flip changes one key.
 * - AC-4: the preferences persist — every written document carries the
 *   current values, a flip rides the same save transaction as a move,
 *   and a loaded document restores them (absent keys keep the defaults).
 * - D5 refinement: the preferences are app-level data like the record —
 *   they restore unconditionally, even when a late load drops its
 *   sessions behind the D8 generation guard.
 */
class GameViewModelSettingsTest {

    /** Deterministic dispatcher: nothing runs until [runCurrent] drains. */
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
        override fun nextSeed(): Long = seed
    }

    /** Programmable [GameSaveStore] recording the documents that reached «disk». */
    private class FakeSaveStore : GameSaveStore {
        val saves = mutableListOf<SaveDocument>()
        var loadResult: LoadResult = LoadResult.Absent

        override suspend fun save(document: SaveDocument): SaveOutcome {
            when (val validation = SaveValidator.validate(document)) {
                is SaveValidation.Success -> Unit
                is SaveValidation.Corrupted ->
                    return SaveOutcome.Rejected("invalid document: ${validation.reason}")

                is SaveValidation.FutureVersion ->
                    return SaveOutcome.Rejected("document schema version ${validation.storedVersion} is newer")
            }
            saves += document
            return SaveOutcome.Saved
        }

        override suspend fun load(): LoadResult = loadResult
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
     * Plays tray slot [slot] at the first anchor the pure engine accepts
     * (the T18 probe convention): the submit is accepted without
     * hardcoding anchors.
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
    fun `a flip updates the flow at once and rides the next save transaction`() {
        // AC-2/AC-4: the switch applies from memory — the game never
        // reads the store — and the value persists through the save
        // transaction: every written document carries the current keys.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent() // the load reports Absent

        // Without a document the flip writes nothing and applies to the
        // next save (the document describes itself).
        viewModel.updateSetting(FeedbackSetting.SOUND, false)
        assertFalse(viewModel.settings.value.sound)
        dispatcher.runCurrent()
        assertEquals(0, store.saves.size)

        // The first move writes a document with the current preferences.
        place(viewModel, 0)
        dispatcher.runCurrent()
        val first = store.saves.single()
        assertEquals("false", first.preferences[SaveSchema.PREF_SOUND])
        // The other three keys ride too: the defaults are written.
        assertEquals("true", first.preferences[SaveSchema.PREF_EFFECTS])
        assertEquals("true", first.preferences[SaveSchema.PREF_VIBRATION])
        assertEquals("false", first.preferences[SaveSchema.PREF_REDUCED_MOTION])

        // A second flip enqueues a new document stamped with the next
        // revision — the same transaction shape as the move saves.
        viewModel.updateSetting(FeedbackSetting.VIBRATION, false)
        dispatcher.runCurrent()
        assertEquals(2, store.saves.size)
        val second = store.saves[1]
        assertEquals("false", second.preferences[SaveSchema.PREF_VIBRATION])
        assertEquals("false", second.preferences[SaveSchema.PREF_SOUND])
        assertEquals(first.revision + 1, second.revision)
    }

    @Test
    fun `the four switches are independent`() {
        // AC-3: one flip changes one key and leaves the others untouched.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        val before = viewModel.settings.value
        viewModel.updateSetting(FeedbackSetting.EFFECTS, false)
        val after = viewModel.settings.value
        assertEquals(before.copy(effects = false), after)

        viewModel.updateSetting(FeedbackSetting.REDUCED_MOTION, true)
        assertEquals(
            FeedbackSettings(effects = false, sound = true, vibration = true, reducedMotion = true),
            viewModel.settings.value,
        )
    }

    @Test
    fun `a loaded document restores the feedback settings`() {
        // AC-4: the process-death equivalent — a document written by a
        // previous process restores its switches in the new one.
        var state = newGame(0L)
        val probe = play(state, PlayAction(state.deal.seed, state.turn, 0, Anchor(0, 0)))
        assertTrue(probe is PlayResult.Accepted)
        state = (probe as PlayResult.Accepted).state
        val document = SaveDocument.fromEngine(
            state,
            preferences = FeedbackSettings(
                effects = false,
                sound = false,
                vibration = false,
                reducedMotion = true,
            ).toPreferences(),
        )

        val store = FakeSaveStore()
        store.loadResult = LoadResult.Success(validated(document))
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent() // the load lands

        assertEquals(
            FeedbackSettings(
                effects = false,
                sound = false,
                vibration = false,
                reducedMotion = true,
            ),
            viewModel.settings.value,
        )
        // The restored document is the base of the next save: a move
        // keeps the loaded preferences (the switches are document data).
        place(viewModel, 0)
        dispatcher.runCurrent()
        val saved = store.saves.single()
        assertEquals("false", saved.preferences[SaveSchema.PREF_EFFECTS])
        assertEquals("true", saved.preferences[SaveSchema.PREF_REDUCED_MOTION])
    }

    @Test
    fun `absent preference keys keep the default experience`() {
        // AC-2/AC-4: a v1–v4 document predating T24 carries no feedback
        // keys — it loads with the default experience, never fails.
        var state = newGame(0L)
        val probe = play(state, PlayAction(state.deal.seed, state.turn, 0, Anchor(0, 0)))
        assertTrue(probe is PlayResult.Accepted)
        state = (probe as PlayResult.Accepted).state
        val document = SaveDocument.fromEngine(state) // no preferences

        val store = FakeSaveStore()
        store.loadResult = LoadResult.Success(validated(document))
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        assertEquals(FeedbackSettings(), viewModel.settings.value)
    }

    @Test
    fun `the settings restore even when a late load drops the session`() {
        // D5 refinement: the preferences are app-level data like the
        // record — they restore unconditionally, even when the D8
        // generation guard drops the loaded sessions (the user entered
        // a session before the load landed).
        var state = newGame(0L)
        val probe = play(state, PlayAction(state.deal.seed, state.turn, 0, Anchor(0, 0)))
        assertTrue(probe is PlayResult.Accepted)
        state = (probe as PlayResult.Accepted).state
        val document = SaveDocument.fromEngine(
            state,
            preferences = mapOf(
                SaveSchema.PREF_EFFECTS to "false",
                SaveSchema.PREF_VIBRATION to "false",
            ),
        )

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
        // The switches still restore: app-level data, like the record.
        assertEquals(
            FeedbackSettings(effects = false, sound = true, vibration = false, reducedMotion = false),
            viewModel.settings.value,
        )
        // And the next save carries them (the document describes itself).
        viewModel.updateSetting(FeedbackSetting.SOUND, false)
        place(viewModel, 0)
        dispatcher.runCurrent()
        val saved = store.saves.single()
        assertEquals("false", saved.preferences[SaveSchema.PREF_EFFECTS])
        assertEquals("false", saved.preferences[SaveSchema.PREF_SOUND])
        assertEquals("false", saved.preferences[SaveSchema.PREF_VIBRATION])
    }

    @Test
    fun `the written documents carry the current preferences on every mode`() {
        // AC-4: the preferences are document-level data — a campaign
        // session save carries them too, not only the Free saves.
        val store = FakeSaveStore()
        val dispatcher = TestDispatcher()
        val viewModel = GameViewModel(
            FixedSeedSource(0L),
            saveStore = store,
            scope = newScope(dispatcher),
        )
        dispatcher.runCurrent()

        viewModel.updateSetting(FeedbackSetting.REDUCED_MOTION, true)
        viewModel.startFree()
        place(viewModel, 0)
        dispatcher.runCurrent()

        val saved = store.saves.single()
        assertEquals(GameMode.FREE, requireNotNull(saved.freeSession).mode)
        assertEquals("true", saved.preferences[SaveSchema.PREF_REDUCED_MOTION])
    }
}