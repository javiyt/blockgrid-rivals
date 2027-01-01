package dev.javiyt.blockgridrivals.app.duel.lan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * The alias smoke of docs/tasks/T36.md (issue #36): since T36 the
 * stream adapter is [dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel]
 * — the single implementation the LAN and Bluetooth transports share
 * «without duplicating the logic» (issue #36 point 2) — and
 * [LanDuelChannel] stays as its typealias. The full behaviour suite
 * moved to `StreamDuelChannelTest`; this file pins that the LAN name
 * still constructs the same working channel (the T33 call sites and
 * the `DuelLanJourneyTest` instrumented journey keep compiling).
 */
class LanDuelChannelTest {

    @Test
    fun theAliasConstructsAWorkingChannel() {
        val hostOut = PipedOutputStream()
        val joinerIn = PipedInputStream(hostOut)
        val joinerOut = PipedOutputStream()
        val hostIn = PipedInputStream(joinerOut)
        val host = LanDuelChannel(hostIn, hostOut)
        val joiner = LanDuelChannel(joinerIn, joinerOut)

        // The alias is the shared adapter: bytes cross byte-exactly.
        val payload = "L01 proposal over the alias".toByteArray()
        host.write(payload)
        val received = ByteArray(payload.size)
        var filled = 0
        val deadline = System.currentTimeMillis() + 5_000
        while (filled < payload.size && System.currentTimeMillis() < deadline) {
            val chunk = joiner.read(payload.size - filled) ?: break
            if (chunk.isNotEmpty()) {
                System.arraycopy(chunk, 0, received, filled, chunk.size)
                filled += chunk.size
            } else {
                Thread.sleep(5)
            }
        }
        assertArrayEquals(payload, received)

        // The idempotent close of the shared adapter holds through the
        // alias (the ViewModel exit hook depends on it).
        host.close()
        host.close()
        assertTrue(host.isClosed)
        assertNull(host.read(64))
        joiner.close()
    }
}