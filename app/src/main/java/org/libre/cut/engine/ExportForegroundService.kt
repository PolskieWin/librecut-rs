package org.libre.cut.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Android `mediaProcessing` ForegroundService that keeps long video exports alive across
 * app switches and screen lock, with live progress notification + Cancel action.
 */
class ExportForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exportJob: Job? = null
    private var activeExporter: HardwareExporter? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                activeExporter?.cancel()
                exportJob?.cancel()
                _progress.value = ExportProgress(running = false, statusText = "Export cancelled")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                ensureChannel()
                val request = pendingRequest
                if (request == null) {
                    startForegroundCompat(buildNotification("Export idle", 0))
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                pendingRequest = null
                startForegroundCompat(buildNotification("Preparing export...", 0))

                exportJob?.cancel()
                val decoder = MediaDecoder(applicationContext)
                val exporter = HardwareExporter(applicationContext, decoder)
                activeExporter = exporter

                exportJob = serviceScope.launch {
                    exporter.exportProject(
                        projectFilePath = request.projectFilePath,
                        project = request.project,
                        config = request.config,
                        gpuSelection = request.gpuSelection,
                    ) { progress ->
                        _progress.value = progress
                        updateNotification(
                            progress.statusText,
                            (progress.fraction * 100f).toInt().coerceIn(0, 100)
                        )
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activeExporter?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            try {
                startForeground(NOTIF_ID, notification, fgsType)
            } catch (_: Throwable) {
                startForeground(NOTIF_ID, notification)
            }
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL_ID, "Video Export", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows progress while exporting videos locally."
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun updateNotification(text: String, percent: Int) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        try {
            nm.notify(NOTIF_ID, buildNotification(text, percent))
        } catch (_: SecurityException) {
            // Graceful degraded operation if POST_NOTIFICATIONS was denied on Android 13+
        }
    }

    private fun buildNotification(text: String, percent: Int): Notification {
        val cancelIntent = Intent(this, ExportForegroundService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPi = PendingIntent.getService(
            this,
            1,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("LibreCut Export")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, percent == 0)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi)
            .build()
    }

    data class PendingExportRequest(
        val projectFilePath: String,
        val project: ProjectModel,
        val config: ExportConfig,
        val gpuSelection: GpuSelectionResult,
    )

    companion object {
        const val ACTION_START = "org.libre.cut.action.START_EXPORT"
        const val ACTION_CANCEL = "org.libre.cut.action.CANCEL_EXPORT"
        private const val CHANNEL_ID = "librecut_export_channel"
        private const val NOTIF_ID = 4201

        private val _progress = MutableStateFlow(ExportProgress())
        val progress: StateFlow<ExportProgress> = _progress

        @Volatile
        private var pendingRequest: PendingExportRequest? = null

        fun startExport(context: Context, request: PendingExportRequest) {
            pendingRequest = request
            _progress.value = ExportProgress(running = true, statusText = "Starting export...")
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun cancelExport(context: Context) {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }
}
