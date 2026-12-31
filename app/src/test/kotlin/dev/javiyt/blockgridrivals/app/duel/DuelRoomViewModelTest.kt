package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.duel.ChallengeSpec
import dev.javiyt.blockgridrivals.duel.DUEL_PROTOCOL_VERSION
import dev.javiyt.blockgridrivals.duel.DuelFrameCodec
import dev.javiyt.blockgridrivals.duel.DuelMessage
import dev.javiyt.blockgridrivals.duel.DuelMessageCodec
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelSession
import dev.javiyt.blockgridrivals.duel.DuelSessionPhase
import dev.javiyt.blockgridrivals.duel.InMemoryDuelChannel
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertEquals(DuelRoomUiState.Running, host.uiState.value)
        assertEquals(1, countdown.startCount)
    }

    // ----------------------------------------------------------------
    // Helpers (the patterns of the `:duel` suite, duplicated here).
    // ----------------------------------------------------------------

    private fun room(
        endpoint: InMemoryDuelChannel,
        countdown: DuelCountdown = ManualCountdown(),
        roundId: String = "round-1",
    ): DuelRoomViewModel = DuelRoomViewModel(
        channelSource = DuelChannelSource { endpoint },
        campaign = realCampaign(),
        countdown = countdown,
        roundIdProvider = { roundId },
    )

    /** Writes the joiner's raw HELLO(v1) from the joiner's endpoint. */
    private fun joinerHello(joinerEndpoint: InMemoryDuelChannel) {
        joinerEndpoint.write(rawFrame(DuelMessage.Hello(DUEL_PROTOCOL_VERSION)))
    }

    /** One protocol message as a framed payload (the T31 test pattern). */
    private fun rawFrame(message: DuelMessage): ByteArray =
        DuelFrameCodec.encode(DuelMessageCodec.encode(message))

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