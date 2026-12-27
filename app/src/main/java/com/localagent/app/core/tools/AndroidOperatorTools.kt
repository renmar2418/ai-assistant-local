package com.localagent.app.core.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import androidx.core.content.FileProvider
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

private val ALLOWED_OPEN_URL_SCHEMES = setOf("https", "http", "mailto")

/**
 * Validates that an `android_open_intent` `open_url` URI uses ONLY an allowlisted safe scheme
 * (`https`, `http`, `mailto`), blocking `tel:`, `sms:`, `file:`, `content:`, `intent:`, etc.
 */
fun validateSafeIntentUri(rawUri: String): Result<String> = runCatching {
    val trimmed = rawUri.trim()
    if (trimmed.isBlank()) error("Missing 'uri'")
    val parsed = URI(trimmed)
    val scheme = parsed.scheme?.lowercase().orEmpty()
    if (scheme !in ALLOWED_OPEN_URL_SCHEMES) {
        throw SecurityException(
            "Blocked unsafe URI scheme '${scheme.ifBlank { "(none)" }}' in android_open_intent (allowed: https, http, mailto)"
        )
    }
    trimmed
}

/**
 * Native Android Personal Operator Tools:
 * - `clipboard_read` / `clipboard_write`: Interact cleanly with the device clipboard.
 * - `android_share`: Share text or a workspace file via the native Android Share Sheet.
 * - `android_open_intent`: Trigger phone actions (set alarm/timer, compose email, open https/http/mailto URL).
 */
