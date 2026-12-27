package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.ToolCallRequest
import com.localagent.app.core.tools.ImageAttachmentHelper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Native Anthropic Messages API client (`POST /v1/messages`, `x-api-key`, `anthropic-version: 2023-06-01`).
 * Supports streaming SSE (`text_delta`, `thinking_delta`, `input_json_delta` for `tool_use`),
 * `tool_result` multi-turn block merging, usage extraction, and immediate OkHttp call cancellation.
 */
class AnthropicMessagesClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .build()
) : LlmClient {
    override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildRequestBody(request: LlmRequest, stream: Boolean): String {
        val cfg = request.config
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)
        val baseSystemText = compacted
            .filter { it.role == ChatRole.SYSTEM && it.content.isNotBlank() }
            .joinToString("\n\n") { it.content }
        val systemText = if (request.requireJson && request.tools.isEmpty()) {
            val jsonDirective = "Output ONLY a single valid JSON object matching the user's request, with no markdown fences, preamble, or trailing commentary."
            if (baseSystemText.isBlank()) jsonDirective else "$baseSystemText\n\n$jsonDirective"
        } else {
            baseSystemText
        }

        // Build strictly alternating user/assistant messages, merging consecutive same-role entries
        data class AnthMsg(val role: String, val blocks: MutableList<JsonObject>)
        val anthMessages = mutableListOf<AnthMsg>()

        fun pushBlock(role: String, block: JsonObject) {
            val last = anthMessages.lastOrNull()
            if (last != null && last.role == role) {
                last.blocks.add(block)
            } else {
                anthMessages.add(AnthMsg(role, mutableListOf(block)))
            }
        }

        for (m in compacted) {
            when (m.role) {
                ChatRole.SYSTEM -> Unit
                ChatRole.USER -> {
                    for (att in m.attachments) {
                        if (att.mimeType.startsWith("image/", ignoreCase = true)) {
                            val b64 = ImageAttachmentHelper.encodeBase64(att.path)
                            if (b64 != null) {
                                pushBlock("user", buildJsonObject {
                                    put("type", "image")
                                    putJsonObject("source") {
                                        put("type", "base64")
                                        put("media_type", att.mimeType)
                                        put("data", b64)
                                    }
                                })
                            }
                        }
                    }
                    val txt = m.content.ifBlank { if (m.attachments.isNotEmpty()) "Describe this image." else "(empty)" }
                    pushBlock("user", buildJsonObject {
                        put("type", "text")
                        put("text", txt)
                    })
                }
                ChatRole.ASSISTANT -> {
                    if (m.content.isNotBlank()) {
                        pushBlock("assistant", buildJsonObject {
                            put("type", "text")
                            put("text", m.content)
                        })
                    }
                    for (tc in m.toolCalls) {
                        val inputElem = runCatching { json.parseToJsonElement(tc.argumentsJson).jsonObject }
                            .getOrElse { buildJsonObject {} }
                        pushBlock("assistant", buildJsonObject {
                            put("type", "tool_use")
                            put("id", tc.id)
                            put("name", tc.name)
                            put("input", inputElem)
                        })
                    }
                    if (m.content.isBlank() && m.toolCalls.isEmpty()) {
                        pushBlock("assistant", buildJsonObject {
                            put("type", "text")
                            put("text", "...")
                        })
                    }
                }
                ChatRole.TOOL -> {
                    val toolId = m.toolCallId?.takeIf { it.isNotBlank() } ?: "tool_${m.id}"
                    pushBlock("user", buildJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", toolId)
                        put("content", m.content)
                        if (!m.toolSuccess) put("is_error", true)
                    })
                }
            }
        }

        if (anthMessages.isEmpty() || anthMessages.first().role != "user") {
            anthMessages.add(
                0,
                AnthMsg("user", mutableListOf(buildJsonObject { put("type", "text"); put("text", "Continue.") }))
            )
        }

        val body = buildJsonObject {
            put("model", cfg.modelName)
            put("max_tokens", cfg.maxTokens.coerceAtLeast(256))
            put("temperature", cfg.temperature)
            if (stream) put("stream", true)
            if (systemText.isNotBlank()) put("system", systemText)
            putJsonArray("messages") {
                for (msg in anthMessages) {
                    addJsonObject {
                        put("role", msg.role)
                        putJsonArray("content") {
                            msg.blocks.forEach { add(it) }
                        }
                    }
                }
            }
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    for (tool in request.tools) {
                        val parsedObj = runCatching { json.parseToJsonElement(tool.parametersSchemaJson).jsonObject }.getOrNull()
                        val schemaElem = if (parsedObj != null) {
                            if (parsedObj["type"]?.jsonPrimitive?.contentOrNull == "object") {
                                parsedObj
                            } else {
                                buildJsonObject {
                                    put("type", "object")
                                    for ((k, v) in parsedObj) {
                                        if (k != "type") put(k, v)
                                    }
                                    if ("properties" !in parsedObj) putJsonObject("properties") {}
                                }
                            }
                        } else {
                            buildJsonObject {
                                put("type", "object")
                                putJsonObject("properties") {}
                            }
                        }
                        addJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("input_schema", schemaElem)
                        }
                    }
                }
            }
        }
        return body.toString()
    }

    private fun buildEndpoint(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        return when {
            clean.endsWith("/messages", ignoreCase = true) -> clean
            clean.endsWith("/v1", ignoreCase = true) -> "$clean/messages"
            else -> "$clean/v1/messages"
        }
    }

    private fun buildHttpRequest(endpoint: String, apiKey: String, body: String, acceptSse: Boolean): Request {
        OpenAiCompatibleClient.validateAuthTransportSecurity(endpoint, apiKey)
        val b = Request.Builder()
            .url(endpoint)
            .header("x-api-key", apiKey.trim())
            .header("anthropic-version", ANTHROPIC_VERSION)
            .post(body.toRequestBody(jsonMediaType))
        if (acceptSse) b.header("Accept", "text/event-stream")
        return b.build()
    }

    override suspend fun generate(request: LlmRequest): LlmResponse = coroutineScope {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = buildEndpoint(cfg.baseUrl)
        val call = httpClient.newCall(buildHttpRequest(endpoint, cfg.apiKey, buildRequestBody(request, stream = false), acceptSse = false))
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { resp ->
                    val rawBody = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(formatHttpError(endpoint, resp.code, rawBody, resp.header("Retry-After")))
                    }
                    parseNonStreamingResponse(rawBody, cfg.modelName, request, start)
                }
            }
        } finally {
            cancelWatcher.cancel()
        }
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = buildEndpoint(cfg.baseUrl)
        val call = httpClient.newCall(buildHttpRequest(endpoint, cfg.apiKey, buildRequestBody(request, stream = true), acceptSse = true))
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }

        try {
            withContext(Dispatchers.IO) {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string().orEmpty()
                        throw IllegalStateException(formatHttpError(endpoint, resp.code, errBody, resp.header("Retry-After")))
                    }
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (!contentType.contains("text/event-stream")) {
                        val rawBody = resp.body?.string().orEmpty()
                        val parsed = parseNonStreamingResponse(rawBody, cfg.modelName, request, start)
                        if (parsed.thinking.isNotEmpty()) send(LlmStreamChunk(thinkingDelta = parsed.thinking))
                        if (parsed.content.isNotEmpty()) send(LlmStreamChunk(delta = parsed.content))
                        send(LlmStreamChunk(done = true, finalResponse = parsed))
                        return@use
                    }

                    val textBuf = StringBuilder()
                    val thinkBuf = StringBuilder()
                    val toolAccum = LinkedHashMap<Int, ToolUseAccum>()
                    var promptTokens = 0
                    var completionTokens = 0
                    var reportedModel: String? = null

                    val reader = BufferedReader(InputStreamReader(resp.body!!.byteStream(), Charsets.UTF_8))
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val trimmed = line!!.trim()
                        if (!trimmed.startsWith("data:")) continue
                        val payload = trimmed.removePrefix("data:").trim()
                        if (payload.isEmpty() || payload == "[DONE]") continue

                        val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                        val evType = root["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        when (evType) {
                            "error" -> {
                                val errObj = root["error"]?.jsonObject
                                val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: payload.take(240)
                                val errType = errObj?.get("type")?.jsonPrimitive?.contentOrNull ?: "error"
                                throw IllegalStateException("Anthropic API error ($errType): $msg")
                            }
                            "message_start" -> {
                                val msgObj = root["message"]?.jsonObject
                                msgObj?.get("model")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let {
                                    reportedModel = it
                                }
                                msgObj?.get("usage")?.jsonObject?.get("input_tokens")?.jsonPrimitive?.intOrNull?.let {
                                    promptTokens = it
                                }
                            }
                            "content_block_start" -> {
                                val idx = root["index"]?.jsonPrimitive?.intOrNull ?: toolAccum.size
                                val block = root["content_block"]?.jsonObject
                                val bType = block?.get("type")?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (bType == "tool_use") {
                                    val id = block?.get("id")?.jsonPrimitive?.contentOrNull ?: "tc-${UUID.randomUUID().toString().take(8)}"
                                    val name = block?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                                    val initInput = block?.get("input")?.jsonObject
                                    val initJson = if (initInput != null && initInput.isNotEmpty()) initInput.toString() else null
                                    val acc = ToolUseAccum(id = id, name = name, initInputJson = initJson)
                                    toolAccum[idx] = acc
                                    if (name.isNotBlank()) send(LlmStreamChunk(toolCallDraftName = name))
                                }
                            }
                            "content_block_delta" -> {
                                val idx = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                                val delta = root["delta"]?.jsonObject ?: continue
                                when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                                    "text_delta" -> {
                                        val piece = delta["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                        if (piece.isNotEmpty()) {
                                            textBuf.append(piece)
                                            send(LlmStreamChunk(delta = piece))
                                        }
                                    }
                                    "thinking_delta" -> {
                                        val piece = delta["thinking"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                        if (piece.isNotEmpty()) {
                                            thinkBuf.append(piece)
                                            send(LlmStreamChunk(thinkingDelta = piece))
                                        }
                                    }
                                    "input_json_delta" -> {
                                        val partial = delta["partial_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                        if (partial.isNotEmpty()) {
                                            toolAccum[idx]?.let { acc ->
                                                acc.hasReceivedDeltas = true
                                                acc.deltaArgs.append(partial)
                                            }
                                        }
                                    }
                                }
                            }
                            "message_delta" -> {
                                root["usage"]?.jsonObject?.get("output_tokens")?.jsonPrimitive?.intOrNull?.let {
                                    completionTokens = it
                                }
                            }
                            "message_stop" -> break
                        }
                    }

                    val calls = toolAccum.values.mapNotNull { acc ->
                        if (acc.name.isBlank()) return@mapNotNull null
                        val rawArgs = acc.resolvedRawArgs()
                        val cleanArgs = runCatching { json.parseToJsonElement(rawArgs); rawArgs }
                            .getOrElse { ToolSchemaParser.repairMalformedJson(rawArgs) }
                        ToolCallRequest(
                            id = acc.id,
                            name = acc.name,
                            argumentsJson = cleanArgs,
                            idempotencyKey = ToolSchemaParser.computeIdempotencyKey(acc.name, cleanArgs)
                        )
                    }

                    val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    val outToks = if (completionTokens > 0) completionTokens else TokenBudgetManager.estimateTokens(textBuf.toString() + thinkBuf.toString())
                    val tps = if (outToks > 0) outToks * 1000.0 / elapsed else 0.0
                    val runtimeInfo = ModelRuntimeInfo.fromConfig(
                        config = cfg.copy(activeCloudPresetId = "anthropic"),
                        reportedModel = reportedModel
                    )

                    send(
                        LlmStreamChunk(
                            done = true,
                            finalResponse = LlmResponse(
                                content = textBuf.toString(),
                                thinking = thinkBuf.toString().trim(),
                                toolCalls = calls,
                                promptTokens = if (promptTokens > 0) promptTokens else TokenBudgetManager.estimateTokens(request.messages),
                                completionTokens = outToks,
                                tokensPerSec = tps,
                                latencyMs = elapsed,
                                providerName = "anthropic (${runtimeInfo.effectiveModelId()})",
                                runtimeInfo = runtimeInfo
                            )
                        )
                    )
                }
            }
        } finally {
            cancelWatcher.cancel()
            call.cancel()
        }
    }

    private fun parseNonStreamingResponse(
        rawBody: String,
        modelName: String,
        request: LlmRequest,
        start: Long
    ): LlmResponse {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrElse { err ->
            throw IllegalStateException("Invalid JSON from Anthropic: ${err.message} | Preview: ${rawBody.take(160)}")
        }
        root["error"]?.jsonObject?.let { err ->
            val msg = err["message"]?.jsonPrimitive?.contentOrNull ?: err.toString()
            throw IllegalStateException("Anthropic API error: $msg")
        }
        val textParts = mutableListOf<String>()
        val thinkParts = mutableListOf<String>()
        val calls = mutableListOf<ToolCallRequest>()

        root["content"]?.jsonArray?.forEach { elem ->
            val obj = elem.jsonObject
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> obj["text"]?.jsonPrimitive?.contentOrNull?.let { textParts.add(it) }
                "thinking" -> obj["thinking"]?.jsonPrimitive?.contentOrNull?.let { thinkParts.add(it) }
                "tool_use" -> {
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "tc-${UUID.randomUUID().toString().take(8)}"
                    val args = obj["input"]?.toString() ?: "{}"
                    calls.add(
                        ToolCallRequest(
                            id = id,
                            name = name,
                            argumentsJson = args,
                            idempotencyKey = ToolSchemaParser.computeIdempotencyKey(name, args)
                        )
                    )
                }
            }
        }

        val usage = root["usage"]?.jsonObject
        val reportedModel = root["model"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        val runtimeInfo = ModelRuntimeInfo.fromConfig(
            config = request.config.copy(activeCloudPresetId = "anthropic"),
            reportedModel = reportedModel
        )
        val inTok = usage?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(request.messages)
        val outTok = usage?.get("output_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(textParts.joinToString(""))
        return LlmResponse(
            content = textParts.joinToString("\n").trim(),
            thinking = thinkParts.joinToString("\n").trim(),
            toolCalls = calls,
            promptTokens = inTok,
            completionTokens = outTok,
            latencyMs = System.currentTimeMillis() - start,
            providerName = "anthropic (${runtimeInfo.effectiveModelId()})",
            runtimeInfo = runtimeInfo
        )
    }

    private fun formatHttpError(endpoint: String, code: Int, rawBody: String, retryAfter: String?): String {
        val retryNote = retryAfter?.trim()?.takeIf { it.isNotBlank() }?.let { " [retry-after:${it}s]" }.orEmpty()
        return "Anthropic endpoint HTTP $code$retryNote ($endpoint): ${rawBody.take(300)}"
    }

    private class ToolUseAccum(
        val id: String,
        val name: String,
        val initInputJson: String? = null
    ) {
        val deltaArgs = StringBuilder()
        var hasReceivedDeltas: Boolean = false

        fun resolvedRawArgs(): String =
            if (hasReceivedDeltas) {
                deltaArgs.toString().ifBlank { "{}" }
            } else {
                initInputJson?.takeIf { it.isNotBlank() } ?: "{}"
            }
    }

    companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"

        fun isAnthropicTarget(baseUrl: String, apiKey: String, presetId: String = ""): Boolean {
            val lowerUrl = baseUrl.trim().lowercase()
            return lowerUrl.contains("api.anthropic.com") ||
                presetId.equals("anthropic", ignoreCase = true) ||
                (apiKey.trim().startsWith("sk-ant-") && lowerUrl.isBlank())
        }
    }
}
