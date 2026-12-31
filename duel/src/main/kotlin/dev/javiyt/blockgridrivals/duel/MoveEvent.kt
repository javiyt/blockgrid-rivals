package dev.javiyt.blockgridrivals.duel

/**
 * One move of one player towards the rival mirror (docs/tasks/T30.md
 * point 1, docs/DUELS.md «Protocol v1»): the MOVE frame of the duel
 * protocol in its in-memory T30 form. The event carries the five
 * contractual fields — player, round, sequence (from 1), slot (0–2)
 * and anchor (row/column 0–7) — and nothing else: no points, no
 * screenshots and no finger positions (docs/tasks/T30.md out of scope
 * clause; docs/DUELS.md «Do not send screenshots nor finger positions»
 * is honoured by the absence of gesture payloads).
 *
 * The event is a plain value: field-range validation is **not** done
 * here so that [DuelMirror.apply] can classify an out-of-range event as
 * [MoveClassification.ILLEGAL] without throwing (an impossible field
 * must be rejected without touching the state, never crash the room).
 *
 * The origin of an event is associated with the admitted channel
 * through [ChannelId]; the real channel binding (HELLO/ACCEPT, TLS,
 * revalidation) is T31, and T30 keeps the identity in memory only.
 */

/**
 * A move of the duel protocol: [player] plays [sequence] (from 1,
 * per-player) of [roundId], spending tray [slot] (0–2) with the piece
 * anchored at ([row], [column]) (0–7 each, top-left corner of the
 * shape's box).
 *
 * @property player the seat that produced the move.
 * @property roundId the round the move belongs to; events of another
 *   round never change a board (docs/DUELS.md: «Do not accept old
 *   messages»).
 * @property sequence per-player sequence starting at 1 (docs/DUELS.md
 *   «Protocol v1»: «sequence from 1»).
 * @property slot tray slot 0–2 (docs/tasks/T30.md point 1).
 * @property row anchor row 0–7.
 * @property column anchor column 0–7.
 */
data class MoveEvent(
    val player: DuelPlayer,
    val roundId: String,
    val sequence: Long,
    val slot: Int,
    val row: Int,
    val column: Int,
) {

    companion object {

        /** First per-player sequence number (docs/DUELS.md «Protocol v1»). */
        const val MIN_SEQUENCE: Long = 1L
    }
}

/**
 * Classification of an event applied to a [DuelMirror] (docs/tasks/T30.md
 * point 2: «Distinguish accepted, repeated, sequence slot, conflict and
 * illegal»). Exactly one category per event; the state of the board
 * changes only on [ACCEPTED].
 */
enum class MoveClassification {

    /**
     * Well-formed, in-order event that the deterministic engine
     * accepted: the board advanced and the applied prefix grew.
     */
    ACCEPTED,

    /**
     * An identical duplicate (same sequence and same action already
     * applied): acknowledged without reapplying, never scored twice
     * (docs/DUELS.md: «Identical duplicates receive an ACK without
     * reapplying»).
     */
    REPEATED,

    /**
     * Future sequence: not applied; the mirror reports the pending
     * prefix to request (docs/DUELS.md: «A future sequence requests the
     * pending prefix»).
     */
    SEQUENCE_SLOT,

    /**
     * Two different actions with the same sequence number, or any event
     * of a flow already paused: the mirror pauses that player's flow
     * for discrepancy and never adjudicates by silence (docs/DUELS.md:
     * «Two different actions with the same number cause a pause for
     * discrepancy»). Resolution and resumption are T31 (RESUME); T30
     * does not invent a resume path.
     */
    CONFLICT,

    /**
     * Rejected without touching the board: an unadmitted channel or a
     * channel not bound to the event's player (docs/DUELS.md: «The
     * player identity is bound to the admitted channel»), a foreign
     * round, an out-of-range field (sequence < 1, slot outside 0–2,
     * row/column outside 0–7) or an engine rejection (NOT_PLAYING,
     * SESSION_MISMATCH, STALE_TURN, INVALID_SLOT, OUT_OF_BOUNDS,
     * OVERLAP — docs/RULES.md step 1).
     */
    ILLEGAL,
}

/**
 * In-memory identity of an admitted channel (docs/tasks/T30.md point 1:
 * «Associate the origin with the admitted channel»). T30 binds a
 * [ChannelId] to a [DuelPlayer] inside the mirror; T31 maps the
 * channel id to the real transport channel (HELLO/ACCEPT, TLS) and
 * revalidates it after recovery. No sockets exist in T30.
 */
@JvmInline
value class ChannelId(val value: String) {
    init {
        require(value.isNotBlank()) { "channel id must not be blank" }
    }
}