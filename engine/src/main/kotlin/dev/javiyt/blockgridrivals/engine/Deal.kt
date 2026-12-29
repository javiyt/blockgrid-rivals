package dev.javiyt.blockgridrivals.engine

/**
 * Reparto reproducible de tandas de tres piezas (docs/tareas/T06.md).
 *
 * El generador es un LCG puro sobre un estado de 32 bits sin signo
 * almacenado en [Long] (docs/REGLAS.md, «Modo Libre»):
 * `s = (1664525 * s + 1013904223) and 0xffffffff` y el índice de pieza es
 * `(s * 12) / 2^32` por división entera. No hay generadores globales ni
 * estado compartido (norma de docs/ARQUITECTURA.md): cada función es pura y
 * el estado viaja explícitamente en [DealState], que puede serializarse y
 * restaurarse desde datos primitivos para reanudar una partida.
 *
 * La bandeja tiene tres huecos fijos A, B y C (índices 0, 1 y 2) con
 * identificadores de pieza opcionales: un hueco gastado queda `null` hasta
 * la reposición. Gastar un hueco no avanza el generador; la reposición de
 * una tanda nueva (tres extracciones en orden A, B, C) ocurre solo cuando
 * la bandeja queda vacía. Puede haber duplicados dentro de una tanda.
 *
 * Extracción y consulta están separadas: [draw] y [newDeal]/[consume]
 * cambian el estado del generador; leer [DealState.tray] es una consulta
 * pura. El motor nunca baraja al previsualizar, rotar la pantalla o reabrir
 * la app (docs/REGLAS.md, «Resolver una jugada»).
 */

/** Multiplicador del LCG del reparto (docs/REGLAS.md, «Modo Libre»). */
const val DRAW_MULTIPLIER: Long = 1664525L

/** Incremento del LCG del reparto (docs/REGLAS.md, «Modo libre»). */
const val DRAW_INCREMENT: Long = 1013904223L

/** Máscara del estado de 32 bits sin signo almacenado en [Long]. */
const val DRAW_MASK: Long = 0xffffffffL

/** Número de huecos de la bandeja: posiciones fijas A, B y C. */
const val TRAY_SIZE: Int = 3

private const val CATALOG_SIZE = 12
private const val TWO_POW_32 = 4294967296L

/**
 * Una extracción del generador: el identificador de pieza elegido y el
 * siguiente estado del generador (fila `draw(state)` de
 * docs/ARQUITECTURA.md). Función pura; el estado se pasa explícitamente.
 */
data class Draw(val piece: PieceId, val nextState: Long)

/**
 * Da un paso del LCG del reparto sobre [state] y devuelve el nuevo estado
 * en el rango `0..0xffffffff`. Sin efectos secundarios y sin estado
 * global; [state] puede ser cualquier valor en el rango de 32 bits.
 */
fun nextDrawState(state: Long): Long {
    // El producto cabe en Long: 1664525 * 0xffffffff < Long.MAX_VALUE.
    return (DRAW_MULTIPLIER * state + DRAW_INCREMENT) and DRAW_MASK
}

/**
 * Realiza una extracción desde [state]: aplica un paso del LCG y traduce
 * el estado al índice del catálogo `(s * 12) / 2^32` (división entera).
 * No muta nada; devuelve pieza e siguiente estado como [Draw].
 */
fun draw(state: Long): Draw {
    val nextState = nextDrawState(state)
    val index = (nextState * CATALOG_SIZE) / TWO_POW_32
    return Draw(PieceId.of(index.toInt()), nextState)
}

/**
 * Bandeja de tres huecos fijos A, B y C (índices 0, 1 y 2) con
 * identificadores de pieza opcionales. Un hueco gastado se representa con
 * `null` y permanece vacío hasta la reposición conjunta. Inmutable y con
 * igualdad por contenido, como el resto de modelos del motor.
 */
data class Tray(val pieces: List<PieceId?>) {

    init {
        require(pieces.size == TRAY_SIZE) { "tray must have exactly $TRAY_SIZE slots" }
    }

    /** Cierto si los tres huecos tienen pieza (tanda recién repartida). */
    val isFull: Boolean
        get() = pieces.all { it != null }

    /** Cierto si los tres huecos están gastados. */
    val isEmpty: Boolean
        get() = pieces.all { it == null }
}

/**
 * Fragmento del estado estable de docs/ARQUITECTURA.md relativo al reparto
 * (docs/tareas/T06.md): la semilla con la que se creó la sesión, el estado
 * actual `s` del generador y la bandeja de tres huecos con IDs opcionales.
 * Al ser una data class inmutable, puede serializarse a primitivos y
 * restaurarse tal cual para reanudar la partida (AC-3 de T06).
 */
data class DealState(
    /** Semilla elegida por la app al crear la sesión (docs/REGLAS.md). */
    val seed: Long,

    /** Estado actual del generador, en el rango `0..0xffffffff`. */
    val state: Long,

    /** Bandeja actual con los tres huecos fijos; los gastados son `null`. */
    val tray: Tray,
)

/**
 * Crea una tanda nueva a partir de [seed]: consume tres extracciones en el
 * orden de huecos A, B y C (docs/REGLAS.md, «Modo Libre»). La semilla se
 * normaliza a 32 bits sin signo antes de extraer. Determinista: la misma
 * semilla produce siempre la misma tanda y el mismo estado.
 */
fun newDeal(seed: Long): DealState {
    val (state, tray) = dealThree(seed and DRAW_MASK)
    return DealState(seed = seed, state = state, tray = tray)
}

/**
 * Gasta el hueco [slot] (0 = A, 1 = B, 2 = C) de [deal]. Solo el hueco
 * indicado se queda vacío; el estado del generador no avanza salvo que la
 * bandeja quede vacía, en cuyo caso se repone una tanda nueva completa
 * (tres extracciones en orden A, B, C) — «Solo se reparte otra tanda al
 * gastar las tres piezas» (docs/REGLAS.md).
 *
 * Función pura: una acción inválida (hueco fuera de rango o ya gastado)
 * lanza [IllegalArgumentException] sin modificar la entrada ni la próxima
 * extracción.
 */
fun consume(deal: DealState, slot: Int): DealState {
    require(slot in 0 until TRAY_SIZE) { "tray slot $slot outside 0..${TRAY_SIZE - 1}" }
    require(deal.tray.pieces[slot] != null) { "tray slot $slot is already empty" }

    val remaining = deal.tray.pieces.toMutableList().also { it[slot] = null }
    if (remaining.any { it != null }) {
        // Queda pieza en la bandeja: no se repone y el generador no avanza.
        return deal.copy(tray = Tray(remaining))
    }
    val (state, tray) = dealThree(deal.state)
    return deal.copy(state = state, tray = tray)
}

/**
 * Repone una tanda completa desde [state]: tres extracciones en el orden
 * de huecos A, B y C. Devuelve el estado final del generador y la bandeja
 * nueva. Helper privado compartido por [newDeal] y [consume].
 */
private fun dealThree(state: Long): Pair<Long, Tray> {
    var current = state
    val pieces = ArrayList<PieceId?>(TRAY_SIZE)
    repeat(TRAY_SIZE) {
        val drawn = draw(current)
        current = drawn.nextState
        pieces += drawn.piece
    }
    return current to Tray(pieces)
}