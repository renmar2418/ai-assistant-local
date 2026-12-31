package com.pocket.app.core.mcp

import com.pocket.app.core.model.McpServerConfig
import com.pocket.app.core.model.McpServerHealth
import com.pocket.app.core.model.ToolCategory
import com.pocket.app.core.model.ToolRiskLevel
import com.pocket.app.core.storage.McpServerConfigStore
import com.pocket.app.core.storage.PocketPaths
import com.pocket.app.core.tools.AgentTool
import com.pocket.app.core.tools.FileAccessManager
import com.pocket.app.core.tools.ToolDefinition
import com.pocket.app.core.tools.ToolExecutionContext
import com.pocket.app.core.tools.ToolRegistry
import com.pocket.app.core.tools.ToolResult
import com.pocket.app.core.tools.parseArgs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

data class McpServerPreset(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val authHint: String,
    val description: String
)

data class McpDiscoveredResource(
    val serverId: String,
    val serverName: String,
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String = ""
)

data class McpDiscoveredPrompt(
    val serverId: String,
    val serverName: String,
    val name: String,
    val description: String = "",
    val argumentNames: List<String> = emptyList()
) {
    val slashCommand: String get() = "mcp:${serverId.lowercase()}:${name.lowercase()}"
}

data class McpDiscoveredToolInfo(
    val registeredName: String,
    val serverId: String,
    val serverName: String,
    val remoteName: String,
    val description: String,
    val riskLevel: ToolRiskLevel,
    val inputSchemaJson: String,
    val isLazy: Boolean = false,
    val schemaVirtualPath: String = ""
)

@Serializable
data class PortableMcpServerEntry(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val enabled: Boolean = true,
    val hasAuthHeader: Boolean = false
)

@Serializable
data class CachedMcpServerIndex(
    val serverId: String,
    val serverName: String,
    val eagerTools: List<String> = emptyList(),
    val lazyTools: List<String> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

class HttpMcpClient(
    private val config: McpServerConfig,
    private val httpClient: OkHttpClient = sharedHttpClient
) : McpTransport {
    override val serverId: String = config.id
    override val serverName: String = config.name
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    @Volatile
    var sessionId: String? = null
        private set

    override suspend fun send(request: JsonRpcRequest): JsonRpcResponse = withContext(Dispatchers.IO) {
        val body = json.encodeToString(request).toRequestBody(mediaType)
        val reqBuilder = Request.Builder()
            .url(config.endpointUrl)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", MCP_PROTOCOL_VERSION)
            .header("User-Agent", DEFAULT_MCP_USER_AGENT)
            .post(body)
        sessionId?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("Mcp-Session-Id", it) }
        applyAuthHeader(reqBuilder, config.authHeader)
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let { sessionId = it }
            val raw = resp.body?.byteStream()?.use { stream ->
                FileAccessManager.readStreamBounded(stream, MAX_MCP_RESPONSE_BYTES, config.endpointUrl)
            }.orEmpty()
            if (!resp.isSuccessful) {
                JsonRpcResponse(id = request.id, error = JsonRpcError(resp.code, "MCP HTTP ${resp.code}: ${raw.take(200)}"))
            } else if (raw.isBlank()) {
                JsonRpcResponse(id = request.id, result = buildJsonObject {})
            } else {
                val payload = extractJsonRpcPayload(raw)
                runCatching { json.decodeFromString<JsonRpcResponse>(payload) }
                    .getOrElse { JsonRpcResponse(id = request.id, error = JsonRpcError(-32700, "Invalid JSON-RPC response: ${it.message}")) }
            }
        }
    }

    suspend fun sendNotification(method: String, params: JsonElement? = null) = withContext(Dispatchers.IO) {
        runCatching {
            val notifObj = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", method)
                if (params != null) put("params", params)
            }
            val reqBuilder = Request.Builder()
                .url(config.endpointUrl)
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", MCP_PROTOCOL_VERSION)
                .header("User-Agent", DEFAULT_MCP_USER_AGENT)
                .post(notifObj.toString().toRequestBody(mediaType))
            sessionId?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("Mcp-Session-Id", it) }
            applyAuthHeader(reqBuilder, config.authHeader)
            httpClient.newCall(reqBuilder.build()).execute().close()
        }
    }

    companion object {
        const val MCP_PROTOCOL_VERSION = "2025-03-26"
        const val DEFAULT_MCP_USER_AGENT = "antigravity-client/1.4.14 (ai-assistant-local)"
        private const val MAX_MCP_RESPONSE_BYTES = 2L * 1024L * 1024L

        val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        fun applyAuthHeader(builder: Request.Builder, rawAuth: String) {
            val trimmed = rawAuth.trim()
            if (trimmed.isEmpty()) return
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx > 0 && !trimmed.startsWith("Bearer ", ignoreCase = true) && !trimmed.startsWith("Basic ", ignoreCase = true)) {
                val headerName = trimmed.substring(0, colonIdx).trim()
                val headerVal = trimmed.substring(colonIdx + 1).trim()
                if (headerName.isNotEmpty() && headerVal.isNotEmpty()) {
                    builder.header(headerName, headerVal)
                    return
                }
            }
            val value = if (trimmed.startsWith("Bearer ", ignoreCase = true) || trimmed.startsWith("Basic ", ignoreCase = true)) {
                trimmed
            } else {
                "Bearer $trimmed"
            }
            builder.header("Authorization", value)
        }

        fun extractJsonRpcPayload(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.startsWith("{")) return trimmed
            val dataLines = trimmed.lines()
                .map { it.trim() }
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .filter { it.startsWith("{") }
            return dataLines.lastOrNull() ?: trimmed
        }
    }
}

