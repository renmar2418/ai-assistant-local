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
 * OpenAI-compatible client for LAN Ollama / LM Studio / llama.cpp-server / cloud endpoints.
 * Features (v1.4.4):
 * - Transparent dispatch to [AnthropicMessagesClient] for `api.anthropic.com` / `sk-ant-` keys.
 * - Immediate OkHttp `call.cancel()` on coroutine cancellation (zero 120s socket leaks on Stop).
 * - Full SSE streaming with `stream_options.include_usage` (graceful fallback on older servers).
 * - Same-model XML `<tool_call>` fallback when a cloud/free model rejects native `tools` (HTTP 400).
 */
class OpenAiCompatibleClient(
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
    private val anthropicClient = AnthropicMessagesClient(httpClient)

    internal fun buildRequestBody(
        request: LlmRequest,
        stream: Boolean,
        includeStreamOptions: Boolean = stream,
        forceXmlTools: Boolean = false,
        reasoningEffortOverride: String? = null,
        omitReasoningEffort: Boolean = false
    ): String {
        val cfg = request.config
        val baseMessages = if (forceXmlTools && request.tools.isNotEmpty()) {
            injectXmlToolInstructions(request.messages, request.tools)
        } else {
            request.messages
        }
        val compacted = TokenBudgetManager.compactMessages(baseMessages, cfg.contextLength)
        val effectiveEffort = if (omitReasoningEffort) null
            else (reasoningEffortOverride ?: cfg.thinkingEffort.apiValue).takeIf { it.isNotBlank() }
        val bodyJson = buildJsonObject {
            put("model", cfg.modelName)
            put("temperature", cfg.temperature)
            put("max_tokens", cfg.maxTokens)
            if (effectiveEffort != null) {
                put("reasoning_effort", effectiveEffort)
            }
            if (stream) {
                put("stream", true)
                if (includeStreamOptions) {
                    putJsonObject("stream_options") {
                        put("include_usage", true)
                    }
                }
            }
            if (request.requireJson && request.tools.isEmpty()) {
                putJsonObject("response_format") {
                    put("type", "json_object")
                }
            }
            putJsonArray("messages") {
                for (m in compacted) {
                    if (forceXmlTools && m.role == ChatRole.TOOL) {
                        addJsonObject {
                            put("role", "user")
                            put("content", "<tool_response name=\"${m.toolName ?: "tool"}\">\n${m.content}\n</tool_response>")
                        }
                    } else if (forceXmlTools && m.role == ChatRole.ASSISTANT && m.toolCalls.isNotEmpty()) {
                        val xml = ToolSchemaParser.formatAssistantToolCallsAsXml(m.toolCalls)
                        val combined = listOf(m.content, xml).filter { it.isNotBlank() }.joinToString("\n")
                        addJsonObject {
                            put("role", "assistant")
                            put("content", combined)
                        }
                    } else {
                        val imageDataUrls = if (m.role == ChatRole.USER && m.attachments.isNotEmpty()) {
                            m.attachments.mapNotNull { ImageAttachmentHelper.encodeDataUrl(it) }
                        } else emptyList()

                        addJsonObject {
                            put("role", m.role.name.lowercase())
                            if (imageDataUrls.isNotEmpty()) {
                                putJsonArray("content") {
                                    if (m.content.isNotBlank()) {
                                        addJsonObject {
                                            put("type", "text")
                                            put("text", m.content)
                                        }
                                    }
                                    for (dataUrl in imageDataUrls) {
                                        addJsonObject {
                                            put("type", "image_url")
                                            putJsonObject("image_url") {
                                                put("url", dataUrl)
                                            }
                                        }
                                    }
                                }
                            } else if (m.role == ChatRole.ASSISTANT && m.toolCalls.isNotEmpty() && m.content.isBlank()) {
                                put("content", JsonNull)
                            } else {
                                put("content", m.content)
                            }
                            if (m.role == ChatRole.TOOL) {
                                m.toolCallId?.let { put("tool_call_id", it) }
                                m.toolName?.takeIf { it.isNotBlank() }?.let { put("name", it) }
                            }
                            if (m.toolCalls.isNotEmpty()) {
                                putJsonArray("tool_calls") {
                                    for (tc in m.toolCalls) {
                                        addJsonObject {
                                            put("id", tc.id)
                                            put("type", "function")
                                            putJsonObject("function") {
                                                put("name", tc.name)
                                                put("arguments", tc.argumentsJson)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (!forceXmlTools && request.tools.isNotEmpty()) {
                put("tools", ToolSchemaParser.buildOpenAiToolsJson(request.tools))
                put("tool_choice", "auto")
            }
        }
        return bodyJson.toString()
    }

    private fun injectXmlToolInstructions(
        messages: List<ChatMessage>,
        tools: List<com.localagent.app.core.tools.ToolDefinition>
    ): List<ChatMessage> {
        val toolPrompt = ToolSchemaParser.buildCompactToolPrompt(tools, ultraCompact = false)
        val firstSysIdx = messages.indexOfFirst { it.role == ChatRole.SYSTEM }
        return if (firstSysIdx >= 0) {
            messages.mapIndexed { idx, m ->
                if (idx == firstSysIdx) m.copy(content = "${m.content}\n\n$toolPrompt") else m
            }
        } else {
            listOf(ChatMessage("xml-tools-sys", ChatRole.SYSTEM, toolPrompt)) + messages
        }
    }

    override suspend fun generate(request: LlmRequest): LlmResponse {
        val cfg = request.config
        val normalizedBase = normalizeBaseUrl(cfg.baseUrl)
        if (AnthropicMessagesClient.isAnthropicTarget(normalizedBase, cfg.apiKey, cfg.activeCloudPresetId)) {
            return anthropicClient.generate(request.copy(config = cfg.copy(baseUrl = normalizedBase)))
        }
        return executeGenerate(request, normalizedBase, forceXmlTools = false)
    }

    private fun isReasoningEffortUnsupportedBody(body: String): Boolean {
        val lower = body.lowercase()
        return lower.contains("reasoning_effort") ||
            lower.contains("xhigh") ||
            lower.contains("thinking") ||
            (lower.contains("unsupported") && lower.contains("effort")) ||
            (lower.contains("unknown") && lower.contains("parameter") && lower.contains("reasoning"))
    }

    private suspend fun executeGenerate(
        request: LlmRequest,
        normalizedBase: String,
        forceXmlTools: Boolean,
        reasoningEffortOverride: String? = null,
        omitReasoningEffort: Boolean = false
    ): LlmResponse = coroutineScope {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = "$normalizedBase/chat/completions"
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)
        val sentEffort = if (omitReasoningEffort) null
            else (reasoningEffortOverride ?: cfg.thinkingEffort.apiValue).takeIf { it.isNotBlank() }

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(
                buildRequestBody(
                    request = request,
                    stream = false,
                    includeStreamOptions = false,
                    forceXmlTools = forceXmlTools,
                    reasoningEffortOverride = reasoningEffortOverride,
                    omitReasoningEffort = omitReasoningEffort
                ).toRequestBody(jsonMediaType)
            )
        applyCommonHeaders(reqBuilder, normalizedBase, cfg.apiKey)

        val call = httpClient.newCall(reqBuilder.build())
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { resp ->
                    val rawBody = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        if (sentEffort != null && resp.code in setOf(400, 422) && isReasoningEffortUnsupportedBody(rawBody)) {
                            return@withContext if (sentEffort == "xhigh") {
                                executeGenerate(request, normalizedBase, forceXmlTools, reasoningEffortOverride = "high", omitReasoningEffort = false)
                            } else {
                                executeGenerate(request, normalizedBase, forceXmlTools, reasoningEffortOverride = null, omitReasoningEffort = true)
                            }
                        }
                        if (!forceXmlTools && request.tools.isNotEmpty() && resp.code in setOf(400, 422) && isToolUnsupportedBody(rawBody)) {
                            return@withContext executeGenerate(request, normalizedBase, forceXmlTools = true, reasoningEffortOverride = reasoningEffortOverride, omitReasoningEffort = omitReasoningEffort)
                        }
                        throw IllegalStateException(formatHttpError(endpoint, resp.code, rawBody, resp.header("Retry-After")))
                    }
                    parseNonStreamingResponse(rawBody, endpoint, request, compacted, start)
                }
            }
        } finally {
            cancelWatcher.cancel()
        }
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> {
        val cfg = request.config
        val normalizedBase = normalizeBaseUrl(cfg.baseUrl)
        if (AnthropicMessagesClient.isAnthropicTarget(normalizedBase, cfg.apiKey, cfg.activeCloudPresetId)) {
            return anthropicClient.streamGenerate(request.copy(config = cfg.copy(baseUrl = normalizedBase)))
        }
        return streamOpenAi(request, normalizedBase, includeStreamOptions = true, forceXmlTools = false)
    }

    private fun streamOpenAi(
        request: LlmRequest,
        normalizedBase: String,
        includeStreamOptions: Boolean,
        forceXmlTools: Boolean,
        reasoningEffortOverride: String? = null,
        omitReasoningEffort: Boolean = false
    ): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = "$normalizedBase/chat/completions"
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)
        val sentEffort = if (omitReasoningEffort) null
            else (reasoningEffortOverride ?: cfg.thinkingEffort.apiValue).takeIf { it.isNotBlank() }

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Accept", "text/event-stream")
            .post(
                buildRequestBody(
                    request = request,
                    stream = true,
                    includeStreamOptions = includeStreamOptions,
                    forceXmlTools = forceXmlTools,
                    reasoningEffortOverride = reasoningEffortOverride,
                    omitReasoningEffort = omitReasoningEffort
                ).toRequestBody(jsonMediaType)
            )
        applyCommonHeaders(reqBuilder, normalizedBase, cfg.apiKey)

        val call = httpClient.newCall(reqBuilder.build())
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }

        try {
            withContext(Dispatchers.IO) {
                var retryWithoutStreamOptions = false
                var retryWithXmlTools = false
                var retryDowngradeEffort = false
                var retryOmitEffort = false

                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string().orEmpty()
                        if (sentEffort != null && resp.code in setOf(400, 422) && isReasoningEffortUnsupportedBody(errBody)) {
                            if (sentEffort == "xhigh") {
                                retryDowngradeEffort = true
                            } else {
                                retryOmitEffort = true
                            }
                            return@use
                        }
                        if (includeStreamOptions && resp.code in setOf(400, 422) && errBody.contains("stream_options", ignoreCase = true)) {
                            retryWithoutStreamOptions = true
                            return@use
                        }
                        if (!forceXmlTools && request.tools.isNotEmpty() && resp.code in setOf(400, 422) && isToolUnsupportedBody(errBody)) {
                            retryWithXmlTools = true
                            return@use
                        }
                        throw IllegalStateException(formatHttpError(endpoint, resp.code, errBody, resp.header("Retry-After")))
                    }
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (!contentType.contains("text/event-stream")) {
                        val rawBody = resp.body?.string().orEmpty()
                        val parsed = parseNonStreamingResponse(rawBody, endpoint, request, compacted, start)
                        if (parsed.thinking.isNotEmpty()) send(LlmStreamChunk(thinkingDelta = parsed.thinking))
                        if (parsed.content.isNotEmpty()) send(LlmStreamChunk(delta = parsed.content))
                        send(LlmStreamChunk(done = true, finalResponse = parsed))
                        return@use
                    }

                    val tagParser = StreamTagParser()
                    val rawContentBuf = StringBuilder()
                    val reasoningBuf = StringBuilder()
                    val toolAccum = LinkedHashMap<Int, ToolCallAccumulator>()
                    var promptTokens = 0
                    var completionTokens = 0
                    var cachedTokens = 0
                    var reportedModel: String? = null

                    val reader = BufferedReader(InputStreamReader(resp.body!!.byteStream(), Charsets.UTF_8))
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val trimmed = line!!.trim()
                        if (!trimmed.startsWith("data:")) continue
                        val payload = trimmed.removePrefix("data:").trim()
                        if (payload.isEmpty()) continue
                        if (payload == "[DONE]") break

                        val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                        root["model"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let {
                            reportedModel = it
                        }
                        root["error"]?.let { errElem ->
                            val errObj = runCatching { errElem.jsonObject }.getOrNull()
                            val code = errObj?.get("code")?.jsonPrimitive?.contentOrNull ?: "500"
                            val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: errElem.toString().take(240)
                            throw IllegalStateException("OpenAI-compatible endpoint HTTP $code: $msg")
                        }
                        root["usage"]?.jsonObject?.let { u ->
                            u["prompt_tokens"]?.jsonPrimitive?.intOrNull?.let { promptTokens = it }
                            u["completion_tokens"]?.jsonPrimitive?.intOrNull?.let { completionTokens = it }
                            (u["prompt_tokens_details"]?.jsonObject?.get("cached_tokens")?.jsonPrimitive?.intOrNull
                                ?: u["prompt_cache_hit_tokens"]?.jsonPrimitive?.intOrNull)?.let { cachedTokens = it }
                        }
                        val delta = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject ?: continue

                        val reasoningDelta = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                            ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
                        if (!reasoningDelta.isNullOrEmpty()) {
                            reasoningBuf.append(reasoningDelta)
                            send(LlmStreamChunk(thinkingDelta = reasoningDelta))
                        }

                        val textDelta = delta["content"]?.jsonPrimitive?.contentOrNull
                        if (!textDelta.isNullOrEmpty()) {
                            rawContentBuf.append(textDelta)
                            for (ev in tagParser.push(textDelta)) {
                                when (ev) {
                                    is ParsedStreamChunk.ProseDelta -> send(LlmStreamChunk(delta = ev.text))
                                    is ParsedStreamChunk.ThinkingDelta -> send(LlmStreamChunk(thinkingDelta = ev.text))
                                    is ParsedStreamChunk.ToolCallDrafting -> send(LlmStreamChunk(toolCallDraftName = ev.toolName))
                                }
                            }
                        }

                        delta["tool_calls"]?.jsonArray?.forEach { tcElem ->
                            val tcObj = tcElem.jsonObject
                            val idx = tcObj["index"]?.jsonPrimitive?.intOrNull ?: toolAccum.size
                            val acc = toolAccum.getOrPut(idx) { ToolCallAccumulator() }
                            tcObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { acc.id = it }
                            val fn = tcObj["function"]?.jsonObject
                            val namePiece = fn?.get("name")?.jsonPrimitive?.contentOrNull
                            if (!namePiece.isNullOrEmpty()) {
                                acc.name.append(namePiece)
                                val currentName = acc.name.toString().trim()
                                if (currentName.isNotEmpty() && currentName != acc.lastEmittedName) {
                                    acc.lastEmittedName = currentName
                                    send(LlmStreamChunk(toolCallDraftName = currentName))
                                }
                            }
                            fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
                        }
                    }

                    for (ev in tagParser.finish()) {
                        when (ev) {
                            is ParsedStreamChunk.ProseDelta -> send(LlmStreamChunk(delta = ev.text))
                            is ParsedStreamChunk.ThinkingDelta -> send(LlmStreamChunk(thinkingDelta = ev.text))
                            is ParsedStreamChunk.ToolCallDrafting -> send(LlmStreamChunk(toolCallDraftName = ev.toolName))
                        }
                    }

                    val parsedCalls = toolAccum.values.mapNotNull { acc ->
                        val name = acc.name.toString().trim()
                        if (name.isEmpty()) return@mapNotNull null
                        val rawArgs = acc.args.toString().ifBlank { "{}" }
                        val cleanArgs = runCatching { json.parseToJsonElement(rawArgs); rawArgs }
                            .getOrElse { ToolSchemaParser.repairMalformedJson(rawArgs) }
                        ToolCallRequest(
                            id = acc.id.ifBlank { "tc-${UUID.randomUUID().toString().take(8)}" },
                            name = name,
                            argumentsJson = cleanArgs,
                            idempotencyKey = ToolSchemaParser.computeIdempotencyKey(name, cleanArgs)
                        )
                    }

                    val rawText = rawContentBuf.toString()
                    val (withoutThink, embeddedThink) = StreamTagParser.stripThinkingTags(rawText)
                    val combinedThink = listOf(reasoningBuf.toString().trim(), embeddedThink)
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                    val knownNames = request.tools.map { it.name }.toSet()
                    val (cleanContent, fallbackCalls) = if (parsedCalls.isEmpty()) {
                        ToolSchemaParser.extractToolCalls(withoutThink, knownNames)
                    } else {
                        withoutThink to emptyList()
                    }

                    val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    val compToks = if (completionTokens > 0) completionTokens else TokenBudgetManager.estimateTokens(rawText + combinedThink)
                    val tps = if (compToks > 0) compToks * 1000.0 / elapsed else 0.0
                    val modeTag = if (forceXmlTools) " xml-tools" else ""
                    val runtimeInfo = ModelRuntimeInfo.fromConfig(
                        config = cfg.copy(baseUrl = normalizedBase),
                        reportedModel = reportedModel,
                        supportsToolCalling = !forceXmlTools
                    )

                    send(
                        LlmStreamChunk(
                            done = true,
                            finalResponse = LlmResponse(
                                content = cleanContent,
                                thinking = combinedThink,
                                toolCalls = if (parsedCalls.isNotEmpty()) parsedCalls else fallbackCalls,
                                promptTokens = if (promptTokens > 0) promptTokens else TokenBudgetManager.estimateTokens(compacted),
                                completionTokens = compToks,
                                cachedTokens = cachedTokens,
                                tokensPerSec = tps,
                                latencyMs = elapsed,
                                providerName = "${runtimeInfo.providerId} (${runtimeInfo.effectiveModelId()}$modeTag)",
                                runtimeInfo = runtimeInfo
                            )
                        )
                    )
                }

                if (retryDowngradeEffort) {
                    streamOpenAi(request, normalizedBase, includeStreamOptions = includeStreamOptions, forceXmlTools = forceXmlTools, reasoningEffortOverride = "high", omitReasoningEffort = false).collect { send(it) }
                } else if (retryOmitEffort) {
                    streamOpenAi(request, normalizedBase, includeStreamOptions = includeStreamOptions, forceXmlTools = forceXmlTools, reasoningEffortOverride = null, omitReasoningEffort = true).collect { send(it) }
                } else if (retryWithoutStreamOptions) {
                    streamOpenAi(request, normalizedBase, includeStreamOptions = false, forceXmlTools = forceXmlTools, reasoningEffortOverride = reasoningEffortOverride, omitReasoningEffort = omitReasoningEffort).collect { send(it) }
                } else if (retryWithXmlTools) {
                    streamOpenAi(request, normalizedBase, includeStreamOptions = includeStreamOptions, forceXmlTools = true, reasoningEffortOverride = reasoningEffortOverride, omitReasoningEffort = omitReasoningEffort).collect { send(it) }
                }
            }
        } finally {
            cancelWatcher.cancel()
            call.cancel()
        }
    }

    private fun parseNonStreamingResponse(
        rawBody: String,
        endpoint: String,
        request: LlmRequest,
        compacted: List<ChatMessage>,
        start: Long
    ): LlmResponse {
        val trimmed = rawBody.trimStart()
        if (trimmed.startsWith("<")) {
            throw IllegalStateException(
                "Endpoint '$endpoint' returned HTML instead of JSON. Check your Base URL (for OpenRouter use https://openrouter.ai/api/v1) and API key."
            )
        }
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrElse { err ->
            throw IllegalStateException("Invalid JSON from '$endpoint': ${err.message} | Preview: ${trimmed.take(140)}")
        }
        root["error"]?.let { errElem ->
            val errObj = runCatching { errElem.jsonObject }.getOrNull()
            val code = errObj?.get("code")?.jsonPrimitive?.contentOrNull ?: "500"
            val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: errElem.toString().take(240)
            throw IllegalStateException("OpenAI-compatible endpoint HTTP $code: $msg")
        }
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw IllegalStateException("Missing choices in LLM response")
        val message = choice["message"]?.jsonObject
            ?: throw IllegalStateException("Missing message in LLM response")
        val rawContent = message["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val apiReasoning = message["reasoning_content"]?.jsonPrimitive?.contentOrNull
            ?: message["reasoning"]?.jsonPrimitive?.contentOrNull
            ?: ""

        val parsedCalls = mutableListOf<ToolCallRequest>()
        message["tool_calls"]?.jsonArray?.forEach { elem ->
            val obj = elem.jsonObject
            val fn = obj["function"]?.jsonObject ?: return@forEach
            val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val args = fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
            parsedCalls.add(
                ToolCallRequest(
                    id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "tc-${UUID.randomUUID().toString().take(8)}",
                    name = name,
                    argumentsJson = args,
                    idempotencyKey = ToolSchemaParser.computeIdempotencyKey(name, args)
                )
            )
        }

        val (withoutThink, embeddedThink) = StreamTagParser.stripThinkingTags(rawContent)
        val combinedThink = listOf(apiReasoning.trim(), embeddedThink).filter { it.isNotEmpty() }.joinToString("\n")
        val knownNames = request.tools.map { it.name }.toSet()
        val (cleanContent, fallbackCalls) = if (parsedCalls.isEmpty()) {
            ToolSchemaParser.extractToolCalls(withoutThink, knownNames)
        } else {
            withoutThink to emptyList()
        }

        val usage = root["usage"]?.jsonObject
        val reportedModel = root["model"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        val runtimeInfo = ModelRuntimeInfo.fromConfig(
            config = request.config,
            reportedModel = reportedModel
        )
        val cachedToks = usage?.get("prompt_tokens_details")?.jsonObject?.get("cached_tokens")?.jsonPrimitive?.intOrNull
            ?: usage?.get("prompt_cache_hit_tokens")?.jsonPrimitive?.intOrNull
            ?: 0
        return LlmResponse(
            content = cleanContent,
            thinking = combinedThink,
            toolCalls = if (parsedCalls.isNotEmpty()) parsedCalls else fallbackCalls,
            promptTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(compacted),
            completionTokens = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(rawContent),
            cachedTokens = cachedToks,
            latencyMs = System.currentTimeMillis() - start,
            providerName = "${runtimeInfo.providerId} (${runtimeInfo.effectiveModelId()})",
            runtimeInfo = runtimeInfo
        )
    }

    private fun applyCommonHeaders(builder: Request.Builder, baseUrl: String, apiKey: String) {
        if (apiKey.isNotBlank()) {
            validateAuthTransportSecurity(baseUrl, apiKey)
            builder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        if (baseUrl.contains("openrouter.ai", ignoreCase = true)) {
            builder.header("HTTP-Referer", "https://github.com/renmar2418/ai-assistant-local")
            builder.header("X-Title", "AI Assistant Local")
        }
    }

    /**
     * Fetches live model IDs from any OpenAI-compatible `GET /models` endpoint (and Anthropic `GET /v1/models`).
     * Sorts `:free` models and `openrouter/free` first so free tiers are immediately visible.
     */
    suspend fun fetchAvailableModels(baseUrl: String, apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val endpoint = "$normalized/models"
            val reqBuilder = Request.Builder().url(endpoint).get()
            if (AnthropicMessagesClient.isAnthropicTarget(normalized, apiKey)) {
                validateAuthTransportSecurity(normalized, apiKey)
                reqBuilder.header("x-api-key", apiKey.trim())
                reqBuilder.header("anthropic-version", AnthropicMessagesClient.ANTHROPIC_VERSION)
            } else {
                applyCommonHeaders(reqBuilder, normalized, apiKey)
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error(formatHttpError(endpoint, resp.code, raw))
                }
                if (raw.trimStart().startsWith("<")) {
                    error("Endpoint '$endpoint' returned HTML instead of JSON. Check Base URL (e.g. https://openrouter.ai/api/v1).")
                }
                val root = json.parseToJsonElement(raw).jsonObject
                val dataArr = root["data"]?.jsonArray ?: root["models"]?.jsonArray ?: JsonArray(emptyList())
                dataArr.mapNotNull { elem ->
                    elem.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/")
                }
                    .distinct()
                    .sortedWith(
                        compareBy<String>(
                            { if (it == "openrouter/free") 0 else if (it.endsWith(":free")) 1 else 2 },
                            { it.lowercase() }
                        )
                    )
            }
        }
    }

    /**
     * Verifies a cloud endpoint & API key with a quick ping, returning latency in ms and model reply snippet.
     */
    suspend fun testEndpoint(baseUrl: String, apiKey: String, modelName: String): Result<String> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val resp = generate(
                LlmRequest(
                    messages = listOf(ChatMessage("ping", ChatRole.USER, "Reply with OK")),
                    config = LlmConfig(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = normalized,
                        apiKey = apiKey.trim(),
                        modelName = modelName.trim(),
                        maxTokens = 16,
                        temperature = 0f,
                        contextLength = 4096
                    )
                )
            )
            val ms = System.currentTimeMillis() - start
            "Connected to ${modelName.trim()} in ${ms}ms (${resp.content.take(32).ifBlank { "OK" }})"
        }
    }

    private fun formatHttpError(endpoint: String, code: Int, rawBody: String, retryAfter: String? = null): String {
        val trimmed = rawBody.trimStart()
        val retryNote = retryAfter?.trim()?.takeIf { it.isNotBlank() }?.let { " [retry-after:${it}s]" }.orEmpty()
        if (trimmed.startsWith("<")) {
            return "OpenAI-compatible endpoint HTTP $code$retryNote (HTML page returned by '$endpoint'). Check Base URL (e.g. https://openrouter.ai/api/v1)."
        }
        return "OpenAI-compatible endpoint HTTP $code$retryNote: ${trimmed.take(300)}"
    }

    private class ToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        var lastEmittedName: String = ""
        val args = StringBuilder()
    }

    companion object {
        fun isAllowedPlaintextHttpHost(url: String): Boolean {
            val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme == "https") return true
            if (scheme != "http") return false
            val host = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]").orEmpty()
            if (host.isEmpty()) return false
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0" || host == "10.0.2.2") {
                return true
            }
            if (host.endsWith(".local") || host.endsWith(".lan")) return true
            val parts = host.split('.')
            if (parts.size == 4) {
                val octets = parts.map { it.toIntOrNull() }
                if (octets.all { it != null && it in 0..255 }) {
                    val a = octets[0]!!
                    val b = octets[1]!!
                    if (a == 10 || a == 127) return true
                    if (a == 192 && b == 168) return true
                    if (a == 172 && b in 16..31) return true
                }
            }
            return false
        }

        fun validateAuthTransportSecurity(baseUrl: String, apiKey: String) {
            if (apiKey.isBlank()) return
            val trimmed = baseUrl.trim()
            if (trimmed.isEmpty()) return
            if (!isAllowedPlaintextHttpHost(trimmed)) {
                val host = runCatching { java.net.URI(trimmed).host }.getOrNull() ?: trimmed
                throw IllegalArgumentException(
                    "Refusing to send API key over insecure plaintext HTTP to non-LAN host '$host'. Use https:// instead."
                )
            }
        }
        fun isToolUnsupportedBody(body: String): Boolean {
            val lower = body.lowercase()
            return lower.contains("tool use") ||
                lower.contains("tools is not supported") ||
                lower.contains("does not support tools") ||
                lower.contains("does not support function") ||
                lower.contains("function calling is not") ||
                lower.contains("no endpoints found that support tool") ||
                lower.contains("tool_choice")
        }

        /**
         * Auto-normalizes common cloud provider Base URLs so accidentally omitting `/api/v1`
         * or pasting `/chat/completions` or a model webpage URL never hits HTML pages.
         */
        fun normalizeBaseUrl(rawUrl: String): String {
            var url = rawUrl.trim().trimEnd('/')
            if (url.isEmpty()) return url
            if (url.endsWith("/chat/completions", ignoreCase = true)) {
                url = url.dropLast("/chat/completions".length).trimEnd('/')
            } else if (url.endsWith("/messages", ignoreCase = true)) {
                url = url.dropLast("/messages".length).trimEnd('/')
            } else if (url.endsWith("/models", ignoreCase = true)) {
                url = url.dropLast("/models".length).trimEnd('/')
            }
            val lower = url.lowercase()
            return when {
                lower.startsWith("https://openrouter.ai") || lower.startsWith("http://openrouter.ai") ->
                    "https://openrouter.ai/api/v1"
                lower == "https://api.groq.com" || lower == "https://api.groq.com/v1" ->
                    "https://api.groq.com/openai/v1"
                lower == "https://generativelanguage.googleapis.com" || lower == "https://generativelanguage.googleapis.com/v1beta" ->
                    "https://generativelanguage.googleapis.com/v1beta/openai"
                lower == "https://api.cerebras.ai" ->
                    "https://api.cerebras.ai/v1"
                lower == "https://api.anthropic.com" ->
                    "https://api.anthropic.com/v1"
                lower == "https://api.mistral.ai" ->
                    "https://api.mistral.ai/v1"
                lower == "https://api.sambanova.ai" ->
                    "https://api.sambanova.ai/v1"
                lower == "https://api.deepseek.com" ->
                    "https://api.deepseek.com/v1"
                lower == "https://api.x.ai" ->
                    "https://api.x.ai/v1"
                lower == "https://api.fireworks.ai" || lower == "https://api.fireworks.ai/inference" ->
                    "https://api.fireworks.ai/inference/v1"
                else -> url
            }
        }
    }
}
