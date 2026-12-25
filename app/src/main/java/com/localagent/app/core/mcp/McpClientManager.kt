package com.localagent.app.core.mcp

import com.localagent.app.core.model.McpServerConfig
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
        val req = Request.Builder().url(config.endpointUrl).post(body).build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                JsonRpcResponse(id = request.id, error = JsonRpcError(resp.code, "MCP HTTP ${resp.code}: ${raw.take(200)}"))
            } else {
                runCatching { json.decodeFromString<JsonRpcResponse>(raw) }
                    .getOrElse { JsonRpcResponse(id = request.id, error = JsonRpcError(-32700, "Invalid JSON-RPC response: ${it.message}")) }
            }
        }
    }
}

/**
 * Discovers tools from the built-in Local MCP Server and any enabled external HTTP MCP servers,
 * and registers them dynamically into the shared [ToolRegistry] with prefix `mcp_<server>_<tool>`.
 */
class McpClientManager(
    val localServer: LocalMcpServer,
    private val serverConfigStore: McpServerConfigStore,
    private val toolRegistry: ToolRegistry
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _discoveredTools = mutableListOf<String>()

    fun discoveredToolNames(): List<String> = _discoveredTools.toList()

    suspend fun refreshAndRegisterAll(): List<String> {
        toolRegistry.unregisterByPrefix("mcp_")
        _discoveredTools.clear()

        val transports = mutableListOf<McpTransport>(localServer)
        serverConfigStore.listServers().filter { it.enabled }.forEach { cfg ->
            transports.add(HttpMcpClient(cfg))
        }

        for (transport in transports) {
            runCatching {
                transport.send(JsonRpcRequest(id = UUID.randomUUID().toString(), method = "initialize"))
                val listResp = transport.send(JsonRpcRequest(id = UUID.randomUUID().toString(), method = "tools/list"))
                val toolsArr = listResp.result?.jsonObject?.get("tools")?.jsonArray ?: return@runCatching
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
                }
            }
        }
        return _discoveredTools.toList()
    }

    private fun sanitize(value: String): String = value.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
}
