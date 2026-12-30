package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.javiyt.blockgridrivals.R

/**
 * Home of the app (docs/tasks/T15.md, point 1: «Create home with access
 * to Free and Adventure. Reserve the Daily integration for T19»): the
 * Free and Adventure entries, and the Daily entry reserved but disabled
 * («coming soon», no logic — T19 owns it).
 *
 * Every entry carries a test tag and the texts come from resources; the
 * availability of Adventure is published as `enabled` semantics, so the
 * instrumented tests never depend on colors. When the campaign catalog
 * could not be loaded, Adventure stays disabled and explains it
 * (docs/tasks/T12.md, point 3: «An error must leave Free available» —
 * Free never consults the catalog).
 *
 * T18 (docs/tasks/T18.md, AC-5/AC-7/AC-8) adds the resume UI: while a
 * session of a mode is saved and playing, «Continue» resumes it and
 * «New game» asks for a discard confirmation before starting a fresh
 * one (cancelling the dialog writes nothing). The save-issue notices
 * explain a corrupt document — with the explicit reset that acknowledges
 * it —, a future version or an unreadable file. Every addition carries
 * a default, so the existing call sites and tests keep compiling.
 */
@Composable
fun HomeScreen(
    adventureAvailable: Boolean,
    onFree: () -> Unit,
    onAdventure: () -> Unit,
    modifier: Modifier = Modifier,
    /** A saved Free session is playing: «Continue»/«New game» replace «Free». */
    canContinueFree: Boolean = false,
    /** «Continue» resumes the saved Free session (AC-1/AC-5). */
    onContinueFree: () -> Unit = {},
    /** The confirmed «New game»: the caller discards and starts fresh. */
    onNewGameFree: () -> Unit = {},
    /** A saved campaign session is playing: «Continue» resumes its level. */
    canContinueCampaign: Boolean = false,
    /** «Continue» resumes the saved campaign session (AC-7). */
    onContinueCampaign: () -> Unit = {},
    /** Why the saved game could not be offered; `null` when clean (AC-8). */
    saveIssue: SaveIssue? = null,
    /** The explicit reset of a corrupted save (AC-8). */
    onResetCorruptedSave: () -> Unit = {},
) {
    // The discard confirmation of «New game» is transient view state
    // (docs/ARCHITECTURE.md): it is never stored in the model nor
    // persisted, and cancelling it writes nothing (AC-2).
    var showDiscardDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.testTag("home_title"),
        )
        Spacer(Modifier.height(24.dp))
        if (canContinueFree) {
            // AC-5: with a saved playing Free session, Home offers
            // «Continue» and «New game» (with discard confirmation)
            // instead of the plain entry.
            Button(
                onClick = onContinueFree,
                modifier = Modifier.testTag("home_continue_free"),
            ) {
                Text(text = stringResource(R.string.home_continue))
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { showDiscardDialog = true },
                modifier = Modifier.testTag("home_new_game_free"),
            ) {
                Text(text = stringResource(R.string.home_new_game))
            }
        } else {
            Button(
                onClick = onFree,
                modifier = Modifier.testTag("home_free"),
            ) {
                Text(text = stringResource(R.string.home_free))
            }
        }
        Spacer(Modifier.height(12.dp))
        if (canContinueCampaign) {
            // AC-7: the saved campaign session resumes its level; the
            // map entry stays as the «new game» path (choosing another
            // level is the explicit discard, docs/tasks/T18.md D5).
            Button(
                onClick = onContinueCampaign,
                modifier = Modifier.testTag("home_continue_campaign"),
            ) {
                Text(text = stringResource(R.string.home_continue))
            }
            Spacer(Modifier.height(12.dp))
        }
        Button(
            onClick = onAdventure,
            enabled = adventureAvailable,
            modifier = Modifier.testTag("home_adventure"),
        ) {
            Text(text = stringResource(R.string.home_adventure))
        }
        if (!adventureAvailable) {
            // The catalog failed: Adventure explains the error and stays
            // out; Free is never affected (T12, point 3).
            Text(
                text = stringResource(R.string.campaign_unavailable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("campaign_error").padding(top = 4.dp),
            )
        }
        // The save-issue notices (T18, AC-8): each case explains itself;
        // only the corrupt document offers the explicit reset, because
        // the store already replaced the damaged file on read (T17).
        when (saveIssue) {
            is SaveIssue.Corrupted -> {
                Text(
                    text = stringResource(R.string.save_corrupted_notice),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("save_corrupted_notice").padding(top = 8.dp),
                )
                Button(
                    onClick = onResetCorruptedSave,
                    modifier = Modifier.testTag("save_reset").padding(top = 4.dp),
                ) {
                    Text(text = stringResource(R.string.save_reset))
                }
            }

            is SaveIssue.FutureVersion -> Text(
                text = stringResource(R.string.save_future_notice),
                modifier = Modifier.testTag("save_future_notice").padding(top = 8.dp),
            )

            is SaveIssue.IoError -> Text(
                text = stringResource(R.string.save_io_notice),
                modifier = Modifier.testTag("save_io_notice").padding(top = 8.dp),
            )

            null -> Unit
        }
        Spacer(Modifier.height(24.dp))
        // Daily is reserved for T19 (docs/tasks/T15.md, point 1): the
        // entry is visible but disabled, with no logic behind it.
        Button(
            onClick = {},
            enabled = false,
            modifier = Modifier.testTag("home_daily"),
        ) {
            Text(text = stringResource(R.string.home_daily))
        }
        Text(
            text = stringResource(R.string.daily_coming_soon),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("daily_coming_soon"),
        )
    }

    if (showDiscardDialog) {
        // The discard confirmation (AC-5): only the confirmed choice
        // discards the saved session; cancelling writes nothing.
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(text = stringResource(R.string.discard_dialog_title)) },
            text = { Text(text = stringResource(R.string.discard_dialog_message)) },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardDialog = false
                        onNewGameFree()
                    },
                    modifier = Modifier.testTag("discard_confirm"),
                ) {
                    Text(text = stringResource(R.string.discard_confirm))
                }
            },
            dismissButton = {
                Button(
                    onClick = { showDiscardDialog = false },
                    modifier = Modifier.testTag("discard_cancel"),
                ) {
                    Text(text = stringResource(R.string.discard_cancel))
                }
            },
        )
    }
}