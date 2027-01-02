package dev.javiyt.blockgridrivals.app.duel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothPermissionRequest
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothTransportReasons
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPeer
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPermissionRequest
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pTransportReasons
import dev.javiyt.blockgridrivals.app.BoardGrid
import dev.javiyt.blockgridrivals.app.BoardPreview
import dev.javiyt.blockgridrivals.app.NO_SELECTION
import dev.javiyt.blockgridrivals.app.TrayRow
import dev.javiyt.blockgridrivals.app.messageRes
import dev.javiyt.blockgridrivals.duel.DuelOutcome
import dev.javiyt.blockgridrivals.duel.DuelReason
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.PlayRejection
import dev.javiyt.blockgridrivals.engine.RejectionReason
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.inspect
import dev.javiyt.blockgridrivals.engine.resolve
import kotlinx.coroutines.delay

/**
 * The duel room of docs/tasks/T32.md (issue #32): one composable per
 * [DuelRoomUiState], each with its own test tag (AC-2) and resource
 * texts — the screen never inspects colors, only semantics.
 *
 * The room state lives in [DuelRoomViewModel], never here, so the
 * screen survives the recreation of the Activity (AC-7): a rotation
 * recomposes this screen over the same ViewModel and the route, and
 * the room continues.
 *
 * Board rendering (decision D7, AC-6): the [BoardGrid] is rendered
 * during the countdown and the round. T34 (docs/tasks/T34.md) wires
 * the placement of the round — the own board is interactive (tap and
 * drag with a selected piece) while the countdown keeps every input
 * disabled; the scores come from the derived state, computed from the
 * verified mirrors. The countdown itself is driven by the injected
 * [DuelCountdown] seam (D6).
 *
 * T33 (docs/tasks/T33.md, issue #33) adds the LAN connection panels —
 * preparing, hosting with the manual address and the fingerprint,
 * discovering with the manual `ip:port` field, the in-person pairing
 * verification and the recoverable connection failure — and drives
 * the room pump from a bounded loop while a LAN room is open (the
 * channel read is non-blocking; the wait stays off the interactive
 * path). The T32 states keep their panels untouched.
 *
 * T36 (docs/tasks/T36.md, issue #36) adds the classic Bluetooth
 * panels — the paired-device picker with its empty-state pairing
 * explanation, the hosting/joining panels, the in-person name pair
 * confirmation and the transport selector in the lobby — and extends
 * the pump loop to every transport room. The `BLUETOOTH_CONNECT`
 * runtime prompt (API ≥ 31 only) runs **when the user selects the
 * Bluetooth duel mode**, through the optional
 * [bluetoothPermissionRequest] gate (MainActivity owns the launcher);
 * without it the picker is opened directly (the instrumented tests).
 * T37 (docs/tasks/T37.md, issue #37) adds the Wi-Fi Direct transport:
 * the picker of nearby phones, the connecting panel and the Wi-Fi
 * Direct discovery-permission gate ([wifiP2pPermissionRequest]).
 */
