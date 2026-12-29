package com.localagent.app.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FtsBackendDetectionTest {

    @Test
    fun resolveFtsBackend_detectsFts5WhenEnabled() {
        assertEquals(
            FtsBackend.FTS5,
            resolveFtsBackend(setOf("COMPILER=clang", "ENABLE_FTS3", "ENABLE_FTS4", "ENABLE_FTS5"))
        )
        assertEquals(
            FtsBackend.FTS5,
            resolveFtsBackend(setOf("sqlite_enable_fts5"))
        )
    }

    @Test
    fun resolveFtsBackend_fallsBackToFts4WhenFts5Absent() {
        assertEquals(
            FtsBackend.FTS4,
            resolveFtsBackend(setOf("ENABLE_FTS4", "THREADSAFE=1"))
        )
        assertEquals(
            FtsBackend.FTS4,
            resolveFtsBackend(setOf("SQLITE_ENABLE_FTS4"))
        )
        // ENABLE_FTS3-only must NOT assume FTS4/notindexed support (avoids native E SQLiteLog).
        assertEquals(
            FtsBackend.NONE,
            resolveFtsBackend(setOf("ENABLE_FTS3", "ENABLE_FTS3_PARENTHESIS"))
        )
        assertEquals(
            FtsBackend.NONE,
            resolveFtsBackend(setOf("SQLITE_ENABLE_FTS3"))
        )
    }

    @Test
    fun resolveFtsBackend_returnsNoneWhenNoFtsCompiledIn() {
        assertEquals(FtsBackend.NONE, resolveFtsBackend(emptySet()))
        assertEquals(
            FtsBackend.NONE,
            resolveFtsBackend(setOf("ENABLE_FTS3_PARENTHESIS", "ENABLE_JSON1", "THREADSAFE=1"))
        )
    }

    @Test
    fun ftsCreateTableSql_matchesBackendSyntax() {
        val fts5Sql = ftsCreateTableSql(LocalAgentDbHelper.TABLE_RAG_CHUNKS_FTS, "chunk_id", FtsBackend.FTS5)
        assertEquals(
            "CREATE VIRTUAL TABLE IF NOT EXISTS rag_chunks_fts USING fts5(chunk_id UNINDEXED, content)",
            fts5Sql
        )

        val fts4Sql = ftsCreateTableSql(LocalAgentDbHelper.TABLE_CHAT_MESSAGES_FTS, "thread_id", FtsBackend.FTS4)
        assertEquals(
            "CREATE VIRTUAL TABLE IF NOT EXISTS chat_messages_fts USING fts4(thread_id, content, notindexed=thread_id)",
            fts4Sql
        )

        assertNull(ftsCreateTableSql(LocalAgentDbHelper.TABLE_RAG_CHUNKS_FTS, "chunk_id", FtsBackend.NONE))
    }

    @Test
    fun buildFtsMatchQuery_formatsPrefixQueriesPerBackend() {
        val terms = listOf("kotlin", "sqlite*", "\"fts\"", "foo-bar:1", "OR", "AND", "NOT", "NEAR", "   ")
        assertEquals(
            "\"kotlin\"* OR \"sqlite\"* OR \"fts\"* OR \"foo-bar:1\"* OR \"OR\"* OR \"AND\"* OR \"NOT\"* OR \"NEAR\"*",
            buildFtsMatchQuery(terms, FtsBackend.FTS5)
        )
        assertEquals(
            "kotlin* OR sqlite* OR fts* OR foobar1*",
            buildFtsMatchQuery(terms, FtsBackend.FTS4)
        )
        assertNull(buildFtsMatchQuery(terms, FtsBackend.NONE))
        assertNull(buildFtsMatchQuery(emptyList(), FtsBackend.FTS5))
        assertNull(buildFtsMatchQuery(listOf("\"", "*", "AND", "OR"), FtsBackend.FTS4))
    }

    @Test
    fun resolveEffectiveTableFtsBackend_guardsMissingOrIncompatibleTables() {
        val fts5TableSql = "CREATE VIRTUAL TABLE rag_chunks_fts USING fts5(chunk_id UNINDEXED, content)"
        val fts4TableSql = "CREATE VIRTUAL TABLE rag_chunks_fts USING fts4(chunk_id, content, notindexed=chunk_id)"

        assertEquals(FtsBackend.FTS5, resolveEffectiveTableFtsBackend(FtsBackend.FTS5, fts5TableSql))
        assertEquals(FtsBackend.FTS4, resolveEffectiveTableFtsBackend(FtsBackend.FTS5, fts4TableSql))
        assertEquals(FtsBackend.NONE, resolveEffectiveTableFtsBackend(FtsBackend.FTS4, fts5TableSql))
        assertEquals(FtsBackend.FTS4, resolveEffectiveTableFtsBackend(FtsBackend.FTS4, fts4TableSql))
        assertEquals(FtsBackend.NONE, resolveEffectiveTableFtsBackend(FtsBackend.NONE, fts5TableSql))
        assertEquals(FtsBackend.NONE, resolveEffectiveTableFtsBackend(FtsBackend.FTS5, null))
        assertEquals(FtsBackend.NONE, resolveEffectiveTableFtsBackend(FtsBackend.FTS5, ""))

        assertTrue(resolveTableFtsBackend("CREATE TABLE foo (id TEXT)").equals(FtsBackend.NONE))
    }
}
