package dev.javiyt.blockgridrivals.engine

/**
 * Casilla del tablero 8×8 (docs/REGLAS.md, «Tablero y bandeja»).
 *
 * Coordenadas `(fila, columna)` con origen arriba a la izquierda y valores
 * 0..7. Modelo por valor con igualdad por contenido; la construcción valida
 * los límites, por lo que `(0, 8)` o `(-1, 0)` no pueden existir como celda.
 */
data class Cell(val row: Int, val column: Int) {

    init {
        require(row in 0 until Board.SIZE) { "row $row outside 0..${Board.SIZE - 1}" }
        require(column in 0 until Board.SIZE) { "column $column outside 0..${Board.SIZE - 1}" }
    }

    companion object {
        /**
         * Devuelve la casilla `(row, column)` o `null` si queda fuera del
         * tablero; las coordenadas inválidas nunca se convierten en índices.
         */
        fun of(row: Int, column: Int): Cell? =
            if (row in 0 until Board.SIZE && column in 0 until Board.SIZE) {
                Cell(row, column)
            } else {
                null
            }
    }
}