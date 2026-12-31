package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criterion 3 of docs/tasks/T30.md (issue #30):
 *
 * - AC-3a: B can play five times while A is still on their first
 *   decision — the two logs are decoupled and neither flow waits for
 *   the other (docs/DUELS.md: «neither waits for the other to play in
 *   order to place another piece»; «Replay actions per player,
 *   independently of the order between players»).
 * - AC-3b: when A's board finishes (WON), A's copy stops accepting
 *   local inputs (the engine answers NOT_PLAYING) but keeps validating
 *   B's flow: it classifies B's events, maintains B's applied prefix
 *   (ACK) and B's deduplication (docs/DUELS.md: «A finished player
 *   stays connected to validate the other»).
 *
 * Deterministic data: the real L01 (pair vs square at G1, the
 * acceptance matrix of docs/DUELS.md) and the real L05 solution
 * (7 actions, victory at the last one). No test is disabled.
 */
class AsyncFrozenPlayerTest {

    private val campaign = realCampaign()
    private val l01 = realLevel(campaign, "L01")
    private val l05 = realLevel(campaign, "L05")

    private fun newMirror(levelId: String): DuelMirror {
        val spec = ChallengeSpec.of(campaign, realLevel(campaign, levelId), "round-t30-$levelId-async")
        val mirror = DuelMirror(spec)
        mirror.admit(DuelPlayer.A, ChannelId("chan-a"))
        mirror.admit(DuelPlayer.B, ChannelId("chan-b"))
        return mirror
    }

    // ----------------------------------------------------------------
    // AC-3a: decoupled flows, no lockstep.
    // ----------------------------------------------------------------

    @Test
    fun `B plays five times while A is still on their first decision`() {
        val mirror = newMirror("L05")
        val trace = readSolutions().getValue("L05") // 7 actions, wins at the last.

        // B applies five legitimate events before A decides anything:
        // B's flow never waits for A (docs/DUELS.md, point 3).
        trace.take(5).forEachIndexed { index, step ->
            val classification = mirror.apply(
                ChannelId("chan-b"),
                MoveEvent(DuelPlayer.B, "round-t30-L05-async", index + 1L, step.slot, step.row, step.column),
            )
            assertEquals("B action $index", MoveClassification.ACCEPTED, classification)
        }
        assertEquals(5L, mirror.ack(DuelPlayer.B))
        assertEquals(0L, mirror.ack(DuelPlayer.A))
        assertEquals(5L, mirror.state(DuelPlayer.B).turn)
        assertEquals(0L, mirror.state(DuelPlayer.A).turn)
        assertEquals(GamePhase.PLAYING, mirror.state(DuelPlayer.B).phase)

        // A is still on their first decision: one event, nothing more.
        val firstA = trace[0]
        assertEquals(
            MoveClassification.ACCEPTED,
            mirror.apply(
                ChannelId("chan-a"),
                MoveEvent(DuelPlayer.A, "round-t30-L05-async", 1L, firstA.slot, firstA.row, firstA.column),
            ),
        )
        assertEquals(1L, mirror.ack(DuelPlayer.A))

        // The logs are per player and decoupled: B kept five events
        // (two bounded batches of at most three), A one.
        val bBatches = mirror.log(DuelPlayer.B).batches()
        assertEquals(2, bBatches.size)
        assertEquals(3, bBatches[0].size)
        assertEquals(2, bBatches[1].size)
        assertEquals(5, mirror.log(DuelPlayer.B).size)
        assertEquals(1, mirror.log(DuelPlayer.A).size)
        assertTrue(bBatches.all { batch -> batch.size <= 3 })
        assertTrue(bBatches.flatten().all { it.player == DuelPlayer.B })
        assertEquals(listOf(DuelPlayer.A), mirror.log(DuelPlayer.A).batches().flatten().map { it.player })

        // The two boards are independent: B advanced five turns on its
        // own copy, A one on theirs.
        assertEquals(5L, mirror.state(DuelPlayer.B).turn)
        assertEquals(1L, mirror.state(DuelPlayer.A).turn)
    }

    // ----------------------------------------------------------------
    // AC-3b: finished player frozen but validating.
    // ----------------------------------------------------------------

