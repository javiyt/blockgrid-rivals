package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.app.LevelProgress
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.CampaignProgress
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.DealState
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.Tray
import java.time.LocalDate

/**
 * The whole versioned save document (docs/tasks/T17.md, docs/tasks/T18.md):
 * one immutable value with everything the app persists, and nothing else.
 *
 * AC-3 of T17 is explicit: the type carries only game data — never
 * dialogs, animations, selections or any other transient UI state. The
 * [SavedSession] mirrors the engine [GameState] field by field, the
 * campaign progress mirrors [CampaignProgress], and the remaining members
 * are the app-level record, unlocks and preferences. The serializer test
 * enforces this with a field whitelist, so a future transient field fails
 * the build instead of leaking into the file.
 *
 * Schema v2 (docs/tasks/T18.md) splits the single [session] of v1 into
 * one slot per game mode — [freeSession] and [campaignSession] — so the
 * two modes coexist without destroying each other, and adds [revision],
 * the monotonic write counter of the serialized save writer.
 *
 * Schema v3 (docs/tasks/T19.md) adds the [dailySession] slot: the saved
 * Daily challenge session, which carries its [SavedSession.challengeDate]
 * (the start date the session respects across midnight) and its
 * [SavedSession.mirrored] indicator. The mirrored geometry itself is
 * never stored: the engine derives it from the mode, so the slot only
 * preserves the date and documents the mirror. A v2 document migrates
 * with an empty daily slot; a slot is `null` when that mode has never
 * been played (or was discarded).
 *
 * Schema v4 (docs/tasks/T20.md) adds [stamps]: the daily stamp
 * calendar, one epoch day per won daily challenge (sorted ascending,
 * deduplicated, bounded by [SaveSchema.MAX_STAMPS]). The stamp is the
 * date of the victory event — the [SavedSession.challengeDate] of the
 * daily session — never a clock reading, so a clock rewind cannot
 * duplicate nor move a stamp (docs/RULES.md: «One stamp per date, with
 * no penalty for missing a day»). A v3 document migrates with empty
 * stamps.
 */
data class SaveDocument(
    /** Format version of the document (docs/ARCHITECTURE.md). */
    val schemaVersion: Int,

    /** Rules/content contract the document was produced against. */
    val rulesVersion: Int,

    /**
     * Monotonic write counter (docs/tasks/T18.md): the writer stamps
     * every document with the next revision and drops any document whose
     * revision is not newer than the last written one, so an out-of-order
     * or retried write can never regress the file.
     */
    val revision: Long,

    /** Saved Free session slot; `null` when never played or discarded. */
    val freeSession: SavedSession?,

    /** Saved Campaign session slot; `null` when never played or discarded. */
    val campaignSession: SavedSession?,

    /**
     * Saved Daily session slot (docs/tasks/T19.md); `null` when the
     * daily challenge has never been played or was discarded. A migrated
     * v2 document carries `null` here until a daily session is saved.
     */
    val dailySession: SavedSession?,

    /** Adventure progress per level (T15, point 3), in stable order. */
    val unlocks: List<SavedLevelProgress>,

    /** Best Free score achieved so far; negative values are invalid. */
    val record: Long,

    /**
     * Daily stamp calendar (docs/tasks/T20.md, schema v4): epoch days
     * of the won daily challenges, sorted ascending and deduplicated;
     * empty when no daily challenge has been won yet. Bounded by
     * [SaveSchema.MAX_STAMPS] (the validator rejects anything above).
     */
    val stamps: List<Long>,

    /** Known user preferences keyed by short name (e.g. `sound`). */
    val preferences: Map<String, String>,
) {

    companion object {
        /**
         * Builds a document from the engine state plus the app-level data.
         * The versions come from [SaveSchema] and the revision starts at
         * zero; the state fills the slot matching its mode and leaves the
         * other slot empty. The caller only supplies the unlocks, the
         * record, the stamps and the preferences.
         */
        fun fromEngine(
            state: GameState,
            unlocks: List<LevelProgress> = emptyList(),
            record: Long = 0L,
            stamps: List<Long> = emptyList(),
            preferences: Map<String, String> = emptyMap(),
        ): SaveDocument = SaveDocument(
            schemaVersion = SaveSchema.SUPPORTED_SCHEMA_VERSION,
            rulesVersion = SaveSchema.RULES_VERSION,
            revision = 0L,
            freeSession = if (state.mode == GameMode.FREE) SavedSession.fromEngine(state) else null,
            campaignSession = if (state.mode == GameMode.CAMPAIGN) SavedSession.fromEngine(state) else null,
            dailySession = if (state.mode == GameMode.DAILY) SavedSession.fromEngine(state) else null,
            unlocks = unlocks.map { SavedLevelProgress(it.levelId, it.completed, it.bestScore) },
            record = record,
            stamps = stamps,
            preferences = preferences,
        )
    }
}

/**
 * Serializable mirror of the engine [GameState]. Field-for-field copy with
 * engine types replaced by primitives, so the document never references a
 * class whose constructor can throw (docs/tasks/T17.md: validate first,
 * construct the engine objects only after).
 */
