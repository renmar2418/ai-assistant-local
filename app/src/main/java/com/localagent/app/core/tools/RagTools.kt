package com.localagent.app.core.tools

import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.rag.HybridRagEngine

fun createRagTools(rag: HybridRagEngine, fileManager: FileAccessManager): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "rag_search",
            description = "Search the local knowledge base using hybrid BM25 + vector similarity with RRF reranking.",
            category = ToolCategory.RAG,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"topK":{"type":"integer"}},"required":["query"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val query = args["query"].orEmpty()
            val topK = args["topK"]?.toIntOrNull() ?: 4
            val hits = rag.search(query, topK = topK)
            if (hits.isEmpty()) return ToolResult(true, "No matching documents found in local RAG knowledge base.")
            val out = hits.mapIndexed { idx, h ->
                "[${idx + 1}] ${h.docTitle} (rrf=${"%.4f".format(h.rrfScore)}, cos=${"%.2f".format(h.cosineScore)})\n${h.content}"
            }.joinToString("\n\n---\n\n")
            return ToolResult(true, out, untrustedContent = true, containsPrivateData = true)
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "rag_ingest",
            description = "Ingest a local file path or raw text directly into the local RAG knowledge base.",
            category = ToolCategory.RAG,
            riskLevel = ToolRiskLevel.WRITE_LOCAL,
            parametersSchemaJson = """{"type":"object","properties":{"title":{"type":"string"},"path":{"type":"string"},"content":{"type":"string"}},"required":["title"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val title = args["title"].orEmpty().ifBlank { "Untitled" }
            val path = args["path"]
            val text = if (!path.isNullOrBlank()) {
                fileManager.readTextFromSafOrLocal(path, context.policy.allFilesAccessEnabled).getOrElse {
                    return ToolResult(false, "", it.message)
                }
            } else {
                args["content"].orEmpty()
            }
            if (text.isBlank()) return ToolResult(false, "", "No content to ingest")
            val doc = rag.ingestText(title = title, content = text, sourceUri = path ?: "inline")
            return ToolResult(true, "Ingested '${doc.title}' (${doc.chunkCount} chunks, id=${doc.docId})")
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "rag_list_docs",
            description = "List all documents currently indexed in the local RAG knowledge base.",
            category = ToolCategory.RAG,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val docs = rag.listDocuments()
            if (docs.isEmpty()) return ToolResult(true, "No documents indexed yet.")
            val out = docs.joinToString("\n") { "- ${it.title} (${it.chunkCount} chunks, id=${it.docId})" }
            return ToolResult(true, out, containsPrivateData = true)
        }
    }
)
