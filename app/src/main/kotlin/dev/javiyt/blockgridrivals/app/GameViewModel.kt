package dev.javiyt.blockgridrivals.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User intent emitted by the view (docs/ARCHITECTURE.md, unidirectional
 * data flow): the view never mutates the state, it emits intents that
 * [GameViewModel] serializes and forwards to the pure engine.
 */
sealed interface GameIntent {

    /**
     * Places the piece of tray slot [slot] (0 = A, 1 = B, 2 = C) with the
     * top-left corner of its box at [anchor] (docs/RULES.md, «Board and
     * tray»). The session identity and the visible turn are attached by
     * [GameViewModel.submit], so a stale or foreign attempt is rejected
     * before any effect (docs/ARCHITECTURE.md).
     */
    data class Place(val slot: Int, val anchor: Anchor) : GameIntent
}

/**
 * The single game ViewModel of the app (docs/ARCHITECTURE.md): it owns
 * the session, publishes a single [StateFlow] of [GameState] and handles
 * intents serially. The seed is requested exactly once, in the
 * constructor: reading the state or recomposing never asks the source
 * for another seed (AC-3 of docs/tasks/T08.md).
 *
 * The instance survives Activity recreation by configuration change
 * (rotation), so the deal and the turn are preserved (AC-1). Process
 * death is not covered here: saving belongs to a later task (T11+).
 *
 * The engine is pure and synchronous, so the serial handling uses a
 * simple lock: no move is executed during a recomposition and a rejected
 * action leaves the state untouched (guarantee of the engine, tested in
 * `:engine`). Transient visual data (dialogs, animations, selection) is
 * never stored here (docs/ARCHITECTURE.md); the selection lives in the
 * view state of [GameRoot].
 *
 * The [newSession] seam (docs/tasks/T09.md, point 3) creates every
 * session, both at construction and in [restart]; it defaults to the
 * engine [newGame] and is injectable so that tests can force a terminal
 * fixture. Each session still asks the source exactly one seed (AC-3 of
 * T08): the guarantee holds per session creation, not per ViewModel.
 */
class GameViewModel(
    private val seedSource: SeedSource,
    private val newSession: (Long) -> GameState = ::newGame,
) : ViewModel() {

    private val lock = Any()

    /** Single observable state of the session (docs/ARCHITECTURE.md). */
    private val _state = MutableStateFlow(newSession(seedSource.nextSeed()))

    val state: StateFlow<GameState> = _state.asStateFlow()

    /**
     * Serializes [intent] against the visible state and forwards it to
     * the engine. Returns the engine result: an accepted move publishes
     * the new state; a rejection publishes nothing (the input state and
     * the next draw are untouched).
     */
    fun submit(intent: GameIntent): PlayResult = synchronized(lock) {
        val current = _state.value
        val result = when (intent) {
            is GameIntent.Place -> play(
                current,
                PlayAction(
                    sessionId = current.deal.seed,
                    turn = current.turn,
                    slot = intent.slot,
                    anchor = intent.anchor,
                ),
            )
        }
        if (result is PlayResult.Accepted) {
            _state.value = result.state
        }
        result
    }

    /**
     * Starts a new session with a full reset (docs/tasks/T09.md,
     * point 3; docs/RULES.md step 5: «In Free mode generate a new
     * seed»): asks the source for a new seed and publishes a fresh game
     * with zero points and a new session identity. Serialized with the
     * same lock as [submit], so a restart never interleaves with a move.
     */
    fun restart() {
        synchronized(lock) {
            _state.value = newSession(seedSource.nextSeed())
        }
    }

    /**
     * Constructor-injection factory (docs/ARCHITECTURE.md): [MainActivity]
     * does not build loose dependencies; the same factory re-resolves the
     * same instance from the store on recreation.
     */
    class Factory(private val seedSource: SeedSource) : ViewModelProvider.Factory {

        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(GameViewModel::class.java)) {
                "unexpected ViewModel type ${modelClass.name}"
            }

            @Suppress("UNCHECKED_CAST")
            return GameViewModel(seedSource) as T
        }
    }
}