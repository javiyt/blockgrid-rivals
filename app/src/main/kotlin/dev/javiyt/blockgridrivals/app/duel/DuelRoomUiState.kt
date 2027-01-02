package dev.javiyt.blockgridrivals.app.duel

import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPeer
import dev.javiyt.blockgridrivals.duel.DuelOutcome
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelReason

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
 *
 * T34 (docs/tasks/T34.md) turns [Running] into a data class carrying
 * the derived play data and adds [WaitingForRival] and [Result]:
 * every score value is computed from the verified mirrors, never from
 * anything a peer sends (docs/DUELS.md: «without trusting sent
 * points»), and a new snapshot on every mirror change is what
 * recomposes the scores (a `StateFlow` drops equal values).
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
     * The simultaneous round is in play (T34, docs/tasks/T34.md):
     * the own board is interactive and the scores are derived from
     * the verified mirrors — [ownPoints] from the own board,
     * [rivalPoints] from the mirrored rival board (the phone never
     * sees the rival's live board). The lines and gems are the
     * campaign goals of each board. The values change with every
     * accepted action, which is what recomposes the panel (a
     * `StateFlow` drops equal snapshots).
     */
    data class Running(
        val ownPoints: Long,
        val ownLines: Int,
        val ownGems: Int,
        val rivalPoints: Long,
        val rivalLines: Int,
        val rivalGems: Int,
    ) : DuelRoomUiState

    /**
     * The own board finished and the rival keeps playing (docs/DUELS.md:
     * «Whoever finishes waits»; T34 AC-5): the own board freezes, the
     * events keep being processed and the scores keep being derived
     * from the mirrors. [finishPending] is true when the rival's
     * FINISH arrived while the own mirror had a gap — the result stays
     * pending, never adjudicated by silence.
     */
    data class WaitingForRival(
        val ownPoints: Long,
        val ownLines: Int,
        val ownGems: Int,
        val rivalPoints: Long,
        val rivalLines: Int,
        val rivalGems: Int,
        val finishPending: Boolean,
    ) : DuelRoomUiState

    /**
     * The link went silent (T35, issue #35): the room is paused,
     * the inputs suspended and the recovery window counting down
     * (docs/DUELS.md «A prolonged cut ... 30 s recovery window»). The
     * duel resumes when the connection recovers; if it does not, the
     * round ends on the interrupted result — never an adjudication by
     * silence.
     */
    data object Recovering : DuelRoomUiState

    /**
     * The result of the round (T34 AC-4/AC-5): the winner, the points
     * and the goals of both boards, the explanation of the outcome and
     * whether it is **confirmed** (both phones compared the same
     * canonical result — docs/DUELS.md «Verify the end of each board,
     * resolve the duel, and compare the canonical result before
     * presenting it as confirmed») or **interrupted** (the room
     * dropped before the confirmation: a pending result, never an
     * adjudication by silence). All values are derived from the
     * verified mirrors, from the local phone's perspective.
     */
    data class Result(
        val winner: DuelPlayer?,
        val outcome: DuelOutcome,
        val reason: DuelReason,
        val ownPoints: Long,
        val rivalPoints: Long,
        val ownLines: Int,
        val ownGems: Int,
        val rivalLines: Int,
        val rivalGems: Int,
        val confirmed: Boolean,
        val interrupted: Boolean,
        val offerRetry: Boolean,
    ) : DuelRoomUiState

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

    /**
     * The room was closed: cancel, exit, the peer went away (AC-7) or
     * the round wound down after its result. A room that drops during
     * the round publishes [Result] with [Result.interrupted] instead —
     * a pending result, never an adjudication by silence (T34 AC-5).
     */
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
     * way Home; [reason] is the machine-readable cause. The Bluetooth
     * transport of T36 publishes the same state with the reasons of
     * `BluetoothTransportReasons` (issue #36 AC-2).
     */
    data class ConnectionFailed(val reason: String) : DuelRoomUiState

    // ----------------------------------------------------------------
    // T36 (docs/tasks/T36.md, issue #36): the classic Bluetooth
    // connection states. Two phones **previously paired** in Android
    // settings play over secure RFCOMM with the fixed service UUID —
    // no scanning, no BLE, no silent pairing (out-of-scope clause).
    // Every failure reuses [ConnectionFailed] (AC-2: recoverable,
    // never a dead end).
    // ----------------------------------------------------------------

    /**
     * The paired-device picker (docs/tasks/T36.md point 1): only
     * devices already paired in the system appear; [empty] is true
     * when the list is empty and the panel explains how to pair from
     * Settings. [devices] are the paired names — in memory only, never
     * recorded (issue #36 point 3).
     */
    data class SelectingBluetoothDevice(
        val devices: List<String>,
        val empty: Boolean,
    ) : DuelRoomUiState

    /**
     * The host room is open over Bluetooth: the phone listens on the
     * fixed RFCOMM service and waits for one paired rival
     * (docs/tasks/T36.md point 2). [deviceName] is this phone's own
     * name, shown for the in-person pair comparison.
     */
    data class BluetoothHosting(val deviceName: String) : DuelRoomUiState

    /**
     * The joiner is connecting to the paired device [deviceName]
     * (docs/tasks/T36.md point 2: only already-linked devices, the
     * system secure link protects the connection).
     */
    data class BluetoothJoining(val deviceName: String) : DuelRoomUiState

    /**
     * The names of both phones are published for the **in-person**
     * pair comparison (docs/tasks/T36.md point 2: «verify the pair
     * chosen by both»). The app adds no certificates of its own — the
     * secure link is the system pairing (docs/DUELS.md); a rejection
     * or a timeout is a recoverable error (AC-2).
     *
     * @param selfName this phone's name.
     * @param peerName the rival phone's name.
     */
    data class BluetoothPairing(
        val selfName: String,
        val peerName: String,
    ) : DuelRoomUiState

    // ----------------------------------------------------------------
    // T37 (docs/tasks/T37.md, issue #37): the Wi-Fi Direct states.
    // The picker, the connecting state and the in-person fingerprint
    // comparison; every failure reuses [ConnectionFailed] (AC-2:
    // recoverable, never a dead end).
    // ----------------------------------------------------------------

    /**
     * The picker of nearby phones over Wi-Fi Direct (issue #37 point
     * 1): the system P2P discovery produced [devices]. An empty list
     * is a valid state — no phone is nearby **yet** — and the panel
     * keeps the way out, it is never an error (AC-2).
     */
    data class SelectingWifiP2pDevice(
        val devices: List<WifiP2pPeer>,
        val empty: Boolean,
    ) : DuelRoomUiState

    /**
     * The joiner is connecting to the phone [deviceName] through the
     * P2P group (issue #37 point 2): the group forms, the group
     * owner listens on the documented port and this seat dials the
     * negotiated `groupOwnerAddress` (docs/DUELS.md). The in-person
     * fingerprint comparison that follows reuses [VerifyingPairing].
     */
    data class WifiP2pConnecting(val deviceName: String) : DuelRoomUiState
}