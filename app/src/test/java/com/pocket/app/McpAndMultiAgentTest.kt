package com.pocket.app

import com.pocket.app.core.graph.AgentGraphEngine
import com.pocket.app.core.llm.LlmConfig
import com.pocket.app.core.llm.MockLlmClient
import com.pocket.app.core.mcp.JsonRpcRequest
import com.pocket.app.core.mcp.LocalMcpServer
import com.pocket.app.core.mcp.McpClientManager
import com.pocket.app.core.model.*
import com.pocket.app.core.rag.HybridRagEngine
import com.pocket.app.core.storage.*
import com.pocket.app.core.tools.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class McpAndMultiAgentTest {

    @Test
    fun localMcpServerHandlesJsonRpcLifecycle() = runTest {
        val store = InMemoryNotesTasksStore()
        val server = LocalMcpServer(store)

        val init = server.send(JsonRpcRequest(id = "1", method = "initialize"))
        assertNull(init.error)

        val tools = server.send(JsonRpcRequest(id = "2", method = "tools/list"))
        assertTrue(tools.result.toString().contains("notes_create"))

        val create = server.send(
            JsonRpcRequest(
                id = "3",
                method = "tools/call",
                params = buildJsonObject {
                    put("name", "notes_create")
                    put("arguments", buildJsonObject {
                        put("title", "MCP Test")
                        put("content", "Hello from JSON-RPC")
                    })
                }
            )
        )
        assertNull(create.error)
        assertEquals(1, store.listNotes().size)

        val res = server.send(
            JsonRpcRequest(
                id = "4",
                method = "resources/read",
                params = buildJsonObject { put("uri", "memory://notes") }
            )
        )
        assertTrue(res.result.toString().contains("MCP Test"))
    }

    @Test
    fun multiAgentCoordinatorFansOutAndMergesParallelWorkers() = runTest {
        val ws = Files.createTempDirectory("la_team_").toFile()
        try {
            val registry = ToolRegistry()
            val fm = FileAccessManager(null, ws)
            val rag = HybridRagEngine(InMemoryRagStore())
            val notes = InMemoryNotesTasksStore()
            registry.registerAll(createFileTools(fm))
            registry.registerAll(createTerminalTools(TerminalSessionManager(null, ws)))
            registry.registerAll(createRagTools(rag, fm))
            val mcp = McpClientManager(LocalMcpServer(notes), InMemoryMcpServerConfigStore(), registry)
            mcp.refreshAndRegisterAll()

            val traceStore = InMemoryTraceStore()
            val mock = MockLlmClient()
            val engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.MOCK) }, registry, InMemoryCheckpointStore(), traceStore)
            val coordinator = com.pocket.app.core.multiagent.MultiAgentCoordinator(engine, traceStore)

            val events = coordinator.runTeam(
                "team-1",
                "List files in workspace and run terminal calc 20+22 and save a note",
                PermissionPolicy(mode = PermissionMode.UNRESTRICTED)
            ).toList()

            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            assertNotNull(completed)
            assertTrue(completed!!.state.finalAnswer!!.contains("Multi-Agent Team Summary"))
            assertTrue(events.filterIsInstance<GraphStreamEvent.MultiAgentUpdate>().size >= 3)
        } finally {
            ws.deleteRecursively()
        }
    }
}
