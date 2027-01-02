package dev.javiyt.blockgridrivals.app.harness

import android.content.Context
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import dev.javiyt.blockgridrivals.app.AssetCampaignTextSource
import dev.javiyt.blockgridrivals.app.CampaignProgressStore
import dev.javiyt.blockgridrivals.app.GameIntent
import dev.javiyt.blockgridrivals.app.GameViewModel
import dev.javiyt.blockgridrivals.app.SeedSource
import dev.javiyt.blockgridrivals.app.StampStore
import dev.javiyt.blockgridrivals.app.loadCampaign
import dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.play
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.robolectric.Shadows.shadowOf

/**
 * The shared JVM environment of the migrated journeys (T42,
 * docs/tasks/T42.md point 4): a Robolectric copy of the androidTest
 * harness of T25 (docs/tasks/T25.md, implementation point 1) — an
 * injectable seed, a temporary store per test, semantics-based
 * assertions and bounded condition waits — never arbitrary pauses,
 * never colors.
 *
 * Everything here is test-only: the file lives under `app/src/test`
 * and runs on the JVM through Robolectric, never in the app (T25 AC-3:
 * the fixtures do not appear as production options). The journeys build
 * the real production classes ([GameViewModel], `AppRoot`, the real
 * [DataStoreGameSaveStore]) with the seams the model already exposes;
 * [MainActivity] is never launched in isolation because it hard-wires
 * the process singletons (`DataStoreGameSaveStore.shared`,
 * `StampStore()`, …) and would break the preference isolation of the
 * suite (docs/tasks/T25.md, plan section 1).
 *
 * The helpers deduplicate the fixtures copy-pasted across the existing
 * journey files ([GameScreenTest], [AccessibilityNavigationTest],
 * [GameScreenFeedbackTest], [RewardsJourneyTest]); migrating those
 * files onto this harness is an optional follow-up, not part of T25.
 */

// region Fixtures (test-only, per test).

/**
 * Deterministic seed source: every deal of the session comes from the
 * same fixed seed, so the journeys are reproducible (the precedent of
 * the JVM [GameViewModelSaveTest] fixture, shared here for the
 * instrumented suite).
 */
class FixedSeedSource(private val seed: Long) : SeedSource {
    override fun nextSeed(): Long = seed
}

/**
 * A real save store over a per-test directory: the journeys round-trip
 * through the real DataStore document, never through a fake, and the
 * [org.junit.rules.TemporaryFolder] of each test isolates the
 * preferences between tests (T25, implementation point 1). Never use
 * [DataStoreGameSaveStore.shared] here: the process singleton would
 * leak state between tests.
 */
fun tempSaveStore(directory: File): DataStoreGameSaveStore =
    DataStoreGameSaveStore(directory)

/**
 * A fresh in-memory stamp calendar: one instance per test, so no stamp
 * leaks between journeys (the constructor takes the initial stamps,
 * the [RewardsJourneyTest] precedent).
 */
fun freshStampStore(initialStamps: List<Long> = emptyList()): StampStore =
    StampStore(initialStamps)

/**
 * The real packaged campaign, loaded through the production asset
 * reader (the [RewardsJourneyTest] and [HomeAndMapScreenTest]
 * precedent): the journeys never invent levels.
 */
fun realCampaign(): Campaign {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val result = loadCampaign(AssetCampaignTextSource(context))
    check(result is CampaignLoadResult.Success) { "expected Success but got $result" }
    return result.campaign
}

/**
 * The progress store seeded with the real level ids, so the Adventure
 * entries of Home behave exactly like in production.
 */
fun progressStoreFor(campaign: Campaign): CampaignProgressStore =
    CampaignProgressStore(campaign.levels.map { it.id })

/**
 * The reproducible reference day of the daily challenge (epochDay 0,
 * 1970-01-01): the day whose mirrored L01 victory is the reference
 * case of docs/RULES.md and of [RewardsJourneyTest]. The daily
 * challenge itself runs on the real catalog ([realCampaign]): the day
 * only selects the level ([GameViewModel.todayProvider]).
 */
fun dailyDate(): LocalDate = LocalDate.ofEpochDay(0)

// endregion

// region Moves without the UI (the engine probe).

/**
 * Plays the first anchor accepted for [slot] in the live session of
 * [viewModel] and returns that anchor. The anchor is discovered with
 * the pure engine probe (`play`), never hardcoded, so the helper keeps
 * working across seeds and pieces (the [GameViewModelSaveTest]
 * precedent). The submit goes through the ViewModel, so the move also
 * runs the save transaction when a store is present.
 */
fun placeFirstAcceptedMove(viewModel: GameViewModel, slot: Int): Anchor {
    val state = viewModel.state.value
    for (row in 0 until Board.SIZE) {
        for (column in 0 until Board.SIZE) {
            val anchor = Anchor(row, column)
            val probe = play(state, PlayAction(state.deal.seed, state.turn, slot, anchor))
            if (probe is PlayResult.Accepted) {
                val result = viewModel.submit(GameIntent.Place(slot = slot, anchor = anchor))
                check(result is PlayResult.Accepted) {
                    "the accepted probe must be accepted by the ViewModel"
                }
                return anchor
            }
        }
    }
    throw AssertionError("no accepted move for slot $slot")
}

// endregion

// region Bounded waits (never arbitrary pauses).

/** The default ceiling of a condition wait: generous, but bounded. */
const val DEFAULT_TIMEOUT_MS: Long = 5_000L

/** The polling interval of [awaitCondition]. */
private const val POLL_INTERVAL_MS: Long = 10L

