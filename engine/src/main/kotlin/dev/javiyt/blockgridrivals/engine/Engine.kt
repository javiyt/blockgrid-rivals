package dev.javiyt.blockgridrivals.engine

/** Engine version. It is noted in T01's PR and preserved in the catalog. */
const val ENGINE_VERSION: String = "0.1.0"

/**
 * Immutable boot information, compared by content.
 *
 * T01 only initializes the project. The real game API (Board, Piece,
 * newGame, play…) arrives with T03 and later tasks; this entry point
 * is deliberately minimal and pure: no Context, clock, I/O, Compose,
 * coroutines or global generators (docs/ARCHITECTURE.md).
 */
data class EngineInfo(val name: String, val version: String)

/** Boots the engine and returns deterministic information, without side effects. */
fun boot(): EngineInfo = EngineInfo(name = "blockgrid-rivals-engine", version = ENGINE_VERSION)
