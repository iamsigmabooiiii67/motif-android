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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.motif.designsystem.MotifTheme
import app.motif.designsystem.ThemeMode

private const val SPOTIFY_EXPORT = "spotify_export"

/** Hosts both the launcher and the one-time Spotify return in a single task. */
public class PorterActivity : ComponentActivity() {
    private var exporting by mutableStateOf(false)
    private val model by viewModels<PorterViewModel> {
        viewModelFactory { initializer { PorterViewModel(applicationContext) } }
    }
    private val createDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { model.save(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleLaunch(intent, restoreExport = savedInstanceState?.getBoolean(SPOTIFY_EXPORT) == true)
        setContent {
            var link by rememberSaveable { mutableStateOf("") }
            MotifTheme(mode = ThemeMode.System, dynamic = false) {
                if (!exporting) {
                    PorterScreen(
                        link = link,
                        changeLink = { link = it },
                        send = ::openPlayer,
                        open = { openBrowser(Uri.parse(it)) },
                        spotify = { openExport() },
                    )
                    return@MotifTheme
                }

                val state by model.state.collectAsStateWithLifecycle()
                val login = state.loginUrl?.takeIf { state.waiting && state.progress == null }
                LaunchedEffect(login) {
                    if (login != null) model.browserOpened(openBrowser(login))
                }
                SpotifyExport(
                    state = state,
                    model = model,
                    open = { if (!openBrowser(Uri.parse(it))) model.showError("No app could open this link.") },
                    save = ::chooseFile,
                    back = { exporting = false },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (exporting) {
            val state = model.state.value
            outState.putBoolean(SPOTIFY_EXPORT, isChangingConfigurations || state.waiting || state.connected)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunch(intent)
    }

    private fun handleLaunch(incoming: Intent, restoreExport: Boolean = false) {
        val callback = incoming.data?.takeIf {
            incoming.action == Intent.ACTION_VIEW && it.toString().substringBefore('?') == REDIRECT
        }
        setIntent(Intent(this, PorterActivity::class.java).setAction(Intent.ACTION_MAIN))
        if (callback != null || restoreExport) openExport(callback) else exporting = false
    }

    private fun openExport(callback: Uri? = null) {
        model.open(callback)
        exporting = true
    }

    private fun openPlayer(link: String): Boolean = tryLaunch(
        Intent(Intent.ACTION_SEND).apply {
            setClassName("app.motif.player", "app.motif.player.MainActivity")
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, link)
        },
    )

    private fun openBrowser(uri: Uri): Boolean =
        tryLaunch(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))

    private fun tryLaunch(intent: Intent): Boolean = try {
        startActivity(intent)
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
