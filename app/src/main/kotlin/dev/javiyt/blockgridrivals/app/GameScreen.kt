package dev.javiyt.blockgridrivals.app

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.app.save.SaveState
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.CampaignProgress
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.Offset
import dev.javiyt.blockgridrivals.engine.PlayRejection
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.Shape
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import dev.javiyt.blockgridrivals.engine.inspect
import dev.javiyt.blockgridrivals.engine.mirrored
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.resolve
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Value of a transient selection when nothing is selected. */
const val NO_SELECTION: Int = -1

/**
 * Transient preview of the drag or of the marked anchor (T10): the
 * silhouette from [inspect], the validity of the anchor and the
 * candidate lines from [resolve] over the hypothetical board. Pure
 * view data: it is never stored in the stable state nor persisted
 * (docs/ARCHITECTURE.md).
 *
 * `internal` since T22 (docs/tasks/T22.md): the tutorial reuses the
 * production board through [BoardGrid] and [TrayRow] so it teaches the
 * real tap and drag control with the one interaction implementation;
 * no logic or signature changes.
 */
internal data class BoardPreview(
    val silhouette: Set<Cell>,
    val valid: Boolean,
    val candidateCells: Set<Cell>,
)

/**
 * The outcome of the last confirmed action (docs/tasks/T23.md,
 * AC-3): the single live summary for screen readers. It changes only
 * on an accepted or a rejected placement — never on a cursor move, a
 * selection or a preview — and it is transient view state, never
 * stored in the stable state nor persisted.
 *
 * Public because [GameScreen] is a public entry point and carries it
 * as a parameter type (the engine types it exposes are public too).
 */
data class LastAction(
    val accepted: Boolean,
    val points: Long,
    val turn: Long,
    val streak: Int,
    val rejection: PlayRejection?,
)

/** Side (dp) of one tray slot. */
private const val TRAY_SLOT_SIZE_DP = 72

/** Side (dp) of one cell inside the tray preview of a piece. */
private const val MINI_CELL_SIZE_DP = 12

/**
 * Frames the end-panel focus request (T23, AC-6) waits for the
 * attachment of its focus node: the panel is composed with the phase
 * flip, but the attachment of the button that carries the
 * [FocusRequester] can lag the effect by one or more frames (the test
 * clock defers effects to frames and slow compositions defer the
 * attachment), and requesting focus on an unattached requester throws
 * «FocusRequester is not initialized». The budget bounds the wait so
 * a panel that never attaches — off screen, nothing to focus — is
 * never an error nor a hang.
 */
private const val END_PANEL_FOCUS_FRAME_BUDGET: Int = 4

/**
 * Container with state (docs/tasks/T08.md, point 1): it observes the
 * single [GameViewModel.state] and keeps the transient selection (slot
 * and anchor) as view state, never in the stable [GameState] nor
 * persisted (docs/ARCHITECTURE.md). The selection survives a
 * configuration change through [rememberSaveable] (Int-packed, the
 * engine models are not saveable by themselves).
 *
 * The rejection reason (docs/tasks/T09.md, point 1) is also transient
 * view state: it explains why the last tap was refused and is never
 * stored in the stable state nor persisted. The container emits intents;
 * it never executes moves during a recomposition (docs/ARCHITECTURE.md).
 *
 * The drag anchor (docs/tasks/T10.md) is transient view state too: the
 * anchor shown while the finger moves over the board. A drag is
 * cancelled (anchor `null`) on release, on interruption, on a second
 * pointer, on a size change or when the finger leaves the allowed area.
 *
 * The campaign continuation (docs/tasks/T16.md, point 2) is wired
 * here: [onBackToMap] leaves the session for the chapter map and
 * [onNextLevel] starts the successor of the won level. The successor
 * is decided by the progress model ([CampaignProgressStore.nextLevelId]),
 * never by the UI, so L24 (the last level) shows the campaign close
 * instead of the next-level button (AC-2).
 *
 * T18 (docs/tasks/T18.md) adds: the Free record of the end panel
 * (AC-6), the save-failure banner with its retry (AC-3/D7) and the
 * cancellation of the transient interaction when the app goes to the
 * background (AC-8/D8): on `ON_STOP` the selection, the marked anchor,
 * the drag anchor and the rejection are cleared — they are view state,
 * never persisted, and the save never depends on `onStop` (the save
 * transaction runs in [GameViewModel.submit]).
 *
 * T23 (docs/tasks/T23.md) adds the cursor of the arrow navigation: the
 * packed cursor cell and the outcome of the last confirmed action are
 * transient view state — the cursor activates when a slot is selected
 * and is cleared on an accepted placement, on a restart and on
 * `ON_STOP`, never persisted (AC-8). The confirmation reuses the tap
 * path — the same anchor and the same intent as tapping the cell — so
 * the cursor and the tap produce the identical game (AC-2).
 *
 * T24 (docs/tasks/T24.md) adds the feedback container: [GameViewModel.settings]
 * is observed and the accepted placements emit their feedback once
 * through a single emitter — the transient [ClearFeedback] event for
 * the board (the flash and the points indicator), the system haptic
 * response and the short tone — each behind its own switch (AC-3).
 * The event is view state like the selection: it is cleared on
 * `ON_STOP` and on a restart, so a pause nor a reset never replays it
 * (AC-1), and a new accepted move replaces it (AC-1b). The [sound]
 * channel is injected ([NoGameSound] by default), so the existing call
 * sites keep compiling.
 */
