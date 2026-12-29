package dev.javiyt.blockgridrivals.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider

/**
 * Single Activity of the app (docs/ARCHITECTURE.md): it hosts the game
 * since T08 (docs/tasks/T08.md). The [GameViewModel] is created through
 * its Factory and survives configuration changes such as rotation, so
 * the deal and the turn are preserved (AC-1). The root consumes the
 * system bar insets so that nothing is cropped (AC-2). Offline, without
 * permissions and without telemetry (AGENTS.md).
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Constructor injection (docs/ARCHITECTURE.md): on recreation the
        // same store re-resolves the same instance with the same deal.
        val viewModel: GameViewModel = ViewModelProvider(
            this,
            GameViewModel.Factory(RandomSeedSource()),
        )[GameViewModel::class.java]
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    GameRoot(viewModel = viewModel, modifier = Modifier.safeDrawingPadding())
                }
            }
        }
    }
}