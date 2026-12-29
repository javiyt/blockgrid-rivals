package dev.javiyt.blockgridrivals.engine

/**
 * Anchor of a placement: the top-left corner of the shape's
 * box, even if that corner is empty (docs/RULES.md, «Board and tray»).
 *
 * The range is not validated on purpose: anchors outside the board (e.g.
 * `(-1, 0)`) are legitimate input that [inspect] must reject with
 * [RejectionReason.OUT_OF_BOUNDS], not a construction error.
 */
data class Anchor(val row: Int, val column: Int)

/**
 * Rejection reasons of a placement (docs/tasks/T04.md). The declaration
 * order is contractual: a placement that is both out of bounds and overlaps
 * reports [OUT_OF_BOUNDS] first.
 */
enum class RejectionReason {
    /** some cell of the shape falls outside the 8×8 board; it is not cropped. */
    OUT_OF_BOUNDS,

    /** some cell of the shape falls on an occupied cell. */
    OVERLAP,
}

/**
 * Result of [inspect]: the cells of the shape inside the board and
 * the rejection reason if there is one. In case of rejection, [cells] contains only the
 * cells that fall inside the board (empty list when the anchor and the whole
 * shape fall outside) and serves for previews without effect on the state.
 */
data class PlacementInspection(val cells: List<Cell>, val rejection: RejectionReason?)

/**
 * Result of [place]: success with the new board and the added cells,
 * or rejection with its reason. The original board is never mutated: on rejection
 * the caller keeps the state intact (atomicity).
 */
sealed class Placement {

    /** Accepted placement: new immutable board and added cells. */
    data class Success(val board: Board, val addedCells: Set<Cell>) : Placement()

    /** Rejected placement: the reason and the original board intact. */
    data class Failure(val reason: RejectionReason) : Placement()
}

/**
 * Single collision rule of the game (docs/ARCHITECTURE.md): determines whether
 * [shape] anchored at [anchor] can be placed on [board] and which cells
 * it would affect. Reasons in contractual order: [RejectionReason.OUT_OF_BOUNDS]
 * before [RejectionReason.OVERLAP]. A shape that goes off the board is
 * rejected entirely; it is never cropped. It is a pure query without effects.
 */
fun inspect(board: Board, shape: Shape, anchor: Anchor): PlacementInspection {
    val targets = shape.offsets.mapNotNull { offset ->
        Cell.of(anchor.row + offset.row, anchor.column + offset.column)
    }
    if (targets.size != shape.size) {
        return PlacementInspection(targets, RejectionReason.OUT_OF_BOUNDS)
    }
    if (targets.any { it in board.occupied }) {
        return PlacementInspection(targets, RejectionReason.OVERLAP)
    }
    return PlacementInspection(targets, null)
}

/**
 * Immutable placement that reuses [inspect]. On success it returns a
 * new board (the original is immutable and is not mutated) together with the set of
 * added cells; on rejection it returns the reason and the original board
 * remains intact, without partial effect.
 */
fun place(board: Board, shape: Shape, anchor: Anchor): Placement {
    val inspection = inspect(board, shape, anchor)
    val rejection = inspection.rejection
    return if (rejection == null) {
        Placement.Success(
            board = Board(board.occupied + inspection.cells),
            addedCells = inspection.cells.toSet(),
        )
    } else {
        Placement.Failure(rejection)
    }
}
