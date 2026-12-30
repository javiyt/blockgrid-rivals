package dev.javiyt.blockgridrivals.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirror geometry of the local daily challenge (docs/RULES.md
 * «Local daily challenge»: «Mirror the board and the geometry of each
 * piece within its box, even if the new orientation does not exist in
 * the catalog»; docs/tasks/T19.md).
 *
 * The mirror is verified as a pure geometric contract, independent of
 * any session: involution on the catalog shapes and on the boards, the
 * reference case of the mirrored anchor from docs/RULES.md, and the
 * commutation of placement with mirroring — placing a shape at an
 * anchor on the original board is equivalent to placing its mirrored
 * shape at the mirrored anchor on the mirrored board, with the same
 * rejection reason and the mirrored cells. The end-to-end replay of the
 * 24 real solutions over the mirrored sessions lives in
 * [dev.javiyt.blockgridrivals.engine.campaign.DailyReplayTest].
 */
class MirrorTest {

    // ----------------------------------------------------------------
    // Shapes: involution, box containment, identity.
    // ----------------------------------------------------------------

    @Test
    fun `mirroring a catalog shape twice returns the original`() {
        ShapeCatalog.shapes.forEach { shape ->
            assertEquals(
                "shape ${shape.name} is not an involution under mirroring",
                shape,
                shape.mirrored().mirrored(),
            )
        }
    }

    @Test
    fun `mirrored shapes stay inside their box and keep their identity`() {
        ShapeCatalog.shapes.forEach { shape ->
            val mirrored = shape.mirrored()
            // The mirrored geometry is derived, not a catalog entry:
            // identity, name and code are preserved.
            assertEquals(shape.id, mirrored.id)
            assertEquals(shape.name, mirrored.name)
            assertEquals(shape.code, mirrored.code)
            assertEquals(shape.size, mirrored.size)
            assertEquals(shape.width, mirrored.width)
            assertEquals(shape.height, mirrored.height)
            // Every mirrored offset stays inside the box (the Shape
            // contract guarantees normalization: min row and column 0).
            mirrored.offsets.forEach { offset ->
                assertTrue(
                    "offset $offset of ${shape.name} leaves the box width",
                    offset.column in 0 until shape.width,
                )
                assertTrue(
                    "offset $offset of ${shape.name} leaves the box height",
                    offset.row in 0 until shape.height,
                )
            }
        }
    }

    @Test
    fun `asymmetric shapes mirror to their documented counterparts`() {
        // elbow "X./XX" mirrors to the geometry of angle ".X/XX" and
        // back: both are in the catalog, so the mirror pair is closed.
        // The comparison is on the occupied cells: the mirrored offsets
        // keep the source order of the original shape, which the decoder
        // of the counterpart may list differently.
        val elbow = ShapeCatalog.byIndex(5)
        val angle = ShapeCatalog.byIndex(6)
        assertEquals(angle.offsets.toSet(), elbow.mirrored().offsets.toSet())
        assertEquals(elbow.offsets.toSet(), angle.mirrored().offsets.toSet())
        // The mirrored shape keeps the identity of its original piece:
        // it is a derived geometry, not a catalog entry.
        assertEquals(elbow.id, elbow.mirrored().id)
        assertEquals(angle.id, angle.mirrored().id)

        // The symmetric shapes mirror to themselves: the occupied cells
        // are preserved (the mirrored offsets keep the source order,
        // which may differ from the decoder's, so the comparison is on
        // the cell set); identity and code are preserved too.
        listOf(0, 1, 2, 3, 4, 7, 8, 10).forEach { index ->
            val shape = ShapeCatalog.byIndex(index)
            val mirrored = shape.mirrored()
            assertEquals(
                "shape ${shape.name} is symmetric and must mirror to itself",
                shape.offsets.toSet(),
                mirrored.offsets.toSet(),
            )
            assertEquals(shape.id, mirrored.id)
            assertEquals(shape.code, mirrored.code)
        }
    }

    @Test
    fun `a mirrored orientation outside the catalog is derived, never substituted`() {
        // step ".XX/XX." mirrors to "XX./XX.", which is NOT a catalog
        // orientation: the daily derives it (docs/RULES.md: «even if
        // the new orientation does not exist in the catalog»), it is
        // never mapped to another catalog entry.
        val step = ShapeCatalog.byIndex(9)
        val mirroredStep = step.mirrored()
        // The map preserves the source order of the offsets.
        assertEquals(
            listOf(Offset(0, 1), Offset(0, 0), Offset(1, 2), Offset(1, 1)),
            mirroredStep.offsets,
        )
        ShapeCatalog.shapes.forEach { candidate ->
            assertNotEquals(
                "the mirrored step must not collide with catalog shape ${candidate.name}",
                candidate.offsets,
                mirroredStep.offsets,
            )
        }

        // chair "X./X./XX" mirrors to ".X/.X/XX", also outside the catalog.
        val chair = ShapeCatalog.byIndex(11)
        assertEquals(
            listOf(Offset(0, 1), Offset(1, 1), Offset(2, 1), Offset(2, 0)),
            chair.mirrored().offsets,
        )
    }

