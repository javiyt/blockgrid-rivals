package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel

/**
 * Derivation of the chapter mosaics (docs/tasks/T20.md, point 2): the
 * mosaic of a chapter is complete when its eight distinct levels are
 * complete, and repeating a level reveals no more pieces. The mosaic is
 * derived, never persisted — a second store of the same truth would
 * drift — so a tile is revealed if and only if its level is completed
 * in the unlocks (the data [CampaignProgressStore] already keeps, T19
 * AC-4 extended). Repeating a level changes `bestScore` only, never the
 * completed flag: the reveal is a pure boolean function of the unlocks.
 *
 * Pure logic, no Android, no clock: the same inputs always produce the
 * same tiles, which is what makes the gallery idempotent.
 */
object MosaicResolver {

    /** Number of tiles (levels) of one chapter mosaic. */
    const val MOSAIC_TILES: Int = 8

    /**
     * Revealed tiles of [chapterLevels] in catalog order: tile `k`
     * (zero-based) is revealed when the level at position `k` is
     * completed. Levels absent from [progress] are locked.
     */
    fun revealedTiles(
        progress: Map<String, LevelProgress>,
        chapterLevels: List<CampaignLevel>,
    ): List<Boolean> = chapterLevels.map { level ->
        progress[level.id]?.completed == true
    }

    /** Number of revealed tiles of the chapter. */
    fun revealedCount(
        progress: Map<String, LevelProgress>,
        chapterLevels: List<CampaignLevel>,
    ): Int = revealedTiles(progress, chapterLevels).count { it }

    /**
     * True when the chapter mosaic is complete: the chapter carries a
     * full eight-level mosaic and every tile is revealed. A chapter of
     * another size is never reported complete by this rule (the mosaic
     * is the eight-piece art of docs/RULES.md).
     */
    fun isComplete(
        progress: Map<String, LevelProgress>,
        chapterLevels: List<CampaignLevel>,
    ): Boolean = chapterLevels.size == MOSAIC_TILES &&
        revealedCount(progress, chapterLevels) == MOSAIC_TILES
}