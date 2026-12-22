package app.motif.download

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Direct files, licensed catalogs and private servers share one device-local queue. */
@Composable
fun DownloadsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val queue = remember(context) { DownloadQueue.get(context) }
    val snapshot by queue.state.collectAsStateWithLifecycle()
    val notice by queue.notice.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snacks = remember { SnackbarHostState() }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    var loadFailed by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<DownloadSource?>(null) }
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(FileDraft()) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    var history by rememberSaveable { mutableStateOf(false) }
    var canWrite by remember { mutableStateOf(context.canSaveMusic()) }
    var askedStorage by rememberSaveable { mutableStateOf(false) }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val notifications = remember(context) { context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }
    var notificationsOn by remember { mutableStateOf(notifications.areNotificationsEnabled()) }

    fun perform(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: DownloadProblem) {
                queue.notice.value = e.explanation
            } catch (_: Exception) {
                queue.notice.value = "Couldn't update downloads. Check permissions and free space, then try again."
            }
        }
    }

    LaunchedEffect(queue, loadFailed) {
        if (loadFailed) return@LaunchedEffect
        try {
            queue.load()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    LaunchedEffect(notice) {
        val text = notice ?: return@LaunchedEffect
        snacks.currentSnackbarData?.dismiss()
        snacks.showSnackbar(text)
        queue.notice.compareAndSet(text, null)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canWrite = context.canSaveMusic()
        notificationsOn = notifications.areNotificationsEnabled()
    }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        canWrite = it
        askedStorage = true
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsOn = it
        if (!it) queue.notice.value = "Notifications are off. You can still follow progress here."
    }
    val saveLyrics = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = exportId
        exportId = null
        if (id != null && uri != null) perform {
            queue.saveLyrics(id, uri)
            queue.notice.value = "Lyrics saved."
        }
    }

    fun permissionSettings() {
        perform {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    }
    fun allowStorage() {
        if (askedStorage) permissionSettings() else storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !askedNotifications &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else permissionSettings()
    }
    suspend fun start(replace: Boolean = false) {
        context.scheduleTransfers(queue, lifecycle, replace)
        if (Build.VERSION.SDK_INT >= 33 && !notificationsOn && !askedNotifications &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) allowNotifications()
    }
    fun review(source: DownloadSource) {
        focus.clearFocus()
        request = source
    }

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item("title") { DownloadsHeading(onBack) }
            val state = snapshot
            if (state == null) {
                item("loading") {
                    if (!loadFailed) LinearProgressIndicator(Modifier.fillMaxWidth()) else Column {
                        Text("Couldn't open the saved queue. Check that device storage is available.")
                        TextButton(onClick = { loadFailed = false }) { Text("Try again") }
                    }
                }
                return@LazyColumn
            }
            item("preferences") {
                DownloadOptions(
                    state.wifiOnly, state.parallel,
                    onWifi = { only -> perform {
                        queue.options(wifiOnly = only)
                        if (canWrite && queue.needsJob(true)) start(replace = true)
                    } },
                    onParallel = { limit -> perform { queue.options(parallel = limit) } },
                )
                if (!canWrite) {
                    Text("Storage access is needed to save music on this Android version.")
                    TextButton(onClick = ::allowStorage) { Text(if (askedStorage) "Open settings" else "Allow storage access") }
                }
                if (!notificationsOn) {
                    TextButton(onClick = ::allowNotifications) { Text("Enable progress notifications") }
                }
            }
            val pending = state.items.filter { it.stage != Stage.Saved }
            val saved = state.items.filter { it.stage == Stage.Saved }.asReversed()
            if (pending.isNotEmpty()) {
                item("queue") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "Hide queue (${pending.size})" else "Show queue (${pending.size})")
                        }
                        if (pending.any { it.stage == Stage.Waiting } && pending.none { it.active }) {
                            TextButton(enabled = canWrite, onClick = { perform { start() } }) { Text("Start queue") }
                        }
                    }
                }
                if (expanded) items(pending, key = { it.id }) { item ->
                    DownloadRow(
                        item = item,
                        wifiOnly = state.wifiOnly,
                        canWrite = canWrite,
                        onAction = { perform {
                            when (item.stage) {
                                Stage.Paused, Stage.Failed -> {
                                    queue.resume(item.id)
                                    start()
                                }
                                Stage.Waiting, Stage.Downloading -> {
                                    queue.pause(item.id)
                                    context.cancelIfIdle(queue)
                                }
                                else -> Unit
                            }
                        } },
                        onRemove = { perform { queue.remove(item.id) } },
                    )
                }
            }
            if (saved.isNotEmpty()) {
                item("history") {
                    TextButton(onClick = { history = !history }) {
                        val lrc = if (saved.any { it.source.lyrics != null }) " · Lyrics ready to save" else ""
                        Text(if (history) "Hide saved tracks" else "Saved tracks (${saved.size})$lrc")
                    }
                }
                if (history) items(saved, key = { it.id }) { item ->
                    SavedRow(item) {
                        exportId = item.id
                        perform { saveLyrics.launch(item.sidecarName) }
                    }
                }
            }
            item("sources") {
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    DirectFileForm(draft, ::review)
                    HorizontalDivider()
                    Catalogs(onDownload = ::review)
                    HorizontalDivider()
                    ServerDownloads(onDownload = ::review)
                }
            }
        }
        SnackbarHost(hostState = snacks, modifier = Modifier.align(Alignment.BottomCenter))
    }

    request?.let { source ->
        DownloadConsent(source, canWrite, adding, ::allowStorage, { request = null }) { authorized ->
            if (adding) return@DownloadConsent
            adding = true
            perform {
                try {
                    queue.enqueue(source, authorized)
                    if (source.license == null && source.server == null) draft = FileDraft()
                    expanded = true
                    request = null
                    start()
                } finally {
                    adding = false
                    request = null
                }
                snacks.currentSnackbarData?.dismiss()
                if (snacks.showSnackbar("Added to downloads", "View queue", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                    list.scrollToItem(0)
                }
            }
        }
    }
}

