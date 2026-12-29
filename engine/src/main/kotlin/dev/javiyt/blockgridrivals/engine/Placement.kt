package dev.javiyt.blockgridrivals.engine

/**
 * Ancla de una colocación: la esquina superior izquierda de la caja de la
 * forma, aunque esa esquina esté vacía (docs/REGLAS.md, «Tablero y bandeja»).
 *
 * No se valida el rango a propósito: las anclas fuera del tablero (p. ej.
 * `(-1, 0)`) son entrada legítima que [inspect] debe rechazar con
 * [RejectionReason.OUT_OF_BOUNDS], no un error de construcción.
 */
data class Anchor(val row: Int, val column: Int)

/**
 * Motivos de rechazo de una colocación (docs/tareas/T04.md). El orden de
 * declaración es contractual: una colocación que a la vez se sale del
 * tablero y solapa reporta primero [OUT_OF_BOUNDS].
 */
enum class RejectionReason {
    /** alguna celda de la forma cae fuera del tablero 8×8; no se recorta. */
    OUT_OF_BOUNDS,

    /** alguna celda de la forma cae sobre una casilla ocupada. */
    OVERLAP,
}

/**
 * Resultado de [inspect]: las celdas de la forma dentro del tablero y la
 * causa de rechazo si la hay. En caso de rechazo, [cells] contiene solo las
 * celdas que caen dentro del tablero (lista vacía cuando el ancla y toda la
 * forma quedan fuera) y sirve para vistas previas sin efecto sobre el estado.
 */
data class PlacementInspection(val cells: List<Cell>, val rejection: RejectionReason?)

/**
 * Resultado de [place]: éxito con el tablero nuevo y las casillas añadidas,
 * o rechazo con su motivo. El tablero original nunca se muta: en el rechazo
 * el llamador conserva el estado íntegro (atomicidad).
 */
sealed class Placement {

    /** Colocación aceptada: tablero inmutable nuevo y casillas añadidas. */
    data class Success(val board: Board, val addedCells: Set<Cell>) : Placement()

    /** Colocación rechazada: el motivo y el tablero original intacto. */
    data class Failure(val reason: RejectionReason) : Placement()
}

/**
 * Única regla de colisión del juego (docs/ARQUITECTURA.md): determina si
 * [shape] anclada en [anchor] puede colocarse sobre [board] y qué casillas
 * afectaría. Motivos en orden contractual: [RejectionReason.OUT_OF_BOUNDS]
 * antes que [RejectionReason.OVERLAP]. Una forma que se sale del tablero se
 * rechaza entera; nunca se recorta. Es una consulta pura sin efectos.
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
 * Colocación inmutable que reutiliza [inspect]. En el éxito devuelve un
 * tablero nuevo (el original es inmutable y no se muta) junto al conjunto de
 * casillas añadidas; en el rechazo devuelve el motivo y el tablero original
 * queda intacto, sin efecto parcial.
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