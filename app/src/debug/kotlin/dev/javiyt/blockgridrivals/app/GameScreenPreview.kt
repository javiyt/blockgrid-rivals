package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.newGame

// region Previews (AC-4): empty board, a cross and a finished game.

// The IDE previews live in the debug source set: `compose.ui.tooling`
// is a debugImplementation dependency (app/build.gradle.kts), so the
// release variant cannot compile `@Preview` code from the main source
// set. Moving the previews here keeps the release APK tooling-free and
// makes `:app:assembleRelease` compile (T27 needs a profileable
// optimized build; the previews were breaking it on every base since
// the tooling dependency became debug-only). The debug build renders
// them exactly as before.

/**
 * The surface of a preview: the real [GameScreen] with idle view
 * state, inside the app theme.
 */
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