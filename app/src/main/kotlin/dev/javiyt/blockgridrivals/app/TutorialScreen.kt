package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.inspect
import dev.javiyt.blockgridrivals.engine.resolve

/**
 * The tutorial container (docs/tasks/T22.md): it observes the single
 * [TutorialViewModel.uiState] and keeps the transient selection (slot
 * and anchor) and the drag anchor as view state, never in the stable
 * state nor persisted (docs/ARCHITECTURE.md) — the same container
 * pattern as [GameRoot].
 *
 * The offered flag is recorded here, once after the first composition
 * ([LaunchedEffect], never during a recomposition): the store is
 * idempotent, so a rotation or a re-entry records nothing new
 * (docs/tasks/T22.md, AC-7).
 *
 * The board and the tray are the production composables of
 * [GameScreen] ([BoardGrid], [TrayRow]): the tutorial teaches the real
 * control «by tap or drag» (docs/tasks/T22.md, point 1) with the one
 * interaction implementation of the game, preview and rejection texts
 * included.
 */
@Composable
fun TutorialRoot(
    viewModel: TutorialViewModel,
    onExit: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()

    // Record the offered flag once, after the first composition (never
    // during a recomposition, docs/ARCHITECTURE.md); the store is
    // idempotent (AC-7).
    LaunchedEffect(Unit) {
        viewModel.markOffered()
    }

    var selectedSlot by rememberSaveable { mutableStateOf(NO_SELECTION) }
    var selectedAnchorPacked by rememberSaveable { mutableStateOf(NO_SELECTION) }
    var dragAnchor by remember { mutableStateOf<Anchor?>(null) }

    val selectedAnchor = selectedAnchorPacked.toAnchorOrNull()

    // Clear the transient interaction whenever the exercise changes or
    // ends: the selection never survives a panel (view state only).
    LaunchedEffect(uiState.exerciseIndex, uiState.phase) {
        selectedSlot = NO_SELECTION
        selectedAnchorPacked = NO_SELECTION
        dragAnchor = null
    }

    TutorialScreen(
        uiState = uiState,
        promptRes = viewModel.exercises[uiState.exerciseIndex].promptRes,
        exerciseCount = viewModel.exercises.size,
        selectedSlot = selectedSlot,
        selectedAnchor = selectedAnchor,
        dragAnchor = dragAnchor,
        onSlotTap = { slot ->
            // T49: a spent slot is a no-op, exactly like the game
            // (GameRoot.onSlotTap): the gap preserves the current
            // selection and the marked anchor.
            if (uiState.game.deal.tray.pieces.getOrNull(slot) == null) {
                return@TutorialScreen
            }
            // A new selection context clears the marked anchor and the
            // drag, exactly like the game (T09, point 1).
            selectedAnchorPacked = NO_SELECTION
            dragAnchor = null
            selectedSlot = if (selectedSlot == slot) NO_SELECTION else slot
        },
        onCellTap = { row, column ->
            // The board is blocked outside the playing phase (the same
            // guard as GameRoot: a finished session accepts no inputs).
            if (uiState.phase == TutorialPhase.PLAYING && selectedSlot != NO_SELECTION) {
                selectedAnchorPacked = row * Board.SIZE + column
                val turnBefore = uiState.game.turn
                val result = viewModel.submit(
                    TutorialIntent.Place(slot = selectedSlot, anchor = Anchor(row, column)),
                )
                if (result.game.turn > turnBefore) {
                    // A placed piece clears the selection and the anchor;
                    // a rejection leaves the state untouched (engine
                    // guarantee) and the ViewModel keeps its reason.
                    selectedSlot = NO_SELECTION
                    selectedAnchorPacked = NO_SELECTION
                    dragAnchor = null
                }
            }
        },
        onDragAnchorChange = { anchor -> dragAnchor = anchor },
        onDragRelease = {
            // Release uses exactly the anchor shown (T10 contract): the
            // same anchor the preview marked, through the serial submit.
            val anchor = dragAnchor
            dragAnchor = null
            if (anchor != null &&
                uiState.phase == TutorialPhase.PLAYING &&
                selectedSlot != NO_SELECTION
            ) {
                selectedAnchorPacked = anchor.row * Board.SIZE + anchor.column
                val turnBefore = uiState.game.turn
                val result = viewModel.submit(
                    TutorialIntent.Place(slot = selectedSlot, anchor = anchor),
                )
                if (result.game.turn > turnBefore) {
                    selectedSlot = NO_SELECTION
                    selectedAnchorPacked = NO_SELECTION
                    dragAnchor = null
                }
            }
        },
        onDragAbort = { dragAnchor = null },
        onSkip = { viewModel.submit(TutorialIntent.Skip) },
        onRepeat = { viewModel.submit(TutorialIntent.Retry) },
        onNext = { viewModel.submit(TutorialIntent.Next) },
        onExit = onExit,
        modifier = modifier,
    )
}

