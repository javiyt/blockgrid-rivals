package dev.javiyt.blockgridrivals.app

/** Kind of one geometric fragment of a mosaic tile. */
enum class MosaicFragmentKind { CIRCLE, SQUARE, DIAMOND, BAR }

/**
 * One fragment of a mosaic tile, in unit-square coordinates (0..1 on
 * both axes) so any canvas size can scale it without distortion.
 */
data class MosaicFragment(
    val kind: MosaicFragmentKind,
    /** Center of the fragment, 0..1. */
    val x: Float,
    val y: Float,
    /** Half side (or radius), 0.10..0.29. */
    val size: Float,
)

/**
 * Original geometric art of the chapter mosaics (docs/RULES.md: «Own
 * mosaic art»; docs/tasks/T20.md, point 2): one deterministic
 * composition per chapter, drawn with a Compose canvas from pure data —
 * no external assets and no SDK (AGENTS.md).
 *
 * The composition of tile [tile] of chapter [chapter] is a closed-form
 * function of the two integers: the same inputs always produce the same
 * fragments (the art never depends on the clock nor on random state),
 * and every fragment lives inside the unit square. Changing any input
 * changes the composition, so the three chapters are visually distinct
 * without shipping a single image.
 */
object MosaicArt {

    /** Fragments per tile: two to five, deterministic per tile. */
    private const val MIN_FRAGMENTS = 2
    private const val FRAGMENT_SPREAD = 3

    /**
     * Fragments of tile [tile] of chapter [chapter]; deterministic and
     * pure. [chapter] and [tile] are catalog indices (one-based chapter,
     * zero-based tile), never clock or random values.
     */
    fun fragments(chapter: Int, tile: Int): List<MosaicFragment> {
        val count = MIN_FRAGMENTS + Math.floorMod(chapter * 7 + tile * FRAGMENT_SPREAD, FRAGMENT_SPREAD + 1)
        return (0 until count).map { k ->
            val seed = chapter * 31 + tile * 17 + k * 7
            val kind = MosaicFragmentKind.values()[Math.floorMod(seed, 4)]
            val x = (Math.floorMod(seed * 13, 70) + 15) / 100f
            val y = (Math.floorMod(seed * 29, 70) + 15) / 100f
            val size = (Math.floorMod(seed * 11, 20) + 10) / 100f
            MosaicFragment(kind = kind, x = x, y = y, size = size)
        }
    }
}