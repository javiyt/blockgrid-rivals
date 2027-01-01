package dev.javiyt.blockgridrivals.app.duel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.javiyt.blockgridrivals.app.duel.lan.LanDuelChannel
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransport
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener
import dev.javiyt.blockgridrivals.app.duel.lan.ManualAddress
import dev.javiyt.blockgridrivals.app.duel.lan.RoomPairing
import dev.javiyt.blockgridrivals.duel.ChallengeSpec
import dev.javiyt.blockgridrivals.duel.DUEL_PROTOCOL_VERSION
import dev.javiyt.blockgridrivals.duel.DuelChannel
import dev.javiyt.blockgridrivals.duel.DuelFrameCodec
import dev.javiyt.blockgridrivals.duel.DuelMessage
import dev.javiyt.blockgridrivals.duel.DuelMessageCodec
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelSession
import dev.javiyt.blockgridrivals.duel.DuelSessionPhase
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The recoverable cause of a malformed manual address (T33, issue
 * #33, AC-2): the text is not a strict `ip:port`, so the room never
 * guesses an address — it reports the error and keeps the way out.
 */
internal const val REASON_INVALID_ADDRESS: String = "invalid-address"

/**
 * The local duel room of docs/tasks/T32.md (issue #32): it owns the
 * [DuelSession] and its channel, decodes the inbound stream and
 * publishes [DuelRoomUiState] as a `StateFlow`. The room lives here —
 * never in a composable — so it survives the recreation of the
 * Activity (AC-7); navigation only changes the route.
 *
 * Boundary with `:duel` (docs/tasks/T32.md out-of-scope clause: the
 * module is never modified from `:app`): the session stays a pure
 * phase machine driven through its public API
 * ([DuelSession.onMessage], [DuelSession.sendOffer],
 * [DuelSession.close]); this ViewModel replaces the read loop of
 * `DuelSession.pump()` with an equivalent synchronous loop over the
 * same public codec APIs because the room needs to **observe**
 * messages the session gates silently — a stale HELLO (room full,
 * D8), a version mismatch (AC-4) and a fingerprint change (AC-5) —
 * which `pump()` does not report. The loop is synchronous and
 * deterministic with the in-memory channel (decision D6); the real
 * transport (T33) will own the I/O waits off the main thread.
 *
 * The three-second pre-round countdown (D6) runs through the injected
 * [DuelCountdown]: production ticks on the ViewModel scope, the tests
 * inject a manual ticker. T34 (#34) owns placement; T35 owns the
 * recovery clock.
 *
 * T33 (docs/tasks/T33.md, issue #33) supplies the real transport: the
 * optional [lanTransport] seam (the [LanTransport] interface,
 * production: the NSD + TCP + TLS adapter). With a transport present,
 * [createRoom] opens the room over the LAN (NSD announcement plus the
 * manual `ip:port` path) and [joinRoom] browses for rooms; the
 * verified pairing of docs/DUELS.md publishes
 * [DuelRoomUiState.VerifyingPairing] and every failure is a
 * recoverable [DuelRoomUiState.ConnectionFailed] (AC-2). Without a
 * transport the T32 behaviour is untouched — the tests keep injecting
 * a [DuelChannelSource] with a simulated channel.
 *
 * Second-ViewModel precedent: [dev.javiyt.blockgridrivals.app.TutorialViewModel]
 * (constructor injection, its own Factory).
 */
class DuelRoomViewModel(
    private val channelSource: DuelChannelSource?,
    /** The T12 catalog: the room proposes levels from it (D4) and the joiner resolves the offered fingerprint against it (D5.3). */
    val campaign: Campaign,
    countdown: DuelCountdown? = null,
    private val roundIdProvider: () -> String = { UUID.randomUUID().toString() },
    /**
     * The LAN transport of T33 (#33): `null` keeps the T32 behaviour
     * (the simulated channel of the tests); production injects the
     * NSD + TCP + TLS adapter. The transport callbacks arrive on
     * transport threads — every room mutation runs under [roomLock].
     */
    private val lanTransport: LanTransport? = null,
) : ViewModel(), LanTransportListener {

    /** The countdown seam (D6): manual in tests, scope-based in production. */
    private val countdown: DuelCountdown = countdown ?: CoroutineDuelCountdown(viewModelScope)

    private val _uiState = MutableStateFlow<DuelRoomUiState>(DuelRoomUiState.Lobby)

    /** The room state consumed by the UI. */
    val uiState: StateFlow<DuelRoomUiState> = _uiState.asStateFlow()

    /**
     * True when the room runs over the LAN transport (T33, issue
     * #33). The screen drives the pump loop only for a LAN room; the
     * T32 tests keep the manual, deterministic pump (decision D6).
     */
    val lanBacked: Boolean = lanTransport != null

    /**
     * The live session, exposed for the board render (its immutable
     * spec feeds [DuelRoomScreen]) and for T34's handoff (decision
     * D7); `null` outside a room or before the joiner bootstrap.
     */
    var session: DuelSession? = null
        private set

    private var channel: DuelChannel? = null
    private var codec: DuelFrameCodec? = null
    private var joiner: DuelJoiner? = null
    private var pendingAccept: DuelMessage.Accept? = null
    private var activeSpec: ChallengeSpec? = null
    private var isHost = false
    private var pinned: DuelRoomUiState? = null
    private var started = false
    private var countdownActive = false
    private var countdownSeconds = DUEL_COUNTDOWN_SECONDS
    private var selfConfirmed = false
    private var peerConfirmed = false

    // T33 (issue #33): the LAN room state.

    /** Locks every room mutation: the UI thread and the transport threads. */
    private val roomLock = Any()

    /** True while a LAN room is open (hosting, discovering or pairing). */
    private var lanActive = false

    /** The pinned host proposal, held until the pairing delivers the channel. */
    private var pendingHostSpec: ChallengeSpec? = null

    init {
        lanTransport?.setListener(this)
    }

    // ----------------------------------------------------------------
    // Room actions.
    // ----------------------------------------------------------------

    /**
     * Creates the room as the host (creator, seat [DuelPlayer.A]) with
     * [levelId] of the T12 catalog: the level — and therefore the
     * proposal — is pinned at creation (decision D4; the in-room
     * proposal is immutable).
     *
     * With a [lanTransport] present (T33, issue #33) the room opens
     * over the LAN: the ephemeral port is bound, the NSD announcement
     * starts ([DuelRoomUiState.PreparingRoom] → [DuelRoomUiState.Hosting])
     * and the session is built when the verified pairing delivers the
     * channel. Without it, the T32 path opens the local channel of the
     * [DuelChannelSource].
     *
     * @return false when the level is unknown or no channel can serve
     *   the room; the state never changes on failure.
     */
    fun createRoom(levelId: String): Boolean {
        val level = campaign.levels.firstOrNull { it.id == levelId } ?: return false
        val transport = lanTransport
        if (transport != null) {
            synchronized(roomLock) {
                releaseRoom()
                pendingHostSpec = ChallengeSpec.of(campaign, level, roundIdProvider())
                lanActive = true
                publish(DuelRoomUiState.PreparingRoom)
            }
            transport.host()
            return true
        }
        val opened = channelSource?.openLocalChannel() ?: return false
        synchronized(roomLock) {
            releaseRoom()
            val spec = ChallengeSpec.of(campaign, level, roundIdProvider())
            session = DuelSession(spec = spec, localPlayer = DuelPlayer.A, channel = opened)
            activeSpec = spec
            channel = opened
            codec = DuelFrameCodec()
            joiner = null
            isHost = true
            pinned = null
            started = false
            countdownActive = false
            selfConfirmed = false
            peerConfirmed = false
            publish(DuelRoomUiState.WaitingForPeer)
        }
        return true
    }

    /**
     * Joins an open room as the joiner (seat [DuelPlayer.B]): writes
     * the raw HELLO(v1) and waits for the OFFER (bootstrap D5).
     *
     * With a [lanTransport] present (T33, issue #33) the joiner browses
     * for rooms ([DuelRoomUiState.Discovering]); the manual `ip:port`
     * path stays available through [joinRoomManually] — the path of
     * AC-3 when discovery is blocked. Without it, the T32 path opens
     * the local channel of the [DuelChannelSource].
     *
     * @return false when no channel can serve the room; the state never
     *   changes on failure.
     */
    fun joinRoom(): Boolean {
        val transport = lanTransport
        if (transport != null) {
            synchronized(roomLock) {
                releaseRoom()
                lanActive = true
                publish(DuelRoomUiState.Discovering(discoveryBlocked = false))
            }
            transport.discover()
            return true
        }
        val opened = channelSource?.openLocalChannel() ?: return false
        synchronized(roomLock) {
            releaseRoom()
            session = null
            activeSpec = null
            channel = opened
            codec = DuelFrameCodec()
            val duelJoiner = DuelJoiner(campaign)
            joiner = duelJoiner
            pendingAccept = null
            isHost = false
            pinned = null
            started = false
            countdownActive = false
            selfConfirmed = false
            peerConfirmed = false
            duelJoiner.open(opened)
            publish(DuelRoomUiState.Joining)
        }
        return true
    }

    /**
     * Joins the room at the manual `ip:port` of docs/tasks/T33.md
     * (issue #33, AC-3): the path that works when NSD discovery is
     * blocked but local connectivity is available.
     *
     * @return false when the text is not a strict `ip:port` — the
     *   room publishes the recoverable [DuelRoomUiState.ConnectionFailed]
     *   (AC-2: never a dead end) — or when no [lanTransport] is
     *   present; the state never changes on a false return.
     */
    fun joinRoomManually(text: String): Boolean {
        val address = ManualAddress.parse(text)
        if (address == null) {
            publish(DuelRoomUiState.ConnectionFailed(REASON_INVALID_ADDRESS))
            return false
        }
        val transport = lanTransport ?: return false
        synchronized(roomLock) {
            releaseRoom()
            lanActive = true
            publish(DuelRoomUiState.PreparingRoom)
        }
        transport.joinManual(address)
        return true
    }

    /**
     * Confirms the in-person pairing (docs/DUELS.md, issue #33): the
     * two seats compared the fingerprints of [DuelRoomUiState.VerifyingPairing]
     * and they match. The handshake continues on the transport thread;
     * the room publishes the channel or a recoverable error.
     */
    fun confirmPairing() {
        lanTransport?.confirmPairing()
    }

    /**
     * Rejects the in-person pairing (issue #33, AC-2): the attempt
     * winds down — the announcement stops and the room publishes the
     * recoverable [DuelRoomUiState.ConnectionFailed] — never a dead
     * end.
     */
    fun rejectPairing() {
        lanTransport?.rejectPairing()
        synchronized(roomLock) {
            if (!lanActive) return
            lanActive = false
            publish(DuelRoomUiState.ConnectionFailed(RoomPairing.REASON_PAIRING_REJECTED))
        }
    }

    // ----------------------------------------------------------------
    // T33 (issue #33): the LAN transport callbacks. They arrive on
    // transport threads; every room mutation runs under [roomLock] and
    // every failure is a recoverable error (AC-2: never a dead end).
    // ----------------------------------------------------------------

    override fun onHosting(manualAddress: String, selfFingerprint: String, discoveryBlocked: Boolean) {
        synchronized(roomLock) {
            if (!lanActive || pinned != null) return
            publish(
                DuelRoomUiState.Hosting(
                    manualAddress = manualAddress,
                    fingerprint = selfFingerprint,
                    discoveryBlocked = discoveryBlocked,
                ),
            )
        }
    }

    override fun onHostingFailed(reason: String) {
        failConnection(reason)
    }

    override fun onDiscovering() {
        synchronized(roomLock) {
            if (!lanActive || pinned != null) return
            if (_uiState.value !is DuelRoomUiState.Discovering) {
                publish(DuelRoomUiState.Discovering(discoveryBlocked = false))
            }
        }
    }

    override fun onDiscoveryBlocked() {
        synchronized(roomLock) {
            if (!lanActive || pinned != null) return
            // The manual path stays available (AC-3): the panel keeps
            // the `ip:port` field and explains that browsing found
            // nothing resolvable.
            if (_uiState.value is DuelRoomUiState.Discovering) {
                publish(DuelRoomUiState.Discovering(discoveryBlocked = true))
            }
        }
    }

    override fun onPairingReady(selfFingerprint: String, peerFingerprint: String) {
        synchronized(roomLock) {
            if (!lanActive || pinned != null) return
            publish(
                DuelRoomUiState.VerifyingPairing(
                    selfFingerprint = selfFingerprint,
                    peerFingerprint = peerFingerprint,
                ),
            )
        }
    }

    override fun onRoomChannel(channel: LanDuelChannel) {
        synchronized(roomLock) {
            if (!lanActive || pinned != null) {
                // The room ended while the pairing ran (exit, reject,
                // network loss): the channel is released, never opened.
                channel.close()
                return
            }
            val hostSpec = pendingHostSpec
            if (hostSpec != null) {
                // The host seat (A): the session is built with the
                // paired channel; the room waits for the rival HELLO.
                pendingHostSpec = null
                session = DuelSession(spec = hostSpec, localPlayer = DuelPlayer.A, channel = channel)
                activeSpec = hostSpec
                this.channel = channel
                codec = DuelFrameCodec()
                joiner = null
                isHost = true
                publish(DuelRoomUiState.WaitingForPeer)
            } else {
                // The joiner seat (B): the T32 bootstrap (D5) — the raw
                // HELLO(v1) is written through the paired channel and
                // the OFFER is awaited.
                session = null
                activeSpec = null
                this.channel = channel
                codec = DuelFrameCodec()
                val duelJoiner = DuelJoiner(campaign)
                joiner = duelJoiner
                pendingAccept = null
                isHost = false
                duelJoiner.open(channel)
                publish(DuelRoomUiState.Joining)
            }
        }
    }

    override fun onConnectionFailed(reason: String) {
        failConnection(reason)
    }

    override fun onConnectionLost(reason: String) {
        failConnection(reason)
    }

    /**
     * Ends a LAN room before the session existed with the recoverable
     * [DuelRoomUiState.ConnectionFailed] (AC-2) and releases the
     * transport: listener, NSD registration, sockets and watcher jobs
     * (docs/tasks/T33.md point 3).
     */
    private fun failConnection(reason: String) {
        val shouldFail = synchronized(roomLock) {
            if (!lanActive || pinned != null) false
            else {
                lanActive = false
                true
            }
        }
        if (!shouldFail) return
        lanTransport?.cancel()
        synchronized(roomLock) {
            publish(DuelRoomUiState.ConnectionFailed(reason))
        }
    }

    /**
     * The host proposes the pinned challenge (the only human gate of
     * v1, decision D3): only in the PROPOSING phase — the version was
     * validated with the ACCEPT — and only for the creator. Two rapid
     * calls send two OFFERs; the session's phase gates keep a single
     * START (AC-4, pinned by `doubleProposeSendsSingleStart`).
     */
    fun propose() {
        val current = session ?: return
        if (!isHost) return
        if (current.phase != DuelSessionPhase.PROPOSING) return
        current.sendOffer()
        syncState()
    }

    /**
     * Drains the room channel and routes every decoded message through
     * the session's phase gates (synchronous and deterministic, as
     * [DuelSession.pump] — but observable, see the class comment).
     *
     * @return the number of messages processed.
     */
    fun pump(): Int {
        synchronized(roomLock) {
            return pumpUnlocked()
        }
    }

    private fun pumpUnlocked(): Int {
        if (pinned != null) return 0 // terminal room: nothing more to route
        val currentChannel = channel ?: return 0
        val currentCodec = codec ?: return 0
        var processed = 0
        while (true) {
            val chunk = try {
                currentChannel.read(
                    DuelFrameCodec.MAX_FRAME_BYTES + DuelFrameCodec.LENGTH_PREFIX_BYTES,
                )
            } catch (e: Exception) {
                // A broken or canceled channel ends the room (docs/DUELS.md).
                failRoom("channel-error")
                return processed
            } ?: run {
                // End of stream: the peer closed. The room winds down.
                failRoom("peer-closed")
                return processed
            }
            if (chunk.isEmpty()) break // nothing buffered right now, stream open
            val payloads = try {
                currentCodec.feed(chunk)
            } catch (e: Exception) {
                // A framing violation invalidates the stream (docs/DUELS.md).
                failRoom("malformed-frame")
                return processed
            }
            for (payload in payloads) {
                val message = try {
                    DuelMessageCodec.decode(payload)
                } catch (e: Exception) {
                    failRoom("malformed-frame")
                    return processed
                }
                processed++
                route(message)
                if (pinned != null) return processed // terminal state: the room is over
            }
        }
        syncState()
        return processed
    }

    /**
     * Cancels the room (AC-3b): releases the channel and publishes the
     * cancellation state. Idempotent; the route change to Home is the
     * caller's job. With a LAN room open (T33), the transport is
     * cancelled too: the announcement stops — AC-3: «After closing,
     * the room stops being announced».
     */
    fun cancel() {
        exitRoom()
    }

    /**
     * Releases the room resources (AC-7): idempotent — a second exit
     * never double-frees. Called on the route exit and on
     * [onCleared]; a ViewModel without a room is a no-op, so the route
     * change effect never fabricates a cancellation state. A LAN room
     * (T33) releases its transport on the way out: listener, NSD
     * registration, sockets and watcher jobs (docs/tasks/T33.md
     * point 3).
     */
    fun exitRoom() {
        val hadRoom = synchronized(roomLock) {
            session != null || channel != null || joiner != null || lanActive
        }
        if (!hadRoom) return
        synchronized(roomLock) {
            lanActive = false
            releaseRoom()
        }
        lanTransport?.cancel()
        synchronized(roomLock) {
            pinned = DuelRoomUiState.Closed
            publish(DuelRoomUiState.Closed)
        }
    }

    /**
     * Leaves a terminal room (rejection or incompatibility) and returns
     * to the lobby for a fresh room (AC-5: «Create again»). A LAN room
     * (T33) releases its transport too: the room stops being announced
     * (AC-3).
     */
    fun recreate() {
        synchronized(roomLock) {
            lanActive = false
            releaseRoom()
            pinned = null
        }
        lanTransport?.cancel()
        synchronized(roomLock) {
            publish(DuelRoomUiState.Lobby)
        }
    }

    override fun onCleared() {
        // AC-7: the channel is released when the ViewModel dies; the
        // release is idempotent, a rotation never double-frees.
        exitRoom()
        super.onCleared()
    }

    // ----------------------------------------------------------------
    // Internals.
    // ----------------------------------------------------------------

    /** Routes one decoded message through the session gates and the room state. */
    private fun route(message: DuelMessage) {
        when (message) {
            is DuelMessage.Hello -> {
                val current = session ?: return
                val versionMismatch = message.protocolVersion != DUEL_PROTOCOL_VERSION
                val occupied = current.phase != DuelSessionPhase.NEGOTIATING
                // The session enforces the protocol: a version mismatch
                // is rejected and closed (never START, issue #31 AC-2);
                // a stale or duplicated HELLO is ignored.
                current.onMessage(message)
                when {
                    versionMismatch -> rejectRoom(
                        DuelRoomUiState.Incompatible("protocol-version-mismatch"),
                    )

                    // D8/AC-3a: a third participant is refused; the
                    // session ignored the stale HELLO and the channel
                    // stays untouched for the ongoing negotiation.
                    occupied -> {
                        pinned = DuelRoomUiState.RoomFull
                        publish(DuelRoomUiState.RoomFull)
                    }
                }
            }

            is DuelMessage.Accept -> {
                val current = session
                if (current == null) {
                    // Joiner bootstrap (D5.2): the session does not
                    // exist yet; the ACCEPT is retained — not dropped —
                    // and replayed when the OFFER builds the session,
                    // because the phase gates ignore an OFFER that
                    // arrives before the ACCEPT.
                    pendingAccept = message
                } else {
                    current.onMessage(message)
                }
            }

            is DuelMessage.Reject -> {
                session?.onMessage(message)
                val reason = message.reason
                rejectRoom(
                    if (reason == "protocol-version-mismatch") {
                        DuelRoomUiState.Incompatible(reason)
                    } else {
                        DuelRoomUiState.Rejected(reason)
                    },
                )
            }

            is DuelMessage.Offer -> {
                var current = session
                if (current == null) {
                    // Joiner bootstrap (D5.3/D5.4): build the session
                    // from the offered fingerprint; a level must match
                    // the local catalog, otherwise the catalog is
                    // outdated (AC-4 incompatibility).
                    val built = joiner?.sessionFor(channel ?: return, message)
                        ?: run {
                            rejectRoom(DuelRoomUiState.Incompatible("level-not-in-catalog"))
                            return
                        }
                    session = built
                    activeSpec = built.spec
                    pendingAccept?.let { built.onMessage(it) } // replay ⇒ PROPOSING
                    pendingAccept = null
                    current = built
                }
                val mismatch = message.fingerprint != current.spec.fingerprint
                current.onMessage(message)
                if (mismatch) {
                    // D4/AC-5: a content change after the first
                    // confirmation is rejected by the protocol before
                    // the room continues; the UI explains the rejection
                    // and offers re-creation.
                    rejectRoom(DuelRoomUiState.Rejected("fingerprint-mismatch"))
                    return
                }
                if (!isHost) {
                    // D3: the joiner confirms automatically on a
                    // matching offer (v1 behavior of onOffer).
                    selfConfirmed = true
                }
                syncState()
            }

            is DuelMessage.Ready -> {
                // The peer confirmed; the proposer auto-confirms in the
                // same step (DuelSession.onReady), so both seats are
                // confirmed once the host receives the first READY.
                peerConfirmed = true
                if (isHost) selfConfirmed = true
                session?.onMessage(message)
                syncState()
            }

            is DuelMessage.Start -> {
                // The single START of the round: the joiner's session
                // moves READY → PLAYING here (the host reached PLAYING
                // in its own onReady); [syncState] launches the
                // countdown on the transition.
                session?.onMessage(message)
            }

            is DuelMessage.Move, is DuelMessage.Ack, is DuelMessage.Finish,
            is DuelMessage.Result, is DuelMessage.ResultAck, is DuelMessage.Forfeit,
            is DuelMessage.Leave, is DuelMessage.Ping, is DuelMessage.Pong,
            is DuelMessage.Resume,
            -> {
                // T32 does not render remote play yet (decision D7):
                // the session keeps its mirror current for T34's
                // handoff; the UI stays minimal.
                session?.onMessage(message)
            }
        }
        syncState()
    }

    /** Derives the phase-driven room state and publishes it. */
    private fun syncState() {
        if (pinned != null) return
        val current = session
        if (current != null && current.phase == DuelSessionPhase.PLAYING && !started) {
            // AC-6: exactly one countdown per room. Both seats reach
            // PLAYING through the session gates — the host inside its
            // own onReady (which launches the single START), the
            // joiner inside onStart — so the transition itself is the
            // trigger, and the `started` gate keeps one countdown per
            // room (the session already guarantees a single START).
            started = true
            beginCountdown()
            return
        }
        publish(deriveState())
    }

    private fun deriveState(): DuelRoomUiState {
        val current = session
        if (current == null) {
            return if (channel != null) DuelRoomUiState.Joining else DuelRoomUiState.Lobby
        }
        val spec = activeSpec
        return when (current.phase) {
            DuelSessionPhase.NEGOTIATING -> DuelRoomUiState.WaitingForPeer

            DuelSessionPhase.PROPOSING, DuelSessionPhase.READY -> DuelRoomUiState.Confirming(
                levelId = spec?.level?.id.orEmpty(),
                goalLines = spec?.level?.goalLines ?: 0,
                goalGems = spec?.level?.goalGems ?: 0,
                // AC-4: the gate opens only for the host in PROPOSING
                // (the version was validated with the ACCEPT); the
                // joiner confirms automatically, without a button.
                proposeEnabled = isHost && current.phase == DuelSessionPhase.PROPOSING,
                selfConfirmed = selfConfirmed,
                peerConfirmed = peerConfirmed,
            )

            DuelSessionPhase.PLAYING ->
                if (countdownActive) {
                    DuelRoomUiState.Countdown(countdownSeconds)
                } else {
                    DuelRoomUiState.Running
                }

            DuelSessionPhase.CLOSING, DuelSessionPhase.CLOSED -> DuelRoomUiState.Closed
        }
    }

    /** Launches the three-second countdown once per room (AC-6). */
    private fun beginCountdown() {
        countdownSeconds = DUEL_COUNTDOWN_SECONDS
        countdownActive = true
        publish(DuelRoomUiState.Countdown(DUEL_COUNTDOWN_SECONDS))
        countdown.start(
            onTick = { seconds ->
                countdownSeconds = seconds
                publish(DuelRoomUiState.Countdown(seconds))
            },
            onFinished = {
                countdownActive = false
                publish(DuelRoomUiState.Running)
            },
        )
    }

    /**
     * Pins a terminal state and closes the channel. The session
     * reference stays observable (its phase is CLOSED after a protocol
     * rejection, and the spec keeps the unchanged content — the
     * «no PLAYING with changed content» evidence of AC-5); the full
     * release — dropping the references — happens on exit, on
     * re-creation and before the next room.
     */
    private fun rejectRoom(state: DuelRoomUiState) {
        pinned = state
        publish(state)
        // The session gates already closed the channel on a protocol
        // rejection (REJECT + close); closing again is idempotent and
        // covers the terminal states the session did not close itself
        // (an outdated catalog, a vanished peer).
        session?.close()
        channel?.close()
        // T33 (issue #33): a terminal room stops being announced —
        // AC-3: «After closing, the room stops being announced». The
        // cancel releases the listener, the NSD registration, the
        // sockets and the watcher; it is idempotent and never holds a
        // lock across a blocking call.
        lanTransport?.cancel()
    }

    /**
     * Ends the room on an I/O failure: a peer that vanished before the
     * round started is a rejection; one that vanished during play
     * winds the room down (T35 owns loss detection and recovery).
     */
    private fun failRoom(reason: String) {
        val current = session
        val negotiating =
            current == null || current.phase.ordinal < DuelSessionPhase.PLAYING.ordinal
        rejectRoom(
            if (negotiating) {
                DuelRoomUiState.Rejected(reason)
            } else {
                DuelRoomUiState.Closed
            },
        )
    }

    /** Releases every room resource; idempotent (close() guards). */
    private fun releaseRoom() {
        countdown.cancel()
        session?.close()
        channel?.close()
        session = null
        channel = null
        codec = null
        joiner = null
        pendingAccept = null
        activeSpec = null
        pendingHostSpec = null
        isHost = false
        started = false
        countdownActive = false
        selfConfirmed = false
        peerConfirmed = false
    }

    private fun publish(state: DuelRoomUiState) {
        _uiState.value = state
    }

    /**
     * Factory of the room ViewModel (the [GameViewModel] and
     * [TutorialViewModel] precedent). The countdown defaults to the
     * scope-based ticker; the tests construct the ViewModel directly
     * with a manual ticker. T33 (#33) supplies the LAN transport:
     * production injects the NSD + TCP + TLS adapter and no channel
     * source; the tests inject a [DuelChannelSource] with a simulated
     * channel and no transport (the T32 behaviour).
     */
    class Factory(
        private val channelSource: DuelChannelSource?,
        private val campaign: Campaign,
        private val roundIdProvider: () -> String = { UUID.randomUUID().toString() },
        private val lanTransport: LanTransport? = null,
    ) : ViewModelProvider.Factory {

        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(DuelRoomViewModel::class.java)) {
                "DuelRoomViewModel.Factory cannot create $modelClass"
            }
            return DuelRoomViewModel(
                channelSource = channelSource,
                campaign = campaign,
                roundIdProvider = roundIdProvider,
                lanTransport = lanTransport,
            ) as T
        }
    }
}