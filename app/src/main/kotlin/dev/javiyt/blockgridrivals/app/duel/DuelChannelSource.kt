package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.duel.DuelChannel

/**
 * Source of duel room channels (docs/tasks/T32.md, decision D2): it
 * returns the local endpoint of one room channel, or `null` when no
 * transport is available.
 *
 * Production honesty (the issue's out-of-scope clause): the real LAN
 * transport is T33 (#33), so production has no channel source until
 * then and the Home entry stays disabled with an explanation. The six
 * room states are exercised in full by the tests with a simulated
 * channel injected here — an [dev.javiyt.blockgridrivals.duel.InMemoryDuelChannel]
 * pair — which is exactly what the issue asks for («Inject a simulated
 * channel only for tests»). The `:duel` module is never modified from
 * this side (docs/tasks/T32.md out-of-scope clause).
 */
fun interface DuelChannelSource {

    /**
     * Opens the local endpoint of a fresh room channel; `null` when no
     * transport can serve the room (production until T33).
     */
    fun openLocalChannel(): DuelChannel?
}