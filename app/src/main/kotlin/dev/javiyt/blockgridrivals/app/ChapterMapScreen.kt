package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult

/**
 * Chapter map of the Adventure (docs/tasks/T15.md, point 2): «Design
 * three original panels of eight tiles, global numbering and blocked,
 * open and completed states. Show the level goals before entering.»
 *
 * One panel per chapter (the included campaign has three: Dawn L01–L08,
 * Garden L09–L16 and Observatory L17–L24, docs/RULES.md), with the
 * global numbering L01–L24 on the tiles. The tile state comes from the
 * progress model ([CampaignProgressStore]), never from the UI, and is
 * published as a content description (blocked/open/completed) so the
 * instrumented tests do not depend on colors. A blocked tile shows the
 * requirement («Complete Lxx to open», AC-1) and its tap is a no-op; an
 * open or completed tile opens the detail panel with the goals and the
 * best score before entering (point 2).
 *
 * The catalog failure path (docs/tasks/T12.md, point 3): when the
 * campaign could not be loaded — or no progress model is available —
 * the screen explains the error and Adventure stays out; Free is never
 * affected, because it does not consult the catalog.
 */

/** State of one chapter-map tile (docs/tasks/T15.md, point 2). */
private enum class TileState { BLOCKED, OPEN, COMPLETED }

/** Side (dp) of one level tile; the requirement caption lives inside. */
private const val TILE_SIDE_DP = 72

/** Height (dp) of one level tile. */
private const val TILE_HEIGHT_DP = 88

@Composable
fun ChapterMapScreen(
    campaignResult: CampaignLoadResult,
    progressStore: CampaignProgressStore?,
    onPlayLevel: (CampaignLevel, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val campaign = (campaignResult as? CampaignLoadResult.Success)?.campaign
    if (campaign == null || progressStore == null) {
        // Catalog failure (T12, point 3): Adventure explains the error
        // and stays out; Free is never blocked by it.
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.campaign_unavailable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("campaign_error"),
            )
        }
        return
    }

    val progress by progressStore.progress.collectAsState()
    // Transient view state (docs/ARCHITECTURE.md): the selected level
    // is never stored in the stable state nor persisted.
    var selectedLevelId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedLevel = campaign.levels.firstOrNull { it.id == selectedLevelId }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.adventure_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Spacer(Modifier.height(8.dp))
        if (selectedLevel != null) {
            // The goals are shown before entering (T15, point 2).
            LevelDetailPanel(
                level = selectedLevel,
                chapterName = chapterName(selectedLevel.chapter),
                bestScore = progress[selectedLevel.id]?.bestScore ?: 0L,
                onPlay = { onPlayLevel(selectedLevel, campaign.version) },
                onClose = { selectedLevelId = null },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
        }
        campaign.levels.groupBy { it.chapter }.toSortedMap().forEach { (chapter, chapterLevels) ->
            ChapterPanel(
                chapter = chapter,
                levels = chapterLevels,
                progressStore = progressStore,
                progress = progress,
                onSelect = { levelId -> selectedLevelId = levelId },
            )
        }
    }
}

/**
 * One chapter panel: the header with the chapter name (the names live
 * in the app strings, docs/RULES.md «Included campaign»; the JSON only
 * carries the number) and the eight tiles in two rows of four.
 */
