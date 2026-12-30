package dev.javiyt.blockgridrivals.app.save

/**
 * Identity and limits of the save format (docs/tasks/T17.md).
 *
 * The schema version is stored inside the document next to the rules
 * version, as docs/ARCHITECTURE.md requires («Persist the schema version
 * separately»): a future reader can tell an old document apart from a
 * corrupted one without opening the payload. The rules version is the
 * campaign content version the save was produced against; a mismatch is
 * damaged data, not a migration case, because the batches and goals of a
 * level may change between content versions.
 *
 * Limits are DoS guards for untrusted files (docs/ARCHITECTURE.md: the
 * reader validates before constructing engine objects): a malicious or
 * accidentally huge file must fail fast instead of exhausting memory.
 *
 * Future migration policy (T17 sheet: «describe the future migration»):
 * a format change bumps [SUPPORTED_SCHEMA_VERSION]. A reader of version N
 * accepts documents of version N and migrates documents of version N-1
 * through a dedicated `migrate` function applied on read; the migrated
 * document is persisted on the next save. Documents of older versions are
 * only accepted once a migration chain covers them, and are otherwise
 * treated as damaged — never guessed at. A newer document is never
 * downgraded: it loads as [LoadResult.FutureVersion] and blocks
 * overwrites. A [RULES_VERSION] mismatch is never migrated (content
 * changes can invalidate batches and goals) and stays damaged.
 */
object SaveSchema {

    /** Version of the save format understood by this reader and writer. */
    const val SUPPORTED_SCHEMA_VERSION: Int = 1

    /**
     * Version of the game rules this writer emits; currently the single
     * rules revision of docs/RULES.md (v1). A save whose rules version
     * differs is incompatible and classified as damaged (T17 sheet).
     */
    const val RULES_VERSION: Int = 1

    /** Largest accepted document, in characters (1 MiB of ASCII text). */
    const val MAX_DOCUMENT_CHARS: Int = 1024 * 1024

    /** Largest accepted number of `key=value` lines. */
    const val MAX_LINES: Int = 512

    /** Largest accepted value for a single key, in characters. */
    const val MAX_VALUE_CHARS: Int = 4096

    /** Marker for an empty list value in the text format. */
    const val EMPTY: String = "-"

    /** Prefix of the lines that carry a known user preference. */
    const val PREFIX_PREFERENCE: String = "pref."

    /** Name of the single known preference: the sound toggle (T17). */
    const val PREF_SOUND: String = "sound"

    /** Preferences this format knows how to carry; anything else is damaged. */
    val PREFERENCE_KEYS: Set<String> = setOf(PREF_SOUND)

    // -- Payload keys ------------------------------------------------------

    const val KEY_SCHEMA_VERSION: String = "schema_version"
    const val KEY_RULES_VERSION: String = "rules_version"
    const val KEY_MODE: String = "mode"
    const val KEY_PHASE: String = "phase"
    const val KEY_END_REASON: String = "end_reason"
    const val KEY_TURN: String = "turn"
    const val KEY_POINTS: String = "points"
    const val KEY_STREAK: String = "streak"
    const val KEY_BOARD: String = "board"
    const val KEY_SEED: String = "seed"
    const val KEY_DEAL_STATE: String = "deal_state"
    const val KEY_TRAY: String = "tray"
    const val KEY_LEVEL_ID: String = "level_id"
    const val KEY_CONTENT_VERSION: String = "content_version"
    const val KEY_TRAYS: String = "trays"
    const val KEY_GOAL_LINES: String = "goal_lines"
    const val KEY_GOAL_GEMS: String = "goal_gems"
    const val KEY_BATCH_INDEX: String = "batch_index"
    const val KEY_LINES: String = "lines"
    const val KEY_GEMS: String = "gems"
    const val KEY_REMAINING_GEMS: String = "remaining_gems"
    const val KEY_UNLOCKS: String = "unlocks"
    const val KEY_RECORD: String = "record"

    /** Every non-preference payload key; used by the strict parser. */
    val PAYLOAD_KEYS: Set<String> = setOf(
        KEY_SCHEMA_VERSION,
        KEY_RULES_VERSION,
        KEY_MODE,
        KEY_PHASE,
        KEY_END_REASON,
        KEY_TURN,
        KEY_POINTS,
        KEY_STREAK,
        KEY_BOARD,
        KEY_SEED,
        KEY_DEAL_STATE,
        KEY_TRAY,
        KEY_LEVEL_ID,
        KEY_CONTENT_VERSION,
        KEY_TRAYS,
        KEY_GOAL_LINES,
        KEY_GOAL_GEMS,
        KEY_BATCH_INDEX,
        KEY_LINES,
        KEY_GEMS,
        KEY_REMAINING_GEMS,
        KEY_UNLOCKS,
        KEY_RECORD,
    )

    /** Keys that only appear in a CAMPAIGN document. */
    val CAMPAIGN_KEYS: Set<String> = setOf(
        KEY_LEVEL_ID,
        KEY_CONTENT_VERSION,
        KEY_TRAYS,
        KEY_GOAL_LINES,
        KEY_GOAL_GEMS,
        KEY_BATCH_INDEX,
        KEY_LINES,
        KEY_GEMS,
        KEY_REMAINING_GEMS,
    )

    init {
        // The campaign keys are a subset of the payload keys; keep the
        // invariant explicit so a typo cannot slip through silently.
        require(PAYLOAD_KEYS.containsAll(CAMPAIGN_KEYS))
    }
}