package dev.javiyt.blockgridrivals.app.duel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import dev.javiyt.blockgridrivals.app.BoardGrid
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
 * during the countdown and the round, but T32 wires no placement —
 * every input is a no-op and no shape is ever selected, so nobody can
 * place during the countdown (T34 #34 owns placement). The countdown
 * itself is driven by the injected [DuelCountdown] seam (D6).
 *
 * T33 (docs/tasks/T33.md, issue #33) adds the LAN connection panels —
 * preparing, hosting with the manual address and the fingerprint,
 * discovering with the manual `ip:port` field, the in-person pairing
 * verification and the recoverable connection failure — and drives
 * the room pump from a bounded loop while a LAN room is open (the
 * channel read is non-blocking; the wait stays off the interactive
 * path). The T32 states keep their panels untouched.
 */
@Composable
fun DuelRoomScreen(
    viewModel: DuelRoomViewModel,
    /** Leaves the room: the caller releases it and returns to Home (AC-3b, AC-7). */
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsState()
    // T33 (issue #33): the LAN channel is socket-backed; the pump loop
    // drains it off the interactive path. The loop only runs for a LAN
    // room — the T32 tests pump manually and keep the deterministic
    // behaviour (decision D6).
    LaunchedEffect(viewModel) {
        if (viewModel.lanBacked) {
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
            is DuelRoomUiState.Lobby -> LobbyPanel(viewModel)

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

            is DuelRoomUiState.Running -> RunningPanel(viewModel)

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
private fun ColumnScope.LobbyPanel(viewModel: DuelRoomViewModel) {
    // The selection is transient view state (docs/ARCHITECTURE.md):
    // the first catalog level starts selected, the tap changes it and
    // «Create room» pins it (decision D4 — the proposal is immutable
    // from here on).
    var selectedLevelId by remember {
        mutableStateOf(viewModel.campaign.levels.firstOrNull()?.id)
    }
    Text(
        text = stringResource(R.string.duel_lobby_title),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_lobby_title"),
    )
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
            if (levelId != null) viewModel.createRoom(levelId)
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("duel_create"),
    ) {
        Text(text = stringResource(R.string.duel_create))
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = { viewModel.joinRoom() },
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

/** The round is running: the board renders, T32 wires no placement. */
@Composable
private fun ColumnScope.RunningPanel(viewModel: DuelRoomViewModel) {
    Text(
        text = stringResource(R.string.duel_running),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("duel_running"),
    )
    Spacer(Modifier.height(12.dp))
    DuelBoard(viewModel)
}

/**
 * The room board: [BoardGrid] over the local mirror state, with every
 * input a no-op and no shape selected — the grid never becomes
 * interactive in T32 (decision D7; AC-6 gating).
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
                onCellTap = { _, _ -> }, // T32: placement is T34's job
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
 */
@Composable
private fun ColumnScope.ConnectionFailedPanel(
    reason: String,
    onRetry: () -> Unit,
    onExit: () -> Unit,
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