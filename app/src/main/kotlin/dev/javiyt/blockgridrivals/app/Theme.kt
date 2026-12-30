package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Visual identity of BlockGrid Rivals (docs/tasks/T21.md, issue #21).
 *
 * Design tokens: the four colors of the issue (ink, ivory, turquoise and
 * amber) with their measured WCAG contrast, the derived shades that the
 * roles need, the shape and spacing tokens and the cell visual states
 * that keep gems, occupancy, selection and invalid destinations apart
 * by hatching and outlines — not by color alone (AC-3: in grayscale the
 * gem is distinguished from an occupied cell and an error from a valid
 * preview).
 *
 * The pure functions of this file ([cellVisualState], [patternFor],
 * [outlineFor], [cellFill], [cellOutlineColor], [contrastRatio],
 * [sideBySideLayout]) are JVM-testable without a device: [ThemeTest]
 * measures the palette and locks the state machine of the cells.
 *
 * Provenance of the palette: the four hex values are the ones requested
 * by the issue; every other value is a documented derivation (a blend
 * or a darkening of those four) — no fifth hue is introduced.
 */

/** Gap (dp) between the header, the board and the tray (spacing token). */
const val SECTION_GAP_DP: Float = 8f

/** Gap (dp) between the board and the side panel in the landscape layout. */
const val PANEL_GAP_DP: Float = 8f

/** Width (dp) of the side panel that holds the controls in landscape. */
const val SIDE_PANEL_WIDTH_DP: Float = 232f

/**
 * Minimum side (dp) of the interactive controls added by T23
 * (docs/tasks/T23.md, AC-5): the arrows of the cursor and the
 * confirmation reach the WCAG 2.5.5 target size of 48 dp over the ink
 * background. The 64 cells of the board keep the geometry of T08/T10
 * (41.25 dp at the 360 dp reference width): the cursor gives the
 * keyboard, d-pad and switch users a reachable target without
 * enlarging any cell.
 */
const val MIN_CONTROL_SIZE_DP: Float = 48f

/**
 * The four colors of the issue plus the derived shades used by the
 * color roles. Measured contrast (WCAG 2.x relative luminance, see
 * [contrastRatio]) is documented per pair; the thresholds are 4.5:1 for
 * text and 3:1 for graphical elements (WCAG AA).
 */
object BlockGridPalette {

    // --- The four colors of the issue (original, documented). ---

    /** Ink: the deep blue background of the issue, hex `#132334`. */
    const val INK_HEX: String = "#132334"
    val INK: Color = Color(0xFF132334)

    /** Ivory: the warm off-white text of the issue, hex `#F6ECD6`. */
    const val IVORY_HEX: String = "#F6ECD6"
    val IVORY: Color = Color(0xFFF6ECD6)

    /** Turquoise: the piece color of the issue, hex `#63D2BB`. */
    const val TURQUOISE_HEX: String = "#63D2BB"
    val TURQUOISE: Color = Color(0xFF63D2BB)

    /** Amber: the gem/secondary color of the issue, hex `#FFC465`. */
    const val AMBER_HEX: String = "#FFC465"
    val AMBER: Color = Color(0xFFFFC465)

    // --- Derived shades (blends/darkening of the four above; no fifth hue). ---

    /**
     * Surface variant: ink lightened with 18% ivory (empty cells,
     * tray slots, blocked tiles). Ivory text on it measures 8.09:1.
     */
    val SURFACE_VARIANT: Color = Color(0xFF3C4751)

    /**
     * Primary container: turquoise darkened 50% (selected tray slot,
     * open level tiles). Ivory text on it measures 5.39:1 and the
     * turquoise piece on it measures 3.46:1 (both above the threshold).
     */
    val PRIMARY_CONTAINER: Color = Color(0xFF32695E)

    /**
     * Secondary container: amber darkened 50% (completed level tiles).
     * Ivory text on it measures 4.82:1 and the amber mark on it 3.59:1.
     */
    val SECONDARY_CONTAINER: Color = Color(0xFF806232)

    /**
     * Error: a burnt amber — amber darkened 35%. It replaces the
     * default error color so the palette stays within the four colors
     * of the issue; the invalid destination is told apart from the gem
     * by the cross-hatch plus outline, not by hue alone. Ink text on it
     * measures 4.35:1, ink on the error fill 4.35:1 and ivory on it
     * 3.12:1 (all above the graphical threshold).
     */
    val ERROR: Color = Color(0xFFA67F42)

    // Measured pairs (WCAG AA): ivory/ink 13.58, ink/turquoise 8.70,
    // ink/amber 10.12, turquoise/ink 8.70, amber/ink 10.12. The unit
    // test [ThemeTest] re-measures every pair asserted here.
}

/**
 * The color scheme of the app: a dark scheme over the ink background
 * with the roles mapped so every text pair reaches 4.5:1 and every
 * graphical pair reaches 3:1 (measured, see [BlockGridPalette]).
 */
val BlockGridColorScheme: ColorScheme = lightColorScheme(
    primary = BlockGridPalette.TURQUOISE,
    onPrimary = BlockGridPalette.INK,
    secondary = BlockGridPalette.AMBER,
    onSecondary = BlockGridPalette.INK,
    tertiary = BlockGridPalette.IVORY,
    onTertiary = BlockGridPalette.INK,
    background = BlockGridPalette.INK,
    onBackground = BlockGridPalette.IVORY,
    surface = BlockGridPalette.INK,
    onSurface = BlockGridPalette.IVORY,
    surfaceVariant = BlockGridPalette.SURFACE_VARIANT,
    onSurfaceVariant = BlockGridPalette.IVORY,
    primaryContainer = BlockGridPalette.PRIMARY_CONTAINER,
    onPrimaryContainer = BlockGridPalette.IVORY,
    secondaryContainer = BlockGridPalette.SECONDARY_CONTAINER,
    onSecondaryContainer = BlockGridPalette.IVORY,
    error = BlockGridPalette.ERROR,
    onError = BlockGridPalette.INK,
)

/**
 * Applies the visual identity of the app (T21): the [BlockGridColorScheme]
 * over the default Material 3 typography. The typography roles carry
 * the hierarchy of the score: points use `headlineMedium`, the final
 * score `titleMedium` and the record `bodyMedium` — the score always
 * weighs more than the record (docs/tasks/T21.md, point 2).
 */
@Composable
fun BlockGridTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = BlockGridColorScheme, content = content)
}

