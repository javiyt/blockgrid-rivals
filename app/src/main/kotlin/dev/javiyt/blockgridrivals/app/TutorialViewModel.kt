package dev.javiyt.blockgridrivals.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.MoveDelta
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayRejection
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.play
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase of the tutorial step shown by the view
 * (docs/tasks/T22.md): [PLAYING] the exercise session runs;
 * [WON_EXERCISE] the session reached the goals and the success panel
 * shows the outcome; [LOST_EXERCISE] the finite batches were exhausted
 * and the failure panel offers the retry; [COMPLETE] the last exercise
 * was skipped or won and the tutorial closes.
 *
 * The phase is tutorial view state, never engine state: the session
 * keeps its own [GamePhase] and the tutorial maps it here.
 */
enum class TutorialPhase { PLAYING, WON_EXERCISE, LOST_EXERCISE, COMPLETE }

/**
 * The single observable state of the tutorial (docs/ARCHITECTURE.md,
 * unidirectional data flow): the exercise in progress, its phase, the
 * campaign session it plays, the delta of the last accepted move (for
 * the success panel) and the reason of the last refused tap (transient,
 * never persisted). The tutorial never touches the game save, the
 * campaign progress or the stamps — it has no references to them
 * (docs/tasks/T22.md, AC-3: isolation by construction).
 */
data class TutorialUiState(
    /** Zero-based order of the exercise in progress. */
    val exerciseIndex: Int,

    /** Phase of the tutorial step. */
    val phase: TutorialPhase,

    /** The isolated session of the exercise; the last one after [COMPLETE]. */
    val game: GameState,

    /** Delta of the last accepted move; `null` before the first move. */
    val lastMove: MoveDelta? = null,

    /** Reason of the last refused placement; `null` when the last tap was accepted. */
    val rejection: PlayRejection? = null,
)

/**
 * User intent emitted by the tutorial view (docs/ARCHITECTURE.md): the
 * view never mutates the state, it emits intents that [TutorialViewModel]
 * serializes and forwards to the pure engine.
 */
sealed interface TutorialIntent {

    /**
     * Places the piece of tray slot [slot] (0 = A, 1 = B, 2 = C) with
     * the top-left corner of its box at [anchor]. The session identity
     * and the visible turn are attached by [TutorialViewModel.submit],
     * so a stale attempt is rejected before any effect.
     */
    data class Place(val slot: Int, val anchor: Anchor) : TutorialIntent

    /** Recreates the current exercise (the failure retry and the Repeat control). */
    data object Retry : TutorialIntent

    /** Moves to the next exercise without playing it (the Skip control). */
    data object Skip : TutorialIntent

    /** Leaves a won exercise for the next one (the Next control). */
    data object Next : TutorialIntent
}

/**
 * The tutorial ViewModel (docs/tasks/T22.md): it owns the three
 * isolated exercises and publishes a single [StateFlow] of
 * [TutorialUiState], serializing intents against the engine exactly
 * like [GameViewModel] does.
 *
 * Isolation is structural (docs/tasks/T22.md, AC-3): this ViewModel has
 * no save store, no progress store and no stamp store — it cannot
 * mutate the live game session, the record, the map or the stamps, so
 * skipping or completing the tutorial preserves them. The only
 * persistence is the single «already offered» boolean of
 * [TutorialOfferStore], recorded once from the view (never during a
 * recomposition, docs/ARCHITECTURE.md).
 *
 * Each exercise is a single-batch finite campaign session of the
 * hand-built fixture ([TutorialExercises]); the retry recreates the same
 * exercise deterministically with [newCampaignGame] — the documented
 * restart mechanism (docs/RULES.md step 5) — without advancing (AC-2:
 * «A failure allows retrying without moving to the next exercise»).
 */
