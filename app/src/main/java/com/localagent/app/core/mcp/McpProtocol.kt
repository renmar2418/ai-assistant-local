package com.localagent.app.core.mcp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Step 9: JSON-RPC 2.0 Model Context Protocol (MCP) wire models.
 */
@Serializable
data class JsonRpcRequest(
    val jsonrpc: String = "2.0",
    val id: String? = null,
    val method: String,
    val params: JsonObject? = null
)

@Serializable
data class JsonRpcError(
    val code: Int,
    val message: String
)

@Serializable
data class JsonRpcResponse(
    val jsonrpc: String = "2.0",
    val id: String? = null,
    val result: JsonElement? = null,
    val error: JsonRpcError? = null
)

@Serializable
data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject
)

@Serializable
data class McpResourceDescriptor(
    val uri: String,
    val name: String,
    val description: String,
    val mimeType: String = "application/json"
)

interface McpTransport {
    val serverId: String
    val serverName: String
    suspend fun send(request: JsonRpcRequest): JsonRpcResponse
}
