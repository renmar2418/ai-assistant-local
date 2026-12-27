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
import com.localagent.app.ui.MainActivity
import java.lang.ref.WeakReference

/**
 * Android Foreground Service that keeps multi-step on-device GGUF / tool / Termux runs alive
 * when the user switches apps or locks the screen, with a live status & Stop notification.
 * Android 15 (API 35) `dataSync` FGS compliant with [onTimeout] and race-free [finish].
 */
class AgentRuntimeService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = WeakReference(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeInstance = WeakReference(this)
        when (intent?.action) {
            ACTION_STOP_RUN -> {
                pendingFinish = false
                LlamaCppBridge.cancel()
                onStopRequested?.invoke()
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            ACTION_FINISH -> {
                pendingFinish = false
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            else -> {
                val status = intent?.getStringExtra(EXTRA_STATUS) ?: "Running agent turn..."
                val notification = buildNotification(status)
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
                    stopForegroundAndSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15 (API 35) FGS `dataSync` timeout handler: gracefully stop inference and end the service
     * before the system raises RemoteServiceException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        pendingFinish = false
        LlamaCppBridge.cancel()
        onStopRequested?.invoke()
        stopForegroundAndSelf()
    }

    override fun onDestroy() {
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    fun stopForegroundAndSelf() {
        val stopAction = Runnable {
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
            Handler(Looper.getMainLooper()).post(stopAction)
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
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Agent Runtime",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps active AI Assistant Local agent runs alive in the background"
            }
            nm.createNotificationChannel(channel)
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
        private const val NOTIFICATION_ID = 4102
        const val ACTION_START_OR_UPDATE = "com.localagent.app.ACTION_RUNTIME_UPDATE"
        const val ACTION_STOP_RUN = "com.localagent.app.ACTION_RUNTIME_STOP"
        const val ACTION_FINISH = "com.localagent.app.ACTION_RUNTIME_FINISH"
        const val EXTRA_STATUS = "extra_status"

        @Volatile
        private var activeInstance: WeakReference<AgentRuntimeService>? = null

        @Volatile
        private var pendingFinish: Boolean = false

        @Volatile
        var onStopRequested: (() -> Unit)? = null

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
                activeInstance = null
                pendingFinish = false
                instance.stopForegroundAndSelf()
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
