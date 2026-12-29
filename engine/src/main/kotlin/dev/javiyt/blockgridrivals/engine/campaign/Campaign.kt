package dev.javiyt.blockgridrivals.engine.campaign

import dev.javiyt.blockgridrivals.engine.PieceId

/**
 * Immutable data of one Adventure level, read from content/campaign.json
 * (docs/tasks/T12.md). The loader never changes the content: rows, trays
 * and thresholds are preserved exactly as written (the sheet's out of
 * scope clause).
 *
 * A level whose [goalLines] and [goalGems] are both zero is rejected by
 * [parseCampaign]: docs/RULES.md («Included campaign») says «Zero means
 * the goal is satisfied from the start», so a level without any goal
 * carries no objective. A single zero threshold is legal (for example
 * L01 has `goalGems: 0`).
 */
data class CampaignLevel(
    /** Stable level identifier (L01–L24 in the included campaign). */
    val id: String,

    /** Chapter of the level; the included campaign uses 1–3. */
    val chapter: Int,

    /** Eight rows of eight characters (`.` free, `X` block, `*` gem), as written. */
    val board: List<String>,

    /** Finite list of batches; each batch is a triple of shape indices (trays[b][s]). */
    val trays: List<List<PieceId>>,

    /** Cumulative line goal; zero means satisfied from the start. */
    val goalLines: Int,

    /** Cumulative gem goal; zero means satisfied from the start. */
    val goalGems: Int,
)

/**
 * Immutable campaign document: the content version, the shape codes (the
 * same strings as [dev.javiyt.blockgridrivals.engine.ShapeCatalog]) and
 * the levels in file order.
 */
data class Campaign(
    val version: Int,
    val shapes: List<String>,
    val levels: List<CampaignLevel>,
)

/**
 * Validation error of [parseCampaign].
 *
 * [levelId] identifies the level when the error belongs to one; it is
 * `null` for document-wide errors (`version`, `shapes`, `json`, `levels`).
 *
 * [field] follows the documented syntax:
 * - `json`: malformed JSON (syntax error, no level).
 * - `version`, `shapes`, `shapes[i]`, `levels`, `levels[i]`: document errors.
 * - per level: `id`, `chapter`, `board`, `board[r]` (row length or symbol,
 *   and an initially complete row), `trays` (missing or empty),
 *   `trays[b]` (batch not a triple), `trays[b][s]` (piece index out of the
 *   catalog range or of the shapes list), `goalLines`, `goalGems`,
 *   `goals` (both thresholds zero at the same time).
 * - an initially complete column uses field `board`, with the column index
 *   in [detail].
 *
 * [detail] describes the problem for the user and the test.
 */
data class CampaignError(val levelId: String?, val field: String, val detail: String)

/**
 * Sealed result of loading the campaign. Invalid content returns
 * [Failure] with the list of errors and never throws
 * (docs/tasks/T12.md, point 3: «An error must leave Free available» —
 * Free mode does not consult the catalog, so a broken campaign cannot
 * block the rest of the game).
 */
sealed class CampaignLoadResult {

    /** The content was read and validated; the data is unchanged. */
    data class Success(val campaign: Campaign) : CampaignLoadResult()

    /** The content is invalid; [errors] carry the level ID and the field of each problem. */
    data class Failure(val errors: List<CampaignError>) : CampaignLoadResult()
}