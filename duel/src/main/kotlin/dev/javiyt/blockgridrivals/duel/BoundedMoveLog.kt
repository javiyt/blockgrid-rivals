package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.TRAY_SIZE

/**
 * Bounded per-player move log of a duel room (docs/tasks/T30.md point
 * 1: «Create a bounded log per player, at most three moves per
 * batch»). The log groups the accepted [MoveEvent]s of one player into
 * finite batches of at most [limit] events ([TRAY_SIZE] by default,
 * the finite-batch size of T13), so the in-memory history of docs/DUELS.md
 * «Keep the history in memory during the room» never grows past the
 * batch bound and the transport of T31 can send it in bounded chunks.
 *
 * The log reports an overflow instead of hiding it: [append] returns
 * `false` and discards the event when the open batch is already full;
 * the caller must [sealBatch] first. [DuelMirror] seals automatically
 * when a batch fills, so a player's whole (finite) history is kept as a
 * list of bounded batches.
 *
 * Pure and deterministic: no I/O, no clock. The events travel as
 * values; the log stores defensive copies of the batch lists so a
 * caller can never mutate a sealed batch through [batches].
 */
class BoundedMoveLog(val limit: Int = TRAY_SIZE) {

    init {
        require(limit > 0) { "batch limit must be positive, got $limit" }
    }

    /** Sealed batches, in append order; each one holds at most [limit] events. */
    private val sealed = mutableListOf<List<MoveEvent>>()

    /** The batch currently accepting events; empty once sealed. */
    private var open = mutableListOf<MoveEvent>()

    /** Total events stored across all batches (sealed plus open). */
    val size: Int
        get() = sealed.sumOf { it.size } + open.size

    /**
     * Appends [event] to the open batch. Returns `true` when stored;
     * `false` — and the event is discarded — when the open batch
     * already holds [limit] events (docs/tasks/T30.md: «at most three
     * moves per batch»; the overflow is reported, not swallowed).
     */
    fun append(event: MoveEvent): Boolean {
        if (open.size >= limit) return false
        open += event
        return true
    }

    /**
     * Closes the open batch so the next [append] starts a fresh one.
     * Returns `false` when there is nothing open to seal (an empty
     * batch is never sealed, keeping [batches] free of empties).
     */
    fun sealBatch(): Boolean {
        if (open.isEmpty()) return false
        sealed += ArrayList(open)
        open = mutableListOf()
        return true
    }

    /**
     * Immutable view of the log: the sealed batches in append order
     * followed by the open batch when it is not empty. Every batch
     * holds at most [limit] events; each returned list is a fresh
     * copy, so a caller can never mutate the log through the view.
     */
    fun batches(): List<List<MoveEvent>> =
        sealed.map { ArrayList(it) } + if (open.isEmpty()) emptyList() else listOf(ArrayList(open))
}