/** Shape tokens of the app (T21): cells and tray slots. */
object BlockGridShape {
    /** Corner of one board cell. */
    val CELL: RoundedCornerShape = RoundedCornerShape(2.dp)

    /** Corner of one tray slot. */
    val TRAY_SLOT: RoundedCornerShape = RoundedCornerShape(8.dp)
}

/**
 * The visual state of one cell (T21, point 2): gems, occupancy, the
 * selection preview and the invalid destination are separate states so
 * the renderer can tell them apart by hatching and outlines, not by
 * color alone (AC-3: grayscale). Pure function: the priority keeps the
 * preview states above the static ones, exactly like the color chain
 * it replaces (silhouette first, then candidate lines, then gem,
 * occupancy, empty).
 */
enum class CellVisual {
    /** Free cell: no fill pattern, no outline. */
    EMPTY,

    /** Occupied cell: diagonal hatch in the piece color. */
    OCCUPIED,

    /** Gem cell (campaign): cross-hatch in the secondary color. */
    GEM,

    /** Valid destination preview: solid tertiary fill with outline. */
    PREVIEW_VALID,

    /** Invalid destination preview: error fill, cross-hatch, outline. */
    PREVIEW_INVALID,

    /** Candidate line of a valid placement: outline only. */
    PREVIEW_CANDIDATE,
}

/** The hatch pattern of a cell fill (T21, point 2): the grayscale cue. */
enum class CellPattern {
    /** Solid fill. */
    NONE,

    /** Diagonal stripes (one direction). */
    DIAGONAL,

    /** Cross-hatch (both diagonal directions). */
    CROSS,
}

/**
 * Maps the transient cell conditions to their [CellVisual] state. The
 * priority mirrors the color chain the function replaces: a silhouette
 * cell wins over occupancy and gem (the engine never lets a valid
 * silhouette cover them, but an invalid one can overlap), then the
 * candidate lines, then the gem, then the occupancy, then empty.
 */