@Composable
fun GameRoot(
    viewModel: GameViewModel,
    onBackToMap: () -> Unit = {},
    onNextLevel: (String) -> Unit = {},
    /** The audio channel of the feedback (T24); soundless by default. */
    sound: GameSound = NoGameSound,
    modifier: Modifier = Modifier,
) {
    val gameState by viewModel.state.collectAsState()
    val record by viewModel.record.collectAsState()
    val saveState by viewModel.saveState.collectAsState()
    var selectedSlot by rememberSaveable { mutableStateOf(NO_SELECTION) }
    var selectedAnchorPacked by rememberSaveable { mutableStateOf(NO_SELECTION) }
    var rejection by remember { mutableStateOf<PlayRejection?>(null) }
    var dragAnchor by remember { mutableStateOf<Anchor?>(null) }
    // T23: the cursor of the arrow navigation (the packed cell, 0..63
    // or NO_SELECTION when idle) and the outcome of the last confirmed
    // action — both transient view state, never persisted.
    var cursorPacked by rememberSaveable { mutableStateOf(NO_SELECTION) }
    var lastAction by remember { mutableStateOf<LastAction?>(null) }
    // T24: the transient feedback event of the last accepted move that
    // cleared lines and the feedback preferences of the user — the
    // event is view state (never persisted), the preferences are
    // document-level data of the ViewModel (docs/tasks/T24.md).
    var clearFeedback by remember { mutableStateOf<ClearFeedback?>(null) }
    val settings by viewModel.settings.collectAsState()
    val hapticFeedback = LocalHapticFeedback.current

    val selectedAnchor = selectedAnchorPacked.toAnchorOrNull()

    // AC-8 (D8): going to the background cancels the transient
    // interaction — the selection, the marked anchor, the drag and the
    // rejection are view state and are cleared on `ON_STOP`. The save
    // does not depend on this observer (it runs in `submit`).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                selectedSlot = NO_SELECTION
                selectedAnchorPacked = NO_SELECTION
                dragAnchor = null
                rejection = null
                // T23 (AC-8): the cursor and the live summary are view
                // state too — going to the background cancels them.
                cursorPacked = NO_SELECTION
                lastAction = null
                // T24 (AC-1): the feedback event is view state too —
                // resuming never replays the effect of the move.
                clearFeedback = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // T24 (AC-1b): the single emitter of the feedback — the tap and
    // the drag paths call this on the accepted branch, never the
    // recomposition, so one accepted move produces exactly one
    // response and fast play replaces the event instead of stacking
    // them (AC-3). Each channel respects its own switch (AC-2/AC-3):
    // with all of them off the game plays the same, without audio nor
    // vibration, and reduced motion keeps the points information as an
    // instant visual (the board renders it statically).
    val emitMoveFeedback: (PlayResult.Accepted) -> Unit = { result ->
        val delta = result.delta
        if (settings.effects && delta.clearedCells.isNotEmpty()) {
            // The visual delta travels separately from the stable state
            // (docs/ARCHITECTURE.md): the event carries the cleared
            // union and the points of this move, keyed by its turn.
            clearFeedback = ClearFeedback(
                id = result.state.turn.toInt(),
                clearedCells = delta.clearedCells,
                points = delta.pointsEarned,
                lines = delta.completedLines,
            )
        }
        if (settings.vibration) {
            // The system haptic response (T24, point 2): no permission,
            // a no-op on devices without a vibrator; the clear is a
            // stronger response than the placement.
            hapticFeedback.performHapticFeedback(
                if (delta.clearedCells.isNotEmpty()) {
                    HapticFeedbackType.LongPress
                } else {
                    HapticFeedbackType.TextHandleMove
                },
            )
        }
        if (settings.sound) {
            if (delta.clearedCells.isNotEmpty()) {
                sound.playClear()
            } else {
                sound.playPlace()
            }
        }
    }

    // The successor of the campaign level (T16, point 2): the model
    // decides it, never the UI. `null` for the last level (L24 — the
    // victory panel shows the campaign close, AC-2) and for sessions
    // without a progress model.
    val nextLevelId = viewModel.progressStore?.let { store ->
        gameState.campaign?.let { campaign -> store.nextLevelId(campaign.levelId) }
    }

    // The daily stamp indicator (T20): the model records the stamp of
    // the event date in the same transaction as the victory, so the
    // panel reads the store and never decides what is stamped. The
    // store is observed, so the indicator appears with the panel.
    val dailyStamps = viewModel.stampStore?.stamps?.collectAsState()?.value ?: emptyList()
    val challengeEpochDay = gameState.challengeDate?.toEpochDay()
    val dailyStamped = gameState.mode == GameMode.DAILY &&
        challengeEpochDay != null &&
        challengeEpochDay in dailyStamps

    GameScreen(
        gameState = gameState,
        selectedSlot = selectedSlot,
        selectedAnchor = selectedAnchor,
        dragAnchor = dragAnchor,
        rejection = rejection,
        // T23: the cursor and the live summary of the confirmed
        // actions (AC-2/AC-3).
        cursor = cursorPacked.toCursorOrNull(),
        onCursorMove = { deltaRow, deltaColumn ->
            // The arrows move the cursor within the board (0..7 on
            // both axes); the box clamp happens on the anchor
            // (BoardGeometry.anchorForCursor), not on the cursor.
            // Moving the cursor is a new selection context, so the
            // transient rejection and the marked anchor are cleared
            // (T09, point 1).
            val current = cursorPacked.toCursorOrNull()
            val row = ((current?.row ?: 0) + deltaRow).coerceIn(0, Board.SIZE - 1)
            val column = ((current?.column ?: 0) + deltaColumn).coerceIn(0, Board.SIZE - 1)
            cursorPacked = row * Board.SIZE + column
            rejection = null
            selectedAnchorPacked = NO_SELECTION
        },
        onCursorCancel = {
            // Escape cancels the interaction: the same cancellation as
            // tapping the selected slot again (T09, point 1).
            selectedSlot = NO_SELECTION
            selectedAnchorPacked = NO_SELECTION
            rejection = null
            cursorPacked = NO_SELECTION
        },
        lastAction = lastAction,
        // T24: the transient feedback event and the feedback
        // preferences; the sound and the haptics are consumed in this
        // container, the board renders the visual event.
        clearFeedback = clearFeedback,
        settings = settings,
        onClearFeedbackFinished = { finishedId ->
            // Only the event the indicator finished is removed: a
            // stale completion never clears a newer event (AC-1b).
            if (clearFeedback?.id == finishedId) {
                clearFeedback = null
            }
        },
        onSlotTap = { slot ->
            // A new selection context (selecting another slot or
            // cancelling) clears the transient rejection and the marked
            // anchor (T09, point 1).
            rejection = null
            selectedAnchorPacked = NO_SELECTION
            val selecting = selectedSlot != slot
            selectedSlot = if (selecting) slot else NO_SELECTION
            // T23 (AC-5): selecting a slot activates the cursor at the
            // origin cell (0, 0); tapping the selected slot again
            // cancels the selection and deactivates the cursor.
            cursorPacked = if (selecting) 0 else NO_SELECTION
        },
        onCellTap = { row, column ->
            // The board is blocked at game over (T09, point 2): a
            // finished session accepts no game inputs (docs/RULES.md
            // step 4), so no intent is dispatched in the LOST phase.
            if (gameState.phase == GamePhase.PLAYING && selectedSlot != NO_SELECTION) {
                // Mark the tapped anchor before sending (T09, point 1).
                // A rejection keeps it so the user can pick another
                // anchor; an acceptance clears it with the selection.
                selectedAnchorPacked = row * Board.SIZE + column
                val result = viewModel.submit(
                    GameIntent.Place(slot = selectedSlot, anchor = Anchor(row, column)),
                )
                if (result is PlayResult.Accepted) {
                    // A placed piece clears the selection and the anchor;
                    // the points are announced from the engine state.
                    selectedSlot = NO_SELECTION
                    selectedAnchorPacked = NO_SELECTION
                    rejection = null
                    // T23: the accepted placement clears the cursor and
                    // updates the single live summary (AC-3).
                    cursorPacked = NO_SELECTION
                    val placed = result.state
                    lastAction = LastAction(
                        accepted = true,
                        points = placed.points,
                        turn = placed.turn,
                        streak = placed.streak,
                        rejection = null,
                    )
                    // T24: one feedback response per accepted move
                    // (AC-1b) — the single emitter, never the
                    // recomposition.
                    emitMoveFeedback(result)
                } else if (result is PlayResult.Rejected) {
                    // An invalid position keeps the selection and
                    // explains the reason (T09, point 1).
                    rejection = result.reason
                    // T23: a rejected placement also updates the live
                    // summary — one announcement per confirmed action,
                    // the reason included (AC-1: errors are understood).
                    lastAction = LastAction(
                        accepted = false,
                        points = gameState.points,
                        turn = gameState.turn,
                        streak = gameState.streak,
                        rejection = result.reason,
                    )
                }
            }
        },
        onDragAnchorChange = { anchor ->
            // The finger moved: the preview shows this anchor (T10).
            dragAnchor = anchor
        },
        onDragRelease = {
            // Release uses exactly the anchor shown (T10): the same
            // anchor the preview marked, through the serial submit. A
            // cancelled drag (no anchor) submits nothing.
            val anchor = dragAnchor
            dragAnchor = null
            if (anchor != null &&
                gameState.phase == GamePhase.PLAYING &&
                selectedSlot != NO_SELECTION
            ) {
                selectedAnchorPacked = anchor.row * Board.SIZE + anchor.column
                val result = viewModel.submit(
                    GameIntent.Place(slot = selectedSlot, anchor = anchor),
                )
                if (result is PlayResult.Accepted) {
                    selectedSlot = NO_SELECTION
                    selectedAnchorPacked = NO_SELECTION
                    rejection = null
                    // T23: the accepted placement clears the cursor and
                    // updates the single live summary (AC-3).
                    cursorPacked = NO_SELECTION
                    val placed = result.state
                    lastAction = LastAction(
                        accepted = true,
                        points = placed.points,
                        turn = placed.turn,
                        streak = placed.streak,
                        rejection = null,
                    )
                    // T24: one feedback response per accepted move
                    // (AC-1b) — the single emitter, never the
                    // recomposition.
                    emitMoveFeedback(result)
                } else if (result is PlayResult.Rejected) {
                    // The engine guard discarded a stale attempt: the
                    // state is untouched and the reason is explained.
                    rejection = result.reason
                    lastAction = LastAction(
                        accepted = false,
                        points = gameState.points,
                        turn = gameState.turn,
                        streak = gameState.streak,
                        rejection = result.reason,
                    )
                }
            }
        },
        onDragAbort = {
            // Interruption, second pointer, size change or leaving the
            // allowed area: the drag is cancelled, nothing is submitted.
            dragAnchor = null
        },
        onRestart = {
            // «Another game»: full reset with a new session identity
            // (T09, point 3). The transient view state is cleared too.
            // In a campaign session «Another game» is the retry of the
            // same level (T16, point 2): restart recreates it
            // deterministically (docs/RULES.md «Restarting a level
            // restores its batches and board»).
            selectedSlot = NO_SELECTION
            selectedAnchorPacked = NO_SELECTION
            rejection = null
            dragAnchor = null
            // T23: the cursor and the live summary are view state too.
            cursorPacked = NO_SELECTION
            lastAction = null
            // T24: the feedback event is view state too — a restart
            // never replays the effect of the previous session.
            clearFeedback = null
            viewModel.restart()
        },
        nextLevelId = nextLevelId,
        onBackToMap = onBackToMap,
        onNextLevel = { levelId ->
            // T24: the successor starts a new session — the transient
            // feedback event of the previous session never replays
            // (AC-1): a victory won with a clearing move could still
            // carry its event into the new session.
            clearFeedback = null
            onNextLevel(levelId)
        },
        record = record,
        saveFailed = saveState is SaveState.Failed,
        onRetrySave = { viewModel.retrySave() },
        dailyStamped = dailyStamped,
        modifier = modifier,
    )
}

internal fun Int.toAnchorOrNull(): Anchor? =
    if (this in 0 until Board.SIZE * Board.SIZE) {
        Anchor(this / Board.SIZE, this % Board.SIZE)
    } else {
        null
    }

/** The packed cursor cell of T23, or `null` when the cursor is idle. */
internal fun Int.toCursorOrNull(): Cell? =
    if (this in 0 until Board.SIZE * Board.SIZE) {
        Cell(this / Board.SIZE, this % Board.SIZE)
    } else {
        null
    }