@Composable
fun DuelRoomScreen(
    viewModel: DuelRoomViewModel,
    /** Leaves the room: the caller releases it and returns to Home (AC-3b, AC-7). */
    onExit: () -> Unit,
    /**
     * The `BLUETOOTH_CONNECT` runtime-permission gate of T36 (issue
     * #36 point 1): invoked when the user picks the Bluetooth join
     * path; production injects the Activity launcher (API ≥ 31 only),
     * the tests and the LAN-only rooms leave it `null`.
     */
    bluetoothPermissionRequest: BluetoothPermissionRequest? = null,
    /**
     * The Wi-Fi Direct discovery-permission gate of T37 (issue #37
     * point 1): `NEARBY_WIFI_DEVICES` on API ≥ 33, `ACCESS_FINE_LOCATION`
     * below; invoked when the user picks the Wi-Fi Direct join path.
     * Production injects the Activity launcher, the tests and the
     * LAN/Bluetooth-only rooms leave it `null`.
     */
    wifiP2pPermissionRequest: WifiP2pPermissionRequest? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsState()
    // T33 (issue #33): the LAN channel is socket-backed; the pump loop
    // drains it off the interactive path. The loop only runs for a
    // transport room — the T32 tests pump manually and keep the
    // deterministic behaviour (decision D6). T36 (issue #36) extends
    // the loop to the Bluetooth rooms: the same non-blocking read.
    LaunchedEffect(viewModel) {
        if (viewModel.transportBacked) {
            while (true) {
                viewModel.pump()
                delay(DUEL_LAN_PUMP_INTERVAL_MS)
            }
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (val current = state) {
            is DuelRoomUiState.Lobby -> LobbyPanel(viewModel, bluetoothPermissionRequest, wifiP2pPermissionRequest)

            is DuelRoomUiState.WaitingForPeer -> InfoPanel(
                tag = "duel_waiting",
                title = stringResource(R.string.duel_waiting),
                explanation = stringResource(R.string.duel_waiting_explanation),
                onCancel = onExit,
            )

            is DuelRoomUiState.Joining -> InfoPanel(
                tag = "duel_joining",
                title = stringResource(R.string.duel_joining),
                explanation = stringResource(R.string.duel_joining_explanation),
                onCancel = onExit,
            )

            is DuelRoomUiState.Confirming -> ConfirmingPanel(
                state = current,
                onPropose = viewModel::propose,
                onCancel = onExit,
            )

            is DuelRoomUiState.Countdown -> CountdownPanel(viewModel, current)

            is DuelRoomUiState.Running -> RunningPanel(viewModel, current)

            is DuelRoomUiState.WaitingForRival -> WaitingForRivalPanel(
                viewModel = viewModel,
                state = current,
                onCancel = onExit,
            )

            is DuelRoomUiState.Recovering -> InfoPanel(
                tag = "duel_recovering",
                title = stringResource(R.string.duel_recovering),
                explanation = stringResource(R.string.duel_recovering_explanation),
                onCancel = onExit,
            )

            is DuelRoomUiState.Result -> ResultPanel(viewModel, current, onExit)

            is DuelRoomUiState.Rejected -> TerminalPanel(
                tag = "duel_rejected",
                title = stringResource(R.string.duel_rejected),
                reason = current.reason,
                reasonTag = "duel_rejected_reason",
                explanation = stringResource(R.string.duel_reject_explanation),
                onExit = onExit,
                onRecreate = viewModel::recreate,
            )

            is DuelRoomUiState.Incompatible -> TerminalPanel(
                tag = "duel_incompatible",
                title = stringResource(R.string.duel_incompatible),
                reason = current.reason,
                reasonTag = "duel_incompatible_reason",
                explanation = stringResource(R.string.duel_update_explanation),
                onExit = onExit,
                onRecreate = viewModel::recreate,
            )

            is DuelRoomUiState.RoomFull -> InfoPanel(
                tag = "duel_room_full",
                title = stringResource(R.string.duel_room_full),
                explanation = stringResource(R.string.duel_room_full_explanation),
                onCancel = null,
            )

            is DuelRoomUiState.Closed -> ClosedPanel(onExit)

            is DuelRoomUiState.PreparingRoom -> InfoPanel(
                tag = "duel_preparing",
                title = stringResource(R.string.duel_preparing),
                explanation = stringResource(R.string.duel_preparing_explanation),
                onCancel = onExit,
            )

            is DuelRoomUiState.Hosting -> HostingPanel(current, onCancel = onExit)

            is DuelRoomUiState.Discovering -> DiscoveringPanel(
                state = current,
                onJoinManual = viewModel::joinRoomManually,
                onCancel = onExit,
            )

            is DuelRoomUiState.VerifyingPairing -> VerifyingPairingPanel(
                state = current,
                onConfirm = viewModel::confirmPairing,
                onReject = viewModel::rejectPairing,
            )

            is DuelRoomUiState.ConnectionFailed -> ConnectionFailedPanel(
                reason = current.reason,
                onRetry = viewModel::recreate,
                onExit = onExit,
                // T36 (issue #36 point 1): a radio-off failure offers
                // the system activation — the app never toggles the
                // radio itself.
                onOpenBluetoothSettings =
                    if (current.reason == BluetoothTransportReasons.RADIO_OFF) {
                        { viewModel.openBluetoothSettings() }
                    } else {
                        null
                    },
                // T37 (issue #37 point 1): the Wi-Fi Direct radio-off
                // failure offers the system Wi-Fi settings — the same
                // honesty rule (the app never toggles the radio).
                onOpenWifiSettings =
                    if (current.reason == WifiP2pTransportReasons.RADIO_OFF) {
                        { viewModel.openWifiP2pSettings() }
                    } else {
                        null
                    },
            )

            // T36 (docs/tasks/T36.md, issue #36): the classic Bluetooth
            // panels — paired-device picker, hosting, joining and the
            // in-person name pair confirmation.
            is DuelRoomUiState.SelectingBluetoothDevice -> SelectingBluetoothDevicePanel(
                state = current,
                onJoinDevice = { viewModel.joinRoomBluetooth(it) },
                onBack = viewModel::recreate,
            )

            is DuelRoomUiState.BluetoothHosting -> BluetoothHostingPanel(
                state = current,
                onCancel = onExit,
            )

            is DuelRoomUiState.BluetoothJoining -> BluetoothJoiningPanel(
                state = current,
                onCancel = onExit,
            )

            is DuelRoomUiState.BluetoothPairing -> BluetoothPairingPanel(
                state = current,
                onConfirm = { viewModel.confirmBluetoothPairing() },
                onReject = { viewModel.rejectBluetoothPairing() },
            )

            // T37 (docs/tasks/T37.md, issue #37): the Wi-Fi Direct
            // panels — the nearby-phone picker and the connecting
            // state; the in-person comparison reuses the shared
            // VerifyingPairing fingerprint panel (T33).
            is DuelRoomUiState.SelectingWifiP2pDevice -> SelectingWifiP2pDevicePanel(
                state = current,
                onJoinDevice = { viewModel.joinRoomWifiP2p(it) },
                onBack = viewModel::recreate,
            )

            is DuelRoomUiState.WifiP2pConnecting -> WifiP2pConnectingPanel(
                state = current,
                onCancel = onExit,
            )
        }
    }
}

/** The LAN pump interval of T33 (issue #33): the read is non-blocking. */
private const val DUEL_LAN_PUMP_INTERVAL_MS: Long = 50L

// ------------------------------------------------------------------
// Lobby: the level selector of the T12 catalog and the two entries.
// ------------------------------------------------------------------

@Composable
private fun ColumnScope.LobbyPanel(
    viewModel: DuelRoomViewModel,
    bluetoothPermissionRequest: BluetoothPermissionRequest?,
    wifiP2pPermissionRequest: WifiP2pPermissionRequest?,
) {
    // The selection is transient view state (docs/ARCHITECTURE.md):
    // the first catalog level starts selected, the tap changes it and
    // «Create room» pins it (decision D4 — the proposal is immutable
    // from here on).
    var selectedLevelId by remember {
        mutableStateOf(viewModel.campaign.levels.firstOrNull()?.id)
    }

    // T36 (issue #36): the transport selector — the lobby plays over
    // the LAN by default; the Bluetooth entry lists the paired
    // devices. T37 (issue #37) adds the Wi-Fi Direct entry: the two
    // phones pick each other through the system P2P discovery and the
    // group forms without a router. The selector only renders when a
    // transport is present (the T32/T33 tests keep the
    // LAN-only lobby).
    var useBluetooth by remember { mutableStateOf(false) }
    var useWifiP2p by remember { mutableStateOf(false) }
    Text(
        text = stringResource(R.string.duel_lobby_title),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_lobby_title"),
    )
    if (viewModel.bluetoothBacked || viewModel.wifiP2pBacked) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    useBluetooth = false
                    useWifiP2p = false
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("duel_transport_lan"),
            ) {
                Text(text = stringResource(R.string.duel_transport_lan))
            }
            if (viewModel.bluetoothBacked) {
                Button(
                    onClick = {
                        useBluetooth = true
                        useWifiP2p = false
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("duel_transport_bluetooth"),
                ) {
                    Text(text = stringResource(R.string.duel_transport_bluetooth))
                }
            }
            if (viewModel.wifiP2pBacked) {
                Button(
                    onClick = {
                        useWifiP2p = true
                        useBluetooth = false
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("duel_transport_wifi_p2p"),
                ) {
                    Text(text = stringResource(R.string.duel_transport_wifi_p2p))
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        viewModel.campaign.levels.forEach { level ->
            val selected = level.id == selectedLevelId
            val selectedDescription =
                if (selected) stringResource(R.string.duel_level_selected, level.id) else null
            Button(
                onClick = { selectedLevelId = level.id },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("duel_level_${level.id}")
                    .then(
                        if (selectedDescription != null) {
                            Modifier.semantics { contentDescription = selectedDescription }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Text(
                    text = stringResource(
                        R.string.duel_level_label_format,
                        level.id,
                        stringResource(R.string.goal_lines, level.goalLines),
                        stringResource(R.string.goal_gems, level.goalGems),
                    ),
                )
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = {
            val levelId = selectedLevelId
            if (levelId != null) {
                // T36 (issue #36): the Bluetooth host listens on the
                // fixed service UUID; the LAN path is untouched.
                // T37 (issue #37): the Wi-Fi Direct creator opens the
                // picker — the level is pinned at creation (decision
                // D4) and the P2P connection is requested with the
                // phone chosen there.
                when {
                    useBluetooth -> viewModel.createRoomBluetooth(levelId)
                    useWifiP2p -> {
                        // The discovery permission prompt runs **now**
                        // — when the user selects the Wi-Fi Direct
                        // duel mode — never before (issue #37 point 1).
                        val request = wifiP2pPermissionRequest
                        if (request == null) {
                            viewModel.createRoomWifiP2p(levelId)
                        } else {
                            request.request { granted ->
                                if (granted) viewModel.createRoomWifiP2p(levelId)
                            }
                        }
                    }
                    else -> viewModel.createRoom(levelId)
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_create"),
    ) {
        Text(text = stringResource(R.string.duel_create))
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            if (!useBluetooth && !useWifiP2p) {
                viewModel.joinRoom()
                return@Button
            }
            if (useBluetooth) {
                // T36 (issue #36 point 1): the BLUETOOTH_CONNECT prompt
                // (API ≥ 31 only) runs **now** — when the user selects
                // the Bluetooth duel mode — never before; the picker
                // opens only with the permission granted.
                val request = bluetoothPermissionRequest
                if (request == null) {
                    viewModel.openBluetoothDevicePicker()
                } else {
                    request.request { granted ->
                        if (granted) viewModel.openBluetoothDevicePicker()
                    }
                }
                return@Button
            }
            // T37 (issue #37 point 1): the Wi-Fi Direct discovery
            // permission prompt (NEARBY_WIFI_DEVICES on API ≥ 33,
            // ACCESS_FINE_LOCATION below) runs **now** — when the user
            // selects the Wi-Fi Direct duel mode — never before; the
            // picker opens only with the permission granted.
            val request = wifiP2pPermissionRequest
            if (request == null) {
                viewModel.openWifiP2pDevicePicker()
            } else {
                request.request { granted ->
                    if (granted) viewModel.openWifiP2pDevicePicker()
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_join"),
    ) {
        Text(text = stringResource(R.string.duel_join))
    }
}

// ------------------------------------------------------------------
// Neutral panels (waiting, joining, room full): title, explanation
// and — when a cancel is meaningful — the cancel entry (AC-3b).
// ------------------------------------------------------------------

@Composable
private fun InfoPanel(
    tag: String,
    title: String,
    explanation: String,
    onCancel: (() -> Unit)?,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag(tag),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = explanation,
        modifier = Modifier.testTag("${tag}_explanation"),
    )
    if (onCancel != null) {
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onCancel,
            modifier = Modifier.testTag("duel_cancel"),
        ) {
            Text(text = stringResource(R.string.duel_cancel))
        }
    }
}

// ------------------------------------------------------------------
// Confirmation (AC-4): the proposal is visible — level and goals from
// the T12 catalog — with the single human gate of v1 (decision D3):
// the host proposes only in PROPOSING; the joiner confirms
// automatically, so no button is offered to it.
// ------------------------------------------------------------------

@Composable
private fun ColumnScope.ConfirmingPanel(
    state: DuelRoomUiState.Confirming,
    onPropose: () -> Unit,
    onCancel: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_confirming),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_confirming"),
    )
    Spacer(Modifier.height(8.dp))
    // AC-4: both seats see the offered level and its goals.
    Text(
        text = stringResource(R.string.duel_level_label, state.levelId),
        modifier = Modifier.testTag("duel_level_label"),
    )
    Text(
        text = stringResource(
            R.string.duel_goals_format,
            state.goalLines,
            state.goalGems,
        ),
        modifier = Modifier.testTag("duel_goals"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = if (state.selfConfirmed && state.peerConfirmed) {
            stringResource(R.string.duel_confirmed_both)
        } else {
            stringResource(R.string.duel_waiting_confirmation)
        },
        modifier = Modifier.testTag("duel_confirmation_status"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onPropose,
        enabled = state.proposeEnabled,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_propose"),
    ) {
        Text(text = stringResource(R.string.duel_propose))
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

// ------------------------------------------------------------------
// Countdown (AC-6): the three seconds before the round, with the
// board rendered but every input disabled — nobody can place during
// the countdown (T34 owns placement).
// ------------------------------------------------------------------

@Composable
private fun ColumnScope.CountdownPanel(
    viewModel: DuelRoomViewModel,
    state: DuelRoomUiState.Countdown,
) {
    val secondsText = stringResource(R.string.duel_countdown_format, state.secondsLeft)
    val semanticsText = stringResource(R.string.duel_countdown_semantics, state.secondsLeft)
    Text(
        text = secondsText,
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier
            .testTag("duel_countdown")
            .semantics { contentDescription = semanticsText },
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = stringResource(R.string.duel_countdown_explanation),
        modifier = Modifier.testTag("duel_countdown_explanation"),
    )
    Spacer(Modifier.height(12.dp))
    DuelBoard(viewModel)
}

/**
 * The simultaneous round (T34, docs/tasks/T34.md): the own board is
 * interactive — tap or drag with a selected piece — and the scores
 * come from the derived state ([DuelRoomUiState.Running]), computed
 * from the verified mirrors: the own points from the own board and
 * the rival's confirmed points from the mirrored rival board. The
 * rival's live board is never rendered (AC-4).
 *
 * The selection, the drag anchor, the preview and the rejection are
 * transient view state of this composable (docs/ARCHITECTURE.md),
 * never derived from the mirror: a remote event recomposes [state]
 * (the scores) but never moves the piece in hand (AC-2b). The
 * placement itself goes through [DuelRoomViewModel.placeMove] under
 * the room lock; an invalid release never emits a MOVE (AC-2).
 */
@Composable
private fun ColumnScope.RunningPanel(
    viewModel: DuelRoomViewModel,
    state: DuelRoomUiState.Running,
) {
    val session = viewModel.session ?: return
    val ownState = session.mirror().state(session.localPlayer)

    // Transient view state (docs/ARCHITECTURE.md): the selection, the
    // drag anchor and the rejection live here — a remote event
    // recomposes [state] (the scores) but never touches these.
    var selectedSlot by remember { mutableStateOf(NO_SELECTION) }
    var dragAnchor by remember { mutableStateOf<Anchor?>(null) }
    var rejection by remember { mutableStateOf<PlayRejection?>(null) }

    val selectedShape = ownState.deal.tray.pieces.getOrNull(selectedSlot)
        ?.let { ShapeCatalog.byId(it) }

    // The preview of the drag: the silhouette and the validity come
    // from inspect and the candidate lines from resolve over the
    // hypothetical board — the same pure queries as the single-player
    // board (T10), without effect on the state.
    val dragAt = dragAnchor
    val preview = if (selectedShape != null && dragAt != null) {
        val inspection = inspect(ownState.board, selectedShape, dragAt)
        val valid = inspection.rejection == null
        val silhouette = inspection.cells.toSet()
        val candidateCells = if (valid) {
            resolve(Board.of(ownState.board.occupied + silhouette)).clearedCells - silhouette
        } else {
            emptySet()
        }
        BoardPreview(
            silhouette = silhouette,
            valid = valid,
            candidateCells = candidateCells,
        )
    } else {
        null
    }

    fun commit(row: Int, column: Int) {
        val slot = selectedSlot
        val shape = selectedShape
        if (slot == NO_SELECTION || shape == null) return
        val accepted = viewModel.placeMove(slot, row, column)
        if (accepted) {
            // The action left: the selection and the preview clear —
            // the same contract as the single-player board.
            selectedSlot = NO_SELECTION
            dragAnchor = null
            rejection = null
        } else {
            // An invalid release never emits a MOVE (AC-2): the engine
            // rejection is shown and the drag anchor clears.
            rejection = inspect(ownState.board, shape, Anchor(row, column)).rejection?.let { reason ->
                when (reason) {
                    RejectionReason.OUT_OF_BOUNDS -> PlayRejection.OUT_OF_BOUNDS
                    RejectionReason.OVERLAP -> PlayRejection.OVERLAP
                }
            }
            dragAnchor = null
        }
    }

    Text(
        text = stringResource(R.string.duel_running),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_running"),
    )
    Spacer(Modifier.height(4.dp))
    // AC-4: each player sees the own points and the rival's confirmed
    // points — both derived from the verified mirrors.
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = stringResource(R.string.duel_own_score_format, state.ownPoints),
            modifier = Modifier.testTag("duel_own_score"),
        )
        Text(
            text = stringResource(R.string.duel_rival_score_format, state.rivalPoints),
            modifier = Modifier.testTag("duel_rival_score"),
        )
    }
    Spacer(Modifier.height(8.dp))
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .testTag("duel_own_board"),
        contentAlignment = Alignment.Center,
    ) {
        BoardGrid(
            gameState = ownState,
            preview = preview,
            markedAnchor = dragAnchor,
            selectedShape = selectedShape,
            onCellTap = { row, column -> commit(row, column) },
            onDragAnchorChange = { anchor -> dragAnchor = anchor },
            onDragRelease = {
                val release = dragAnchor
                if (release != null) commit(release.row, release.column)
                dragAnchor = null
            },
            onDragAbort = { dragAnchor = null },
            availableWidthDp = maxWidth.value,
            availableHeightDp = maxHeight.value,
        )
    }
    Spacer(Modifier.height(8.dp))
    TrayRow(
        gameState = ownState,
        selectedSlot = selectedSlot,
        onSlotTap = { slot ->
            // Tapping the selected slot deselects it; an empty slot
            // is inert (the T49 semantics live inside TrayRow).
            selectedSlot = if (selectedSlot == slot) NO_SELECTION else slot
            dragAnchor = null
            rejection = null
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_tray"),
    )
    val rejectionReason = rejection
    if (rejectionReason != null) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(rejectionReason.messageRes()),
            modifier = Modifier.testTag("duel_rejection"),
        )
    }
}

/**
 * The own board finished and the rival keeps playing (T34 AC-5,
 * docs/DUELS.md: «Whoever finishes waits»): the own board freezes —
 * no input is wired — while the events keep being processed and the
 * scores keep updating from the mirrors. [DuelRoomUiState.WaitingForRival.finishPending]
 * explains the pending confirmation: the result stays pending, never
 * adjudicated by silence.
 */
@Composable
private fun ColumnScope.WaitingForRivalPanel(
    viewModel: DuelRoomViewModel,
    state: DuelRoomUiState.WaitingForRival,
    onCancel: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_finish_waiting),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_finish_waiting"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_finish_waiting_explanation),
        modifier = Modifier.testTag("duel_finish_waiting_explanation"),
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = stringResource(R.string.duel_own_score_format, state.ownPoints),
            modifier = Modifier.testTag("duel_own_score"),
        )
        Text(
            text = stringResource(R.string.duel_rival_score_format, state.rivalPoints),
            modifier = Modifier.testTag("duel_rival_score"),
        )
    }
    Spacer(Modifier.height(12.dp))
    DuelBoard(viewModel) // the frozen own board, with no inputs
    if (state.finishPending) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.duel_result_pending),
            modifier = Modifier.testTag("duel_result_pending"),
        )
    }
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

/**
 * The result of the round (T34 AC-4/AC-5): the winner, the points
 * and the goals of both boards and the explanation of the outcome —
 * all derived from the verified mirrors, never from a sent score.
 * The panel differentiates the **confirmed** result (both phones
 * compared the same canonical result), the **pending** one (the
 * confirmation has not arrived) and the **interrupted** room (the
 * connection dropped before the comparison): never adjudicated by
 * silence (docs/DUELS.md).
 */
@Composable
private fun ColumnScope.ResultPanel(
    viewModel: DuelRoomViewModel,
    state: DuelRoomUiState.Result,
    onExit: () -> Unit,
) {
    val localPlayer = viewModel.session?.localPlayer
    Text(
        text = stringResource(R.string.duel_result_title),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_result"),
    )
    Spacer(Modifier.height(8.dp))
    val winnerText = when {
        state.interrupted -> stringResource(R.string.duel_result_interrupted)
        state.winner != null && state.winner == localPlayer ->
            stringResource(R.string.duel_result_winner_you)

        state.winner != null -> stringResource(R.string.duel_result_winner_rival)
        state.outcome == DuelOutcome.DRAW -> stringResource(R.string.duel_result_draw)
        else -> stringResource(R.string.duel_result_no_winner)
    }
    Text(text = winnerText, modifier = Modifier.testTag("duel_result_winner"))
    Spacer(Modifier.height(4.dp))
    Text(
        text = stringResource(
            R.string.duel_result_scores_format,
            state.ownPoints,
            state.rivalPoints,
        ),
        modifier = Modifier.testTag("duel_result_scores"),
    )
    Text(
        text = stringResource(
            R.string.duel_result_own_goals_format,
            state.ownLines,
            state.ownGems,
        ),
        modifier = Modifier.testTag("duel_result_own_goals"),
    )
    Text(
        text = stringResource(
            R.string.duel_result_rival_goals_format,
            state.rivalLines,
            state.rivalGems,
        ),
        modifier = Modifier.testTag("duel_result_rival_goals"),
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = duelReasonText(state.reason),
        modifier = Modifier.testTag("duel_result_reason"),
    )
    if (state.confirmed) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.duel_result_confirmed),
            modifier = Modifier.testTag("duel_result_confirmed"),
        )
    } else if (!state.interrupted) {
        // The result was resolved but the comparison never arrived:
        // pending, never presented as confirmed.
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.duel_result_pending),
            modifier = Modifier.testTag("duel_result_pending"),
        )
    }
    Spacer(Modifier.height(16.dp))
    if (state.offerRetry) {
        Button(
            onClick = viewModel::recreate,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("duel_recreate"),
        ) {
            Text(text = stringResource(R.string.duel_recreate))
        }
        Spacer(Modifier.height(8.dp))
    }
    Button(
        onClick = onExit,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_home"),
    ) {
        Text(text = stringResource(R.string.duel_home))
    }
}

