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
 *
 * Schema v2 (docs/tasks/T18.md) replaces the single `session` with one
 * slot per game mode ([SLOT_PREFIX_FREE], [SLOT_PREFIX_CAMPAIGN]) so a
 * Free and a Campaign session coexist without destroying each other, and
 * adds [KEY_REVISION], the monotonic write counter the serialized save
 * writer uses to drop stale documents. A v1 document migrates on read:
 * its single session becomes the slot matching its mode and the revision
 * starts at zero.
 *
 * Schema v3 (docs/tasks/T19.md) adds the daily challenge slot
 * ([SLOT_PREFIX_DAILY]): the saved Daily session carries, on top of the
 * campaign keys it shares, [KEY_CHALLENGE_DATE] (the ISO-8601 start
 * date the session respects even across midnight) and [KEY_MIRRORED]
 * (the mirror indicator of the daily board; the geometry is never
 * serialized — the engine derives it from the mode). A v2 document
 * migrates on read: its two slots are preserved and the daily slot
 * starts empty (`dailySession = null`); the revision is preserved. A v1
 * document migrates through the v2 chain. The geometry of the daily
 * board is never stored: mirroring is a pure function of the session
 * mode ([dev.javiyt.blockgridrivals.engine.mirrored]), so a save can
 * never drift from the geometry it was played with.
 *
 * Schema v4 (docs/tasks/T20.md) adds [KEY_STAMPS], the daily stamp
 * calendar: one entry per calendar date won (the epoch day of the
 * event date, sorted ascending and deduplicated), the persistence of
 * «one stamp per date, with no penalty for missing a day»
 * (docs/RULES.md). A v3 document migrates on read: its stamps start
 * empty and the revision is preserved; a v3 document carrying a
 * `stamps` key is malformed, not migratable. A v1 document migrates
 * through the v2 and v3 chain. The stamp is the date of the victory
 * event ([dev.javiyt.blockgridrivals.engine.GameState.challengeDate]),
 * never a clock reading, so a clock rewind cannot duplicate or move a
 * stamp. [MAX_STAMPS] bounds the calendar as a DoS guard and as the
 * retention policy: the store keeps the most recent stamps.
 *
 * The feedback preferences of T24 (docs/tasks/T24.md) ride the v4
 * shape without a version bump: `effects`, `vibration` and
 * `reduced_motion` join the reserved `sound` toggle in
 * [PREFERENCE_KEYS] as optional keys of the `pref.` namespace. The
 * parser never version-gates preferences and a v1 document may already
 * carry `pref.sound` (fixture `saves/v1_free_midgame.txt`), so an
 * absent key keeps the default of
 * [dev.javiyt.blockgridrivals.app.FeedbackSettings] and every v1–v4
 * document stays valid. An older build reads a document with the new
 * keys as damaged and replaces it — the accepted downgrade cost of not
 * bumping the version (recorded in the T24 plan).
 */
object SaveSchema {

    /** Version of the save format understood by this reader and writer. */
    const val SUPPORTED_SCHEMA_VERSION: Int = 4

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

    /**
     * Largest accepted number of daily stamps (docs/tasks/T20.md):
     * one year of stamps is the retention policy — the stamp store
     * keeps the most recent [MAX_STAMPS] dates and a document above
     * the limit is damaged data, never guessed at.
     */
    const val MAX_STAMPS: Int = 366

    /** Marker for an empty list value in the text format. */
    const val EMPTY: String = "-"

    /** Prefix of the lines that carry a known user preference. */
    const val PREFIX_PREFERENCE: String = "pref."

    /**
     * Name of the sound preference: the audio toggle, reserved since
     * T17 and consumed by T24 (docs/tasks/T24.md).
     */
    const val PREF_SOUND: String = "sound"

    /**
     * Name of the effects preference: the visual feedback toggle
     * (docs/tasks/T24.md): flash and points indicator of the board.
     */
    const val PREF_EFFECTS: String = "effects"

    /**
     * Name of the vibration preference: the haptic feedback toggle
     * (docs/tasks/T24.md): the system response on accepted placements.
     */
    const val PREF_VIBRATION: String = "vibration"

    /**
     * Name of the reduced motion preference: the instant visual
     * alternative toggle (docs/tasks/T24.md): no animation, the points
     * information is preserved.
     */
    const val PREF_REDUCED_MOTION: String = "reduced_motion"

    // -- Slots and revisions (schema v2, T18) ------------------------------

    /** Prefix of the keys carrying the saved Free session slot. */
    const val SLOT_PREFIX_FREE: String = "free."

    /** Prefix of the keys carrying the saved Campaign session slot. */
    const val SLOT_PREFIX_CAMPAIGN: String = "campaign."

    /** Prefix of the keys carrying the saved Daily session slot (T19). */
    const val SLOT_PREFIX_DAILY: String = "daily."

    /**
     * Monotonic write counter (docs/tasks/T18.md): every persisted
     * document carries the revision it was written with, and a writer
     * drops any document whose revision is not newer than the last one
     * written, so an out-of-order or retried write can never regress the
     * file. Negative values are invalid.
     */
    const val KEY_REVISION: String = "revision"

    /**
     * Preferences this format knows how to carry; anything else is
     * damaged. T24 (docs/tasks/T24.md) extends the whitelist with the
     * three feedback switches on top of the reserved [PREF_SOUND]; all
     * four keys are optional booleans, so a document without them
     * keeps the defaults of
     * [dev.javiyt.blockgridrivals.app.FeedbackSettings].
     */
    val PREFERENCE_KEYS: Set<String> = setOf(
        PREF_SOUND,
        PREF_EFFECTS,
        PREF_VIBRATION,
        PREF_REDUCED_MOTION,
    )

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