class TutorialViewModel(
    private val offerStore: TutorialOfferStore,
    /** The exercises in order; the view reads the prompts from here. */
    val exercises: List<TutorialExercise> = TutorialExercises.all(),
) : ViewModel() {

    private val lock = Any()

    private val _uiState = MutableStateFlow(TutorialUiState(
        exerciseIndex = exercises[0].index,
        phase = TutorialPhase.PLAYING,
        game = newSessionFor(0),
    ))

    /** Single observable state of the tutorial (docs/ARCHITECTURE.md). */
    val uiState: StateFlow<TutorialUiState> = _uiState.asStateFlow()

    /**
     * Serializes [intent] against the visible state and forwards it to
     * the engine. Returns the state after the intent: a rejected
     * placement publishes nothing but its reason (the engine never
     * modifies the input state), and the retry and the skip are the only
     * ways the exercise changes without a played move (AC-4).
     */
    fun submit(intent: TutorialIntent): TutorialUiState = synchronized(lock) {
        val next = when (intent) {
            is TutorialIntent.Place -> place(_uiState.value, intent)

            TutorialIntent.Retry -> retry(_uiState.value)

            TutorialIntent.Skip -> advance(_uiState.value)

            TutorialIntent.Next -> {
                val current = _uiState.value
                if (current.phase == TutorialPhase.WON_EXERCISE) advance(current) else current
            }
        }
        // Publish the new state so the flow advances (the view observes
        // the same single StateFlow, docs/ARCHITECTURE.md).
        _uiState.value = next
        next
    }

    /**
     * Records that the tutorial was offered in [offerStore]; called once
     * from the view after the first composition, never during a
     * recomposition (docs/ARCHITECTURE.md). The store is idempotent, so
     * a second call — a rotation, a re-entry — records nothing new
     * (docs/tasks/T22.md, AC-7).
     */
    suspend fun markOffered() {
        offerStore.markOffered()
    }

    /**
     * Places the piece of the session: the engine validates identity,
     * turn, slot, bounds and collisions and returns the new state with
     * the visual delta, or the reason with the input state untouched
     * (docs/RULES.md step 1). The terminal phases of the session map to
     * the tutorial panels; a rejection keeps the exercise state intact
     * and surfaces its reason (AC-5: rejections are free).
     */
    private fun place(current: TutorialUiState, intent: TutorialIntent.Place): TutorialUiState {
        if (current.phase != TutorialPhase.PLAYING) return current
        val game = current.game
        val result = play(
            game,
            PlayAction(
                sessionId = game.deal.seed,
                turn = game.turn,
                slot = intent.slot,
                anchor = intent.anchor,
            ),
        )
        return when (result) {
            is PlayResult.Rejected -> current.copy(rejection = result.reason)

            is PlayResult.Accepted -> current.copy(
                game = result.state,
                lastMove = result.delta,
                rejection = null,
                phase = when (result.state.phase) {
                    GamePhase.PLAYING -> TutorialPhase.PLAYING
                    GamePhase.WON -> TutorialPhase.WON_EXERCISE
                    GamePhase.LOST -> TutorialPhase.LOST_EXERCISE
                },
            )
        }
    }

    /**
     * Recreates the current exercise from its fixture: the same
     * deterministic session, the same board and tray, zero points
     * (docs/RULES.md step 5: «Restarting a level restores its batches
     * and board»). The exercise index never advances here (AC-4).
     */
    private fun retry(current: TutorialUiState): TutorialUiState =
        current.copy(
            phase = TutorialPhase.PLAYING,
            game = newSessionFor(current.exerciseIndex),
            lastMove = null,
            rejection = null,
        )

    /**
     * Leaves the current exercise for the next one, or completes the
     * tutorial after the last one. The only advance of the tutorial
     * (AC-4): the skip advances without playing, the next only after a
     * won exercise.
     */
    private fun advance(current: TutorialUiState): TutorialUiState {
        val next = current.exerciseIndex + 1
        return if (next >= exercises.size) {
            current.copy(phase = TutorialPhase.COMPLETE)
        } else {
            TutorialUiState(
                exerciseIndex = exercises[next].index,
                phase = TutorialPhase.PLAYING,
                game = newSessionFor(next),
            )
        }
    }

    /** The fresh isolated session of the exercise at [index]. */
    private fun newSessionFor(index: Int): GameState =
        newCampaignGame(exercises[index].level, TutorialExercises.CONTENT_VERSION)

    /**
     * Constructor-injection factory (docs/ARCHITECTURE.md): [MainActivity]
     * does not build loose dependencies, and the same factory re-resolves
     * the same instance on recreation (rotation).
     */
    class Factory(private val offerStore: TutorialOfferStore) : ViewModelProvider.Factory {

        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(TutorialViewModel::class.java)) {
                "unexpected ViewModel type ${modelClass.name}"
            }

            @Suppress("UNCHECKED_CAST")
            return TutorialViewModel(offerStore) as T
        }
    }
}