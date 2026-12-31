package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T30.md point 2 and the second
 * criterion of the sheet (issue #30):
 *
 * - AC-2a: a repeated message does not add twice — an identical
 *   duplicate is classified REPEATED, acknowledged without reapplying,
 *   and points and board stay untouched.
 * - AC-2b: an action from another round does not change the board.
 * - AC-2c: an action from another player or from an unadmitted
 *   channel does not change the board (the identity stays bound to
 *   the admitted channel; the real channel is T31).
 * - AC-2d: every event is classified in exactly one of the five
 *   categories of the issue (accepted, repeated, sequence slot,
 *   conflict, illegal), with the engine rejections (NOT_PLAYING,
 *   INVALID_SLOT, OUT_OF_BOUNDS, OVERLAP) and the out-of-range fields
 *   (slot 0–2, row/column 0–7, sequence ≥ 1) inside ILLEGAL.
 * - AC-2e: points and `solved` are derived only from the engine; the
 *   mirrored state after a remote replay equals the state the same
 *   actions produce through the raw engine contract.
 *
 * Deterministic data: the real campaign (L01, L05) plus one hand-built
 * level whose goals never close, so the sequence flows can be
 * exercised without an early victory. No test is disabled.
 */
class RivalMoveValidationTest {

    private val campaign = realCampaign()
    private val l01 = realLevel(campaign, "L01")
    private val l05 = realLevel(campaign, "L05")

    /**
     * Hand-built validation level: one block at (0, 0), two finite
     * batches ([pairH, single, single] then three singles) and goals
     * that never close (99 lines), so the board stays PLAYING while
     * the sequence rules are exercised.
     */
    private val validationLevel = handBuiltLevel(
        id = "T30-VALID",
        board = listOf("X.......") + List(7) { "........" },
        trays = listOf(listOf(1, 0, 0), listOf(0, 0, 0)),
        goalLines = 99,
        goalGems = 0,
    )

    private val validationSpec = ChallengeSpec.of(campaign, validationLevel, "round-t30-validation")

    /** A mirror with both seats admitted to their own channel. */
    private fun newMirror(spec: ChallengeSpec = validationSpec): DuelMirror {
        val mirror = DuelMirror(spec)
        mirror.admit(DuelPlayer.A, ChannelId("chan-a"))
        mirror.admit(DuelPlayer.B, ChannelId("chan-b"))
        return mirror
    }

    /** An A-event of the validation round. */
    private fun eventA(
        sequence: Long,
        slot: Int,
        row: Int,
        column: Int,
        roundId: String = validationSpec.roundId,
    ) = MoveEvent(DuelPlayer.A, roundId, sequence, slot, row, column)

    // ----------------------------------------------------------------
    // AC-2d: ACCEPTED, the base of every flow.
    // ----------------------------------------------------------------

    @Test
    fun `an accepted event advances the board the ack and the log`() {
        val mirror = newMirror()
        val before = mirror.state(DuelPlayer.A)

        val classification = mirror.apply(ChannelId("chan-a"), eventA(1L, slot = 0, row = 3, column = 3))
        assertEquals(MoveClassification.ACCEPTED, classification)

        assertEquals(1L, mirror.ack(DuelPlayer.A))
        assertEquals(before.turn + 1, mirror.state(DuelPlayer.A).turn)
        assertTrue(mirror.state(DuelPlayer.A).phase == GamePhase.PLAYING)

        // The accepted event joins the bounded log of the player (AC-4).
        val batches = mirror.log(DuelPlayer.A).batches()
        assertEquals(1, batches.size)
        assertEquals(1, batches[0].size)
        val logged = batches[0][0]
        assertEquals(DuelPlayer.A, logged.player)
        assertEquals(validationSpec.roundId, logged.roundId)
        assertEquals(1L, logged.sequence)
        assertEquals(0, logged.slot)
        assertEquals(3, logged.row)
        assertEquals(3, logged.column)
    }

    @Test
    fun `the L01 pair at G1 wins through a remote event with engine points`() {
        val mirror = newMirror(ChallengeSpec.of(campaign, l01, "round-t30-l01"))
        val classification = mirror.apply(
            ChannelId("chan-a"),
            MoveEvent(DuelPlayer.A, "round-t30-l01", 1L, slot = 0, row = 0, column = 6),
        )
        assertEquals(MoveClassification.ACCEPTED, classification)
        val state = mirror.state(DuelPlayer.A)
        assertEquals(14L, state.points)
        assertEquals(GamePhase.WON, state.phase)
        assertEquals(EndReason.VICTORY, state.endReason)
        // AC-2e: solved agrees with the engine end reason.
        assertTrue(mirror.outcome(DuelPlayer.A).solved)
        assertEquals(14L, mirror.outcome(DuelPlayer.A).points)
    }

    // ----------------------------------------------------------------
    // AC-2a: idempotency — a repeated message does not add twice.
    // ----------------------------------------------------------------

    @Test
    fun `an identical duplicate is repeated and never applied twice`() {
        val mirror = newMirror()
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
        val afterFirst = mirror.state(DuelPlayer.A)
        val pointsAfterFirst = afterFirst.points

        // Same sequence and same action: REPEATED, state untouched.
        val repeated = mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3))
        assertEquals(MoveClassification.REPEATED, repeated)
        assertEquals(afterFirst, mirror.state(DuelPlayer.A))
        assertEquals(pointsAfterFirst, mirror.state(DuelPlayer.A).points)
        assertEquals(1L, mirror.ack(DuelPlayer.A))

        // Advance to sequence 2 and repeat sequence 1 again: still
        // REPEATED and the ack keeps the largest applied prefix (2).
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(2L, 1, 4, 4)))
        assertEquals(MoveClassification.REPEATED, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
        assertEquals(2L, mirror.ack(DuelPlayer.A))
        // The log keeps the two accepted events in one bounded batch.
        val batches = mirror.log(DuelPlayer.A).batches()
        assertEquals(1, batches.size)
        assertEquals(2, batches[0].size)
    }

    // ----------------------------------------------------------------
    // AC-2b: round isolation.
    // ----------------------------------------------------------------

    @Test
    fun `an event of another round does not change the board`() {
        val mirror = newMirror()
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
        val snapshot = mirror.state(DuelPlayer.A)

        val foreign = mirror.apply(
            ChannelId("chan-a"),
            eventA(2L, 1, 4, 4, roundId = "round-of-another-room"),
        )
        assertEquals(MoveClassification.ILLEGAL, foreign)
        assertEquals(snapshot, mirror.state(DuelPlayer.A))
        assertEquals(1L, mirror.ack(DuelPlayer.A))
    }

    // ----------------------------------------------------------------
    // AC-2c: player and channel isolation.
    // ----------------------------------------------------------------

    @Test
    fun `an event of another player or an unadmitted channel does not change the board`() {
        val mirror = newMirror()
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
        val snapshotA = mirror.state(DuelPlayer.A)
        val snapshotB = mirror.state(DuelPlayer.B)

        // B's event delivered on A's admitted channel: the identity is
        // bound to the channel, the board does not change.
        val foreignPlayer = mirror.apply(
            ChannelId("chan-a"),
            MoveEvent(DuelPlayer.B, validationSpec.roundId, 1L, 0, 4, 4),
        )
        assertEquals(MoveClassification.ILLEGAL, foreignPlayer)

        // A's event delivered on B's channel: same isolation, reversed.
        val reversed = mirror.apply(ChannelId("chan-b"), eventA(2L, 1, 4, 4))
        assertEquals(MoveClassification.ILLEGAL, reversed)

        // An unadmitted channel is not admitted to anyone.
        val unadmitted = mirror.apply(ChannelId("chan-x"), eventA(2L, 1, 4, 4))
        assertEquals(MoveClassification.ILLEGAL, unadmitted)

        assertEquals(snapshotA, mirror.state(DuelPlayer.A))
        assertEquals(snapshotB, mirror.state(DuelPlayer.B))
        assertEquals(1L, mirror.ack(DuelPlayer.A))
        assertEquals(0L, mirror.ack(DuelPlayer.B))
    }

    @Test
    fun `a channel admitted to one player cannot serve the other`() {
        val mirror = DuelMirror(validationSpec)
        mirror.admit(DuelPlayer.A, ChannelId("chan-a"))
        try {
            mirror.admit(DuelPlayer.B, ChannelId("chan-a"))
            fail("expected the channel to stay bound to player A")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("chan-a"))
        }
        // And a player is never replaced mid-game.
        try {
            mirror.admit(DuelPlayer.A, ChannelId("chan-replacement"))
            fail("expected the participant to stay bound to its channel")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("player A"))
        }
        assertEquals(ChannelId("chan-a"), mirror.channelOf(DuelPlayer.A))
    }

    // ----------------------------------------------------------------
    // AC-2d: SEQUENCE_SLOT — a future sequence requests the prefix.
    // ----------------------------------------------------------------

    @Test
    fun `a future sequence is not applied and reports the pending prefix`() {
        val mirror = newMirror()
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
        val snapshot = mirror.state(DuelPlayer.A)

        // Sequence 3 arrives before 2: not applied, prefix pending.
        val future = mirror.apply(ChannelId("chan-a"), eventA(3L, 2, 5, 5))
        assertEquals(MoveClassification.SEQUENCE_SLOT, future)
        assertEquals(snapshot, mirror.state(DuelPlayer.A))
        assertEquals(1L, mirror.ack(DuelPlayer.A))
        assertEquals(2L..2L, mirror.pendingPrefix(DuelPlayer.A))

        // The missing prefix arrives and the gap closes.
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(2L, 1, 4, 4)))
        assertNull(mirror.pendingPrefix(DuelPlayer.A))

        // The previously future sequence is now in order and applies.
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(3L, 2, 5, 5)))
        assertEquals(3L, mirror.ack(DuelPlayer.A))
        assertNull(mirror.pendingPrefix(DuelPlayer.A))
    }

    // ----------------------------------------------------------------
    // AC-2d: CONFLICT — two different actions with the same number.
    // ----------------------------------------------------------------

    @Test
    fun `two different actions with the same number pause the flow for discrepancy`() {
        val mirror = newMirror()
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
        val snapshot = mirror.state(DuelPlayer.A)

        // Same sequence, different action: conflict, pause, no silence.
        val conflict = mirror.apply(ChannelId("chan-a"), eventA(1L, 1, 4, 4))
        assertEquals(MoveClassification.CONFLICT, conflict)
        assertTrue(mirror.isPaused(DuelPlayer.A))
        assertEquals(snapshot, mirror.state(DuelPlayer.A))
        assertEquals(1L, mirror.ack(DuelPlayer.A))

        // The paused flow applies nothing more until external
        // resolution (T31 RESUME); T30 offers no resume path.
        val later = mirror.apply(ChannelId("chan-a"), eventA(2L, 1, 5, 5))
        assertEquals(MoveClassification.CONFLICT, later)
        assertEquals(snapshot, mirror.state(DuelPlayer.A))

        // The pause is per player: B's flow is unaffected.
        val bEvent = MoveEvent(DuelPlayer.B, validationSpec.roundId, 1L, 0, 6, 6)
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-b"), bEvent))
        assertEquals(1L, mirror.ack(DuelPlayer.B))
    }

    // ----------------------------------------------------------------
    // AC-2d: ILLEGAL — out-of-range fields and engine rejections.
    // ----------------------------------------------------------------

    @Test
    fun `out-of-range fields are illegal and never touch the state`() {
        val mirror = newMirror()
        val snapshot = mirror.state(DuelPlayer.A)

        // Sequence must start at 1.
        assertEquals(MoveClassification.ILLEGAL, mirror.apply(ChannelId("chan-a"), eventA(0L, 0, 3, 3)))
        // Slot must be 0–2.
        assertEquals(MoveClassification.ILLEGAL, mirror.apply(ChannelId("chan-a"), eventA(1L, 3, 3, 3)))
        // Row and column must be 0–7.
        assertEquals(MoveClassification.ILLEGAL, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 8, 3)))
        assertEquals(MoveClassification.ILLEGAL, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, -1, 3)))
        assertEquals(MoveClassification.ILLEGAL, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 8)))

        assertEquals(snapshot, mirror.state(DuelPlayer.A))
        assertEquals(0L, mirror.ack(DuelPlayer.A))

        // A valid event still flows after the illegal ones: nothing
        // was spent by the rejections.
        assertEquals(MoveClassification.ACCEPTED, mirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
    }

    @Test
    fun `engine rejections are illegal and leave the input state intact`() {
        // OVERLAP: the single piece on the occupied cell (0, 0).
        val overlapMirror = newMirror()
        val overlap = overlapMirror.apply(
            ChannelId("chan-a"),
            MoveEvent(DuelPlayer.A, validationSpec.roundId, 1L, slot = 1, row = 0, column = 0),
        )
        assertEquals(MoveClassification.ILLEGAL, overlap)
        assertEquals(overlapMirror.spec.initialState(), overlapMirror.state(DuelPlayer.A))

        // OUT_OF_BOUNDS: the pair anchored at (7, 7) covers (7, 8).
        val boundsMirror = newMirror()
        val bounds = boundsMirror.apply(
            ChannelId("chan-a"),
            MoveEvent(DuelPlayer.A, validationSpec.roundId, 1L, slot = 0, row = 7, column = 7),
        )
        assertEquals(MoveClassification.ILLEGAL, bounds)
        assertEquals(boundsMirror.spec.initialState(), boundsMirror.state(DuelPlayer.A))

        // INVALID_SLOT: slot 0 spent by sequence 1 cannot be replayed.
        val slotMirror = newMirror()
        assertEquals(MoveClassification.ACCEPTED, slotMirror.apply(ChannelId("chan-a"), eventA(1L, 0, 3, 3)))
        val spent = slotMirror.apply(ChannelId("chan-a"), eventA(2L, 0, 4, 4))
        assertEquals(MoveClassification.ILLEGAL, spent)
        assertEquals(1L, slotMirror.ack(DuelPlayer.A))

        // The rejected sequence did not advance the prefix: a valid
        // move at sequence 2 still applies.
        assertEquals(MoveClassification.ACCEPTED, slotMirror.apply(ChannelId("chan-a"), eventA(2L, 1, 4, 4)))
        assertEquals(2L, slotMirror.ack(DuelPlayer.A))
    }

    // ----------------------------------------------------------------
    // AC-2e: points and solved come only from the engine.
    // ----------------------------------------------------------------

    @Test
    fun `the mirrored state equals the raw engine replay of the same actions`() {
        val mirror = newMirror(ChallengeSpec.of(campaign, l05, "round-t30-l05"))
        val trace = readSolutions().getValue("L05")

        // Remote replay through the mirror (player A on its channel).
        trace.forEachIndexed { index, step ->
            val classification = mirror.apply(
                ChannelId("chan-a"),
                MoveEvent(DuelPlayer.A, "round-t30-l05", index + 1L, step.slot, step.row, step.column),
            )
            assertEquals("action $index of L05", MoveClassification.ACCEPTED, classification)
        }

        // The same actions through the raw engine contract (T07/T13).
        val engineState = engineReplay(l05, campaign.version, trace)
        assertEquals(engineState, mirror.state(DuelPlayer.A))
        assertEquals(GamePhase.WON, engineState.phase)

        // Points and solved are the engine's, never an event's.
        val outcome = mirror.outcome(DuelPlayer.A)
        assertEquals(engineState.points, outcome.points)
        assertEquals(engineState.endReason, outcome.endReason)
        assertEquals(engineState.endReason == EndReason.VICTORY, outcome.solved)

        // And a duplicate of the last event changes nothing: no remote
        // input path can add points twice.
        val last = trace.last()
        assertEquals(
            MoveClassification.REPEATED,
            mirror.apply(
                ChannelId("chan-a"),
                MoveEvent(DuelPlayer.A, "round-t30-l05", trace.size.toLong(), last.slot, last.row, last.column),
            ),
        )
        assertEquals(engineState.points, mirror.state(DuelPlayer.A).points)
        assertEquals(trace.size.toLong(), mirror.ack(DuelPlayer.A))
    }

    // ----------------------------------------------------------------
    // Local move generation (the single validation path).
    // ----------------------------------------------------------------

    @Test
    fun `a local move generates its event and applies it through the same path`() {
        val mirror = newMirror(ChallengeSpec.of(campaign, l01, "round-t30-local"))
        val event = mirror.localMove(DuelPlayer.A, slot = 0, row = 0, column = 6)
        assertNotNull("a valid local move must generate a MOVE", event)
        event!!
        assertEquals(DuelPlayer.A, event.player)
        assertEquals("round-t30-local", event.roundId)
        assertEquals(1L, event.sequence)
        assertEquals(0, event.slot)
        assertEquals(0, event.row)
        assertEquals(6, event.column)
        assertEquals(14L, mirror.state(DuelPlayer.A).points)
        assertEquals(1L, mirror.ack(DuelPlayer.A))
        assertEquals(1, mirror.log(DuelPlayer.A).batches()[0].size)
    }

    @Test
    fun `an invalid local action does not generate a MOVE`() {
        val mirror = newMirror(ChallengeSpec.of(campaign, l01, "round-t30-invalid-local"))
        val snapshot = mirror.state(DuelPlayer.A)
        // The square at (0, 0) overlaps the existing blocks of L01.
        assertNull(mirror.localMove(DuelPlayer.A, slot = 1, row = 0, column = 0))
        assertEquals(snapshot, mirror.state(DuelPlayer.A))
        assertEquals(0L, mirror.ack(DuelPlayer.A))
        assertTrue(mirror.log(DuelPlayer.A).batches().isEmpty())
    }

    // ----------------------------------------------------------------
    // Harness.
    // ----------------------------------------------------------------

    /** Replays [trace] over a fresh session through the raw engine contract. */
    private fun engineReplay(level: CampaignLevel, version: Int, trace: List<ReplayStep>): GameState {
        var state = newCampaignGame(level, version)
        trace.forEach { step ->
            when (val played = play(
                state,
                PlayAction(
                    sessionId = state.deal.seed,
                    turn = state.turn,
                    slot = step.slot,
                    anchor = Anchor(step.row, step.column),
                ),
            )) {
                is PlayResult.Accepted -> state = played.state
                is PlayResult.Rejected ->
                    fail("expected the engine to accept slot ${step.slot} at (${step.row}, ${step.column}), got $played")
            }
        }
        return state
    }
}