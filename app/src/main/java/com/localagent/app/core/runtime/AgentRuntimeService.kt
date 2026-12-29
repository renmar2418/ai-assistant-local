package com.localagent.app.core.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.localagent.app.core.llm.LlamaCppBridge
import com.localagent.app.core.model.PowerControlPrefs
import com.localagent.app.ui.MainActivity
import java.lang.ref.WeakReference

/**
 * Android Foreground Service that keeps multi-step on-device GGUF / tool / voice runs alive
 * when the user switches apps or locks the screen, with:
 * - On-demand `PARTIAL_WAKE_LOCK` acquired strictly while a turn is active ([WakeLockHolder])
 * - Live status notification with 1-tap **Stop** action
 * - Configurable background idle auto-shutdown timer
 * - Optional swipe-away (`onTaskRemoved`) stop policy
 * - Android 15 (API 35) `dataSync` FGS [onTimeout] compliance
 */
class AgentRuntimeService : Service() {

    private var wakeLockHolder: WakeLockHolder? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isTurnActive: Boolean = false
    private val idleShutdownRunnable = Runnable {
        if (!isTurnActive) {
            wakeLockHolder?.forceReleaseAll()
            stopForegroundAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = WeakReference(this)
        wakeLockHolder = WakeLockHolder(applicationContext)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeInstance = WeakReference(this)
        when (intent?.action) {
            ACTION_STOP_RUN -> {
                pendingFinish = false
                isTurnActive = false
                cancelIdleTimer()
                wakeLockHolder?.forceReleaseAll()
                LlamaCppBridge.cancel()
                onStopRequested?.invoke()
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            ACTION_FINISH -> {
                pendingFinish = false
                isTurnActive = false
                wakeLockHolder?.forceReleaseAll()
                val idleMins = powerPrefs.idleAutoStopMinutes
                if (idleMins <= 0) {
                    stopForegroundAndSelf()
                } else {
                    updateNotification("Idle · auto-stop in ${idleMins}m")
                    scheduleIdleShutdown(idleMins)
                }
                return START_NOT_STICKY
            }
            else -> {
                val status = intent?.getStringExtra(EXTRA_STATUS) ?: "Running agent turn..."
                isTurnActive = true
                cancelIdleTimer()
                if (powerPrefs.wakeLockOnDemand) {
                    wakeLockHolder?.acquire()
                } else {
                    wakeLockHolder?.forceReleaseAll()
                }
                val suffix = if (powerPrefs.wakeLockOnDemand && wakeLockHolder?.isHeld() == true) {
                    " · WakeLock"
                } else {
                    ""
                }
                val notification = buildNotification(status + suffix)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                if (pendingFinish) {
                    pendingFinish = false
                    isTurnActive = false
                    wakeLockHolder?.forceReleaseAll()
                    stopForegroundAndSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (powerPrefs.swipeToStopEnabled) {
            pendingFinish = false
            isTurnActive = false
            cancelIdleTimer()
            wakeLockHolder?.forceReleaseAll()
            LlamaCppBridge.cancel()
            onStopRequested?.invoke()
            stopForegroundAndSelf()
        }
    }

    /**
     * Android 15 (API 35) FGS `dataSync` timeout handler: gracefully stop inference and end the service
     * before the system raises RemoteServiceException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        pendingFinish = false
        isTurnActive = false
        cancelIdleTimer()
        wakeLockHolder?.forceReleaseAll()
        LlamaCppBridge.cancel()
        onStopRequested?.invoke()
        stopForegroundAndSelf()
    }

    override fun onDestroy() {
        cancelIdleTimer()
        wakeLockHolder?.forceReleaseAll()
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    private fun scheduleIdleShutdown(minutes: Int) {
        cancelIdleTimer()
        val delayMs = (minutes.coerceAtLeast(1)) * 60_000L
        mainHandler.postDelayed(idleShutdownRunnable, delayMs)
    }

    private fun cancelIdleTimer() {
        mainHandler.removeCallbacks(idleShutdownRunnable)
    }

    private fun updateNotification(statusText: String) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, buildNotification(statusText))
        }
    }

    fun stopForegroundAndSelf() {
        val stopAction = Runnable {
            cancelIdleTimer()
            wakeLockHolder?.forceReleaseAll()
            runCatching { stopForegroundCompat() }
            runCatching {
                val nm = getSystemService(NotificationManager::class.java)
                nm?.cancel(NOTIFICATION_ID)
            }
            runCatching { stopSelf() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopAction.run()
        } else {
            mainHandler.post(stopAction)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            ensureAllChannels(nm)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            1001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, AgentRuntimeService::class.java).apply {
            action = ACTION_STOP_RUN
        }
        val stopPending = PendingIntent.getService(
            this,
            1002,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AI Assistant Local")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "local_agent_runtime_channel"
        const val CHANNEL_NEEDS_YOU = "local_agent_needs_you"
        const val CHANNEL_FINISHED_RUNS = "local_agent_finished_runs"
        private const val NOTIFICATION_ID = 4102
        private const val NEEDS_YOU_NOTIFICATION_ID = 4103
        private const val FINISHED_RUN_NOTIFICATION_ID = 4104
        const val ACTION_START_OR_UPDATE = "com.localagent.app.ACTION_RUNTIME_UPDATE"
        const val ACTION_STOP_RUN = "com.localagent.app.ACTION_RUNTIME_STOP"
        const val ACTION_FINISH = "com.localagent.app.ACTION_RUNTIME_FINISH"
        const val EXTRA_STATUS = "extra_status"

        fun ensureAllChannels(nm: NotificationManager) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Agent Runtime", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Keeps active AI Assistant Local agent runs alive in the background"
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_NEEDS_YOU, "Needs You (Approvals & Questions)", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Alerts when an agent run pauses for approval or clarification"
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_FINISHED_RUNS, "Finished Runs", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Notifies when a background agent run completes"
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }

        fun notifyNeedsYou(context: Context, title: String, detail: String, redactLockScreen: Boolean = true) {
            runCatching {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                ensureAllChannels(nm)
                val openPending = PendingIntent.getActivity(
                    context,
                    1003,
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val publicStub = NotificationCompat.Builder(context, CHANNEL_NEEDS_YOU)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("AI Assistant Local")
                    .setContentText("An agent run needs your attention")
                    .build()
                val builder = NotificationCompat.Builder(context, CHANNEL_NEEDS_YOU)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(title.take(80))
                    .setContentText(detail.take(180))
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(openPending)
                if (redactLockScreen) {
                    builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    builder.setPublicVersion(publicStub)
                }
                nm.notify(NEEDS_YOU_NOTIFICATION_ID, builder.build())
            }
        }

        fun notifyFinishedRun(context: Context, title: String, summary: String, redactLockScreen: Boolean = true) {
            runCatching {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                ensureAllChannels(nm)
                val openPending = PendingIntent.getActivity(
                    context,
                    1004,
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val publicStub = NotificationCompat.Builder(context, CHANNEL_FINISHED_RUNS)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("AI Assistant Local")
                    .setContentText("Background run finished")
                    .build()
                val builder = NotificationCompat.Builder(context, CHANNEL_FINISHED_RUNS)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(title.take(80))
                    .setContentText(summary.take(180))
                    .setAutoCancel(true)
                    .setContentIntent(openPending)
                if (redactLockScreen) {
                    builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    builder.setPublicVersion(publicStub)
                }
                nm.notify(FINISHED_RUN_NOTIFICATION_ID, builder.build())
            }
        }

        @Volatile
        private var activeInstance: WeakReference<AgentRuntimeService>? = null

        @Volatile
        private var pendingFinish: Boolean = false

        @Volatile
        var powerPrefs: PowerControlPrefs = PowerControlPrefs()

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        fun updatePowerPrefs(prefs: PowerControlPrefs) {
            powerPrefs = prefs
            if (!prefs.wakeLockOnDemand) {
                activeInstance?.get()?.wakeLockHolder?.forceReleaseAll()
            }
        }

        fun isWakeLockHeld(): Boolean = activeInstance?.get()?.wakeLockHolder?.isHeld() == true

        fun startOrUpdate(context: Context, status: String) {
            pendingFinish = false
            runCatching {
                val intent = Intent(context, AgentRuntimeService::class.java).apply {
                    action = ACTION_START_OR_UPDATE
                    putExtra(EXTRA_STATUS, status)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun finish(context: Context) {
            pendingFinish = true
            val instance = activeInstance?.get()
            if (instance != null) {
                instance.isTurnActive = false
                instance.wakeLockHolder?.forceReleaseAll()
                val idleMins = powerPrefs.idleAutoStopMinutes
                if (idleMins <= 0) {
                    activeInstance = null
                    pendingFinish = false
                    instance.stopForegroundAndSelf()
                } else {
                    pendingFinish = false
                    instance.updateNotification("Idle · auto-stop in ${idleMins}m")
                    instance.scheduleIdleShutdown(idleMins)
                }
                return
            }
            runCatching {
                val intent = Intent(context, AgentRuntimeService::class.java).apply {
                    action = ACTION_FINISH
                }
                context.startService(intent)
            }
        }
    }
}
