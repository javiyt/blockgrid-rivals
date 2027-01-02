package dev.javiyt.blockgridrivals.app

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothPermissionRequest
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPermissionRequest
import dev.javiyt.blockgridrivals.app.duel.DuelRoomScreen
import dev.javiyt.blockgridrivals.app.duel.DuelRoomViewModel
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult

/**
 * The routes of the app (docs/tasks/T15.md): Home offers Free and
 * Adventure; the chapter map lists the Adventure levels; the game
 * routes host [GameRoot]; the rewards route hosts the stamp calendar
 * and the mosaic gallery (docs/tasks/T20.md). Navigation is transient
 * view state (docs/ARCHITECTURE.md): the route survives a configuration
 * change through [rememberSaveable] and is never stored in
 * [GameViewModel] nor persisted. There is no navigation component: the
 * app has one Activity, one ViewModel and a single declarative
 * interface.
 */
sealed interface AppRoute {

    /** Home with the Free, Adventure and Daily entries (T15, point 1). */
    data object Home : AppRoute

    /** The chapter panels of the Adventure map (T15, point 2). */
    data object ChapterMap : AppRoute

    /** The Free mode session inside [GameRoot] (Free keeps its rules). */
    data object FreeGame : AppRoute

    /** The Adventure session of level [levelId] inside [GameRoot]. */
    data class CampaignGame(val levelId: String) : AppRoute

    /**
     * The local daily challenge session inside [GameRoot]
     * (docs/tasks/T19.md). The route carries no parameters: the day
     * lives in the session ([GameState.challengeDate]), so the route
     * survives a configuration change without a calendar value.
     */
    data object DailyGame : AppRoute

    /**
     * The rewards of the wins (docs/tasks/T20.md): the stamp calendar
     * and the mosaic gallery. The route carries no parameters: the
     * stamps and the unlocks live in the models, so the route survives
     * a configuration change without a value.
     */
    data object Rewards : AppRoute

    /**
     * The tutorial of docs/tasks/T22.md: the three isolated exercises.
     * The route carries no parameters — the exercises and the offered
     * flag live in [TutorialViewModel] and its store — so the route
     * survives a configuration change without a value.
     */
    data object Tutorial : AppRoute

    /**
     * The feedback settings of docs/tasks/T24.md: the four
     * independent switches (effects, sound, vibration and reduced
     * motion). The route carries no parameters — the switches live in
     * [GameViewModel.settings] — so the route survives a configuration
     * change without a value.
     */
    data object Settings : AppRoute

    /**
     * The local duel room of docs/tasks/T32.md (issue #32): the room
     * state lives in [DuelRoomViewModel], so the route carries no
     * parameters and survives a configuration change without a value.
     */
    data object DuelRoom : AppRoute
}

/** Saves the route as a String so [rememberSaveable] can bundle it. */
private val AppRouteSaver = Saver<AppRoute, String>(
    save = { route ->
        when (route) {
            AppRoute.Home -> "home"
            AppRoute.ChapterMap -> "map"
            AppRoute.FreeGame -> "free"
            is AppRoute.CampaignGame -> "campaign:${route.levelId}"
            AppRoute.DailyGame -> "daily"
            AppRoute.Rewards -> "rewards"
            AppRoute.Tutorial -> "tutorial"
            AppRoute.Settings -> "settings"
            AppRoute.DuelRoom -> "duel"
        }
    },
    restore = { text ->
        when {
            text == "map" -> AppRoute.ChapterMap
            text == "free" -> AppRoute.FreeGame
            text == "daily" -> AppRoute.DailyGame
            text == "rewards" -> AppRoute.Rewards
            text == "tutorial" -> AppRoute.Tutorial
            text == "settings" -> AppRoute.Settings
            text == "duel" -> AppRoute.DuelRoom
            text.startsWith("campaign:") -> AppRoute.CampaignGame(text.removePrefix("campaign:"))
            else -> AppRoute.Home
        }
    },
)

