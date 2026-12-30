package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Anchor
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
    fun `the board fits the four acceptance resolutions of T21`() {
        // AC-1 of docs/tasks/T21.md (issue #21): the reproducible part
        // of the resolution check — positive space remains for the grid
        // at 320×568, 360×800, 800×360 and 800×1280 dp after the
        // margins, the header and the tray. The visual evidence (no
        // overlaps, no crops) is the instrumented/pending check the
        // issue registers.
        assertTrue(BoardGeometry.fitsIn(320f, 568f))
        assertTrue(BoardGeometry.fitsIn(360f, 800f))
        assertTrue(BoardGeometry.fitsIn(800f, 360f))
        assertTrue(BoardGeometry.fitsIn(800f, 1280f))

        // The narrowest portrait resolution keeps a sane cell size:
        // 320 − 2×8 margins = 304 dp for the grid; with 7×2 dp gaps
        // the cells are (304 − 14) / 8 = 36.25 dp and the grid side
        // stays 8×36.25 + 7×2 = 304 dp.
        val narrowCell = BoardGeometry.cellSizeForWidth(320f - 2 * BoardGeometry.EDGE_MARGIN_DP)
        assertTrue(narrowCell > 0f)
        assertEquals(36.25f, narrowCell, epsilon)
        assertEquals(BoardGeometry.boardSideDp(narrowCell), 304f, epsilon)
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
                assertEquals(Cell(row, column), BoardGeometry.cellAt(x, y, cellSize))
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

    @Test
    fun `dragAnchorAt places the box above the finger and reaches the four corners`() {
        // Two densities (docs/tasks/T10.md, AC-1): the 360 dp reference
        // screen (cell 41.25 dp) and a narrower 320 dp screen, both with
        // the same 2 dp gap; the geometry is in dp, density-independent.
        val referenceCell = BoardGeometry.cellSizeForWidth(
            360f - 2 * BoardGeometry.EDGE_MARGIN_DP,
        )
        val narrowCell = BoardGeometry.cellSizeForWidth(
            320f - 2 * BoardGeometry.EDGE_MARGIN_DP,
        )
        for (cellSize in listOf(referenceCell, narrowCell)) {
            val stride = cellSize + BoardGeometry.CELL_GAP_DP

            // The finger's cell is the bottom-left of the box: a 2x2
            // piece under the finger at (4, 2) anchors at (3, 2).
            assertEquals(
                Anchor(3, 2),
                BoardGeometry.dragAnchorAt(
                    2 * stride + cellSize / 2f,
                    4 * stride + cellSize / 2f,
                    cellSize,
                    width = 2,
                    height = 2,
                ),
            )

            // Height 1 (dot): the anchor is the finger's cell.
            assertEquals(
                Anchor(5, 6),
                BoardGeometry.dragAnchorAt(
                    6 * stride + cellSize / 2f,
                    5 * stride + cellSize / 2f,
                    cellSize,
                    width = 1,
                    height = 1,
                ),
            )

            // Height 3: the box sits two rows above the finger.
            assertEquals(
                Anchor(5, 0),
                BoardGeometry.dragAnchorAt(
                    0 * stride + cellSize / 2f,
                    7 * stride + cellSize / 2f,
                    cellSize,
                    width = 1,
                    height = 3,
                ),
            )

            // The four corners are reachable (T10, AC-1): the clamping
            // keeps the box on the board near the edges.
            assertEquals(
                Anchor(0, 0),
                BoardGeometry.dragAnchorAt(cellSize / 2f, cellSize / 2f, cellSize, 2, 2),
            )
            assertEquals(
                Anchor(0, 6),
                BoardGeometry.dragAnchorAt(
                    7 * stride + cellSize / 2f, cellSize / 2f, cellSize, 2, 2,
                ),
            )
            assertEquals(
                Anchor(6, 0),
                BoardGeometry.dragAnchorAt(
                    cellSize / 2f, 7 * stride + cellSize / 2f, cellSize, 2, 2,
                ),
            )
            assertEquals(
                Anchor(6, 6),
                BoardGeometry.dragAnchorAt(
                    7 * stride + cellSize / 2f,
                    7 * stride + cellSize / 2f,
                    cellSize,
                    2,
                    2,
                ),
            )

            // The bottom row is reachable: the finger on row 7 gives the
            // maximum anchor row (8 - height) for every height.
            for (height in 1..3) {
                assertEquals(
                    Anchor(8 - height, 3),
                    BoardGeometry.dragAnchorAt(
                        3 * stride + cellSize / 2f,
                        7 * stride + cellSize / 2f,
                        cellSize,
                        width = 1,
                        height = height,
                    ),
                )
            }
        }
    }

    @Test
    fun `dragAnchorAt rejects gaps, outside and negative points at two densities`() {
        val referenceCell = BoardGeometry.cellSizeForWidth(
            360f - 2 * BoardGeometry.EDGE_MARGIN_DP,
        )
        val narrowCell = BoardGeometry.cellSizeForWidth(
            320f - 2 * BoardGeometry.EDGE_MARGIN_DP,
        )
        for (cellSize in listOf(referenceCell, narrowCell)) {
            val side = BoardGeometry.boardSideDp(cellSize)

            // A point inside a gap belongs to no cell, so no anchor.
            assertNull(
                BoardGeometry.dragAnchorAt(
                    cellSize + BoardGeometry.CELL_GAP_DP / 2f, 0f, cellSize, 1, 1,
                ),
            )

            // Outside the board: never an anchor. The outer right edge is
            // not a cell, so it never becomes column 7 nor column 8
            // (T10, AC-1); same for the outer bottom edge.
            assertNull(BoardGeometry.dragAnchorAt(-1f, 0f, cellSize, 2, 2))
            assertNull(BoardGeometry.dragAnchorAt(0f, -1f, cellSize, 2, 2))
            assertNull(BoardGeometry.dragAnchorAt(side, 0f, cellSize, 2, 2))
            assertNull(BoardGeometry.dragAnchorAt(0f, side, cellSize, 2, 2))

            // Negative coordinates are never truncated toward zero: a
            // point just left of the origin is outside, not column 0.
            assertNull(BoardGeometry.dragAnchorAt(-0.5f, 100f, cellSize, 1, 1))
            assertNull(BoardGeometry.dragAnchorAt(100f, -0.5f, cellSize, 1, 1))

            // Just inside the outer right edge: column 7, clamped to the
            // valid maximum for a 2-wide piece (column 6).
            assertEquals(
                Anchor(0, 6),
                BoardGeometry.dragAnchorAt(side - 0.001f, 0f, cellSize, 2, 2),
            )
        }
    }

    @Test
    fun `anchorForCursor clamps the box at the four edges and keeps the corners reachable`() {
        // AC-3/AC-5 of docs/tasks/T23.md (issue #23): the cursor cell
        // is the desired top-left of the box, clamped to the valid
        // range 0..8-width × 0..8-height — the same convention as
        // dragAnchorAt. The cursor itself stays 0..7 on both axes;
        // the clamp keeps the box on the board at the four edges.

        // The origin: a 2x2 box at (0, 0) anchors at (0, 0); the dot
        // at the far corner reaches (7, 7).
        assertEquals(Anchor(0, 0), BoardGeometry.anchorForCursor(Cell(0, 0), 2, 2))
        assertEquals(Anchor(7, 7), BoardGeometry.anchorForCursor(Cell(7, 7), 1, 1))

        // The far corner: a 2x2 box at (7, 7) clamps to (6, 6) — the
        // bottom-right corner of the board stays reachable.
        assertEquals(Anchor(6, 6), BoardGeometry.anchorForCursor(Cell(7, 7), 2, 2))

        // The four edges: a 4-wide bar at column 7 clamps to column 4
        // (8 - 4); a 3-tall trio at row 7 clamps to row 5 (8 - 3).
        assertEquals(Anchor(3, 4), BoardGeometry.anchorForCursor(Cell(3, 7), width = 4, height = 1))
        assertEquals(Anchor(5, 2), BoardGeometry.anchorForCursor(Cell(7, 2), width = 1, height = 3))
        // The left and top edges keep the cursor as the anchor.
        assertEquals(Anchor(2, 0), BoardGeometry.anchorForCursor(Cell(2, 0), width = 3, height = 2))
        assertEquals(Anchor(0, 5), BoardGeometry.anchorForCursor(Cell(0, 5), width = 2, height = 1))

        // Every cursor cell of every piece shape stays on the board:
        // the clamp never produces an anchor outside the valid range
        // for widths 1..4 and heights 1..3 (the catalog box range).
        for (width in 1..4) {
            for (height in 1..3) {
                for (row in 0 until Board.SIZE) {
                    for (column in 0 until Board.SIZE) {
                        val anchor =
                            BoardGeometry.anchorForCursor(Cell(row, column), width, height)
                        assertTrue(
                            "row of a $width×$height box at ($row, $column)",
                            anchor.row in 0..(Board.SIZE - height),
                        )
                        assertTrue(
                            "column of a $width×$height box at ($row, $column)",
                            anchor.column in 0..(Board.SIZE - width),
                        )
                    }
                }
            }
        }
    }
}