    // ----------------------------------------------------------------
    // Boards: involution and column mapping.
    // ----------------------------------------------------------------

    @Test
    fun `mirroring a board twice returns the original`() {
        val boards = listOf(
            Board.empty(),
            Board.of(setOf(Cell(0, 0), Cell(7, 7), Cell(3, 4))),
            // A campaign-like occupancy: the row 0 blocks of L01 plus a
            // gem cell, the shapes the daily boards take.
            Board.of(
                (0 until 6).map { column -> Cell(0, column) }.toSet() + setOf(Cell(2, 3)),
            ),
            // A full board: the mirror of a full board is the full board.
            Board.of(
                (0 until Board.SIZE).flatMap { row ->
                    (0 until Board.SIZE).map { column -> Cell(row, column) }
                },
            ),
        )
        boards.forEach { board ->
            assertEquals(board, board.mirrored().mirrored())
        }
    }

    @Test
    fun `board mirroring maps every cell to column 7 - column`() {
        val board = Board.of(setOf(Cell(0, 0), Cell(2, 7), Cell(5, 3)))
        val mirrored = board.mirrored()
        assertEquals(3, mirrored.count)
        assertTrue(Cell(0, 7) in mirrored.occupied)
        assertTrue(Cell(2, 0) in mirrored.occupied)
        assertTrue(Cell(5, 4) in mirrored.occupied)
        // The original is untouched (immutability).
        assertEquals(3, board.count)
        assertTrue(Cell(0, 0) in board.occupied)
    }

    // ----------------------------------------------------------------
    // Anchors: the RULES reference case and the involution.
    // ----------------------------------------------------------------

    @Test
    fun `mirrored anchor follows the RULES reference case`() {
        // docs/RULES.md: «Mirrored anchor (r, 8−c−width)».
        // A square (width 2) at (0, 6) covers the columns 6..7; mirrored
        // it covers the columns 0..1, so its anchor is (0, 0).
        assertEquals(Anchor(0, 0), mirroredAnchor(Anchor(0, 6), 2))
        // The row is untouched; the column follows 8 - c - width.
        assertEquals(Anchor(5, 1), mirroredAnchor(Anchor(5, 4), 3))
        assertEquals(Anchor(3, 7), mirroredAnchor(Anchor(3, 0), 1))
    }

    @Test
    fun `mirrored anchor is an involution for every width`() {
        (0 until Board.SIZE).forEach { row ->
            (0 until Board.SIZE).forEach { column ->
                (1..Board.SIZE).forEach { width ->
                    val anchor = Anchor(row, column)
                    val mirrored = mirroredAnchor(anchor, width)
                    assertEquals(anchor, mirroredAnchor(mirrored, width))
                    // A placement that fits (column + width <= 8) keeps
                    // its mirrored anchor inside the board.
                    if (column + width <= Board.SIZE) {
                        assertTrue(
                            "mirrored column of $anchor (width $width) left the board",
                            mirrored.column in 0 until Board.SIZE,
                        )
                    }
                }
            }
        }
    }

    // ----------------------------------------------------------------
    // Placement commutes with mirroring (the core geometric contract).
    // ----------------------------------------------------------------

    @Test
    fun `placement commutes with mirroring on every anchor`() {
        // A fixture board with blocks and a gem-like cell, like a
        // campaign level; the sweep covers every shape and every anchor.
        val board = Board.of(
            (0 until 6).map { column -> Cell(0, column) }.toSet() +
                setOf(Cell(3, 3), Cell(4, 4)),
        )
        val mirroredBoard = board.mirrored()

        ShapeCatalog.shapes.forEach { shape ->
            (0 until Board.SIZE).forEach { row ->
                (0 until Board.SIZE).forEach { column ->
                    val anchor = Anchor(row, column)
                    val mirroredAnchor = mirroredAnchor(anchor, shape.width)

                    val original = inspect(board, shape, anchor)
                    val mirrored = inspect(mirroredBoard, shape.mirrored(), mirroredAnchor)

                    // The rejection reason is identical: bounds and
                    // overlap map bijectively under the mirror.
                    assertEquals(
                        "rejection differs for ${shape.name} at $anchor",
                        original.rejection,
                        mirrored.rejection,
                    )

                    if (original.rejection == null) {
                        val expected = original.cells
                            .map { cell -> Cell(cell.row, Board.SIZE - 1 - cell.column) }
                            .toSet()
                        assertEquals(
                            "cells differ for ${shape.name} at $anchor",
                            expected,
                            mirrored.cells.toSet(),
                        )
                        // place() agrees with inspect() under the mirror.
                        val placed = place(mirroredBoard, shape.mirrored(), mirroredAnchor)
                        assertTrue(
                            "mirrored placement of ${shape.name} at $anchor was rejected",
                            placed is Placement.Success,
                        )
                        assertEquals(
                            expected,
                            (placed as Placement.Success).addedCells,
                        )
                    }
                }
            }
        }
    }
}