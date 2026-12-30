package io.github.dirak44.duplicatechecker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.dirak44.duplicatechecker.ui.Screen
import io.github.dirak44.duplicatechecker.ui.UiState
import io.github.dirak44.duplicatechecker.ui.foundText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Hält die App während eines Scans am Leben und zeigt den Fortschritt. Die Arbeit selbst macht das AppModel. */
class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val model get() = (application as DuplicateApp).model
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            model.cancelScan()
            stopSelf()
            return START_NOT_STICKY
        }
        createChannels(this)
        ServiceCompat.startForeground(
            this, PROGRESS_ID, progress(model.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        notifications.cancel(DONE_ID)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "duplicatechecker:scan")
                .apply { acquire(MAX_RUNTIME_MS) }
        }
        watcher?.cancel()
        watcher = scope.launch {
            model.state.takeWhile { it.screen == Screen.SCAN }.collect {
                notifications.notify(PROGRESS_ID, progress(it))
                // Android verwirft zu häufige Aktualisierungen.
                delay(1000)
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android erlaubt solche Dienste ab Version 15 höchstens 6 Stunden pro Tag. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        model.scanTimedOut()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun progress(state: UiState): Notification {
        val percent = if (state.totalBytes > 0) (state.doneBytes * 100 / state.totalBytes).toInt() else 0
        val text = when {
            state.waiting -> getString(R.string.scan_waiting)
            state.totalBytes > 0 -> getString(
                R.string.progress, percent,
                Formatter.formatShortFileSize(this, state.doneBytes),
                Formatter.formatShortFileSize(this, state.totalBytes),
            )
            else -> foundText(resources, state)
        }
        val cancel = PendingIntent.getService(
            this, 0, Intent(this, ScanService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        return base(this, CHANNEL_PROGRESS)
            .setContentTitle(getString(R.string.progress_title))
            .setContentText(text)
            .setProgress(100, percent, state.totalBytes == 0L)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.cancel), cancel)
            .build()
    }

    companion object {
        private const val ACTION_CANCEL = "cancel"
        private const val CHANNEL_PROGRESS = "progress"
        private const val CHANNEL_DONE = "done"
        private const val PROGRESS_ID = 1
        private const val DONE_ID = 2
        private const val MAX_RUNTIME_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, ScanService::class.java))
            } catch (_: IllegalStateException) {
                // Aus dem Hintergrund verboten, etwa wenn man die App während der Anmeldung verlässt.
                // Der Scan läuft trotzdem, solange Android die App nicht beendet.
            }
        }

        /** Meldet das Ende des Scans, falls die App gerade nicht sichtbar ist. */
        fun notifyDone(context: Context, title: String, text: String) {
            createChannels(context)
            val notification = base(context, CHANNEL_DONE)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(DONE_ID, notification)
        }

        private fun createChannels(context: Context) =
            context.getSystemService(NotificationManager::class.java).createNotificationChannels(
                listOf(
                    NotificationChannel(CHANNEL_PROGRESS, context.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW),
                    NotificationChannel(CHANNEL_DONE, context.getString(R.string.channel_done), NotificationManager.IMPORTANCE_DEFAULT),
                ),
            )

        private fun base(context: Context, channel: String): NotificationCompat.Builder {
            // Derselbe Aufruf wie vom Startbildschirm: holt die offene App nach vorne, statt sie neu zu starten.
            val open = PendingIntent.getActivity(
                context, 0, context.packageManager.getLaunchIntentForPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentIntent(open)
        }
    }
}
