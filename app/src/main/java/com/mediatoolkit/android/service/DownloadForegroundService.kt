package com.mediatoolkit.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.mediatoolkit.android.core.DownloadRepository
import com.mediatoolkit.android.ui.MainActivity
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DownloadForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MediaToolkit::DownloadLock").apply {
                acquire(6 * 60 * 60 * 1000L) // up to 6 hours safety timeout
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "MediaToolkit::WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                DownloadRepository.getInstance(applicationContext).pauseAll()
                return START_NOT_STICKY
            }
            ACTION_RESUME_ALL -> {
                DownloadRepository.getInstance(applicationContext).resumeAll()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ENCODE -> {
                DownloadRepository.getInstance(applicationContext).cancelActiveToolEncode()
                return START_NOT_STICKY
            }
        }

        val title = intent?.getStringExtra("title") ?: "Downloading stream..."
        val detail = intent?.getStringExtra("detail") ?: "Starting..."
        val progress = intent?.getIntExtra("progress", 0) ?: 0
        val isPaused = intent?.getBooleanExtra("paused", false) ?: false
        val isEncode = intent?.getBooleanExtra("is_encode", false) ?: false
        val notif = buildNotification(this, title, detail, progress, isPaused, isEncode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "mediatoolkit_downloads"
        const val CHANNEL_COMPLETE_ID = "mediatoolkit_completed"
        const val NOTIF_ID = 1001
        const val ACTION_PAUSE_ALL = "com.mediatoolkit.android.action.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.mediatoolkit.android.action.RESUME_ALL"
        const val ACTION_CANCEL_ENCODE = "com.mediatoolkit.android.action.CANCEL_ENCODE"
        private val completedNotifSeq = AtomicInteger(2000)

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val ch = NotificationChannel(
                        CHANNEL_ID,
                        "Active Downloads & Encoding",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Live progress for stream downloads, decryption, muxing, and re-encoding"
                    }
                    nm.createNotificationChannel(ch)
                }
                if (nm.getNotificationChannel(CHANNEL_COMPLETE_ID) == null) {
                    val chDone = NotificationChannel(
                        CHANNEL_COMPLETE_ID,
                        "Completed Downloads",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Alerts when a video finishes downloading or encoding with Play and Share buttons"
                    }
                    nm.createNotificationChannel(chDone)
                }
            }
        }

        fun buildNotification(
            context: Context,
            title: String,
            detail: String,
            progress: Int,
            isPaused: Boolean = false,
            isEncode: Boolean = false
        ): Notification {
            ensureChannels(context)
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(
                context,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pending)
                .setProgress(100, progress.coerceIn(0, 100), progress <= 0 && !isPaused)

            if (isEncode) {
                val cancelIntent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_CANCEL_ENCODE
                }
                val cancelPending = PendingIntent.getService(
                    context,
                    103,
                    cancelIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel Encode", cancelPending)
            } else if (isPaused) {
                val resumeIntent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_RESUME_ALL
                }
                val resumePending = PendingIntent.getService(
                    context,
                    102,
                    resumeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(android.R.drawable.ic_media_play, "Resume", resumePending)
            } else {
                val pauseIntent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_PAUSE_ALL
                }
                val pausePending = PendingIntent.getService(
                    context,
                    101,
                    pauseIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(android.R.drawable.ic_media_pause, "Pause", pausePending)
            }

            return builder.build()
        }

        fun updateNotification(
            context: Context,
            title: String,
            detail: String,
            progress: Int,
            isPaused: Boolean = false,
            isEncode: Boolean = false
        ) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotification(context, title, detail, progress, isPaused, isEncode))
            } catch (_: Exception) {
            }
        }

        fun showCompletedNotification(
            context: Context,
            title: String,
            detail: String,
            outputPath: String,
            outputUri: String
        ) {
            try {
                ensureChannels(context)
                val notifId = completedNotifSeq.incrementAndGet()
                val resolvedUri: Uri? = when {
                    outputUri.isNotBlank() -> Uri.parse(outputUri)
                    outputPath.isNotBlank() && File(outputPath).isFile -> {
                        try {
                            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(outputPath))
                        } catch (_: Exception) {
                            null
                        }
                    }
                    else -> null
                }

                val ext = outputPath.substringAfterLast('.', "").lowercase()
                val mime = when (ext) {
                    "mkv" -> "video/x-matroska"
                    "m4a" -> "audio/mp4"
                    "mp3" -> "audio/mpeg"
                    "vtt" -> "text/vtt"
                    "srt" -> "application/x-subrip"
                    else -> "video/*"
                }

                val openAppIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val contentPending = PendingIntent.getActivity(
                    context,
                    notifId,
                    openAppIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val builder = NotificationCompat.Builder(context, CHANNEL_COMPLETE_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Completed: $title")
                    .setContentText(detail)
                    .setAutoCancel(true)
                    .setContentIntent(contentPending)

                if (resolvedUri != null) {
                    val playIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(resolvedUri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val playPending = PendingIntent.getActivity(
                        context,
                        notifId + 10000,
                        playIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    builder.addAction(android.R.drawable.ic_media_play, "Play", playPending)

                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, resolvedUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val shareChooser = Intent.createChooser(shareIntent, "Share $title")
                    val sharePending = PendingIntent.getActivity(
                        context,
                        notifId + 20000,
                        shareChooser,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    builder.addAction(android.R.drawable.ic_menu_share, "Share", sharePending)
                }

                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(notifId, builder.build())
            } catch (_: Exception) {
            }
        }

        fun stopService(context: Context) {
            try {
                context.stopService(Intent(context, DownloadForegroundService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
