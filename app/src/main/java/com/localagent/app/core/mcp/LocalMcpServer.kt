package com.localagent.app.core.mcp

import com.localagent.app.core.model.NoteRecord
import com.localagent.app.core.model.TaskRecord
import com.localagent.app.core.storage.NotesTasksStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.UUID

/**
 * Built-in on-device JSON-RPC 2.0 MCP Server exposing personal Notes, Tasks, and User Preferences
 * as both MCP Tools and MCP Resources (`memory://notes`, `memory://tasks`, `memory://preferences`).
 */
class LocalMcpServer(
    private val store: NotesTasksStore
) : McpTransport {
    override val serverId: String = "local"
    override val serverName: String = "Local Memory MCP"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun send(request: JsonRpcRequest): JsonRpcResponse {
        return when (request.method) {
            "initialize" -> JsonRpcResponse(
                id = request.id,
                result = buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    putJsonObject("serverInfo") {
                        put("name", serverName)
                        put("version", "1.0.0")
                    }
                    putJsonObject("capabilities") {
                        putJsonObject("tools") {}
                        putJsonObject("resources") {}
                        putJsonObject("prompts") {}
                    }
                }
            )
            "tools/list" -> JsonRpcResponse(
                id = request.id,
                result = buildJsonObject {
                    put("tools", json.encodeToJsonElement(toolDescriptors()))
                }
            )
            "tools/call" -> {
                val toolName = request.params?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                val args = request.params?.get("arguments")?.jsonObject ?: buildJsonObject {}
                val result = callTool(toolName, args)
                JsonRpcResponse(id = request.id, result = result)
            }
            "resources/list" -> JsonRpcResponse(
                id = request.id,
                result = buildJsonObject {
                    put("resources", json.encodeToJsonElement(resourceDescriptors()))
                }
            )
            "resources/read" -> {
                val uri = request.params?.get("uri")?.jsonPrimitive?.contentOrNull.orEmpty()
                val text = when (uri) {
                    "memory://notes" -> json.encodeToString(store.listNotes())
                    "memory://tasks" -> json.encodeToString(store.listTasks())
                    "memory://preferences" -> json.encodeToString(store.listPreferences())
                    else -> return JsonRpcResponse(id = request.id, error = JsonRpcError(-32602, "Unknown resource URI: $uri"))
                }
                JsonRpcResponse(
                    id = request.id,
                    result = buildJsonObject {
                        putJsonArray("contents") {
                            addJsonObject {
                                put("uri", uri)
                                put("mimeType", "application/json")
                                put("text", text)
                            }
                        }
                    }
                )
            }
            "prompts/list" -> JsonRpcResponse(
                id = request.id,
                result = buildJsonObject {
                    putJsonArray("prompts") {
                        addJsonObject {
                            put("name", "daily-brief")
                            put("description", "Synthesize open tasks, saved notes, and workspace status into a focused daily brief")
                            putJsonArray("arguments") {
                                addJsonObject {
                                    put("name", "focus")
                                    put("description", "Optional priority area")
                                    put("required", false)
                                }
                            }
                        }
                        addJsonObject {
                            put("name", "task-triage")
                            put("description", "Prioritize pending local tasks into P0 / P1 / P2 action items")
                        }
                    }
                }
            )
            "prompts/get" -> {
                val pName = request.params?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                val focusArg = request.params?.get("arguments")?.jsonObject?.get("focus")?.jsonPrimitive?.contentOrNull.orEmpty()
                val openTasks = store.listTasks().filter { !it.completed }.take(10)
                val recentNotes = store.listNotes().take(5)
                val promptBody = when (pName) {
                    "daily-brief" -> buildString {
                        appendLine("Create a crisp daily brief using my local notes and open tasks.")
                        if (focusArg.isNotBlank()) appendLine("Priority focus: $focusArg")
                        appendLine("Open tasks (${openTasks.size}): ${openTasks.joinToString("; ") { it.title }.ifBlank { "none" }}")
                        appendLine("Recent notes (${recentNotes.size}): ${recentNotes.joinToString("; ") { it.title }.ifBlank { "none" }}")
                    }.trim()
                    "task-triage" -> buildString {
                        appendLine("Triage and sequence my open tasks into P0 (Now), P1 (Next), and P2 (Later):")
                        openTasks.forEach { appendLine("- [P${it.priority}] ${it.title}: ${it.details}") }
                    }.trim()
                    else -> return JsonRpcResponse(id = request.id, error = JsonRpcError(-32602, "Unknown MCP prompt: $pName"))
                }
                JsonRpcResponse(
                    id = request.id,
                    result = buildJsonObject {
                        put("description", "MCP prompt '$pName'")
                        putJsonArray("messages") {
                            addJsonObject {
                                put("role", "user")
                                putJsonObject("content") {
                                    put("type", "text")
                                    put("text", promptBody)
                                }
                            }
                        }
                    }
                )
            }
            else -> JsonRpcResponse(id = request.id, error = JsonRpcError(-32601, "Method not found: ${request.method}"))
        }
    }

    private fun toolDescriptors(): List<McpToolDescriptor> = listOf(
        McpToolDescriptor(
            name = "notes_create",
            description = "Save a persistent personal note.",
            inputSchema = buildSchema("""{"type":"object","properties":{"title":{"type":"string"},"content":{"type":"string"},"tags":{"type":"string"}},"required":["title","content"]}""")
        ),
        McpToolDescriptor(
            name = "notes_list",
            description = "List all saved personal notes.",
            inputSchema = buildSchema("""{"type":"object","properties":{}}""")
        ),
        McpToolDescriptor(
            name = "notes_search",
            description = "Search personal notes by keyword.",
            inputSchema = buildSchema("""{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}""")
        ),
        McpToolDescriptor(
            name = "tasks_add",
            description = "Add a new task/todo item.",
            inputSchema = buildSchema("""{"type":"object","properties":{"title":{"type":"string"},"details":{"type":"string"},"priority":{"type":"integer"}},"required":["title"]}""")
        ),
        McpToolDescriptor(
            name = "tasks_list",
            description = "List all tasks/todo items.",
            inputSchema = buildSchema("""{"type":"object","properties":{}}""")
        ),
        McpToolDescriptor(
            name = "tasks_complete",
            description = "Mark a task completed by ID.",
            inputSchema = buildSchema("""{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}""")
        ),
        McpToolDescriptor(
            name = "prefs_set",
            description = "Store a long-term user preference key/value.",
            inputSchema = buildSchema("""{"type":"object","properties":{"key":{"type":"string"},"value":{"type":"string"}},"required":["key","value"]}""")
        ),
        McpToolDescriptor(
            name = "prefs_get",
            description = "Retrieve a stored user preference by key.",
            inputSchema = buildSchema("""{"type":"object","properties":{"key":{"type":"string"}},"required":["key"]}""")
        )
    )

    private fun resourceDescriptors(): List<McpResourceDescriptor> = listOf(
        McpResourceDescriptor("memory://notes", "Personal Notes", "All persisted notes stored in SQLite"),
        McpResourceDescriptor("memory://tasks", "Tasks & Todos", "All persisted tasks stored in SQLite"),
        McpResourceDescriptor("memory://preferences", "User Preferences", "Key/value long-term memory preferences")
    )

    private fun callTool(name: String, args: JsonObject): JsonObject {
        val text = when (name) {
            "notes_create" -> {
                val id = "note-${UUID.randomUUID().toString().take(8)}"
                val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Untitled" }
                val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tags = args["tags"]?.jsonPrimitive?.contentOrNull?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
                store.upsertNote(NoteRecord(id, title, content, tags))
                "Saved note '$title' (id=$id)"
            }
            "notes_list" -> {
                val notes = store.listNotes()
                if (notes.isEmpty()) "No notes saved yet."
                else notes.joinToString("\n") { "- [${it.id}] ${it.title}: ${it.content.take(120)}" }
            }
            "notes_search" -> {
                val q = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val hits = store.searchNotes(q)
                if (hits.isEmpty()) "No notes matching '$q'."
                else hits.joinToString("\n") { "- [${it.id}] ${it.title}: ${it.content.take(160)}" }
            }
            "tasks_add" -> {
                val id = "task-${UUID.randomUUID().toString().take(8)}"
                val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "New Task" }
                val details = args["details"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val priority = args["priority"]?.jsonPrimitive?.intOrNull ?: 2
                store.upsertTask(TaskRecord(id, title, details, completed = false, priority = priority))
                "Added task '$title' (id=$id, priority=$priority)"
            }
            "tasks_list" -> {
                val tasks = store.listTasks()
                if (tasks.isEmpty()) "No tasks yet."
                else tasks.joinToString("\n") {
                    val mark = if (it.completed) "[x]" else "[ ]"
                    "$mark [${it.id}] (P${it.priority}) ${it.title}"
                }
            }
            "tasks_complete" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (store.completeTask(id)) "Completed task $id" else "Task not found: $id"
            }
            "prefs_set" -> {
                val key = args["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val value = args["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                store.setPreference(key, value)
                "Preference saved: $key = $value"
            }
            "prefs_get" -> {
                val key = args["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                store.getPreference(key) ?: "(not set)"
            }
            else -> return buildJsonObject {
                put("isError", true)
                putJsonArray("content") {
                    addJsonObject { put("type", "text"); put("text", "Unknown MCP tool: $name") }
                }
            }
        }
        return buildJsonObject {
            put("isError", false)
            putJsonArray("content") {
                addJsonObject { put("type", "text"); put("text", text) }
            }
        }
    }

    private fun buildSchema(raw: String): JsonObject = json.parseToJsonElement(raw).jsonObject
}