/** The explanation of the outcome (T34 AC-4): one text per reason. */
@Composable
private fun duelReasonText(reason: DuelReason): String = stringResource(
    when (reason) {
        DuelReason.SOLVER_WINS -> R.string.duel_reason_solver
        DuelReason.HIGHER_SCORE -> R.string.duel_reason_higher
        DuelReason.TIED_SCORE -> R.string.duel_reason_tied
        DuelReason.NO_SOLVER -> R.string.duel_reason_no_solver
        DuelReason.ABANDONMENT_CONFIRMED -> R.string.duel_reason_abandonment
        DuelReason.UNCONFIRMED_ABANDONMENT -> R.string.duel_reason_unconfirmed_abandonment
        DuelReason.INTERRUPTED -> R.string.duel_reason_interrupted
    },
)

/**
 * The room board: [BoardGrid] over the local mirror state, with every
 * input a no-op and no shape selected — the frozen board of the
 * countdown and of the post-finish wait (T34); the interactive board
 * of the round lives in [RunningPanel].
 */
@Composable
private fun ColumnScope.DuelBoard(viewModel: DuelRoomViewModel) {
    val session = viewModel.session
    val gameState = session?.let { it.mirror().state(it.localPlayer) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .testTag("duel_board"),
        contentAlignment = Alignment.Center,
    ) {
        if (gameState != null) {
            BoardGrid(
                gameState = gameState,
                preview = null,
                markedAnchor = null,
                selectedShape = null,
                onCellTap = { _, _ -> }, // the frozen board never places
                onDragAnchorChange = {},
                onDragRelease = {},
                onDragAbort = {},
                availableWidthDp = maxWidth.value,
                availableHeightDp = maxHeight.value,
            )
        }
    }
}