fun createAndroidOperatorTools(
    appContext: Context?,
    fileAccessManager: FileAccessManager
): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "clipboard_read",
            description = "Read the current plain-text content from the Android device clipboard.",
            category = ToolCategory.ANDROID,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val ctx = appContext ?: return ToolResult(false, "", "Android Context unavailable in JVM test mode")
            return withContext(Dispatchers.Main) {
                runCatching {
                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                    val clip = cm?.primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                    if (text.isBlank()) ToolResult(true, "(clipboard is empty)")
                    else ToolResult(true, text, untrustedContent = true, containsPrivateData = true)
                }.getOrElse { ToolResult(false, "", "Failed to read clipboard: ${it.message}") }
            }
        }
    },

    object : AgentTool {
        override val definition = ToolDefinition(
            name = "clipboard_write",
            description = "Copy text to the Android device clipboard.",
            category = ToolCategory.ANDROID,
            riskLevel = ToolRiskLevel.WRITE_LOCAL,
            parametersSchemaJson = """{"type":"object","properties":{"text":{"type":"string"},"label":{"type":"string"}},"required":["text"]}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val ctx = appContext ?: return ToolResult(false, "", "Android Context unavailable in JVM test mode")
            val args = parseArgs(argumentsJson)
            val text = args["text"].orEmpty()
            if (text.isEmpty()) return ToolResult(false, "", "Missing required 'text'")
            val label = args["label"] ?: "AI Assistant Local"
            return withContext(Dispatchers.Main) {
                runCatching {
                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                        ?: return@withContext ToolResult(false, "", "ClipboardManager unavailable")
                    cm.setPrimaryClip(ClipData.newPlainText(label, text))
                    ToolResult(true, "Copied ${text.length} chars to clipboard.")
                }.getOrElse { ToolResult(false, "", "Failed to write clipboard: ${it.message}") }
            }
        }
    },

    object : AgentTool {
        override val definition = ToolDefinition(
            name = "android_share",
            description = "Open the native Android Share Sheet to share text or a local workspace file.",
            category = ToolCategory.ANDROID,
            riskLevel = ToolRiskLevel.NETWORK_WRITE,
            parametersSchemaJson = """{"type":"object","properties":{"text":{"type":"string"},"subject":{"type":"string"},"filePath":{"type":"string"}}}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val ctx = appContext ?: return ToolResult(false, "", "Android Context unavailable in JVM test mode")
            val args = parseArgs(argumentsJson)
            val text = args["text"].orEmpty()
            val subject = args["subject"].orEmpty()
            val filePath = args["filePath"].orEmpty()
            if (text.isBlank() && filePath.isBlank()) {
                return ToolResult(false, "", "Provide either 'text' or 'filePath' to share")
            }
            return withContext(Dispatchers.Main) {
                runCatching {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                        if (filePath.isNotBlank()) {
                            val file = fileAccessManager.resolveLocalFile(filePath, context.policy.allFilesAccessEnabled).getOrThrow()
                            if (!file.exists()) error("File not found: $filePath")
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                            type = "*/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            if (text.isNotBlank()) putExtra(Intent.EXTRA_TEXT, text)
                        } else {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                    }
                    val chooser = Intent.createChooser(intent, "Share via").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(chooser)
                    ToolResult(true, "Opened Android Share Sheet.")
                }.getOrElse { ToolResult(false, "", "Share failed: ${it.message}") }
            }
        }
    },

    object : AgentTool {
        override val definition = ToolDefinition(
            name = "android_open_intent",
            description = "Launch a safe Android system action: open an https/http/mailto URL, compose email, or set a timer/alarm.",
            category = ToolCategory.ANDROID,
            riskLevel = ToolRiskLevel.EXECUTE_COMMAND,
            parametersSchemaJson = """{"type":"object","properties":{"action":{"type":"string","enum":["open_url","set_timer","set_alarm","compose_email"]},"uri":{"type":"string"},"seconds":{"type":"integer"},"hour":{"type":"integer"},"minute":{"type":"integer"},"message":{"type":"string"},"to":{"type":"string"},"subject":{"type":"string"}},"required":["action"]}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val action = args["action"].orEmpty().lowercase()
            if (action == "open_url") {
                validateSafeIntentUri(args["uri"].orEmpty()).onFailure { err ->
                    return ToolResult(false, "", "Android intent blocked: ${err.message}")
                }
            }
            val ctx = appContext ?: return ToolResult(false, "", "Android Context unavailable in JVM test mode")
            return withContext(Dispatchers.Main) {
                runCatching {
                    val intent = when (action) {
                        "open_url" -> {
                            val safeUri = validateSafeIntentUri(args["uri"].orEmpty()).getOrThrow()
                            Intent(Intent.ACTION_VIEW, Uri.parse(safeUri))
                        }
                        "set_timer" -> {
                            val secs = args["seconds"]?.toIntOrNull() ?: error("Missing integer 'seconds'")
                            Intent(AlarmClock.ACTION_SET_TIMER).apply {
                                putExtra(AlarmClock.EXTRA_LENGTH, secs)
                                putExtra(AlarmClock.EXTRA_MESSAGE, args["message"] ?: "AI Assistant Timer")
                                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                            }
                        }
                        "set_alarm" -> {
                            val hour = args["hour"]?.toIntOrNull() ?: error("Missing integer 'hour'")
                            val minute = args["minute"]?.toIntOrNull() ?: 0
                            Intent(AlarmClock.ACTION_SET_ALARM).apply {
                                putExtra(AlarmClock.EXTRA_HOUR, hour)
                                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                                putExtra(AlarmClock.EXTRA_MESSAGE, args["message"] ?: "AI Assistant Alarm")
                            }
                        }
                        "compose_email" -> {
                            val to = args["to"].orEmpty().replace(Regex("[\\r\\n]"), "").trim()
                            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$to")).apply {
                                putExtra(Intent.EXTRA_SUBJECT, args["subject"].orEmpty())
                                putExtra(Intent.EXTRA_TEXT, args["message"].orEmpty())
                            }
                        }
                        else -> error("Unsupported action '$action'")
                    }.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(intent)
                    ToolResult(true, "Launched Android action '$action'.")
                }.getOrElse { ToolResult(false, "", "Android intent failed: ${it.message}") }
            }
        }
    }
)
