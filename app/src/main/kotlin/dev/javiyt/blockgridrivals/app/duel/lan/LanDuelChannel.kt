package dev.javiyt.blockgridrivals.app.duel.lan

import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel

/**
 * The LAN duel channel of docs/tasks/T33.md (issue #33): the duel
 * protocol over a TCP connection. Since T36 (docs/tasks/T36.md,
 * issue #36) the stream adapter lives in
 * [dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel] so
 * the Bluetooth RFCOMM transport reuses the same logic «without
 * duplicating it» (issue #36 point 2); this typealias keeps every
 * LAN call site — the transport, the pairing result and the tests —
 * compiling unchanged.
 */
typealias LanDuelChannel = StreamDuelChannel