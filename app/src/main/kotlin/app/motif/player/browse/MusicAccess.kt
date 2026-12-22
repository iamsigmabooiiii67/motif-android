package app.motif.player.browse

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.library.MusicScanner

internal fun audioMimeTypes() = arrayOf("audio/*", "application/ogg")

internal inline fun openActivity(actions: SongActions, launch: () -> Unit) {
    try {
        launch()
    } catch (_: ActivityNotFoundException) {
        actions.message("No app is available to open this.")
    } catch (_: SecurityException) {
        actions.message("Android blocked access. Try a different app or file.")
    }
}

internal class MusicAccess(
    val chooseFiles: () -> Unit,
    val addFolder: () -> Unit,
    val scan: () -> Unit,
    val granted: Boolean,
    val denied: Boolean,
    val needsSettings: Boolean,
    val status: String?,
)

@Composable
internal fun rememberMusicAccess(scanner: MusicScanner, actions: SongActions): MusicAccess {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
    fun hasAccess() = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    var granted by rememberSaveable { mutableStateOf(hasAccess()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val status by scanner.status.collectAsStateWithLifecycle()
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        denied = !allowed
        if (allowed && !granted) scanner.refresh()
        granted = allowed
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val allowed = hasAccess()
        if (allowed && !granted) scanner.refresh()
        if (allowed) denied = false
        granted = allowed
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scanner.addFolder(uri)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scanner.addFiles(uris)
    }
    val needsSettings = denied && activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    return MusicAccess(
        chooseFiles = { openActivity(actions) { files.launch(audioMimeTypes()) } },
        addFolder = { openActivity(actions) { folder.launch(null) } },
        scan = {
            openActivity(actions) {
                when {
                    granted -> scanner.refresh()
                    needsSettings -> context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                    )
                    else -> request.launch(permission)
                }
            }
        },
        granted = granted,
        denied = denied,
        needsSettings = needsSettings,
        status = status,
    )
}

@Composable
internal fun FileButtons(access: MusicAccess) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val stack = maxWidth < 238.dp * scale
        val showAddIcon = stack || maxWidth >= 264.dp * scale
        val padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        @Composable fun Buttons(modifier: Modifier) {
            Button(onClick = access.chooseFiles, modifier = modifier.heightIn(min = 48.dp), contentPadding = padding) {
                Text("Choose files")
            }
            OutlinedButton(onClick = access.addFolder, modifier = modifier.heightIn(min = 48.dp), contentPadding = padding) {
                if (showAddIcon) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text("Add folder")
            }
        }
        if (stack) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Buttons(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Buttons(Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun ScanOptions(access: MusicAccess, showStatus: Boolean = true) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
        val label = when {
            access.granted -> "Scan again"
            access.needsSettings -> "Open app settings"
            access.denied -> "Allow music access"
            else -> "Scan device"
        }
        TextButton(onClick = access.scan, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Icon(if (access.granted) Icons.Rounded.Refresh else Icons.Rounded.Search, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
        val message = when {
            access.denied -> "Music access is off. You can still choose files or add a folder."
            !access.granted -> "Allow access to find all the music on this device."
            else -> null
        }
        if (message != null) Hint(message)
        if (showStatus) access.status?.takeIf(String::isNotBlank)?.let { ScanStatus(it) }
    }
}

@Composable
internal fun ScanStatus(status: String) {
    Text(
        status,
        modifier = Modifier.padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun MusicAccessDialog(access: MusicAccess, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add music") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FileButtons(access)
                ScanOptions(access)
            }
        },
        confirmButton = { TextButton(close) { Text("Done") } },
    )
}
