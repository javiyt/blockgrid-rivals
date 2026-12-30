package dev.javiyt.blockgridrivals.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.javiyt.blockgridrivals.R

/**
 * The feedback settings of docs/tasks/T24.md (issue #24): four
 * independent switches — visual effects, sound, vibration and reduced
 * motion — backed by the document-level preferences of the save
 * ([GameViewModel.updateSetting]). The screen reads the current values
 * from the [FeedbackSettings] it is given and writes every flip
 * through the callback, so the preferences persist through the save
 * transaction (AC-4) and the game never depends on the store to apply
 * them (AC-2: with all the switches off the game plays the same,
 * without audio nor vibration).
 *
 * Reduced motion is the instant visual alternative of the issue: with
 * it on, the clear feedback keeps the points information without
 * animation (AC-2). The switches are independent (AC-3): turning one
 * off never changes the behaviour of the others.
 *
 * Every switch carries a test tag and its label as content
 * description, and the texts come from resources, like the rest of
 * the app (norm of the instrumented tests: assertions by tag and
 * content description, never by colors).
 */
@Composable
fun SettingsScreen(
    settings: FeedbackSettings,
    onSettingChange: (FeedbackSetting, Boolean) -> Unit,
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
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.testTag("settings_title"),
        )
        Spacer(Modifier.height(24.dp))
        SettingSwitch(
            label = stringResource(R.string.setting_effects),
            description = stringResource(R.string.setting_effects_description),
            enabled = settings.effects,
            onEnabledChange = { onSettingChange(FeedbackSetting.EFFECTS, it) },
            testTag = "setting_effects",
        )
        Spacer(Modifier.height(12.dp))
        SettingSwitch(
            label = stringResource(R.string.setting_sound),
            description = stringResource(R.string.setting_sound_description),
            enabled = settings.sound,
            onEnabledChange = { onSettingChange(FeedbackSetting.SOUND, it) },
            testTag = "setting_sound",
        )
        Spacer(Modifier.height(12.dp))
        SettingSwitch(
            label = stringResource(R.string.setting_vibration),
            description = stringResource(R.string.setting_vibration_description),
            enabled = settings.vibration,
            onEnabledChange = { onSettingChange(FeedbackSetting.VIBRATION, it) },
            testTag = "setting_vibration",
        )
        Spacer(Modifier.height(12.dp))
        SettingSwitch(
            label = stringResource(R.string.setting_reduced_motion),
            description = stringResource(R.string.setting_reduced_motion_description),
            enabled = settings.reducedMotion,
            onEnabledChange = { onSettingChange(FeedbackSetting.REDUCED_MOTION, it) },
            testTag = "setting_reduced_motion",
        )
    }
}

/**
 * One row of the settings screen: the label and its description on
 * the left, the switch on the right. The switch carries the test tag
 * and the label as content description, so the instrumented tests and
 * TalkBack identify it by tag and words, never by position or color.
 */
@Composable
private fun SettingSwitch(
    label: String,
    description: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onEnabledChange,
            modifier = Modifier
                .testTag(testTag)
                .semantics { contentDescription = label },
        )
    }
}