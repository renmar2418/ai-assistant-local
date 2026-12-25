package com.localagent.app.core.llm

import com.localagent.app.core.model.ToolCallRequest
import com.localagent.app.core.tools.ToolDefinition
import kotlinx.serialization.json.*
import java.util.UUID

/**
 * Step 3: Tool schema generation and multi-format structured tool-call extraction
 * supporting OpenAI native JSON, <tool_call>...</tool_call> (Qwen/Hermes/Llama GGUF),
 * and fenced ```json blocks.
 */
object ToolSchemaParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val toolCallTagRegex = Regex("<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val fencedJsonRegex = Regex("```(?:json|tool_call)?\\s*(\\{.*?\\})\\s*```", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun buildCompactToolPrompt(tools: List<ToolDefinition>): String {
        if (tools.isEmpty()) return ""
        return buildString {
            appendLine("Available tools (respond with <tool_call>{\"name\":\"...\",\"arguments\":{...}}</tool_call> when calling a tool):")
            for (t in tools) {
                appendLine("- ${t.name} [${t.category.label}/${t.riskLevel.name}]: ${t.description} | args=${t.parametersSchemaJson}")
            }
        }
    }

    fun buildOpenAiToolsJson(tools: List<ToolDefinition>): JsonArray = buildJsonArray {
        for (tool in tools) {
            val schemaElem = runCatching { json.parseToJsonElement(tool.parametersSchemaJson) }
                .getOrElse { buildJsonObject { put("type", "object"); putJsonObject("properties") {} } }
            addJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("parameters", schemaElem)
                }
            }
        }
    }

    /**
     * Extracts structured tool calls from raw assistant text emitted by local GGUF or chat models.
     */
    fun extractToolCalls(rawText: String, knownToolNames: Set<String> = emptySet()): Pair<String, List<ToolCallRequest>> {
        val calls = mutableListOf<ToolCallRequest>()
        var cleaned = rawText

        val xmlMatches = toolCallTagRegex.findAll(rawText).toList()
        if (xmlMatches.isNotEmpty()) {
            for (m in xmlMatches) {
                parseToolCallObject(m.groupValues[1], knownToolNames)?.let { calls.add(it) }
            }
            cleaned = toolCallTagRegex.replace(cleaned, "").trim()
            return cleaned to calls
        }

        val fenceMatches = fencedJsonRegex.findAll(rawText).toList()
        for (m in fenceMatches) {
            val parsed = parseToolCallObject(m.groupValues[1], knownToolNames)
            if (parsed != null) {
                calls.add(parsed)
                cleaned = cleaned.replace(m.value, "").trim()
            }
        }
        return cleaned to calls
    }

    fun parseToolCallObject(rawJson: String, knownToolNames: Set<String>): ToolCallRequest? {
        return runCatching {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            val name = obj["name"]?.jsonPrimitive?.contentOrNull
                ?: obj["tool"]?.jsonPrimitive?.contentOrNull
                ?: return null
            if (knownToolNames.isNotEmpty() && name !in knownToolNames) return null
            val argsElem = obj["arguments"] ?: obj["args"] ?: obj["parameters"] ?: buildJsonObject {}
            val argsJson = if (argsElem is JsonPrimitive && argsElem.isString) argsElem.content else argsElem.toString()
            // Validate arguments JSON parses cleanly
            json.parseToJsonElement(argsJson)
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "tc-${UUID.randomUUID().toString().take(8)}"
            ToolCallRequest(
                id = id,
                name = name,
                argumentsJson = argsJson,
                idempotencyKey = computeIdempotencyKey(name, argsJson)
            )
        }.getOrNull()
    }

    fun computeIdempotencyKey(toolName: String, argsJson: String): String {
        val normalized = "$toolName:${argsJson.trim()}"
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun validateJsonObject(raw: String): Result<JsonObject> = runCatching {
        json.parseToJsonElement(raw.trim()).jsonObject
    }
}