/**
 * Stateless composable (docs/tasks/T08.md, point 1): renders the stable
 * [GameState] plus the transient selection. All the texts come from
 * resources and every interactive region carries a test tag for the
 * tests (AC-4; point 3 of the sheet).
 *
 * At game over (docs/tasks/T09.md, points 2–3) the board is blocked by
 * the caller, the final score and «Another game» are shown, and a
 * rejected tap explains its reason through [rejection].
 *
 * The drag (docs/tasks/T10.md) adds [dragAnchor] and the drag
 * callbacks: while a piece is selected, a drag on the grid moves the
 * preview anchor and the release submits it through [onDragRelease].
 * The preview (silhouette, validity and candidate lines) is computed
 * here from the pure engine queries [inspect] and [resolve]; it is
 * transient view data, never part of the stable state.
 *
 * The campaign session (docs/tasks/T16.md) adds [nextLevelId] and the
 * continuation callbacks: the HUD shows the pending lines and gems of
 * the goals plus the remaining batches (point 1), the gem cells of the
 * level carry their own mark (point 1), and the end panel offers the
 * result with retry, map and — on a victory with a successor — the next
 * level; the last level (L24) shows the campaign close instead (point 2,
 * AC-2). The Free session keeps its terminal panel untouched.
 *
 * T18 (docs/tasks/T18.md) adds [record] — the Free record line of the
 * terminal panel (AC-6) — and the save-failure banner with [onRetrySave]
 * (AC-3/D7): when the last write failed, the banner warns and offers a
 * retry that rewrites the retained snapshot without replaying the move.
 *
 * T19 (docs/tasks/T19.md) adds the daily challenge: the session plays
 * the mirrored variant of the board and of the piece geometries, so the
 * selection preview and the tray render the mirrored shapes
 * ([Shape.mirrored], the engine derives them from the mode — the
 * geometry is never stored); the header shows the challenge date and
 * the mirror indicator, and the end panels offer the retry of the same
 * day. The goals counter is the campaign HUD: the daily session carries
 * the finite batches and the goals of the level of the day.
 *
 * T20 (docs/tasks/T20.md) adds the daily stamp indicator: the daily
 * victory panel shows the stamp of the event date when the store
 * reports it — the model records the stamp before the panel appears,
 * in the same save transaction as the victory, so the panel never
 * decides what is stamped (AC-1/AC-3).
 *
 * T21 (docs/tasks/T21.md) adds the visual identity: the theme of
 * [BlockGridTheme] applied by the Activity, the cells distinguished by
 * fill, hatch and outline instead of color alone (AC-3), the score with
 * more weight than the record and the long numbers legible (point 2),
 * and the landscape layout that moves the controls to the side of the
 * board (point 3; docs/RULES.md «In landscape place the controls to the
 * side»). The test tags and the semantics are identical in both
 * layouts, so the instrumented tests never depend on the orientation.
 *
 * T23 (docs/tasks/T23.md) adds the accessible controls without
 * dragging: [cursor] and its callbacks drive the arrow navigation (the
 * preview follows the cursor through [BoardGeometry.anchorForCursor]
 * and the confirmation reuses the tap path — AC-2), [lastAction] feeds
 * the single live summary of the confirmed actions (AC-3), the tray
 * slots describe their pieces in words (AC-4) and the primary button
 * of the end panels takes the focus when the game ends (AC-6). Every
 * new parameter has a default, so the direct callers (tests, previews
 * and the tutorial) stay unchanged.
 *
 * T24 (docs/tasks/T24.md) adds the feedback rendering: [clearFeedback]
 * is the transient event of the last accepted move that cleared lines
 * — the board flashes the cleared union and shows a points indicator
 * ([ClearFeedbackOverlay]) — and [settings] carries the feedback
 * switches: with [FeedbackSettings.effects] off nothing is rendered
 * (AC-2), with [FeedbackSettings.reducedMotion] the indicator is the
 * instant alternative (no motion, points kept, AC-2) and
 * [onClearFeedbackFinished] removes the event when its window ends
 * (AC-3: no residues). The parameters have defaults, so the direct
 * callers stay unchanged.
 */
