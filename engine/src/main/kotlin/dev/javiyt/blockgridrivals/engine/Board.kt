package dev.javiyt.blockgridrivals.engine

/**
 * Immutable occupancy state of the 8×8 board (docs/ARCHITECTURE.md:
 * value models, equality by content and immutable collections toward
 * the caller).
 *
 * Equality and hash depend only on the content of [occupied], not on the
 * order in which the cells were added: two boards with the same cells
 * are equal and have the same hash code.
 */
data class Board(val occupied: Set<Cell>) {

    companion object {
        /** Side of the board: 8×8 = 64 cells. */
        const val SIZE: Int = 8

        /** Empty board: zero occupied cells. */
        fun empty(): Board = Board(emptySet())

        /**
         * Builds a board from any collection of
         * valid cells. Repeated cells collapse: the state is a set.
         */
        fun of(cells: Iterable<Cell>): Board = Board(cells.toSet())
    }

    /** Number of occupied cells. */
    val count: Int get() = occupied.size

    /** True if [cell] is occupied. */
    fun contains(cell: Cell): Boolean = cell in occupied

    /**
     * Returns a copy of this board with [cell] added, without mutating the
     * original. Rejects with [IllegalArgumentException] if the cell is already
     * occupied: an invalid action returns a reason and does not modify the
     * state (docs/RULES.md, «Resolving a move»).
     */
    fun with(cell: Cell): Board {
        require(cell !in occupied) { "cell $cell is already occupied" }
        return Board(occupied + cell)
    }

    /**
     * Returns a copy of this board without [cell]. If the cell was not
     * occupied, the result is equivalent to the original.
     */
    fun without(cell: Cell): Board = Board(occupied - cell)
}
