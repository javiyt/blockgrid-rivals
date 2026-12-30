package dev.javiyt.blockgridrivals.app

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Visual identity of docs/tasks/T21.md (issue #21), in its unit-testable
 * core: the palette of the issue measured with WCAG contrast, the cell
 * state machine that keeps gems, occupancy, selection and invalid
 * destinations apart by hatching and outlines (AC-3, grayscale) and the
 * landscape decision of the layout (point 3). Pure JVM tests: no device
 * and no emulator needed; the visual evidence at the four resolutions
 * and the font scale are the instrumented/pending checks registered by
 * the issue.
 *
 * The measured values in the assertions come from the comments of
 * [BlockGridPalette] (WCAG 2.x relative luminance); the test re-measures
 * every pair so a palette change that breaks a threshold fails the
 * build instead of the eyes of the user.
 */
class ThemeTest {

    // region Palette (AC-4: the four colors of the issue, measured).

    @Test
    fun `the palette carries the four colors of the issue`() {
        assertEquals("#132334", BlockGridPalette.INK_HEX)
        assertEquals("#F6ECD6", BlockGridPalette.IVORY_HEX)
        assertEquals("#63D2BB", BlockGridPalette.TURQUOISE_HEX)
        assertEquals("#FFC465", BlockGridPalette.AMBER_HEX)

        // The Color constants match their documented hex values.
        assertEquals(parseHex(BlockGridPalette.INK_HEX), BlockGridPalette.INK)
        assertEquals(parseHex(BlockGridPalette.IVORY_HEX), BlockGridPalette.IVORY)
        assertEquals(parseHex(BlockGridPalette.TURQUOISE_HEX), BlockGridPalette.TURQUOISE)
        assertEquals(parseHex(BlockGridPalette.AMBER_HEX), BlockGridPalette.AMBER)
    }

    @Test
    fun `text pairs reach the WCAG AA threshold of 4_5 to 1`() {
        // Ivory text on the ink background: 13.58 measured.
        assertTrue(contrastRatio(BlockGridPalette.IVORY, BlockGridPalette.INK) >= 4.5)
        // Ink text on the piece and gem colors: 8.70 and 10.12 measured.
        assertTrue(contrastRatio(BlockGridPalette.INK, BlockGridPalette.TURQUOISE) >= 4.5)
        assertTrue(contrastRatio(BlockGridPalette.INK, BlockGridPalette.AMBER) >= 4.5)
        // Ivory text on the derived containers: 5.39 and 4.82 measured.
        assertTrue(contrastRatio(BlockGridPalette.IVORY, BlockGridPalette.PRIMARY_CONTAINER) >= 4.5)
        assertTrue(contrastRatio(BlockGridPalette.IVORY, BlockGridPalette.SECONDARY_CONTAINER) >= 4.5)
        // Ivory text on the surface variant (empty cells, tray): 8.09.
        assertTrue(contrastRatio(BlockGridPalette.IVORY, BlockGridPalette.SURFACE_VARIANT) >= 4.5)
    }

    @Test
    fun `graphical pairs reach the WCAG AA threshold of 3 to 1`() {
        // The piece and gem colors against the background: 8.70/10.12.
        assertTrue(contrastRatio(BlockGridPalette.TURQUOISE, BlockGridPalette.INK) >= 3.0)
        assertTrue(contrastRatio(BlockGridPalette.AMBER, BlockGridPalette.INK) >= 3.0)
        // The burnt amber error against the background and its own text:
        // 4.35 measured both ways, ivory on it 3.12.
        assertTrue(contrastRatio(BlockGridPalette.ERROR, BlockGridPalette.INK) >= 3.0)
        assertTrue(contrastRatio(BlockGridPalette.INK, BlockGridPalette.ERROR) >= 3.0)
        assertTrue(contrastRatio(BlockGridPalette.IVORY, BlockGridPalette.ERROR) >= 3.0)
        // The turquoise piece over the selected-slot container: 3.46.
        assertTrue(contrastRatio(BlockGridPalette.TURQUOISE, BlockGridPalette.PRIMARY_CONTAINER) >= 3.0)
        // The amber gem mark over its container: 3.59.
        assertTrue(contrastRatio(BlockGridPalette.AMBER, BlockGridPalette.SECONDARY_CONTAINER) >= 3.0)
    }

    @Test
    fun `contrastRatio is one for equal colors and symmetric`() {
        assertEquals(1.0, contrastRatio(BlockGridPalette.INK, BlockGridPalette.INK), 1e-9)
        assertEquals(
            contrastRatio(BlockGridPalette.INK, BlockGridPalette.TURQUOISE),
            contrastRatio(BlockGridPalette.TURQUOISE, BlockGridPalette.INK),
            1e-9,
        )
        // The luminance of the four colors stays inside 0..1.
        for (color in listOf(
            BlockGridPalette.INK, BlockGridPalette.IVORY,
            BlockGridPalette.TURQUOISE, BlockGridPalette.AMBER,
        )) {
            val l = relativeLuminance(color)
            assertTrue(l in 0.0..1.0)
        }
    }

    // endregion

    // region Cell states (AC-3: hatching and outlines, not color alone).

    @Test
    fun `the gem is distinguished from the occupied cell by its pattern`() {
        val gem = cellVisualState(
            isOccupied = true,
            isGem = true,
            inSilhouette = false,
            previewValid = false,
            inCandidateLine = false,
        )
        val occupied = cellVisualState(
            isOccupied = true,
            isGem = false,
            inSilhouette = false,
            previewValid = false,
            inCandidateLine = false,
        )
        assertEquals(CellVisual.GEM, gem)
        assertEquals(CellVisual.OCCUPIED, occupied)
        // The states differ and — the grayscale guarantee — so do their
        // hatch patterns: cross-hatch versus diagonal.
        assertNotEquals(CellVisual.GEM, CellVisual.OCCUPIED)
        assertNotEquals(patternFor(gem), patternFor(occupied))
        assertEquals(CellPattern.CROSS, patternFor(CellVisual.GEM))
        assertEquals(CellPattern.DIAGONAL, patternFor(CellVisual.OCCUPIED))
        // The fills also differ through the scheme (amber vs turquoise).
        assertNotEquals(cellFill(BlockGridColorScheme, gem), cellFill(BlockGridColorScheme, occupied))
    }

    @Test
    fun `an invalid preview is distinguished from a valid one by shape and pattern`() {
        val valid = cellVisualState(
            isOccupied = false,
            isGem = false,
            inSilhouette = true,
            previewValid = true,
            inCandidateLine = false,
        )
        val invalid = cellVisualState(
            isOccupied = false,
            isGem = false,
            inSilhouette = true,
            previewValid = false,
            inCandidateLine = false,
        )
        assertEquals(CellVisual.PREVIEW_VALID, valid)
        assertEquals(CellVisual.PREVIEW_INVALID, invalid)
        // Grayscale guarantee: solid fill with outline versus cross-hatch
        // with outline, and different fills (ivory versus burnt amber).
        assertNotEquals(patternFor(valid), patternFor(invalid))
        assertEquals(CellPattern.NONE, patternFor(CellVisual.PREVIEW_VALID))
        assertEquals(CellPattern.CROSS, patternFor(CellVisual.PREVIEW_INVALID))
        assertNotEquals(cellFill(BlockGridColorScheme, valid), cellFill(BlockGridColorScheme, invalid))
        // Both carry an outline (the shape cue) and an outline color.
        assertTrue(outlineFor(valid))
        assertTrue(outlineFor(invalid))
        assertEquals(BlockGridColorScheme.onTertiary, cellOutlineColor(BlockGridColorScheme, valid))
        assertEquals(BlockGridColorScheme.onError, cellOutlineColor(BlockGridColorScheme, invalid))
    }

    @Test
    fun `the preview states win over gem, occupancy and candidate lines`() {
        // The priority mirrors the color chain the states replace.
        assertEquals(
            CellVisual.PREVIEW_INVALID,
            cellVisualState(
                isOccupied = true,
                isGem = true,
                inSilhouette = true,
                previewValid = false,
                inCandidateLine = true,
            ),
        )
        assertEquals(
            CellVisual.PREVIEW_VALID,
            cellVisualState(
                isOccupied = true,
                isGem = false,
                inSilhouette = true,
                previewValid = true,
                inCandidateLine = false,
            ),
        )
        assertEquals(
            CellVisual.PREVIEW_CANDIDATE,
            cellVisualState(
                isOccupied = true,
                isGem = false,
                inSilhouette = false,
                previewValid = false,
                inCandidateLine = true,
            ),
        )
        // The candidate line carries the outline-only treatment.
        assertEquals(CellPattern.NONE, patternFor(CellVisual.PREVIEW_CANDIDATE))
        assertTrue(outlineFor(CellVisual.PREVIEW_CANDIDATE))
        assertEquals(
            BlockGridColorScheme.onSurface,
            cellOutlineColor(BlockGridColorScheme, CellVisual.PREVIEW_CANDIDATE),
        )
    }

    @Test
    fun `the static states map to fills and no outline`() {
        assertEquals(CellVisual.EMPTY, cellVisualState(false, false, false, false, false))
        assertEquals(BlockGridColorScheme.surfaceVariant, cellFill(BlockGridColorScheme, CellVisual.EMPTY))
        assertEquals(BlockGridColorScheme.primary, cellFill(BlockGridColorScheme, CellVisual.OCCUPIED))
        assertEquals(BlockGridColorScheme.secondary, cellFill(BlockGridColorScheme, CellVisual.GEM))
        // Static states never carry an outline.
        for (visual in listOf(CellVisual.EMPTY, CellVisual.OCCUPIED, CellVisual.GEM)) {
            assertTrue(!outlineFor(visual))
            assertNull(cellOutlineColor(BlockGridColorScheme, visual))
        }
    }

    // endregion

    // region Layout (point 3: controls to the side in landscape).

    @Test
    fun `the landscape decision follows the available space`() {
        // 800×360 dp (landscape): the controls go to the side.
        assertTrue(sideBySideLayout(800f, 360f))
        // The three portrait acceptance resolutions stay stacked.
        assertTrue(!sideBySideLayout(320f, 568f))
        assertTrue(!sideBySideLayout(360f, 800f))
        assertTrue(!sideBySideLayout(800f, 1280f))
        // A square space is portrait (the board wins the full width).
        assertTrue(!sideBySideLayout(640f, 640f))
    }

    @Test
    fun `the landscape panel leaves a positive board at 800 by 360 dp`() {
        // The side panel and its gap leave room for the grid: the cell
        // size stays positive at the landscape acceptance resolution.
        val panel = SIDE_PANEL_WIDTH_DP + PANEL_GAP_DP
        val boardWidth = 800f - 2f * BoardGeometry.EDGE_MARGIN_DP - panel
        val cellSize = BoardGeometry.cellSizeFor(boardWidth, 360f)
        assertTrue(cellSize > 0f)
        // And the grid fits the space left by the panel (height-bound).
        assertTrue(BoardGeometry.boardSideDp(cellSize) <= 360f + 1e-3f)
    }

    // endregion

    // region Cursor controls (docs/tasks/T23.md, AC-5: 48 dp targets
    // and the measured pairs of the new controls; no palette change).

    @Test
    fun `the cursor controls keep the measured contrast and the 48 dp target`() {
        // AC-5 of docs/tasks/T23.md (issue #23): the arrows are outlined
        // buttons (ivory border and glyph over the ink background) and
        // the confirmation is filled amber with ink. Every pair is
        // measured against the WCAG AA thresholds — 3:1 for the
        // graphical targets (2.5.5) and 4.5:1 for their glyphs (text).
        // Ivory glyph/border over the ink background: 13.58 measured.
        assertTrue(contrastRatio(BlockGridPalette.IVORY, BlockGridPalette.INK) >= 3.0)
        // Amber fill over the ink background: 10.12 measured (graphic).
        assertTrue(contrastRatio(BlockGridPalette.AMBER, BlockGridPalette.INK) >= 3.0)
        // Ink glyph over the amber fill: 10.12 measured (text).
        assertTrue(contrastRatio(BlockGridPalette.INK, BlockGridPalette.AMBER) >= 4.5)

        // The target size: 48 dp (WCAG 2.5.5), and the 64 cells keep
        // the T08/T10 geometry — the cursor replaces the cell target,
        // it does not enlarge it: the reference cell (41.25 dp at
        // 360 dp of width) stays below the control size.
        assertTrue(MIN_CONTROL_SIZE_DP >= 48f)
        val referenceCell =
            BoardGeometry.cellSizeForWidth(360f - 2 * BoardGeometry.EDGE_MARGIN_DP)
        assertTrue(
            "the reference cell stays below the control size: the cursor does not enlarge the cells",
            referenceCell < MIN_CONTROL_SIZE_DP,
        )
    }

    // endregion

    private companion object {
        /** Parses `#RRGGBB` into an opaque [Color] (test helper). */
        fun parseHex(hex: String): Color {
            val value = hex.removePrefix("#").toLong(16)
            return Color(0xFF000000 or value)
        }
    }
}