package dev.javiyt.blockgridrivals.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.newCampaignGame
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
 * Free session, both at construction and in [restart]; it defaults to
 * the engine [newGame] and is injectable so that tests can force a
 * terminal fixture. Each session still asks the source exactly one seed
 * (AC-3 of T08): the guarantee holds per session creation, not per
 * ViewModel.
 *
 * The Adventure (docs/tasks/T15.md) adds the [progressStore] model and
 * the [newCampaignSession] seam: [startCampaign] publishes a campaign
 * session and rejects locked levels (point 3: direct navigation never
 * opens a blocked level), an accepted victory is recorded once in the
 * store, and [restart] of a campaign session recreates the same level
 * (docs/RULES.md: «Restarting a level restores its batches and board»)
 * without asking the seed source. [startFree] starts or resumes the
 * Free session. The new parameters carry defaults, so the existing
 * constructor calls and the trailing [newSession] lambda of the tests
 * keep compiling (regression of T08–T10).
 */
class GameViewModel(
    private val seedSource: SeedSource,
    /** Adventure progress (T15, point 3); `null` leaves the campaign unguarded. */
    val progressStore: CampaignProgressStore? = null,
    /**
     * Versioned save store (docs/tasks/T17.md). T17 only injects the
     * single instance; the save triggers and the save/load transactions
     * belong to T18. `null` disables saving without changing any
     * behaviour, so the existing call sites keep compiling.
     */
    private val saveStore: GameSaveStore? = null,
    private val newCampaignSession: (CampaignLevel, Int) -> GameState = ::newCampaignGame,
    private val newSession: (Long) -> GameState = ::newGame,
) : ViewModel() {

    private val lock = Any()

    /**
     * The campaign session currently published (level and content
     * version); `null` while a Free session is active. [restart] uses
     * it to recreate the same level (T15, point 3).
     */
    private var activeCampaign: Pair<CampaignLevel, Int>? = null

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
            recordCampaignVictoryIfWon(result.state)
        }
        result
    }

    /**
     * Records the victory of a campaign session that just reached the
     * terminal WON + VICTORY state (docs/RULES.md step 4: victory is
     * immediate). The store is idempotent (unlock-once, best score by
     * max), so repeated submissions of an already won session never
     * double-unlock nor lower the best score (T15, point 3).
     */
    private fun recordCampaignVictoryIfWon(state: GameState) {
        if (state.mode == GameMode.CAMPAIGN &&
            state.phase == GamePhase.WON &&
            state.endReason == EndReason.VICTORY
        ) {
            val levelId = state.campaign?.levelId ?: return
            progressStore?.recordVictory(levelId, state.points)
        }
    }

    /**
     * Starts the Adventure session of [level] from a document of
     * [contentVersion] (docs/tasks/T15.md, point 3: «Integrate
     * selection with the campaign session start»). Returns false and
     * leaves the state untouched when [progressStore] reports the level
     * locked: a locked level can never be opened, not even by direct
     * navigation (point 3). Serialized with the same lock as [submit].
     */
    fun startCampaign(level: CampaignLevel, contentVersion: Int): Boolean = synchronized(lock) {
        val store = progressStore
        if (store != null && !store.isUnlocked(level.id)) {
            return@synchronized false
        }
        _state.value = newCampaignSession(level, contentVersion)
        activeCampaign = level to contentVersion
        true
    }

    /**
     * Starts the Free session entered from Home (docs/tasks/T15.md,
     * point 1). A Free session that is still playing is resumed; after
     * a campaign session (or a finished Free game) a new session is
     * created, asking the source exactly one seed (T08 AC-3). Free
     * keeps its own rules and never consults the campaign catalog
     * (docs/tasks/T12.md, point 3).
     */
    fun startFree() = synchronized(lock) {
        activeCampaign = null
        val current = _state.value
        if (current.mode != GameMode.FREE || current.phase != GamePhase.PLAYING) {
            _state.value = newSession(seedSource.nextSeed())
        }
    }

    /**
     * Starts a new session with a full reset (docs/tasks/T09.md,
     * point 3; docs/RULES.md step 5: «In Free mode generate a new
     * seed»): asks the source for a new seed and publishes a fresh game
     * with zero points and a new session identity. Serialized with the
     * same lock as [submit], so a restart never interleaves with a move.
     *
     * A campaign session restarts the same level instead (T15, point 3;
     * docs/RULES.md: «Restarting a level restores its batches and
     * board»): the level and the content version are remembered, so the
     * recreated session is deterministic and never asks the seed source.
     */
    fun restart() {
        synchronized(lock) {
            val campaign = activeCampaign
            if (campaign != null && _state.value.mode == GameMode.CAMPAIGN) {
                val (level, contentVersion) = campaign
                _state.value = newCampaignSession(level, contentVersion)
            } else {
                _state.value = newSession(seedSource.nextSeed())
            }
        }
    }

    /**
     * Constructor-injection factory (docs/ARCHITECTURE.md): [MainActivity]
     * does not build loose dependencies; the same factory re-resolves the
     * same instance from the store on recreation. The progress store is
     * optional with a default, so the existing call sites keep compiling
     * (T15).
     */
    class Factory(
        private val seedSource: SeedSource,
        private val progressStore: CampaignProgressStore? = null,
        private val saveStore: GameSaveStore? = null,
    ) : ViewModelProvider.Factory {

        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(GameViewModel::class.java)) {
                "unexpected ViewModel type ${modelClass.name}"
            }

            @Suppress("UNCHECKED_CAST")
            return GameViewModel(seedSource, progressStore, saveStore = saveStore) as T
        }
    }
}