/**
 * Container of the app (docs/tasks/T15.md, point 1): it switches
 * [HomeScreen], [ChapterMapScreen] and [GameRoot] according to the
 * transient route.
 *
 * Back behavior («Keep the Back behavior», T15, point 1): from Home the
 * system Back exits the app, the behavior since T08; from every other
 * route the system Back returns to Home. The route changes only inside
 * view callbacks, never during a recomposition (docs/ARCHITECTURE.md).
 *
 * The locked-level guard lives in the model: [GameViewModel.startCampaign]
 * rejects a locked level, so direct navigation can never open one
 * (T15, point 3). The route to [AppRoute.CampaignGame] changes only
 * when the session actually started.
 *
 * T18 (docs/tasks/T18.md, AC-5/AC-7): Home observes the saved sessions
 * of the model — «Continue» resumes the saved Free or campaign session
 * and the route changes only when the session is actually restored;
 * the confirmed «New game» discards the saved Free session first. The
 * save-issue notices (corrupt, future version, IO error) are wired to
 * the explicit reset of the model. Back keeps pausing the session: the
 * ViewModel and the session survive the route change.
 *
 * T24 (docs/tasks/T24.md) adds the Settings route and the feedback
 * wiring: Home opens the four independent switches, every flip goes
 * through [GameViewModel.updateSetting] (document-level data) and the
 * [sound] channel is injected into the game routes ([NoGameSound] by
 * default, so the existing call sites keep compiling).
 *
 * T32 (docs/tasks/T32.md, issue #32) adds the duel room route: the
 * room state lives in [DuelRoomViewModel] (injected `null` in
 * production until T33 (#33) supplies the LAN channel source), the
 * Home duel entry opens it only when it is present, and leaving the
 * route — the system Back or the explicit exits — releases the room
 * (the release is idempotent). The release never happens on a mere
 * composition dispose: a configuration change disposes and re-emits
 * the composition, and the room must survive it (AC-7), so the route
 * exit — not the dispose — owns the release.
 */
