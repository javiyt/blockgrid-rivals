package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import java.time.LocalDate

/**
 * Rewards of the wins (docs/tasks/T20.md): the stamp calendar and the
 * mosaic gallery, reachable from Home (AC-5).
 *
 * The calendar is a rolling window of [REWARDS_CALENDAR_DAYS] days
 * anchored on the app's only clock ([GameViewModel.today], injectable
 * in tests): one cell per date, stamped when the store reports the
 * date — one stamp per date, no penalty for missing a day
 * (docs/RULES.md, AC-1). A missing day is simply an empty cell: the
 * calendar never invents a stamp nor punishes an absence.
 *
 * The gallery derives the tiles of each chapter mosaic from the
 * unlocks ([MosaicResolver], AC-2): a tile is revealed when its level
 * is complete, so completing the eight distinct levels of a chapter
 * completes the mosaic and repeating a level reveals no more pieces.
 * The art is original and geometric ([MosaicArt], docs/RULES.md: «Own
 * mosaic art»): a deterministic composition per chapter drawn on a
 * canvas from pure data — no external assets and no SDK (AGENTS.md).
 *
 * Every cell and tile carries a test tag and its state word as a
 * content description (stamped/no stamp, revealed/locked), so the
 * instrumented tests never depend on colors. The catalog failure path
 * (docs/tasks/T12.md, point 3) keeps the calendar alive — stamps are
 * win data, never catalog data — and the gallery explains the error.
 */

/** Days shown by the rolling calendar window (five weeks). */
private const val REWARDS_CALENDAR_DAYS = 35

/** Side (dp) of one calendar cell. */
private const val STAMP_CELL_DP = 40

/** Side (dp) of one mosaic tile. */
private const val MOSAIC_TILE_DP = 44

/** Gap (dp) between the calendar rows and the mosaic tiles. */
private const val REWARDS_GAP_DP = 8