@Composable
private fun ChapterPanel(
    chapter: Int,
    levels: List<CampaignLevel>,
    progressStore: CampaignProgressStore,
    progress: Map<String, LevelProgress>,
    onSelect: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = chapterTitle(chapter),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        levels.chunked(4).forEach { rowLevels ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowLevels.forEach { level ->
                    val state = tileState(progressStore, progress, level.id)
                    LevelTile(
                        level = level,
                        state = state,
                        previousLevelId = progressStore.previousLevelId(level.id),
                        // A blocked tile never selects: tapping it only
                        // shows the requirement (AC-1, point 3).
                        onTap = { if (state != TileState.BLOCKED) onSelect(level.id) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/**
 * One level tile with the global numbering (L01–L24). The state word
 * (blocked/open/completed) is published as a content description, and
 * a blocked tile additionally shows its requirement as visible text
 * (docs/tasks/T15.md AC-1). The tap stays clickable in every state so
 * the tests can verify that a blocked tile opens nothing.
 */
@Composable
private fun LevelTile(
    level: CampaignLevel,
    state: TileState,
    previousLevelId: String?,
    onTap: () -> Unit,
) {
    val stateWord = stringResource(
        when (state) {
            TileState.BLOCKED -> R.string.level_state_blocked
            TileState.OPEN -> R.string.level_state_open
            TileState.COMPLETED -> R.string.level_state_completed
        },
    )
    val description = if (state == TileState.BLOCKED && previousLevelId != null) {
        stringResource(
            R.string.level_tile_blocked_description,
            level.id,
            level.chapter,
            previousLevelId,
        )
    } else {
        stringResource(R.string.level_tile_description, level.id, level.chapter, stateWord)
    }
    val backgroundColor = when (state) {
        TileState.BLOCKED -> MaterialTheme.colorScheme.surfaceVariant
        TileState.OPEN -> MaterialTheme.colorScheme.primaryContainer
        TileState.COMPLETED -> MaterialTheme.colorScheme.secondaryContainer
    }
    Column(
        modifier = Modifier
            .size(width = TILE_SIDE_DP.dp, height = TILE_HEIGHT_DP.dp)
            .background(color = backgroundColor, shape = RoundedCornerShape(8.dp))
            .clickable(onClick = onTap)
            .semantics { contentDescription = description }
            .testTag("level_${level.id}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = level.id,
            style = MaterialTheme.typography.titleMedium,
        )
        if (state == TileState.BLOCKED && previousLevelId != null) {
            Text(
                text = stringResource(R.string.level_blocked_requirement, previousLevelId),
                fontSize = 9.sp,
                lineHeight = 11.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
            )
        }
    }
}

/**
 * Detail panel shown before entering a level (docs/tasks/T15.md,
 * point 2): the stable ID, the chapter name, the goals exactly as
 * written in the campaign JSON ([CampaignLevel] is preserved by the
 * loader, docs/tasks/T12.md) and the best score of the progress model.
 * The play button asks the caller to start the campaign session; the
 * model rejects a locked level (point 3).
 */
@Composable
private fun LevelDetailPanel(
    level: CampaignLevel,
    chapterName: String,
    bestScore: Long,
    onPlay: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    Card(modifier = modifier.testTag("level_detail")) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.level_detail_title, level.id),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("level_detail_title"),
            )
            Text(
                text = chapterName,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (level.goalLines > 0) {
                Text(
                    text = stringResource(R.string.goal_lines, level.goalLines),
                    modifier = Modifier.testTag("level_detail_goal_lines"),
                )
            }
            if (level.goalGems > 0) {
                Text(
                    text = stringResource(R.string.goal_gems, level.goalGems),
                    modifier = Modifier.testTag("level_detail_goal_gems"),
                )
            }
            Text(
                text = stringResource(R.string.best_score, bestScore),
                modifier = Modifier.testTag("level_detail_best_score"),
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(
                    onClick = onPlay,
                    modifier = Modifier.testTag("level_detail_play"),
                ) {
                    Text(text = stringResource(R.string.level_play))
                }
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("level_detail_close"),
                ) {
                    Text(text = stringResource(R.string.level_detail_close))
                }
            }
        }
    }
}

/** Tile state from the progress model: the UI never derives it (point 3). */
private fun tileState(
    progressStore: CampaignProgressStore,
    progress: Map<String, LevelProgress>,
    levelId: String,
): TileState = when {
    progress[levelId]?.completed == true -> TileState.COMPLETED
    progressStore.isUnlocked(levelId) -> TileState.OPEN
    else -> TileState.BLOCKED
}

/** Resource of a chapter name; `null` for an unknown chapter. Internal: the
 * Rewards gallery (T20) reuses the same names, one source of truth. */
internal fun chapterNameRes(chapter: Int): Int? = when (chapter) {
    1 -> R.string.chapter_name_1
    2 -> R.string.chapter_name_2
    3 -> R.string.chapter_name_3
    else -> null
}

/** Header of one chapter panel: «Chapter %d — name» (docs/RULES.md). Internal:
 * the Rewards gallery (T20) reuses the same header. */
@Composable
internal fun chapterTitle(chapter: Int): String {
    val nameRes = chapterNameRes(chapter)
    return if (nameRes != null) {
        stringResource(R.string.chapter_title, chapter, stringResource(nameRes))
    } else {
        stringResource(R.string.chapter_title_generic, chapter)
    }
}

/** Name of a chapter for the detail panel; the JSON only carries the number. */
@Composable
private fun chapterName(chapter: Int): String {
    val nameRes = chapterNameRes(chapter)
    return if (nameRes != null) {
        stringResource(nameRes)
    } else {
        stringResource(R.string.chapter_name_unknown)
    }
}