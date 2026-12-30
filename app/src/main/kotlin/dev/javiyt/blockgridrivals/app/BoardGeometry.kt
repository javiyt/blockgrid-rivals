package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import kotlin.math.floor

/**
 * Single board geometry (docs/tasks/T08.md, point 2): it centralizes the
 * measurements and the conversion to cells so that the 64 positions are
 * always square (one cell side for rows and columns) and the board fits
 * the available space (AC-2). Pure JVM object: testable without Compose
 * and without a device; the drag of T10 will reuse [cellAt].
 *
 * Conventions: the width/height functions take the space already freed
 * from margins, header and tray by the caller; [fitsIn] is the whole-
 * screen check and applies the [EDGE_MARGIN_DP], [HEADER_HEIGHT_DP] and
 * [TRAY_HEIGHT_DP] constants itself. Illustrative numbers at 360 dp of
 * width (docs/tasks/T08.md): 360 − 2×8 = 344 dp for the grid, cell
 * 41.25 dp with gap 2 dp and 8×41.25 + 7×2 = 344 dp.
 */
object BoardGeometry {

    /** Margin between the grid and the screen edges, per side (dp). */
    const val EDGE_MARGIN_DP: Float = 8f

    /** Separation between two adjacent cells (dp). */
    const val CELL_GAP_DP: Float = 2f

    /** Estimated height of the points header, for the fit check (dp). */
    const val HEADER_HEIGHT_DP: Float = 56f

    /** Estimated height of the tray, for the fit check (dp). */
    const val TRAY_HEIGHT_DP: Float = 80f

    private const val GAPS_TOTAL_DP: Float = CELL_GAP_DP * (Board.SIZE - 1)

    /**
     * Cell side (dp) that lets the grid fit in [availableWidthDp] of
     * space for the grid. The same value sizes rows and columns, so the
     * cells are square by construction.
     */
    fun cellSizeForWidth(availableWidthDp: Float): Float {
        val usable = availableWidthDp - GAPS_TOTAL_DP
        require(usable > 0f) { "no space for an 8x8 board in ${availableWidthDp} dp" }
        return usable / Board.SIZE
    }

    /**
     * Cell side (dp) that lets the grid fit in [availableHeightDp] of
     * space for the grid. Equal formula to [cellSizeForWidth]: the cell
     * is a square, one side serves both axes.
     */
    fun cellSizeForHeight(availableHeightDp: Float): Float {
        val usable = availableHeightDp - GAPS_TOTAL_DP
        require(usable > 0f) { "no space for an 8x8 board in ${availableHeightDp} dp" }
        return usable / Board.SIZE
    }

    /** Smallest cell side (dp) that fits both the width and the height. */
    fun cellSizeFor(availableWidthDp: Float, availableHeightDp: Float): Float =
        minOf(cellSizeForWidth(availableWidthDp), cellSizeForHeight(availableHeightDp))

    /** Side (dp) of the complete grid for the given cell side. */
    fun boardSideDp(cellSizeDp: Float): Float =
        Board.SIZE * cellSizeDp + GAPS_TOTAL_DP

    /**
     * Cell under the point `(x, y)` in dp relative to the origin of the
     * grid, or `null` when the point falls in a gap or outside the board;
     * invalid coordinates are never converted into cells (norm of
     * [Cell.of]). Used by the drag of T10.
     */
    fun cellAt(xDp: Float, yDp: Float, cellSizeDp: Float): Cell? {
        val side = boardSideDp(cellSizeDp)
        if (xDp < 0f || yDp < 0f || xDp >= side || yDp >= side) return null
        val stride = cellSizeDp + CELL_GAP_DP
        val column = floor(xDp / stride).toInt()
        val row = floor(yDp / stride).toInt()
        // Points inside a gap do not belong to any cell.
        if (xDp - column * stride > cellSizeDp) return null
        if (yDp - row * stride > cellSizeDp) return null
        return Cell.of(row, column)
    }

    /**
     * Anchor shown during a drag (docs/tasks/T10.md): the visual anchor
     * is the top-left cell of the piece's bounding box, placed above the
     * finger (the cell under the finger is the bottom-left of the box),
     * so the piece is never hidden under the finger. Points in a gap or
     * outside the board return `null` (same contract as [cellAt]:
     * negative coordinates are never truncated toward zero). The result
     * is clamped to the valid anchor range `0..8-width` × `0..8-height`,
     * so the four corners and the bottom row stay reachable (T10 AC-1);
     * the outer right edge is not a cell, so it never becomes column 8.
     */
    fun dragAnchorAt(
        xDp: Float,
        yDp: Float,
        cellSizeDp: Float,
        width: Int,
        height: Int,
    ): Anchor? {
        val cell = cellAt(xDp, yDp, cellSizeDp) ?: return null
        require(width in 1..Board.SIZE && height in 1..Board.SIZE) {
            "piece ${width}x$height does not fit the board"
        }
        return Anchor(
            row = (cell.row - height + 1).coerceIn(0, Board.SIZE - height),
            column = cell.column.coerceIn(0, Board.SIZE - width),
        )
    }

    /**
     * Anchor of the cursor (docs/tasks/T23.md, AC-3/AC-5): the cursor
     * cell is the desired top-left of the piece's bounding box, clamped
     * to the valid anchor range `0..8-width` × `0..8-height` — the same
     * convention as [dragAnchorAt], so the four corners and the bottom
     * row stay reachable with the arrow keys without enlarging the 64
     * cells of the board. The cursor comes from [Cell] and is always
     * 0..7 on both axes; the clamp keeps the box on the board near the
     * edges (the outer right edge is not a cell, so it never becomes
     * column 8).
     */
    fun anchorForCursor(cursor: Cell, width: Int, height: Int): Anchor {
        require(width in 1..Board.SIZE && height in 1..Board.SIZE) {
            "piece ${width}x$height does not fit the board"
        }
        return Anchor(
            row = cursor.row.coerceIn(0, Board.SIZE - height),
            column = cursor.column.coerceIn(0, Board.SIZE - width),
        )
    }

    /**
     * True when the grid fits in a screen of [widthDp] × [heightDp]
     * dp: positive space remains for the grid after the margins, the
     * header and the tray (AC-2 at 360×640 dp).
     */
    fun fitsIn(widthDp: Float, heightDp: Float): Boolean {
        val usableWidth = widthDp - 2f * EDGE_MARGIN_DP - GAPS_TOTAL_DP
        val usableHeight = heightDp - HEADER_HEIGHT_DP - TRAY_HEIGHT_DP - GAPS_TOTAL_DP
        return usableWidth > 0f && usableHeight > 0f
    }
}