package de.thailive.translator.device

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import de.thailive.translator.R
import de.thailive.translator.SettingsActivity
import de.thailive.translator.core.Languages
import java.util.Locale

/**
 * Keeps the app alive while packs or voices are being downloaded, also with
 * the screen off or another app in front. The work itself is done by
 * [PackDownloads] and [VoiceLoader]; this shows their progress and ends with them.
 */
class DownloadService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val texts by lazy { Settings.localized(applicationContext) }
    private val notifications by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }

    private val watch = object : Runnable {
        override fun run() {
            if (!busy()) { finish(); return }
            notifications.notify(RUNNING_ID, progress())
            main.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            PackDownloads.cancel()
            VoiceLoader.cancelRunning()
            return START_NOT_STICKY
        }
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, texts.getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW),
        )
        notifications.cancel(RESULT_ID)
        if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING_ID, progress(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(RUNNING_ID, progress())
        holdLocks()
        main.removeCallbacks(watch)
        main.postDelayed(watch, 1000)
        return START_NOT_STICKY
    }

    private fun busy() = PackDownloads.running || VoiceLoader.anyRunning

    @Suppress("DEPRECATION")
    private fun holdLocks() {
        if (wake == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "thailive:download").apply { acquire(MAX_MS) }
        }
        if (wifi == null) {
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "thailive:download").apply { acquire() }
        }
    }

    private fun finish() {
        val summary = PackDownloads.summary
        if (summary != null && !summary.cancelled) {
            val done = summary.complete
            notifications.notify(
                RESULT_ID,
                base().setAutoCancel(true)
                    .setSmallIcon(if (done) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                    .setContentTitle(texts.getString(if (done) R.string.background_done else R.string.background_failed))
                    .build(),
            )
        }
        @Suppress("DEPRECATION")
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(watch)
        wake?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun base(): Notification.Builder = Notification.Builder(this, CHANNEL).setContentIntent(
        PendingIntent.getActivity(
            this, 0,
            Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        ),
    )

    private fun progress(): Notification {
        val builder = base().setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(
                @Suppress("DEPRECATION")
                Notification.Action.Builder(
                    0, texts.getString(R.string.cancel),
                    PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE),
                ).build(),
            )
        val p = PackDownloads.last
        val voice = VoiceLoader.loadingNow
        if (PackDownloads.running && p != null) {
            val percent = if (p.currentFraction > 0) " ${(p.currentFraction * 100).toInt()} %" else ""
            builder.setContentTitle(texts.getString(R.string.background_packs))
                .setContentText(texts.getString(R.string.download_progress, p.done + 1, p.total, p.current + percent))
                .setProgress(1000, (p.overall * 1000).toInt(), false)
        } else if (!PackDownloads.running && VoiceLoader.anyRunning) {
            val ui = Locale.forLanguageTag(Settings(this).uiLanguage)
            builder.setContentTitle(texts.getString(R.string.background_voices))
                .setContentText(voice?.let { Languages.name(it, ui) } ?: "")
                .setProgress(0, 0, true)
        } else {
            builder.setContentTitle(texts.getString(R.string.background_packs)).setProgress(0, 0, true)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val CANCEL = "cancel"
        private const val RUNNING_ID = 1
        private const val RESULT_ID = 2
        private const val MAX_MS = 6 * 60 * 60 * 1000L

        /** Call after the work was started, from a visible screen. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        }
    }
}