@Composable
fun AppRoot(
    viewModel: GameViewModel,
    campaignResult: CampaignLoadResult,
    /**
     * The tutorial ViewModel of docs/tasks/T22.md. Optional with a
     * default so the existing call sites and the instrumented tests
     * that never open the tutorial keep compiling; production always
     * injects it (MainActivity), and the Home entry navigates only
     * when it is present.
     */
    tutorialViewModel: TutorialViewModel? = null,
    /**
     * The audio channel of the feedback (docs/tasks/T24.md). Optional
     * with a default so the existing call sites and the instrumented
     * tests keep compiling; production injects the tone generator
     * (MainActivity), which releases its resources on exit.
     */
    sound: GameSound = NoGameSound,
    /**
     * The duel room ViewModel of docs/tasks/T32.md (issue #32).
     * Optional with a default so the existing call sites and the
     * instrumented tests keep compiling; production injects it since
     * T33 (#33) with the LAN transport — the Home duel entry stays
     * disabled with an explanation while it is `null` (a catalog
     * failure, no invented connection in production).
     */
    duelRoomViewModel: DuelRoomViewModel? = null,
    /**
     * The `BLUETOOTH_CONNECT` runtime-permission gate of T36 (issue
     * #36 point 1): production injects the Activity launcher (API ≥ 31
     * only, prompted when the user selects the Bluetooth duel mode);
     * optional with a default so the instrumented tests keep
     * compiling.
     */
    bluetoothPermissionRequest: BluetoothPermissionRequest? = null,
    /**
     * The Wi-Fi Direct discovery-permission gate of T37 (issue #37
     * point 1): production injects the Activity launcher (NEARBY_WIFI_DEVICES
     * on API ≥ 33, ACCESS_FINE_LOCATION below, prompted when the user
     * selects the Wi-Fi Direct duel mode); optional with a default so
     * the instrumented tests keep compiling.
     */
    wifiP2pPermissionRequest: WifiP2pPermissionRequest? = null,
    modifier: Modifier = Modifier,
) {
    var route by rememberSaveable(stateSaver = AppRouteSaver) {
        mutableStateOf<AppRoute>(AppRoute.Home)
    }
    val progressStore = viewModel.progressStore
    val savedSessions by viewModel.savedSessions.collectAsState()
    val saveIssue by viewModel.saveIssue.collectAsState()
    // The feedback preferences of the settings screen (T24): document-
    // level data observed here so every flip recomposes the screen.
    val settings by viewModel.settings.collectAsState()

    // Keep the Back behavior: Back returns to Home from every route but
    // Home, where the system Back keeps exiting the app. Leaving the
    // duel room releases it (T32, AC-7); the release is idempotent and
    // a ViewModel without a room is a no-op, so the Back of any other
    // route never fabricates a cancellation state.
    if (route != AppRoute.Home) {
        BackHandler {
            if (route == AppRoute.DuelRoom) {
                duelRoomViewModel?.exitRoom()
            }
            route = AppRoute.Home
        }
    }

    when (route) {
        AppRoute.Home -> HomeScreen(
            adventureAvailable =
                campaignResult is CampaignLoadResult.Success && progressStore != null,
            duelAvailable = duelRoomViewModel != null,
            onFree = {
                // The Free session is created or resumed here, never
                // during a recomposition (docs/ARCHITECTURE.md).
                viewModel.startFree()
                route = AppRoute.FreeGame
            },
            onAdventure = { route = AppRoute.ChapterMap },
            onDuel = {
                // The duel room (T32): entering the route returns the
                // room to a fresh lobby — a previous cancel leaves a
                // terminal state that would otherwise block the entry —
                // and the route changes only when the room ViewModel is
                // present; production injects `null` until T33 (#33)
                // supplies the LAN channel source.
                if (duelRoomViewModel != null) {
                    duelRoomViewModel.recreate()
                    route = AppRoute.DuelRoom
                }
            },
            modifier = modifier,
            canContinueFree = savedSessions.canContinueFree,
            onContinueFree = {
                // «Continue» restores the saved Free session (T18,
                // AC-1/AC-5); the route changes only when the session
                // is actually restored.
                if (viewModel.resumeFree()) {
                    route = AppRoute.FreeGame
                }
            },
            onNewGameFree = {
                // The confirmed «New game» discards the saved Free
                // session (T18, AC-5) and starts a fresh one; the
                // discard is a document without the Free slot, so the
                // paused session never comes back. `forceNew` avoids
                // resuming a stale playing session still published.
                viewModel.discardSave(GameMode.FREE)
                viewModel.startFree(forceNew = true)
                route = AppRoute.FreeGame
            },
            canContinueCampaign = savedSessions.campaign != null,
            onContinueCampaign = {
                // «Continue» resumes the saved campaign level (T18,
                // AC-7): the level is resolved from the loaded catalog
                // and the model respects the unlock gate. The route
                // changes only when the session is actually restored.
                val resume = savedSessions.campaign
                val campaign = (campaignResult as? CampaignLoadResult.Success)?.campaign
                if (resume != null && campaign != null) {
                    val level = campaign.levels.firstOrNull { it.id == resume.levelId }
                    if (level != null && viewModel.resumeCampaign(level)) {
                        route = AppRoute.CampaignGame(level.id)
                    }
                }
            },
            onDaily = {
                // The daily challenge (T19): the model picks the level
                // of the day from the catalog and the injected date
                // source; the route changes only when the session
                // actually started (the same contract as Free and
                // campaign).
                val campaign = (campaignResult as? CampaignLoadResult.Success)?.campaign
                if (campaign != null && viewModel.startDaily(campaign, campaign.version)) {
                    route = AppRoute.DailyGame
                }
            },
            canContinueDaily = savedSessions.daily != null,
            onContinueDaily = {
                // «Continue» resumes the saved daily session with the
                // start date it was saved with (T19): restoring at
                // midnight preserves the date. The route changes only
                // when the session is actually restored.
                val campaign = (campaignResult as? CampaignLoadResult.Success)?.campaign
                if (campaign != null && viewModel.resumeDaily(campaign)) {
                    route = AppRoute.DailyGame
                }
            },
            onRewards = {
                // The rewards of the wins (T20): the stamp calendar and
                // the mosaic gallery. The entry needs no session and no
                // catalog, so the route changes unconditionally.
                route = AppRoute.Rewards
            },
            onTutorial = {
                // The tutorial (T22): user-initiated from Home — the
                // app never forces it on launch (issue out-of-scope).
                // The route changes only when the tutorial ViewModel is
                // present (production always injects it).
                if (tutorialViewModel != null) {
                    route = AppRoute.Tutorial
                }
            },
            onSettings = {
                // The feedback settings (T24): the four independent
                // switches. The entry needs no session and no catalog,
                // so the route changes unconditionally.
                route = AppRoute.Settings
            },
            saveIssue = saveIssue,
            onResetCorruptedSave = { viewModel.resetCorruptedSave() },
        )

        AppRoute.ChapterMap -> ChapterMapScreen(
            campaignResult = campaignResult,
            progressStore = progressStore,
            onPlayLevel = { level, contentVersion ->
                if (viewModel.startCampaign(level, contentVersion)) {
                    route = AppRoute.CampaignGame(level.id)
                }
            },
            modifier = modifier,
        )

        AppRoute.Rewards -> RewardsScreen(
            viewModel = viewModel,
            campaignResult = campaignResult,
            modifier = modifier,
        )

        AppRoute.Tutorial -> tutorialViewModel?.let { tutorial ->
            // The tutorial of T22: the isolated exercises. Exit — and
            // the system Back of the BackHandler above — return to
            // Home; the tutorial never mutates the live session (AC-3).
            TutorialRoot(
                viewModel = tutorial,
                onExit = { route = AppRoute.Home },
                modifier = modifier,
            )
        }

        AppRoute.Settings -> SettingsScreen(
            settings = settings,
            onSettingChange = { setting, enabled ->
                // Every flip goes through the model (T24, AC-4): the
                // switch updates the in-memory flow and, when a save
                // document exists, the preferences ride the save
                // transaction.
                viewModel.updateSetting(setting, enabled)
            },
            modifier = modifier,
        )

        AppRoute.DuelRoom -> duelRoomViewModel?.let { duel ->
            // The duel room (T32): the room lives in the ViewModel, so
            // a rotation recomposes this screen over the same room and
            // the same route (AC-7) — the composition dispose never
            // releases it. Leaving the route (the Back handler above or
            // the explicit exits below) releases the room; the release
            // is idempotent, so a ViewModel without a room never
            // fabricates a cancellation state.
            DuelRoomScreen(
                viewModel = duel,
                onExit = {
                    // AC-3b/AC-7: cancel releases the room first, then
                    // the route changes.
                    duel.cancel()
                    route = AppRoute.Home
                },
                bluetoothPermissionRequest = bluetoothPermissionRequest,
                wifiP2pPermissionRequest = wifiP2pPermissionRequest,
                modifier = modifier,
            )
        }

        AppRoute.DailyGame -> GameRoot(
            viewModel = viewModel,
            onBackToMap = {
                // The daily session has no map: the secondary exit is
                // Home (the Back behavior already returns there).
                route = AppRoute.Home
            },
            onNextLevel = {},
            sound = sound,
            modifier = modifier,
        )

        AppRoute.FreeGame, is AppRoute.CampaignGame -> GameRoot(
            viewModel = viewModel,
            onBackToMap = {
                // «Continue after each victory» (T16, point 2): the map
                // button leaves the session for the chapter map; the
                // progress recorded by the ViewModel is already visible
                // there (T15).
                route = AppRoute.ChapterMap
            },
            onNextLevel = { levelId ->
                // The next level (T16, point 2): resolved from the
                // loaded catalog and gated by the unlock guard of the
                // model, exactly like the map (T15, point 3): the route
                // changes only when the session actually started. A
                // victory already recorded the unlock, so the successor
                // of a won level is always startable here; the guard
                // stays as defense in depth.
                val campaign = (campaignResult as? CampaignLoadResult.Success)?.campaign
                if (campaign != null) {
                    val next = campaign.levels.firstOrNull { it.id == levelId }
                    if (next != null && viewModel.startCampaign(next, campaign.version)) {
                        route = AppRoute.CampaignGame(levelId)
                    }
                }
            },
            sound = sound,
            modifier = modifier,
        )
    }
}