// ------------------------------------------------------------------
// Terminal panels (AC-5 rejection, AC-4 incompatibility): the reason,
// an explanation and the two ways out — re-create or Home.
// ------------------------------------------------------------------

@Composable
private fun ColumnScope.TerminalPanel(
    tag: String,
    title: String,
    reason: String,
    reasonTag: String,
    explanation: String,
    onExit: () -> Unit,
    onRecreate: () -> Unit,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag(tag),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_reason_format, reason),
        modifier = Modifier.testTag(reasonTag),
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = explanation,
        modifier = Modifier.testTag("${tag}_explanation"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onRecreate,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_recreate"),
    ) {
        Text(text = stringResource(R.string.duel_recreate))
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = onExit,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_home"),
    ) {
        Text(text = stringResource(R.string.duel_home))
    }
}

/** The room was closed: the exit returns to Home (AC-7). */
@Composable
private fun ClosedPanel(onExit: () -> Unit) {
    Text(
        text = stringResource(R.string.duel_closed),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_closed"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onExit,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_home"),
    ) {
        Text(text = stringResource(R.string.duel_home))
    }
}

// ------------------------------------------------------------------
// T33 (docs/tasks/T33.md, issue #33): the LAN connection panels.
// Every failure is a recoverable error (AC-2): the panels always keep
// the way out — cancel, retry or Home — and the manual `ip:port` path
// stays available when discovery is blocked (AC-3).
// ------------------------------------------------------------------

