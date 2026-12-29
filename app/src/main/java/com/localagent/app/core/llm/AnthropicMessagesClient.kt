package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.DocumentCitation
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
import java.io.File
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Native Anthropic Messages API client (`POST /v1/messages`, `x-api-key`, `anthropic-version: 2023-06-01`).
 * v1.4.14 Pillar 3 upgrades:
 * - Ephemeral Prompt Caching (`cache_control: {"type": "ephemeral"}`) across system prompt, tool definitions,
 *   and stable conversation turn prefix (up to 3 breakpoints, with automatic HTTP 400/422 proxy fallback).
 * - Full cache token telemetry (`cache_read_input_tokens`, `cache_creation_input_tokens`).
 * - Native PDF (`application/pdf` base64) & Text (`text/plain`) `document` blocks with `citations: {"enabled": true}`
 *   and structured `citations` / `citations_delta` extraction.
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

    private fun ephemeralCacheObj(): JsonObject = buildJsonObject {
        put("type", "ephemeral")
    }

    private fun withEphemeralCache(block: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in block) put(k, v)
        put("cache_control", ephemeralCacheObj())
    }

    internal fun buildRequestBody(
        request: LlmRequest,
        stream: Boolean,
        disableThinking: Boolean = false,
        disableCacheControl: Boolean = false
    ): String {
        val cfg = request.config
        val usePromptCache = cfg.promptCacheEnabled && !disableCacheControl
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
                        val mime = att.mimeType.lowercase()
                        val lowerPath = att.path.lowercase()
                        val title = att.displayName.ifBlank { File(att.path).name.ifBlank { "document" } }
                        when {
                            mime.startsWith("image/") -> {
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
                            !disableCacheControl && (mime == "application/pdf" || lowerPath.endsWith(".pdf")) -> {
                                val b64 = ImageAttachmentHelper.encodeBase64(att.path)
                                if (b64 != null) {
                                    pushBlock("user", buildJsonObject {
                                        put("type", "document")
                                        put("title", title)
                                        putJsonObject("source") {
                                            put("type", "base64")
                                            put("media_type", "application/pdf")
                                            put("data", b64)
                                        }
                                        putJsonObject("citations") {
                                            put("enabled", true)
                                        }
                                    })
                                }
                            }
                            !disableCacheControl && (
                                mime.startsWith("text/") ||
                                    lowerPath.endsWith(".txt") ||
                                    lowerPath.endsWith(".md") ||
                                    lowerPath.endsWith(".csv") ||
                                    lowerPath.endsWith(".json")
                                ) -> {
                                val docFile = File(att.path)
                                val docText = if (docFile.exists() && docFile.isFile && docFile.length() in 1L..200_000L) {
                                    runCatching { docFile.readText(Charsets.UTF_8) }.getOrNull()
                                } else null
                                if (!docText.isNullOrBlank()) {
                                    pushBlock("user", buildJsonObject {
                                        put("type", "document")
                                        put("title", title)
                                        putJsonObject("source") {
                                            put("type", "text")
                                            put("media_type", "text/plain")
                                            put("data", docText)
                                        }
                                        putJsonObject("citations") {
                                            put("enabled", true)
                                        }
                                    })
                                }
                            }
                        }
                    }
                    val txt = m.content.ifBlank {
                        if (m.attachments.isNotEmpty()) "Analyze the attached document or image." else "(empty)"
                    }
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

        // Ephemeral prompt cache breakpoint #3: mark the end of the stable prefix right before the latest turn
        if (usePromptCache && anthMessages.size >= 2) {
            val prefixIdx = anthMessages.lastIndex - 1
            val prefixBlocks = anthMessages[prefixIdx].blocks
            if (prefixBlocks.isNotEmpty()) {
                val lastBlockIdx = prefixBlocks.lastIndex
                val targetBlock = prefixBlocks[lastBlockIdx]
                val bType = targetBlock["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (bType in setOf("text", "tool_result", "tool_use", "document", "image")) {
                    prefixBlocks[lastBlockIdx] = withEphemeralCache(targetBlock)
                }
            }
        }

        val useThinking = !disableThinking &&
            cfg.thinkingEffort != ThinkingEffort.AUTO &&
            cfg.thinkingEffort.anthropicBudgetTokens > 0
        val effectiveMaxTokens = if (useThinking) {
            maxOf(cfg.maxTokens.coerceAtLeast(256), cfg.thinkingEffort.anthropicBudgetTokens + 512).coerceAtMost(64000)
        } else {
            cfg.maxTokens.coerceAtLeast(256)
        }
        val thinkingBudget = if (useThinking) {
            cfg.thinkingEffort.anthropicBudgetTokens.coerceAtMost(effectiveMaxTokens - 256).coerceAtLeast(1024)
        } else 0

        val body = buildJsonObject {
            put("model", cfg.modelName)
            put("max_tokens", effectiveMaxTokens)
            put("temperature", if (useThinking) 1.0f else cfg.temperature)
            if (useThinking) {
                putJsonObject("thinking") {
                    put("type", "enabled")
                    put("budget_tokens", thinkingBudget)
                }
            }
            if (stream) put("stream", true)
            if (systemText.isNotBlank()) {
                if (usePromptCache) {
                    // Ephemeral prompt cache breakpoint #1: static system prompt block
                    putJsonArray("system") {
                        addJsonObject {
                            put("type", "text")
                            put("text", systemText)
                            put("cache_control", ephemeralCacheObj())
                        }
                    }
                } else {
                    put("system", systemText)
                }
            }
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
                    request.tools.forEachIndexed { idx, tool ->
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
                            // Ephemeral prompt cache breakpoint #2: final tool schema caches entire tool catalog
                            if (usePromptCache && idx == request.tools.lastIndex) {
                                put("cache_control", ephemeralCacheObj())
                            }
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

    private fun isCacheOrCitationsUnsupportedError(rawBody: String): Boolean {
        val lower = rawBody.lowercase()
        return lower.contains("cache_control") ||
            lower.contains("citations") ||
            lower.contains("document") ||
            lower.contains("ephemeral")
    }

    override suspend fun generate(request: LlmRequest): LlmResponse =
        executeGenerate(request, disableThinking = false, disableCacheControl = false)

    private suspend fun executeGenerate(
        request: LlmRequest,
        disableThinking: Boolean,
        disableCacheControl: Boolean
    ): LlmResponse = coroutineScope {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = buildEndpoint(cfg.baseUrl)
        val call = httpClient.newCall(
            buildHttpRequest(
                endpoint,
                cfg.apiKey,
                buildRequestBody(
                    request = request,
                    stream = false,
                    disableThinking = disableThinking,
                    disableCacheControl = disableCacheControl
                ),
                acceptSse = false
            )
        )
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { resp ->
                    val rawBody = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        if (!disableThinking && cfg.thinkingEffort != ThinkingEffort.AUTO &&
                            resp.code in setOf(400, 422) && rawBody.contains("thinking", ignoreCase = true)
                        ) {
                            return@withContext executeGenerate(request, disableThinking = true, disableCacheControl = disableCacheControl)
                        }
                        if (!disableCacheControl && resp.code in setOf(400, 422) && isCacheOrCitationsUnsupportedError(rawBody)) {
                            return@withContext executeGenerate(request, disableThinking = disableThinking, disableCacheControl = true)
                        }
                        throw IllegalStateException(formatHttpError(endpoint, resp.code, rawBody, resp.header("Retry-After")))
                    }
                    parseNonStreamingResponse(rawBody, cfg.modelName, request, start)
                }
            }
        } finally {
            cancelWatcher.cancel()
        }
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> =
        streamGenerateInternal(request, disableThinking = false, disableCacheControl = false)

    private fun streamGenerateInternal(
        request: LlmRequest,
        disableThinking: Boolean,
        disableCacheControl: Boolean
    ): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = buildEndpoint(cfg.baseUrl)
        val call = httpClient.newCall(
            buildHttpRequest(
                endpoint,
                cfg.apiKey,
                buildRequestBody(
                    request = request,
                    stream = true,
                    disableThinking = disableThinking,
                    disableCacheControl = disableCacheControl
                ),
                acceptSse = true
            )
        )
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }

        try {
            withContext(Dispatchers.IO) {
                var retryWithoutThinking = false
                var retryWithoutCache = false
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string().orEmpty()
                        if (!disableThinking && cfg.thinkingEffort != ThinkingEffort.AUTO &&
                            resp.code in setOf(400, 422) && errBody.contains("thinking", ignoreCase = true)
                        ) {
                            retryWithoutThinking = true
                            return@use
                        }
                        if (!disableCacheControl && resp.code in setOf(400, 422) && isCacheOrCitationsUnsupportedError(errBody)) {
                            retryWithoutCache = true
                            return@use
                        }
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
                    val citations = mutableListOf<DocumentCitation>()
                    var uncachedInputTokens = 0
                    var cacheReadTokens = 0
                    var cacheWriteTokens = 0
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
                                msgObj?.get("usage")?.jsonObject?.let { u ->
                                    u["input_tokens"]?.jsonPrimitive?.intOrNull?.let { uncachedInputTokens = it }
                                    u["cache_read_input_tokens"]?.jsonPrimitive?.intOrNull?.let { cacheReadTokens = it }
                                    u["cache_creation_input_tokens"]?.jsonPrimitive?.intOrNull?.let { cacheWriteTokens = it }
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
                                } else if (bType == "text") {
                                    block?.get("citations")?.jsonArray?.forEach { cElem ->
                                        parseCitationElement(cElem)?.let { citations.add(it) }
                                    }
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
                                    "citations_delta" -> {
                                        delta["citation"]?.let { cElem ->
                                            parseCitationElement(cElem)?.let { citations.add(it) }
                                        }
                                    }
                                }
                            }
                            "message_delta" -> {
                                root["usage"]?.jsonObject?.let { u ->
                                    u["output_tokens"]?.jsonPrimitive?.intOrNull?.let { completionTokens = it }
                                    u["cache_read_input_tokens"]?.jsonPrimitive?.intOrNull?.let { cacheReadTokens = it }
                                    u["cache_creation_input_tokens"]?.jsonPrimitive?.intOrNull?.let { cacheWriteTokens = it }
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

                    val distinctCitations = citations.distinctBy { "${it.title}|${it.pageOrLocation}|${it.citedText.take(60)}" }
                    val finalContent = appendCitationsFooterIfPresent(textBuf.toString(), distinctCitations)
                    if (finalContent.length > textBuf.length) {
                        send(LlmStreamChunk(delta = finalContent.substring(textBuf.length)))
                    }

                    val totalInputToks = uncachedInputTokens + cacheReadTokens + cacheWriteTokens
                    val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    val outToks = if (completionTokens > 0) completionTokens else TokenBudgetManager.estimateTokens(finalContent + thinkBuf.toString())
                    val tps = if (outToks > 0) outToks * 1000.0 / elapsed else 0.0
                    val runtimeInfo = ModelRuntimeInfo.fromConfig(
                        config = cfg.copy(activeCloudPresetId = "anthropic"),
                        reportedModel = reportedModel
                    )

                    send(
                        LlmStreamChunk(
                            done = true,
                            finalResponse = LlmResponse(
                                content = finalContent,
                                thinking = thinkBuf.toString().trim(),
                                toolCalls = calls,
                                promptTokens = if (totalInputToks > 0) totalInputToks else TokenBudgetManager.estimateTokens(request.messages),
                                completionTokens = outToks,
                                cachedTokens = cacheReadTokens,
                                cacheWriteTokens = cacheWriteTokens,
                                tokensPerSec = tps,
                                latencyMs = elapsed,
                                providerName = "anthropic (${runtimeInfo.effectiveModelId()})",
                                runtimeInfo = runtimeInfo,
                                citations = distinctCitations
                            )
                        )
                    )
                }
                if (retryWithoutThinking) {
                    streamGenerateInternal(request, disableThinking = true, disableCacheControl = disableCacheControl).collect { send(it) }
                } else if (retryWithoutCache) {
                    streamGenerateInternal(request, disableThinking = disableThinking, disableCacheControl = true).collect { send(it) }
                }
            }
        } finally {
            cancelWatcher.cancel()
            call.cancel()
        }
    }

    private fun parseCitationElement(elem: JsonElement): DocumentCitation? {
        val obj = runCatching { elem.jsonObject }.getOrNull() ?: return null
        val title = obj["document_title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val cited = obj["cited_text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val startPage = obj["start_page_number"]?.jsonPrimitive?.intOrNull
        val endPage = obj["end_page_number"]?.jsonPrimitive?.intOrNull
        val startChar = obj["start_char_index"]?.jsonPrimitive?.intOrNull
        val loc = when {
            startPage != null && endPage != null && endPage > startPage -> "p. $startPage–$endPage"
            startPage != null -> "p. $startPage"
            startChar != null -> "offset $startChar"
            else -> ""
        }
        if (title.isEmpty() && cited.isEmpty()) return null
        return DocumentCitation(title = title.ifBlank { "Document" }, citedText = cited.take(180), pageOrLocation = loc)
    }

    private fun appendCitationsFooterIfPresent(text: String, citations: List<DocumentCitation>): String {
        if (citations.isEmpty() || text.isBlank()) return text
        val footer = buildString {
            appendLine()
            appendLine()
            appendLine("> [!NOTE]")
            appendLine("> **Document Citations:**")
            citations.take(6).forEachIndexed { i, c ->
                val loc = if (c.pageOrLocation.isNotBlank()) " (${c.pageOrLocation})" else ""
                val snippet = if (c.citedText.isNotBlank()) " — *\"${c.citedText.replace('\n', ' ').take(110)}\"*" else ""
                appendLine("> ${i + 1}. **${c.title}**$loc$snippet")
            }
        }.trimEnd()
        return text.trimEnd() + footer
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
        val citations = mutableListOf<DocumentCitation>()

        root["content"]?.jsonArray?.forEach { elem ->
            val obj = elem.jsonObject
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> {
                    obj["text"]?.jsonPrimitive?.contentOrNull?.let { textParts.add(it) }
                    obj["citations"]?.jsonArray?.forEach { cElem ->
                        parseCitationElement(cElem)?.let { citations.add(it) }
                    }
                }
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
        val uncachedIn = usage?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: 0
        val cacheRead = usage?.get("cache_read_input_tokens")?.jsonPrimitive?.intOrNull ?: 0
        val cacheWrite = usage?.get("cache_creation_input_tokens")?.jsonPrimitive?.intOrNull ?: 0
        val totalIn = (uncachedIn + cacheRead + cacheWrite).takeIf { it > 0 }
            ?: TokenBudgetManager.estimateTokens(request.messages)
        val distinctCitations = citations.distinctBy { "${it.title}|${it.pageOrLocation}|${it.citedText.take(60)}" }
        val finalContent = appendCitationsFooterIfPresent(textParts.joinToString("\n").trim(), distinctCitations)
        val outTok = usage?.get("output_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(finalContent)
        return LlmResponse(
            content = finalContent,
            thinking = thinkParts.joinToString("\n").trim(),
            toolCalls = calls,
            promptTokens = totalIn,
            completionTokens = outTok,
            cachedTokens = cacheRead,
            cacheWriteTokens = cacheWrite,
            latencyMs = System.currentTimeMillis() - start,
            providerName = "anthropic (${runtimeInfo.effectiveModelId()})",
            runtimeInfo = runtimeInfo,
            citations = distinctCitations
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