/**
 * Wave 3 Full MCP Streamable HTTP Compliance & Interactive Explorer:
 * - Sends spec-compliant `initialize` (`protocolVersion`, `capabilities`, `clientInfo`) + `notifications/initialized`
 * - Persists & forwards `Mcp-Session-Id` across requests
 * - Discovers both `tools/list` AND `resources/list` (exposing `mcp_list_resources` & `mcp_read_resource`)
 * - Formats text, image, and resource MCP tool results without silently dropping non-text blocks
 * - Exposes presets + interactive manual tool/resource test methods for Lab -> MCP Explorer
 */
class McpClientManager(
    val localServer: LocalMcpServer,
    private val serverConfigStore: McpServerConfigStore,
    private val toolRegistry: ToolRegistry,
    private val httpClient: OkHttpClient = HttpMcpClient.sharedHttpClient,
    private val pocketPaths: PocketPaths? = null,
    private val lazyToolThreshold: Int = DEFAULT_LAZY_TOOL_THRESHOLD
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val prettyJson = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val refreshMutex = Mutex()
    private val _discoveredTools = CopyOnWriteArrayList<String>()
    private val _discoveredToolInfos = CopyOnWriteArrayList<McpDiscoveredToolInfo>()
    private val _discoveredResources = CopyOnWriteArrayList<McpDiscoveredResource>()
    private val _discoveredPrompts = CopyOnWriteArrayList<McpDiscoveredPrompt>()
    private val _serverHealth = ConcurrentHashMap<String, McpServerHealth>()
    private val _activeTransports = ConcurrentHashMap<String, McpTransport>()
    private val _lazyToolExecutors = ConcurrentHashMap<String, AgentTool>()

    fun discoveredToolNames(): List<String> = _discoveredTools.toList()
    fun discoveredToolInfos(): List<McpDiscoveredToolInfo> = _discoveredToolInfos.toList()
    fun discoveredResources(): List<McpDiscoveredResource> = _discoveredResources.toList()
    fun discoveredPrompts(): List<McpDiscoveredPrompt> = _discoveredPrompts.toList()
    fun serverHealth(): Map<String, McpServerHealth> = _serverHealth.toMap()

    /**
     * Syncs non-secret MCP server definitions into `.pocket/config/mcp_config.json`
     * (secrets remain strictly in Android Keystore / encrypted SQLite).
     */
    fun syncPortableMcpConfigJson() {
        val paths = pocketPaths ?: return
        runCatching {
            val entries = serverConfigStore.listServers().map { srv ->
                PortableMcpServerEntry(
                    id = srv.id,
                    name = srv.name,
                    endpointUrl = srv.endpointUrl,
                    enabled = srv.enabled,
                    hasAuthHeader = srv.authHeader.isNotBlank()
                )
            }
            paths.mcpConfigJsonFile.parentFile?.mkdirs()
            paths.mcpConfigJsonFile.writeText(prettyJson.encodeToString(entries) + "\n", Charsets.UTF_8)
        }
    }

    /**
     * Builds the compact Antigravity-style MCP catalog (`Eager:` vs `Lazy:`) referencing
     * `.pocket/pocket/mcp/<server>/<tool>.json` schema files so large MCP servers do not bloat prompts.
     */
    fun buildLazyMcpCatalogPrompt(): String {
        val infos = _discoveredToolInfos.toList()
        if (infos.none { it.isLazy }) return ""
        val byServer = infos.groupBy { it.serverId }
        return buildString {
            appendLine("MCP Servers (lazy schemas cached in `.pocket/pocket/mcp/<server>/<tool>.json` — read schema with `file_read`, invoke via `call_mcp_tool`):")
            byServer.forEach { (sid, tools) ->
                val eager = tools.filterNot { it.isLazy }
                val lazy = tools.filter { it.isLazy }
                if (lazy.isEmpty()) return@forEach
                appendLine("# $sid")
                if (eager.isNotEmpty()) {
                    appendLine("Eager:")
                    eager.forEach { appendLine(it.remoteName) }
                }
                appendLine("Lazy:")
                lazy.forEach { appendLine(it.remoteName) }
            }
        }.trimEnd()
    }

    suspend fun resolvePrompt(serverId: String, promptName: String, focusArg: String = ""): Result<String> = runCatching {
        val transport = _activeTransports[serverId]
            ?: _activeTransports.entries.firstOrNull { it.key.equals(serverId, ignoreCase = true) }?.value
            ?: throw IllegalStateException("MCP server '$serverId' is not connected.")
        val resp = transport.send(
            JsonRpcRequest(
                id = UUID.randomUUID().toString(),
                method = "prompts/get",
                params = buildJsonObject {
                    put("name", promptName)
                    if (focusArg.isNotBlank()) {
                        putJsonObject("arguments") {
                            put("focus", focusArg)
                            put("input", focusArg)
                        }
                    }
                }
            )
        )
        if (resp.error != null) throw IllegalStateException(resp.error.message)
        val msgs = resp.result?.jsonObject?.get("messages")?.jsonArray.orEmpty()
        val parts = msgs.mapNotNull { m ->
            val content = m.jsonObject["content"]
            when (content) {
                is JsonObject -> content["text"]?.jsonPrimitive?.contentOrNull
                is JsonPrimitive -> content.contentOrNull
                else -> null
            }
        }
        parts.joinToString("\n\n").ifBlank { "Executed MCP prompt $serverId:$promptName" }
    }

    suspend fun testInvokeTool(registeredToolName: String, argumentsJson: String): Result<String> = runCatching {
        val tool = toolRegistry.get(registeredToolName)
            ?: _lazyToolExecutors[registeredToolName]
            ?: throw IllegalArgumentException("MCP tool '$registeredToolName' not registered.")
        val res = tool.execute(argumentsJson.ifBlank { "{}" }, ToolExecutionContext("mcp-explorer", com.pocket.app.core.model.PermissionPolicy()))
        if (res.success) res.output else throw IllegalStateException(res.errorMessage ?: "Tool returned error")
    }

    suspend fun readResource(serverId: String, uri: String): Result<String> = runCatching {
        val transport = _activeTransports[serverId]
            ?: throw IllegalStateException("MCP server '$serverId' is not connected. Tap Sync first.")
        val resp = transport.send(
            JsonRpcRequest(
                id = UUID.randomUUID().toString(),
                method = "resources/read",
                params = buildJsonObject { put("uri", uri) }
            )
        )
        if (resp.error != null) throw IllegalStateException(resp.error.message)
        formatResourceReadResult(resp.result)
    }

    suspend fun refreshAndRegisterAll(): List<String> = refreshMutex.withLock {
        toolRegistry.unregisterByPrefix("mcp_")
        toolRegistry.unregisterByPrefix("call_mcp_tool")
        syncPortableMcpConfigJson()
        val newlyDiscovered = mutableListOf<String>()
        val newInfos = mutableListOf<McpDiscoveredToolInfo>()
        val newResources = mutableListOf<McpDiscoveredResource>()
        val newPrompts = mutableListOf<McpDiscoveredPrompt>()
        val newHealth = LinkedHashMap<String, McpServerHealth>()
        val nextTransports = LinkedHashMap<String, McpTransport>()
        val nextLazyExecutors = LinkedHashMap<String, AgentTool>()

        val transports = mutableListOf<McpTransport>(localServer)
        serverConfigStore.listServers().filter { it.enabled }.forEach { cfg ->
            transports.add(HttpMcpClient(cfg, httpClient))
        }

        val initParams = buildInitializeParams()

        for (transport in transports) {
            val start = System.currentTimeMillis()
            val outcome = runCatching {
                val initResp = transport.send(
                    JsonRpcRequest(
                        id = UUID.randomUUID().toString(),
                        method = "initialize",
                        params = initParams
                    )
                )
                if (initResp.error != null) {
                    error("initialize failed: ${initResp.error.message}")
                }
                if (transport is HttpMcpClient) {
                    transport.sendNotification("notifications/initialized")
                }

                val listResp = transport.send(JsonRpcRequest(id = UUID.randomUUID().toString(), method = "tools/list"))
                if (listResp.error != null) {
                    error("tools/list failed: ${listResp.error.message}")
                }
                val toolsArr = listResp.result?.jsonObject?.get("tools")?.jsonArray ?: JsonArray(emptyList())
                val isServerLazy = transport.serverId != "local" && toolsArr.size > lazyToolThreshold
                val serverInfos = mutableListOf<McpDiscoveredToolInfo>()
                var count = 0
                for (elem in toolsArr) {
                    val desc = json.decodeFromJsonElement<McpToolDescriptor>(elem)
                    val annotations = runCatching { elem.jsonObject["annotations"]?.jsonObject }.getOrNull()
                    val readOnlyHint = annotations?.get("readOnlyHint")?.jsonPrimitive?.booleanOrNull
                    val destructiveHint = annotations?.get("destructiveHint")?.jsonPrimitive?.booleanOrNull
                    val regName = "mcp_${sanitize(transport.serverId)}_${sanitize(desc.name)}"
                    val risk = classifyToolRisk(
                        serverId = transport.serverId,
                        toolName = desc.name,
                        readOnlyHint = readOnlyHint,
                        destructiveHint = destructiveHint
                    )
                    val isVerifiedReadOnly = (readOnlyHint == true && destructiveHint != true)
                    val agentTool = object : AgentTool {
                        override val definition = ToolDefinition(
                            name = regName,
                            description = "[MCP:${transport.serverName}] ${desc.description}",
                            category = ToolCategory.MCP,
                            riskLevel = risk,
                            parametersSchemaJson = desc.inputSchema.toString(),
                            readOnlyVerified = isVerifiedReadOnly
                        )
                        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                            val argsObj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrDefault(buildJsonObject {})
                            val callResp = transport.send(
                                JsonRpcRequest(
                                    id = UUID.randomUUID().toString(),
                                    method = "tools/call",
                                    params = buildJsonObject {
                                        put("name", desc.name)
                                        put("arguments", argsObj)
                                    }
                                )
                            )
                            if (callResp.error != null) {
                                return ToolResult(false, "", callResp.error.message)
                            }
                            val resObj = callResp.result?.jsonObject
                            val isError = resObj?.get("isError")?.jsonPrimitive?.booleanOrNull == true
                            val formatted = formatToolCallContent(resObj?.get("content")?.jsonArray)
                            return ToolResult(
                                success = !isError,
                                output = formatted,
                                errorMessage = if (isError) formatted else null,
                                untrustedContent = transport.serverId != "local",
                                containsPrivateData = transport.serverId == "local"
                            )
                        }
                    }

                    val schemaPath = writeToolSchemaToDisk(
                        serverId = transport.serverId,
                        serverName = transport.serverName,
                        desc = desc,
                        riskLevel = risk,
                        readOnlyVerified = isVerifiedReadOnly,
                        isLazy = isServerLazy
                    )

                    if (isServerLazy) {
                        nextLazyExecutors[regName] = agentTool
                    } else {
                        toolRegistry.register(agentTool)
                    }

                    val info = McpDiscoveredToolInfo(
                        registeredName = regName,
                        serverId = transport.serverId,
                        serverName = transport.serverName,
                        remoteName = desc.name,
                        description = desc.description,
                        riskLevel = risk,
                        inputSchemaJson = desc.inputSchema.toString(),
                        isLazy = isServerLazy,
                        schemaVirtualPath = schemaPath
                    )
                    newlyDiscovered.add(regName)
                    newInfos.add(info)
                    serverInfos.add(info)
                    count++
                }
                writeServerInstructionsAndIndex(transport.serverId, transport.serverName, serverInfos)

                // MCP spec-compliant resources/list discovery (only when server advertises resources capability or is local)
                val advertisesResources = transport is LocalMcpServer ||
                    initResp.result?.jsonObject?.get("capabilities")?.jsonObject?.containsKey("resources") == true
                if (advertisesResources) {
                    runCatching {
                        val resList = transport.send(JsonRpcRequest(id = UUID.randomUUID().toString(), method = "resources/list"))
                        if (resList.error == null) {
                            val resArr = resList.result?.jsonObject?.get("resources")?.jsonArray.orEmpty()
                            for (r in resArr) {
                                val obj = r.jsonObject
                                val uri = obj["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (uri.isNotBlank()) {
                                    newResources.add(
                                        McpDiscoveredResource(
                                            serverId = transport.serverId,
                                            serverName = transport.serverName,
                                            uri = uri,
                                            name = obj["name"]?.jsonPrimitive?.contentOrNull ?: uri,
                                            description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                            mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                // MCP spec-compliant prompts/list discovery (exposes /mcp:<server>:<prompt> slash commands)
                val advertisesPrompts = transport is LocalMcpServer ||
                    initResp.result?.jsonObject?.get("capabilities")?.jsonObject?.containsKey("prompts") == true
                if (advertisesPrompts) {
                    runCatching {
                        val pList = transport.send(JsonRpcRequest(id = UUID.randomUUID().toString(), method = "prompts/list"))
                        if (pList.error == null) {
                            val pArr = pList.result?.jsonObject?.get("prompts")?.jsonArray.orEmpty()
                            for (p in pArr) {
                                val obj = p.jsonObject
                                val pName = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (pName.isNotBlank()) {
                                    val argNames = obj["arguments"]?.jsonArray?.mapNotNull {
                                        it.jsonObject["name"]?.jsonPrimitive?.contentOrNull
                                    }.orEmpty()
                                    newPrompts.add(
                                        McpDiscoveredPrompt(
                                            serverId = transport.serverId,
                                            serverName = transport.serverName,
                                            name = pName,
                                            description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                            argumentNames = argNames
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                nextTransports[transport.serverId] = transport
                count
            }

            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            outcome.fold(
                onSuccess = { count ->
                    newHealth[transport.serverId] = McpServerHealth(
                        serverId = transport.serverId,
                        serverName = transport.serverName,
                        ok = true,
                        toolCount = count,
                        latencyMs = elapsed
                    )
                },
                onFailure = { err ->
                    newHealth[transport.serverId] = McpServerHealth(
                        serverId = transport.serverId,
                        serverName = transport.serverName,
                        ok = false,
                        toolCount = 0,
                        lastError = err.message?.take(180) ?: err::class.java.simpleName,
                        latencyMs = elapsed
                    )
                }
            )
        }

        // Register built-in MCP resource navigation tools and `call_mcp_tool` when MCP servers are connected
        if (nextTransports.isNotEmpty()) {
            registerResourceTools()
        }
        if (nextLazyExecutors.isNotEmpty()) {
            registerLazyInvokerTool()
        }

        _activeTransports.clear()
        _activeTransports.putAll(nextTransports)
        _lazyToolExecutors.clear()
        _lazyToolExecutors.putAll(nextLazyExecutors)
        _discoveredTools.clear()
        _discoveredTools.addAll(newlyDiscovered)
        _discoveredToolInfos.clear()
        _discoveredToolInfos.addAll(newInfos)
        _discoveredResources.clear()
        _discoveredResources.addAll(newResources)
        _discoveredPrompts.clear()
        _discoveredPrompts.addAll(newPrompts)
        _serverHealth.clear()
        _serverHealth.putAll(newHealth)
        newlyDiscovered.toList()
    }

    private fun writeToolSchemaToDisk(
        serverId: String,
        serverName: String,
        desc: McpToolDescriptor,
        riskLevel: ToolRiskLevel,
        readOnlyVerified: Boolean,
        isLazy: Boolean
    ): String {
        val paths = pocketPaths ?: return ""
        return runCatching {
            val dir = paths.mcpServerSchemaDir(serverId)
            val fileName = "${PocketPaths.safeSlug(desc.name, fallback = "tool")}.json"
            val target = File(dir, fileName)
            val schemaObj = buildJsonObject {
                put("serverId", serverId)
                put("serverName", serverName)
                put("name", desc.name)
                put("description", desc.description)
                put("riskLevel", riskLevel.name)
                put("readOnlyVerified", readOnlyVerified)
                put("mode", if (isLazy) "lazy" else "eager")
                put("inputSchema", desc.inputSchema)
            }
            target.writeText(prettyJson.encodeToString(schemaObj) + "\n", Charsets.UTF_8)
            paths.toVirtualPath(target) ?: target.absolutePath
        }.getOrDefault("")
    }

    private fun writeServerInstructionsAndIndex(
        serverId: String,
        serverName: String,
        infos: List<McpDiscoveredToolInfo>
    ) {
        val paths = pocketPaths ?: return
        runCatching {
            val dir = paths.mcpServerSchemaDir(serverId)
            val eager = infos.filterNot { it.isLazy }
            val lazy = infos.filter { it.isLazy }
            val md = buildString {
                appendLine("# MCP Server: $serverName (`$serverId`)")
                appendLine()
                appendLine("- Total tools: ${infos.size} (${eager.size} eager, ${lazy.size} lazy)")
                appendLine("- Schema directory: `.pocket/pocket/mcp/${dir.name}/`")
                if (lazy.isNotEmpty()) {
                    appendLine("- Read `<toolName>.json` with `file_read` before invoking lazy tools via `call_mcp_tool`.")
                }
                appendLine()
                infos.forEach { info ->
                    val tag = if (info.isLazy) "lazy" else "eager"
                    appendLine("- `${info.remoteName}` [$tag, ${info.riskLevel.name}]: ${info.description}")
                }
            }
            File(dir, "instructions.md").writeText(md, Charsets.UTF_8)
            File(dir, "_index.json").writeText(
                prettyJson.encodeToString(
                    CachedMcpServerIndex(
                        serverId = serverId,
                        serverName = serverName,
                        eagerTools = eager.map { it.remoteName },
                        lazyTools = lazy.map { it.remoteName }
                    )
                ) + "\n",
                Charsets.UTF_8
            )
        }
    }

    private fun registerLazyInvokerTool() {
        toolRegistry.register(
            object : AgentTool {
                override val definition = ToolDefinition(
                    name = "call_mcp_tool",
                    description = "Call a lazy-loaded MCP tool by serverName and toolName. Read `.pocket/pocket/mcp/<server>/<tool>.json` first to verify required arguments.",
                    category = ToolCategory.MCP,
                    riskLevel = ToolRiskLevel.NETWORK_WRITE,
                    parametersSchemaJson = """{"type":"object","properties":{"serverName":{"type":"string","description":"MCP server ID or name"},"toolName":{"type":"string","description":"Remote MCP tool name"},"arguments":{"type":"object","description":"JSON arguments matching the tool's schema file"}},"required":["serverName","toolName"]}"""
                )
                override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                    val root = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                        ?: return ToolResult(false, "", "Invalid JSON arguments for call_mcp_tool")
                    val srvQuery = (root["serverName"] ?: root["ServerName"] ?: root["serverId"])
                        ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val toolQuery = (root["toolName"] ?: root["ToolName"])
                        ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (srvQuery.isBlank() || toolQuery.isBlank()) {
                        return ToolResult(false, "", "Both 'serverName' and 'toolName' are required.")
                    }
                    val matchedInfo = _discoveredToolInfos.firstOrNull { info ->
                        (info.serverId.equals(srvQuery, ignoreCase = true) ||
                            info.serverName.equals(srvQuery, ignoreCase = true) ||
                            PocketPaths.safeSlug(info.serverId).equals(PocketPaths.safeSlug(srvQuery), ignoreCase = true)) &&
                            (info.remoteName.equals(toolQuery, ignoreCase = true) ||
                                info.registeredName.equals(toolQuery, ignoreCase = true))
                    } ?: return ToolResult(
                        false,
                        "",
                        "MCP tool '$srvQuery/$toolQuery' not found. Inspect `.pocket/pocket/mcp/` or run MCP refresh."
                    )
                    val innerArgs = (root["arguments"] ?: root["Arguments"])?.toString() ?: "{}"
                    val executor = _lazyToolExecutors[matchedInfo.registeredName]
                        ?: toolRegistry.get(matchedInfo.registeredName)
                        ?: return ToolResult(false, "", "Executor for '${matchedInfo.registeredName}' unavailable.")
                    return executor.execute(innerArgs, context)
                }
            }
        )
    }

    private fun registerResourceTools() {
        toolRegistry.register(
            object : AgentTool {
                override val definition = ToolDefinition(
                    name = "mcp_list_resources",
                    description = "List all readable resources exposed by connected Local and external MCP servers.",
                    category = ToolCategory.MCP,
                    riskLevel = ToolRiskLevel.NETWORK_READ,
                    parametersSchemaJson = """{"type":"object","properties":{"serverId":{"type":"string","description":"Optional serverId filter"}}}"""
                )
                override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                    val filter = parseArgs(argumentsJson)["serverId"]?.takeIf { it.isNotBlank() }
                    val res = _discoveredResources.filter { filter == null || it.serverId == filter }
                    if (res.isEmpty()) return ToolResult(true, "No MCP resources exposed by connected servers.")
                    val out = res.joinToString("\n") { "- [${it.serverId}] `${it.uri}` (${it.name}): ${it.description}" }
                    return ToolResult(true, out, untrustedContent = res.any { it.serverId != "local" }, containsPrivateData = res.any { it.serverId == "local" })
                }
            }
        )
        toolRegistry.register(
            object : AgentTool {
                override val definition = ToolDefinition(
                    name = "mcp_read_resource",
                    description = "Read a specific MCP resource URI from a connected MCP server.",
                    category = ToolCategory.MCP,
                    riskLevel = ToolRiskLevel.NETWORK_READ,
                    parametersSchemaJson = """{"type":"object","properties":{"serverId":{"type":"string"},"uri":{"type":"string"}},"required":["uri"]}"""
                )
                override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                    val args = parseArgs(argumentsJson)
                    val uri = args["uri"].orEmpty().trim()
                    if (uri.isBlank()) return ToolResult(false, "", "Missing 'uri'")
                    val sid = args["serverId"]?.takeIf { it.isNotBlank() }
                        ?: _discoveredResources.firstOrNull { it.uri == uri }?.serverId
                        ?: "local"
                    return readResource(sid, uri).fold(
                        onSuccess = { ToolResult(true, it, untrustedContent = sid != "local", containsPrivateData = sid == "local") },
                        onFailure = { ToolResult(false, "", it.message) }
                    )
                }
            }
        )
    }

    private fun sanitize(value: String): String = value.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')

    companion object {
        const val DEFAULT_LAZY_TOOL_THRESHOLD = 6

        val serverPresets: List<McpServerPreset> = listOf(
            McpServerPreset(
                id = "context7",
                name = "Context7 Docs",
                endpointUrl = "https://mcp.context7.com/mcp",
                authHint = "Optional API key",
                description = "Up-to-date library & framework documentation"
            ),
            McpServerPreset(
                id = "github-mcp",
                name = "GitHub Remote MCP",
                endpointUrl = "https://api.githubcopilot.com/mcp/",
                authHint = "Bearer <GitHub PAT>",
                description = "Official GitHub Copilot Streamable HTTP MCP"
            ),
            McpServerPreset(
                id = "fetch-lan",
                name = "Local LAN MCP",
                endpointUrl = "http://127.0.0.1:8080/mcp",
                authHint = "Optional Bearer token",
                description = "Custom local/LAN Streamable HTTP MCP server"
            )
        )

        fun buildInitializeParams(): JsonObject = buildJsonObject {
            put("protocolVersion", HttpMcpClient.MCP_PROTOCOL_VERSION)
            putJsonObject("capabilities") {
                putJsonObject("roots") { put("listChanged", false) }
            }
            putJsonObject("clientInfo") {
                put("name", "ai-assistant-local-android")
                put("version", "1.4.13")
            }
        }

        fun formatToolCallContent(contentArr: JsonArray?): String {
            if (contentArr == null || contentArr.isEmpty()) return ""
            return contentArr.mapNotNull { elem ->
                val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
                when (obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
                    "text", null -> obj["text"]?.jsonPrimitive?.contentOrNull
                    "image" -> {
                        val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/*"
                        val dataLen = obj["data"]?.jsonPrimitive?.contentOrNull?.length ?: 0
                        "[MCP Image: $mime, ~${(dataLen * 3) / 4 / 1024} KB base64]"
                    }
                    "resource" -> {
                        val res = obj["resource"]?.jsonObject
                        val uri = res?.get("uri")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val text = res?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (text.isNotBlank()) "[Resource $uri]\n$text" else "[Resource $uri]"
                    }
                    else -> obj.toString().take(400)
                }
            }.joinToString("\n")
        }

        fun formatResourceReadResult(result: JsonElement?): String {
            val contents = result?.jsonObject?.get("contents")?.jsonArray ?: return result?.toString().orEmpty()
            return contents.mapNotNull { elem ->
                val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
                val uri = obj["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val text = obj["text"]?.jsonPrimitive?.contentOrNull
                val blob = obj["blob"]?.jsonPrimitive?.contentOrNull
                when {
                    !text.isNullOrBlank() -> if (uri.isNotBlank()) "[$uri]\n$text" else text
                    !blob.isNullOrBlank() -> "[$uri] <binary ${blob.length} base64 chars>"
                    else -> null
                }
            }.joinToString("\n\n")
        }

        private val READ_PREFIX_VERBS = setOf(
            "get", "list", "read", "search", "find", "query", "fetch", "lookup", "describe", "inspect", "show", "view", "check", "count"
        )
        private val MUTATING_VERBS = setOf(
            "delete", "remove", "destroy", "drop", "purge", "wipe", "clear", "reset",
            "create", "add", "insert", "write", "edit", "modify", "update", "patch", "put", "set",
            "post", "send", "publish", "push", "run", "exec", "execute", "eval", "invoke", "trigger",
            "complete", "close", "archive", "move", "rename", "copy", "upload", "install", "uninstall",
            "kill", "stop", "start", "restart", "approve", "grant", "revoke"
        )

        fun classifyToolRisk(
            serverId: String,
            toolName: String,
            readOnlyHint: Boolean? = null,
            destructiveHint: Boolean? = null
        ): ToolRiskLevel {
            val isLocal = serverId == "local"
            if (destructiveHint == true) return ToolRiskLevel.DESTRUCTIVE

            val tokens = toolName.lowercase()
                .split(Regex("[^a-z0-9]+"))
                .filter { it.isNotEmpty() }
            val hasMutatingVerb = tokens.any { it in MUTATING_VERBS }
            val startsWithReadVerb = tokens.firstOrNull() in READ_PREFIX_VERBS

            return if (isLocal) {
                val isLocalDomainRead = tokens.size == 2 && tokens[1] in READ_PREFIX_VERBS
                if (readOnlyHint == true) {
                    ToolRiskLevel.READ_ONLY
                } else if ((startsWithReadVerb || isLocalDomainRead) && !hasMutatingVerb) {
                    ToolRiskLevel.READ_ONLY
                } else {
                    ToolRiskLevel.WRITE_LOCAL
                }
            } else {
                if (readOnlyHint == true) {
                    ToolRiskLevel.NETWORK_READ
                } else if (startsWithReadVerb && !hasMutatingVerb) {
                    ToolRiskLevel.NETWORK_READ
                } else {
                    ToolRiskLevel.NETWORK_WRITE
                }
            }
        }
    }
}
