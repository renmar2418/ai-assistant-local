package com.localagent.app.core.llm

import com.localagent.app.core.model.ToolCallRequest
import com.localagent.app.core.tools.ToolDefinition
import kotlinx.serialization.json.*
import java.util.UUID

/**
 * Step 3 + Harness Upgrade: Tool schema generation, ultra-compact local GGUF signatures,
 * multi-format structured tool-call extraction, deterministic JSON repair, and GBNF grammar builder.
 */
object ToolSchemaParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val toolCallTagRegex = Regex("<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val unclosedToolCallRegex = Regex("<tool_call>\\s*(\\{.*)", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val fencedJsonRegex = Regex("```(?:json|tool_call)?\\s*(\\{.*?\\})\\s*```", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val thinkTagRegex = Regex("<(?:think|thought)>.*?</(?:think|thought)>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val trailingCommaRegex = Regex(",\\s*([\\}\\]])")
    private val unquotedKeyRegex = Regex("([\\{,]\\s*)([a-zA-Z_][a-zA-Z0-9_]*)\\s*:")

    /**
     * Full JSON-schema compact prompt for higher-context / LAN models.
     */
    fun buildCompactToolPrompt(tools: List<ToolDefinition>, ultraCompact: Boolean = false): String {
        if (tools.isEmpty()) return ""
        return buildString {
            appendLine("To call a tool, output ONLY a tag in this exact format:")
            appendLine("<tool_call>{\"name\":\"tool_name\",\"arguments\":{...}}</tool_call>")
            appendLine("Available tools:")
            for (t in tools) {
                if (ultraCompact) {
                    val sig = summarizeSchemaCompact(t.parametersSchemaJson)
                    val desc = t.description.replace('\n', ' ').take(96)
                    appendLine("- ${t.name}($sig): $desc")
                } else {
                    appendLine("- ${t.name} [${t.category.label}/${t.riskLevel.name}]: ${t.description} | args=${t.parametersSchemaJson}")
                }
            }
        }.trimEnd()
    }

    /**
     * Converts JSON Schema into a lean TypeScript-like parameter signature (~30-40 tokens/tool)
     * so 1B-4B local GGUF models with 2K-4K n_ctx waste minimal prompt tokens.
     */
    fun summarizeSchemaCompact(schemaJson: String): String {
        val obj = runCatching { json.parseToJsonElement(schemaJson).jsonObject }.getOrNull() ?: return ""
        val props = obj["properties"]?.jsonObject ?: return ""
        val required = obj["required"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet().orEmpty()
        return props.entries.joinToString(", ") { (k, v) ->
            val type = v.jsonObject["type"]?.jsonPrimitive?.contentOrNull ?: "any"
            val opt = if (k in required) "" else "?"
            "$k$opt:$type"
        }
    }

    fun formatAssistantToolCallsAsXml(toolCalls: List<ToolCallRequest>): String {
        if (toolCalls.isEmpty()) return ""
        return toolCalls.joinToString("\n") { tc ->
            val argsElem = runCatching { json.parseToJsonElement(tc.argumentsJson) }.getOrElse { buildJsonObject {} }
            val callJson = buildJsonObject {
                put("name", tc.name)
                put("arguments", argsElem)
            }.toString()
            "<tool_call>$callJson</tool_call>"
        }
    }

    /**
     * Builds a lightweight llama.cpp GBNF grammar restricting output to a valid `<tool_call>{...}</tool_call>`
     * JSON object with one of the registered tool names (used on 1-shot grammar repair retries).
     */
    fun buildToolCallGbnfGrammar(toolNames: List<String>): String {
        val cleanNames = toolNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val namesRule = if (cleanNames.isEmpty()) {
            "string"
        } else {
            cleanNames.joinToString(" | ") { "\"\\\"${escapeGbnfJsonStringContent(it)}\\\"\"" }
        }
        return """
            root ::= "<tool_call>" ws "{" ws "\"name\"" ws ":" ws tool-name ws "," ws "\"arguments\"" ws ":" ws object ws "}" ws "</tool_call>"
            tool-name ::= $namesRule
            object ::= "{" ws ( pair ( ws "," ws pair )* )? ws "}"
            pair ::= string ws ":" ws value
            array ::= "[" ws ( value ( ws "," ws value )* )? ws "]"
            value ::= string | number | object | array | "true" | "false" | "null"
            string ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" ( ["\\/bfnrt] | "u" [0-9a-fA-F]{4} ) )* "\""
            number ::= "-"? ( [0-9] | [1-9] [0-9]* ) ( "." [0-9]+ )? ( [eE] [+-]? [0-9]+ )?
            ws ::= [ \t\n\r]*
        """.trimIndent()
    }

    private fun escapeGbnfJsonStringContent(raw: String): String = buildString {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\\\\\")
                '"' -> append("\\\\\\\"")
                '\n' -> append("\\\\n")
                '\r' -> append("\\\\r")
                '\t' -> append("\\\\t")
                else -> if (ch.code >= 0x20 && ch.code != 0x7F) append(ch)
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
     * Deterministic best-effort JSON repair for minor 1B-4B GGUF formatting mistakes:
     * smart quotes, trailing commas, unquoted keys, and missing closing braces.
     */
    fun repairMalformedJson(raw: String): String {
        var s = raw.trim()
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
        s = trailingCommaRegex.replace(s, "$1")
        s = unquotedKeyRegex.replace(s, "$1\"$2\":")

        // Balance missing closing braces/brackets if the model hit stop token early
        var openBraces = 0
        var openBrackets = 0
        var inString = false
        var escaped = false
        for (ch in s) {
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                when (ch) {
                    '{' -> openBraces++
                    '}' -> openBraces--
                    '[' -> openBrackets++
                    ']' -> openBrackets--
                }
            }
        }
        if (inString) s += "\""
        if (openBrackets > 0) s += "]".repeat(openBrackets)
        if (openBraces > 0) s += "}".repeat(openBraces)
        return trailingCommaRegex.replace(s, "$1")
    }

    /**
     * Extracts structured tool calls from raw assistant text emitted by local GGUF or chat models.
     * Strips `<think>` tags only when scanning for tool calls so prose remains intact.
     */
    fun extractToolCalls(rawText: String, knownToolNames: Set<String> = emptySet()): Pair<String, List<ToolCallRequest>> {
        val calls = mutableListOf<ToolCallRequest>()
        var cleaned = rawText
        val scanText = thinkTagRegex.replace(rawText, "")

        val xmlMatches = toolCallTagRegex.findAll(scanText).toList()
        if (xmlMatches.isNotEmpty()) {
            for (m in xmlMatches) {
                parseToolCallObject(m.groupValues[1], knownToolNames)?.let { calls.add(it) }
            }
            cleaned = toolCallTagRegex.replace(cleaned, "").trim()
            return cleaned to calls
        }

        // Handle truncated <tool_call>{... without closing tag (common when small GGUF hits maxTokens)
        val unclosed = unclosedToolCallRegex.find(scanText)
        if (unclosed != null) {
            val parsed = parseToolCallObject(unclosed.groupValues[1], knownToolNames)
            if (parsed != null) {
                calls.add(parsed)
                cleaned = cleaned.replace(unclosed.value, "").trim()
                return cleaned to calls
            }
        }

        val fenceMatches = fencedJsonRegex.findAll(scanText).toList()
        for (m in fenceMatches) {
            val parsed = parseToolCallObject(m.groupValues[1], knownToolNames)
            if (parsed != null) {
                calls.add(parsed)
                cleaned = cleaned.replace(m.value, "").trim()
            }
        }
        return cleaned to calls
    }

    fun hasUnparsedToolCallAttempt(rawText: String): Boolean {
        val lower = rawText.lowercase()
        return lower.contains("<tool_call>") && extractToolCalls(rawText).second.isEmpty()
    }

    fun parseToolCallObject(rawJson: String, knownToolNames: Set<String>): ToolCallRequest? {
        val candidates = listOf(rawJson.trim(), repairMalformedJson(rawJson))
        for (candidate in candidates) {
            val parsed = runCatching {
                val obj = json.parseToJsonElement(candidate).jsonObject
                val name = obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: obj["tool"]?.jsonPrimitive?.contentOrNull
                    ?: return@runCatching null
                if (knownToolNames.isNotEmpty() && name !in knownToolNames) return@runCatching null
                val argsElem = obj["arguments"] ?: obj["args"] ?: obj["parameters"] ?: buildJsonObject {}
                val argsJson = if (argsElem is JsonPrimitive && argsElem.isString) {
                    val inner = argsElem.content
                    runCatching { json.parseToJsonElement(inner); inner }
                        .getOrElse { repairMalformedJson(inner) }
                } else {
                    argsElem.toString()
                }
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
            if (parsed != null) return parsed
        }
        return null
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
