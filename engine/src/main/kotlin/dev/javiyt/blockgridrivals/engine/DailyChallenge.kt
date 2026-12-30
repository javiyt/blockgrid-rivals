package dev.javiyt.blockgridrivals.engine

import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import java.time.LocalDate

/**
 * The local daily challenge (docs/RULES.md «Included campaign» /
 * «Local daily challenge»; docs/tasks/T19.md): the level of the day
 * picked from the calendar, the mirrored variant of the board and of
 * the geometry of each piece within its box, finite batches and goals
 * like the Adventure mode. No server and no network clock: the date
 * enters as a value ([newDailyGame]) and the engine never reads a
 * clock or performs I/O (docs/ARCHITECTURE.md).
 *
 * Mirroring is an involution on the board and on the catalog shapes,
 * and it commutes with placement: placing a shape at an anchor on the
 * original board is equivalent to placing its mirrored shape at the
 * mirrored anchor on the mirrored board ([mirroredAnchor]). The
 * mirrored geometries may not exist in the catalog — the catalog
 * keeps its twelve canonical shapes and the daily derives its own
 * ([DailyChallengeTest], docs/RULES.md).
 */

/**
 * Length of the daily cycle, in days: the 24 levels of the included
 * campaign (docs/RULES.md «Included campaign»: L01–L24).
 */
const val DAILY_CYCLE_DAYS: Int = 24

/**
 * Zero-based index of the campaign level that the calendar day
 * [epochDay] plays (docs/RULES.md «Local daily challenge»): the day
 * maps to the cycle with `floorMod(epochDay, 24)`, so the cycle is
 * stable across year and leap-year boundaries and negative epoch days
 * (the pre-1970 reference) map into the cycle as well. Pure function:
 * the caller owns the clock, the engine does not (docs/ARCHITECTURE.md).
 */
fun dailyLevelIndex(epochDay: Long): Int =
    Math.floorMod(epochDay, DAILY_CYCLE_DAYS.toLong()).toInt()

/**
 * Mirrors [shape] horizontally within its box (docs/RULES.md: «Mirror
 * the board and the geometry of each piece within its box, even if the
 * new orientation does not exist in the catalog»): the offsets map
 * `(row, column) -> (row, width - 1 - column)`. A normalized shape
 * spans its full box width, so the result is normalized too and the
 * [Shape] contract holds. The mirrored shape keeps the identity and
 * the code of the original — it is a derived geometry, not a catalog
 * entry. Mirroring twice returns the original shape (involution).
 */
fun Shape.mirrored(): Shape = Shape(
    id = id,
    name = name,
    code = code,
    offsets = offsets.map { Offset(it.row, width - 1 - it.column) },
)

/**
 * Mirrors [board] horizontally: the cell `(row, column)` becomes
 * `(row, 7 - column)` (docs/RULES.md «Local daily challenge»). The
 * result is an immutable [Board] with the mirrored occupancy; the
 * original is untouched. Mirroring twice returns the original board.
 */
fun Board.mirrored(): Board = Board(
    occupied = occupied.mapTo(LinkedHashSet()) { cell ->
        Cell(cell.row, Board.SIZE - 1 - cell.column)
    },
)

/**
 * Mirrored anchor of [anchor] for a piece whose box is [width] columns
 * wide (docs/RULES.md: «Mirrored anchor (r, 8−c−width)»): the shape
 * that covered the columns `c..c+width-1` now covers
 * `8-c-width..7-c`, so its top-left corner moves to column
 * `8-c-width`. The row is untouched. Pure and involutive: mirroring
 * the anchor of a mirrored placement returns the original anchor.
 */
fun mirroredAnchor(anchor: Anchor, width: Int): Anchor =
    Anchor(anchor.row, Board.SIZE - anchor.column - width)

/**
 * Deterministic session identity of a daily session (T19): FNV-1a over
 * the 64-bit range of the UTF-8 bytes of `"$contentVersion:$levelId:$epochDay"`,
 * folded to a non-negative [Long] — the campaign identity with the
 * calendar day appended ([campaignSessionId]).
 *
 * [PlayAction.sessionId] is compared against [DealState.seed], so the
 * daily identity differs from the campaign identity of the same level:
 * a stale or foreign action is rejected with [PlayRejection.SESSION_MISMATCH].
 * Pure and deterministic: the same content and the same day always
 * produce the same identity; no global state, no clock.
 */
fun dailySessionId(contentVersion: Int, levelId: String, epochDay: Long): Long {
    var hash = FNV64_OFFSET_BASIS
    for (byte in "$contentVersion:$levelId:$epochDay".toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toLong() and 0xffL)
        hash *= FNV64_PRIME
    }
    return hash and Long.MAX_VALUE
}

/**
 * Creates the daily session of [date] from the campaign document
 * (docs/RULES.md «Local daily challenge»; docs/tasks/T19.md): the
 * level picked by [dailyLevelIndex] on the calendar day of [date],
 * with its rows mirrored horizontally, the mirrored geometry of every
 * piece played by [play], the finite batches and the goals of the
 * level, and the deterministic identity [dailySessionId].
 *
 * [challengeDate] is [date]: the start date is respected even if the
 * day changes mid-game and travels with the saved session (T19).
 * Deterministic: the same document, content version and day always
 * produce the same session, so recreating it is the documented
 * restart mechanism (docs/RULES.md step 5). Requires a campaign with
 * at least `dailyLevelIndex(epochDay) + 1` levels; the included
 * campaign has the 24 levels of the cycle.
 */
fun newDailyGame(campaign: Campaign, contentVersion: Int, date: LocalDate): GameState {
    val epochDay = date.toEpochDay()
    val index = dailyLevelIndex(epochDay)
    val level = campaign.levels.getOrNull(index)
        ?: throw IllegalArgumentException(
            "the campaign has ${campaign.levels.size} levels; the daily index " +
                "$index of day $epochDay needs at least ${index + 1}",
        )
    // The daily board mirrors the rows of the level: cell (r, c)
    // becomes (r, 7 - c). The mirrored rows keep the length and the
    // symbol set, so the level validation covers them (T13 contract).
    val mirroredRows = level.board.map(String::reversed)
    return newFiniteBatchGame(
        mode = GameMode.DAILY,
        level = level,
        contentVersion = contentVersion,
        boardRows = mirroredRows,
        seed = dailySessionId(contentVersion, level.id, epochDay),
        challengeDate = date,
    )
}