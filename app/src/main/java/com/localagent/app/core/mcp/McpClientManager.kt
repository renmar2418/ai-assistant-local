package com.localagent.app.core.mcp

import com.localagent.app.core.model.McpServerConfig
import com.localagent.app.core.model.McpServerHealth
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.storage.McpServerConfigStore
import com.localagent.app.core.tools.AgentTool
import com.localagent.app.core.tools.FileAccessManager
import com.localagent.app.core.tools.ToolDefinition
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.ToolRegistry
import com.localagent.app.core.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class HttpMcpClient(
    private val config: McpServerConfig,
    private val httpClient: OkHttpClient = sharedHttpClient
) : McpTransport {
    override val serverId: String = config.id
    override val serverName: String = config.name
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun send(request: JsonRpcRequest): JsonRpcResponse = withContext(Dispatchers.IO) {
        val body = json.encodeToString(request).toRequestBody(mediaType)
        val reqBuilder = Request.Builder()
            .url(config.endpointUrl)
            .header("Accept", "application/json, text/event-stream")
            .post(body)
        applyAuthHeader(reqBuilder, config.authHeader)
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.byteStream()?.use { stream ->
                FileAccessManager.readStreamBounded(stream, MAX_MCP_RESPONSE_BYTES, config.endpointUrl)
            }.orEmpty()
            if (!resp.isSuccessful) {
                JsonRpcResponse(id = request.id, error = JsonRpcError(resp.code, "MCP HTTP ${resp.code}: ${raw.take(200)}"))
            } else {
                val payload = extractJsonRpcPayload(raw)
                runCatching { json.decodeFromString<JsonRpcResponse>(payload) }
                    .getOrElse { JsonRpcResponse(id = request.id, error = JsonRpcError(-32700, "Invalid JSON-RPC response: ${it.message}")) }
            }
        }
    }

    companion object {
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

        /**
         * Supports both standard HTTP JSON-RPC responses and Streamable HTTP SSE-framed `data: {...}` responses.
         */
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
 * Discovers tools from the built-in Local MCP Server and any enabled external HTTP MCP servers,
 * records per-server health diagnostics (instead of silently swallowing discovery failures),
 * and registers discovered tools dynamically into the shared [ToolRegistry] with prefix `mcp_<server>_<tool>`.
 */
class McpClientManager(
    val localServer: LocalMcpServer,
    private val serverConfigStore: McpServerConfigStore,
    private val toolRegistry: ToolRegistry,
    private val httpClient: OkHttpClient = HttpMcpClient.sharedHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshMutex = Mutex()
    private val _discoveredTools = CopyOnWriteArrayList<String>()
    private val _serverHealth = ConcurrentHashMap<String, McpServerHealth>()

    fun discoveredToolNames(): List<String> = _discoveredTools.toList()

    fun serverHealth(): Map<String, McpServerHealth> = _serverHealth.toMap()

    suspend fun refreshAndRegisterAll(): List<String> = refreshMutex.withLock {
        toolRegistry.unregisterByPrefix("mcp_")
        val newlyDiscovered = mutableListOf<String>()
        val newHealth = LinkedHashMap<String, McpServerHealth>()

        val transports = mutableListOf<McpTransport>(localServer)
        serverConfigStore.listServers().filter { it.enabled }.forEach { cfg ->
            transports.add(HttpMcpClient(cfg, httpClient))
        }

        for (transport in transports) {
            val start = System.currentTimeMillis()
            val outcome = runCatching {
                val initResp = transport.send(JsonRpcRequest(id = UUID.randomUUID().toString(), method = "initialize"))
                if (initResp.error != null) {
                    error("initialize failed: ${initResp.error.message}")
                }
                val listResp = transport.send(JsonRpcRequest(id = UUID.randomUUID().toString(), method = "tools/list"))
                if (listResp.error != null) {
                    error("tools/list failed: ${listResp.error.message}")
                }
                val toolsArr = listResp.result?.jsonObject?.get("tools")?.jsonArray ?: JsonArray(emptyList())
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
                    toolRegistry.register(
                        object : AgentTool {
                            override val definition = ToolDefinition(
                                name = regName,
                                description = "[MCP:${transport.serverName}] ${desc.description}",
                                category = ToolCategory.MCP,
                                riskLevel = risk,
                                parametersSchemaJson = desc.inputSchema.toString()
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
                                val text = resObj?.get("content")?.jsonArray
                                    ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                                    ?.joinToString("\n")
                                    .orEmpty()
                                return ToolResult(
                                    success = !isError,
                                    output = text,
                                    errorMessage = if (isError) text else null,
                                    untrustedContent = transport.serverId != "local",
                                    containsPrivateData = transport.serverId == "local"
                                )
                            }
                        }
                    )
                    newlyDiscovered.add(regName)
                    count++
                }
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

        _discoveredTools.clear()
        _discoveredTools.addAll(newlyDiscovered)
        _serverHealth.clear()
        _serverHealth.putAll(newHealth)
        newlyDiscovered.toList()
    }

    private fun sanitize(value: String): String = value.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')

    companion object {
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

        /**
         * Conservative MCP tool risk classification:
         * - Never classifies remote MCP tools as `READ_ONLY` (always at least `NETWORK_READ`).
         * - Never classifies tools containing mutating verbs (e.g. `delete_list`) as read-only via substring match.
         * - Honors MCP `annotations.destructiveHint` and `annotations.readOnlyHint`, otherwise requires a clean
         *   read-only verb prefix with zero mutating verbs before downgrading from `NETWORK_WRITE` / `WRITE_LOCAL`.
         */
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