data class SavedSession(
    val mode: GameMode,
    val phase: GamePhase,
    val endReason: EndReason,

    /** Eight rows of eight characters (`.` empty, `X` occupied), row-major. */
    val board: List<String>,

    /** Seed with which the session was created: the LCG seed in Free
     *  mode, the campaign identity in Campaign and the daily identity
     *  ([dev.javiyt.blockgridrivals.engine.dailySessionId]) in Daily. */
    val seed: Long,

    /** Current generator state, unsigned 32-bit range. */
    val dealState: Long,

    /** Tray slots A, B, C; `null` is a spent slot. */
    val tray: List<Int?>,

    val turn: Long,
    val points: Long,
    val streak: Int,

    /** Campaign progress, or `null` in Free mode. */
    val campaign: SavedCampaign?,

    /**
     * ISO-8601 start date of the daily challenge (T19), or `null` in
     * Free and campaign modes. The date is preserved across midnight:
     * a playing session is resumed with the date it started with.
     */
    val challengeDate: String? = null,

    /**
     * Mirror indicator of the daily board (T19): `true` in Daily mode.
     * The geometry is never serialized — the engine mirrors the board
     * and the piece geometries from the mode — so this documents the
     * save instead of driving it.
     */
    val mirrored: Boolean = false,
) {

    companion object {
        /** Captures an engine state; the board becomes the `.`/`X` rows. */
        fun fromEngine(state: GameState): SavedSession {
            val rows = (0 until Board.SIZE).map { row ->
                buildString(Board.SIZE) {
                    for (column in 0 until Board.SIZE) {
                        append(if (Cell(row, column) in state.board.occupied) 'X' else '.')
                    }
                }
            }
            return SavedSession(
                mode = state.mode,
                phase = state.phase,
                endReason = state.endReason,
                board = rows,
                seed = state.deal.seed,
                dealState = state.deal.state,
                tray = state.deal.tray.pieces.map { piece -> piece?.id },
                turn = state.turn,
                points = state.points,
                streak = state.streak,
                campaign = state.campaign?.let(SavedCampaign::fromProgress),
                challengeDate = state.challengeDate?.toString(),
                mirrored = state.mode == GameMode.DAILY,
            )
        }
    }

    /**
     * Reconstructs the engine state. Only call after [SaveValidator]:
     * every value that the engine constructors validate (piece IDs, cell
     * bounds, tray size) has already been range-checked, so this cannot
     * throw on a validated document.
     */
    fun toEngine(): GameState {
        val occupied = HashSet<Cell>()
        board.forEachIndexed { row, text ->
            text.forEachIndexed { column, symbol ->
                if (symbol == 'X') occupied += Cell(row, column)
            }
        }
        return GameState(
            mode = mode,
            phase = phase,
            board = Board.of(occupied),
            deal = DealState(
                seed = seed,
                state = dealState,
                tray = Tray(tray.map { id -> id?.let { PieceId.of(it) } }),
            ),
            turn = turn,
            points = points,
            streak = streak,
            campaign = campaign?.toProgress(),
            endReason = endReason,
            // The start date travels with the session (T19); the
            // validator guarantees it is ISO-8601. The mirrored geometry
            // is not stored: the engine mirrors from [GameMode.DAILY].
            challengeDate = challengeDate?.let { LocalDate.parse(it) },
        )
    }
}

/** Serializable mirror of [CampaignProgress] (campaign mode only). */
data class SavedCampaign(
    val levelId: String,
    val contentVersion: Int,

    /** Finite batches; each batch is a triple of piece IDs. */
    val trays: List<List<Int>>,

    val goalLines: Int,
    val goalGems: Int,
    val batchIndex: Int,
    val lines: Int,
    val gems: Int,

    /** Gem cells still on the board as `row,column` pairs. */
    val remainingGems: List<Cell>,
) {

    companion object {
        fun fromProgress(progress: CampaignProgress): SavedCampaign = SavedCampaign(
            levelId = progress.levelId,
            contentVersion = progress.contentVersion,
            trays = progress.trays.map { batch -> batch.map { piece -> piece.id } },
            goalLines = progress.goalLines,
            goalGems = progress.goalGems,
            batchIndex = progress.batchIndex,
            lines = progress.lines,
            gems = progress.gems,
            remainingGems = progress.remainingGems.toList(),
        )
    }

    /** Rebuilds the campaign progress; ranges already validated. */
    fun toProgress(): CampaignProgress = CampaignProgress(
        levelId = levelId,
        contentVersion = contentVersion,
        trays = trays.map { batch -> batch.map { PieceId.of(it) } },
        goalLines = goalLines,
        goalGems = goalGems,
        batchIndex = batchIndex,
        lines = lines,
        gems = gems,
        remainingGems = remainingGems.toSet(),
    )
}

/** Serializable mirror of [LevelProgress] (T15, point 3). */
data class SavedLevelProgress(
    val levelId: String,
    val completed: Boolean,
    val bestScore: Long,
)