/**
 * The host room is open: the manual address to share and the room
 * certificate fingerprint for the in-person pairing (docs/DUELS.md).
 * [DuelRoomUiState.Hosting.discoveryBlocked] explains that NSD could
 * not announce and the manual path is the way in (AC-3).
 */
@Composable
private fun ColumnScope.HostingPanel(
    state: DuelRoomUiState.Hosting,
    onCancel: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_hosting),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_hosting"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_hosting_explanation),
        modifier = Modifier.testTag("duel_hosting_explanation"),
    )
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.duel_hosting_address, state.manualAddress),
        modifier = Modifier.testTag("duel_hosting_address"),
    )
    Text(
        text = stringResource(R.string.duel_hosting_fingerprint, state.fingerprint),
        modifier = Modifier.testTag("duel_hosting_fingerprint"),
    )
    if (state.discoveryBlocked) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.duel_discovery_blocked),
            modifier = Modifier.testTag("duel_discovery_blocked"),
        )
    }
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

/**
 * The joiner browses for rooms (NSD) and keeps the manual `ip:port`
 * field — the path of AC-3 when discovery is blocked but local
 * connectivity is available.
 */
@Composable
private fun ColumnScope.DiscoveringPanel(
    state: DuelRoomUiState.Discovering,
    onJoinManual: (String) -> Boolean,
    onCancel: () -> Unit,
) {
    // The typed address is transient view state (docs/ARCHITECTURE.md).
    var manualAddress by remember { mutableStateOf("") }
    Text(
        text = stringResource(R.string.duel_discovering),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_discovering"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_discovering_explanation),
        modifier = Modifier.testTag("duel_discovering_explanation"),
    )
    if (state.discoveryBlocked) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.duel_discovery_blocked),
            modifier = Modifier.testTag("duel_discovery_blocked"),
        )
    }
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(
        value = manualAddress,
        onValueChange = { manualAddress = it },
        label = { Text(stringResource(R.string.duel_manual_address_label)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_manual_address_input"),
    )
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = { onJoinManual(manualAddress) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_manual_join"),
    ) {
        Text(text = stringResource(R.string.duel_manual_join))
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

/**
 * The in-person pairing verification (docs/DUELS.md, issue #33): the
 * two phones publish their full SHA-256 fingerprints and the seats
 * confirm only when they match. Rejecting is a recoverable error
 * (AC-2), never a dead end.
 */
@Composable
private fun ColumnScope.VerifyingPairingPanel(
    state: DuelRoomUiState.VerifyingPairing,
    onConfirm: () -> Unit,
    onReject: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_verifying_pairing),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_verifying_pairing"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_verifying_explanation),
        modifier = Modifier.testTag("duel_verifying_explanation"),
    )
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.duel_self_fingerprint, state.selfFingerprint),
        modifier = Modifier.testTag("duel_self_fingerprint"),
    )
    Text(
        text = stringResource(R.string.duel_peer_fingerprint, state.peerFingerprint),
        modifier = Modifier.testTag("duel_peer_fingerprint"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onConfirm,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_confirm_pairing"),
    ) {
        Text(text = stringResource(R.string.duel_confirm_pairing))
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = onReject,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_reject_pairing"),
    ) {
        Text(text = stringResource(R.string.duel_reject_pairing))
    }
}

