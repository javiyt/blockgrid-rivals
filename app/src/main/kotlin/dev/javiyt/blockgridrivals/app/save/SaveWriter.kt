package dev.javiyt.blockgridrivals.app.save

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State of the serialized save writer (docs/tasks/T18.md, AC-3).
 *
 * [Idle] is the state before the first write; [Saved] carries the revision
 * that reached the disk; [Failed] keeps the reason of the last refused
 * write and the retained snapshot that [SaveWriter.retrySave] re-enqueues.
 * The UI observes this flow to show the save-failure banner with its
 * «Retry» button (docs/tasks/T18.md, D7).
 */
sealed interface SaveState {
    data object Idle : SaveState
    data class Saved(val revision: Long) : SaveState
    data class Failed(val reason: String) : SaveState
}

/**
 * Serialized save writer (docs/tasks/T18.md, D2): every accepted game
 * action enqueues the document that represents the state after the move,
 * and a single coroutine consumer writes the documents one by one in
 * arrival order, so disk updates never interleave with each other nor run
 * concurrently with the game action that produced them.
 *
 * Each document carries a monotonic [SaveDocument.revision]; a document
 * whose revision is not newer than the last written one is dropped, so an
 * out-of-order or retried write can never regress the file. A refused
 * write keeps the snapshot in [retained] and publishes [SaveState.Failed];
 * [retrySave] re-enqueues that snapshot idempotently — it rewrites the
 * same document and never re-runs the game action (AC-3).
 *
 * The writer owns no game state: it only persists documents it is given,
 * which keeps the engine boundary intact (docs/ARCHITECTURE.md).
 */
class SaveWriter(
    private val store: GameSaveStore,
    scope: CoroutineScope,
) {

    private val channel = Channel<SaveDocument>(Channel.UNLIMITED)

    private val lock = Any()

    /** Highest revision that reached the disk; documents at or below are dropped. */
    private var lastSavedRevision: Long = 0L

    /** The last document whose write was refused; `null` once a newer write succeeds. */
    private var retained: SaveDocument? = null

    private val _state = MutableStateFlow<SaveState>(SaveState.Idle)

    /** Observed by the UI to show the save-failure banner (D7). */
    val state: StateFlow<SaveState> = _state.asStateFlow()

    init {
        // One consumer, one write at a time, in arrival order (FIFO).
        scope.launch {
            for (document in channel) {
                write(document)
            }
        }
    }

    /**
     * Enqueues [document] for writing. Never blocks and never throws: the
     * channel is unbounded and the consumer is the only writer. A document
     * whose revision is not newer than the last written one is dropped by
     * the consumer, not here, so the decision lives next to the revision
     * bookkeeping.
     */
    fun enqueue(document: SaveDocument) {
        channel.trySend(document)
    }

    /**
     * Re-enqueues the retained snapshot of the last refused write
     * (docs/tasks/T18.md, AC-3). Idempotent: with nothing retained it is
     * a no-op, and re-enqueuing a snapshot whose revision is not newer
     * than the last written one is dropped by the consumer. The retained
     * snapshot is the document that was refused, so retrying rewrites the
     * same game state and never re-runs the game action.
     */
    fun retrySave() {
        val snapshot = synchronized(lock) { retained } ?: return
        channel.trySend(snapshot)
    }

    private suspend fun write(document: SaveDocument) {
        val stale = document.revision <= synchronized(lock) { lastSavedRevision }
        if (stale) {
            // A newer revision already reached the disk: this document
            // would regress the file, so it is dropped silently.
            return
        }
        when (val outcome = store.save(document)) {
            is SaveOutcome.Saved -> synchronized(lock) {
                lastSavedRevision = maxOf(lastSavedRevision, document.revision)
                retained = null
                _state.value = SaveState.Saved(document.revision)
            }

            is SaveOutcome.Rejected -> fail(document, outcome.reason)

            is SaveOutcome.IoError -> fail(
                document,
                outcome.cause.message ?: "the save file could not be written",
            )
        }
    }

    private fun fail(document: SaveDocument, reason: String) {
        synchronized(lock) {
            retained = document
            _state.value = SaveState.Failed(reason)
        }
    }
}