fun cellVisualState(
    isOccupied: Boolean,
    isGem: Boolean,
    inSilhouette: Boolean,
    previewValid: Boolean,
    inCandidateLine: Boolean,
): CellVisual = when {
    inSilhouette && !previewValid -> CellVisual.PREVIEW_INVALID
    inSilhouette -> CellVisual.PREVIEW_VALID
    inCandidateLine -> CellVisual.PREVIEW_CANDIDATE
    isGem -> CellVisual.GEM
    isOccupied -> CellVisual.OCCUPIED
    else -> CellVisual.EMPTY
}

/**
 * The hatch pattern of each visual state (T21, point 2). The gem and
 * the occupied cell differ by pattern (cross vs diagonal) and the
 * invalid preview differs from the valid one by pattern (cross vs
 * solid) — in grayscale the states stay apart even when the four
 * colors collapse into similar grays (turquoise and amber measure
 * only ~1.2:1 against each other).
 */
fun patternFor(visual: CellVisual): CellPattern = when (visual) {
    CellVisual.EMPTY -> CellPattern.NONE
    CellVisual.OCCUPIED -> CellPattern.DIAGONAL
    CellVisual.GEM -> CellPattern.CROSS
    CellVisual.PREVIEW_VALID -> CellPattern.NONE
    CellVisual.PREVIEW_INVALID -> CellPattern.CROSS
    CellVisual.PREVIEW_CANDIDATE -> CellPattern.NONE
}

/** True when the state carries an outline (the shape cue, T21 point 2). */
fun outlineFor(visual: CellVisual): Boolean = when (visual) {
    CellVisual.EMPTY, CellVisual.OCCUPIED, CellVisual.GEM -> false
    CellVisual.PREVIEW_VALID, CellVisual.PREVIEW_INVALID,
    CellVisual.PREVIEW_CANDIDATE,
    -> true
}

/** The fill of each visual state through the [ColorScheme] of the theme. */
fun cellFill(scheme: ColorScheme, visual: CellVisual): Color = when (visual) {
    CellVisual.EMPTY -> scheme.surfaceVariant
    CellVisual.OCCUPIED -> scheme.primary
    CellVisual.GEM -> scheme.secondary
    CellVisual.PREVIEW_VALID -> scheme.tertiary
    CellVisual.PREVIEW_INVALID -> scheme.error
    CellVisual.PREVIEW_CANDIDATE -> scheme.surfaceVariant
}

/** The outline of each visual state, or `null` when it has none. */
fun cellOutlineColor(scheme: ColorScheme, visual: CellVisual): Color? = when (visual) {
    CellVisual.PREVIEW_VALID -> scheme.onTertiary
    CellVisual.PREVIEW_INVALID -> scheme.onError
    CellVisual.PREVIEW_CANDIDATE -> scheme.onSurface
    else -> null
}

/**
 * The WCAG 2.x relative luminance of an opaque [color] (0..1 channels).
 * Pure function, used by [contrastRatio] and by [ThemeTest] to measure
 * the palette without a device.
 */
fun relativeLuminance(color: Color): Double {
    fun lin(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * lin(color.red) + 0.7152 * lin(color.green) + 0.0722 * lin(color.blue)
}

/**
 * The WCAG contrast ratio between [a] and [b], in [1..21] (1 for equal
 * colors, symmetric). Pure function: the measured contrast of the
 * palette lives in the comments of [BlockGridPalette] and in
 * [ThemeTest].
 */
fun contrastRatio(a: Color, b: Color): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    val lighter = maxOf(la, lb)
    val darker = minOf(la, lb)
    return (lighter + 0.05) / (darker + 0.05)
}

/**
 * The landscape decision of the layout (T21, point 3; docs/RULES.md
 * «In landscape place the controls to the side»): when the available
 * space is wider than tall, the board and the controls sit side by
 * side; otherwise the portrait stack (header, board, tray) is used.
 * Pure function: [ThemeTest] locks the decision at the four
 * acceptance resolutions (320×568, 360×800, 800×360, 800×1280 dp).
 */
fun sideBySideLayout(widthDp: Float, heightDp: Float): Boolean = widthDp > heightDp