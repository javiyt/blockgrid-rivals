package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.app.CampaignProgressStore
import dev.javiyt.blockgridrivals.app.GameIntent
import dev.javiyt.blockgridrivals.app.GameViewModel
import dev.javiyt.blockgridrivals.app.SeedSource
import dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore
import dev.javiyt.blockgridrivals.app.save.GameSaveStore
import dev.javiyt.blockgridrivals.app.save.LoadResult
import dev.javiyt.blockgridrivals.app.save.SaveDocument
import dev.javiyt.blockgridrivals.app.save.SaveOutcome
import dev.javiyt.blockgridrivals.app.save.SaveState
import dev.javiyt.blockgridrivals.duel.ChallengeSpec
import dev.javiyt.blockgridrivals.duel.DUEL_PROTOCOL_VERSION
import dev.javiyt.blockgridrivals.duel.DuelClock
import dev.javiyt.blockgridrivals.duel.DuelFrameCodec
import dev.javiyt.blockgridrivals.duel.DuelMessage
import dev.javiyt.blockgridrivals.duel.DuelMessageCodec
import dev.javiyt.blockgridrivals.duel.DuelOutcome
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelReason
import dev.javiyt.blockgridrivals.duel.DuelSession
import dev.javiyt.blockgridrivals.duel.DuelSessionPhase
import dev.javiyt.blockgridrivals.duel.InMemoryDuelChannel
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import dev.javiyt.blockgridrivals.engine.play
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The room regressions of docs/tasks/T32.md (issue #32) on the JVM:
 * every room state of AC-2, the room-full refusal (AC-3a), the single
 * human gate and the single START (decision D3, AC-4), the changed
 * proposal after the first confirmation (AC-5), the incompatibility
 * rows (AC-4), the injectable countdown (decision D6, AC-6) and the
 * idempotent release (AC-7).
 *
 * The room runs over the in-memory channel pair of `:duel` — the
 * simulated channel the issue asks for («Inject a simulated channel
 * only for tests», decision D2); the peer is driven by raw `:duel`
 * sessions and raw frames, exactly like the protocol tests of T31.
 * The countdown is a manual ticker: no test depends on wall-clock
 * time (the repo norm of deterministic dispatchers). The campaign is
 * the real content/campaign.json, read by walking up to the repository
 * root — the pattern of the `:duel` suite (DuelContent), duplicated
 * here instead of modifying merged code (AGENTS.md: «Respect others'
 * changes»).
 */
class DuelRoomViewModelTest {

    @Rule
    @JvmField
    val temporaryFolder = TemporaryFolder()

    // ----------------------------------------------------------------
    // AC-2: the six room states, each with its observable outcome.
    // ----------------------------------------------------------------

    @Test
    fun createRoomPublishesWaitingState() {
        val (hostEndpoint, _) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        assertEquals(DuelRoomUiState.Lobby, host.uiState.value)
        assertTrue(host.createRoom("L01"))
        assertEquals(DuelRoomUiState.WaitingForPeer, host.uiState.value)
        val session = requireNotNull(host.session)
        assertEquals(DuelPlayer.A, session.localPlayer) // creator, D5.5
        assertEquals("L01", session.spec.level.id) // the level is pinned at creation (D4)
        assertEquals(DuelSessionPhase.NEGOTIATING, session.phase)
        assertFalse(hostEndpoint.isClosed)
        host.exitRoom()
        assertTrue(hostEndpoint.isClosed)
        assertEquals(DuelRoomUiState.Closed, host.uiState.value)
    }

    @Test
    fun joinRoomPublishesJoiningState() {
        val (_, joinerEndpoint) = InMemoryDuelChannel.createPair()
        val joiner = room(joinerEndpoint)
        assertTrue(joiner.joinRoom())
        assertEquals(DuelRoomUiState.Joining, joiner.uiState.value)
        // D5.1: the session cannot exist before the spec; the joiner
        // only wrote the raw HELLO(v1).
        assertNull(joiner.session)
        joiner.exitRoom()
        assertEquals(DuelRoomUiState.Closed, joiner.uiState.value)
    }

    @Test
    fun confirmingShowsGoalsAtBothEndpoints() {
        val (hostEndpoint, joinerEndpoint) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        val joiner = room(joinerEndpoint)
        assertTrue(host.createRoom("L01"))
        assertTrue(joiner.joinRoom()) // the joiner writes the raw HELLO(v1) (D5.1)
        // The HELLO reaches the host, which answers ACCEPT.
        host.pump()
        // The joiner retains the ACCEPT (the session does not exist
        // yet) and waits for the OFFER.
        assertEquals(DuelRoomUiState.Joining, joiner.uiState.value)
        // The host proposes; the joiner confirms automatically (D3).
        host.propose()
        joiner.pump()
        val level = realLevel(realCampaign(), "L01")
        val hostConfirming = host.uiState.value as DuelRoomUiState.Confirming
        val joinerConfirming = joiner.uiState.value as DuelRoomUiState.Confirming
        // AC-4: both seats see the offered level and its goals.
        assertEquals("L01", hostConfirming.levelId)
        assertEquals(level.goalLines, hostConfirming.goalLines)
        assertEquals(level.goalGems, hostConfirming.goalGems)
        assertEquals("L01", joinerConfirming.levelId)
        assertEquals(level.goalLines, joinerConfirming.goalLines)
        assertEquals(level.goalGems, joinerConfirming.goalGems)
        // AC-4/D3: the gate opens only for the host in PROPOSING; the
        // joiner confirms automatically, without a button.
        assertTrue(hostConfirming.proposeEnabled)
        assertFalse(joinerConfirming.proposeEnabled)
        assertTrue(joinerConfirming.selfConfirmed)
        assertFalse(joinerConfirming.peerConfirmed) // READY#1 not pumped by the host yet
    }

    @Test
    fun thirdHelloIsIgnored() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        host.createRoom("L01")
        // The first participant opens the negotiation.
        joinerHello(peerEndpoint)
        host.pump()
        assertTrue(host.uiState.value is DuelRoomUiState.Confirming)
        // A third participant tries to enter: the room is already past
        // NEGOTIATING (decision D8, AC-3a).
        joinerHello(peerEndpoint)
        host.pump()
        assertEquals(DuelRoomUiState.RoomFull, host.uiState.value)
        // The session ignored the stale HELLO: phase and channel
        // untouched for the ongoing negotiation.
        assertEquals(DuelSessionPhase.PROPOSING, requireNotNull(host.session).phase)
        assertFalse(hostEndpoint.isClosed)
        host.exitRoom()
        assertTrue(hostEndpoint.isClosed)
    }

    @Test
    fun versionMismatchShowsIncompatible() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        host.createRoom("L01")
        peerEndpoint.write(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION + 1)))
        host.pump()
        val state = host.uiState.value
        assertTrue(state is DuelRoomUiState.Incompatible)
        assertEquals("protocol-version-mismatch", (state as DuelRoomUiState.Incompatible).reason)
        // The protocol rejected and closed: never START (issue #31 AC-2).
        assertEquals(DuelSessionPhase.CLOSED, requireNotNull(host.session).phase)
        assertTrue(hostEndpoint.isClosed)
    }

    @Test
    fun joinerWithoutLevelInCatalogShowsIncompatible() {
        val (hostEndpoint, joinerEndpoint) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        // An outdated catalog: L02 is missing on this device (AC-4).
        val truncated = realCampaign().copy(
            levels = realCampaign().levels.filterNot { it.id == "L02" },
        )
        val joiner = DuelRoomViewModel(
            channelSource = DuelChannelSource { joinerEndpoint },
            campaign = truncated,
            countdown = ManualCountdown(),
        )
        host.createRoom("L02")
        joiner.joinRoom() // the joiner writes the raw HELLO(v1) (D5.1)
        host.pump()
        host.propose() // the OFFER of L02
        joiner.pump() // no local level matches the fingerprint
        val state = joiner.uiState.value
        assertTrue(state is DuelRoomUiState.Incompatible)
        assertEquals("level-not-in-catalog", (state as DuelRoomUiState.Incompatible).reason)
        assertNull(joiner.session) // the session was never built
        assertTrue(joinerEndpoint.isClosed)
    }

    // ----------------------------------------------------------------
    // AC-3b / AC-5 / AC-7: cancel, re-creation and the release.
    // ----------------------------------------------------------------

    @Test
    fun cancelPublishesClosed() {
        val (hostEndpoint, _) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        host.createRoom("L01")
        host.cancel()
        assertEquals(DuelRoomUiState.Closed, host.uiState.value)
        assertTrue(hostEndpoint.isClosed)
    }

    @Test
    fun recreateReturnsToLobby() {
        val (hostEndpoint, _) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        host.createRoom("L01")
        host.cancel() // terminal state
        host.recreate()
        assertEquals(DuelRoomUiState.Lobby, host.uiState.value)
        assertNull(host.session)
    }

    @Test
    fun exitReleasesChannel() {
        val (hostEndpoint, _) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        host.createRoom("L01")
        assertFalse(hostEndpoint.isClosed)
        host.exitRoom()
        assertTrue(hostEndpoint.isClosed)
        assertEquals(DuelRoomUiState.Closed, host.uiState.value)
        // Idempotent: a second exit never double-frees (AC-7).
        host.exitRoom()
        host.cancel()
        assertEquals(DuelRoomUiState.Closed, host.uiState.value)
        // A ViewModel without a room is a no-op: the route-exit effect
        // never fabricates a cancellation state.
        assertEquals(0, host.pump())
        assertNull(host.session)
    }

    // ----------------------------------------------------------------
    // Decision D3 / AC-4: the single human gate and the single START.
    // ----------------------------------------------------------------

    @Test
    fun proposeIsIgnoredOutsideProposing() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        host.createRoom("L01")
        // AC-4: the gate opens only in PROPOSING (the version was
        // validated with the ACCEPT); before the HELLO nothing is sent.
        host.propose()
        assertEquals(0, peerEndpoint.pendingBytes)
        peerEndpoint.write(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)))
        host.pump()
        host.propose()
        assertTrue(peerEndpoint.pendingBytes > 0) // the OFFER arrived
    }

    @Test
    fun doubleProposeSendsSingleStart() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        assertTrue(host.createRoom("L01"))
        // The peer is a raw `:duel` session of the same challenge.
        val peer = DuelSession(
            spec = ChallengeSpec.of(realCampaign(), realLevel(realCampaign(), "L01"), "round-1"),
            localPlayer = DuelPlayer.B,
            channel = peerEndpoint,
        )
        peer.sendHello()
        host.pump() // HELLO ⇒ ACCEPT + PROPOSING
        peer.pump() // ACCEPT ⇒ the peer reaches PROPOSING
        host.propose()
        host.propose() // two rapid proposals: two OFFERs, one START
        peer.pump() // both OFFERs confirm readiness
        host.pump() // READY#1 ⇒ PLAYING + the single START
        assertEquals(DuelSessionPhase.PLAYING, requireNotNull(host.session).phase)
        // Deliver the peer's inbound frames: count the STARTs and let
        // the peer session process them (onMessage is the public test
        // API of the protocol module).
        var starts = 0
        val counter = DuelFrameCodec()
        while (true) {
            val chunk = peerEndpoint.read(
                DuelFrameCodec.MAX_FRAME_BYTES + DuelFrameCodec.LENGTH_PREFIX_BYTES,
            ) ?: break
            if (chunk.isEmpty()) break
            for (payload in counter.feed(chunk)) {
                val message = DuelMessageCodec.decode(payload)
                if (message is DuelMessage.Start) starts++
                peer.onMessage(message)
            }
        }
        assertEquals(1, starts) // exactly one START for the double proposal
        assertEquals(DuelSessionPhase.PLAYING, peer.phase)
    }

    // ----------------------------------------------------------------
    // AC-5: a changed proposal after the first confirmation.
    // ----------------------------------------------------------------

    @Test
    fun changedProposalAfterReadyForcesConfirmingAgain() {
        val (hostEndpoint, joinerEndpoint) = InMemoryDuelChannel.createPair()
        val host = room(hostEndpoint)
        val joiner = room(joinerEndpoint)
        host.createRoom("L01")
        joiner.joinRoom() // the joiner writes the raw HELLO(v1) (D5.1)
        host.pump() // HELLO ⇒ host PROPOSING
        host.propose() // the immutable OFFER of L01
        joiner.pump() // retained ACCEPT + OFFER ⇒ the joiner readies
        val joinerConfirming = joiner.uiState.value as DuelRoomUiState.Confirming
        assertTrue(joinerConfirming.selfConfirmed)
        // A different content is proposed after the first confirmation:
        // the protocol rejects it before any READY (issue #31 AC-2).
        val changedFingerprint = ChallengeSpec.of(
            realCampaign(),
            realLevel(realCampaign(), "L02"),
            "round-changed",
        ).fingerprint
        hostEndpoint.write(
            rawFrame(DuelMessage.Offer("round-changed", changedFingerprint, DUEL_PROTOCOL_VERSION)),
        )
        joiner.pump()
        val rejected = joiner.uiState.value
        assertTrue(rejected is DuelRoomUiState.Rejected)
        assertEquals("fingerprint-mismatch", (rejected as DuelRoomUiState.Rejected).reason)
        // «No PLAYING with changed content»: the session never started
        // and kept the confirmed level (the evidence of AC-5).
        val session = requireNotNull(joiner.session)
        assertEquals(DuelSessionPhase.CLOSED, session.phase)
        assertEquals("L01", session.spec.level.id)
        assertTrue(joinerEndpoint.isClosed)
        // Re-creation is available (AC-5 «Create again»).
        joiner.recreate()
        assertEquals(DuelRoomUiState.Lobby, joiner.uiState.value)
    }

    // ----------------------------------------------------------------
    // Decision D6 / AC-6: the injectable countdown, once per room.
    // ----------------------------------------------------------------

    @Test
    fun countdownStatePublished() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val host = room(hostEndpoint, countdown)
        host.createRoom("L01")
        peerEndpoint.write(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)))
        host.pump() // HELLO ⇒ PROPOSING
        host.propose() // the OFFER; the READY is injected raw below
        peerEndpoint.write(rawFrame(DuelMessage.Ready("round-1")))
        host.pump() // READY ⇒ PLAYING + the single START ⇒ countdown
        assertEquals(DuelRoomUiState.Countdown(DUEL_COUNTDOWN_SECONDS), host.uiState.value)
        assertEquals(1, countdown.startCount) // exactly one countdown per room
    }

    @Test
    fun countdownTicksThenRunning() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val host = room(hostEndpoint, countdown)
        host.createRoom("L01")
        peerEndpoint.write(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)))
        host.pump()
        host.propose()
        peerEndpoint.write(rawFrame(DuelMessage.Ready("round-1")))
        host.pump() // ⇒ Countdown(3)
        countdown.tick(2)
        assertEquals(DuelRoomUiState.Countdown(2), host.uiState.value)
        countdown.tick(1)
        assertEquals(DuelRoomUiState.Countdown(1), host.uiState.value)
        countdown.finish()
        // T34: Running carries the derived scores — before any move
        // both boards are at zero points, lines and gems.
        assertEquals(DuelRoomUiState.Running(0, 0, 0, 0, 0, 0), host.uiState.value)
        assertEquals(1, countdown.startCount)
    }

    // ----------------------------------------------------------------
    // T34 (docs/tasks/T34.md): the simultaneous round — the derived
    // play states, the FINISH gate, the deduplicated events and the
    // result data. Every score is derived from the verified mirrors;
    // no test trusts a sent point (docs/DUELS.md: «without trusting
    // sent points»).
    // ----------------------------------------------------------------

    @Test
    fun playSimultaneousL01ConvergesToSameWinner() {
        val (hostEndpoint, joinerEndpoint) = InMemoryDuelChannel.createPair()
        val hostCountdown = ManualCountdown()
        val joinerCountdown = ManualCountdown()
        val host = room(hostEndpoint, hostCountdown)
        val joiner = room(joinerEndpoint, joinerCountdown)
        host.createRoom("L01")
        joiner.joinRoom() // the joiner writes the raw HELLO(v1) (D5.1)
        host.pump() // HELLO ⇒ ACCEPT + PROPOSING
        host.propose() // the immutable OFFER of L01
        joiner.pump() // ACCEPT + OFFER ⇒ the joiner session + READY
        host.pump() // READY ⇒ PLAYING + the single START
        joiner.pump() // START ⇒ PLAYING + the countdown
        hostCountdown.finish()
        joinerCountdown.finish()
        assertTrue(host.uiState.value is DuelRoomUiState.Running)
        assertTrue(joiner.uiState.value is DuelRoomUiState.Running)

        // AC-1: the pair (14 points) and the square (16 points) both
        // solve L01; the host plays the pair and finishes first.
        assertTrue(host.placeMove(0, 0, 6))
        assertTrue(joiner.placeMove(1, 0, 6))

        // Whoever finishes waits (docs/DUELS.md): the own board froze
        // with its derived score while the rival keeps playing; the
        // rival's points are the MIRROR's, not a sent value.
        val hostWaiting = host.uiState.value as DuelRoomUiState.WaitingForRival
        assertEquals(14L, hostWaiting.ownPoints)
        assertEquals(1, hostWaiting.ownLines)
        assertEquals(0, hostWaiting.ownGems)
        assertEquals(0L, hostWaiting.rivalPoints) // the rival MOVE not applied yet
        assertFalse(hostWaiting.finishPending)
        val joinerWaiting = joiner.uiState.value as DuelRoomUiState.WaitingForRival
        assertEquals(16L, joinerWaiting.ownPoints)
        assertEquals(0L, joinerWaiting.rivalPoints)
        assertFalse(joinerWaiting.finishPending)

        // The events cross: each phone applies the rival's MOVE, the
        // FINISH gate opens (both mirrored boards closed) and the
        // canonical RESULT is compared on both seats.
        repeat(8) {
            host.pump()
            joiner.pump()
        }

        val hostResult = host.uiState.value as DuelRoomUiState.Result
        val joinerResult = joiner.uiState.value as DuelRoomUiState.Result
        // AC-1: both phones point to the same participant — the rival
        // with 16 wins over the host with 14 — even though the host
        // finished first.
        assertEquals(DuelPlayer.B, hostResult.winner)
        assertEquals(DuelPlayer.B, joinerResult.winner)
        assertEquals(DuelOutcome.VICTORY, hostResult.outcome)
        assertEquals(DuelReason.HIGHER_SCORE, hostResult.reason)
        assertEquals(14L, hostResult.ownPoints)
        assertEquals(16L, hostResult.rivalPoints)
        assertEquals(16L, joinerResult.ownPoints)
        assertEquals(14L, joinerResult.rivalPoints)
        assertEquals(1, hostResult.ownLines)
        assertEquals(0, hostResult.ownGems)
        assertTrue(hostResult.confirmed) // both phones compared the same result
        assertTrue(joinerResult.confirmed)
        assertFalse(hostResult.interrupted)
        assertFalse(joinerResult.interrupted)
    }

    @Test
    fun swappedSeatsKeepTheSameWinnerRule() {
        // AC-3: swapping the roles keeps the winner rule — the seat
        // with the higher score wins; both scores are recorded by
        // both phones (the manual journey records them too).
        val (hostEndpoint, joinerEndpoint) = InMemoryDuelChannel.createPair()
        val hostCountdown = ManualCountdown()
        val joinerCountdown = ManualCountdown()
        val host = room(hostEndpoint, hostCountdown)
        val joiner = room(joinerEndpoint, joinerCountdown)
        host.createRoom("L01")
        joiner.joinRoom()
        host.pump()
        host.propose()
        joiner.pump()
        host.pump()
        joiner.pump()
        hostCountdown.finish()
        joinerCountdown.finish()

        // The roles swapped: the host plays the square (16), the
        // joiner plays the pair (14).
        assertTrue(host.placeMove(1, 0, 6))
        assertTrue(joiner.placeMove(0, 0, 6))
        repeat(8) {
            host.pump()
            joiner.pump()
        }

        val hostResult = host.uiState.value as DuelRoomUiState.Result
        val joinerResult = joiner.uiState.value as DuelRoomUiState.Result
        assertEquals(DuelPlayer.A, hostResult.winner)
        assertEquals(DuelPlayer.A, joinerResult.winner)
        assertEquals(DuelReason.HIGHER_SCORE, hostResult.reason)
        assertEquals(16L, hostResult.ownPoints)
        assertEquals(14L, hostResult.rivalPoints)
        assertEquals(14L, joinerResult.ownPoints)
        assertEquals(16L, joinerResult.rivalPoints)
        assertTrue(hostResult.confirmed)
        assertTrue(joinerResult.confirmed)
    }

    @Test
    fun finishShowsWaitingForRivalThenConfirmedResult() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val (host, peer) = runningRoom(hostEndpoint, peerEndpoint, countdown)

        // The host solves L01 with the pair (14 points): the own board
        // freezes and the room publishes the waiting state (AC-5).
        assertTrue(host.placeMove(0, 0, 6))
        val waiting = host.uiState.value as DuelRoomUiState.WaitingForRival
        assertEquals(14L, waiting.ownPoints)
        assertEquals(1, waiting.ownLines)
        assertEquals(0L, waiting.rivalPoints)
        assertFalse(waiting.finishPending)

        // The FINISH gate (the empirical finding of T34): the peer
        // receives the MOVE but NO FINISH while the mirrored rival
        // board is unfinished — a premature FINISH would adjudicate
        // the round against a 0-point rival (SOLVER_WINS 14-0,
        // verified on the merged `:duel`).
        val peerInbox = drain(peerEndpoint)
        assertTrue(peerInbox.any { it is DuelMessage.Move })
        assertFalse(
            "no FINISH while the mirrored rival board is unfinished",
            peerInbox.any { it is DuelMessage.Finish },
        )
        peerInbox.forEach { peer.onMessage(it) }

        // The peer solves L01 with the square (16 points) and
        // announces its own end.
        assertNotNull(peer.playLocal(1, 0, 6))
        assertEquals(EndReason.VICTORY, peer.mirror().state(DuelPlayer.B).endReason)
        peer.sendFinish()

        // The exchange: the host applies the rival's MOVE — both
        // mirrored boards closed — announces its own end exactly
        // once; each FINISH emits the canonical RESULT and each
        // RESULT is compared and confirms.
        host.pump()
        peer.pump() // the host FINISH ⇒ the peer emits its RESULT
        host.pump() // the peer FINISH ⇒ the host emits its RESULT
        peer.pump() // the host RESULT ⇒ compared ⇒ confirmed
        host.pump() // the peer RESULT ⇒ compared ⇒ confirmed

        val result = host.uiState.value as DuelRoomUiState.Result
        assertEquals(DuelPlayer.B, result.winner)
        assertEquals(DuelReason.HIGHER_SCORE, result.reason)
        assertEquals(14L, result.ownPoints)
        assertEquals(16L, result.rivalPoints)
        assertEquals(1, result.ownLines)
        assertEquals(0, result.ownGems)
        assertTrue(result.confirmed)
        assertFalse(result.interrupted)
        assertNotNull(peer.confirmedResult)
        assertEquals(DuelPlayer.B, peer.confirmedResult!!.winner)
    }

    /**
     * T34 AC-5: once the canonical RESULT was resolved and emitted
     * but the peer's comparison has not arrived, the room publishes a
     * PROVISIONAL result: the resolved scores are visible right away
     * but never presented as confirmed until both fingerprints
     * compare (docs/DUELS.md «compare the canonical result before
     * presenting it as confirmed»). The confirmation then replaces it
     * with the checked state.
     */
    @Test
    fun provisionalResultBeforeConfirmationIsNotPresentedAsConfirmed() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val (host, peer) = runningRoom(hostEndpoint, peerEndpoint, countdown)

        // Both boards close: the host's pair (14) and the peer's
        // square (16).
        assertTrue(host.placeMove(0, 0, 6))
        assertNotNull(peer.playLocal(1, 0, 6))
        peer.sendFinish()

        // The host applies the rival's MOVE (both mirrored boards
        // closed), announces its own end and emits its RESULT. The
        // peer has not pumped yet: it still shows the waiting state.
        host.pump()

        val provisional = host.uiState.value as DuelRoomUiState.Result
        assertFalse("a provisional result is never confirmed", provisional.confirmed)
        assertFalse(provisional.interrupted)
        assertEquals(DuelPlayer.B, provisional.winner)
        assertEquals(DuelReason.HIGHER_SCORE, provisional.reason)
        assertEquals(14L, provisional.ownPoints)
        assertEquals(16L, provisional.rivalPoints)
        assertNull(
            "the peer has not pumped yet: no confirmed result on its side",
            peer.confirmedResult,
        )

        // The comparison arrives: both phones confirm the same
        // canonical result and the panel switches to the checked state.
        peer.pump()
        host.pump()

        val confirmedHost = host.uiState.value as DuelRoomUiState.Result
        val confirmedPeer = peer.confirmedResult
        assertTrue(confirmedHost.confirmed)
        assertNotNull(confirmedPeer)
        assertEquals(confirmedHost.winner, confirmedPeer!!.winner)
        assertEquals(DuelPlayer.B, confirmedHost.winner)
        assertEquals(14L, confirmedHost.ownPoints)
        assertEquals(16L, confirmedHost.rivalPoints)
    }

    @Test
    fun simultaneousDuplicateMovesDoNotDuplicatePoints() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val (host, peer) = runningRoom(hostEndpoint, peerEndpoint, countdown)

        // A valid, non-winning move: the pair at (2, 0).
        assertNotNull(peer.playLocal(0, 2, 0))
        val scored = peer.mirror().outcome(DuelPlayer.B).points
        assertTrue(scored > 0)
        host.pump() // the MOVE is applied on the host's mirror
        assertEquals(scored, (host.uiState.value as DuelRoomUiState.Running).rivalPoints)

        // A simultaneous duplicate: the peer resends seq 1 (its ACK
        // was lost). The mirror classifies it REPEATED — acknowledged,
        // never scored twice (AC-2, docs/DUELS.md «deduplicated»).
        peerEndpoint.write(rawFrame(DuelMessage.Move(DuelPlayer.B, "round-1", 1L, 0, 2, 0)))
        host.pump()
        assertEquals(1L, host.session!!.mirror().ack(DuelPlayer.B))
        assertEquals(scored, (host.uiState.value as DuelRoomUiState.Running).rivalPoints)

        // A future sequence parks: the prefix never advances over a
        // gap and no points arrive with it.
        peerEndpoint.write(rawFrame(DuelMessage.Move(DuelPlayer.B, "round-1", 3L, 1, 4, 0)))
        host.pump()
        assertEquals(scored, (host.uiState.value as DuelRoomUiState.Running).rivalPoints)
        assertEquals(2L..2L, host.session!!.mirror().pendingPrefix(DuelPlayer.B))

        // The missing seq 2 arrives: the gap fills and the prefix
        // advances to the verified total.
        assertNotNull(peer.playLocal(1, 4, 0))
        host.pump()
        val total = peer.mirror().outcome(DuelPlayer.B).points
        assertTrue(total > scored)
        assertEquals(total, (host.uiState.value as DuelRoomUiState.Running).rivalPoints)
        assertNull(host.session!!.mirror().pendingPrefix(DuelPlayer.B))
    }

    @Test
    fun invalidReleaseDoesNotEmitMove() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val (host, _) = runningRoom(hostEndpoint, peerEndpoint, countdown)

        // A valid square at (2, 0): the MOVE leaves the phone.
        assertTrue(host.placeMove(1, 2, 0))
        val afterValid = peerEndpoint.pendingBytes
        assertTrue(afterValid > 0)
        val scored = host.session!!.mirror().outcome(DuelPlayer.A).points
        assertTrue(scored > 0)

        // Invalid releases: an overlap, a placement off the board and
        // an unknown tray slot. None of them changes the state nor
        // emits a MOVE (AC-2: an invalid release never emits).
        assertFalse(host.placeMove(1, 3, 0)) // overlaps the square
        assertFalse(host.placeMove(0, 7, 7)) // off the board
        assertFalse(host.placeMove(9, 0, 0)) // no such tray slot
        assertEquals(afterValid, peerEndpoint.pendingBytes)
        assertEquals(scored, host.session!!.mirror().outcome(DuelPlayer.A).points)
        assertEquals(scored, (host.uiState.value as DuelRoomUiState.Running).ownPoints)
    }

    @Test
    fun interruptedRoomShowsUnconfirmedResult() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val (host, _) = runningRoom(hostEndpoint, peerEndpoint, countdown)

        // The own board solved; the rival keeps playing (AC-5).
        assertTrue(host.placeMove(0, 0, 6))
        assertTrue(host.uiState.value is DuelRoomUiState.WaitingForRival)

        // The peer vanishes before the confirmation: the room winds
        // down with an interrupted result — a pending result, never
        // an adjudication by silence (docs/DUELS.md; T34 AC-5).
        peerEndpoint.close()
        host.pump()

        val result = host.uiState.value as DuelRoomUiState.Result
        assertNull(result.winner)
        assertEquals(DuelOutcome.NO_VICTORY, result.outcome)
        assertEquals(DuelReason.INTERRUPTED, result.reason)
        assertFalse(result.confirmed)
        assertTrue(result.interrupted)
        assertTrue(result.offerRetry) // the room offers to recreate
        assertEquals(14L, result.ownPoints) // the mirrors hold what was verified
        assertEquals(0L, result.rivalPoints)
        assertEquals(1, result.ownLines)
        assertEquals(0, result.ownGems)
    }

    // ----------------------------------------------------------------
    // T35 (issue #35): recover the connection without losing or
    // repeating moves — the app lifecycle of decision D7 over the
    // injectable recovery seam (a fake clock and a manual ticker, the
    // DuelCountdown precedent).
    // ----------------------------------------------------------------

    @Test
    fun backgroundPausesTheRoomAndForegroundResumesIt() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val clock = FakeClock()
        val ticker = ManualRecoveryTicker()
        val (host, peer) = runningRoom(
            hostEndpoint, peerEndpoint, countdown,
            recoveryClock = clock, recoveryTicker = ticker,
        )

        // The inputs are live before the pause (the AC-7 baseline).
        assertTrue(host.placeMove(1, 2, 0))
        peer.pump() // the peer applies the move and acknowledges it
        host.pump() // the room consumes the peer's ACK (the pump runs
        // live in production; the test mirrors that cadence)
        val pointsBefore = host.session!!.mirror().outcome(DuelPlayer.A).points
        assertTrue(pointsBefore > 0)

        // The room goes to the background while the round runs: the
        // session pauses, the inputs are suspended and the room
        // publishes the recovery state (docs/DUELS.md «A prolonged
        // cut ... a 30 s recovery window»). No move is lost: the
        // score stays what was verified.
        host.onBackground()
        assertEquals(DuelRoomUiState.Recovering, host.uiState.value)
        assertEquals(DuelSessionPhase.LINK_PAUSED, host.session!!.phase)
        assertEquals(pointsBefore, host.session!!.mirror().outcome(DuelPlayer.A).points)

        // Pausing twice never double-pauses, and a move attempted
        // while paused never leaves the phone.
        host.onBackground()
        assertEquals(DuelSessionPhase.LINK_PAUSED, host.session!!.phase)
        assertFalse(host.placeMove(1, 2, 0))
        assertEquals(pointsBefore, host.session!!.mirror().outcome(DuelPlayer.A).points)

        // The room comes back: one RESUME per episode carries the acks,
        // the peer replies with its own RESUME and the room returns to
        // Running with the same points — nothing lost, nothing
        // repeated (the mirror classifies duplicate deliveries as
        // REPEATED; the :duel suite pins that classification).
        host.onForeground()
        assertEquals(1, peer.pump()) // the peer processes the RESUME and replies
        assertEquals(1, host.pump()) // the exchange completes: the room is running again
        assertEquals(DuelSessionPhase.PLAYING, host.session!!.phase)
        val running = host.uiState.value as DuelRoomUiState.Running
        assertEquals(pointsBefore, running.ownPoints)
    }

    @Test
    fun theRecoveryWindowExpiryInterruptsTheRoomWithoutAWinner() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val clock = FakeClock()
        val ticker = ManualRecoveryTicker()
        val (host, _) = runningRoom(
            hostEndpoint, peerEndpoint, countdown,
            recoveryClock = clock, recoveryTicker = ticker,
        )

        host.onBackground() // paused at t = 0 (the fake clock)
        assertEquals(DuelSessionPhase.LINK_PAUSED, host.session!!.phase)

        // Inside the recovery window the room stays paused: the tick
        // compares the injected clock against the 3 s / 10 s / 30 s
        // limits — no wall-clock dependency.
        clock.advance(29_000)
        ticker.tick()
        assertEquals(DuelRoomUiState.Recovering, host.uiState.value)
        assertEquals(DuelSessionPhase.LINK_PAUSED, host.session!!.phase)

        // The window expires: the session closes itself with the
        // interrupted result — no winner, retry offered, never an
        // adjudication by silence (AC-2; docs/DUELS.md «No winner.
        // Offer a retry»). The seat is never replaced: the result
        // carries the mirrors' verified content.
        clock.advance(1_000)
        ticker.tick()
        val result = host.uiState.value as DuelRoomUiState.Result
        assertNull(result.winner)
        assertEquals(DuelOutcome.NO_VICTORY, result.outcome)
        assertEquals(DuelReason.INTERRUPTED, result.reason)
        assertFalse(result.confirmed)
        assertTrue(result.interrupted)
        assertTrue(result.offerRetry)
        assertEquals(0L, result.ownPoints)
        assertEquals(0L, result.rivalPoints)
    }

    @Test
    fun rotationKeepsTheRoomAndItsRecoveryState() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val clock = FakeClock()
        val ticker = ManualRecoveryTicker()
        val (host, peer) = runningRoom(
            hostEndpoint, peerEndpoint, countdown,
            recoveryClock = clock, recoveryTicker = ticker,
        )
        val session = host.session!!
        assertEquals(1, ticker.startCount)

        // The room goes to the background: paused and recovering.
        host.onBackground()
        assertEquals(DuelRoomUiState.Recovering, host.uiState.value)

        // Rotation: the ViewModel survives the recreation — the same
        // session, the same ticker (started once, never restarted) and
        // the paused state are kept; nothing is re-created nor
        // re-negotiated (decision D7: rotation is not a close).
        assertEquals(session, host.session)
        assertEquals(1, ticker.startCount)
        assertEquals(DuelRoomUiState.Recovering, host.uiState.value)
        assertEquals(DuelSessionPhase.LINK_PAUSED, host.session!!.phase)

        // Coming back to the foreground requests the resync and the
        // room recovers — the same session, still the same room.
        host.onForeground()
        assertEquals(1, peer.pump()) // the peer processes the RESUME and replies
        host.pump()
        assertEquals(session, host.session)
        assertEquals(DuelSessionPhase.PLAYING, host.session!!.phase)
        assertTrue(host.uiState.value is DuelRoomUiState.Running)
    }

    @Test
    fun explicitCloseReleasesTheRecoveryTicker() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val clock = FakeClock()
        val ticker = ManualRecoveryTicker()
        val (host, _) = runningRoom(
            hostEndpoint, peerEndpoint, countdown,
            recoveryClock = clock, recoveryTicker = ticker,
        )
        assertEquals(1, ticker.startCount)

        // An explicit close keeps the T32/T33 release path: the room
        // closes and the recovery ticker dies with it (decision D7 —
        // a close is never a pause). The pre-room cleanup of
        // createRoom already cancelled the (not yet started) ticker
        // once, so the assertion is the delta per exit.
        val cancelsBefore = ticker.cancelCount
        assertEquals(1, cancelsBefore)
        host.cancel()
        assertEquals(cancelsBefore + 1, ticker.cancelCount)
        assertEquals(DuelRoomUiState.Closed, host.uiState.value)

        // Idempotent: a second exit never double-frees.
        host.cancel()
        assertEquals(cancelsBefore + 1, ticker.cancelCount)
    }

    @Test
    fun theRecoveryTickerStartsExactlyOncePerRoom() {
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val clock = FakeClock()
        val ticker = ManualRecoveryTicker()
        val (host, peer) = runningRoom(
            hostEndpoint, peerEndpoint, countdown,
            recoveryClock = clock, recoveryTicker = ticker,
        )
        assertEquals(1, ticker.startCount)

        // A pause episode inside the same room never restarts the
        // ticker: the recovery layer lives and dies with the room.
        host.onBackground()
        host.onForeground()
        peer.pump()
        host.pump()
        assertEquals(DuelSessionPhase.PLAYING, host.session!!.phase)
        assertEquals(1, ticker.startCount)
    }

    @Test
    fun duelResultDoesNotTouchT18Data() {
        // AC-3: the duel result changes no T18 data — the same save
        // documents, the same files on disk and the same campaign
        // progress before and after a confirmed duel result.
        val store = SynchronousSaveStore(DataStoreGameSaveStore(temporaryFolder.root))
        val dispatcher = TestDispatcher()
        val scope = newScope(dispatcher)
        val progressStore = CampaignProgressStore(realCampaign().levels.map { it.id })
        val game = GameViewModel(
            FixedSeedSource(0L),
            progressStore = progressStore,
            saveStore = store,
            scope = scope,
        )
        dispatcher.runCurrent() // the load reports Absent
        place(game, 0) // one accepted move in the free game
        dispatcher.runCurrent() // the writer drains: one document on disk
        assertEquals(SaveState.Saved(1L), game.saveState.value)

        val beforeLoad = runBlocking { store.load() }
        val beforeFiles = snapshotFiles()
        val beforeProgress = progressStore.progress.value

        // A confirmed duel result between two phones.
        val (hostEndpoint, peerEndpoint) = InMemoryDuelChannel.createPair()
        val countdown = ManualCountdown()
        val (host, peer) = runningRoom(hostEndpoint, peerEndpoint, countdown)
        assertTrue(host.placeMove(0, 0, 6))
        peer.pump() // the host MOVE ⇒ the peer mirror closes
        assertNotNull(peer.playLocal(1, 0, 6)) // the peer square ⇒ 16
        peer.sendFinish()
        host.pump() // the rival MOVE ⇒ the FINISH gate opens ⇒ RESULT
        peer.pump() // the host FINISH ⇒ RESULT
        host.pump() // the peer RESULT ⇒ compared ⇒ confirmed
        peer.pump() // the host RESULT ⇒ compared ⇒ confirmed
        assertTrue((host.uiState.value as DuelRoomUiState.Result).confirmed)

        // The duel changed nothing of the T18 data.
        assertEquals(beforeLoad, runBlocking { store.load() })
        assertEquals(beforeFiles, snapshotFiles())
        assertEquals(beforeProgress, progressStore.progress.value)
        assertEquals(SaveState.Saved(1L), game.saveState.value)
    }

    // ----------------------------------------------------------------
    // Helpers (the patterns of the `:duel` suite, duplicated here).
    // ----------------------------------------------------------------

    private fun room(
        endpoint: InMemoryDuelChannel,
        countdown: DuelCountdown = ManualCountdown(),
        roundId: String = "round-1",
        recoveryClock: DuelClock? = null,
        recoveryTicker: DuelRecoveryTicker? = null,
    ): DuelRoomViewModel = DuelRoomViewModel(
        channelSource = DuelChannelSource { endpoint },
        campaign = realCampaign(),
        countdown = countdown,
        roundIdProvider = { roundId },
        recoveryClock = recoveryClock,
        recoveryTicker = recoveryTicker,
    )

    /** Writes the joiner's raw HELLO(v1) from the joiner's endpoint. */
    private fun joinerHello(joinerEndpoint: InMemoryDuelChannel) {
        joinerEndpoint.write(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)))
    }

    /** One protocol message as a framed payload (the T31 test pattern). */
    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))

    /** Reads and decodes everything buffered in [endpoint] (test pattern). */
    private fun drain(endpoint: InMemoryDuelChannel): List<DuelMessage> {
        val messages = mutableListOf<DuelMessage>()
        val codec = DuelFrameCodec()
        while (true) {
            val chunk = endpoint.read(
                DuelFrameCodec.MAX_FRAME_BYTES + DuelFrameCodec.LENGTH_PREFIX_BYTES,
            ) ?: break
            if (chunk.isEmpty()) break
            messages.addAll(codec.feed(chunk).map { DuelMessageCodec.decode(it) })
        }
        return messages
    }

    /**
     * Drives one room to the running play state: the host VM created,
     * the raw peer session negotiated to PLAYING and the countdown
     * finished (the T31/T32 protocol pattern, duplicated here).
     *
     * @return the host room ViewModel and its raw peer session.
     */
    private fun runningRoom(
        hostEndpoint: InMemoryDuelChannel,
        peerEndpoint: InMemoryDuelChannel,
        countdown: ManualCountdown,
        recoveryClock: DuelClock? = null,
        recoveryTicker: DuelRecoveryTicker? = null,
    ): Pair<DuelRoomViewModel, DuelSession> {
        val host = room(
            hostEndpoint, countdown,
            recoveryClock = recoveryClock, recoveryTicker = recoveryTicker,
        )
        val peer = DuelSession(
            spec = ChallengeSpec.of(realCampaign(), realLevel(realCampaign(), "L01"), "round-1"),
            localPlayer = DuelPlayer.B,
            channel = peerEndpoint,
        )
        host.createRoom("L01")
        peer.sendHello()
        host.pump() // HELLO ⇒ ACCEPT + PROPOSING
        peer.pump() // ACCEPT ⇒ PROPOSING
        host.propose() // the immutable OFFER of L01
        peer.pump() // OFFER ⇒ PROPOSING + the automatic READY
        host.pump() // READY ⇒ PLAYING + the single START
        peer.pump() // START ⇒ PLAYING
        countdown.finish()
        assertTrue(host.uiState.value is DuelRoomUiState.Running)
        return host to peer
    }

    /** The file tree under the temporary folder: path ⇒ hex bytes. */
    private fun snapshotFiles(): Map<String, String> =
        temporaryFolder.root.walkTopDown()
            .filter { it.isFile }
            .associate { file ->
                file.relativeTo(temporaryFolder.root).path to
                    file.readBytes().joinToString("") { "%02x".format(it) }
            }

    /**
     * Plays tray slot [slot] through the ViewModel at the first anchor
     * the pure engine accepts (the scan the serializer tests use): the
     * probe guarantees the submit is accepted without hardcoding
     * anchors (duplicated from the T18 suite — AGENTS.md «Respect
     * others' changes»). */
    private fun place(viewModel: GameViewModel, slot: Int) {
        val state = viewModel.state.value
        for (row in 0 until Board.SIZE) {
            for (column in 0 until Board.SIZE) {
                val probe = play(
                    state,
                    PlayAction(state.deal.seed, state.turn, slot, Anchor(row, column)),
                )
                if (probe is PlayResult.Accepted) {
                    val result = viewModel.submit(
                        GameIntent.Place(slot = slot, anchor = Anchor(row, column)),
                    )
                    assertTrue(
                        "the accepted probe must be accepted by the ViewModel",
                        result is PlayResult.Accepted,
                    )
                    return
                }
            }
        }
        throw AssertionError("no accepted move for slot $slot")
    }

    /**
     * Deterministic dispatcher (the T18 pattern): every coroutine
     * resumption is queued and only runs inside [runCurrent]. */
    private class TestDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.add(block)
        }

        fun runCurrent() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }

    /**
     * The fake recovery clock of the T35 tests (issue #35, decision
     * D1): the tests advance time explicitly — no wall-clock
     * dependency, the repo norm of deterministic dispatchers.
     */
    private class FakeClock : DuelClock {

        var current = 0L
            private set

        override fun nowMillis(): Long = current

        fun advance(millis: Long) {
            current += millis
        }
    }

    /**
     * The manual recovery ticker of the T35 tests (issue #35,
     * decision D7): the tests drive the ticks — the production ticker
     * is a coroutine on the ViewModel scope and would need wall-clock
     * time (the DuelCountdown precedent).
     */
    private class ManualRecoveryTicker : DuelRecoveryTicker {

        var startCount = 0
            private set

        var cancelCount = 0
            private set

        private var onTick: (() -> Unit)? = null

        override fun start(onTick: () -> Unit) {
            startCount++
            this.onTick = onTick
        }

        override fun cancel() {
            cancelCount++
            onTick = null
        }

        fun tick() {
            onTick?.invoke()
        }
    }

    /** Fixed seed source (the T08 AC-3 convention): seed 0, counted. */
    private class FixedSeedSource(private val seed: Long) : SeedSource {
        var requestCount = 0
            private set

        override fun nextSeed(): Long {
            requestCount++
            return seed
        }
    }

    /** The real store made synchronous for the tests (the T18 pattern). */
    private class SynchronousSaveStore(
        private val delegate: DataStoreGameSaveStore,
    ) : GameSaveStore {
        override suspend fun save(document: SaveDocument): SaveOutcome =
            runBlocking { delegate.save(document) }

        override suspend fun load(): LoadResult = runBlocking { delegate.load() }
    }

    /** A fresh deterministic scope for one ViewModel. */
    private fun newScope(dispatcher: TestDispatcher): CoroutineScope =
        CoroutineScope(dispatcher + Job())

    /** Parses the real content/campaign.json; fails the test when invalid. */
    private fun realCampaign(): Campaign {
        val result = parseCampaign(contentFileText("content/campaign.json"))
        check(result is CampaignLoadResult.Success) { "expected Success but got $result" }
        return result.campaign
    }

    /** The level [id] of the real campaign (L01–L24). */
    private fun realLevel(campaign: Campaign, id: String): CampaignLevel =
        campaign.levels.firstOrNull { it.id == id }
            ?: error("level $id not found in the real campaign")

    /**
     * Reads [relativePath] under the repository root by walking up
     * from the working directory (Gradle runs the `:app` tests with
     * `app/` as the working directory). Duplicates the pattern of the
     * `:duel` suite instead of modifying merged code.
     */
    private fun contentFileText(relativePath: String): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw AssertionError("$relativePath not found from ${System.getProperty("user.dir")}")
    }

    /**
     * The manual countdown of the tests (decision D6): records the
     * start and lets the test drive the seconds — no wall-clock
     * dependency, the repo norm of deterministic dispatchers.
     */
    private class ManualCountdown : DuelCountdown {

        var startCount = 0
            private set

        private var onTick: ((Int) -> Unit)? = null
        private var onFinished: (() -> Unit)? = null

        override fun start(onTick: (Int) -> Unit, onFinished: () -> Unit) {
            startCount++
            this.onTick = onTick
            this.onFinished = onFinished
        }

        override fun cancel() {
            onTick = null
            onFinished = null
        }

        fun tick(seconds: Int) {
            onTick?.invoke(seconds)
        }

        fun finish() {
            onFinished?.invoke()
        }
    }
}