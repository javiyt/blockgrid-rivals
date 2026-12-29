package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
 */
@Composable
fun HomeScreen(
    adventureAvailable: Boolean,
    onFree: () -> Unit,
    onAdventure: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
        Button(
            onClick = onFree,
            modifier = Modifier.testTag("home_free"),
        ) {
            Text(text = stringResource(R.string.home_free))
        }
        Spacer(Modifier.height(12.dp))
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
}