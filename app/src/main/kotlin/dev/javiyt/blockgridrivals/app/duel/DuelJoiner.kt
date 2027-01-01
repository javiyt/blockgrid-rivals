package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.duel.ChallengeSpec
import dev.javiyt.blockgridrivals.duel.DUEL_PROTOCOL_VERSION
import dev.javiyt.blockgridrivals.duel.DuelChannel
import dev.javiyt.blockgridrivals.duel.DuelClock
import dev.javiyt.blockgridrivals.duel.DuelFrameCodec
import dev.javiyt.blockgridrivals.duel.DuelMessage
import dev.javiyt.blockgridrivals.duel.DuelMessageCodec
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelRecoveryLimits
import dev.javiyt.blockgridrivals.duel.DuelSession
import dev.javiyt.blockgridrivals.engine.campaign.Campaign

/**
 * The joiner bootstrap of docs/tasks/T32.md (decision D5), compatible
 * with protocol v1 and without touching `:duel` (out-of-scope clause).
 *
 * The joiner cannot construct a [DuelSession] without the full spec,
 * and the OFFER — the only fingerprint carrier — only arrives after
 * the negotiation. The bootstrap therefore:
 *
 * 1. writes a raw `HELLO(v1)` through the public codec APIs
 *    ([DuelFrameCodec.encode] of [DuelMessageCodec.encode]) — no
 *    session exists yet;
 * 2. lets the ViewModel decode the stream: the host replies ACCEPT and
 *    moves to PROPOSING; the ACCEPT is **retained** (not dropped) and
 *    replayed when the session is built, because the session's phase
 *    gates ignore an OFFER that arrives before the ACCEPT
 *    (`DuelSession.onOffer`: NEGOTIATING ⇒ «out of order»);
 * 3. resolves the offered fingerprint against the local T12 catalog
 *    (`ChallengeSpec.of(campaign, level, offeredRoundId).fingerprint`)
 *    and builds the session with the matched level; when no local
 *    level matches, the catalog is outdated — a real incompatibility
 *    (AC-4, the «Incompatibility» row of the DUELS.md manual matrix);
 * 4. injects the retained messages through [DuelSession.onMessage]
 *    (public API), so the READY/START cascade follows the session's
 *    normal phase gates.
 *
 * Seat convention (D5.5): creator = [DuelPlayer.A], joiner =
 * [DuelPlayer.B]; the protocol is symmetric and `resolveDuel` excludes
 * any host/creator role by design.
 *
 * T33 (#33) will replace this bootstrap with the real LAN transport
 * handshake; the file is intentionally self-contained.
 */
class DuelJoiner(private val campaign: Campaign) {

    /**
     * Writes the raw `HELLO(v1)` into [channel] (D5.1). The session
     * cannot exist before the spec, so the negotiation opener travels
     * as a bare frame.
     */
    fun open(channel: DuelChannel) {
        channel.write(
            DuelFrameCodec.encode(DuelMessageCodec.encode(DuelMessage.Hello(DUEL_PROTOCOL_VERSION))),
        )
    }

    /**
     * Resolves the offered fingerprint against the local catalog and
     * builds the joiner session with the matched level (D5.3/D5.5).
     *
     * @return the fresh session (phase NEGOTIATING), or `null` when no
     *   local level matches the offered fingerprint — the caller then
     *   publishes the incompatibility explained with the update
     *   instruction (AC-4).
     * @param clock the T35 recovery clock (issue #35, decision D7);
     *   `null` keeps the pre-T35 behaviour.
     * @param limits the recovery limits consulted by [clock].
     */
    fun sessionFor(
        channel: DuelChannel,
        offer: DuelMessage.Offer,
        clock: DuelClock? = null,
        limits: DuelRecoveryLimits = DuelRecoveryLimits(),
    ): DuelSession? {
        val level = campaign.levels.firstOrNull { candidate ->
            ChallengeSpec.of(campaign, candidate, offer.roundId).fingerprint == offer.fingerprint
        } ?: return null
        return DuelSession(
            spec = ChallengeSpec.of(campaign, level, offer.roundId),
            localPlayer = DuelPlayer.B,
            channel = channel,
            clock = clock,
            limits = limits,
        )
    }
}