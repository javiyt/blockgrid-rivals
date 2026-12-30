package dev.javiyt.blockgridrivals.engine

import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import java.time.LocalDate

/**
 * Adventure session started from a level definition (docs/tasks/T13.md,
 * point 1): reuses the Free machinery (placement, [resolve], scoring and
 * the 64-anchor fit query) with finite batches, cumulative goals and an
 * exact end reason (docs/RULES.md step 4).
 *
 * Gems are marked occupancy (point 1): a `*` cell of the level is both an
 * occupied cell of the [Board] — so [inspect], [resolve] and the preview
 * treat it like any block — and a cell of [CampaignProgress.remainingGems],
 * the marker set of the state. [Board], [Resolve] and [Placement] stay
 * untouched and Free mode is unaffected.
 *
 * The batches are finite and travel with the progress: the engine is pure
 * (no content I/O, docs/ARCHITECTURE.md) and `play(state, action)` is the
 * fixed contract, so the state must carry the batches it consumes. The
 * content identity (`levelId` + `contentVersion`) is stored for
 * persistence (T17); the Free generator of [Deal.kt] is never touched —
 * campaign batches come from the level, not from an LCG.
 */

/**
 * Progress of an Adventure session (docs/ARCHITECTURE.md: «In campaign
 * and challenge also store content ID and version, batch index, gems,
 * lines»). Immutable and compared by content, like the rest of the
 * engine models.
 *
 * [trays] are the finite batches of the level exactly as written:
 * `trays[b][s]` is the piece of slot `s` in batch `b`. [batchIndex] is
 * the index of the batch loaded first and advances only when the tray
 * empties; once it reaches `trays.size` no batch is left.
 */
data class CampaignProgress(
    /** Stable level identifier (L01–L24 in the included campaign). */
    val levelId: String,

    /** Version of the campaign document the level was read from. */
    val contentVersion: Int,

    /** Finite batches of the level; each batch is a triple of piece IDs. */
    val trays: List<List<PieceId>>,

    /** Cumulative line goal; zero means satisfied from the start. */
    val goalLines: Int,

    /** Cumulative gem goal; zero means satisfied from the start. */
    val goalGems: Int,

    /** Index of the batch currently loaded; advanced when the tray empties. */
    val batchIndex: Int,

    /** Lines completed since the session started (cumulative). */
    val lines: Int,

    /** Gems collected since the session started (cumulative). */
    val gems: Int,

    /** Gem cells still on the board (marked occupancy, T13 point 1). */
    val remainingGems: Set<Cell>,
)

/**
 * Deterministic session identity of a campaign session (docs/tasks/T13.md):
 * FNV-1a over the 64-bit range of the UTF-8 bytes of
 * `"$contentVersion:$levelId"`, folded to a non-negative [Long].
 *
 * [PlayAction.sessionId] is compared against [DealState.seed], so a
 * campaign session derives its identity from the content instead of a
 * random seed (docs/ARCHITECTURE.md: «The campaign and the challenge use
 * fixed batches and do not need a seed»). Pure and deterministic: the
 * same content always produces the same identity; no global state.
 */
fun campaignSessionId(contentVersion: Int, levelId: String): Long {
    var hash = FNV64_OFFSET_BASIS
    for (byte in "$contentVersion:$levelId".toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toLong() and 0xffL)
        hash *= FNV64_PRIME
    }
    return hash and Long.MAX_VALUE
}

/** FNV-1a (64-bit) offset basis, `0xcbf29ce484222325` as a signed Long. */
internal const val FNV64_OFFSET_BASIS: Long = -3750763034362895579L

/** FNV-1a (64-bit) prime, `0x100000001b3` (fits in a signed Long). */
internal const val FNV64_PRIME: Long = 3094850098213450693L

/**
 * Creates an Adventure session from [level] of a document of
 * [contentVersion] (docs/tasks/T13.md, point 1; docs/RULES.md
 * «Included campaign»): the rows mark the occupancy (`X` block, `*` gem,
 * `.` free), the first batch of the level fills the tray and the
 * counters start at zero in [GamePhase.PLAYING]. Deterministic: the same
 * level and version always produce the same session, so recreating it is
 * the documented restart mechanism (docs/RULES.md step 5: «Restarting a
 * level restores its batches and board»).
 *
 * A [CampaignLevel] built by hand (skipping the loader) is validated
 * by the shared finite-batch builder ([newFiniteBatchGame]): eight rows
 * of eight characters, symbols `.`, `X` and `*` only, at least one
 * batch and every batch a triple. A gem is occupied by construction,
 * so the gems are a subset of the occupancy.
 */
fun newCampaignGame(level: CampaignLevel, contentVersion: Int): GameState =
    newFiniteBatchGame(
        mode = GameMode.CAMPAIGN,
        level = level,
        contentVersion = contentVersion,
        boardRows = level.board,
        seed = campaignSessionId(contentVersion, level.id),
        challengeDate = null,
    )

