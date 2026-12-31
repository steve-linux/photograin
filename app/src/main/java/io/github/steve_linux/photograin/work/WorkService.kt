// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import io.github.steve_linux.photograin.MainActivity
import io.github.steve_linux.photograin.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the app running while [Work] is under way and shows how far it got; ends with it. */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watch: Job? = null
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // Always first, even if the work is over already: the system closes an app that does not.
        if (!show()) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Over before it was even started: nothing else would say so to [watch].
        if (Work.tasks.value.isEmpty()) stopSelf(startId)
        if (watch == null) {
            watch = scope.launch {
                Work.tasks.collect { tasks ->
                    if (tasks.isEmpty()) {
                        // Only if no work began meanwhile: its own start would find no service.
                        stopSelf(lastStart)
                    } else {
                        notify(notification(tasks))
                        // The system drops notifications that change too often.
                        delay(UPDATE_MS)
                    }
                }
            }
        }
        // Closed by the system anyway, the app has lost the work: nothing to start again.
        return START_NOT_STICKY
    }

    private fun show(): Boolean = try {
        val notification = notification(Work.tasks.value)
        when {
            Build.VERSION.SDK_INT >= 35 -> startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= 29 -> startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(ID, notification)
        }
        true
    } catch (e: Exception) {
        // The day's time for such work is used up: it goes on as long as the app is on screen.
        Log.w("WorkService", "Cannot run in the foreground", e)
        false
    }

    /** Android 15 allows six hours a day; the service must end at once then, the work need not. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
    }

    private fun notify(notification: Notification) {
        // Without the permission to notify, the service runs all the same and nothing is shown.
        getSystemService(NotificationManager::class.java)?.notify(ID, notification)
    }

    private fun notification(tasks: List<Work.Task>): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, getString(R.string.work_channel), NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        manager?.createNotificationChannel(channel)
        val task = tasks.firstOrNull()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_work)
            .setContentTitle(getString((task?.kind ?: Work.Kind.EXPORT).label))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, task?.percent ?: 0, task == null || task.percent == 0)
            .build()
    }

    private companion object {
        const val ID = 1
        const val CHANNEL = "work"
        const val UPDATE_MS = 500L
    }
}
