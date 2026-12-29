package dev.javiyt.blockgridrivals.app

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.PlayRejection
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T08.md (issue #8):
 *
 * - AC-1: with a fixed source at 0 the tray shows pairV, trioH and
 *   step (indices 2, 3 and 9 of catalog v1) at turn 0; recreating the
 *   Activity keeps the same deal and the same turn. The recreation is
 *   simulated headless with two [ViewModelProvider] resolutions over
 *   the same [ViewModelStore] (the real mechanism behind a
 *   configuration change); the rotation journey on an emulator is the
 *   manual evidence.
 * - AC-3: reading the state and recomposing never ask the seed source
 *   for another seed: the source is requested exactly once per session.
 *
 * The data are the reproducible constants of `:engine` (DealTest with
 * seed 0: states 1013904223, 1196435762 and 3519870697, indices
 * [2, 3, 9]; norm of AGENTS.md). No test is disabled.
 */
class GameViewModelTest {

    /** Fixed seed source with a request counter (AC-3). */
    private class FixedSeedSource(private val seed: Long) : SeedSource {
        var requestCount = 0
            private set

        override fun nextSeed(): Long {
            requestCount++
            return seed
        }
    }

    /**
     * Sequential seed source: each session creation asks for the next
     * seed (docs/tasks/T09.md, point 3: a restart gets a new session
     * identity). The counter keeps the T08 «one seed per session»
     * guarantee checkable.
     */
    private class SequenceSeedSource(vararg seeds: Long) : SeedSource {
        private val remaining = ArrayDeque(seeds.toList())
        var requestCount = 0
            private set

        override fun nextSeed(): Long {
            requestCount++
            return remaining.removeFirst()
        }
    }

    @Test
    fun `seed zero shows pairV trioH and step at turn zero`() {
        // AC-1: the deterministic deal of seed 0 (docs/RULES.md, «Free mode»).
        val source = FixedSeedSource(0L)
        val viewModel = GameViewModel(source)

        val state = viewModel.state.value
        assertEquals(GamePhase.PLAYING, state.phase)
        assertEquals(0L, state.turn)
        assertEquals(0L, state.points)
        assertEquals(
            listOf(PieceId.of(2), PieceId.of(3), PieceId.of(9)),
            state.deal.tray.pieces,
        )
        // The visible names come from the catalog (contract data).
        assertEquals(
            listOf("pairV", "trioH", "step"),
            state.deal.tray.pieces.map { piece -> ShapeCatalog.byId(piece!!).name },
        )
        // The seed is requested exactly once (AC-3).
        assertEquals(1, source.requestCount)
    }

    @Test
    fun `recreation keeps the same deal and turn`() {
        // AC-1: recreating the Activity resolves the same instance from
        // the store, with the same deal, the same generator state and
        // the same turn; no extra seed request.
        val store = ViewModelStore()
        val source = FixedSeedSource(0L)
        val factory = GameViewModel.Factory(source)

        val first = ViewModelProvider(store, factory)[GameViewModel::class.java]
        val dealBefore = first.state.value.deal
        val turnBefore = first.state.value.turn

        // Simulated recreation: a new provider over the same store.
        val recreated = ViewModelProvider(store, factory)[GameViewModel::class.java]

        assertSame(first, recreated)
        assertEquals(dealBefore, recreated.state.value.deal)
        assertEquals(turnBefore, recreated.state.value.turn)
        assertEquals(1, source.requestCount)
    }

    @Test
    fun `reading state and recomposing do not request seeds`() {
        // AC-3: reading the published state (what a recomposition does)
        // never touches the seed source.
        val source = FixedSeedSource(0L)
        val viewModel = GameViewModel(source)

        repeat(10) {
            assertEquals(GamePhase.PLAYING, viewModel.state.value.phase)
        }
        assertEquals(1, source.requestCount)
    }

    @Test
    fun `an accepted placement advances the turn and scores the piece`() {
        // Serial intent handling (docs/ARCHITECTURE.md): the accepted
        // move publishes the new state; pairV (2 cells) at (0, 0) on an
        // empty board closes no line, so it adds its size (docs/RULES.md).
        val viewModel = GameViewModel(FixedSeedSource(0L))

        val result = viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 0)))

        assertTrue(result is PlayResult.Accepted)
        val state = viewModel.state.value
        assertEquals(1L, state.turn)
        assertEquals(2L, state.points)
        assertNull(state.deal.tray.pieces[0])
    }

    @Test
    fun `a rejected placement leaves the state untouched`() {
        // The engine rejects an invalid slot without spending piece,
        // turn or draw (docs/RULES.md step 1); the ViewModel publishes
        // nothing on rejection.
        val viewModel = GameViewModel(FixedSeedSource(0L))
        val before = viewModel.state.value

        val result = viewModel.submit(GameIntent.Place(slot = 9, anchor = Anchor(0, 0)))

        assertTrue(result is PlayResult.Rejected)
        assertEquals(before, viewModel.state.value)
        assertEquals(0L, viewModel.state.value.turn)
    }

    @Test
    fun `restart resets to zero with a new session identity`() {
        // docs/tasks/T09.md, point 3: «Another game» is a full reset
        // with a new session identity. The sequential source gives the
        // second session a different seed; points, turn and phase are
        // back to the fresh-game values.
        val source = SequenceSeedSource(0L, 1L)
        val viewModel = GameViewModel(source)

        val seedBefore = viewModel.state.value.deal.seed
        val placed = viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 0)))
        assertTrue(placed is PlayResult.Accepted)
        assertEquals(2L, viewModel.state.value.points)

        viewModel.restart()

        val state = viewModel.state.value
        assertEquals(0L, state.points)
        assertEquals(0L, state.turn)
        assertEquals(GamePhase.PLAYING, state.phase)
        assertTrue("a restart must start a new session", state.deal.seed != seedBefore)
        // One seed per session creation (T08 AC-3): constructor + restart.
        assertEquals(2, source.requestCount)
    }

    @Test
    fun `the newSession seam forces a terminal fixture and the engine blocks inputs`() {
        // Injectable fixture for the end of the game (docs/tasks/T09.md,
        // point 3): the seam replaces the session factory, so a LOST
        // phase can be tested headless. A finished session accepts no
        // game inputs: the engine rejects with NOT_PLAYING and the
        // ViewModel publishes nothing (docs/RULES.md step 4).
        val source = SequenceSeedSource(0L)
        val viewModel = GameViewModel(source) { seed ->
            newGame(seed).copy(phase = GamePhase.LOST, points = 12)
        }
        val state = viewModel.state.value
        assertEquals(GamePhase.LOST, state.phase)
        assertEquals(12L, state.points)

        val result = viewModel.submit(GameIntent.Place(slot = 0, anchor = Anchor(0, 0)))

        assertTrue(result is PlayResult.Rejected)
        assertEquals(PlayRejection.NOT_PLAYING, (result as PlayResult.Rejected).reason)
        assertEquals(state, viewModel.state.value)
        assertEquals(1, source.requestCount)
    }
}