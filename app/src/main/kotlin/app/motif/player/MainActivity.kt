package app.motif.player

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.designsystem.MotifTheme
import app.motif.designsystem.ThemeMode
import app.motif.playback.WidgetProvider
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val model: PlayerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) processIntent(intent)
        enableEdgeToEdge()
        setContent {
            val settings by model.preferences.collectAsStateWithLifecycle()
            val prefs = settings
            ReportDrawnWhen { prefs != null }
            val alerts = remember { SnackbarHostState() }
            LaunchedEffect(alerts) {
                for (message in model.messages) alerts.showSnackbar(message)
            }

            MotifTheme(prefs?.mode ?: ThemeMode.System, prefs?.dynamic == true) {
                val dark = MaterialTheme.colorScheme.surface.luminance() < 0.45f
                LaunchedEffect(dark) {
                    val bars = SystemBarStyle.auto(0, 0) { dark }
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                }
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        when {
                            prefs == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                            !prefs.setupComplete -> WelcomeScreen(model::completeSetup)
                            else -> MotifNavigation(model, prefs)
                        }
                        SnackbarHost(alerts, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(intent: Intent) {
        when (intent.action) {
            WidgetProvider.ACTION_OPEN_PLAYER -> model.openPlayer()
            Intent.ACTION_SEND -> if (intent.type == "text/plain") {
                val link = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.take(4096)?.toString() ?: return
                model.sharePlaylist(link)
                setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            }
        }
    }
}