/**
 * The recoverable connection failure (issue #33, AC-2): the reason,
 * the explanation and the two ways out — retry or Home. The failure
 * never blocks the app: a dead end is a protocol bug, not a state.
 * T36 (issue #36, AC-2) reuses this panel for the Bluetooth reasons;
 * a `radio-off` failure additionally offers the system activation
 * ([onOpenBluetoothSettings]) — the app never toggles the radio
 * itself (issue #36 point 1).
 */
@Composable
private fun ColumnScope.ConnectionFailedPanel(
    reason: String,
    onRetry: () -> Unit,
    onExit: () -> Unit,
    onOpenBluetoothSettings: (() -> Unit)? = null,
    onOpenWifiSettings: (() -> Unit)? = null,
) {
    Text(
        text = stringResource(R.string.duel_connection_failed),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_connection_failed"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_reason_format, reason),
        modifier = Modifier.testTag("duel_connection_failed_reason"),
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = stringResource(R.string.duel_connection_failed_explanation),
        modifier = Modifier.testTag("duel_connection_failed_explanation"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onRetry,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_try_again"),
    ) {
        Text(text = stringResource(R.string.duel_try_again))
    }
    if (onOpenBluetoothSettings != null) {
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onOpenBluetoothSettings,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("duel_bt_open_settings"),
        ) {
            Text(text = stringResource(R.string.duel_bt_open_settings))
        }
    }
    if (onOpenWifiSettings != null) {
        // T37 (issue #37 point 1): the Wi-Fi Direct radio-off failure
        // offers the system Wi-Fi settings — the app never toggles the
        // radio itself.
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onOpenWifiSettings,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("duel_p2p_open_settings"),
        ) {
            Text(text = stringResource(R.string.duel_p2p_open_settings))
        }
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = onExit,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_home"),
    ) {
        Text(text = stringResource(R.string.duel_home))
    }
}

