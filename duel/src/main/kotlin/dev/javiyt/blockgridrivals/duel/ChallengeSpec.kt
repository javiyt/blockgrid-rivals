package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.TRAY_SIZE
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import java.security.MessageDigest

/**
 * Shared challenge of a local duel (docs/tasks/T29.md, docs/DUELS.md
 * «Technical design»): the immutable effective content — protocol
 * version, rules version, catalog version, level with board, gems,
 * geometries, batch order and goals — from which both phones derive a
 * byte-identical canonical text and the same SHA-256 fingerprint, and
 * from which each phone initializes its own session.
 *
 * The fingerprint is a consistency check between the two devices
 * (docs/DUELS.md: reject differences before playing); it is explicitly
 * **not** authentication and promises no protection against modified
 * applications. The round identifier and any room/host metadata are
 * excluded from the canonical bytes by design: swapping who creates the
 * room never alters the challenge nor the winner.
 *
 * Pure and deterministic: no I/O, no clock, no global state. The
 * content reaches the spec as values (the [Campaign] document of T12
 * and the [CampaignLevel]); SHA-256 comes from the JDK standard library
 * (docs/DUELS.md: «Compute with the standard library»).
 */

/** Version of the duel protocol this spec speaks (docs/DUELS.md «Protocol v1»). */
const val DUEL_PROTOCOL_VERSION: Int = 1

/** Version of the scoring formula carried by the spec (docs/RULES.md, T07). */
const val DUEL_SCORING_VERSION: Int = 1

/**
 * Immutable challenge definition. Two specs with the same content
 * fields produce the same [canonicalBytes] and [fingerprint] and equal
 * [initialState]s, independently of [roundId].
 *
 * @param roundId random per round (docs/DUELS.md: «Random session and
 *   round identifiers»); it identifies the round in transport but never
 *   enters the canonical bytes.
 * @param catalogVersion version of the campaign document (T12).
 * @param shapes geometry strings in the contractual order of the
 *   catalog (the same list as `Campaign.shapes`).
 * @param level effective T12 level: board with gems, finite batches in
 *   file order and cumulative goals.
 * @param protocolVersion [DUEL_PROTOCOL_VERSION] by default.
 * @param scoringVersion [DUEL_SCORING_VERSION] by default.
 */
data class ChallengeSpec(
    val roundId: String,
    val catalogVersion: Int,
    val shapes: List<String>,
    val level: CampaignLevel,
    val protocolVersion: Int = DUEL_PROTOCOL_VERSION,
    val scoringVersion: Int = DUEL_SCORING_VERSION,
) {

    init {
        require(roundId.isNotBlank()) { "roundId must not be blank" }
        require(LEVEL_ID_REGEX.matches(level.id)) {
            "level id '${level.id}' must match [A-Za-z0-9_-]+ to keep the " +
                "canonical grammar unambiguous"
        }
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
        level.trays.forEachIndexed { batch, tray ->
            require(tray.size == TRAY_SIZE) {
                "batch $batch of level ${level.id} has ${tray.size} pieces, expected $TRAY_SIZE"
            }
            tray.forEachIndexed { slot, piece ->
                require(piece.id in shapes.indices) {
                    "piece index ${piece.id} of batch $batch slot $slot of level ${level.id} " +
                        "outside the shapes list (${shapes.size} entries)"
                }
            }
        }
        shapes.forEachIndexed { index, shape ->
            require(shape.isNotEmpty()) { "shape $index is empty" }
            require(shape.none { it == '\n' || it == ':' || it == ',' }) {
                "shape $index contains a canonical separator character"
            }
        }
    }

    /**
     * Canonical UTF-8 text of the challenge (docs/DUELS.md «Canonical
     * challenge bytes»): LF-separated lines with exactly one trailing
     * LF, decimal ASCII integers and no spaces, comments or locale.
     * The round identifier, the host/creator role and the dates are
     * excluded by design.
     */
    val canonicalText: String
        get() = buildString {
            append("bgrd-challenge:1\n")
            append("protocol:").append(protocolVersion).append('\n')
            append("scoring:").append(scoringVersion).append('\n')
            append("catalog:").append(catalogVersion).append('\n')
            append("level:").append(level.id).append('\n')
            append("shapes:").append(shapes.joinToString(",")).append('\n')
            level.board.forEach { row ->
                append("board:").append(row).append('\n')
            }
            level.trays.forEachIndexed { index, tray ->
                append("batch:").append(index).append(':')
                    .append(tray.joinToString(",") { it.id.toString() }).append('\n')
            }
            append("goals:").append(level.goalLines).append(',').append(level.goalGems).append('\n')
        }

    /** UTF-8 bytes of [canonicalText]; the input of the fingerprint. */
    val canonicalBytes: ByteArray
        get() = canonicalText.toByteArray(Charsets.UTF_8)

    /** SHA-256 of [canonicalBytes] as 64 lowercase hex characters. */
    val fingerprint: String
        get() = MessageDigest.getInstance("SHA-256").digest(canonicalBytes).joinToString("") {
            "%02x".format(it)
        }

    /**
     * Creates the session of this challenge by delegating to the engine
     * (docs/tasks/T13.md): two independent calls build fresh states
     * compared by content, without shared mutable memory (the issue's
     * acceptance criterion). The engine re-validates the level and the
     * deterministic session identity comes from the content.
     */
    fun initialState(): GameState = newCampaignGame(level, catalogVersion)

    companion object {

        /** Level identifiers are restricted to keep the grammar injection-free. */
        private val LEVEL_ID_REGEX = Regex("[A-Za-z0-9_-]+")

        /**
         * Builds the challenge of [level] from the [campaign] document:
         * the catalog version and the geometries come from the document
         * and the level travels exactly as written (T12 never changes
         * the content).
         */
        fun of(campaign: Campaign, level: CampaignLevel, roundId: String): ChallengeSpec =
            ChallengeSpec(
                roundId = roundId,
                catalogVersion = campaign.version,
                shapes = campaign.shapes,
                level = level,
            )
    }
}