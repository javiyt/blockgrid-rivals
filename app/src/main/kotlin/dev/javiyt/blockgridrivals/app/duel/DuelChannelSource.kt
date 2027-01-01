package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.duel.DuelChannel

/**
 * Source of duel room channels (docs/tasks/T32.md, decision D2): it
 * returns the local endpoint of one room channel, or `null` when no
 * transport is available.
 *
 * Since T33 (#33) production serves the room through the LAN transport
 * ([dev.javiyt.blockgridrivals.app.duel.lan.AndroidLanTransport],
 * injected as `lanTransport` with `channelSource = null`); this seam
 * stays the T32 test path — the six room states are exercised in full
 * by the tests with a simulated channel injected here, an
 * [dev.javiyt.blockgridrivals.duel.InMemoryDuelChannel] pair, which
 * is exactly what T32 asks for («Inject a simulated channel only for
 * tests»). The `:duel` module is never modified from this side
 * (docs/tasks/T32.md out-of-scope clause).
 */
fun interface DuelChannelSource {

    /**
     * Opens the local endpoint of a fresh room channel; `null` when no
     * transport can serve the room (the LAN transport of T33 serves
     * production through its own seam).
     */
    fun openLocalChannel(): DuelChannel?
}