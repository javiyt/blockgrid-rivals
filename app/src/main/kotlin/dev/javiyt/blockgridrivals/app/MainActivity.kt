package dev.javiyt.blockgridrivals.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.engine.EngineInfo
import dev.javiyt.blockgridrivals.engine.boot

/**
 * Start screen of T01: shows «Preparing the board» while later
 * tasks build the board and the tray. Offline, without
 * permissions and without game logic (out of scope of T01).
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dependency :app → :engine: the boot of the pure engine is used here.
        val engineInfo: EngineInfo = boot()
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    PreparingBoard(engineInfo = engineInfo)
                }
            }
        }
    }
}

@Composable
private fun PreparingBoard(engineInfo: EngineInfo) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = stringResource(R.string.preparing_board))
    }
}
