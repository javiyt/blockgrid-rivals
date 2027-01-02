package dev.javiyt.blockgridrivals.app

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Layout acceptance criteria of docs/tasks/T21.md (issue #21), migrated
 * to the JVM tier by T43 (docs/tasks/T43.md): the same journeys as the
 * instrumented [GameScreenLayoutTest] — which stays untouched as the
 * on-demand device tier — running on the JVM through Robolectric.
 *
 * The instrumented original requests the rotation at runtime and skips
 * via `Assume` when the device does not rotate. Robolectric does not
 * perform real orientation changes, so the migrated
 * [landscapeMovesTheControlsToTheSideOfTheBoard] declares the landscape
 * screen with an explicit `@Config(qualifiers = ...)` variant (the
 * 800x360 dp landscape acceptance resolution, the same one the JVM
 * [ThemeTest] locks in the decision function) and the assertion runs
 * and passes instead of being silently skipped (T43 AC-3). No migrated
 * test relies on an `Assume` skip.
 *
 * The tests assert through the stable test tags and texts only, exactly
 * like the instrumented suite: they never depend on colors, so the
 * palette and the hatching of T21 cannot break them.
 */
@RunWith(AndroidJUnit4::class)
class GameScreenLayoutTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun headerBoardAndTrayAreVisibleTogether() {
        // AC-1 (the simulated device configuration): the header, the
        // board and the three tray slots coexist — the stack of the
        // portrait layout (or the side panel of the landscape one);
        // both keep the same tags.
        setPlayingContent()

        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        composeTestRule.onNodeWithTag("board_grid").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tray").assertIsDisplayed()
        for (slot in 0..2) {
            composeTestRule.onNodeWithTag("tray_slot_$slot").assertIsDisplayed()
        }
        // The board shows its 64 cells (tag pattern cell_row_column).
        composeTestRule.onNodeWithTag("cell_0_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("cell_7_7").assertIsDisplayed()
    }

    @Test
    fun anEightDigitScoreIsShownCompleteInTheHeaderAndTheFinalPanel() {
        // AC-2: an eight-digit score stays legible — «Points: 99999999»
        // in the header and «Final score: 99999999» in the terminal
        // panel, without truncation (the text wraps, never ellipsizes).
        val gameState = newGame(0L).copy(phase = GamePhase.LOST, points = 99_999_999L)
        composeTestRule.setContent {
            BlockGridTheme {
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
                    record = 99_999_999L,
                )
            }
        }

        composeTestRule.onNodeWithText("Points: 99999999").assertIsDisplayed()
        composeTestRule.onNodeWithText("Final score: 99999999").assertIsDisplayed()
        composeTestRule.onNodeWithTag("final_score").assertIsDisplayed()
        composeTestRule.onNodeWithTag("record_value").assertIsDisplayed()
        composeTestRule.onNodeWithText("Record: 99999999").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun landscapeMovesTheControlsToTheSideOfTheBoard() {
        // AC-1 (800x360 dp landscape) and point 3 of the sheet
        // (docs/RULES.md «In landscape place the controls to the
        // side»): with the screen in landscape the tray sits to the
        // right of the board.
        //
        // T43 adaptation (docs/tasks/T43.md point 3): Robolectric does
        // not perform real orientation changes, so the landscape screen
        // is declared with the explicit qualifier above instead of the
        // instrumented `requestedOrientation` + `Assume` rotation probe
        // — the Activity launches already in landscape and the
        // assertion runs on the JVM instead of being skipped (AC-3:
        // the test passes, never skips). The orientation itself is
        // asserted so a qualifier that stops flipping the configuration
        // fails loudly instead of silently testing the portrait stack.
        assertEquals(
            "the landscape qualifier must configure a landscape screen",
            Configuration.ORIENTATION_LANDSCAPE,
            composeTestRule.activity.resources.configuration.orientation,
        )

        // The single allowed setContent lands on the landscape Activity.
        setPlayingContent()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("board_grid").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tray_slot_0").assertIsDisplayed()
        val board = composeTestRule.onNodeWithTag("board_grid")
            .fetchSemanticsNode().boundsInRoot
        val tray = composeTestRule.onNodeWithTag("tray")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "the controls should sit to the side of the board in landscape: " +
                "board=$board tray=$tray",
            tray.left >= board.right - 1f,
        )
    }

    @Test
    fun theLayoutSurvivesAFontScaleOf1_5() {
        // AC-2: at font scale 150% the header, the board and the tray
        // stay visible together — the texts wrap (they never truncate)
        // and the landscape side panel scrolls instead of clipping.
        // The font scale is provided to the composition the same way
        // the system delivers it (LocalConfiguration + LocalDensity),
        // so the check does not depend on recreating the Activity.
        // The reference resolution is 360x800 dp (portrait acceptance).
        val gameState = newGame(0L)
        composeTestRule.setContent {
            val scaled = Configuration(LocalConfiguration.current)
            scaled.fontScale = 1.5f
            CompositionLocalProvider(
                LocalConfiguration provides scaled,
                LocalDensity provides Density(LocalDensity.current.density, scaled.fontScale),
            ) {
                BlockGridTheme {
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

        composeTestRule.onNodeWithTag("points_header").assertIsDisplayed()
        composeTestRule.onNodeWithTag("board_grid").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tray").assertIsDisplayed()
        for (slot in 0..2) {
            composeTestRule.onNodeWithTag("tray_slot_$slot").assertIsDisplayed()
        }
        // The score stays legible at the larger scale.
        composeTestRule.onNodeWithText("Points: 0").assertIsDisplayed()
    }

    /** The playing screen of a reproducible session (seed 0). */
    private fun setPlayingContent() {
        composeTestRule.setContent {
            BlockGridTheme {
                GameScreen(
                    gameState = newGame(0L),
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
}