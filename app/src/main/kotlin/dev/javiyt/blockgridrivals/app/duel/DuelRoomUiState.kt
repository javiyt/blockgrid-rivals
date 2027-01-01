package dev.javiyt.blockgridrivals.app.duel

/**
 * The room states of docs/tasks/T32.md (issue #32, AC-2): the six
 * states of the issue — waiting, confirmation, rejection, room full,
 * incompatibility and cancellation — each with a test tag and a
 * resource text in [DuelRoomScreen], plus the bootstrap state the
 * joiner needs and the two play states the protocol already defines.
 *
 * The state is published by [DuelRoomViewModel] as a `StateFlow`; the
 * room lives in the ViewModel, never in a composable, so it survives
 * the recreation of the Activity (AC-7).
 */
sealed interface DuelRoomUiState {

    /**
     * Pre-room lobby: the level selector of the T12 catalog and the
     * Create/Join entries (the plan pins the screen's creation step;
     * the lobby state is the completion of the list below — without it
     * the screen has nothing to render before `createRoom`/`joinRoom`).
     */
    data object Lobby : DuelRoomUiState

    /** The host waits for the first HELLO (session phase NEGOTIATING). */
    data object WaitingForPeer : DuelRoomUiState

    /**
     * The joiner wrote the raw HELLO(v1) and waits for the OFFER
     * (bootstrap of decision D5: the session cannot exist before the
     * spec, and the fingerprint only arrives with the OFFER).
     */
    data object Joining : DuelRoomUiState

    /**
     * The proposal is visible. The host may propose only in the
     * PROPOSING phase (the version was validated with the ACCEPT —
     * AC-4); the joiner confirms automatically on a matching offer
     * (decision D3: no invented button). The goals come from the T12
     * catalog and both seats see them (AC-4).
     *
     * @param levelId the offered level of the immutable proposal.
     * @param goalLines the cumulative line goal of [levelId].
     * @param goalGems the cumulative gem goal of [levelId].
     * @param proposeEnabled true only for the host in PROPOSING.
     * @param selfConfirmed this seat confirmed the proposal.
     * @param peerConfirmed the rival seat confirmed the proposal.
     */
    data class Confirming(
        val levelId: String,
        val goalLines: Int,
        val goalGems: Int,
        val proposeEnabled: Boolean,
        val selfConfirmed: Boolean,
        val peerConfirmed: Boolean,
    ) : DuelRoomUiState

    /**
     * The three-second pre-round countdown after the single START
     * (docs/DUELS.md; AC-6). Nobody can place during it: the board is
     * rendered but every input is disabled (T34 owns placement).
     *
     * @param secondsLeft the seconds remaining, published by the
     *   injected [DuelCountdown] ticker.
     */
    data class Countdown(val secondsLeft: Int) : DuelRoomUiState

    /**
     * The round is running. T32 publishes a minimal state (decision
     * D7): the session stays accessible for T34's handoff, but remote
     * placements are not wired yet.
     */
    data object Running : DuelRoomUiState

    /**
     * A real incompatibility — a different protocol version or a level
     * missing from the local catalog. The screen explains how to
     * update (AC-4) and offers re-creation.
     *
     * @param reason the machine-readable cause carried for the detail.
     */
    data class Incompatible(val reason: String) : DuelRoomUiState

    /**
     * The room was rejected by the protocol or by the peer (for
     * example a content change after the first confirmation — AC-5).
     * The screen explains the rejection and offers re-creation.
     *
     * @param reason the machine-readable cause carried for the detail.
     */
    data class Rejected(val reason: String) : DuelRoomUiState

    /**
     * A third participant was refused (decision D8, AC-3a): a HELLO
     * arrived while the room was already past NEGOTIATING. The session
     * ignores the stale HELLO and the channel stays untouched; the
     * state exists also for the T33 transport.
     */
    data object RoomFull : DuelRoomUiState

    /** The room was closed: cancel, exit or the peer went away (AC-7). */
    data object Closed : DuelRoomUiState

    // ----------------------------------------------------------------
    // T33 (docs/tasks/T33.md, issue #33): the LAN connection states.
    // The room is opened over the local network (NSD discovery or a
    // manual `ip:port`), protected by the verified pairing of
    // docs/DUELS.md. Every failure is a **recoverable** error (AC-2):
    // [ConnectionFailed] always offers the way out, never a dead end.
    // ----------------------------------------------------------------

    /**
     * The host is preparing the room: the ephemeral port is being
     * bound and the NSD announcement started (docs/tasks/T33.md
     * point 1). [DuelRoomScreen] renders it until
     * [Hosting] or [ConnectionFailed] arrives.
     */
    data object PreparingRoom : DuelRoomUiState

    /**
     * The host room is open (docs/tasks/T33.md point 1): it listens
     * on [manualAddress] (`ip:port`) and presents the room
     * certificate [fingerprint] for the in-person pairing comparison
     * (docs/DUELS.md). [discoveryBlocked] is true when NSD could not
     * announce: the manual path still works — AC-3: «With discovery
     * blocked but local connectivity available the manual path
     * works».
     */
    data class Hosting(
        val manualAddress: String,
        val fingerprint: String,
        val discoveryBlocked: Boolean,
    ) : DuelRoomUiState

    /**
     * The joiner is browsing for rooms via NSD (docs/tasks/T33.md
     * point 1); the manual `ip:port` field stays available in the
     * panel — the path of AC-3 when discovery is blocked.
     * [discoveryBlocked] explains that browsing found nothing
     * resolvable and the manual address is the way in.
     */
    data class Discovering(val discoveryBlocked: Boolean) : DuelRoomUiState

    /**
     * The certificate exchange finished and both phones publish their
     * full SHA-256 fingerprints for the **in-person** comparison
     * (docs/DUELS.md: «verify in person the full fingerprints of both
     * certificates before sending game data and fix them for the
     * room»). The two seats confirm only when the fingerprints
     * match; a rejection or a timeout is a recoverable error (AC-2).
     *
     * @param selfFingerprint this phone's room certificate fingerprint.
     * @param peerFingerprint the rival phone's fingerprint.
     */
    data class VerifyingPairing(
        val selfFingerprint: String,
        val peerFingerprint: String,
    ) : DuelRoomUiState

    /**
     * The LAN connection failed before the session existed
     * (docs/tasks/T33.md AC-2: «denying local access, rejecting the
     * pairing or choosing an unavailable host leads to a recoverable
     * error, never a dead end»). The panel offers the retry and the
     * way Home; [reason] is the machine-readable cause.
     */
    data class ConnectionFailed(val reason: String) : DuelRoomUiState
}