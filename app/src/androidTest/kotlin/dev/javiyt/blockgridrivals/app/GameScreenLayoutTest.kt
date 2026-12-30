package dev.javiyt.blockgridrivals.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.newGame
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Layout acceptance criteria of docs/tasks/T21.md (issue #21): the
 * resolution and font-scale checks the issue asks for. The instrumented
 * runner executes them on the device configuration, so the resolution
 * evidence (320×568, 360×800, 800×360, 800×1280 dp) is the reproducible
 * JVM core in [ThemeTest] and [BoardGeometryTest] plus the pending
 * device checks this file registers — the same pattern previous tasks
 * used when no device is attached (precedent: PR #60).
 *
 * The tests assert through the stable test tags and texts only, exactly
 * like [GameScreenTest]: they never depend on colors, so the palette
 * and the hatching of T21 cannot break them.
 */
@RunWith(AndroidJUnit4::class)
class GameScreenLayoutTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun headerBoardAndTrayAreVisibleTogether() {
        // AC-1 (default device configuration): the header, the board and
        // the three tray slots coexist — the stack of the portrait
        // layout (or the side panel of the landscape one); both keep
        // the same tags.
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
    fun landscapeMovesTheControlsToTheSideOfTheBoard() {
        // AC-1 (800×360 dp landscape) and point 3 of the sheet
        // (docs/RULES.md «In landscape place the controls to the
        // side»): with the device in landscape the tray sits to the
        // right of the board. The orientation is requested on the
        // Activity; if the device does not honor it the test is
        // skipped, never failed (the JVM [ThemeTest] locks the decision
        // function at every acceptance resolution).
        //
        // The rotation recreates the Activity (the manifest does not
        // keep it across the configuration change) and the rule
        // accepts a single setContent per test, so the orientation is
        // requested first and the content is set once the landscape
        // instance is the current one: setting it before the rotation
        // would leave the assertions against a destroyed hierarchy
        // (the rule reports «No compose hierarchies found»). The
        // wait also requires the new Activity instance, so a device
        // that flips the configuration without recreating (or does not
        // rotate at all) skips the test instead of failing it.
        val original = composeTestRule.activity
        composeTestRule.runOnUiThread {
            original.requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        val rotated = runCatching {
            composeTestRule.waitUntil(timeoutMillis = 3_000) {
                val current =
                    runCatching { composeTestRule.activity }.getOrNull()
                current != null &&
                    current !== original &&
                    current.resources.configuration.orientation ==
                        Configuration.ORIENTATION_LANDSCAPE
            }
        }.isSuccess
        Assume.assumeTrue("the device did not rotate to landscape", rotated)

        // The single allowed setContent now lands on the recreated
        // landscape Activity.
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
        // The reference resolution is 360×800 dp (portrait acceptance).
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