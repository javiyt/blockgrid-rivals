package dev.javiyt.blockgridrivals.app.duel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothDeviceList
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothTransport
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothTransportListener
import dev.javiyt.blockgridrivals.app.duel.channel.StreamDuelChannel
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPeer
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransport
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransportListener
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransportReasons
import dev.javiyt.blockgridrivals.app.duel.lan.LanDuelChannel
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransport
import dev.javiyt.blockgridrivals.app.duel.lan.LanTransportListener
import dev.javiyt.blockgridrivals.app.duel.lan.ManualAddress
import dev.javiyt.blockgridrivals.app.duel.lan.RoomPairing
import dev.javiyt.blockgridrivals.duel.ChallengeSpec
import dev.javiyt.blockgridrivals.duel.DUEL_PROTOCOL_VERSION
import dev.javiyt.blockgridrivals.duel.DuelChannel
import dev.javiyt.blockgridrivals.duel.DuelChannelOverflowException
import dev.javiyt.blockgridrivals.duel.DuelClock
import dev.javiyt.blockgridrivals.duel.DuelFrameCodec
import dev.javiyt.blockgridrivals.duel.DuelMessage
import dev.javiyt.blockgridrivals.duel.DuelMessageCodec
import dev.javiyt.blockgridrivals.duel.DuelPlayer
import dev.javiyt.blockgridrivals.duel.DuelRecoveryLimits
import dev.javiyt.blockgridrivals.duel.DuelReport
import dev.javiyt.blockgridrivals.duel.DuelResult
import dev.javiyt.blockgridrivals.duel.DuelSession
import dev.javiyt.blockgridrivals.duel.DuelSessionPhase
import dev.javiyt.blockgridrivals.duel.resolveDuel
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.EndReason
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
 * T36 (docs/tasks/T36.md, issue #36) adds the classic Bluetooth
 * transport: the optional [bluetoothTransport] seam (paired devices +
 * secure RFCOMM over the system link). [createRoomBluetooth] hosts the
 * room on the fixed service UUID, [joinRoomBluetooth] connects to one
 * paired device and [openBluetoothDevicePicker] lists them; the
 * in-person pair confirmation publishes [DuelRoomUiState.BluetoothPairing]
 * and the confirmed channel feeds the same [adoptRoomChannel] path.
 *
 * T37 (docs/tasks/T37.md, issue #37) adds the Wi-Fi Direct transport:
 * the optional [wifiP2pTransport] seam (`WifiP2pManager` + TCP over the
 * P2P group + the T33 verified pairing). [createRoomWifiP2p] and
 * [openWifiP2pDevicePicker] open the picker of nearby phones, [joinRoomWifiP2p]
 * requests the P2P connection with the chosen phone — the creator can
 * be the group owner **or** the group client (docs/DUELS.md) — and the
 * group owner listens on the documented port while the group client
 * dials the negotiated `groupOwnerAddress`.
 * and every failure reuses [DuelRoomUiState.ConnectionFailed] (AC-2).
 * The session is built in this ViewModel — never in the transport —
 * and the channel handed over is the same [dev.javiyt.blockgridrivals.
 * duel.DuelChannel] the LAN path uses (issue #36 point 2).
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
    /**
     * The T35 recovery clock (docs/tasks/T35.md decision D1/D7):
     * `null` keeps the pre-T35 behaviour (no heartbeats, no silence
     * detection, no recovery window); production injects a monotonic
     * `System.nanoTime()`-based adapter. The tests inject a fake
     * clock and a manual [DuelRecoveryTicker].
     */
    private val recoveryClock: DuelClock? = null,
    /**
     * The Bluetooth transport of T36 (#36): `null` keeps the LAN-only
     * behaviour (the T32/T33 tests keep compiling unchanged);
     * production injects the paired-devices + RFCOMM adapter. The
     * callbacks arrive on transport threads — every room mutation runs
     * under [roomLock].
     */
    private val bluetoothTransport: BluetoothTransport? = null,
    /**
     * The Wi-Fi Direct transport of T37 (#37): `null` keeps the
     * LAN/Bluetooth behaviour (the T32–T36 tests keep compiling
     * unchanged); production injects the `WifiP2pManager` + TCP + T33
     * TLS pairing adapter. The callbacks arrive on transport threads —
     * every room mutation runs under [roomLock].
     */
    private val wifiP2pTransport: WifiP2pTransport? = null,
    /** The 3 s / 10 s / 30 s recovery limits (only consulted with a clock). */
    private val recoveryLimits: DuelRecoveryLimits = DuelRecoveryLimits(),
    /** The injectable recovery ticker seam (D7); defaults to the scope-based ticker. */
    recoveryTicker: DuelRecoveryTicker? = null,
) : ViewModel(), LanTransportListener, BluetoothTransportListener, WifiP2pTransportListener {

    /** The countdown seam (D6): manual in tests, scope-based in production. */
    private val countdown: DuelCountdown = countdown ?: CoroutineDuelCountdown(viewModelScope)

    /**
     * The T35 recovery ticker (decision D7): the injected manual ticker
     * in tests, the scope-based one in production. Without a recovery
     * clock the room has no recovery layer and the ticker stays `null`
     * (the pre-T35 behaviour the existing tests pin).
     */
    private val recovery: DuelRecoveryTicker? =
        recoveryTicker ?: recoveryClock?.let { CoroutineDuelRecoveryTicker(viewModelScope) }

    private val _uiState = MutableStateFlow<DuelRoomUiState>(DuelRoomUiState.Lobby)

    /** The room state consumed by the UI. */
    val uiState: StateFlow<DuelRoomUiState> = _uiState.asStateFlow()

    /**
     * True when the room runs over the LAN transport (T33, issue
     * #33). The screen drives the pump loop only for a transport room;
     * the T32 tests keep the manual, deterministic pump (decision D6).
     */
    val lanBacked: Boolean = lanTransport != null

    /**
     * True when the Bluetooth transport of T36 (issue #36) is present:
     * the screen renders the transport selector and the pump loop
     * covers the Bluetooth rooms too.
     */
    val bluetoothBacked: Boolean = bluetoothTransport != null

    /**
     * True when the Wi-Fi Direct transport of T37 (issue #37) is
     * present: the screen renders the transport selector and the pump
     * loop covers the Wi-Fi Direct rooms too.
     */
    val wifiP2pBacked: Boolean = wifiP2pTransport != null

    /** True when any real transport is present (the pump-loop gate). */
    val transportBacked: Boolean get() = lanBacked || bluetoothBacked || wifiP2pBacked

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

    /**
     * T34: the own FINISH announcement was sent once. The announcement
     * waits for both boards to close (see [maybeSendFinishUnlocked])
     * and is never sent twice; the flag is released with the room.
     */
    private var finishSent = false

    // T33 (issue #33): the LAN room state.

    /** Locks every room mutation: the UI thread and the transport threads. */
    private val roomLock = Any()

    /** True while a LAN room is open (hosting, discovering or pairing). */
    private var lanActive = false

    /** True while a Bluetooth room is open (T36: hosting, joining or pairing). */
    private var bluetoothActive = false

    /** True while a Wi-Fi Direct room is open (T37: picker, hosting, joining or pairing). */
    private var wifiP2pActive = false

    /** The creator's pending Wi-Fi Direct level, held while the picker runs (T37). */
    private var pendingWifiP2pLevel: String? = null

    /** The pinned host proposal, held until the pairing delivers the channel. */
    private var pendingHostSpec: ChallengeSpec? = null

    init {
        lanTransport?.setListener(this)
        bluetoothTransport?.setListener(this)
        wifiP2pTransport?.setListener(this)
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
                bluetoothActive = false // the transports stay independent (issue #36)
                wifiP2pActive = false // the transports stay independent (issue #37)
                publish(DuelRoomUiState.PreparingRoom)
            }
            transport.host()
            return true
        }
        val opened = channelSource?.openLocalChannel() ?: return false
        synchronized(roomLock) {
            releaseRoom()
            val spec = ChallengeSpec.of(campaign, level, roundIdProvider())
            session = DuelSession(
                spec = spec,
                localPlayer = DuelPlayer.A,
                channel = opened,
                clock = recoveryClock,
                limits = recoveryLimits,
            )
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
                bluetoothActive = false // the transports stay independent (issue #36)
                wifiP2pActive = false // the transports stay independent (issue #37)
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
            bluetoothActive = false // the transports stay independent (issue #36)
            wifiP2pActive = false // the transports stay independent (issue #37)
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
        // T37 (issue #37): the shared VerifyingPairing panel serves
        // the Wi-Fi Direct rooms too — the gate of the active
        // transport is the one released (confirming an idle gate is a
        // no-op, the transport guards it).
        if (wifiP2pActive) confirmWifiP2pPairing()
    }

    /**
     * Rejects the in-person pairing (issue #33, AC-2): the attempt
     * winds down — the announcement stops and the room publishes the
     * recoverable [DuelRoomUiState.ConnectionFailed] — never a dead
     * end.
     */
    fun rejectPairing() {
        lanTransport?.rejectPairing()
        // T37 (issue #37): the Wi-Fi Direct rooms reject through their
        // own gate and publish their own recoverable reason.
        if (wifiP2pActive) {
            rejectWifiP2pPairing()
            return
        }
        synchronized(roomLock) {
            if (!lanActive) return
            lanActive = false
            publish(DuelRoomUiState.ConnectionFailed(RoomPairing.REASON_PAIRING_REJECTED))
        }
    }

    // ----------------------------------------------------------------
    // T36 (docs/tasks/T36.md, issue #36): the classic Bluetooth room.
    // Two phones **previously paired** in Android settings play over
    // secure RFCOMM with the fixed service UUID — no scanning, no BLE,
    // no silent pairing (out-of-scope clause). The session is built
    // here, never in the transport, and the channel is the same
    // [dev.javiyt.blockgridrivals.duel.DuelChannel] the LAN path uses.
    // ----------------------------------------------------------------

    /**
     * Lists the paired devices for the picker (issue #36 point 1):
     * publishes [DuelRoomUiState.SelectingBluetoothDevice] — with
     * [DuelRoomUiState.SelectingBluetoothDevice.empty] when no phone
     * is paired yet (the panel explains how to pair from Settings).
     * A blocked radio or a denied permission publishes the recoverable
     * [DuelRoomUiState.ConnectionFailed] (AC-2: never a dead end).
     *
     * @return true when the picker is reachable; false when no
     *   [bluetoothTransport] is present.
     */
    fun openBluetoothDevicePicker(): Boolean {
        val transport = bluetoothTransport ?: return false
        val list: BluetoothDeviceList = transport.pairedDevices()
        val blocked = list.blocked
        if (blocked != null) {
            synchronized(roomLock) {
                releaseRoom()
                bluetoothActive = false
                wifiP2pActive = false // the transports stay independent (issue #37)
                publish(DuelRoomUiState.ConnectionFailed(blocked))
            }
            return false
        }
        synchronized(roomLock) {
            releaseRoom()
            bluetoothActive = false
            wifiP2pActive = false // the transports stay independent (issue #37)
            publish(
                DuelRoomUiState.SelectingBluetoothDevice(
                    devices = list.devices,
                    empty = list.devices.isEmpty(),
                ),
            )
        }
        return true
    }

    /**
     * Hosts the room over Bluetooth (issue #36 point 2): the phone
     * listens on the fixed RFCOMM service and awaits one paired rival
     * ([DuelRoomUiState.BluetoothHosting]). The level — and therefore
     * the proposal — is pinned at creation (decision D4).
     *
     * @return false when the level is unknown or no
     *   [bluetoothTransport] is present; the state never changes on
     *   failure.
     */
    fun createRoomBluetooth(levelId: String): Boolean {
        val level = campaign.levels.firstOrNull { it.id == levelId } ?: return false
        val transport = bluetoothTransport ?: return false
        synchronized(roomLock) {
            releaseRoom()
            pendingHostSpec = ChallengeSpec.of(campaign, level, roundIdProvider())
            bluetoothActive = true
            lanActive = false // the transports stay independent (issue #36)
            wifiP2pActive = false // the transports stay independent (issue #37)
            publish(DuelRoomUiState.PreparingRoom)
        }
        transport.host()
        return true
    }

    /**
     * Joins the room of the paired device [deviceName] (issue #36
     * point 2: only already-linked devices; the system secure link
     * protects the connection). The joiner bootstrap (D5) runs over
     * the confirmed channel.
     *
     * @return false when no [bluetoothTransport] is present; the state
     *   never changes on failure.
     */
    fun joinRoomBluetooth(deviceName: String): Boolean {
        val transport = bluetoothTransport ?: return false
        synchronized(roomLock) {
            releaseRoom()
            bluetoothActive = true
            lanActive = false // the transports stay independent (issue #36)
            wifiP2pActive = false // the transports stay independent (issue #37)
            publish(DuelRoomUiState.BluetoothJoining(deviceName))
        }
        transport.join(deviceName)
        return true
    }

    /**
     * Confirms the in-person pair (issue #36 point 2): the two phones
     * compared the names of [DuelRoomUiState.BluetoothPairing] and
     * they are the ones paired in Settings. The handshake continues on
     * the transport thread; the room publishes the channel or a
     * recoverable error.
     */
    fun confirmBluetoothPairing() {
        bluetoothTransport?.confirmPairing()
    }

    /**
     * Rejects the in-person pair (issue #36, AC-2): the attempt winds
     * down — the sockets close and the room publishes the recoverable
     * [DuelRoomUiState.ConnectionFailed] — never a dead end.
     */
    fun rejectBluetoothPairing() {
        bluetoothTransport?.rejectPairing()
        synchronized(roomLock) {
            if (!bluetoothActive) return
            bluetoothActive = false
            publish(
                DuelRoomUiState.ConnectionFailed(
                    dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothTransportReasons.PAIRING_REJECTED,
                ),
            )
        }
    }

    /**
     * Offers the system activation of the radio (issue #36 point 1:
     * «check classic Bluetooth support and offer activation through the
     * system»; the app never toggles the radio itself).
     */
    fun requestBluetoothEnable(): Boolean = bluetoothTransport?.requestRadioEnable() ?: false

    /** Opens the system Bluetooth settings — the pairing explanation path. */
    fun openBluetoothSettings() {
        bluetoothTransport?.openRadioSettings()
    }

    // ----------------------------------------------------------------
    // T37 (docs/tasks/T37.md, issue #37): the Wi-Fi Direct room. Two
    // phones pick each other through the system P2P discovery; the
    // group forms and the **group owner** listens on the documented
    // port while the group client dials the negotiated
    // `groupOwnerAddress` (docs/DUELS.md). The logical room role
    // (creator/guest) is independent of the network seat (group
    // owner/client): the creator can be the group client. The pairing
    // is the T33 verified pairing over the TLS channel; the session is
    // built here, never in the transport.
    // ----------------------------------------------------------------

    /**
     * Opens the picker of nearby phones for the **guest** path (issue
     * #37 point 1): the system P2P discovery starts and the peers
     * arrive through [DuelRoomUiState.SelectingWifiP2pDevice] — with
     * [DuelRoomUiState.SelectingWifiP2pDevice.empty] when no phone is
     * nearby yet (an empty picker is a valid state, never an error —
     * AC-2). A missing feature, the radio off, a denied permission or
     * the location off publish the recoverable
     * [DuelRoomUiState.ConnectionFailed] (AC-2: never a dead end).
     *
     * @return true when the picker is reachable; false when no
     *   [wifiP2pTransport] is present.
     */
    fun openWifiP2pDevicePicker(): Boolean {
        val transport = wifiP2pTransport ?: return false
        val blocked = transport.discoverPeers()
        if (blocked != null) {
            synchronized(roomLock) {
                releaseRoom()
                wifiP2pActive = false
                publish(DuelRoomUiState.ConnectionFailed(blocked))
            }
            return false
        }
        synchronized(roomLock) {
            releaseRoom()
            pendingWifiP2pLevel = null // the guest path
            wifiP2pActive = true
            publish(
                DuelRoomUiState.SelectingWifiP2pDevice(
                    devices = emptyList(),
                    empty = true,
                ),
            )
        }
        return true
    }

    /**
     * Starts the **creator** path of a Wi-Fi Direct room (issue #37
     * point 2): pins [levelId] as the proposal (decision D4) and
     * opens the picker — the P2P connection is requested with the
     * phone chosen in the picker ([joinRoomWifiP2p]); the creator can
     * be the group owner **or** the group client (docs/DUELS.md).
     *
     * @return false when the level is unknown or no
     *   [wifiP2pTransport] is present; a guard that blocks the
     *   discovery publishes the recoverable
     *   [DuelRoomUiState.ConnectionFailed] (AC-2) and also returns
     *   false.
     */
    fun createRoomWifiP2p(levelId: String): Boolean {
        val level = campaign.levels.firstOrNull { it.id == levelId } ?: return false
        val transport = wifiP2pTransport ?: return false
        val blocked = transport.discoverPeers()
        if (blocked != null) {
            synchronized(roomLock) {
                releaseRoom()
                wifiP2pActive = false
                publish(DuelRoomUiState.ConnectionFailed(blocked))
            }
            return false
        }
        synchronized(roomLock) {
            releaseRoom()
            pendingWifiP2pLevel = levelId
            wifiP2pActive = true
            publish(
                DuelRoomUiState.SelectingWifiP2pDevice(
                    devices = emptyList(),
                    empty = true,
                ),
            )
        }
        return true
    }

    /**
     * The picker choice (issue #37 point 2): with a pinned creator
     * level the room is **created** as the creator — the P2P
     * connection is requested with [device] and the proposal was
     * pinned at creation (decision D4); without it the room of
     * [device] is **joined** as the guest. Either seat may end up as
     * the group owner: the negotiation decides, never the lobby role
     * (docs/DUELS.md: «The room creator and the owner of a Wi-Fi
     * Direct group can be different people.»).
     *
     * @return false when no [wifiP2pTransport] is present; the state
     *   never changes on failure.
     */
    fun joinRoomWifiP2p(device: WifiP2pPeer): Boolean {
        val transport = wifiP2pTransport ?: return false
        val levelId = pendingWifiP2pLevel
        if (levelId != null) {
            // The creator path: the level was pinned by
            // [createRoomWifiP2p]; request the P2P connection with
            // the chosen phone.
            val level = campaign.levels.firstOrNull { it.id == levelId } ?: return false
            synchronized(roomLock) {
                releaseRoom()
                pendingWifiP2pLevel = null
                pendingHostSpec = ChallengeSpec.of(campaign, level, roundIdProvider())
                wifiP2pActive = true
                lanActive = false // the transports stay independent (issue #37)
                bluetoothActive = false // the transports stay independent (issue #36)
                publish(DuelRoomUiState.PreparingRoom)
            }
            transport.stopDiscovering()
            transport.host(device)
            return true
        }
        // The guest path: await the group the invited peer forms.
        synchronized(roomLock) {
            releaseRoom()
            wifiP2pActive = true
            lanActive = false // the transports stay independent (issue #37)
            bluetoothActive = false // the transports stay independent (issue #36)
            publish(DuelRoomUiState.WifiP2pConnecting(device.deviceName))
        }
        transport.stopDiscovering()
        transport.join(device)
        return true
    }

    /**
     * Confirms the in-person pair (issue #37 point 2): the two phones
     * compared the fingerprints of [DuelRoomUiState.VerifyingPairing]
     * (the T33 verified pairing over the P2P group link). The
     * handshake continues on the transport thread; the room publishes
     * the channel or a recoverable error.
     */
    fun confirmWifiP2pPairing() {
        wifiP2pTransport?.confirmPairing()
    }

    /**
     * Rejects the in-person pair (issue #37, AC-2): the attempt winds
     * down — the group the app formed or joined is removed and the
     * sockets close — and the room publishes the recoverable
     * [DuelRoomUiState.ConnectionFailed] — never a dead end.
     */
    fun rejectWifiP2pPairing() {
        wifiP2pTransport?.rejectPairing()
        synchronized(roomLock) {
            if (!wifiP2pActive) return
            wifiP2pActive = false
            publish(DuelRoomUiState.ConnectionFailed(WifiP2pTransportReasons.PAIRING_REJECTED))
        }
    }

    /** Opens the system Wi-Fi settings — the radio-off recovery path (AC-2). */
    fun openWifiP2pSettings() {
        wifiP2pTransport?.openWifiSettings()
    }

    // ----------------------------------------------------------------
    // T35 (issue #35, decision D7): the app lifecycle of the recovery.
    // Rotation never touches the room (the ViewModel survives the
    // recreation and the session keeps its state); an explicit close
    // keeps the T32/T33 release path; only the background pause and
    // the foreground resume hook the recovery layer.
    // ----------------------------------------------------------------

    /**
     * The room goes to the background while the round runs: the
     * session pauses ([DuelSessionPhase.LINK_PAUSED]), the inputs are
     * suspended and the recovery window counts down. No-op outside a
     * running round; pausing twice never double-pauses.
     */
    fun onBackground() {
        synchronized(roomLock) {
            session?.takeIf { it.phase == DuelSessionPhase.PLAYING }?.pauseForBackground()
            syncState()
        }
    }

    /**
     * The room comes back to the foreground: a paused session requests
     * the resync ([DuelSession.resumeLink]); the room returns to
     * [DuelRoomUiState.Running] when the RESUME exchange completes.
     * No-op outside a paused room.
     */
    fun onForeground() {
        synchronized(roomLock) {
            session?.takeIf { it.phase == DuelSessionPhase.LINK_PAUSED }?.resumeLink()
            syncState()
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
            adoptRoomChannel(channel)
        }
    }

    override fun onConnectionFailed(reason: String) {
        failConnection(reason)
    }

    override fun onConnectionLost(reason: String) {
        failConnection(reason)
    }

    // ----------------------------------------------------------------
    // T36 (issue #36): the Bluetooth transport callbacks. They arrive
    // on transport threads; every room mutation runs under [roomLock]
    // and every failure is a recoverable error (AC-2: never a dead
    // end). The method names stay disjoint from the LAN listener's so
    // both interfaces coexist in this class.
    // ----------------------------------------------------------------

    override fun onBluetoothHosting(deviceName: String) {
        synchronized(roomLock) {
            if (!bluetoothActive || pinned != null) return
            publish(DuelRoomUiState.BluetoothHosting(deviceName))
        }
    }

    override fun onBluetoothJoining(deviceName: String) {
        synchronized(roomLock) {
            if (!bluetoothActive || pinned != null) return
            if (_uiState.value !is DuelRoomUiState.BluetoothJoining) {
                publish(DuelRoomUiState.BluetoothJoining(deviceName))
            }
        }
    }

    override fun onBluetoothPairingReady(selfName: String, peerName: String) {
        synchronized(roomLock) {
            if (!bluetoothActive || pinned != null) return
            publish(DuelRoomUiState.BluetoothPairing(selfName, peerName))
        }
    }

    override fun onBluetoothRoomChannel(channel: StreamDuelChannel) {
        synchronized(roomLock) {
            if (!bluetoothActive || pinned != null) {
                // The room ended while the pairing ran (exit, reject):
                // the channel is released, never opened (AC-3).
                channel.close()
                return
            }
            adoptRoomChannel(channel)
        }
    }

    override fun onBluetoothFailed(reason: String) {
        failBluetoothConnection(reason)
    }

    // ----------------------------------------------------------------
    // T37 (issue #37): the Wi-Fi Direct transport callbacks. They
    // arrive on transport threads; every room mutation runs under
    // [roomLock] and every failure is a recoverable error (AC-2: never
    // a dead end). The method names stay disjoint from the LAN and
    // Bluetooth listeners' so all three interfaces coexist in this
    // class.
    // ----------------------------------------------------------------

    override fun onWifiP2pPeers(devices: List<WifiP2pPeer>) {
        synchronized(roomLock) {
            if (!wifiP2pActive || pinned != null) return
            // The peers only refresh the picker while it is open; a
            // stale discovery never resurrects a closed room.
            if (_uiState.value !is DuelRoomUiState.SelectingWifiP2pDevice) return
            publish(
                DuelRoomUiState.SelectingWifiP2pDevice(
                    devices = devices,
                    empty = devices.isEmpty(),
                ),
            )
        }
    }

    override fun onWifiP2pPairingReady(selfFingerprint: String, peerFingerprint: String) {
        synchronized(roomLock) {
            if (!wifiP2pActive || pinned != null) return
            publish(
                DuelRoomUiState.VerifyingPairing(
                    selfFingerprint = selfFingerprint,
                    peerFingerprint = peerFingerprint,
                ),
            )
        }
    }

    override fun onWifiP2pRoomChannel(channel: StreamDuelChannel) {
        synchronized(roomLock) {
            if (!wifiP2pActive || pinned != null) {
                // The room ended while the pairing ran (exit, reject):
                // the channel is released, never opened (AC-3).
                channel.close()
                return
            }
            adoptRoomChannel(channel)
        }
    }

    override fun onWifiP2pFailed(reason: String) {
        failWifiP2pConnection(reason)
    }

    /**
     * Builds the session over a confirmed channel — the LAN and the
     * Bluetooth transports share this path (issue #36 point 2: one
     * room implementation, two transports). The host seat (A) keeps
     * its pinned proposal; the joiner seat (B) runs the T32 bootstrap
     * (D5) over the channel.
     */
    private fun adoptRoomChannel(channel: DuelChannel) {
        val hostSpec = pendingHostSpec
        if (hostSpec != null) {
            // The host seat (A): the session is built with the
            // paired channel; the room waits for the rival HELLO.
            pendingHostSpec = null
            session = DuelSession(
                spec = hostSpec,
                localPlayer = DuelPlayer.A,
                channel = channel,
                clock = recoveryClock,
                limits = recoveryLimits,
            )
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
        cancelTransports()
        synchronized(roomLock) {
            publish(DuelRoomUiState.ConnectionFailed(reason))
        }
    }

    /**
     * Ends a Bluetooth room before the session existed with the
     * recoverable [DuelRoomUiState.ConnectionFailed] (issue #36 AC-2)
     * and releases the transport: the RFCOMM sockets and the name gate
     * close. A Bluetooth failure never touches the LAN path (issue
     * #36: the transports stay independent).
     */
    private fun failBluetoothConnection(reason: String) {
        val shouldFail = synchronized(roomLock) {
            if (!bluetoothActive || pinned != null) false
            else {
                bluetoothActive = false
                true
            }
        }
        if (!shouldFail) return
        cancelTransports()
        synchronized(roomLock) {
            publish(DuelRoomUiState.ConnectionFailed(reason))
        }
    }

    /**
     * Ends a Wi-Fi Direct room before the session existed with the
     * recoverable [DuelRoomUiState.ConnectionFailed] (issue #37 AC-2)
     * and releases the transport: the P2P group the app formed or
     * joined is removed and the sockets close. A Wi-Fi Direct failure
     * never touches the LAN or Bluetooth paths (the transports stay
     * independent).
     */
    private fun failWifiP2pConnection(reason: String) {
        val shouldFail = synchronized(roomLock) {
            if (!wifiP2pActive || pinned != null) false
            else {
                wifiP2pActive = false
                true
            }
        }
        if (!shouldFail) return
        cancelTransports()
        synchronized(roomLock) {
            publish(DuelRoomUiState.ConnectionFailed(reason))
        }
    }

    /**
     * Cancels every transport the room may hold (LAN, Bluetooth and
     * Wi-Fi Direct): idempotent, restartable and never holds a lock
     * across a blocking call (the transport owns the cancellation).
     */
    private fun cancelTransports() {
        lanTransport?.cancel()
        bluetoothTransport?.cancel()
        wifiP2pTransport?.cancel()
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
            session != null || channel != null || joiner != null ||
                lanActive || bluetoothActive || wifiP2pActive
        }
        if (!hadRoom) return
        synchronized(roomLock) {
            lanActive = false
            bluetoothActive = false
            wifiP2pActive = false
            releaseRoom()
        }
        cancelTransports()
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
            bluetoothActive = false
            wifiP2pActive = false
            releaseRoom()
            pinned = null
        }
        cancelTransports()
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
                    val built = joiner?.sessionFor(
                        channel = channel ?: return,
                        offer = message,
                        clock = recoveryClock,
                        limits = recoveryLimits,
                    )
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

            is DuelMessage.Move -> {
                // T34 (docs/tasks/T34.md): the rival's action is applied
                // to the mirror and validated there — the points come
                // from the engine, never from the sent message
                // (docs/DUELS.md: «without trusting sent points»). A
                // duplicate or a future sequence is classified by
                // [dev.javiyt.blockgridrivals.duel.DuelMirror] without
                // touching the score. The FINISH announcement waits for
                // both boards to close — this message may have closed
                // the rival's mirrored board.
                session?.onMessage(message)
                maybeSendFinishUnlocked()
            }

            is DuelMessage.Ack, is DuelMessage.Finish,
            is DuelMessage.Result, is DuelMessage.ResultAck, is DuelMessage.Forfeit,
            is DuelMessage.Leave,
            -> {
                // The session keeps its mirror current and routes the
                // close flow (FINISH/RESULT/RESULT_ACK: the canonical
                // result is compared before it is presented as
                // confirmed).
                session?.onMessage(message)
            }

            is DuelMessage.Ping, is DuelMessage.Pong, is DuelMessage.Resume -> {
                // T35 (issue #35): the recovery vocabulary — the
                // heartbeat answers the peer's PING and the RESUME
                // exchange resyncs the histories after a pause.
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
            // T35 (issue #35): the recovery ticker starts with the
            // round — the same once-per-room transition — and dies
            // with the room (releaseRoom).
            beginRecovery()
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
                } else if (current.resultEmitted && current.confirmedResult == null) {
                    // T34 AC-5: the canonical result was resolved and
                    // emitted, but the peer's comparison has not
                    // arrived — a PROVISIONAL result, marked pending
                    // and never presented as confirmed (docs/DUELS.md:
                    // «compare the canonical result before presenting
                    // it as confirmed»). Both mirrored boards are
                    // closed at this point (a FINISH is emitted only
                    // when each board ended), so this resolution is
                    // the same one the emitted RESULT carries.
                    val mirror = current.mirror()
                    val provisional = resolveDuel(
                        DuelReport(
                            a = mirror.outcome(DuelPlayer.A),
                            b = mirror.outcome(DuelPlayer.B),
                        ),
                    )
                    resultStateOf(current, provisional, confirmed = false, interrupted = false)
                } else {
                    // T34: the play states carry the derived scores —
                    // every value comes from the verified mirrors, and
                    // a new snapshot on every mirror change recomposes
                    // the panel (a `StateFlow` drops equal values).
                    val mirror = current.mirror()
                    val local = current.localPlayer
                    val peer = current.peerPlayer
                    val own = mirror.state(local)
                    val rival = mirror.state(peer)
                    val ownPoints = mirror.outcome(local).points
                    val rivalPoints = mirror.outcome(peer).points
                    if (own.endReason != EndReason.NONE) {
                        // The own board finished: it freezes and the
                        // rival keeps playing (docs/DUELS.md: «Whoever
                        // finishes waits»); the events keep being
                        // processed.
                        DuelRoomUiState.WaitingForRival(
                            ownPoints = ownPoints,
                            ownLines = own.campaign?.lines ?: 0,
                            ownGems = own.campaign?.gems ?: 0,
                            rivalPoints = rivalPoints,
                            rivalLines = rival.campaign?.lines ?: 0,
                            rivalGems = rival.campaign?.gems ?: 0,
                            finishPending = current.pendingFinish,
                        )
                    } else {
                        DuelRoomUiState.Running(
                            ownPoints = ownPoints,
                            ownLines = own.campaign?.lines ?: 0,
                            ownGems = own.campaign?.gems ?: 0,
                            rivalPoints = rivalPoints,
                            rivalLines = rival.campaign?.lines ?: 0,
                            rivalGems = rival.campaign?.gems ?: 0,
                        )
                    }
                }

            DuelSessionPhase.LINK_PAUSED ->
                // T35 (issue #35): the link went silent — the room is
                // paused, the inputs suspended and the recovery window
                // counting down; the result, when it comes, is the
                // interrupted one (never an adjudication by silence).
                DuelRoomUiState.Recovering

            DuelSessionPhase.CLOSING -> {
                // The round is over and the canonical result was
                // compared: the confirmed result of both boards
                // (docs/DUELS.md «compare the canonical result before
                // presenting it as confirmed»).
                val confirmed = current.confirmedResult
                if (confirmed != null) {
                    resultStateOf(current, confirmed, confirmed = true, interrupted = false)
                } else {
                    DuelRoomUiState.Closed
                }
            }

            DuelSessionPhase.CLOSED -> {
                // T35 (issue #35): a recovery-window expiry closes the
                // session with the interrupted result — no winner, retry
                // offered (docs/DUELS.md «No winner. Offer a retry»).
                val interruption = current.interruption
                if (interruption != null) {
                    resultStateOf(current, interruption, confirmed = false, interrupted = true)
                } else {
                    DuelRoomUiState.Closed
                }
            }
        }
    }

    /**
     * Builds the [DuelRoomUiState.Result] of [result] from the
     * verified mirrors, from the local phone's perspective (T34
     * AC-4): the points come from [dev.javiyt.blockgridrivals.duel.
     * DuelMirror.outcome] (the engine, never a sent message) and the
     * lines and gems from each mirrored board. [confirmed] marks the
     * compared result; [interrupted] marks the room that dropped
     * before the comparison (never an adjudication by silence).
     */
    private fun resultStateOf(
        current: DuelSession,
        result: DuelResult,
        confirmed: Boolean,
        interrupted: Boolean,
    ): DuelRoomUiState.Result {
        val mirror = current.mirror()
        val local = current.localPlayer
        val peer = current.peerPlayer
        return DuelRoomUiState.Result(
            winner = result.winner,
            outcome = result.outcome,
            reason = result.reason,
            ownPoints = mirror.outcome(local).points,
            rivalPoints = mirror.outcome(peer).points,
            ownLines = mirror.state(local).campaign?.lines ?: 0,
            ownGems = mirror.state(local).campaign?.gems ?: 0,
            rivalLines = mirror.state(peer).campaign?.lines ?: 0,
            rivalGems = mirror.state(peer).campaign?.gems ?: 0,
            confirmed = confirmed,
            interrupted = interrupted,
            offerRetry = result.offerRetry,
        )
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
                // T34: the round opens with the derived play state.
                publish(deriveState())
            },
        )
    }

    /**
     * Starts the T35 recovery ticker once per room (issue #35,
     * decision D7): every tick steps [DuelSession.tick] under
     * [roomLock] (the heartbeat, the silence pause and the recovery
     * window are pure comparisons against the injected clock) and
     * republishes the room state — a pause shows
     * [DuelRoomUiState.Recovering], an expiry the interrupted result.
     */
    private fun beginRecovery() {
        val ticker = recovery ?: return
        ticker.start(
            onTick = {
                synchronized(roomLock) {
                    session?.tick()
                    syncState()
                }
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
        // lock across a blocking call. T36 (issue #36) releases the
        // Bluetooth sockets on the same path.
        cancelTransports()
    }

    /**
     * Ends the room on an I/O failure: a peer that vanished before the
     * round started is a rejection; one that vanished during the round
     * is an **interrupted result** — a pending result, never an
     * adjudication by silence (T34 AC-5, docs/DUELS.md: «If
     * confirmation is missing, show a pending result or an
     * interruption»); one that vanished after the comparison keeps the
     * confirmed result. T35 owns loss detection and recovery.
     */
    private fun failRoom(reason: String) {
        val current = session
        if (current == null || current.phase.ordinal < DuelSessionPhase.PLAYING.ordinal) {
            rejectRoom(DuelRoomUiState.Rejected(reason))
            return
        }
        val confirmed = current.confirmedResult
        val state = when {
            confirmed != null ->
                resultStateOf(current, confirmed, confirmed = true, interrupted = false)

            // T35 (issue #35): the recovery window expired and the
            // session closed itself with the interrupted result — the
            // room ends on that result even if the pump observes the
            // channel closing afterwards.
            current.interruption != null ->
                resultStateOf(current, current.interruption!!, confirmed = false, interrupted = true)

            current.phase == DuelSessionPhase.PLAYING -> {
                // The round was in play and the confirmation never
                // arrived: the mirrors hold what was verified — the
                // result is interrupted, not invented.
                val resolved = resolveDuel(
                    DuelReport(
                        a = current.mirror().outcome(DuelPlayer.A),
                        b = current.mirror().outcome(DuelPlayer.B),
                        interrupted = true,
                    ),
                )
                resultStateOf(current, resolved, confirmed = false, interrupted = true)
            }

            else -> DuelRoomUiState.Closed
        }
        rejectRoom(state)
    }

    // ----------------------------------------------------------------
    // T34 (docs/tasks/T34.md): the simultaneous round.
    // ----------------------------------------------------------------

    /**
     * Places slot [slot] at ([row], [column]) on the own board. The
     * action goes through [DuelSession.playLocal] under [roomLock]:
     * the mirror validates it and — only when the engine accepts —
     * the MOVE is written to the bounded channel queue, without
     * waiting for the rival's ACK (docs/DUELS.md: «Emit MOVE after an
     * accepted local action»; simultaneous duplicates are deduplicated
     * by [dev.javiyt.blockgridrivals.duel.DuelMirror], never scored
     * twice).
     *
     * @return true when the engine accepted the action and a MOVE was
     *   emitted; false on an invalid release, a finished board, a
     *   paused flow or a full channel queue — the state never changes
     *   on false (an invalid local action never generates a MOVE).
     */
    fun placeMove(slot: Int, row: Int, column: Int): Boolean = synchronized(roomLock) {
        val current = session ?: return@synchronized false
        if (current.phase != DuelSessionPhase.PLAYING || countdownActive) {
            return@synchronized false
        }
        val event = try {
            current.playLocal(slot, row, column)
        } catch (_: DuelChannelOverflowException) {
            // The bounded queue is full: the action never left; the
            // room winds down on the next pump (T35 owns recovery).
            return@synchronized false
        } catch (_: IllegalStateException) {
            return@synchronized false
        }
        if (event == null) return@synchronized false // invalid release: no MOVE (AC-2)
        maybeSendFinishUnlocked()
        syncState()
        true
    }

    /**
     * Announces the end of the own board **once**, and only when the
     * rival's mirrored board has also closed (T34): the FINISH gate of
     * [DuelSession.onFinish] resolves the duel against whatever the
     * receiver's board holds at that moment, so announcing earlier
     * would adjudicate the round against an unfinished rival (verified
     * on the merged `:duel`: a FINISH from a solved board resolves
     * SOLVER_WINS against a 0-point rival that has not played yet).
     * Both closures are verified from the mirrors — never from
     * anything the peer sends (docs/DUELS.md: «Verify the end of each
     * board»). The announcement itself is a plain FINISH; the RESULT
     * exchange and its confirmation stay with the session.
     */
    private fun maybeSendFinishUnlocked() {
        val current = session ?: return
        if (finishSent || current.phase != DuelSessionPhase.PLAYING) return
        val mirror = current.mirror()
        val ownFinished = mirror.state(current.localPlayer).endReason != EndReason.NONE
        val rivalFinished = mirror.state(current.peerPlayer).endReason != EndReason.NONE
        if (!ownFinished || !rivalFinished) return
        try {
            current.sendFinish()
            finishSent = true
        } catch (_: DuelChannelOverflowException) {
            // The announcement could not leave the bounded queue; the
            // room winds down on the next pump (T35 owns recovery).
        }
    }

    /** Releases every room resource; idempotent (close() guards). */
    private fun releaseRoom() {
        countdown.cancel()
        recovery?.cancel()
        session?.close()
        channel?.close()
        session = null
        channel = null
        codec = null
        joiner = null
        pendingAccept = null
        activeSpec = null
        pendingHostSpec = null
        pendingWifiP2pLevel = null
        isHost = false
        started = false
        countdownActive = false
        selfConfirmed = false
        peerConfirmed = false
        finishSent = false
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
        /** T35 (issue #35): the recovery clock; `null` keeps the pre-T35 behaviour. */
        private val recoveryClock: DuelClock? = null,
        /** T36 (issue #36): the Bluetooth transport; `null` keeps the LAN-only behaviour. */
        private val bluetoothTransport: BluetoothTransport? = null,
        /** T37 (issue #37): the Wi-Fi Direct transport; `null` keeps the LAN/Bluetooth behaviour. */
        private val wifiP2pTransport: WifiP2pTransport? = null,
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
                recoveryClock = recoveryClock,
                bluetoothTransport = bluetoothTransport,
                wifiP2pTransport = wifiP2pTransport,
            ) as T
        }
    }
}