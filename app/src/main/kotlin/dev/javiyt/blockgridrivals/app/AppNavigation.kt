package dev.javiyt.blockgridrivals.app

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult

/**
 * The routes of the app (docs/tasks/T15.md): Home offers Free and
 * Adventure; the chapter map lists the Adventure levels; the game
 * routes host [GameRoot]. Navigation is transient view state
 * (docs/ARCHITECTURE.md): the route survives a configuration change
 * through [rememberSaveable] and is never stored in [GameViewModel] nor
 * persisted. There is no navigation component: the app has one Activity,
 * one ViewModel and a single declarative interface.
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
}

/** Saves the route as a String so [rememberSaveable] can bundle it. */
private val AppRouteSaver = Saver<AppRoute, String>(
    save = { route ->
        when (route) {
            AppRoute.Home -> "home"
            AppRoute.ChapterMap -> "map"
            AppRoute.FreeGame -> "free"
            is AppRoute.CampaignGame -> "campaign:${route.levelId}"
        }
    },
    restore = { text ->
        when {
            text == "map" -> AppRoute.ChapterMap
            text == "free" -> AppRoute.FreeGame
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
 */
@Composable
fun AppRoot(
    viewModel: GameViewModel,
    campaignResult: CampaignLoadResult,
    modifier: Modifier = Modifier,
) {
    var route by rememberSaveable(stateSaver = AppRouteSaver) {
        mutableStateOf<AppRoute>(AppRoute.Home)
    }
    val progressStore = viewModel.progressStore

    // Keep the Back behavior: Back returns to Home from every route but
    // Home, where the system Back keeps exiting the app.
    if (route != AppRoute.Home) {
        BackHandler { route = AppRoute.Home }
    }

    when (route) {
        AppRoute.Home -> HomeScreen(
            adventureAvailable =
                campaignResult is CampaignLoadResult.Success && progressStore != null,
            onFree = {
                // The Free session is created or resumed here, never
                // during a recomposition (docs/ARCHITECTURE.md).
                viewModel.startFree()
                route = AppRoute.FreeGame
            },
            onAdventure = { route = AppRoute.ChapterMap },
            modifier = modifier,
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
            modifier = modifier,
        )
    }
}