@Composable
private fun DownloadsHeading(onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
        }
        Column(Modifier.weight(1f)) {
            Text("Downloads", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Text("Music / Motif", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Canvas(Modifier.size(48.dp)) {
            drawCircle(colors.primary, radius = size.width * .38f, center = Offset(size.width * .62f, size.height * .38f))
            val center = Offset(size.width * .43f, size.height * .57f)
            drawCircle(colors.onSurface, size.width * .42f, center)
            repeat(3) { drawCircle(colors.surface.copy(alpha = .35f), size.width * (.24f + it * .06f), center, style = Stroke(1.dp.toPx())) }
            drawCircle(colors.primary, size.width * .15f, center)
            drawCircle(colors.surface, 2.dp.toPx(), center)
        }
    }
}

@Composable
private fun DownloadOptions(wifi: Boolean, limit: Int, onWifi: (Boolean) -> Unit, onParallel: (Int) -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(wifi, role = Role.Switch, onValueChange = onWifi),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Wi-Fi only", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked = wifi, onCheckedChange = null)
            }
            Text("Simultaneous downloads", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (count in 1..MAX_PARALLEL) {
                    FilterChip(
                        selected = count == limit, onClick = { onParallel(count) },
                        modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp),
                        label = { Text("$count", Modifier.clearAndSetSemantics {
                            contentDescription = if (count == 1) "One download at a time" else "$count simultaneous downloads"
                        }) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(item: DownloadItem, wifiOnly: Boolean, canWrite: Boolean, onAction: () -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val paused = item.stage == Stage.Paused || item.stage == Stage.Failed
    val action = when (item.stage) {
        Stage.Paused -> "Resume"
        Stage.Failed -> "Retry"
        else -> "Pause"
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(item.source.title, style = MaterialTheme.typography.titleMedium)
        if (item.source.artist.isNotBlank()) Text(item.source.artist, color = colors.onSurfaceVariant)
        val fraction = item.fraction
        val size = Formatter.formatShortFileSize(context, item.bytes)
        val amount = if (fraction != null) "${(fraction * 100).toInt()}% · $size of ${Formatter.formatShortFileSize(context, item.total)}" else size
        val status = when {
            item.stage != Stage.Waiting -> item.stage.name
            wifiOnly -> "Queued · Wi-Fi only"
            else -> "Queued"
        }
        Text("$status · $amount", style = MaterialTheme.typography.bodySmall)
        if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        else if (item.active) LinearProgressIndicator(Modifier.fillMaxWidth())
        item.message?.let { Text(it, color = if (item.stage == Stage.Failed) colors.error else colors.onSurfaceVariant) }
        if (item.stage != Stage.Saving) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onAction, enabled = !paused || canWrite) {
                    Text(action, Modifier.clearAndSetSemantics { contentDescription = "$action ${item.source.title}" })
                }
                if (paused) TextButton(onClick = onRemove) {
                    Text("Remove", Modifier.clearAndSetSemantics { contentDescription = "Remove ${item.source.title} from downloads" })
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun SavedRow(item: DownloadItem, onLyrics: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(item.filename ?: item.source.title, style = MaterialTheme.typography.titleMedium)
        item.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        item.source.license?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (item.source.lyrics != null) {
            Text("Choose Music/Motif to put the lyrics beside this track.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onLyrics) { Text("Save ${item.sidecarName}") }
        }
        HorizontalDivider()
    }
}

@Composable
private fun DownloadConsent(
    source: DownloadSource,
    canWrite: Boolean,
    adding: Boolean,
    onStorage: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit,
) {
    var authorized by remember(source) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!adding) onDismiss() },
        title = { Text("Save to Music/Motif?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(source.title, style = MaterialTheme.typography.titleMedium)
                if (source.artist.isNotBlank()) Text(source.artist)
                Text("${source.extension.uppercase()} · ${Uri.parse(source.url).host.orEmpty()}", style = MaterialTheme.typography.bodySmall)
                source.license?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (source.lyrics != null && Build.VERSION.SDK_INT >= 29) {
                    Text("After downloading, use Saved tracks to choose where to save the .lrc file.")
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        authorized, enabled = !adding, role = Role.Checkbox, onValueChange = { authorized = it },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = authorized, onCheckedChange = null)
                    Text("I own these files or have permission to download them.")
                }
            }
        },
        confirmButton = {
            if (canWrite) Button(onClick = { onConfirm(authorized) }, enabled = authorized && !adding) {
                Text(if (adding) "Adding..." else "Download")
            } else Button(onClick = onStorage) { Text("Allow storage access") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !adding) { Text("Cancel") } },
    )
}
