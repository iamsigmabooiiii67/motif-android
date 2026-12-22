package app.motif.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.text.format.Formatter
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private const val JOB_ID = 1
private const val NOTIFICATION_ID = 4862
private const val DOWNLOADS = "app.motif.download.transfers"
private const val RESTART = "Android couldn't start the transfer. Keep Motif open and try again."

@RequiresApi(34)
private fun Context.scheduler() = (getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler)
    .forNamespace(DOWNLOADS)

internal suspend fun Context.scheduleTransfers(queue: DownloadQueue, lifecycle: Lifecycle, replace: Boolean = false) {
    if (!queue.needsJob(replace)) return
    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) throw DownloadProblem(RESTART)
    val state = checkNotNull(queue.state.value)
    val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .apply { if (state.wifiOnly) addTransportType(NetworkCapabilities.TRANSPORT_WIFI) }.build()
    try {
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = state.items.filter { it.remaining }
            val job = JobInfo.Builder(JOB_ID, ComponentName(this, TransferJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(request)
                .setPersisted(true)
                .setRequiresStorageNotLow(true)
                .apply {
                    if (pending.all { it.total > 0 }) {
                        setEstimatedNetworkBytes(pending.sumOf { (it.total - it.bytes).coerceAtLeast(0) }, 0)
                    }
                }.build()
            if (scheduler().schedule(job) != JobScheduler.RESULT_SUCCESS) throw DownloadProblem(RESTART)
        } else {
            val constraints = Constraints.Builder().setRequiredNetworkRequest(request, NetworkType.CONNECTED)
                .setRequiresStorageNotLow(true).build()
            val work = OneTimeWorkRequestBuilder<TransferWorker>().setConstraints(constraints).build()
            WorkManager.getInstance(this).enqueueUniqueWork(DOWNLOADS, ExistingWorkPolicy.REPLACE, work).await()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        queue.pause(message = RESTART)
        throw DownloadProblem(RESTART)
    }
}

internal suspend fun Context.cancelIfIdle(queue: DownloadQueue) {
    if (queue.state.value?.items?.any { it.remaining } != false) return
    if (Build.VERSION.SDK_INT >= 34) scheduler().cancel(JOB_ID)
    else WorkManager.getInstance(this).cancelUniqueWork(DOWNLOADS).await()
}

private class ProgressNotification(private val context: Context) {
    private val pause = PendingIntent.getBroadcast(
        context, NOTIFICATION_ID, Intent(context, PauseDownloads::class.java), PendingIntent.FLAG_IMMUTABLE,
    )
    private val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, NOTIFICATION_ID, it, PendingIntent.FLAG_IMMUTABLE)
    }

    init {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(DOWNLOADS, "Audio downloads", NotificationManager.IMPORTANCE_LOW))
    }

    fun build(items: List<DownloadItem> = emptyList()): Notification {
        val active = items.filter { it.active }
        val bytes = active.sumOf { it.bytes }
        val total = if (active.all { it.total > 0 }) active.sumOf { it.total } else 0L
        val percent = if (total == 0L) 0 else (100.0 * bytes / total).toInt().coerceIn(0, 100)
        val progress = if (total > 0) "$percent%" else Formatter.formatShortFileSize(context, bytes)
        val text = when {
            active.isEmpty() -> "Preparing audio downloads"
            active.all { it.stage == Stage.Saving } -> "Saving to Music/Motif"
            else -> "$progress  ·  ${active.size} active  ·  ${items.size - active.size} waiting"
        }
        return NotificationCompat.Builder(context, DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentTitle(active.singleOrNull()?.source?.title ?: "Motif downloads")
            .setContentText(text)
            .setContentIntent(open)
            .setProgress(100, percent, total == 0L)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (items.isEmpty() || items.any { it.stage != Stage.Saving }) {
                    addAction(android.R.drawable.ic_media_pause, "Pause downloads", pause)
                }
            }
            .build()
    }
}

class PauseDownloads : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val app = context.applicationContext
        val queue = DownloadQueue.get(app)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                queue.pause()
                app.cancelIfIdle(queue)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                queue.notice.value = "Couldn't pause downloads. Check the queue in Motif."
            } finally {
                result.finish()
            }
        }
    }
}

private suspend fun DownloadQueue.withProgress(
    network: () -> Network?,
    notify: suspend (List<DownloadItem>) -> Unit,
): Boolean = coroutineScope {
    val monitor = launch {
        state.filterNotNull().collect { snapshot ->
            val pending = snapshot.items.filter { it.remaining }
            if (pending.isNotEmpty()) notify(pending)
            delay(1_000)
        }
    }
    try {
        drain(network)
    } finally {
        monitor.cancel()
    }
}

private suspend fun DownloadQueue.startFailed() {
    notice.value = RESTART
    try {
        pause(message = RESTART)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        notice.value = "Couldn't update the download queue. Check that device storage is available."
    }
}

@RequiresApi(34)
class TransferJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var task: Job? = null
    @Volatile private var network: Network? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val queue = DownloadQueue.get(this)
        val notification = try {
            ProgressNotification(this).also {
                setNotification(params, NOTIFICATION_ID, it.build(), JOB_END_NOTIFICATION_POLICY_REMOVE)
            }
        } catch (_: RuntimeException) {
            queue.notice.value = RESTART
            return false
        }
        network = params.network
        task = scope.launch {
            val lastBytes = mutableMapOf<String, Long>()
            var transferred = 0L
            var estimate = 0L
            val retry = try {
                queue.withProgress({ network }) { items ->
                    setNotification(params, NOTIFICATION_ID, notification.build(items), JOB_END_NOTIFICATION_POLICY_REMOVE)
                    for (item in items) {
                        val previous = lastBytes.put(item.id, item.bytes) ?: item.bytes
                        transferred += (item.bytes - previous).coerceAtLeast(0)
                    }
                    if (items.all { it.total > 0 }) {
                        val bytes = transferred + items.sumOf { (it.total - it.bytes).coerceAtLeast(0) }
                        if (bytes > 0 && bytes != estimate) {
                            updateEstimatedNetworkBytes(params, bytes, 0)
                            estimate = bytes
                        }
                    }
                    updateTransferredNetworkBytes(params, transferred, 0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                queue.startFailed()
                false
            }
            ensureActive()
            jobFinished(params, retry)
        }
        return true
    }

    override fun onNetworkChanged(params: JobParameters) {
        network = params.network
    }

    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        return params.stopReason != JobParameters.STOP_REASON_USER &&
            params.stopReason != JobParameters.STOP_REASON_CANCELLED_BY_APP
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

class TransferWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (Build.VERSION.SDK_INT >= 34) return Result.success()
        val queue = DownloadQueue.get(applicationContext)
        return try {
            val notification = ProgressNotification(applicationContext)
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            setForeground(ForegroundInfo(NOTIFICATION_ID, notification.build(), type))
            val retry = queue.withProgress({ null }) {
                setForeground(ForegroundInfo(NOTIFICATION_ID, notification.build(it), type))
            }
            if (retry) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Android 12+ can reject foreground promotion when a constraint clears in the background.
            queue.startFailed()
            Result.failure()
        }
    }
}
