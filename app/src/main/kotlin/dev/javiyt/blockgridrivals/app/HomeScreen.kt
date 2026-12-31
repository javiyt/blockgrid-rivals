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
 * to Free and Adventure. Reserve the Daily integration for T19»; T19
 * owns the Daily integration): the Free, Adventure and Daily entries.
 * The Daily entry opens the local daily challenge of the day
 * (docs/tasks/T19.md) and follows the same «Continue» pattern as the
 * other modes: while a daily session is saved and playing, «Continue»
 * resumes it with the start date it was saved with (docs/RULES.md:
 * «If the day changes during a game the start date is respected»).
 * The Daily entry needs the campaign catalog (the level of the day
 * comes from it), so it shares the availability of Adventure: a broken
 * catalog leaves Free available and Daily out, like Adventure.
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
 *
 * T20 (docs/tasks/T20.md) adds the Rewards entry: the stamp calendar
 * and the mosaic gallery of the wins. The entry needs no catalog —
 * the stamps are win data, not catalog data — so it stays available
 * even when the catalog is broken (the gallery then explains the
 * catalog error, like Adventure does here).
 *
 * T24 (docs/tasks/T24.md) adds the Settings entry: the four
 * independent feedback switches (effects, sound, vibration and reduced
 * motion). The entry needs no catalog and no store to be reachable —
 * the switches are document-level data applied from memory — so it
 * stays available always, like Rewards and Tutorial.
 *
 * T32 (docs/tasks/T32.md, issue #32) adds the Duel entry: it opens
 * the local duel room. The entry is permanent but disabled while no
 * channel source exists — production injects `null` until T33 (#33)
 * supplies the LAN transport — and it explains the unavailability,
 * like Adventure does with a broken catalog.
 */
@Composable
fun HomeScreen(
    adventureAvailable: Boolean,
    onFree: () -> Unit,
    onAdventure: () -> Unit,
    /**
     * The duel entry availability (docs/tasks/T32.md): true only when
     * a channel source exists. Production injects `null` until T33
     * (#33), so the button stays disabled with an explanation — no
     * invented connection in production (issue out-of-scope clause).
     */
    duelAvailable: Boolean = false,
    /** Opens the duel room (docs/tasks/T32.md). */
    onDuel: () -> Unit = {},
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
    /** Opens the local daily challenge of the day (docs/tasks/T19.md). */
    onDaily: () -> Unit = {},
    /** A saved daily session is playing: «Continue» resumes it (T19). */
    canContinueDaily: Boolean = false,
    /** «Continue» resumes the saved daily session with its stored date (T19). */
    onContinueDaily: () -> Unit = {},
    /** Opens the stamp calendar and the mosaic gallery (docs/tasks/T20.md). */
    onRewards: () -> Unit = {},
    /**
     * Opens the tutorial of docs/tasks/T22.md. The entry is permanent:
     * the app never forces the tutorial on launch (issue out-of-scope),
     * and the only persisted record is whether it was already offered.
     */
    onTutorial: () -> Unit = {},
    /** Opens the feedback settings of docs/tasks/T24.md (T24). */
    onSettings: () -> Unit = {},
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
        Spacer(Modifier.height(12.dp))
        // The duel room (T32, docs/tasks/T32.md): the entry is
        // permanent but only reachable when a channel source exists;
        // production has none until T33 (#33), so the button stays
        // disabled with the explanation (issue out-of-scope clause: no
        // invented connection in production).
        Button(
            onClick = onDuel,
            enabled = duelAvailable,
            modifier = Modifier.testTag("home_duel"),
        ) {
            Text(text = stringResource(R.string.home_duel))
        }
        if (!duelAvailable) {
            // No channel source yet: the entry explains itself instead
            // of opening an empty room (the same enabled-semantics
            // pattern as Adventure — tests never depend on colors).
            Text(
                text = stringResource(R.string.duel_unavailable),
                modifier = Modifier.testTag("duel_unavailable").padding(top = 4.dp),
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
        // The daily challenge (T19): the entry opens the level of the
        // day from the catalog; it needs the catalog like Adventure,
        // so a broken catalog keeps it out (Free is never affected).
        // A saved playing daily session offers «Continue» first, the
        // same pattern as Free and campaign (T18, AC-5/AC-7).
        if (canContinueDaily) {
            Button(
                onClick = onContinueDaily,
                modifier = Modifier.testTag("home_continue_daily"),
            ) {
                Text(text = stringResource(R.string.home_continue))
            }
            Spacer(Modifier.height(12.dp))
        }
        Button(
            onClick = onDaily,
            enabled = adventureAvailable,
            modifier = Modifier.testTag("home_daily"),
        ) {
            Text(text = stringResource(R.string.home_daily))
        }
        Spacer(Modifier.height(12.dp))
        // The rewards of the wins (T20): the stamp calendar and the
        // mosaic gallery. The entry needs no catalog — the stamps are
        // win data — so it stays available even when the catalog is
        // broken; the gallery explains the catalog error there.
        Button(
            onClick = onRewards,
            modifier = Modifier.testTag("home_rewards"),
        ) {
            Text(text = stringResource(R.string.home_rewards))
        }
        Spacer(Modifier.height(12.dp))
        // The tutorial (T22): three brief exercises that teach placing,
        // chaining and collecting gems. The entry is permanent — the
        // app never forces the tutorial on launch (issue out-of-scope);
        // it needs no catalog, so it stays available even when the
        // catalog is broken, like Rewards.
        Button(
            onClick = onTutorial,
            modifier = Modifier.testTag("home_tutorial"),
        ) {
            Text(text = stringResource(R.string.home_tutorial))
        }
        Spacer(Modifier.height(12.dp))
        // The feedback settings (T24): the four independent switches of
        // effects, sound, vibration and reduced motion. The entry needs
        // no catalog, like Rewards and Tutorial.
        Button(
            onClick = onSettings,
            modifier = Modifier.testTag("home_settings"),
        ) {
            Text(text = stringResource(R.string.home_settings))
        }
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