/**
 * Stateless composable of the tutorial (docs/tasks/T22.md): the prompt
 * header, the production board and tray while the exercise plays, and
 * the success, failure and completion panels. All the texts come from
 * resources and every interactive region carries a test tag, like
 * [GameScreen].
 *
 * The controls (Skip, Repeat and Exit) are present in every exercise
 * (AC-6): Exit — and the system Back of [AppRoot] — returns to Home;
 * Repeat restarts the current exercise (the same intent as the failure
 * retry, AC-4: retrying never advances). The success panel reads the
 * delta of the last move — points, completed lines and collected gems —
 * straight from the engine, so exercise 2 shows the two lines of the
 * cross (AC-2) and exercise 3 shows the collected gem (AC-3).
 */
@Composable
fun TutorialScreen(
    uiState: TutorialUiState,
    promptRes: Int,
    exerciseCount: Int,
    selectedSlot: Int,
    selectedAnchor: Anchor?,
    dragAnchor: Anchor?,
    onSlotTap: (Int) -> Unit,
    onCellTap: (Int, Int) -> Unit,
    onDragAnchorChange: (Anchor) -> Unit,
    onDragRelease: () -> Unit,
    onDragAbort: () -> Unit,
    onSkip: () -> Unit,
    onRepeat: () -> Unit,
    onNext: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The piece of the selected slot and the preview of the marked
    // anchor, computed exactly like the game (T10): the silhouette and
    // the validity come from inspect, the candidate lines from resolve
    // over the hypothetical board. Pure queries, no effect on the state.
    val selectedShape = if (selectedSlot != NO_SELECTION) {
        uiState.game.deal.tray.pieces.getOrNull(selectedSlot)?.let { ShapeCatalog.byId(it) }
    } else {
        null
    }
    val previewAnchor = dragAnchor ?: selectedAnchor
    val preview: BoardPreview? = if (selectedShape != null && previewAnchor != null) {
        val inspection = inspect(uiState.game.board, selectedShape, previewAnchor)
        val valid = inspection.rejection == null
        val silhouette = inspection.cells.toSet()
        val candidateCells = if (valid) {
            resolve(Board.of(uiState.game.board.occupied + silhouette)).clearedCells - silhouette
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.tutorial_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.testTag("tutorial_title"),
        )
        Text(
            text = stringResource(R.string.tutorial_progress, uiState.exerciseIndex + 1, exerciseCount),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("tutorial_progress"),
        )
        Text(
            text = stringResource(promptRes),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("tutorial_prompt"),
        )
        Spacer(Modifier.height(12.dp))

        if (uiState.phase == TutorialPhase.PLAYING) {
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("board_area"),
                contentAlignment = Alignment.Center,
            ) {
                BoardGrid(
                    gameState = uiState.game,
                    preview = preview,
                    markedAnchor = previewAnchor,
                    selectedShape = selectedShape,
                    onCellTap = onCellTap,
                    onDragAnchorChange = onDragAnchorChange,
                    onDragRelease = onDragRelease,
                    onDragAbort = onDragAbort,
                    availableWidthDp = maxWidth.value,
                    availableHeightDp = maxHeight.value,
                )
            }
            TrayRow(
                gameState = uiState.game,
                selectedSlot = selectedSlot,
                onSlotTap = onSlotTap,
                modifier = Modifier.fillMaxWidth().testTag("tray"),
            )
            uiState.rejection?.let { reason ->
                // The reason of the last refused tap (T09, point 1),
                // reusing the game texts (AC-5: rejections are free).
                Text(
                    text = stringResource(reason.messageRes()),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("tutorial_rejection"),
                )
            }
        } else {
            // The terminal panels sit in the board area, centered.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("tutorial_panel_area"),
                contentAlignment = Alignment.Center,
            ) {
                when (uiState.phase) {
                    TutorialPhase.WON_EXERCISE -> TutorialSuccessPanel(uiState.lastMove)
                    TutorialPhase.LOST_EXERCISE -> TutorialFailurePanel(onRetry = onRepeat)
                    TutorialPhase.COMPLETE -> TutorialCompletePanel(onExit = onExit)
                    TutorialPhase.PLAYING -> Unit
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        if (uiState.phase != TutorialPhase.COMPLETE) {
            // The controls of every exercise (AC-6): Skip, Repeat and
            // Exit; the Next button joins them only after a won exercise.
            // In COMPLETE the only Exit is the one of the completion
            // panel, so the tag stays unique.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (uiState.phase == TutorialPhase.WON_EXERCISE) {
                    Button(
                        onClick = onNext,
                        modifier = Modifier.testTag("tutorial_next"),
                    ) {
                        Text(text = stringResource(R.string.tutorial_next))
                    }
                }
                Button(
                    onClick = onSkip,
                    modifier = Modifier.testTag("tutorial_skip"),
                ) {
                    Text(text = stringResource(R.string.tutorial_skip))
                }
                Button(
                    onClick = onRepeat,
                    modifier = Modifier.testTag("tutorial_repeat"),
                ) {
                    Text(text = stringResource(R.string.tutorial_repeat))
                }
                Button(
                    onClick = onExit,
                    modifier = Modifier.testTag("tutorial_exit"),
                ) {
                    Text(text = stringResource(R.string.tutorial_exit))
                }
            }
        }
    }
}

