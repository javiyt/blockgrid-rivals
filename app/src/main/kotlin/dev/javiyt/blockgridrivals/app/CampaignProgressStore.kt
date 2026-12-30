package dev.javiyt.blockgridrivals.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Progress of one Adventure level (docs/tasks/T15.md, point 3): a
 * stable ID and the best score, plus the completion flag that drives
 * the unlocking. Immutable and compared by content, like the engine
 * models; it is published by [CampaignProgressStore] for the map.
 */
data class LevelProgress(
    /** Stable level identifier (L01–L24 in the included campaign). */
    val levelId: String,

    /** True once the level has been won at least once. */
    val completed: Boolean,

    /** Best score recorded for the level; zero until the first win. */
    val bestScore: Long,
)

/**
 * In-memory model of the Adventure progress (docs/tasks/T15.md,
 * point 3): «Model progress in memory with a stable ID and best score
 * per level». The unlocking semantics live here, not in the UI:
 *
 * - the first level of [levelOrder] is always unlocked;
 * - every other level unlocks when its predecessor in the global order
 *   is completed (docs/RULES.md: «At the start only L01 is
 *   available. Each first campaign victory opens the next level»), or
 *   when the level itself is completed: a completed level stays
 *   startable, because «Repeating levels and saving the best score per
 *   level is allowed»;
 * - [recordVictory] is idempotent: the first victory completes the
 *   level, and a replay only updates the best score (max), so repeating
 *   a completed level never opens anything beyond its successor
 *   (docs/tasks/T15.md AC-2).
 *
 * There is no persistence here (T17 owns it): the progress dies with
 * the process, so no data is stored and none can be lost. Mutations are
 * serialized with the same lock pattern as [GameViewModel] and the
 * observable state is a single [StateFlow] (docs/ARCHITECTURE.md).
 */
class CampaignProgressStore(
    levelOrder: List<String>,
    initialCompleted: Set<String> = emptySet(),
    initialBestScores: Map<String, Long> = emptyMap(),
) {

    private val lock = Any()

    /** Global order of the levels (L01–L24); the unlocking chain follows it. */
    private val orderedLevels: List<String> = levelOrder.toList()

    /** Known level IDs; unknown IDs are never unlocked nor recorded. */
    private val knownLevels: Set<String> = orderedLevels.toSet()

    private val entries: MutableMap<String, LevelProgress> = synchronized(lock) {
        val map = HashMap<String, LevelProgress>()
        orderedLevels.forEach { levelId ->
            val completed = levelId in initialCompleted
            val bestScore = initialBestScores[levelId] ?: 0L
            // The fixture seed (AC-2) and replayed best scores both land
            // here; a level without data stays out of the map.
            if (completed || bestScore > 0L) {
                map[levelId] = LevelProgress(levelId, completed, bestScore)
            }
        }
        map
    }

    private val _progress = MutableStateFlow(entries.toMap())

    /**
     * Observable progress per level (docs/ARCHITECTURE.md): only levels
     * with data (completed or with a recorded score) appear; a fresh
     * store publishes an empty map.
     */
    val progress: StateFlow<Map<String, LevelProgress>> = _progress.asStateFlow()

    /**
     * True when [levelId] can be started: the first level of the order
     * is always unlocked, the rest when the previous level of the order
     * is completed or when the level itself is completed (a completed
     * level stays replayable, docs/RULES.md «Included campaign»).
     * Unknown IDs are never unlocked, so direct navigation cannot open
     * them (docs/tasks/T15.md, point 3).
     */
    fun isUnlocked(levelId: String): Boolean = synchronized(lock) {
        val index = orderedLevels.indexOf(levelId)
        when {
            index < 0 -> false
            index == 0 -> true
            entries[levelId]?.completed == true -> true
            else -> entries[orderedLevels[index - 1]]?.completed == true
        }
    }

    /**
     * The level whose completion opens [levelId]; `null` for the first
     * level of the order and for unknown IDs. The blocked tiles of the
     * map use it to explain the requirement (docs/tasks/T15.md AC-1).
     */
    fun previousLevelId(levelId: String): String? = synchronized(lock) {
        val index = orderedLevels.indexOf(levelId)
        if (index > 0) orderedLevels[index - 1] else null
    }

    /**
     * The successor of [levelId] in the global order (docs/tasks/T16.md,
     * point 2: «offer retry, map and the next level if applicable»): the
     * level that the first victory of [levelId] opens. `null` for the
     * last level of the order — L24 has no successor, so the victory
     * panel shows the campaign close instead (AC-2: «L24 does not point
     * to L25») — and for unknown IDs, which are never playable (T15
     * point 3).
     */
    fun nextLevelId(levelId: String): String? = synchronized(lock) {
        val index = orderedLevels.indexOf(levelId)
        if (index in 0 until orderedLevels.lastIndex) orderedLevels[index + 1] else null
    }

    /**
     * Records a victory of [levelId] with [score] points (docs/RULES.md
     * step 4: victory is immediate). The first victory completes the
     * level and unlocks its successor; a replay keeps the completion and
     * only improves the best score (`max`), so repeating a completed
     * level never opens anything beyond its successor (AC-2). Idempotent
     * under recompositions and repeated submissions: it is called once
     * per accepted victory, under the [GameViewModel] lock.
     */
    fun recordVictory(levelId: String, score: Long) = synchronized(lock) {
        if (levelId !in knownLevels) {
            // Unknown content: nothing to unlock, nothing to record.
            return@synchronized
        }
        val previous = entries[levelId]
        val bestScore = maxOf(previous?.bestScore ?: 0L, score)
        entries[levelId] = LevelProgress(levelId, completed = true, bestScore = bestScore)
        _progress.value = entries.toMap()
    }

    /**
     * Restores campaign progress from a save document (docs/tasks/T18.md,
     * AC-4): the unlocked levels and the best scores recorded before the
     * process died come back. The merge is a `max` over what the store
     * already knows and idempotent under repetition: restoring the same
     * document twice never lowers a score nor re-opens anything beyond
     * the completion chain (docs/RULES.md «Included campaign»). Unknown
     * level IDs are ignored, exactly like [recordVictory].
     */
    fun restore(completed: Set<String>, bestScores: Map<String, Long>) = synchronized(lock) {
        completed.forEach { levelId ->
            if (levelId !in knownLevels) return@forEach
            val previous = entries[levelId]
            entries[levelId] = LevelProgress(
                levelId = levelId,
                completed = true,
                bestScore = maxOf(previous?.bestScore ?: 0L, bestScores[levelId] ?: 0L),
            )
        }
        bestScores.forEach { (levelId, score) ->
            if (levelId !in knownLevels || score <= 0L) return@forEach
            val previous = entries[levelId]
            if (previous == null || score > previous.bestScore) {
                entries[levelId] = LevelProgress(
                    levelId = levelId,
                    completed = previous?.completed ?: false,
                    bestScore = maxOf(previous?.bestScore ?: 0L, score),
                )
            }
        }
        _progress.value = entries.toMap()
    }
}