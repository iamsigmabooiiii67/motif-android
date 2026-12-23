package app.motif.player

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.motif.designsystem.Sleeve

@Composable
internal fun WelcomeScreen(onContinue: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        val split = maxWidth >= 640.dp && (maxWidth > maxHeight || maxWidth >= 840.dp)
        val short = maxHeight < 480.dp
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val edge = (maxHeight * (if (split) 0.5f else 0.32f) / scale).coerceIn(96.dp, 288.dp)
        val gutter = if (maxWidth < 360.dp) 16.dp else 24.dp
        Row(
            Modifier.align(Alignment.Center).widthIn(max = if (split) 1000.dp else 520.dp)
                .fillMaxSize().padding(horizontal = gutter, vertical = if (short) 12.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (split) WelcomeIntro(edge, Modifier.weight(1f).verticalScroll(rememberScrollState()))
            Column(Modifier.weight(1f)) {
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (!split) {
                        WelcomeIntro(edge, Modifier.fillMaxWidth())
                        Spacer(Modifier.height(28.dp))
                    }
                    OptionalPermissions()
                }
                Spacer(Modifier.height(if (short) 12.dp else 20.dp))
                Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
                    Text("Continue", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(12.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(22.dp))
                }
            }
        }
    }
}

@Composable
private fun WelcomeIntro(edge: Dp, modifier: Modifier) {
    val type = MaterialTheme.typography
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Sleeve(Modifier.size(edge).clearAndSetSemantics { })
        Text(
            "Welcome to Motif", Modifier.padding(top = 16.dp).semantics { heading() },
            style = if (LocalDensity.current.fontScale > 1.4f) type.headlineLarge else type.displaySmall,
            textAlign = TextAlign.Center,
        )
        Text(
            "Search for music and tap play.\nOnline searches use YouTube.", Modifier.padding(top = 8.dp),
            style = type.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun OptionalPermissions() {
    val colors = MaterialTheme.colorScheme
    Text(
        "OPTIONAL PERMISSIONS", Modifier.padding(start = 4.dp, bottom = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
        letterSpacing = 1.5.sp, color = colors.primary,
    )
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
        Column {
            val music = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
            PermissionRow(music, "Device music", "Find songs saved here.") {
                Canvas(Modifier.size(36.dp)) {
                    drawCircle(colors.secondaryContainer)
                    drawCircle(colors.onSecondaryContainer, 11.dp.toPx())
                    drawCircle(colors.secondaryContainer, 4.dp.toPx())
                    drawCircle(colors.onSecondaryContainer, 1.5.dp.toPx())
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                PermissionRow(Manifest.permission.POST_NOTIFICATIONS, "Notifications", "Track your downloads.") {
                    Icon(
                        Icons.Rounded.Notifications, null,
                        Modifier.background(colors.tertiaryContainer, CircleShape).padding(7.dp).size(22.dp),
                        tint = colors.onTertiaryContainer,
                    )
                }
            }
        }
    }
    Text(
        "You can listen online without granting access.", Modifier.fillMaxWidth().padding(top = 12.dp),
        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
    )
}

private enum class PermissionState(val action: String) {
    Ask("Allow"), Retry("Try again"), Settings("Settings"), Granted("Allowed"),
}

@Composable
private fun PermissionRow(permission: String, title: String, detail: String, icon: @Composable () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun check(denied: Boolean): PermissionState = when {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED -> PermissionState.Granted
        !denied -> PermissionState.Ask
        activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission) -> PermissionState.Settings
        else -> PermissionState.Retry
    }

    var state by rememberSaveable(permission) { mutableStateOf(check(denied = false)) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        state = if (granted) PermissionState.Granted else check(denied = true)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        state = check(denied = state == PermissionState.Retry || state == PermissionState.Settings)
    }

    @Composable fun Action() {
        val label = Modifier.semantics {
            contentDescription = "$title: ${state.action}"
            liveRegion = LiveRegionMode.Polite
        }
        if (state == PermissionState.Granted) {
            Row(label.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(4.dp))
                Text(state.action, style = MaterialTheme.typography.labelLarge)
            }
        } else {
            OutlinedButton(
                onClick = {
                    if (state == PermissionState.Settings) context.openPermissionSettings(permission)
                    else request.launch(permission)
                },
                modifier = label.widthIn(min = 76.dp).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) { Text(state.action) }
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        val scale = LocalDensity.current.fontScale
        val stack = maxWidth < 244.dp * scale
        val showIcon = maxWidth >= 292.dp * scale
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showIcon) icon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (stack) {
                    Spacer(Modifier.height(4.dp))
                    Action()
                }
            }
            if (!stack) Action()
        }
    }
}

private fun Context.openPermissionSettings(permission: String) {
    val intent = if (Build.VERSION.SDK_INT >= 33 && permission == Manifest.permission.POST_NOTIFICATIONS) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
    }
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "Open Motif in Android settings to change access.", Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "Android blocked access to settings.", Toast.LENGTH_SHORT).show()
    }
}
