package dev.javiyt.blockgridrivals.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveSchema
import dev.javiyt.blockgridrivals.app.save.SaveState
import dev.javiyt.blockgridrivals.app.save.SaveWriter
import dev.javiyt.blockgridrivals.app.save.SavedLevelProgress
import dev.javiyt.blockgridrivals.app.save.SavedSession
import dev.javiyt.blockgridrivals.app.save.ValidatedSave
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaignSessionId
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
 * Availability of the saved sessions per game mode for the «Continue»
 * UI (docs/tasks/T18.md, AC-5/AC-7). A session is offered only while its
 * slot is [GamePhase.PLAYING]; a finished session is not a pause.
 */
data class SavedSessions(
    /** A saved Free session exists and is playing: «Continue» is offered. */
    val canContinueFree: Boolean = false,

    /** The saved campaign session that «Continue» resumes (AC-7); `null` otherwise. */
    val campaign: CampaignResume? = null,
)

/** A saved campaign session offered as «Continue» (docs/tasks/T18.md, AC-7). */
data class CampaignResume(val levelId: String, val contentVersion: Int)

/**
 * Why a saved game could not be offered (docs/tasks/T18.md, AC-8);
 * `null` when the load was clean. The UI explains each case and only
 * [Corrupted] offers an explicit reset, because the store already
 * replaced the damaged file on read (T17, AC-2).
 */
sealed interface SaveIssue {

    /** The file is damaged; the store replaced it and a reset acknowledges. */
    data class Corrupted(val detail: String) : SaveIssue

    /** A newer build wrote the file; it is preserved and writes stay blocked. */
    data class FutureVersion(val storedVersion: Int) : SaveIssue