/**
 * Waits until [condition] holds, polling the (thread-safe) flows of
 * the model until [timeoutMillis]. This is the sanctioned way to wait
 * for the async save/load transactions of the real store: a bounded
 * condition wait, not a fixed pause (T25, implementation point 1:
 * «semantics and a test clock instead of arbitrary pauses»). Fails
 * the test with [description] on timeout, so a stall is diagnosed,
 * never masked.
 *
 * JVM adaptation (T42, docs/tasks/T42.md point 4): under Robolectric's
 * PAUSED looper (the default since 4.4) the shadowed SystemClock is
 * frozen and main-looper tasks do not run unless idled, so the
 * deadline is bounded with the real monotonic clock (System.nanoTime,
 * never the shadowed SystemClock) and every poll idles the main
 * looper before sleeping, so posted tasks run.
 */
fun awaitCondition(
    description: String,
    timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
    condition: () -> Boolean,
) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (!condition()) {
        if (System.nanoTime() >= deadline) {
            fail("timed out after ${timeoutMillis}ms waiting for: $description")
        }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(POLL_INTERVAL_MS)
    }
}

// endregion

// region Semantics assertions (the state words of the app, never colors).

/** One frame of the test clock: the settle step of the feedback tests. */
const val LAYOUT_FRAME_MS: Long = 16L

/** State words published as content descriptions by the app (strings.xml). */
const val MARKER_SELECTED: String = "Selected"
const val MARKER_OCCUPIED: String = "occupied"
const val MARKER_EMPTY: String = "empty"
const val MARKER_ANCHOR: String = "Anchor"
const val MARKER_STAMPED: String = "stamped"
const val MARKER_NO_STAMP: String = "no stamp"

/** Runs the pending recomposition and one frame (the settle of
 * [GameScreenFeedbackTest]): with the clock held, a state change
 * updates the semantics tree but the layout only catches up when a
 * frame runs. */
fun ComposeContentTestRule.settle() {
    waitForIdle()
    mainClock.advanceTimeBy(LAYOUT_FRAME_MS)
}

/** Content description of the node with [testTag], joined as text. */
fun ComposeContentTestRule.descriptionOf(testTag: String): String =
    onNodeWithTag(testTag)
        .fetchSemanticsNode()
        .config
        .getOrElseNullable(SemanticsProperties.ContentDescription) { null }
        ?.joinToString(" ")
        .orEmpty()

/** Text of the node with [testTag], joined as text. */
fun ComposeContentTestRule.textOf(testTag: String): String =
    onNodeWithTag(testTag)
        .fetchSemanticsNode()
        .config
        .getOrElseNullable(SemanticsProperties.Text) { null }
        ?.joinToString("") { it.text }
        .orEmpty()

/** The cell (row, column) of the board is occupied. */
fun ComposeContentTestRule.assertCellOccupied(row: Int, column: Int) {
    val description = descriptionOf("cell_${row}_${column}")
    assertTrue(
        "cell ($row, $column) must be occupied but got: $description",
        description.contains(MARKER_OCCUPIED),
    )
}

/** The cell (row, column) of the board is empty. */
fun ComposeContentTestRule.assertCellEmpty(row: Int, column: Int) {
    val description = descriptionOf("cell_${row}_${column}")
    assertTrue(
        "cell ($row, $column) must be empty but got: $description",
        description.contains(MARKER_EMPTY),
    )
}

/** The tray slot [slot] is the selected one. */
fun ComposeContentTestRule.assertSlotSelected(slot: Int) {
    val description = descriptionOf("tray_slot_$slot")
    assertTrue(
        "slot $slot must be selected but got: $description",
        description.contains(MARKER_SELECTED),
    )
}

/** The board marks the anchor (row, column) as the pending placement. */
fun ComposeContentTestRule.assertAnchorMarked(row: Int, column: Int) {
    val description = descriptionOf("cell_${row}_${column}")
    assertTrue(
        "the anchor ($row, $column) must be marked but got: $description",
        description.contains(MARKER_ANCHOR),
    )
}

// endregion

// region Interactions.

/**
 * Drags on the board from the center of cell (fromRow, fromColumn) to
 * the center of cell (toRow, toColumn), in small steps so the drag
 * passes the touch slop and the board sees a real drag (the
 * [GameScreenTest] precedent).
 */
fun ComposeContentTestRule.dragOnBoard(
    fromRow: Int,
    fromColumn: Int,
    toRow: Int,
    toColumn: Int,
) {
    val grid = onNodeWithTag("board_grid").fetchSemanticsNode()
    val gridLeft = grid.boundsInRoot.left
    val gridTop = grid.boundsInRoot.top

    fun cellCenterLocal(row: Int, column: Int): Offset {
        val bounds = onNodeWithTag("cell_${row}_${column}")
            .fetchSemanticsNode()
            .boundsInRoot
        return Offset(
            (bounds.left + bounds.right) / 2f - gridLeft,
            (bounds.top + bounds.bottom) / 2f - gridTop,
        )
    }

    val start = cellCenterLocal(fromRow, fromColumn)
    val end = cellCenterLocal(toRow, toColumn)
    val steps = 6
    val stepX = (end.x - start.x) / steps
    val stepY = (end.y - start.y) / steps
    onNodeWithTag("board_grid").performTouchInput {
        down(start)
        repeat(steps) { moveBy(Offset(stepX, stepY)) }
        up()
    }
}

/**
 * Triggers the system Back the way the Activity does: the dispatcher
 * invokes the enabled `BackHandler` callback, which returns to Home on
 * every route but Home (docs/tasks/T15.md, point 1; the
 * [RewardsJourneyTest] precedent).
 */
fun AndroidComposeTestRule<*, *>.pressBack() {
    activity.onBackPressedDispatcher.onBackPressed()
}

// endregion