/**
 * The success panel of an exercise (docs/tasks/T22.md): the result and
 * the outcome of the taught move — points, completed lines and
 * collected gems — straight from the engine delta, so exercise 1 shows
 * 14 points, exercise 2 shows the two lines of the cross and exercise 3
 * shows the collected gem (AC-1/AC-2/AC-3).
 */
@Composable
private fun TutorialSuccessPanel(lastMove: dev.javiyt.blockgridrivals.engine.MoveDelta?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.tutorial_success),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("tutorial_success"),
        )
        Text(
            text = stringResource(R.string.tutorial_success_points, lastMove?.pointsEarned ?: 0L),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("tutorial_success_points"),
        )
        Text(
            text = stringResource(R.string.tutorial_success_lines, lastMove?.completedLines ?: 0),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("tutorial_success_lines"),
        )
        Text(
            text = stringResource(R.string.tutorial_success_gems, lastMove?.collectedGems ?: 0),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("tutorial_success_gems"),
        )
    }
}

/**
 * The failure panel of an exercise (docs/tasks/T22.md, AC-4): the
 * finite batches were exhausted and the retry recreates the same
 * exercise without advancing — the failure never moves to the next
 * exercise.
 */
@Composable
private fun TutorialFailurePanel(onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.tutorial_failure),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("tutorial_failure"),
        )
        Button(
            onClick = onRetry,
            modifier = Modifier.testTag("tutorial_failure_retry"),
        ) {
            Text(text = stringResource(R.string.retry_level))
        }
    }
}

/**
 * The completion panel (docs/tasks/T22.md): the tutorial closes and
 * only the Exit button remains — Back also returns to Home. The only
 * persisted record is the offered flag (AC-7).
 */
@Composable
private fun TutorialCompletePanel(onExit: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.tutorial_complete),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("tutorial_complete"),
        )
        Button(
            onClick = onExit,
            modifier = Modifier.testTag("tutorial_exit"),
        ) {
            Text(text = stringResource(R.string.tutorial_exit))
        }
    }
}
