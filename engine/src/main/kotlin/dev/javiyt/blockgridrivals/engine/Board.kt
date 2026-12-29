package dev.javiyt.blockgridrivals.engine

/**
 * Estado de ocupación inmutable del tablero 8×8 (docs/ARQUITECTURA.md:
 * modelos por valor, igualdad por contenido y colecciones inmutables de cara
 * al llamador).
 *
 * La igualdad y el hash dependen solo del contenido de [occupied], no del
 * orden en que se añadieron las casillas: dos tableros con las mismas casillas
 * son iguales y tienen el mismo código hash.
 */
data class Board(val occupied: Set<Cell>) {

    companion object {
        /** Lado del tablero: 8×8 = 64 casillas. */
        const val SIZE: Int = 8

        /** Tablero vacío: cero casillas ocupadas. */
        fun empty(): Board = Board(emptySet())

        /**
         * Construye un tablero a partir de cualquier colección de casillas
         * válidas. Las casillas repetidas colapsan: el estado es un conjunto.
         */
        fun of(cells: Iterable<Cell>): Board = Board(cells.toSet())
    }

    /** Número de casillas ocupadas. */
    val count: Int get() = occupied.size

    /** Verdadero si [cell] está ocupada. */
    fun contains(cell: Cell): Boolean = cell in occupied

    /**
     * Devuelve una copia de este tablero con [cell] añadida, sin mutar el
     * original. Rechaza con [IllegalArgumentException] si la casilla ya está
     * ocupada: una acción inválida devuelve motivo y no modifica el estado
     * (docs/REGLAS.md, «Resolver una jugada»).
     */
    fun with(cell: Cell): Board {
        require(cell !in occupied) { "cell $cell is already occupied" }
        return Board(occupied + cell)
    }

    /**
     * Devuelve una copia de este tablero sin [cell]. Si la casilla no estaba
     * ocupada, el resultado equivale al original.
     */
    fun without(cell: Cell): Board = Board(occupied - cell)
}