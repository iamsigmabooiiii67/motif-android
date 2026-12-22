package app.motif.porter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.motif.designsystem.MotifTheme
import app.motif.designsystem.ThemeMode

/** Hosts both the launcher and the one-time Spotify return in a single task. */
public class PorterActivity : ComponentActivity() {
    private val model by viewModels<PorterViewModel> {
        viewModelFactory { initializer { PorterViewModel(applicationContext) } }
    }
    private val createDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { model.save(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleLaunch(intent)
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val login = state.loginUrl?.takeIf { state.waiting && state.progress == null }
            LaunchedEffect(login) {
                if (login != null) model.browserOpened(openBrowser(login))
            }
            MotifTheme(mode = ThemeMode.System, dynamic = false) {
                PorterScreen(
                    state = state,
                    model = model,
                    open = { if (!openBrowser(Uri.parse(it))) model.showError("No app could open this link.") },
                    save = ::chooseFile,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunch(intent)
    }

    private fun handleLaunch(incoming: Intent) {
        val callback = incoming.data?.takeIf { incoming.action == Intent.ACTION_VIEW }
        setIntent(Intent(this, PorterActivity::class.java).setAction(Intent.ACTION_MAIN))
        model.open(callback)
    }

    private fun openBrowser(uri: Uri): Boolean = try {
        startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun chooseFile(name: String) {
        try {
            createDocument.launch(name)
        } catch (_: ActivityNotFoundException) {
            model.showError("Enable Android's document picker to save the JSON file.")
        } catch (_: SecurityException) {
            model.showError("Android blocked the file picker. Check the device's file access settings.")
        }
    }
}