@Composable
fun GameScreen(
    gameState: GameState,
    selectedSlot: Int,
    selectedAnchor: Anchor?,
    dragAnchor: Anchor?,
    rejection: PlayRejection?,
    onSlotTap: (Int) -> Unit,
    onCellTap: (Int, Int) -> Unit,
    onDragAnchorChange: (Anchor) -> Unit,
    onDragRelease: () -> Unit,
    onDragAbort: () -> Unit,
    onRestart: () -> Unit,
    nextLevelId: String? = null,
    onBackToMap: () -> Unit = {},
    onNextLevel: (String) -> Unit = {},
    record: Long = 0L,
    saveFailed: Boolean = false,
    onRetrySave: () -> Unit = {},
    /** The daily victory stamped the calendar date of the event (T20). */
    dailyStamped: Boolean = false,
    /**
     * The cursor cell of the arrow navigation (T23): while a piece is
     * selected and the game is playing, the cursor drives the preview
     * and its confirmation reuses the tap path. `null` when the cursor
     * is inactive.
     */
    cursor: Cell? = null,
    /** Moves the cursor by `(deltaRow, deltaColumn)` cells (T23). */
    onCursorMove: (Int, Int) -> Unit = { _, _ -> },
    /** Cancels the cursor interaction (T23: Escape). */
    onCursorCancel: () -> Unit = {},
    /** The outcome of the last confirmed action (T23, AC-3). */
    lastAction: LastAction? = null,
    /**
     * The transient feedback event of the last accepted move that
     * cleared lines (T24); `null` when idle. The board renders it once
     * (flash + points indicator) and reports its end through
     * [onClearFeedbackFinished].
     */
    clearFeedback: ClearFeedback? = null,
    /** The feedback switches of the user (T24). */
    settings: FeedbackSettings = FeedbackSettings(),
    /**
     * Removes the feedback event [finishedId] once its window ended
     * (T24, AC-3: no residues after the effect).
     */
    onClearFeedbackFinished: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // The piece of the selected slot, if any: the drag needs the shape
    // to compute the anchor under the finger (T10). The daily challenge
    // (T19) plays the mirrored geometry of each piece within its box,
    // so the preview and the tray render the mirrored shape — the same
    // geometry [play] resolves for the mode.
    val selectedShape: Shape? =
        if (selectedSlot != NO_SELECTION) {
            gameState.deal.tray.pieces.getOrNull(selectedSlot)?.let {
                val shape = ShapeCatalog.byId(it)
                if (gameState.mode == GameMode.DAILY) shape.mirrored() else shape
            }
        } else {
            null
        }

    // The cursor anchor (T23): while a piece is selected and the game
    // is playing, the cursor cell is the desired top-left of the box,
    // clamped by BoardGeometry.anchorForCursor (AC-3: the four edges
    // stay reachable). The drag in progress wins over everything (T10)
    // and the marked anchor wins over the cursor (a rejection keeps its
    // anchor marked, T09 point 1).
    val cursorAnchor =
        if (selectedShape != null && cursor != null && gameState.phase == GamePhase.PLAYING) {
            BoardGeometry.anchorForCursor(cursor, selectedShape.width, selectedShape.height)
        } else {
            null
        }

    // The anchor that drives the preview and the marker: a drag in
    // progress wins over the marked anchor (T10), which wins over the
    // cursor (T23).
    val previewAnchor = dragAnchor ?: selectedAnchor ?: cursorAnchor

    // T23 (AC-6): the primary action of the end panel receives the
    // focus when the game ends — a keyboard, d-pad or switch user
    // lands on the action that continues the game. The requester is
    // attached to «Another game» (Free) and to «Retry» (campaign and
    // daily panels); only one panel is composed at a time, so a single
    // requester serves them all. Each button also carries
    // Modifier.focusable(): the requester alone does not make the node
    // focusable — a Material3 Button is not focusable by itself in
    // this Compose version — and a request on a non-focusable node is
    // accepted by the platform but never grants the focus, so AC-6
    // would stay silent.
    val endPanelFocus = remember { FocusRequester() }
    LaunchedEffect(gameState.phase) {
        if (gameState.phase != GamePhase.PLAYING) {
            // The panel is composed with the phase flip, but its focus
            // node is attached only when the frame runs: with the test
            // clock (and any deferred composition) the attachment can
            // lag this effect by one or more frames, and requesting
            // focus on an unattached requester throws. Wait the frames
            // and retry until the request lands (bounded by
            // [END_PANEL_FOCUS_FRAME_BUDGET]); on a live device the
            // first frame already attaches the panel, so the request
            // costs one frame — the focus still lands on the action
            // that continues the game (AC-6).
            var attempts = 0
            while (attempts < END_PANEL_FOCUS_FRAME_BUDGET) {
                withFrameNanos { }
                attempts++
                val requested = try {
                    endPanelFocus.requestFocus()
                    true
                } catch (_: IllegalStateException) {
                    // Not attached yet: the next frame may attach it.
                    false
                }
                if (requested) break
            }
        }
    }

    // The cursor confirmation (T23): the same anchor computation as
    // the Enter key on the board, through the same tap path — the
    // identical intent as tapping the cell (AC-2).
    val onCursorConfirm: () -> Unit = {
        val shape = selectedShape
        val cursorCell = cursor
        if (shape != null && cursorCell != null && gameState.phase == GamePhase.PLAYING) {
            val anchor = BoardGeometry.anchorForCursor(cursorCell, shape.width, shape.height)
            onCellTap(anchor.row, anchor.column)
        }
    }

    // The cursor controls appear only while navigating a piece during
    // play (T23): the same guard as the drag.
    val cursorControlsActive = selectedShape != null && gameState.phase == GamePhase.PLAYING

    // Preview of the selected piece at the preview anchor: the
    // silhouette and the validity come from inspect; the candidate
    // lines come from resolve over the hypothetical board (T10).
    // Both are pure queries without effect on the state.
    val preview: BoardPreview? =
        if (selectedShape != null && previewAnchor != null) {
            val inspection = inspect(gameState.board, selectedShape, previewAnchor)
            val valid = inspection.rejection == null
            val silhouette = inspection.cells.toSet()
            val candidateCells = if (valid) {
                resolve(Board.of(gameState.board.occupied + silhouette)).clearedCells - silhouette
            } else {
                emptySet()
            }
            BoardPreview(
                silhouette = silhouette,
                valid = valid,
                candidateCells = candidateCells,
            )
        } else {
            null
        }

    // T21 (docs/tasks/T21.md, point 3): the layout adapts to the space
    // available. Portrait keeps the T08 stack (header → board → tray);
    // when the space is wider than tall (800×360 dp and similar) the
    // board and the controls sit side by side (docs/RULES.md «In
    // landscape place the controls to the side»). The test tags and the
    // content descriptions are identical in both layouts. The board
    // keeps the single geometry of [BoardGeometry] in both branches, so
    // the touch mapping of the drag stays aligned (point 3).
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = BoardGeometry.EDGE_MARGIN_DP.dp),
    ) {
        if (sideBySideLayout(maxWidth.value, maxHeight.value)) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight().testTag("board_area"),
                    contentAlignment = Alignment.Center,
                ) {
                    BoxWithConstraints {
                        BoardGrid(
                            gameState = gameState,
                            preview = preview,
                            markedAnchor = previewAnchor,
                            selectedShape = selectedShape,
                            onCellTap = onCellTap,
                            onDragAnchorChange = onDragAnchorChange,
                            onDragRelease = onDragRelease,
                            onDragAbort = onDragAbort,
                            cursor = cursor,
                            onCursorMove = onCursorMove,
                            onCursorCancel = onCursorCancel,
                            availableWidthDp = maxWidth.value,
                            availableHeightDp = maxHeight.value,
                        )
                        // T24 (docs/tasks/T24.md): the transient feedback
                        // overlay — aligned to the centered grid with the
                        // same geometry BoardGrid computes; it never takes
                        // part in the layout of the board (AC-3: the
                        // controls stay free during the effect).
                        ClearFeedbackOverlay(
                            feedback = clearFeedback,
                            settings = settings,
                            availableWidthDp = maxWidth.value,
                            availableHeightDp = maxHeight.value,
                            onFinished = onClearFeedbackFinished,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
                Spacer(Modifier.width(PANEL_GAP_DP.dp))
                // The side panel holds the controls; it scrolls when the
                // content exceeds the height (font scale 150%, long
                // scores), so nothing overlaps (AC-2).
                Column(
                    modifier = Modifier
                        .width(SIDE_PANEL_WIDTH_DP.dp)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                ) {
                    GameHeaderSection(gameState = gameState)
                    GameControlsSection(
                        gameState = gameState,
                        selectedSlot = selectedSlot,
                        rejection = rejection,
                        saveFailed = saveFailed,
                        cursor = if (cursorControlsActive) cursor else null,
                        onCursorMove = onCursorMove,
                        onCursorConfirm = onCursorConfirm,
                        lastAction = lastAction,
                        endPanelFocus = endPanelFocus,
                        onSlotTap = onSlotTap,
                        onRestart = onRestart,
                        nextLevelId = nextLevelId,
                        onBackToMap = onBackToMap,
                        onNextLevel = onNextLevel,
                        record = record,
                        dailyStamped = dailyStamped,
                        onRetrySave = onRetrySave,
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GameHeaderSection(gameState = gameState)
                Spacer(Modifier.height(SECTION_GAP_DP.dp))
                BoxWithConstraints(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("board_area"),
                    contentAlignment = Alignment.Center,
                ) {
                    BoardGrid(
                        gameState = gameState,
                        preview = preview,
                        markedAnchor = previewAnchor,
                        selectedShape = selectedShape,
                        onCellTap = onCellTap,
                        onDragAnchorChange = onDragAnchorChange,
                        onDragRelease = onDragRelease,
                        onDragAbort = onDragAbort,
                        cursor = cursor,
                        onCursorMove = onCursorMove,
                        onCursorCancel = onCursorCancel,
                        availableWidthDp = maxWidth.value,
                        availableHeightDp = maxHeight.value,
                    )
                    // T24 (docs/tasks/T24.md): the transient feedback
                    // overlay — aligned to the centered grid with the
                    // same geometry BoardGrid computes; it never takes
                    // part in the layout of the board (AC-3: the
                    // controls stay free during the effect).
                    ClearFeedbackOverlay(
                        feedback = clearFeedback,
                        settings = settings,
                        availableWidthDp = maxWidth.value,
                        availableHeightDp = maxHeight.value,
                        onFinished = onClearFeedbackFinished,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                GameControlsSection(
                    gameState = gameState,
                    selectedSlot = selectedSlot,
                    rejection = rejection,
                    saveFailed = saveFailed,
                    cursor = if (cursorControlsActive) cursor else null,
                    onCursorMove = onCursorMove,
                    onCursorConfirm = onCursorConfirm,
                    lastAction = lastAction,
                    endPanelFocus = endPanelFocus,
                    onSlotTap = onSlotTap,
                    onRestart = onRestart,
                    nextLevelId = nextLevelId,
                    onBackToMap = onBackToMap,
                    onNextLevel = onNextLevel,
                    record = record,
                    dailyStamped = dailyStamped,
                    onRetrySave = onRetrySave,
                )
            }
        }
    }
}

/**
 * The header section (T21): points, turn, the campaign HUD (T16, point
 * 1) and the daily identity bar (T19). The tags are the ones the
 * instrumented tests observe (`points_header`, `campaign_hud`,
 * `daily_info`); the section is identical in the portrait stack and in
 * the landscape side panel. T21 gives the points the weight of the
 * header (point 2): `headlineMedium` for the score, `bodyMedium` for
 * the turn; long numbers wrap instead of truncating (AC-2).
 */
@Composable
private fun GameHeaderSection(gameState: GameState, modifier: Modifier = Modifier) {
    Column(modifier) {
        PointsHeader(
            gameState = gameState,
            modifier = Modifier.fillMaxWidth().testTag("points_header"),
        )
        gameState.campaign?.let { campaign ->
            // The campaign HUD (T16, point 1): pending lines and gems
            // of the goals plus the remaining batches, straight from
            // the engine state. The daily session (T19) carries the
            // same finite batches and goals, so the goals counter is
            // the same HUD.
            Spacer(Modifier.height(SECTION_GAP_DP.dp))
            CampaignHud(
                campaign = campaign,
                modifier = Modifier.fillMaxWidth().testTag("campaign_hud"),
            )
        }
        if (gameState.mode == GameMode.DAILY) {
            // The daily identity (T19): the start date the session
            // respects even across midnight and the mirror indicator.
            // The geometry itself is never shown as data: the board and
            // the tray already render the mirrored variant.
            Spacer(Modifier.height(SECTION_GAP_DP.dp))
            DailyInfoBar(
                challengeDate = gameState.challengeDate,
                modifier = Modifier.fillMaxWidth().testTag("daily_info"),
            )
        }
    }
}

/**
 * The controls section (T21): tray, rejection, save banner and the end
 * panels. It follows the board in the portrait stack and sits below
 * the header in the landscape side panel; the tags and the semantics
 * are identical, so the instrumented tests never depend on the
 * orientation. The leading gap keeps the T08 separation between the
 * board and the tray.
 */
@Composable
private fun GameControlsSection(
    gameState: GameState,
    selectedSlot: Int,
    rejection: PlayRejection?,
    saveFailed: Boolean,
    cursor: Cell?,
    onCursorMove: (Int, Int) -> Unit,
    onCursorConfirm: () -> Unit,
    lastAction: LastAction?,
    /** The focus target of the end panel primary button (T23, AC-6). */
    endPanelFocus: FocusRequester,
    onSlotTap: (Int) -> Unit,
    onRestart: () -> Unit,
    nextLevelId: String?,
    onBackToMap: () -> Unit,
    onNextLevel: (String) -> Unit,
    record: Long,
    dailyStamped: Boolean,
    onRetrySave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Spacer(Modifier.height(SECTION_GAP_DP.dp))
        TrayRow(
            gameState = gameState,
            selectedSlot = selectedSlot,
            onSlotTap = onSlotTap,
            modifier = Modifier.fillMaxWidth().testTag("tray"),
        )
        // The single live summary of T23 (AC-3): one announcement per
        // confirmed action — an accepted placement (points, turn and
        // streak) or the reason of a rejection — and nothing else: the
        // cursor moves, the selection and the previews never touch this
        // node, so no screen reader announces them continuously.
        lastAction?.let { action ->
            val summary = if (action.accepted) {
                stringResource(
                    R.string.action_summary_placed,
                    action.points,
                    action.turn,
                    action.streak,
                )
            } else {
                action.rejection?.let { stringResource(it.messageRes()) }.orEmpty()
            }
            if (summary.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .testTag("action_summary")
                        .size(1.dp)
                        .semantics {
                            contentDescription = summary
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }
        }
        // The cursor controls (T23, AC-5): the touch alternative to
        // the arrow keys and the d-pad — four arrows and the
        // confirmation, each one a 48 dp target — with the cursor
        // position for screen readers. They appear only while a piece
        // is being navigated; the 64 cells are never enlarged.
        if (cursor != null) {
            Spacer(Modifier.height(SECTION_GAP_DP.dp))
            CursorControls(
                cursor = cursor,
                onMove = onCursorMove,
                onConfirm = onCursorConfirm,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (rejection != null) {
            // The reason of the last refused tap (T09, point 1); the
            // selection stays so the user can pick another anchor.
            Text(
                text = stringResource(rejection.messageRes()),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("rejection_message"),
            )
        }
        if (saveFailed) {
            // The save-failure banner (T18, AC-3/D7): the last write
            // failed; «Retry» rewrites the retained snapshot through
            // the model — the game action is never replayed.
            Spacer(Modifier.height(SECTION_GAP_DP.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.save_failed),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("save_warning"),
                )
                Button(
                    onClick = onRetrySave,
                    modifier = Modifier.testTag("save_retry"),
                ) {
                    Text(text = stringResource(R.string.save_retry))
                }
            }
        }
        if (gameState.phase == GamePhase.LOST) {
            if (gameState.mode == GameMode.CAMPAIGN) {
                // The campaign defeat (T16, point 2): the defeat
                // explains itself and offers retry and map, never a
                // next level — a defeat records nothing and opens
                // nothing (AC-2: «On a defeat no tile is added»).
                Spacer(Modifier.height(SECTION_GAP_DP.dp))
                Text(
                    text = stringResource(R.string.campaign_defeat_message),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("campaign_lost"),
                )
                FinalScore(gameState)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onRestart,
                        modifier = Modifier.testTag("retry_level").focusRequester(endPanelFocus).focusable(),
                    ) {
                        Text(text = stringResource(R.string.retry_level))
                    }
                    Button(
                        onClick = onBackToMap,
                        modifier = Modifier.testTag("back_to_map"),
                    ) {
                        Text(text = stringResource(R.string.back_to_map))
                    }
                }
            } else if (gameState.mode == GameMode.DAILY) {
                // The daily defeat (T19): the challenge does not record
                // anything nor unlocks anything; the retry restores the
                // same day with its start date.
                Spacer(Modifier.height(SECTION_GAP_DP.dp))
                Text(
                    text = stringResource(R.string.daily_defeat_message),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("daily_lost"),
                )
                FinalScore(gameState)
                Button(
                    onClick = onRestart,
                    modifier = Modifier.testTag("retry_level").focusRequester(endPanelFocus).focusable(),
                ) {
                    Text(text = stringResource(R.string.retry_level))
                }
            } else {
                // The Free terminal panel (T09) plus the Free record
                // of T18 (AC-6): result, record and «Another game».
                Spacer(Modifier.height(SECTION_GAP_DP.dp))
                Text(
                    text = stringResource(R.string.game_over),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("game_over"),
                )
                FinalScore(gameState)
                Text(
                    text = stringResource(R.string.record_label, record),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("record_value"),
                )
                Button(
                    onClick = onRestart,
                    modifier = Modifier.testTag("another_game").focusRequester(endPanelFocus).focusable(),
                ) {
                    Text(text = stringResource(R.string.another_game))
                }
            }
        }
        if (gameState.phase == GamePhase.WON && gameState.mode == GameMode.DAILY) {
            // The daily victory (T19 + T20): the challenge records no
            // campaign victory nor unlocks anything (docs/RULES.md:
            // «The challenge does not unlock levels»), but it stamps
            // the calendar date of the event — one stamp per date, no
            // penalty for missing a day (docs/RULES.md, T20 AC-1). The
            // stamp is recorded by the ViewModel before the panel
            // appears, so the panel reads the store and never decides
            // what is stamped. The retry restores the same day with
            // its start date.
            Spacer(Modifier.height(SECTION_GAP_DP.dp))
            Text(
                text = stringResource(R.string.daily_victory_message),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("daily_won"),
            )
            if (dailyStamped) {
                Text(
                    text = stringResource(
                        R.string.daily_stamp_label,
                        gameState.challengeDate?.toString() ?: "",
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("daily_stamp"),
                )
            }
            FinalScore(gameState)
            Button(
                onClick = onRestart,
                modifier = Modifier.testTag("retry_level").focusRequester(endPanelFocus).focusable(),
            ) {
                Text(text = stringResource(R.string.retry_level))
            }
        }
        if (gameState.phase == GamePhase.WON && gameState.mode == GameMode.CAMPAIGN) {
            // The campaign victory (T16, point 2): the result, retry
            // and map, plus the next level when the model reports a
            // successor; the last level (L24) shows the campaign close
            // instead (AC-2: «L24 does not point to L25»). A victory is
            // recorded by the ViewModel before the panel appears, so
            // the panel never decides what unlocks (T15).
            val target = nextLevelId
            Spacer(Modifier.height(SECTION_GAP_DP.dp))
            Text(
                text = stringResource(R.string.campaign_victory_message),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("campaign_won"),
            )
            FinalScore(gameState)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRestart,
                    modifier = Modifier.testTag("retry_level").focusRequester(endPanelFocus).focusable(),
                ) {
                    Text(text = stringResource(R.string.retry_level))
                }
                Button(
                    onClick = onBackToMap,
                    modifier = Modifier.testTag("back_to_map"),
                ) {
                    Text(text = stringResource(R.string.back_to_map))
                }
                if (target != null) {
                    Button(
                        onClick = { onNextLevel(target) },
                        modifier = Modifier.testTag("next_level"),
                    ) {
                        Text(text = stringResource(R.string.next_level))
                    }
                } else {
                    // The campaign close (AC-2): no successor exists.
                    Text(
                        text = stringResource(R.string.campaign_complete_message),
                        modifier = Modifier.testTag("campaign_complete"),
                    )
                }
            }
        }
    }
}

/**
 * The final score of an end panel (T21, point 2): it carries more
 * weight than the record (`titleMedium` versus `bodyMedium`) and the
 * text wraps instead of truncating, so an eight-digit score stays
 * legible (AC-2). The tag is the one the instrumented tests observe
 * (`final_score`).
 */
@Composable
private fun FinalScore(gameState: GameState) {
    Text(
        text = stringResource(R.string.final_score, gameState.points),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("final_score"),
    )
}

/**
 * The campaign HUD (docs/tasks/T16.md, point 1): the pending lines and
 * gems of the goals plus the remaining batches, straight from the
 * engine state ([CampaignProgress] carries every counter, T13). The
 * loaded batch counts while it has pieces: [CampaignProgress.batchIndex]
 * advances only when the tray empties, so `trays.size - batchIndex` is
 * the number of batches left including the loaded one.
 */
@Composable
private fun CampaignHud(campaign: CampaignProgress, modifier: Modifier) {
    val pendingLines = (campaign.goalLines - campaign.lines).coerceAtLeast(0)
    val pendingGems = (campaign.goalGems - campaign.gems).coerceAtLeast(0)
    val batchesLeft = campaign.trays.size - campaign.batchIndex
    // T23 (AC-4): the goals as a single description for screen readers,
    // on top of the visible lines — the goals are stated in words, not
    // only as three separate counters.
    val goalsDescription = stringResource(
        R.string.campaign_hud_description,
        pendingLines,
        pendingGems,
        batchesLeft,
    )
    Column(modifier.semantics { contentDescription = goalsDescription }) {
        Text(
            text = stringResource(R.string.campaign_hud_lines, pendingLines),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = stringResource(R.string.campaign_hud_gems, pendingGems),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = stringResource(R.string.campaign_hud_batches, batchesLeft),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * The daily identity bar (docs/tasks/T19.md): the start date the
 * session respects even across midnight (docs/RULES.md: «If the day
 * changes during a game the start date is respected») and the mirror
 * indicator of the board. The date travels in [GameState.challengeDate]
 * — the UI never reads a clock — and the geometry is never shown as
 * data: the board and the tray already render the mirrored variant.
 */
@Composable
private fun DailyInfoBar(challengeDate: java.time.LocalDate?, modifier: Modifier) {
    Column(modifier) {
        Text(
            text = stringResource(R.string.daily_date_label, challengeDate?.toString() ?: ""),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("daily_date"),
        )
        Text(
            text = stringResource(R.string.daily_mirror_indicator),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("daily_mirror"),
        )
    }
}

/**
 * Maps an engine rejection to its explanatory string (T09, point 1).
 * The six values of [PlayRejection] are covered exhaustively, so a new
 * reason fails the build instead of rendering nothing.
 *
 * `internal` since T22: the tutorial reuses the rejection texts.
 */
internal fun PlayRejection.messageRes(): Int = when (this) {
    PlayRejection.NOT_PLAYING -> R.string.rejection_not_playing
    PlayRejection.SESSION_MISMATCH -> R.string.rejection_session_mismatch
    PlayRejection.STALE_TURN -> R.string.rejection_stale_turn
    PlayRejection.INVALID_SLOT -> R.string.rejection_invalid_slot
    PlayRejection.OUT_OF_BOUNDS -> R.string.rejection_out_of_bounds
    PlayRejection.OVERLAP -> R.string.rejection_overlap
}

@Composable
private fun PointsHeader(gameState: GameState, modifier: Modifier) {
    Column(modifier) {
        Text(
            text = stringResource(R.string.points_header, gameState.points),
            // T21 (point 2): the score carries the weight of the
            // header; a long number wraps instead of truncating (AC-2).
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            text = stringResource(R.string.turn_label, gameState.turn),
            style = MaterialTheme.typography.bodyMedium,
        )
        // T23 (AC-4): the streak line — visible text, so the streak is
        // reachable by swiping with TalkBack like the rest of the
        // header and is described in words, not by position alone.
        Text(
            text = stringResource(R.string.streak_label, gameState.streak),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * 8×8 grid with the single geometry of [BoardGeometry]: one cell side
 * for rows and columns (square cells), sized to fit the available area
 * (AC-2). Each cell carries its `cell_row_column` test tag; the
 * occupancy comes from [GameState.board]. The occupancy, the marked
 * anchor (docs/tasks/T09.md, point 1) and the drag preview
 * (docs/tasks/T10.md) are published as content descriptions so the
 * instrumented tests do not depend on colors.
 *
 * The drag (docs/tasks/T10.md) lives here: while playing with a piece
 * selected, a drag on the grid updates [onDragAnchorChange] with the
 * anchor under the finger (the box shown above it), [onDragRelease]
 * submits exactly the shown anchor and any interruption cancels it.
 * The tap path (the clickable cells) stays independent: the drag
 * detector never consumes the down, so a tap below the movement slop
 * still reaches the cell (T10 distinguishes tap from drag by movement).
 */
@Composable
internal fun BoardGrid(
    gameState: GameState,
    preview: BoardPreview?,
    markedAnchor: Anchor?,
    selectedShape: Shape?,
    onCellTap: (Int, Int) -> Unit,
    onDragAnchorChange: (Anchor) -> Unit,
    onDragRelease: () -> Unit,
    onDragAbort: () -> Unit,
    /** The cursor cell of the arrow navigation (T23); `null` when idle. */
    cursor: Cell? = null,
    /** Moves the cursor by `(deltaRow, deltaColumn)` cells (T23). */
    onCursorMove: (Int, Int) -> Unit = { _, _ -> },
    /** Cancels the cursor interaction (T23: Escape). */
    onCursorCancel: () -> Unit = {},
    availableWidthDp: Float,
    availableHeightDp: Float,
) {
    val cellSizeDp = BoardGeometry.cellSizeFor(availableWidthDp, availableHeightDp)
    val cellSize = cellSizeDp.dp
    val gap = BoardGeometry.CELL_GAP_DP.dp
    val boardDescription = stringResource(R.string.board_description)

    // Fresh callbacks without restarting the gesture: the drag runs in
    // a pointerInput block that only restarts on key changes.
    val currentOnDragAnchorChange by rememberUpdatedState(onDragAnchorChange)
    val currentOnDragRelease by rememberUpdatedState(onDragRelease)
    val currentOnDragAbort by rememberUpdatedState(onDragAbort)
    val density = LocalDensity.current.density

    // The drag is active only while playing with a piece selected
    // (T10): the tap control stays independent.
    val dragEnabled = selectedShape != null && gameState.phase == GamePhase.PLAYING

    // A second pointer cancels the drag in progress (T10 cancellation
    // rules); the flag also stops the detector from updating the anchor
    // until the next drag starts.
    val secondPointerCancel = remember { mutableStateOf(false) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .testTag("board_grid")
            .semantics { contentDescription = boardDescription }
            // T23 (AC-5): a single focus target for the whole board —
            // the 64 cells are not enlarged and do not take the focus
            // individually; the arrow keys, the d-pad and Enter act on
            // the cursor through this handler.
            .focusable()
            .onPreviewKeyEvent { event ->
                // The cursor is active only while playing with a piece
                // selected (the same guard as the drag); every other
                // key falls through to the focus system. The handler
                // reads the native event: the arrow keys and the d-pad
                // arrive as the DPAD keycodes, the confirmation as the
                // Enter keycodes (the main one and the numpad one).
                val native = event.nativeKeyEvent
                if (native.action != AndroidKeyEvent.ACTION_DOWN) {
                    return@onPreviewKeyEvent false
                }
                val activeCursor = cursor?.takeIf { dragEnabled }
                    ?: return@onPreviewKeyEvent false
                val shape = selectedShape ?: return@onPreviewKeyEvent false
                when (native.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> { onCursorMove(-1, 0); true }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { onCursorMove(1, 0); true }
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { onCursorMove(0, -1); true }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { onCursorMove(0, 1); true }
                    // Confirm reuses the tap path: the same anchor and
                    // the same intent as tapping the cell (T23, AC-2).
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER -> {
                        val anchor = BoardGeometry.anchorForCursor(
                            activeCursor, shape.width, shape.height,
                        )
                        onCellTap(anchor.row, anchor.column)
                        true
                    }
                    // Cancel (T23): Escape on a keyboard; the system
                    // Back arrives here only when the platform delivers
                    // it as a key event — the app keeps its navigation
                    // Back (T15) otherwise.
                    AndroidKeyEvent.KEYCODE_ESCAPE -> { onCursorCancel(); true }
                    else -> false
                }
            }
            .then(
                if (dragEnabled && selectedShape != null) {
                    val shape = selectedShape
                    Modifier.pointerInput(shape.id, cellSizeDp) {
                        var gestureCancelled = false
                        try {
                            detectDragGestures(
                                onDragStart = {
                                    gestureCancelled = false
                                    secondPointerCancel.value = false
                                },
                                onDrag = { change, _ ->
                                    if (!gestureCancelled && !secondPointerCancel.value) {
                                        // The pointer position is in the
                                        // grid's local space (px): convert
                                        // to dp, the space of BoardGeometry.
                                        val side = BoardGeometry.boardSideDp(cellSizeDp)
                                        val xDp = change.position.x / density
                                        val yDp = change.position.y / density
                                        if (xDp < 0f || yDp < 0f || xDp >= side || yDp >= side) {
                                            // The finger left the allowed
                                            // area: cancel the drag (T10).
                                            gestureCancelled = true
                                            currentOnDragAbort()
                                        } else {
                                            val anchor = BoardGeometry.dragAnchorAt(
                                                xDp = xDp,
                                                yDp = yDp,
                                                cellSizeDp = cellSizeDp,
                                                width = shape.width,
                                                height = shape.height,
                                            )
                                            // null = gap: keep the last
                                            // anchor shown (T10).
                                            if (anchor != null) {
                                                currentOnDragAnchorChange(anchor)
                                            }
                                        }
                                    }
                                },
                                onDragEnd = {
                                    if (gestureCancelled || secondPointerCancel.value) {
                                        currentOnDragAbort()
                                    } else {
                                        // Release: submit the shown anchor.
                                        currentOnDragRelease()
                                    }
                                },
                                onDragCancel = {
                                    // The system interrupted the gesture:
                                    // cancel, never submit (T10).
                                    gestureCancelled = true
                                    currentOnDragAbort()
                                },
                            )
                        } finally {
                            // The block restarted (size or selection
                            // change) or the scope was disposed: no drag
                            // survives it (T10 cancellation rules).
                            currentOnDragAbort()
                        }
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (dragEnabled) {
                    Modifier.pointerInput(Unit) {
                        // Watcher: a second pointer cancels the drag in
                        // progress (T10 cancellation rules). It never
                        // consumes events, so taps are unaffected.
                        awaitEachGesture {
                            val first = awaitFirstDown(requireUnconsumed = false)
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.any {
                                        it.id != first.id &&
                                            it.changedToDownIgnoreConsumed()
                                    }
                                ) {
                                    secondPointerCancel.value = true
                                    currentOnDragAbort()
                                    break
                                }
                                if (event.changes.all { !it.pressed }) break
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        repeat(Board.SIZE) { row ->
            Row {
                repeat(Board.SIZE) { column ->
                    val cell = Cell(row, column)
                    val isAnchor = markedAnchor != null &&
                        markedAnchor.row == row && markedAnchor.column == column
                    val inSilhouette = preview?.silhouette?.contains(cell) == true
                    val inCandidateLine = preview?.candidateCells?.contains(cell) == true
                    // The gem mark (T16, point 1): a gem cell of the
                    // level keeps its own color and the word «gem» in
                    // its description, so the tests never depend on
                    // colors. A gem is occupied by construction (T13).
                    val isGem = gameState.campaign?.remainingGems?.contains(cell) == true
                    // T21 (point 2): the visual state comes from the
                    // pure [cellVisualState] and the render tells the
                    // states apart by fill, hatch and outline — not by
                    // color alone (AC-3: grayscale). The gem (cross
                    // hatch) stays apart from the occupied cell
                    // (diagonal hatch), and the invalid preview (cross
                    // hatch + outline) from the valid one (solid fill +
                    // outline). The semantics below are unchanged
                    // (T09, T10, T16): the tests never depend on
                    // colors.
                    val visual = cellVisualState(
                        isOccupied = gameState.board.contains(cell),
                        isGem = isGem,
                        inSilhouette = inSilhouette,
                        previewValid = preview?.valid == true,
                        inCandidateLine = inCandidateLine,
                    )
                    val outlineColor = cellOutlineColor(MaterialTheme.colorScheme, visual)
                    val occupancy = stringResource(
                        if (gameState.board.contains(cell)) {
                            R.string.cell_occupied
                        } else {
                            R.string.cell_empty
                        },
                    )
                    // Preview markers (T10): the validity on the anchor,
                    // the silhouette and the candidate lines per cell, so
                    // the tests do not depend on colors. The gem mark of
                    // the campaign (T16) joins them.
                    val parts = ArrayList<String>(4)
                    parts += stringResource(
                        if (isAnchor) {
                            R.string.cell_anchor_description
                        } else {
                            R.string.cell_description
                        },
                        row,
                        column,
                        occupancy,
                    )
                    if (isGem) {
                        parts += stringResource(R.string.cell_gem)
                    }
                    if (isAnchor && preview != null) {
                        parts += stringResource(
                            if (preview.valid) {
                                R.string.preview_placeable
                            } else {
                                R.string.preview_blocked
                            },
                        )
                    }
                    if (inSilhouette) {
                        parts += stringResource(R.string.preview_piece)
                    }
                    if (inCandidateLine) {
                        parts += stringResource(R.string.preview_line)
                    }
                    val cellDescription = parts.joinToString(", ")
                    Box(
                        modifier = Modifier
                            .size(cellSize)
                            .background(
                                color = cellFill(MaterialTheme.colorScheme, visual),
                                shape = BlockGridShape.CELL,
                            )
                            .then(cellHatchModifier(visual, cellSize))
                            .then(
                                if (outlineColor != null) {
                                    Modifier.border(2.dp, outlineColor, BlockGridShape.CELL)
                                } else {
                                    Modifier
                                },
                            )
                            .clickable { onCellTap(row, column) }
                            .semantics { contentDescription = cellDescription }
                            .testTag("cell_${row}_${column}"),
                    )
                    if (column < Board.SIZE - 1) Spacer(Modifier.width(gap))
                }
            }
            if (row < Board.SIZE - 1) Spacer(Modifier.height(gap))
        }
    }
}

/**
 * The transient feedback overlay of the board (docs/tasks/T24.md):
 * the brief flash over the cleared union and the points indicator of
 * the last accepted move that cleared lines ([ClearFeedback]).
 *
 * The overlay is a sibling of the grid inside the board container,
 * aligned to the centered grid with the same geometry [BoardGrid]
 * computes ([BoardGeometry.cellSizeFor]): it never takes part in the
 * layout of the board, so the cells, the drag and the controls keep
 * their exact geometry and stay free during the effect (AC-3).
 *
 * The animations are keyed by the event identity ([ClearFeedback.id],
 * the turn of the move): a recomposition keeps the key and never
 * restarts nor duplicates the effect, and a new accepted move replaces
 * the previous event (AC-1b). When the window ends, [onFinished]
 * reports the identity so the owner removes exactly that event (AC-3:
 * no residues). With [FeedbackSettings.reducedMotion] the indicator is
 * the instant alternative — no motion, no fade, the points
 * information preserved (AC-2); with [FeedbackSettings.effects] off
 * nothing is rendered and the game plays the same (AC-2).
 *
 * The nodes are decorative semantics (test tags for the instrumented
 * tests): the T23 live summary already announces the points, so the
 * overlay never duplicates an announcement.
 */
@Composable
private fun ClearFeedbackOverlay(
    feedback: ClearFeedback?,
    settings: FeedbackSettings,
    availableWidthDp: Float,
    availableHeightDp: Float,
    /** Reports the end of the window for the event [id] (T24, AC-3). */
    onFinished: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (feedback != null && settings.effects) {
        val cellSizeDp = BoardGeometry.cellSizeFor(availableWidthDp, availableHeightDp)
        val cellSize = cellSizeDp.dp
        val gap = BoardGeometry.CELL_GAP_DP.dp
        val stride = cellSize + gap
        val stridePx = with(LocalDensity.current) { stride.toPx() }

        // T24 (AC-1b): the animations are keyed by the event identity —
        // a recomposition keeps the key and never restarts them; a new
        // event (a new turn) replaces the previous one.
        val flashAlpha = remember(feedback.id) { Animatable(1f) }
        val indicatorAlpha = remember(feedback.id) { Animatable(1f) }
        // The window is frame-driven in both modes: reduced motion
        // keeps the indicator static (no fade — the instant visual
        // alternative of AC-2) but the window still ends on the frame
        // clock, so the owner is notified deterministically and the
        // test clock advances it (no wall-clock dependence).
        val windowAlpha = remember(feedback.id) { Animatable(0f) }
        LaunchedEffect(feedback.id, settings.reducedMotion) {
            if (settings.reducedMotion) {
                // AC-2b: the instant alternative — the indicator holds
                // still (no motion, no fade) for the same window, so
                // the points information is preserved without
                // animation. The dummy window is the frame-driven
                // timer: it is never rendered.
                windowAlpha.animateTo(1f, tween(POINTS_INDICATOR_MS.toInt()))
            } else {
                // The flash is brief; the indicator outlives it so the
                // points stay readable without delaying the next
                // decision (AC-3: fast play is never blocked).
                launch { flashAlpha.animateTo(0f, tween(CLEAR_FLASH_MS.toInt())) }
                indicatorAlpha.animateTo(0f, tween(POINTS_INDICATOR_MS.toInt()))
            }
            onFinished(feedback.id)
        }

        Box(
            modifier = modifier.size(BoardGeometry.boardSideDp(cellSizeDp).dp),
        ) {
            if (!settings.reducedMotion) {
                // The flash over the cleared union (AC-1a): one brief
                // overlay per cleared cell, aligned to the grid — the
                // union of the completed lines, cleared once each.
                feedback.clearedCells.forEach { cell ->
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (stridePx * cell.column).roundToInt(),
                                    (stridePx * cell.row).roundToInt(),
                                )
                            }
                            .size(cellSize)
                            .alpha(flashAlpha.value)
                            .background(
                                color = MaterialTheme.colorScheme.secondary,
                                shape = BlockGridShape.CELL,
                            )
                            .testTag("clear_flash"),
                    )
                }
            }
            // The points indicator (AC-1a): the points earned by the
            // move, centered over the board — static under reduced
            // motion, fading otherwise.
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .alpha(indicatorAlpha.value)
                    .background(
                        color = MaterialTheme.colorScheme.background,
                        shape = BlockGridShape.CELL,
                    )
                    .border(2.dp, MaterialTheme.colorScheme.secondary, BlockGridShape.CELL)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("points_indicator"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.points_earned, feedback.points),
                    color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/** Tray with the three fixed slots A, B and C (indices 0, 1, 2). */
@Composable
internal fun TrayRow(
    gameState: GameState,
    selectedSlot: Int,
    onSlotTap: (Int) -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        repeat(TRAY_SIZE) { slot ->
            val piece = gameState.deal.tray.pieces[slot]
            // The tray renders the placement geometry of the mode
            // (T19): the Daily challenge mirrors each piece within its
            // box — the same geometry [play] resolves for the mode —
            // so the preview matches what the board accepts. The piece
            // label keeps the catalog name: the mirror preserves the
            // identity and the code of the original shape.
            val shape = piece?.let {
                val catalog = ShapeCatalog.byId(it)
                if (gameState.mode == GameMode.DAILY) catalog.mirrored() else catalog
            }
            val slotLabel = stringResource(
                when (slot) {
                    0 -> R.string.slot_a
                    1 -> R.string.slot_b
                    else -> R.string.slot_c
                },
            )
            // T23 (AC-4): the piece description carries the catalog
            // name, the box dimensions and the occupancy pattern, so
            // the shape is described in words, not by color alone.
            // The pattern follows the rendered geometry: the Daily
            // challenge mirrors each piece within its box (T19) and
            // the description must match what the slot shows — the
            // mirrored shape keeps the catalog name (DailyChallenge).
            val pieceLabel = shape?.let { rendered ->
                stringResource(
                    R.string.piece_description,
                    rendered.name,
                    rendered.width,
                    rendered.height,
                    PieceDescription.patternOf(rendered),
                )
            } ?: stringResource(R.string.slot_empty)
            // The selection is published as semantics too (T09, point
            // 1), so the instrumented tests do not depend on colors.
            val slotDescription = stringResource(
                if (slot == selectedSlot) {
                    R.string.tray_slot_selected_description
                } else {
                    R.string.tray_slot_description
                },
                slotLabel,
                pieceLabel,
            )
            TraySlot(
                shape = shape,
                selected = slot == selectedSlot,
                contentDescription = slotDescription,
                onTap = { onSlotTap(slot) },
                modifier = Modifier.testTag("tray_slot_$slot"),
            )
        }
    }
}

@Composable
private fun TraySlot(
    shape: Shape?,
    selected: Boolean,
    contentDescription: String,
    onTap: () -> Unit,
    modifier: Modifier,
) {
    Box(
        modifier = modifier
            .size(TRAY_SLOT_SIZE_DP.dp)
            .background(
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                shape = BlockGridShape.TRAY_SLOT,
            )
            .clickable(onClick = onTap)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (shape != null) {
            PiecePreview(shape = shape)
        }
    }
}

/** Mini rendering of the shape from the catalog offsets (no new engine code). */
@Composable
private fun PiecePreview(shape: Shape) {
    val miniCell = MINI_CELL_SIZE_DP.dp
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        repeat(shape.height) { row ->
            Row {
                repeat(shape.width) { column ->
                    Box(
                        modifier = Modifier
                            .size(miniCell)
                            .background(
                                color = if (shape.contains(Offset(row, column))) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    Color.Transparent
                                },
                            ),
                    )
                }
            }
        }
    }
}

/**
 * The cursor controls of T23 (docs/tasks/T23.md, AC-5): four arrows
 * and the confirmation — the touch alternative to the arrow keys and
 * the d-pad. Every button is a touch target of at least
 * [MIN_CONTROL_SIZE_DP] (48 dp, WCAG 2.5.5) over the ink background:
 * the arrows are outlined (ivory border and glyph, 13.58:1 measured)
 * and the confirmation is filled amber with ink (10.12:1 both ways).
 * The 64 cells of the board keep the geometry of T08/T10: no cell is
 * enlarged. The cluster appears only while a piece is being
 * navigated; the cursor position below the buttons is plain text —
 * moving the cursor never announces (AC-3).
 */
@Composable
private fun CursorControls(
    cursor: Cell,
    onMove: (Int, Int) -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.testTag("cursor_controls"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CursorButton(
                testTag = "cursor_up",
                glyphRes = R.string.cursor_glyph_up,
                descriptionRes = R.string.cursor_move_up,
                onClick = { onMove(-1, 0) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CursorButton(
                testTag = "cursor_left",
                glyphRes = R.string.cursor_glyph_left,
                descriptionRes = R.string.cursor_move_left,
                onClick = { onMove(0, -1) },
            )
            CursorButton(
                testTag = "cursor_down",
                glyphRes = R.string.cursor_glyph_down,
                descriptionRes = R.string.cursor_move_down,
                onClick = { onMove(1, 0) },
            )
            CursorButton(
                testTag = "cursor_right",
                glyphRes = R.string.cursor_glyph_right,
                descriptionRes = R.string.cursor_move_right,
                onClick = { onMove(0, 1) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary,
                ),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .size(MIN_CONTROL_SIZE_DP.dp)
                    .testTag("cursor_confirm"),
            ) {
                // The description is resolved here — the semantics
                // lambda is not a composable context.
                val confirmDescription = stringResource(R.string.cursor_confirm)
                Text(
                    text = stringResource(R.string.cursor_glyph_confirm),
                    modifier = Modifier.semantics {
                        contentDescription = confirmDescription
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        // The cursor position for screen readers (T23): plain text,
        // not a live region — moving the cursor never announces.
        Text(
            text = stringResource(
                R.string.cursor_position_description,
                cursor.row,
                cursor.column,
            ),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("cursor_position"),
        )
    }
}

/**
 * One arrow of the cursor cluster (T23): a 48 dp outlined button with
 * a glyph and a content description, so the target is described in
 * words and reaches the WCAG 2.5.5 target size.
 */
@Composable
private fun CursorButton(
    testTag: String,
    glyphRes: Int,
    descriptionRes: Int,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier
            .size(MIN_CONTROL_SIZE_DP.dp)
            .testTag(testTag),
    ) {
        // The description is resolved here — the semantics lambda is
        // not a composable context.
        val description = stringResource(descriptionRes)
        Text(
            text = stringResource(glyphRes),
            modifier = Modifier.semantics {
                contentDescription = description
            },
        )
    }
}

// region Previews (AC-4): empty board, a cross and a finished game.

/**
 * The hatch overlay of one cell (T21, point 2): ink stripes over the
 * fill — diagonal for the occupied cell, cross-hatch for the gem and
 * for the invalid preview. The pattern is the grayscale cue (AC-3): the
 * turquoise and the amber of the palette measure only ~1.2:1 against
 * each other, so states that share a fill family stay apart by shape.
 * Pure decoration: the semantics of the cell never change.
 */
@Composable
private fun cellHatchModifier(visual: CellVisual, cellSize: Dp): Modifier {
    val pattern = patternFor(visual)
    if (pattern == CellPattern.NONE) return Modifier
    val sidePx = with(LocalDensity.current) { cellSize.toPx() }

    fun stripeBrush(reverse: Boolean): Brush {
        // Compose 1.6 expresses the gradient stops as pairs (the
        // `ColorStop` type arrived in Compose 1.7, beyond this BOM).
        // The stop is (offset, color) — offset first.
        val stops = arrayOf(
            0.00f to BlockGridPalette.INK,
            0.10f to BlockGridPalette.INK,
            0.10f to Color.Transparent,
            0.50f to Color.Transparent,
            0.50f to BlockGridPalette.INK,
            0.60f to BlockGridPalette.INK,
            0.60f to Color.Transparent,
            1.00f to Color.Transparent,
        )
        // The engine also has an `Offset`; the geometry one is fully
        // qualified to keep the imports unambiguous.
        val start = if (reverse) {
            androidx.compose.ui.geometry.Offset(0f, sidePx)
        } else {
            androidx.compose.ui.geometry.Offset.Zero
        }
        val end = if (reverse) {
            androidx.compose.ui.geometry.Offset(sidePx, 0f)
        } else {
            androidx.compose.ui.geometry.Offset(sidePx, sidePx)
        }
        return Brush.linearGradient(colorStops = stops, start = start, end = end)
    }

    return if (pattern == CellPattern.CROSS) {
        Modifier.background(stripeBrush(reverse = false)).background(stripeBrush(reverse = true))
    } else {
        Modifier.background(stripeBrush(reverse = false))
    }
}

@Composable
private fun PreviewSurface(gameState: GameState) {
    BlockGridTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            GameScreen(
                gameState = gameState,
                selectedSlot = NO_SELECTION,
                selectedAnchor = null,
                dragAnchor = null,
                rejection = null,
                onSlotTap = {},
                onCellTap = { _, _ -> },
                onDragAnchorChange = {},
                onDragRelease = {},
                onDragAbort = {},
                onRestart = {},
            )
        }
    }
}

/** Empty board: the initial state of a session with the seed 0. */
@Composable
@Preview
fun PreviewEmptyBoard() {
    PreviewSurface(newGame(0L))
}

/** Board with a cross: a reproducible occupancy fixture (no catalog cross). */
@Composable
@Preview
fun PreviewCrossBoard() {
    val cross = Board.of(
        listOf(
            Cell(3, 3), Cell(2, 3), Cell(4, 3), Cell(3, 2), Cell(3, 4),
        ),
    )
    PreviewSurface(newGame(0L).copy(board = cross))
}

/** Finished game: the terminal phase of Free mode (docs/RULES.md step 4). */
@Composable
@Preview
fun PreviewFinishedGame() {
    PreviewSurface(newGame(0L).copy(phase = GamePhase.LOST))
}

// endregion