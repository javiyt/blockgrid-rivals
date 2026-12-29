package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.Offset
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.Shape
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import dev.javiyt.blockgridrivals.engine.inspect
import dev.javiyt.blockgridrivals.engine.newGame

/** Value of a transient selection when nothing is selected. */
const val NO_SELECTION: Int = -1

/** Gap (dp) between the header, the board and the tray. */
private const val SECTION_GAP_DP = 8

/** Side (dp) of one tray slot. */
private const val TRAY_SLOT_SIZE_DP = 72

/** Side (dp) of one cell inside the tray preview of a piece. */
private const val MINI_CELL_SIZE_DP = 12

/**
 * Container with state (docs/tasks/T08.md, point 1): it observes the
 * single [GameViewModel.state] and keeps the transient selection (slot
 * and anchor) as view state, never in the stable [GameState] nor
 * persisted (docs/ARCHITECTURE.md). The selection survives a
 * configuration change through [rememberSaveable] (Int-packed, the
 * engine models are not saveable by themselves).
 *
 * The container emits intents; it never executes moves during a
 * recomposition (docs/ARCHITECTURE.md).
 */
@Composable
fun GameRoot(viewModel: GameViewModel, modifier: Modifier = Modifier) {
    val gameState by viewModel.state.collectAsState()
    var selectedSlot by rememberSaveable { mutableStateOf(NO_SELECTION) }
    var selectedAnchorPacked by rememberSaveable { mutableStateOf(NO_SELECTION) }

    val selectedAnchor = selectedAnchorPacked.toAnchorOrNull()

    GameScreen(
        gameState = gameState,
        selectedSlot = selectedSlot,
        selectedAnchor = selectedAnchor,
        onSlotTap = { slot ->
            selectedSlot = if (selectedSlot == slot) NO_SELECTION else slot
        },
        onCellTap = { row, column ->
            if (selectedSlot != NO_SELECTION) {
                val result = viewModel.submit(
                    GameIntent.Place(slot = selectedSlot, anchor = Anchor(row, column)),
                )
                if (result is PlayResult.Accepted) {
                    // A placed piece clears the selection; a rejection
                    // keeps it so the user can pick another anchor.
                    selectedSlot = NO_SELECTION
                    selectedAnchorPacked = NO_SELECTION
                }
            }
        },
        modifier = modifier,
    )
}

private fun Int.toAnchorOrNull(): Anchor? =
    if (this in 0 until Board.SIZE * Board.SIZE) {
        Anchor(this / Board.SIZE, this % Board.SIZE)
    } else {
        null
    }

/**
 * Stateless composable (docs/tasks/T08.md, point 1): renders the stable
 * [GameState] plus the transient selection. All the texts come from
 * resources and every interactive region carries a test tag for the
 * tests (AC-4; point 3 of the sheet).
 */
@Composable
fun GameScreen(
    gameState: GameState,
    selectedSlot: Int,
    selectedAnchor: Anchor?,
    onSlotTap: (Int) -> Unit,
    onCellTap: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Preview cells of the selected piece at the selected anchor: a pure
    // query (no effect on the state). Empty when nothing is selected.
    val previewCells: Set<Cell>? =
        if (selectedSlot != NO_SELECTION && selectedAnchor != null) {
            gameState.deal.tray.pieces.getOrNull(selectedSlot)?.let { piece ->
                val shape = ShapeCatalog.byId(piece)
                inspect(gameState.board, shape, selectedAnchor).cells.toSet()
            }
        } else {
            null
        }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = BoardGeometry.EDGE_MARGIN_DP.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PointsHeader(
            gameState = gameState,
            modifier = Modifier.fillMaxWidth().testTag("points_header"),
        )
        Spacer(Modifier.height(SECTION_GAP_DP.dp))
        BoxWithConstraints(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("board_area"),
            contentAlignment = Alignment.Center,
        ) {
            BoardGrid(
                gameState = gameState,
                previewCells = previewCells,
                onCellTap = onCellTap,
                availableWidthDp = maxWidth.value,
                availableHeightDp = maxHeight.value,
            )
        }
        Spacer(Modifier.height(SECTION_GAP_DP.dp))
        TrayRow(
            gameState = gameState,
            selectedSlot = selectedSlot,
            onSlotTap = onSlotTap,
            modifier = Modifier.fillMaxWidth().testTag("tray"),
        )
        if (gameState.phase == GamePhase.LOST) {
            Spacer(Modifier.height(SECTION_GAP_DP.dp))
            Text(
                text = stringResource(R.string.game_over),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("game_over"),
            )
        }
    }
}

@Composable
private fun PointsHeader(gameState: GameState, modifier: Modifier) {
    Column(modifier) {
        Text(
            text = stringResource(R.string.points_header, gameState.points),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.turn_label, gameState.turn),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * 8×8 grid with the single geometry of [BoardGeometry]: one cell side
 * for rows and columns (square cells), sized to fit the available area
 * (AC-2). Each cell carries its `cell_row_column` test tag; the
 * occupancy comes from [GameState.board].
 */
@Composable
private fun BoardGrid(
    gameState: GameState,
    previewCells: Set<Cell>?,
    onCellTap: (Int, Int) -> Unit,
    availableWidthDp: Float,
    availableHeightDp: Float,
) {
    val cellSize = BoardGeometry.cellSizeFor(availableWidthDp, availableHeightDp).dp
    val gap = BoardGeometry.CELL_GAP_DP.dp
    val boardDescription = stringResource(R.string.board_description)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .semantics { contentDescription = boardDescription },
    ) {
        repeat(Board.SIZE) { row ->
            Row {
                repeat(Board.SIZE) { column ->
                    val cell = Cell(row, column)
                    val color = when {
                        previewCells?.contains(cell) == true -> MaterialTheme.colorScheme.tertiary
                        gameState.board.contains(cell) -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    Box(
                        modifier = Modifier
                            .size(cellSize)
                            .background(color = color, shape = RoundedCornerShape(2.dp))
                            .clickable { onCellTap(row, column) }
                            .testTag("cell_${row}_${column}"),
                    )
                    if (column < Board.SIZE - 1) Spacer(Modifier.width(gap))
                }
            }
            if (row < Board.SIZE - 1) Spacer(Modifier.height(gap))
        }
    }
}

/** Tray with the three fixed slots A, B and C (indices 0, 1, 2). */
@Composable
private fun TrayRow(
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
            val slotLabel = stringResource(
                when (slot) {
                    0 -> R.string.slot_a
                    1 -> R.string.slot_b
                    else -> R.string.slot_c
                },
            )
            val pieceLabel = piece?.let { ShapeCatalog.byId(it).name }
                ?: stringResource(R.string.slot_empty)
            TraySlot(
                piece = piece,
                selected = slot == selectedSlot,
                contentDescription = stringResource(
                    R.string.tray_slot_description,
                    slotLabel,
                    pieceLabel,
                ),
                onTap = { onSlotTap(slot) },
                modifier = Modifier.testTag("tray_slot_$slot"),
            )
        }
    }
}

@Composable
private fun TraySlot(
    piece: PieceId?,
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
                shape = RoundedCornerShape(8.dp),
            )
            .clickable(onClick = onTap)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (piece != null) {
            PiecePreview(shape = ShapeCatalog.byId(piece))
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

// region Previews (AC-4): empty board, a cross and a finished game.

@Composable
private fun PreviewSurface(gameState: GameState) {
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            GameScreen(
                gameState = gameState,
                selectedSlot = NO_SELECTION,
                selectedAnchor = null,
                onSlotTap = {},
                onCellTap = { _, _ -> },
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