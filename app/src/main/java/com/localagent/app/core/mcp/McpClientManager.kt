package com.localagent.app.core.mcp

import com.localagent.app.core.model.McpServerConfig
import com.localagent.app.core.model.McpServerHealth
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.storage.McpServerConfigStore
import com.localagent.app.core.tools.AgentTool
import com.localagent.app.core.tools.ToolDefinition
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.ToolRegistry
import com.localagent.app.core.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class HttpMcpClient(
    private val config: McpServerConfig,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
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
            val raw = resp.body?.string().orEmpty()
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
    private val toolRegistry: ToolRegistry
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _discoveredTools = mutableListOf<String>()
    private val _serverHealth = ConcurrentHashMap<String, McpServerHealth>()

    fun discoveredToolNames(): List<String> = _discoveredTools.toList()

    fun serverHealth(): Map<String, McpServerHealth> = _serverHealth.toMap()

    suspend fun refreshAndRegisterAll(): List<String> {
        toolRegistry.unregisterByPrefix("mcp_")
        _discoveredTools.clear()
        _serverHealth.clear()

        val transports = mutableListOf<McpTransport>(localServer)
        serverConfigStore.listServers().filter { it.enabled }.forEach { cfg ->
            transports.add(HttpMcpClient(cfg))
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
                    val regName = "mcp_${sanitize(transport.serverId)}_${sanitize(desc.name)}"
                    val risk = if (desc.name.contains("list") || desc.name.contains("search") || desc.name.contains("get")) {
                        ToolRiskLevel.READ_ONLY
                    } else if (transport.serverId == "local") {
                        ToolRiskLevel.WRITE_LOCAL
                    } else {
                        ToolRiskLevel.NETWORK_WRITE
                    }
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
                    _discoveredTools.add(regName)
                    count++
                }
                count
            }

            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            outcome.fold(
                onSuccess = { count ->
                    _serverHealth[transport.serverId] = McpServerHealth(
                        serverId = transport.serverId,
                        serverName = transport.serverName,
                        ok = true,
                        toolCount = count,
                        latencyMs = elapsed
                    )
                },
                onFailure = { err ->
                    _serverHealth[transport.serverId] = McpServerHealth(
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
        return _discoveredTools.toList()
    }

    private fun sanitize(value: String): String = value.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
}
