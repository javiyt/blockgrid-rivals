package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PlayRejection
import dev.javiyt.blockgridrivals.engine.newCampaignGame as newGame
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The behaviour of the tutorial ViewModel (docs/tasks/T22.md): the
 * three exercises play through the production engine with the documented
 * outcomes, a failure retries without advancing (AC-2/AC-4), rejections
 * are free (AC-5), Skip/Repeat/Exit work everywhere (AC-6), the only
 * persisted record is the offered boolean (AC-7) and the tutorial never
 * touches the game session, the record or the stamps — structural
 * isolation, AC-3/AC-9 (the ViewModel has no references to them).
 *
 * JVM tests (no Robolectric): the ViewModel and the engine are pure
 * Kotlin; the offer store is a fake that records the calls.
 */
class TutorialViewModelTest {

    /** The fake offer store: records the offered flag and the calls. */
    private class FakeOfferStore : TutorialOfferStore {
        var offered: Boolean = false
            private set
        var markCalls: Int = 0
            private set

        override suspend fun isOffered(): Boolean = offered

        override suspend fun markOffered() {
            markCalls += 1
            offered = true
        }
    }

    private fun viewModel(offerStore: TutorialOfferStore = FakeOfferStore()): TutorialViewModel =
        TutorialViewModel(offerStore)

    @Test
    fun `the initial state is the first exercise playing`() {
        val state = viewModel().uiState.value
        assertEquals(0, state.exerciseIndex)
        assertEquals(TutorialPhase.PLAYING, state.phase)
        assertEquals(0L, state.game.turn)
        assertEquals(0L, state.game.points)
        assertEquals("TUT1", state.game.campaign?.levelId)
        assertNull(state.lastMove)
        assertNull(state.rejection)
    }

