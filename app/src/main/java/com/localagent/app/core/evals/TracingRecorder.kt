package com.localagent.app.core.evals

import com.localagent.app.core.storage.TraceStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Step 10: OpenTelemetry-compatible trace span export (JSONL for Arize Phoenix / local inspection).
 */
class TracingRecorder(private val traceStore: TraceStore) {
    private val json = Json { encodeDefaults = true }

    fun exportJsonl(outputDir: File, threadId: String? = null): File {
        if (!outputDir.exists()) outputDir.mkdirs()
        val file = File(outputDir, "traces_${System.currentTimeMillis()}.jsonl")
        val spans = traceStore.listSpans(threadId = threadId, limit = 1000)
        file.writeText(spans.joinToString("\n") { json.encodeToString(it) }, Charsets.UTF_8)
        return file
    }
}
