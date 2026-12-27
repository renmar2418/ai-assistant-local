package com.localagent.app.core.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TermuxCommandResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val errorMessage: String? = null
)

/**
 * Receives Termux RUN_COMMAND PendingIntent results (`stdout`, `stderr`, `exitCode`)
 * so the agent's `termux_exec` tool gets full bidirectional command output.
 * Uses an unguessable random UUID nonce per execution for correlation.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null) return
        val execId = intent.getStringExtra(EXTRA_EXEC_ID)?.takeIf { it.isNotBlank() } ?: return
        val resultBundle = intent.getBundleExtra("result")
        val stdout = resultBundle?.getString("stdout").orEmpty()
        val stderr = resultBundle?.getString("stderr").orEmpty()
        val exitCode = resultBundle?.getInt("exitCode", -1) ?: -1
        val errCode = resultBundle?.getInt("err", 0) ?: 0
        val errMsg = resultBundle?.getString("errmsg")?.takeIf { it.isNotBlank() }
            ?: if (errCode != 0) "Termux error code $errCode" else null

        val deferred = pending.remove(execId)
        deferred?.complete(
            TermuxCommandResult(
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                errorMessage = errMsg
            )
        )
    }

    companion object {
        const val EXTRA_EXEC_ID = "local_agent_termux_exec_id"
        private val random = SecureRandom()
        private val pending = ConcurrentHashMap<String, CompletableDeferred<TermuxCommandResult>>()

        fun registerPending(): Pair<String, CompletableDeferred<TermuxCommandResult>> {
            val token = "${UUID.randomUUID()}-${java.lang.Long.toHexString(random.nextLong())}"
            val deferred = CompletableDeferred<TermuxCommandResult>()
            pending[token] = deferred
            return token to deferred
        }

        fun nextRequestCode(): Int = random.nextInt(Int.MAX_VALUE - 10_000) + 10_000

        fun cancelPending(execId: String) {
            pending.remove(execId)?.cancel()
        }

        internal fun pendingCount(): Int = pending.size
    }
}