@Composable
fun RewardsScreen(
    viewModel: GameViewModel,
    campaignResult: CampaignLoadResult,
    modifier: Modifier = Modifier,
) {
    // The observable models: the stamps of the store and the unlocks of
    // the progress model. Both are data of the wins, never of the UI;
    // `null` stores simply show an empty calendar and a locked gallery.
    val dailyStamps = viewModel.stampStore?.stamps?.collectAsState()?.value ?: emptyList()
    val stampSet = dailyStamps.toSet()
    val progress = viewModel.progressStore?.progress?.collectAsState()?.value ?: emptyMap()
    val campaign = (campaignResult as? CampaignLoadResult.Success)?.campaign

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.rewards_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.testTag("rewards_title"),
        )
        Spacer(Modifier.height(REWARDS_GAP_DP.dp))

        // The stamp calendar (AC-1): one cell per date of the window,
        // stamped when the store reports it. The window is anchored on
        // the injected date source, so the tests render a fixed window.
        Text(
            text = stringResource(R.string.rewards_calendar_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("rewards_calendar_title"),
        )
        Spacer(Modifier.height(REWARDS_GAP_DP.dp))
        Column(modifier = Modifier.testTag("rewards_calendar")) {
            if (dailyStamps.isEmpty()) {
                Text(
                    text = stringResource(R.string.rewards_no_stamps),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("rewards_no_stamps"),
                )
                Spacer(Modifier.height(REWARDS_GAP_DP.dp))
            }
            val today = viewModel.today()
            val firstDay = today.minusDays((REWARDS_CALENDAR_DAYS - 1).toLong())
            (0 until REWARDS_CALENDAR_DAYS).chunked(7).forEach { week ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    week.forEach { offset ->
                        val date = firstDay.plusDays(offset.toLong())
                        StampCell(date = date, stamped = date.toEpochDay() in stampSet)
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
        Spacer(Modifier.height(REWARDS_GAP_DP.dp * 2))

        // The mosaic gallery (AC-2): one card per chapter, derived from
        // the unlocks. A broken catalog keeps the calendar alive and
        // explains the error here (T12, point 3).
        Text(
            text = stringResource(R.string.rewards_gallery_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("rewards_gallery_title"),
        )
        Spacer(Modifier.height(REWARDS_GAP_DP.dp))
        val progressStore = viewModel.progressStore
        if (campaign == null || progressStore == null) {
            Text(
                text = stringResource(R.string.campaign_unavailable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("campaign_error"),
            )
        } else {
            Column(modifier = Modifier.testTag("rewards_gallery")) {
                campaign.levels.groupBy { it.chapter }.toSortedMap().forEach { (chapter, chapterLevels) ->
                    MosaicCard(
                        chapter = chapter,
                        levels = chapterLevels,
                        progress = progress,
                    )
                    Spacer(Modifier.height(REWARDS_GAP_DP.dp))
                }
            }
        }
    }
}

/**
 * One day of the calendar: the day number and, when stamped, the stamp
 * mark. The state word (stamped/no stamp) is published as a content
 * description, so the instrumented tests never depend on colors.
 */
@Composable
private fun StampCell(date: LocalDate, stamped: Boolean) {
    val stateWord = stringResource(
        if (stamped) R.string.stamp_word_stamped else R.string.stamp_word_empty,
    )
    val description = stringResource(R.string.stamp_cell_description, date.toString(), stateWord)
    val backgroundColor = if (stamped) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Column(
        modifier = Modifier
            .size(STAMP_CELL_DP.dp)
            .background(color = backgroundColor, shape = RoundedCornerShape(6.dp))
            .semantics { contentDescription = description }
            .testTag("stamp_cell_$date"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = date.dayOfMonth.toString(),
            style = MaterialTheme.typography.bodySmall,
        )
        if (stamped) {
            Text(
                text = stringResource(R.string.stamp_mark),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * One chapter mosaic (AC-2): the header, the eight tiles in two rows
 * of four and the progress line. The tiles are revealed by
 * [MosaicResolver] from the unlocks — a derived function, never a
 * second source of truth — and the art of each tile is the original
 * geometric composition of [MosaicArt].
 */
@Composable
private fun MosaicCard(
    chapter: Int,
    levels: List<CampaignLevel>,
    progress: Map<String, LevelProgress>,
) {
    val revealed = MosaicResolver.revealedTiles(progress, levels)
    val revealedCount = revealed.count { it }
    val complete = MosaicResolver.isComplete(progress, levels)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mosaic_chapter_$chapter"),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = chapterTitle(chapter),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(REWARDS_GAP_DP.dp))
            revealed.chunked(4).forEachIndexed { rowIndex, rowRevealed ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowRevealed.forEachIndexed { columnIndex, isRevealed ->
                        MosaicTile(
                            chapter = chapter,
                            tileIndex = rowIndex * 4 + columnIndex,
                            revealed = isRevealed,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            if (complete) {
                Text(
                    text = stringResource(R.string.mosaic_complete),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("mosaic_complete_$chapter"),
                )
            } else {
                Text(
                    text = stringResource(
                        R.string.mosaic_progress,
                        revealedCount,
                        levels.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("mosaic_progress_$chapter"),
                )
            }
        }
    }
}

/**
 * One tile of a chapter mosaic: the revealed tiles draw the fragments
 * of [MosaicArt] on the canvas, the locked ones stay empty. The state
 * word (revealed/locked) is published as a content description.
 */
@Composable
private fun MosaicTile(chapter: Int, tileIndex: Int, revealed: Boolean) {
    val stateWord = stringResource(
        if (revealed) R.string.mosaic_tile_revealed else R.string.mosaic_tile_locked,
    )
    val description = stringResource(
        R.string.mosaic_tile_description,
        tileIndex + 1,
        chapter,
        stateWord,
    )
    val backgroundColor = if (revealed) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val fragmentColor = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(MOSAIC_TILE_DP.dp)
            .background(color = backgroundColor, shape = RoundedCornerShape(6.dp))
            .semantics { contentDescription = description }
            .testTag("mosaic_tile_${chapter}_$tileIndex"),
        contentAlignment = Alignment.Center,
    ) {
        if (revealed) {
            // Pure data, deterministic per tile: the same inputs always
            // produce the same art (no clock, no random state).
            val fragments = MosaicArt.fragments(chapter, tileIndex)
            Canvas(modifier = Modifier.fillMaxSize()) {
                fragments.forEach { fragment -> drawFragment(fragment, fragmentColor) }
            }
        }
    }
}

/** Draws one geometric fragment of a mosaic tile, in unit-square coordinates. */
private fun DrawScope.drawFragment(fragment: MosaicFragment, color: Color) {
    val centerX = fragment.x * size.width
    val centerY = fragment.y * size.height
    val half = fragment.size * size.width
    when (fragment.kind) {
        MosaicFragmentKind.CIRCLE -> drawCircle(
            color = color,
            radius = half,
            center = Offset(centerX, centerY),
        )

        MosaicFragmentKind.SQUARE -> drawRect(
            color = color,
            topLeft = Offset(centerX - half, centerY - half),
            size = Size(half * 2f, half * 2f),
        )

        MosaicFragmentKind.DIAMOND -> drawPath(
            path = Path().apply {
                moveTo(centerX, centerY - half)
                lineTo(centerX + half, centerY)
                lineTo(centerX, centerY + half)
                lineTo(centerX - half, centerY)
                close()
            },
            color = color,
        )

        MosaicFragmentKind.BAR -> drawRect(
            color = color,
            topLeft = Offset(centerX - half, centerY - half / 3f),
            size = Size(half * 2f, half * 2f / 3f),
        )
    }
}