    @Test
    fun `A finishes L01 first and stays frozen while the mirror keeps validating B`() {
        val mirror = newMirror("L01")
        val roundId = "round-t30-L01-async"

        // A plays the pair at G1 and wins 14 points first (docs/DUELS.md
        // acceptance matrix: A finishes before B).
        val aEvent = mirror.localMove(DuelPlayer.A, slot = 0, row = 0, column = 6)
        assertNotNull(aEvent)
        assertEquals(14L, mirror.state(DuelPlayer.A).points)
        assertEquals(GamePhase.WON, mirror.state(DuelPlayer.A).phase)
        val frozenState = mirror.state(DuelPlayer.A)

        // A's copy is frozen: no local MOVE is generated (the engine
        // would answer NOT_PLAYING) and a well-formed remote event of
        // A is rejected by the engine without touching the state.
        assertNull("a finished player accepts no local input", mirror.localMove(DuelPlayer.A, slot = 1, row = 2, column = 2))
        val frozenRemote = mirror.apply(
            ChannelId("chan-a"),
            MoveEvent(DuelPlayer.A, roundId, 2L, slot = 1, row = 2, column = 2),
        )
        assertEquals(MoveClassification.ILLEGAL, frozenRemote)
        assertEquals(frozenState, mirror.state(DuelPlayer.A))
        assertEquals(1L, mirror.ack(DuelPlayer.A))

        // B keeps playing and the frozen mirror keeps validating B's
        // flow: B's square at G1 wins 16 points (accepted).
        val bFirst = mirror.apply(
            ChannelId("chan-b"),
            MoveEvent(DuelPlayer.B, roundId, 1L, slot = 1, row = 0, column = 6),
        )
        assertEquals(MoveClassification.ACCEPTED, bFirst)
        assertEquals(16L, mirror.state(DuelPlayer.B).points)
        assertEquals(GamePhase.WON, mirror.state(DuelPlayer.B).phase)
        assertEquals(1L, mirror.ack(DuelPlayer.B))

        // Deduplication of B keeps working on the frozen mirror.
        val bRepeat = mirror.apply(
            ChannelId("chan-b"),
            MoveEvent(DuelPlayer.B, roundId, 1L, slot = 1, row = 0, column = 6),
        )
        assertEquals(MoveClassification.REPEATED, bRepeat)
        assertEquals(1L, mirror.ack(DuelPlayer.B))

        // And the sequence validation of B keeps reporting the pending
        // prefix even though both boards are finished.
        val bFuture = mirror.apply(
            ChannelId("chan-b"),
            MoveEvent(DuelPlayer.B, roundId, 3L, slot = 2, row = 4, column = 4),
        )
        assertEquals(MoveClassification.SEQUENCE_SLOT, bFuture)
        assertEquals(2L..2L, mirror.pendingPrefix(DuelPlayer.B))
        assertEquals(1L, mirror.ack(DuelPlayer.B))

        // A's frozen state never changed while B's flow was validated.
        assertEquals(frozenState, mirror.state(DuelPlayer.A))

        // The summary comes from the two engine-derived outcomes: B
        // wins 16–14 (docs/DUELS.md acceptance matrix, host-swap row).
        val summary = mirror.summary()
        assertEquals(DuelOutcome.VICTORY, summary.outcome)
        assertEquals(DuelReason.HIGHER_SCORE, summary.reason)
        assertEquals(DuelPlayer.B, summary.winner)
        assertEquals(EndReason.VICTORY, mirror.outcome(DuelPlayer.A).endReason)
        assertTrue(mirror.outcome(DuelPlayer.B).solved)
    }

    @Test
    fun `a local move of a player that never finished keeps working`() {
        // Control case: the frozen behaviour is about finished boards,
        // not about the admission of either seat.
        val mirror = newMirror("L01")
        val bEvent = mirror.localMove(DuelPlayer.B, slot = 1, row = 0, column = 6)
        assertNotNull(bEvent)
        assertEquals(DuelPlayer.B, bEvent!!.player)
        assertEquals(16L, mirror.state(DuelPlayer.B).points)
        assertEquals(0L, mirror.ack(DuelPlayer.A))
    }
}