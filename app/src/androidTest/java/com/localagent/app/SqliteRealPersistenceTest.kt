package com.localagent.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.localagent.app.core.model.*
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.storage.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Android SQLite (WAL + FTS5) instrumented persistence tests.
 * Validates checkpoint durability across simulated process death and full RAG FTS5 cascade deletes.
 */
@RunWith(AndroidJUnit4::class)
class SqliteRealPersistenceTest {

    private fun context(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun resetDb() {
        context().deleteDatabase(LocalAgentDbHelper.DB_NAME)
    }

    @Test
    fun checkpointSurvivesDatabaseReopen() {
        val db1 = LocalAgentDbHelper(context())
        val cpStore1 = SqliteCheckpointStore(db1)

        val pending = PendingApproval(
            approvalId = "apr-persist-1",
            threadId = "thr-crash-1",
            toolCall = ToolCallRequest("tc-9", "file_delete", """{"path":"old.txt"}""", "idem-9"),
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.DESTRUCTIVE,
            reason = "Sandboxed mode requires approval",
            whoMayResume = "owner-token-42"
        )
        val state = AgentGraphState(
            threadId = "thr-crash-1",
            traceId = "tr-crash-1",
            userPrompt = "delete old.txt",
            pendingApproval = pending,
            status = GraphRunStatus.WAITING_APPROVAL,
            currentNode = GraphNodeName.CONTROLS
        )
        cpStore1.saveCheckpoint(CheckpointRecord("thr-crash-1", "cp-1", null, state, state.status))
        db1.close()

        val db2 = LocalAgentDbHelper(context())
        val cpStore2 = SqliteCheckpointStore(db2)
        try {
            val restored = cpStore2.getLatestCheckpoint("thr-crash-1")
            assertNotNull(restored)
            assertEquals(GraphRunStatus.WAITING_APPROVAL, restored!!.status)
            assertEquals("apr-persist-1", restored.state.pendingApproval?.approvalId)
            assertEquals("owner-token-42", restored.state.pendingApproval?.whoMayResume)
            assertEquals("file_delete", restored.state.pendingApproval?.toolCall?.name)
        } finally {
            db2.close()
        }
    }

    @Test
    fun sqliteRagStoreFts5AndHybridRrfSearchAndDeleteCascade() {
        val db = LocalAgentDbHelper(context())
        val ragStore = SqliteRagStore(db)
        val rag = HybridRagEngine(ragStore)
        try {
            val doc1 = rag.ingestText(
                title = "Crash Proof State",
                content = "LangGraph checkpoints persist graph state in SQLite WAL with idempotency keys.",
                sourceUri = "file://state.md",
                docId = "doc-state"
            )
            rag.ingestText(
                title = "Cooking Notes",
                content = "Roast garlic in olive oil with rosemary until golden brown.",
                sourceUri = "file://cook.md",
                docId = "doc-cook"
            )
            rag.ingestText(
                title = "Gardening Tips",
                content = "Prune basil stems above leaf nodes to encourage bushy growth.",
                sourceUri = "file://garden.md",
                docId = "doc-garden"
            )

            assertEquals(3, rag.listDocuments().size)
            val hits = rag.search("SQLite WAL checkpoints idempotency", topK = 2)
            assertTrue(hits.isNotEmpty())
            assertEquals("Crash Proof State", hits.first().docTitle)
            assertTrue(hits.first().rrfScore > 0.0)

            rag.deleteDocument(doc1.docId)
            assertEquals(2, rag.listDocuments().size)
            assertTrue(ragStore.getAllChunks().none { it.docId == doc1.docId })
            val afterDeleteHits = ragStore.searchKeyword("idempotency", limit = 5)
            assertTrue(afterDeleteHits.none { it.first.docId == doc1.docId })
        } finally {
            db.close()
        }
    }

    @Test
    fun sqliteNotesTasksTracesModelsAndMcpStoresRoundTrip() {
        val db = LocalAgentDbHelper(context())
        try {
            val notes = SqliteNotesTasksStore(db)
            notes.upsertNote(NoteRecord("n1", "Roadmap", "10 steps agentic", listOf("ai", "android")))
            assertEquals(1, notes.searchNotes("agentic").size)
            notes.upsertTask(TaskRecord("t1", "Ship v1.0.0", "Release APK", false, 1))
            assertTrue(notes.completeTask("t1"))
            assertTrue(notes.listTasks().first().completed)
            notes.setPreference("theme", "dark")
            assertEquals("dark", notes.getPreference("theme"))

            val traces = SqliteTraceStore(db)
            traces.recordSpan(TraceSpan("sp1", "tr1", null, "thr1", "agent_llm", "AGENT", "OK", 10L, 50L, mapOf("k" to "v")))
            assertEquals(1, traces.listSpans("thr1").size)

            val models = SqliteModelRegistryStore(db)
            models.upsertModel(LocalModelInfo("m1", "Qwen 2.5 3B", "/tmp/q.gguf", 1000L, "Q4_K_M", 4096, "url", false))
            models.setActiveModel("m1")
            assertEquals("m1", models.getActiveModel()?.id)

            val mcp = SqliteMcpServerConfigStore(db)
            mcp.upsertServer(McpServerConfig("s1", "Local Test", "HTTP", "http://127.0.0.1:9000/mcp", true))
            assertEquals(1, mcp.listServers().size)
        } finally {
            db.close()
        }
    }
}