    @Test
    fun `the three exercises win in order with the documented outcomes`() {
        val vm = viewModel()

        // Exercise 1: pairH at G1 — 14 points, one line (AC-1).
        var state = vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertEquals(TutorialPhase.WON_EXERCISE, state.phase)
        assertEquals(14L, state.lastMove?.pointsEarned)
        assertEquals(listOf(0), state.lastMove?.clearedRows)

        // Exercise 2: the cross dot — 49 points, two lines (AC-2).
        state = vm.submit(TutorialIntent.Next)
        assertEquals(1, state.exerciseIndex)
        assertEquals(TutorialPhase.PLAYING, state.phase)
        assertEquals(0L, state.game.points)
        state = vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(1, 5)))
        assertEquals(TutorialPhase.WON_EXERCISE, state.phase)
        assertEquals(49L, state.lastMove?.pointsEarned)
        assertEquals(2, state.lastMove?.completedLines)
        assertEquals(listOf(1), state.lastMove?.clearedRows)
        assertEquals(listOf(5), state.lastMove?.clearedColumns)

        // Exercise 3: the gem row — the gem is collected (AC-3).
        state = vm.submit(TutorialIntent.Next)
        assertEquals(2, state.exerciseIndex)
        state = vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertEquals(TutorialPhase.WON_EXERCISE, state.phase)
        assertEquals(1, state.lastMove?.collectedGems)
        assertEquals(1, state.game.campaign?.gems)

        // The tutorial closes after the last exercise.
        state = vm.submit(TutorialIntent.Next)
        assertEquals(TutorialPhase.COMPLETE, state.phase)
        assertEquals(2, state.exerciseIndex)
    }

    @Test
    fun `exhausting the batches loses the exercise and the retry recreates it`() {
        val vm = viewModel()

        // Three non-winning pairH placements (one per slot) empty the
        // only batch: the session loses with OUT_OF_BATCHES
        // (docs/RULES.md step 4).
        vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(1, 0)))
        vm.submit(TutorialIntent.Place(slot = 1, anchor = Anchor(1, 2)))
        var state = vm.submit(TutorialIntent.Place(slot = 2, anchor = Anchor(1, 4)))
        assertEquals(TutorialPhase.LOST_EXERCISE, state.phase)
        assertEquals(EndReason.OUT_OF_BATCHES, state.game.endReason)
        assertEquals(GamePhase.LOST, state.game.phase)

        // Next does nothing outside a won exercise (the failure never
        // advances, AC-2/AC-4).
        val before = state
        assertSame(before, vm.submit(TutorialIntent.Next))

        // Retry recreates the same exercise: same index, fresh session,
        // zero points, the board and the batches back to their initial
        // state (the deterministic restart, docs/RULES.md step 5).
        state = vm.submit(TutorialIntent.Retry)
        assertEquals(0, state.exerciseIndex)
        assertEquals(TutorialPhase.PLAYING, state.phase)
        assertEquals(0L, state.game.points)
        assertEquals(0L, state.game.turn)
        assertNull(state.lastMove)
        assertNull(state.rejection)
        val fresh = newGame(TutorialExercises.exercise1().level, TutorialExercises.CONTENT_VERSION)
        assertEquals(fresh, state.game)
    }

    @Test
    fun `a rejected placement is free and surfaces its reason`() {
        val vm = viewModel()
        val before = vm.uiState.value

        // Overlap: (0,0) is occupied in exercise 1.
        var state = vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(0, 0)))
        assertEquals(PlayRejection.OVERLAP, state.rejection)
        assertEquals(before.game, state.game)
        assertEquals(before.game.turn, state.game.turn)
        assertEquals(TutorialPhase.PLAYING, state.phase)

        // Out of bounds: the pair at column 7 falls outside the board.
        state = vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(0, 7)))
        assertEquals(PlayRejection.OUT_OF_BOUNDS, state.rejection)
        assertEquals(before.game, state.game)

        // An accepted move clears the rejection (AC-5).
        state = vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertNull(state.rejection)
        assertEquals(TutorialPhase.WON_EXERCISE, state.phase)
    }

    @Test
    fun `skip advances without playing and completes after the last exercise`() {
        val vm = viewModel()

        var state = vm.submit(TutorialIntent.Skip)
        assertEquals(1, state.exerciseIndex)
        assertEquals(TutorialPhase.PLAYING, state.phase)
        assertEquals(0L, state.game.turn)
        assertEquals("TUT2", state.game.campaign?.levelId)

        state = vm.submit(TutorialIntent.Skip)
        assertEquals(2, state.exerciseIndex)
        assertEquals("TUT3", state.game.campaign?.levelId)

        state = vm.submit(TutorialIntent.Skip)
        assertEquals(TutorialPhase.COMPLETE, state.phase)
        assertEquals(2, state.exerciseIndex)
    }

    @Test
    fun `repeat restarts the current exercise wherever it is`() {
        val vm = viewModel()

        // A played move, then Repeat: the exercise is recreated.
        vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(1, 0)))
        var state = vm.submit(TutorialIntent.Retry)
        assertEquals(0, state.exerciseIndex)
        assertEquals(TutorialPhase.PLAYING, state.phase)
        assertEquals(0L, state.game.turn)
        assertNull(state.lastMove)

        // Repeat also works after a won exercise (without advancing).
        vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertEquals(TutorialPhase.WON_EXERCISE, vm.uiState.value.phase)
        state = vm.submit(TutorialIntent.Retry)
        assertEquals(0, state.exerciseIndex)
        assertEquals(TutorialPhase.PLAYING, state.phase)
        assertEquals(0L, state.game.points)
    }

    @Test
    fun `the offered flag is recorded once per call and is idempotent`() = runBlocking {
        val store = FakeOfferStore()
        val vm = viewModel(store)

        assertTrue(!store.offered)
        vm.markOffered()
        assertTrue(store.offered)
        assertEquals(1, store.markCalls)

        // A rotation or a re-entry records nothing new (AC-7): the
        // store stays offered and the flag is a single boolean.
        vm.markOffered()
        assertTrue(store.offered)
        assertTrue(store.isOffered())
    }

    @Test
    fun `the tutorial never touches the campaign session or the saves`() {
        // Structural isolation (AC-3/AC-9): the ViewModel is built with
        // the offer store only — there is no reference to the game save,
        // the campaign progress or the stamps, so playing or skipping
        // the tutorial cannot mutate them. The sessions are tutorial
        // levels, never the real ones.
        val vm = viewModel()
        vm.submit(TutorialIntent.Skip)
        vm.submit(TutorialIntent.Skip)
        vm.submit(TutorialIntent.Skip)
        val state = vm.uiState.value
        assertEquals(TutorialPhase.COMPLETE, state.phase)
        assertEquals("TUT3", state.game.campaign?.levelId)
        // The engine state is untouched by the tutorial phases: the
        // last session still plays its own rules.
        assertNotNull(state.game.campaign)
        assertEquals(GamePhase.PLAYING, state.game.phase)
    }

    @Test
    fun `a rejection outside the playing phase changes nothing`() {
        val vm = viewModel()
        vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(0, 6)))
        assertEquals(TutorialPhase.WON_EXERCISE, vm.uiState.value.phase)

        // A placement while the success panel shows is ignored.
        val state = vm.submit(TutorialIntent.Place(slot = 0, anchor = Anchor(1, 0)))
        assertEquals(TutorialPhase.WON_EXERCISE, state.phase)
        assertNull(state.rejection)
        assertEquals(listOf(0), state.lastMove?.clearedRows)
    }
}