// ------------------------------------------------------------------
// T36 (docs/tasks/T36.md, issue #36): the classic Bluetooth panels.
// Two phones **previously paired** in Android settings play over
// secure RFCOMM with the fixed service UUID — no scanning, no BLE,
// no silent pairing (out-of-scope clause). Every failure reuses the
// recoverable ConnectionFailed panel (AC-2).
// ------------------------------------------------------------------

/**
 * The paired-device picker (issue #36 point 1): only devices already
 * paired in the system appear. An empty list explains how to pair
 * from Settings; the names are in-memory only — no persistent
 * identifier is ever recorded (issue #36 point 3).
 */
@Composable
private fun ColumnScope.SelectingBluetoothDevicePanel(
    state: DuelRoomUiState.SelectingBluetoothDevice,
    onJoinDevice: (String) -> Unit,
    onBack: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_bt_select_device),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_bt_select_device"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_bt_select_device_explanation),
        modifier = Modifier.testTag("duel_bt_select_device_explanation"),
    )
    if (state.empty) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.duel_bt_no_devices),
            modifier = Modifier.testTag("duel_bt_no_devices"),
        )
    }
    Spacer(Modifier.height(12.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        state.devices.forEachIndexed { index, name ->
            Button(
                onClick = { onJoinDevice(name) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("duel_bt_device_$index"),
            ) {
                Text(text = name)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onBack,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

/**
 * The host room is open over Bluetooth (issue #36 point 2): the phone
 * listens on the fixed RFCOMM service and waits for one paired rival.
 * [DuelRoomUiState.BluetoothHosting.deviceName] is this phone's own
 * name, shown for the in-person pair comparison.
 */
@Composable
private fun ColumnScope.BluetoothHostingPanel(
    state: DuelRoomUiState.BluetoothHosting,
    onCancel: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_bt_hosting),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_bt_hosting"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_bt_hosting_explanation, state.deviceName),
        modifier = Modifier.testTag("duel_bt_hosting_explanation"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

/**
 * The joiner is connecting to the paired device (issue #36 point 2:
 * only already-linked devices; the system secure link protects the
 * connection — the app adds no certificates of its own).
 */
@Composable
private fun ColumnScope.BluetoothJoiningPanel(
    state: DuelRoomUiState.BluetoothJoining,
    onCancel: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_bt_joining, state.deviceName),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_bt_joining"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_bt_joining_explanation),
        modifier = Modifier.testTag("duel_bt_joining_explanation"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

/**
 * The in-person pair confirmation (issue #36 point 2): both phones
 * publish their names and the seats confirm only when they are the
 * ones paired in Android settings. Rejecting or timing out is a
 * recoverable error (AC-2), never a dead end.
 */
@Composable
private fun ColumnScope.BluetoothPairingPanel(
    state: DuelRoomUiState.BluetoothPairing,
    onConfirm: () -> Unit,
    onReject: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_bt_pairing),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_bt_pairing"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_bt_pairing_explanation),
        modifier = Modifier.testTag("duel_bt_pairing_explanation"),
    )
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.duel_bt_self_name, state.selfName),
        modifier = Modifier.testTag("duel_bt_self_name"),
    )
    Text(
        text = stringResource(R.string.duel_bt_peer_name, state.peerName),
        modifier = Modifier.testTag("duel_bt_peer_name"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onConfirm,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_bt_confirm_pairing"),
    ) {
        Text(text = stringResource(R.string.duel_bt_confirm_pairing))
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = onReject,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_bt_reject_pairing"),
    ) {
        Text(text = stringResource(R.string.duel_bt_reject_pairing))
    }
}

// ------------------------------------------------------------------
// T37 (docs/tasks/T37.md, issue #37): the Wi-Fi Direct panels. Two
// phones pick each other through the **system P2P discovery** — no
// router, no manual address — and the group forms over Wi-Fi Direct;
// the group owner listens on the documented port while the group
// client dials the negotiated `groupOwnerAddress` (docs/DUELS.md).
// The in-person comparison reuses the shared VerifyingPairing
// fingerprint panel (T33). Every failure reuses the recoverable
// ConnectionFailed panel (AC-2).
// ------------------------------------------------------------------

/**
 * The nearby-phone picker (issue #37 point 1): the system P2P
 * discovery produced the phones. An empty list is a valid state — no
 * phone is nearby **yet** — the panel keeps the way out and is never
 * an error (AC-2). The names are in-memory only — no persistent
 * identifier is ever recorded (issue #37 point 3).
 */
@Composable
private fun ColumnScope.SelectingWifiP2pDevicePanel(
    state: DuelRoomUiState.SelectingWifiP2pDevice,
    onJoinDevice: (WifiP2pPeer) -> Unit,
    onBack: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_p2p_select_device),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_p2p_select_device"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_p2p_select_device_explanation),
        modifier = Modifier.testTag("duel_p2p_select_device_explanation"),
    )
    if (state.empty) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.duel_p2p_no_devices),
            modifier = Modifier.testTag("duel_p2p_no_devices"),
        )
    }
    Spacer(Modifier.height(12.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        state.devices.forEachIndexed { index, device ->
            Button(
                onClick = { onJoinDevice(device) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("duel_p2p_device_$index"),
            ) {
                Text(text = device.deviceName)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onBack,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}

/**
 * The joiner is connecting to the phone [DuelRoomUiState.WifiP2pConnecting.deviceName]
 * through the P2P group (issue #37 point 2): the group forms, the
 * group owner listens on the documented port and this seat dials the
 * negotiated `groupOwnerAddress` (docs/DUELS.md). The in-person
 * fingerprint comparison that follows reuses the shared
 * VerifyingPairing panel (T33).
 */
@Composable
private fun ColumnScope.WifiP2pConnectingPanel(
    state: DuelRoomUiState.WifiP2pConnecting,
    onCancel: () -> Unit,
) {
    Text(
        text = stringResource(R.string.duel_p2p_connecting, state.deviceName),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_p2p_connecting"),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.duel_p2p_connecting_explanation),
        modifier = Modifier.testTag("duel_p2p_connecting_explanation"),
    )
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_cancel"),
    ) {
        Text(text = stringResource(R.string.duel_cancel))
    }
}