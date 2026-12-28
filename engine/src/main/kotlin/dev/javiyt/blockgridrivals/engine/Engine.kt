package dev.javiyt.blockgridrivals.engine

/** Versión del motor. Se anota en la PR de T01 y se conserva en el catálogo. */
const val ENGINE_VERSION: String = "0.1.0"

/**
 * Información de arranque inmutable, comparada por contenido.
 *
 * T01 solo inicializa el proyecto. La API real del juego (Board, Piece,
 * newGame, play…) llega con T03 y tareas posteriores; este punto de entrada
 * es deliberadamente mínimo y puro: sin Context, reloj, E/S, Compose,
 * coroutines ni generadores globales (docs/ARQUITECTURA.md).
 */
data class EngineInfo(val name: String, val version: String)

/** Arranca el motor y devuelve información determinista, sin efectos secundarios. */
fun boot(): EngineInfo = EngineInfo(name = "blockgrid-rivals-engine", version = ENGINE_VERSION)
