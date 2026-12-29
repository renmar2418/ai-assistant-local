package com.localagent.app.core.runtime

import android.content.Context
import android.os.PowerManager

/**
 * Smart on-demand `PARTIAL_WAKE_LOCK` holder.
 * Acquires the CPU wake lock strictly during active agent turns or live voice sessions
 * with a safety timeout cap, and guarantees clean release on completion, stop, or service destroy.
 */
class WakeLockHolder(
    private val context: Context,
    private val tag: String = "AIAssistantLocal:ActiveAgentRun"
) {
    private val lock = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeRefCount: Int = 0

    fun acquire(timeoutMs: Long = DEFAULT_MAX_HOLD_MS) {
        synchronized(lock) {
            activeRefCount += 1
            val existing = wakeLock
            if (existing != null && existing.isHeld) {
                return
            }
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
                    setReferenceCounted(false)
                }
                wl.acquire(timeoutMs.coerceIn(10_000L, MAX_SAFETY_HOLD_MS))
                wakeLock = wl
            }
        }
    }

    fun release() {
        synchronized(lock) {
            if (activeRefCount > 0) {
                activeRefCount -= 1
            }
            if (activeRefCount == 0) {
                releaseInternalLocked()
            }
        }
    }

    fun forceReleaseAll() {
        synchronized(lock) {
            activeRefCount = 0
            releaseInternalLocked()
        }
    }

    fun isHeld(): Boolean = synchronized(lock) {
        runCatching { wakeLock?.isHeld == true }.getOrDefault(false)
    }

    private fun releaseInternalLocked() {
        val wl = wakeLock
        wakeLock = null
        if (wl != null) {
            runCatching {
                if (wl.isHeld) wl.release()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_HOLD_MS = 20L * 60L * 1000L // 20 minutes safety cap
        const val MAX_SAFETY_HOLD_MS = 45L * 60L * 1000L
    }
}