    /** The save file could not be read. */
    data class IoError(val detail: String) : SaveIssue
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
 * death is covered by T18 (docs/tasks/T18.md): when a [saveStore] is
 * injected, the ViewModel loads the saved document at construction and
 * saves after every accepted move, through the serialized [SaveWriter],
 * so the board, the streak, the turn and the tray survive the process
 * (AC-1) and the Free record only grows (AC-2/AC-6).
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
 *
 * T18 (docs/tasks/T18.md) adds the save orchestration:
 *
 * - a load at construction, guarded by a generation counter so a late
 *   load never overwrites a session the user already started (D8); the
 *   loaded record and unlocks merge into the in-memory models, the
 *   sessions are offered as «Continue» only while playing (AC-5/AC-7);
 * - a save transaction after every accepted move (D3): the document is
 *   built under the same lock, stamped with the next revision and
 *   enqueued to the [SaveWriter], which writes it in order and drops
 *   stale revisions (AC-3);
 * - [resumeFree], [resumeCampaign], [discardSave], [retrySave] and
 *   [resetCorruptedSave] back the Home «Continue»/«New game» UI and the
 *   save-failure banner (AC-5/AC-7/AC-8).
 */
class GameViewModel(
    private val seedSource: SeedSource,
    /** Adventure progress (T15, point 3); `null` leaves the campaign unguarded. */
    val progressStore: CampaignProgressStore? = null,
    /**
     * Versioned save store (docs/tasks/T17.md). `null` disables saving
     * without changing any behaviour, so the existing call sites keep
     * compiling. When present, T18 loads at construction and saves
     * after every accepted move through the [SaveWriter].
     */
    private val saveStore: GameSaveStore? = null,
    /**
     * Coroutine scope of the save/load transactions; `null` defaults to
     * [viewModelScope]. Nullable because Kotlin does not resolve
     * `this`-extension properties in constructor default values.
     */
    scope: CoroutineScope? = null,
    private val newCampaignSession: (CampaignLevel, Int) -> GameState = ::newCampaignGame,
    private val newSession: (Long) -> GameState = ::newGame,
) : ViewModel() {

    /** Scope of the save/load coroutines (docs/tasks/T18.md). */
    private val transactionScope: CoroutineScope = scope ?: viewModelScope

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
     * Best Free score achieved so far (docs/tasks/T18.md, AC-2/AC-6):
     * only grows, survives [restart] and is restored from the save
     * document. The campaign best scores live per level in the
     * [progressStore], never here.
     */
    private val _record = MutableStateFlow(0L)

    val record: StateFlow<Long> = _record.asStateFlow()

    /** State of the serialized save writer (docs/tasks/T18.md, AC-3/D7). */
    private val _saveState = MutableStateFlow<SaveState>(SaveState.Idle)

    val saveState: StateFlow<SaveState> = _saveState.asStateFlow()

    /** Why the saved game could not be offered; `null` when clean (AC-8). */
    private val _saveIssue = MutableStateFlow<SaveIssue?>(null)

    val saveIssue: StateFlow<SaveIssue?> = _saveIssue.asStateFlow()

    /** «Continue» availability per mode (AC-5/AC-7). */
    private val _savedSessions = MutableStateFlow(SavedSessions())

    val savedSessions: StateFlow<SavedSessions> = _savedSessions.asStateFlow()

    /** Serialized writer of the save documents; `null` without a [saveStore]. */
    private var saveWriter: SaveWriter? = null

    /** The document of the last save or load; the base of the next one. */
    private var savedDocument: SaveDocument? = null

    /** Monotonic revision counter stamped on every written document (D2). */
    private var revisionCounter = 0L

    /** The loaded Free session offered as «Continue»; consumed on resume. */
    private var loadedFreeState: GameState? = null

    /** The loaded campaign session offered as «Continue»; consumed on resume. */
    private var loadedCampaignState: GameState? = null

    /**
     * Generation counter of the user-facing sessions (D8): every action
     * that starts, resumes, discards or restarts a session bumps it, and
     * a load that lands with a different generation drops its sessions.
     */
    private var generation = 0L

    init {
        val store = saveStore
        if (store != null) {
            val writer = SaveWriter(store, transactionScope)
            saveWriter = writer
            // Forward the writer state to the UI flow (D7).
            transactionScope.launch {
                writer.state.collect { state -> _saveState.value = state }
            }
            val generationAtLoad = synchronized(lock) { generation }
            transactionScope.launch {
                when (val result = store.load()) {
                    is LoadResult.Success -> synchronized(lock) {
                        // Progress merges unconditionally (max, idempotent);
                        // the sessions only apply when the user has not
                        // started a session meanwhile (D8).
                        applyLoadedProgress(result.save)
                        if (generation == generationAtLoad) {
                            applyLoadedSessions(result.save)
                        }
                    }

                    is LoadResult.Corrupted ->
                        _saveIssue.value = SaveIssue.Corrupted(result.reason)

                    is LoadResult.FutureVersion ->
                        _saveIssue.value = SaveIssue.FutureVersion(result.storedVersion)

                    is LoadResult.IoError -> _saveIssue.value = SaveIssue.IoError(
                        result.cause.message ?: "the save file could not be read",
                    )

                    is LoadResult.Absent -> Unit
                }
            }
        }
    }

    /**
     * Serializes [intent] against the visible state and forwards it to
     * the engine. Returns the engine result: an accepted move publishes
     * the new state; a rejection publishes nothing (the input state and
     * the next draw are untouched). An accepted move also runs the save
     * transaction (docs/tasks/T18.md, D3): the document that represents
     * the state after the move is built under this lock and enqueued to
     * the [SaveWriter].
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
            saveAfterMove(result.state)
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
     *
     * T18 AC-7 (D6): re-entering the same level resumes the paused
     * session — the same session identity (the campaign seed of the
     * level), the same points and the same turn — instead of recreating
     * it. The system Back leaves the session for Home (it pauses);
     * re-entering continues it. A different level or content version, or
     * a session that is not playing, recreates the session as before.
     */
    fun startCampaign(level: CampaignLevel, contentVersion: Int): Boolean = synchronized(lock) {
        val store = progressStore
        if (store != null && !store.isUnlocked(level.id)) {
            return@synchronized false
        }
        generation++
        // Engaging a campaign session abandons the «Continue» offer of
        // the mode (AC-7): the live session supersedes the disk shortcut.
        consumeOffer(GameMode.CAMPAIGN)
        val current = _state.value
        if (current.mode == GameMode.CAMPAIGN &&
            current.phase == GamePhase.PLAYING &&
            current.deal.seed == campaignSessionId(contentVersion, level.id)
        ) {
            // The paused session of this level is already published:
            // resume it, do not recreate it (AC-7, D6).
            return@synchronized true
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
     *
     * [forceNew] starts a brand-new session even when the current one
     * is playing: it backs the confirmed «New game» of T18 (AC-5),
     * which discards the saved session first and must not resume the
     * stale one. Engaging a Free session also abandons the «Continue»
     * offer of the mode.
     */
    fun startFree(forceNew: Boolean = false) = synchronized(lock) {
        generation++
        activeCampaign = null
        consumeOffer(GameMode.FREE)
        val current = _state.value
        if (forceNew || current.mode != GameMode.FREE || current.phase != GamePhase.PLAYING) {
            _state.value = newSession(seedSource.nextSeed())
        }
    }

    /**
     * Restores the saved Free session offered as «Continue»
     * (docs/tasks/T18.md, AC-1/AC-5). Returns false and leaves the state
     * untouched when there is no playing Free session to resume. The
     * offer is consumed: a second call without a new load does nothing.
     */
    fun resumeFree(): Boolean = synchronized(lock) {
        val loaded = loadedFreeState ?: return@synchronized false
        if (loaded.phase != GamePhase.PLAYING) return@synchronized false
        generation++
        _state.value = loaded
        activeCampaign = null
        consumeOffer(GameMode.FREE)
        true
    }

    /**
     * Drops the «Continue» offer of [mode] (docs/tasks/T18.md): the
     * session the offer referred to is gone — it was resumed, discarded,
     * superseded by a new session of the mode, or it just ended (a
     * finished session is not a pause, AC-2).
     */
    private fun consumeOffer(mode: GameMode) {
        when (mode) {
            GameMode.FREE -> {
                loadedFreeState = null
                _savedSessions.value = _savedSessions.value.copy(canContinueFree = false)
            }

            GameMode.CAMPAIGN -> {
                loadedCampaignState = null
                _savedSessions.value = _savedSessions.value.copy(campaign = null)
            }
        }
    }

    /**
     * Restores the saved campaign session offered as «Continue»
     * (docs/tasks/T18.md, AC-7). Returns false and leaves the state
     * untouched when there is no playing campaign session for [level],
     * when the level is locked, or when the offer was already consumed.
     * The resumed session keeps the content version it was saved with,
     * so [restart] recreates the same deterministic level.
     */
    fun resumeCampaign(level: CampaignLevel): Boolean = synchronized(lock) {
        val loaded = loadedCampaignState ?: return@synchronized false
        val progress = loaded.campaign ?: return@synchronized false
        if (progress.levelId != level.id) return@synchronized false
        if (loaded.phase != GamePhase.PLAYING) return@synchronized false
        val store = progressStore
        if (store != null && !store.isUnlocked(level.id)) return@synchronized false
        generation++
        _state.value = loaded
        activeCampaign = level to progress.contentVersion
        consumeOffer(GameMode.CAMPAIGN)
        true
    }

    /**
     * Discards the saved session of [mode] (docs/tasks/T18.md, AC-5:
     * «New game» asks for confirmation and the confirmed choice
     * discards). The discard is a document without that slot, stamped
     * with the next revision and enqueued to the [SaveWriter]; it is a
     * no-op when the slot is already empty. The in-memory offer of the
     * mode is consumed either way.
     */
    fun discardSave(mode: GameMode) = synchronized(lock) {
        val previous = savedDocument ?: return@synchronized
        val hasSlot = when (mode) {
            GameMode.FREE -> previous.freeSession != null
            GameMode.CAMPAIGN -> previous.campaignSession != null
        }
        if (!hasSlot) return@synchronized
        generation++
        val discarded = when (mode) {
            GameMode.FREE -> previous.copy(freeSession = null)
            GameMode.CAMPAIGN -> previous.copy(campaignSession = null)
        }.copy(revision = ++revisionCounter)
        savedDocument = discarded
        consumeOffer(mode)
        saveWriter?.enqueue(discarded)
    }

    /**
     * Re-enqueues the retained snapshot of the last refused save write
     * (docs/tasks/T18.md, AC-3). The game state is untouched and the
     * game action is not replayed: the writer rewrites the same document.
     * A no-op when the last write succeeded or never failed.
     */
    fun retrySave() {
        saveWriter?.retrySave()
    }

    /**
     * Acknowledges a corrupted save (docs/tasks/T18.md, AC-8): the store
     * already replaced the damaged file on read (T17, AC-2), so the reset
     * only clears the explanation and enables the next save silently.
     * Other issues (future version, IO error) are not resettable: they
     * describe conditions that persist until the cause changes.
     */
    fun resetCorruptedSave() = synchronized(lock) {
        if (_saveIssue.value is SaveIssue.Corrupted) {
            _saveIssue.value = null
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
     *
     * The Free record survives the restart (docs/tasks/T18.md, AC-6):
     * the record is app-level data, not session data.
     */
    fun restart() {
        synchronized(lock) {
            generation++
            val campaign = activeCampaign
            if (campaign != null && _state.value.mode == GameMode.CAMPAIGN) {
                // A restart abandons the current session: the «Continue»
                // offer of that mode is stale (AC-2).
                consumeOffer(GameMode.CAMPAIGN)
                val (level, contentVersion) = campaign
                _state.value = newCampaignSession(level, contentVersion)
            } else {
                consumeOffer(GameMode.FREE)
                _state.value = newSession(seedSource.nextSeed())
            }
        }
    }

    /**
     * The save transaction after an accepted move (docs/tasks/T18.md,
     * D3): updates the in-memory record, builds the document under the
     * caller's lock and enqueues it to the [SaveWriter]. The Free record
     * only grows (docs/RULES.md) and is app-level data: it grows even
     * without a store, so the end panel always shows it; the campaign
     * best scores live per level in the [progressStore], never in the
     * record.
     */
    private fun saveAfterMove(state: GameState) {
        if (state.mode == GameMode.FREE && state.points > _record.value) {
            _record.value = state.points
        }
        if (state.phase != GamePhase.PLAYING) {
            // A session that just ended is not a pause (AC-2): the
            // saved slot is terminal, so its «Continue» offer is gone.
            consumeOffer(state.mode)
        }
        val writer = saveWriter ?: return
        val document = buildDocument(state)
        savedDocument = document
        writer.enqueue(document)
    }

    /**
     * Builds the document of the state after a move: the session of the
     * current mode replaces its slot, the other slot is preserved (one
     * session per mode, docs/tasks/T18.md D1), and the revision is the
     * next of the counter. The unlocks come from the progress store when
     * present, otherwise from the previous document.
     */
    private fun buildDocument(state: GameState): SaveDocument {
        val previous = savedDocument
        val session = SavedSession.fromEngine(state)
        val unlocks = progressStore?.let { store ->
            store.progress.value.values
                .sortedBy { it.levelId }
                .map { SavedLevelProgress(it.levelId, it.completed, it.bestScore) }
        } ?: previous?.unlocks ?: emptyList()
        return SaveDocument(
            schemaVersion = SaveSchema.SUPPORTED_SCHEMA_VERSION,
            rulesVersion = SaveSchema.RULES_VERSION,
            revision = ++revisionCounter,
            freeSession = if (state.mode == GameMode.FREE) session else previous?.freeSession,
            campaignSession = if (state.mode == GameMode.CAMPAIGN) session else previous?.campaignSession,
            unlocks = unlocks,
            record = _record.value,
            preferences = previous?.preferences ?: emptyMap(),
        )
    }

    /**
     * Merges the progress of a loaded document into the in-memory
     * models (docs/tasks/T18.md, AC-4): the record is a `max` (it only
     * grows) and the unlocks are restored idempotently into the
     * [progressStore]. Runs unconditionally, even when a late load must
     * drop its sessions (D8): progress is app-level data, not session
     * data.
     */
    private fun applyLoadedProgress(save: ValidatedSave) {
        if (save.document.record > _record.value) {
            _record.value = save.document.record
        }
        val store = progressStore
        if (store != null && save.document.unlocks.isNotEmpty()) {
            store.restore(
                completed = save.document.unlocks
                    .filter { it.completed }
                    .map { it.levelId }
                    .toSet(),
                bestScores = save.document.unlocks.associate { it.levelId to it.bestScore },
            )
        }
    }

    /**
     * Offers the sessions of a loaded document (docs/tasks/T18.md,
     * AC-1/AC-5/AC-7): a slot is offered as «Continue» only while its
     * phase is [GamePhase.PLAYING]; a finished session is not a pause.
     * The document becomes the base of the next save, so its record,
     * unlocks and preferences survive, and the revision counter is seeded
     * from the loaded revision.
     */
    private fun applyLoadedSessions(save: ValidatedSave) {
        savedDocument = save.document
        revisionCounter = maxOf(revisionCounter, save.document.revision)
        val free = save.freeState
        if (free != null && free.phase == GamePhase.PLAYING) {
            loadedFreeState = free
            _savedSessions.value = _savedSessions.value.copy(canContinueFree = true)
        }
        val campaign = save.campaignState
        if (campaign != null && campaign.phase == GamePhase.PLAYING) {
            val progress = campaign.campaign
            if (progress != null) {
                loadedCampaignState = campaign
                _savedSessions.value = _savedSessions.value.copy(
                    campaign = CampaignResume(progress.levelId, progress.contentVersion),
                )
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