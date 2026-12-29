package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.Cell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-2 of docs/tasks/T08.md (issue #8), in its unit-testable core: the
 * single board geometry keeps the 64 positions square (one cell side
 * for rows and columns) and the grid fits a 360×640 dp screen after
 * the margins, the header and the tray. The visual evidence at 360×640
 * dp (no crops by the system bars) is the manual journey on an
 * emulator; [BoardGeometry.fitsIn] is the reproducible check.
 *
 * The numbers are the reproducible constants of the plan: 360 dp of
 * width minus 2×8 dp of margins gives a 344 dp grid, cell 41.25 dp
 * with gap 2 dp and 8×41.25 + 7×2 = 344 dp.
 */
class BoardGeometryTest {

    private val epsilon = 1e-4f

    @Test
    fun `cells are square and the grid fits 360 dp of width`() {
        // The width functions take the space for the grid: the screen
        // margin is consumed by the caller (Column padding). At 360 dp
        // of screen minus 2×8 dp of margins, 344 dp remain.
        val availableWidth = 360f - 2 * BoardGeometry.EDGE_MARGIN_DP
        val cellSize = BoardGeometry.cellSizeForWidth(availableWidth)
        assertEquals(41.25f, cellSize, epsilon)

        // The same cell side sizes rows and columns: square cells.
        assertEquals(
            BoardGeometry.cellSizeForWidth(availableWidth),
            BoardGeometry.cellSizeForHeight(availableWidth),
            epsilon,
        )

        val side = BoardGeometry.boardSideDp(cellSize)
        assertEquals(344f, side, epsilon) // 8×41.25 + 7×2 dp.
        assertEquals(344f, Board.SIZE * cellSize + 7 * BoardGeometry.CELL_GAP_DP, epsilon)
    }

    @Test
    fun `the board fits a 360 by 640 dp screen with header and tray`() {
        // AC-2: the whole layout fits the reference screen.
        assertTrue(BoardGeometry.fitsIn(360f, 640f))

        // Height actually used: header + grid + tray ≤ 640 dp.
        val cellSize = BoardGeometry.cellSizeFor(360f, 640f)
        val usedHeight =
            BoardGeometry.HEADER_HEIGHT_DP +
                BoardGeometry.boardSideDp(cellSize) +
                BoardGeometry.TRAY_HEIGHT_DP
        assertTrue(usedHeight <= 640f)

        // A screen too narrow for the grid does not fit.
        assertTrue(!BoardGeometry.fitsIn(20f, 640f))
    }

    @Test
    fun `cellAt round-trips every cell and rejects gaps and outside points`() {
        val availableWidth = 360f - 2 * BoardGeometry.EDGE_MARGIN_DP
        val cellSize = BoardGeometry.cellSizeForWidth(availableWidth)
        val stride = cellSize + BoardGeometry.CELL_GAP_DP

        // Center of every cell maps back to that cell (64 positions).
        for (row in 0 until Board.SIZE) {
            for (column in 0 until Board.SIZE) {
                val x = column * stride + cellSize / 2f
                val y = row * stride + cellSize / 2f
                assertEquals(Cell.of(row, column), BoardGeometry.cellAt(x, y, cellSize))
            }
        }

        // A point inside a gap belongs to no cell.
        assertNull(BoardGeometry.cellAt(cellSize + BoardGeometry.CELL_GAP_DP / 2f, 0f, cellSize))

        // Points outside the board are never converted into cells.
        val side = BoardGeometry.boardSideDp(cellSize)
        assertNull(BoardGeometry.cellAt(-1f, 0f, cellSize))
        assertNull(BoardGeometry.cellAt(0f, -1f, cellSize))
        assertNull(BoardGeometry.cellAt(side, 0f, cellSize))
        assertNull(BoardGeometry.cellAt(0f, side, cellSize))
    }
}