    /**
     * Daily stamp calendar (docs/tasks/T20.md, schema v4): comma
     * separated epoch days of the won daily challenges, sorted
     * ascending and deduplicated, or `-` when empty. One stamp per
     * calendar date (docs/RULES.md: «One stamp per date, with no
     * penalty for missing a day»). The value is the date of the
     * victory event, never a clock reading.
     */
    const val KEY_STAMPS: String = "stamps"

    // -- Daily slot keys (schema v3, T19) ---------------------------------

    /**
     * ISO-8601 calendar date of the daily challenge the session belongs
     * to (docs/RULES.md «Local daily challenge»; T19). The start date is
     * preserved even if the day changes mid-game; a Daily slot without
     * it is damaged.
     */
    const val KEY_CHALLENGE_DATE: String = "challenge_date"

    /**
     * Mirror indicator of the daily board (`1` mirrored, `0` not).
     * The geometry itself is never serialized: the engine mirrors the
     * board and the piece geometries from the session mode
     * ([dev.javiyt.blockgridrivals.engine.mirrored]), so the indicator
     * documents the save without being a source of truth.
     */
    const val KEY_MIRRORED: String = "mirrored"

    /** Keys every session slot carries (T17 session keys). */
    val SESSION_KEYS: Set<String> = setOf(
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
    )

    /** Keys that only appear in a CAMPAIGN session slot. */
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

    /** Keys shared by the whole document, outside any slot. */
    val SHARED_KEYS: Set<String> = setOf(
        KEY_SCHEMA_VERSION,
        KEY_RULES_VERSION,
        KEY_REVISION,
        KEY_UNLOCKS,
        KEY_RECORD,
        KEY_STAMPS,
    )

    /** Slot keys of a v2 document: session keys plus campaign keys. */
    val SLOT_KEYS: Set<String> = SESSION_KEYS + CAMPAIGN_KEYS

    /**
     * Keys only the Daily slot carries on top of the slot keys
     * (schema v3, T19): the challenge date and the mirror indicator.
     */
    val DAILY_ONLY_KEYS: Set<String> = setOf(KEY_CHALLENGE_DATE, KEY_MIRRORED)

    /** Slot keys of the Daily slot: the slot keys plus the daily keys. */
    val DAILY_SLOT_KEYS: Set<String> = SLOT_KEYS + DAILY_ONLY_KEYS

    /** Flat v1 session keys (schema v1 carried one unsuffixed session). */
    val LEGACY_SESSION_KEYS: Set<String> = SLOT_KEYS

    /**
     * Every non-preference payload key of the current (v4) format; used
     * by the strict parser. The flat session keys of v1 are deliberately
     * absent: they are only recognized while migrating a v1 document.
     */
    val PAYLOAD_KEYS: Set<String> = SHARED_KEYS +
        SLOT_KEYS.map { SLOT_PREFIX_FREE + it } +
        SLOT_KEYS.map { SLOT_PREFIX_CAMPAIGN + it } +
        DAILY_SLOT_KEYS.map { SLOT_PREFIX_DAILY + it }

    /**
     * Every key any known format version may carry: the v4 payload keys
     * plus the flat v1 session keys. Used by the scanner to reject
     * unknown keys before either parser runs.
     */
    val KNOWN_KEYS: Set<String> = PAYLOAD_KEYS + LEGACY_SESSION_KEYS

    init {
        // The campaign keys are a subset of the slot keys; keep the
        // invariant explicit so a typo cannot slip through silently.
        require(SLOT_KEYS.containsAll(CAMPAIGN_KEYS))
        // The daily keys are a strict extension of the slot keys: a
        // Daily slot carries everything a Campaign slot carries plus
        // the date and the mirror indicator (T19).
        require(DAILY_SLOT_KEYS.containsAll(SLOT_KEYS))
        require(DAILY_ONLY_KEYS.intersect(SLOT_KEYS).isEmpty()) {
            "daily keys must not collide with the shared slot keys"
        }
        require(PAYLOAD_KEYS.intersect(LEGACY_SESSION_KEYS).isEmpty()) {
            "v3 payload keys must not collide with flat v1 session keys"
        }
        // The stamp calendar is a shared key of the v4 shape (T20) and
        // the retention policy bounds it: keep both invariants explicit.
        require(KEY_STAMPS in SHARED_KEYS)
        require(MAX_STAMPS > 0)
    }

    /** Key of [key] inside the Free slot. */
    fun freeKey(key: String): String = SLOT_PREFIX_FREE + key

    /** Key of [key] inside the Campaign slot. */
    fun campaignKey(key: String): String = SLOT_PREFIX_CAMPAIGN + key

    /** Key of [key] inside the Daily slot (T19). */
    fun dailyKey(key: String): String = SLOT_PREFIX_DAILY + key

    /**
     * Strips a slot prefix from [key]; returns `null` when [key] belongs
     * to no slot (a shared or preference key).
     */
    fun slotKeyOf(key: String): String? = when {
        key.startsWith(SLOT_PREFIX_FREE) -> key.removePrefix(SLOT_PREFIX_FREE)
        key.startsWith(SLOT_PREFIX_CAMPAIGN) -> key.removePrefix(SLOT_PREFIX_CAMPAIGN)
        key.startsWith(SLOT_PREFIX_DAILY) -> key.removePrefix(SLOT_PREFIX_DAILY)
        else -> null
    }
}