/**
 * Shared construction of the finite-batch sessions (Adventure and
 * daily challenge, docs/tasks/T13.md and T19): validates the level
 * structure (eight rows of eight characters, symbols `.`, `X` and `*`,
 * at least one batch, every batch a triple), derives the occupancy and
 * the gem cells from [boardRows] — the rows the session starts on,
 * which for the daily challenge are the mirrored rows of the level
 * ([DailyChallenge.kt]) — and builds the initial [GameState] with the
 * finite batches of the level, the deterministic [seed] and the
 * [challengeDate] of the daily session (`null` outside the daily).
 *
 * A gem is occupied by construction, so the gems are a subset of the
 * occupancy. Pure: no content I/O, no clock (docs/ARCHITECTURE.md).
 */
internal fun newFiniteBatchGame(
    mode: GameMode,
    level: CampaignLevel,
    contentVersion: Int,
    boardRows: List<String>,
    seed: Long,
    challengeDate: LocalDate?,
): GameState {
    require(level.board.size == Board.SIZE) {
        "level ${level.id} has ${level.board.size} rows, expected ${Board.SIZE}"
    }
    level.board.forEachIndexed { row, text ->
        require(text.length == Board.SIZE) {
            "row $row of level ${level.id} has length ${text.length}, expected ${Board.SIZE}"
        }
        text.forEachIndexed { column, symbol ->
            require(symbol == '.' || symbol == 'X' || symbol == '*') {
                "row $row column $column of level ${level.id} has invalid character " +
                    "'$symbol' (only . X and * allowed)"
            }
        }
    }
    require(level.trays.isNotEmpty()) { "level ${level.id} has no batches" }
    level.trays.forEachIndexed { index, batch ->
        require(batch.size == TRAY_SIZE) {
            "batch $index of level ${level.id} has ${batch.size} pieces, expected $TRAY_SIZE"
        }
    }
    require(boardRows.size == level.board.size) {
        "the session board has ${boardRows.size} rows, expected ${level.board.size}"
    }

    val occupied = HashSet<Cell>()
    val gems = HashSet<Cell>()
    boardRows.forEachIndexed { row, text ->
        text.forEachIndexed { column, symbol ->
            val cell = Cell(row, column)
            when (symbol) {
                'X' -> occupied += cell
                '*' -> {
                    occupied += cell
                    gems += cell
                }
                else -> Unit
            }
        }
    }

    return GameState(
        mode = mode,
        phase = GamePhase.PLAYING,
        board = Board.of(occupied),
        // The finite-batch sessions never draw from the generator
        // (fixed batches), so the generator state stays 0 and the seed
        // carries the deterministic session identity.
        deal = DealState(
            seed = seed,
            state = 0L,
            tray = Tray(level.trays.first()),
        ),
        turn = 0L,
        points = 0L,
        streak = 0,
        campaign = CampaignProgress(
            levelId = level.id,
            contentVersion = contentVersion,
            trays = level.trays,
            goalLines = level.goalLines,
            goalGems = level.goalGems,
            batchIndex = 0,
            lines = 0,
            gems = 0,
            remainingGems = gems,
        ),
        endReason = EndReason.NONE,
        challengeDate = challengeDate,
    )
}

/**
 * Spends the slot [slot] (0 = A, 1 = B, 2 = C) of [deal] against the
 * finite batches of [progress] (docs/RULES.md step 4: «If nothing was
 * won and the tray is empty, load the next one»). Only the indicated
 * slot stays empty; when the tray empties the next batch of the level is
 * loaded and [CampaignProgress.batchIndex] advances. When no batch is
 * left the tray stays empty and the batch index reaches `trays.size`,
 * which is the exhaustion signal of [play].
 *
 * Unlike [consume] this never touches the Free generator: the campaign
 * batches come from the level content (docs/tasks/T13.md, point 1:
 * «without touching the Free generator»). Pure function: an invalid slot
 * throws [IllegalArgumentException] without modifying the input.
 */
internal fun consumeCampaign(
    deal: DealState,
    progress: CampaignProgress,
    slot: Int,
): Pair<DealState, CampaignProgress> {
    require(slot in 0 until TRAY_SIZE) { "tray slot $slot outside 0..${TRAY_SIZE - 1}" }
    require(deal.tray.pieces[slot] != null) { "tray slot $slot is already empty" }

    val remaining = deal.tray.pieces.toMutableList().also { it[slot] = null }
    if (remaining.any { it != null }) {
        // A piece remains in the tray: the current batch continues.
        return deal.copy(tray = Tray(remaining)) to progress
    }
    val nextIndex = progress.batchIndex + 1
    val tray = if (nextIndex < progress.trays.size) {
        Tray(progress.trays[nextIndex])
    } else {
        Tray(List<PieceId?>(TRAY_SIZE) { null })
    }
    return deal.copy(tray = tray) to progress.copy(batchIndex = nextIndex)
}