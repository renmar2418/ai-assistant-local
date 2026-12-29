package com.localagent.app.core.llm

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.ModelRegistryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit

data class GgufRamEstimate(
    val modelMb: Long,
    val kvCacheMb: Long,
    val overheadMb: Long,
    val totalMb: Long,
    val availableRamMb: Long,
    val fitsComfortably: Boolean,
    val warning: String? = null
)

/**
 * Built-in Offline Model Library:
 * - Curated starter picks (Gemma, Qwen, Llama, Phi — all live-verified single-file GGUFs)
 * - Live Hugging Face GGUF repository search & recursive subfolder file listing
 * - Resumable HTTP Range downloader with automatic HTTP 416 reset, split-shard rejection, StatFs storage guard & optional HF token auth
 * - Smart Local GGUF RAM Estimator & Quick Benchmark helper
 * - Bring-your-own .gguf importer via SAF
 */
class ModelHubRepository(
    private val context: Context?,
    private val modelsDir: File,
    private val registry: ModelRegistryStore,
    private val hfBaseUrl: String = "https://huggingface.co",
    private val hfTokenProvider: () -> String? = { null },
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val hfBase = hfBaseUrl.trimEnd('/')

    init {
        if (!modelsDir.exists()) modelsDir.mkdirs()
    }

    private fun newHfRequest(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "AI-Assistant-Local-Android")
        val token = hfTokenProvider()?.trim()
        if (!token.isNullOrEmpty() && url.startsWith(hfBase)) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder
    }

    fun getDeviceMemoryInfo(): Pair<Long, Long> {
        val ctx = context ?: return (8L * 1024 * 1024 * 1024) to (4L * 1024 * 1024 * 1024)
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem to mi.availMem
    }

    fun availableStorageBytes(): Long {
        val statFsBytes = runCatching {
            if (context != null) {
                StatFs(modelsDir.absolutePath).availableBytes
            } else {
                0L
            }
        }.getOrDefault(0L)
        if (statFsBytes > 0L) return statFsBytes
        return runCatching { modelsDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
    }

    fun estimateGgufRam(
        modelFileBytes: Long,
        nCtx: Int = 2048,
        quantKv: Boolean = true
    ): GgufRamEstimate {
        val breakdown = LlamaCppBridge.estimateGgufRamBreakdown(modelFileBytes, nCtx, quantKv)
        val (totalRamBytes, availRamBytes) = getDeviceMemoryInfo()
        val availableRamMb = (availRamBytes / (1024L * 1024L)).coerceAtLeast(0L)
        val totalRamMb = (totalRamBytes / (1024L * 1024L)).coerceAtLeast(0L)
        val comfortableCeiling = if (totalRamMb > 0L) {
            minOf((availableRamMb * 0.85).toLong(), (totalRamMb * 0.65).toLong())
        } else {
            (availableRamMb * 0.85).toLong()
        }
        val fitsComfortably = breakdown.totalMb <= comfortableCeiling
        val warning = when {
            breakdown.totalMb > availableRamMb ->
                "Estimated RAM (${breakdown.totalMb} MB) exceeds available RAM (${availableRamMb} MB) — high risk of OOM kill. Lower context length or use a smaller quant."
            !fitsComfortably ->
                "Tight RAM fit (${breakdown.totalMb} MB estimated vs ${availableRamMb} MB free). Close background apps or use 2048 context."
            else -> null
        }
        return GgufRamEstimate(
            modelMb = breakdown.modelMb,
            kvCacheMb = breakdown.kvCacheMb,
            overheadMb = breakdown.overheadMb,
            totalMb = breakdown.totalMb,
            availableRamMb = availableRamMb,
            fitsComfortably = fitsComfortably,
            warning = warning
        )
    }

    fun estimateCatalogEntryRam(entry: ModelCatalogEntry, nCtx: Int = 2048): GgufRamEstimate {
        val bytes = (entry.approxSizeGb * 1024.0 * 1024.0 * 1024.0).toLong().coerceAtLeast(0L)
        return estimateGgufRam(bytes, nCtx)
    }

    suspend fun benchmarkActiveModel(maxGenTokens: Int = 24): LlamaCppBridge.LocalBenchmarkResult =
        LlamaCppBridge.benchmarkActiveModel(maxGenTokens = maxGenTokens)

    fun curatedCatalog(): List<ModelCatalogEntry> = listOf(
        ModelCatalogEntry(
            id = "gemma-3-1b-it-q4km",
            displayName = "Gemma 3 1B Instruct",
            family = "Gemma",
            parameterSize = "1B",
            quant = "Q4_K_M",
            approxSizeGb = 0.81,
            recommendedRamGb = 4,
            repoId = "bartowski/google_gemma-3-1b-it-GGUF",
            fileName = "google_gemma-3-1b-it-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/google_gemma-3-1b-it-GGUF/resolve/main/google_gemma-3-1b-it-Q4_K_M.gguf",
            description = "Fast, lightweight Google Gemma 3 ideal for everyday phone RAM.",
            tags = listOf("Fast on Phone", "Fast", "Low RAM", "Chat")
        ),
        ModelCatalogEntry(
            id = "qwen2.5-1.5b-instruct-q4km",
            displayName = "Qwen 2.5 1.5B Instruct",
            family = "Qwen",
            parameterSize = "1.5B",
            quant = "Q4_K_M",
            approxSizeGb = 0.99,
            recommendedRamGb = 4,
            repoId = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            description = "Great tool-calling accuracy and JSON output for its tiny size.",
            tags = listOf("Fast on Phone", "Tools", "Low RAM", "Fast")
        ),
        ModelCatalogEntry(
            id = "qwen2.5-3b-instruct-q4km",
            displayName = "Qwen 2.5 3B Instruct",
            family = "Qwen",
            parameterSize = "3B",
            quant = "Q4_K_M",
            approxSizeGb = 1.93,
            recommendedRamGb = 6,
            repoId = "Qwen/Qwen2.5-3B-Instruct-GGUF",
            fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
            description = "Balanced agentic reasoning, coding, and structured tool calling.",
            tags = listOf("Fast on Phone", "Recommended", "Agent", "Coding")
        ),
        ModelCatalogEntry(
            id = "llama-3.2-3b-instruct-q4km",
            displayName = "Llama 3.2 3B Instruct",
            family = "Llama",
            parameterSize = "3B",
            quant = "Q4_K_M",
            approxSizeGb = 2.02,
            recommendedRamGb = 6,
            repoId = "bartowski/Llama-3.2-3B-Instruct-GGUF",
            fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            description = "Meta's strong mobile-sized assistant with long instruction support.",
            tags = listOf("Fast on Phone", "Balanced", "General")
        ),
        ModelCatalogEntry(
            id = "phi-4-mini-instruct-q4km",
            displayName = "Phi-4 Mini 3.8B Instruct",
            family = "Phi",
            parameterSize = "3.8B",
            quant = "Q4_K_M",
            approxSizeGb = 2.49,
            recommendedRamGb = 8,
            repoId = "bartowski/microsoft_Phi-4-mini-instruct-GGUF",
            fileName = "microsoft_Phi-4-mini-instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/microsoft_Phi-4-mini-instruct-GGUF/resolve/main/microsoft_Phi-4-mini-instruct-Q4_K_M.gguf",
            description = "Strong reasoning and code quality for 8 GB+ devices.",
            tags = listOf("Reasoning", "Coding")
        ),
        ModelCatalogEntry(
            id = "gemma-3-4b-it-q4km",
            displayName = "Gemma 3 4B Instruct",
            family = "Gemma",
            parameterSize = "4B",
            quant = "Q4_K_M",
            approxSizeGb = 2.49,
            recommendedRamGb = 8,
            repoId = "bartowski/google_gemma-3-4b-it-GGUF",
            fileName = "google_gemma-3-4b-it-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/google_gemma-3-4b-it-GGUF/resolve/main/google_gemma-3-4b-it-Q4_K_M.gguf",
            description = "High-quality multilingual Gemma 3 for flagship phones.",
            tags = listOf("Quality", "8GB+ RAM")
        ),
        ModelCatalogEntry(
            id = "qwen3-4b-q4km",
            displayName = "Qwen 3 4B",
            family = "Qwen",
            parameterSize = "4B",
            quant = "Q4_K_M",
            approxSizeGb = 2.50,
            recommendedRamGb = 8,
            repoId = "Qwen/Qwen3-4B-GGUF",
            fileName = "Qwen3-4B-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
            description = "Next-gen Qwen 3 with strong planning and tool calling.",
            tags = listOf("Agent", "8GB+ RAM")
        ),
        ModelCatalogEntry(
            id = "qwen2.5-7b-instruct-q4km",
            displayName = "Qwen 2.5 7B Instruct",
            family = "Qwen",
            parameterSize = "7B",
            quant = "Q4_K_M",
            approxSizeGb = 4.68,
            recommendedRamGb = 12,
            repoId = "bartowski/Qwen2.5-7B-Instruct-GGUF",
            fileName = "Qwen2.5-7B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF/resolve/main/Qwen2.5-7B-Instruct-Q4_K_M.gguf",
            description = "Single-file desktop-class local intelligence for 12 GB+ RAM devices.",
            tags = listOf("Flagship", "12GB+ RAM")
        )
    )

    suspend fun searchHuggingFace(query: String, limit: Int = 25): Result<List<HfModelSearchResult>> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Strip redundant "gguf" token since filter=gguf is already applied
                val cleanedQuery = query.trim()
                    .split(Regex("\\s+"))
                    .filterNot { it.equals("gguf", ignoreCase = true) }
                    .joinToString(" ")
                val encoded = java.net.URLEncoder.encode(cleanedQuery, "UTF-8")
                val url = "$hfBase/api/models?filter=gguf&sort=downloads&direction=-1&limit=$limit&search=$encoded"
                val req = newHfRequest(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code == 401 || resp.code == 403) {
                        error("Hugging Face returned HTTP ${resp.code}. Add a Hugging Face token in Models -> Providers.")
                    }
                    if (!resp.isSuccessful) error("Hugging Face search HTTP ${resp.code}")
                    val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                    arr.mapNotNull { elem ->
                        val obj = elem.jsonObject
                        val repoId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        val downloads = obj["downloads"]?.jsonPrimitive?.longOrNull ?: 0L
                        val likes = obj["likes"]?.jsonPrimitive?.intOrNull ?: 0
                        val tags = obj["tags"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.take(5).orEmpty()
                        HfModelSearchResult(
                            repoId = repoId,
                            modelName = repoId.substringAfter('/'),
                            downloads = downloads,
                            likes = likes,
                            tags = tags
                        )
                    }
                }
            }
        }

    suspend fun listRepoGgufFiles(repoId: String): Result<List<HfRepoFile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "$hfBase/api/models/$repoId/tree/main?recursive=true"
                val req = newHfRequest(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code == 401 || resp.code == 403) {
                        error("Gated repo (HTTP ${resp.code}). Add your Hugging Face token in Models -> Providers.")
                    }
                    if (!resp.isSuccessful) error("Failed to list repo files (HTTP ${resp.code})")
                    val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                    arr.mapNotNull { elem ->
                        val obj = elem.jsonObject
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull
                        if (type == "directory") return@mapNotNull null
                        val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        if (!path.endsWith(".gguf", ignoreCase = true)) return@mapNotNull null
                        val size = obj["size"]?.jsonPrimitive?.longOrNull
                            ?: obj["lfs"]?.jsonObject?.get("size")?.jsonPrimitive?.longOrNull ?: 0L
                        val encodedPath = path.split("/").joinToString("/") {
                            java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                        }
                        HfRepoFile(
                            fileName = path,
                            sizeBytes = size,
                            downloadUrl = "$hfBase/$repoId/resolve/main/$encodedPath"
                        )
                    }.sortedWith(
                        // Single-file GGUFs ahead of split shards (-00001-of-...), then smallest first
                        compareBy<HfRepoFile> { isSplitGgufShard(it.fileName) }
                            .thenBy { it.sizeBytes }
                    )
                }
            }
        }

    /**
     * Downloads a .gguf file with HTTP Range resume support into app-private models directory.
     * Rejects standalone split GGUF shards (`-00001-of-0000N`), verifies free storage via `StatFs`,
     * automatically resets stale .part files on HTTP 416, and reports clear errors for gated HTTP 401/403 repos.
     */
    fun downloadModel(
        modelId: String,
        displayName: String,
        fileName: String,
        downloadUrl: String,
        quant: String = inferQuant(fileName),
        expectedSizeBytes: Long = 0L
    ): Flow<DownloadProgress> = flow {
        val baseName = fileName.substringAfterLast('/')
        val safeName = baseName.replace(Regex("[^A-Za-z0-9._-]"), "_")

        if (isSplitGgufShard(baseName)) {
            emit(
                DownloadProgress(
                    modelId = modelId,
                    fileName = safeName,
                    bytesDownloaded = 0L,
                    totalBytes = expectedSizeBytes,
                    isRunning = false,
                    error = "Split GGUF shard '$baseName' cannot be loaded standalone. Select a single-file .gguf quantization instead."
                )
            )
            return@flow
        }

        val finalFile = File(modelsDir, safeName)
        val partFile = File(modelsDir, "$safeName.part")
        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        var retriedAfter416 = false

        if (expectedSizeBytes > 0L) {
            val remainingNeeded = (expectedSizeBytes - existingBytes).coerceAtLeast(0L)
            val storageErr = checkFreeStorageError(remainingNeeded)
            if (storageErr != null) {
                emit(DownloadProgress(modelId, safeName, existingBytes, expectedSizeBytes, isRunning = false, error = storageErr))
                return@flow
            }
        }

        emit(DownloadProgress(modelId, safeName, existingBytes, expectedSizeBytes, isRunning = true))

        try {
            while (true) {
                val reqBuilder = newHfRequest(downloadUrl).get()
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }

                var shouldRetryFresh = false
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 416 && !retriedAfter416) {
                        // Stale/oversized .part file — wipe and restart cleanly from byte 0
                        retriedAfter416 = true
                        if (partFile.exists()) partFile.delete()
                        existingBytes = 0L
                        shouldRetryFresh = true
                        return@use
                    }
                    if (resp.code == 401 || resp.code == 403) {
                        emit(
                            DownloadProgress(
                                modelId, safeName, existingBytes, 0L, isRunning = false,
                                error = "Gated model (HTTP ${resp.code}) — add your Hugging Face token in Models -> Providers."
                            )
                        )
                        return@flow
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        emit(DownloadProgress(modelId, safeName, existingBytes, 0L, isRunning = false, error = "HTTP ${resp.code}"))
                        return@flow
                    }
                    val isResumed = resp.code == 206
                    if (!isResumed) existingBytes = 0L

                    val body = resp.body ?: error("Empty download response")
                    val contentLength = body.contentLength()
                    val totalBytes = if (contentLength > 0L) existingBytes + contentLength else 0L

                    if (contentLength > 0L) {
                        val storageErr = checkFreeStorageError(contentLength)
                        if (storageErr != null) {
                            emit(DownloadProgress(modelId, safeName, existingBytes, totalBytes, isRunning = false, error = storageErr))
                            return@flow
                        }
                    }

                    val out = if (isResumed) {
                        val raf = RandomAccessFile(partFile, "rw")
                        raf.seek(existingBytes)
                        object : java.io.OutputStream() {
                            override fun write(b: Int) = raf.write(b)
                            override fun write(b: ByteArray, off: Int, len: Int) = raf.write(b, off, len)
                            override fun close() = raf.close()
                        }
                    } else {
                        FileOutputStream(partFile, false)
                    }

                    var completedSuccessfully = false
                    out.use { stream ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            var downloaded = existingBytes
                            var lastEmit = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                stream.write(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 250L) {
                                    lastEmit = now
                                    emit(DownloadProgress(modelId, safeName, downloaded, totalBytes, isRunning = true))
                                }
                            }
                            completedSuccessfully = true
                        }
                    }
                    if (completedSuccessfully) {
                        if (finalFile.exists()) finalFile.delete()
                        val renamed = partFile.renameTo(finalFile)
                        if (!renamed) {
                            partFile.copyTo(finalFile, overwrite = true)
                            partFile.delete()
                        }
                        registry.upsertModel(
                            LocalModelInfo(
                                id = modelId,
                                name = displayName,
                                filePath = finalFile.absolutePath,
                                sizeBytes = finalFile.length(),
                                quant = quant,
                                sourceUrl = downloadUrl,
                                isActive = registry.getActiveModel() == null
                            )
                        )
                        emit(DownloadProgress(modelId, safeName, finalFile.length(), finalFile.length(), isRunning = false, isComplete = true))
                    }
                }
                if (!shouldRetryFresh) break
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            emit(DownloadProgress(modelId, safeName, existingBytes, 0L, isRunning = false, error = t.message ?: "Download failed"))
        }
    }.flowOn(Dispatchers.IO)

    private fun resolveDisplayName(
        ctx: Context,
        uri: Uri,
        explicitDisplayName: String? = null,
        fallbackPrefix: String
    ): String {
        if (!explicitDisplayName.isNullOrBlank()) return explicitDisplayName.trim()
        val queried = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx)?.trim() else null
                } else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        val fromPath = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.trim()
        return fromPath?.takeIf { it.isNotBlank() } ?: "${fallbackPrefix}_${System.currentTimeMillis()}"
    }

    suspend fun importLocalGguf(uri: Uri, displayName: String? = null): Result<LocalModelInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ctx = context ?: error("Android Context required to import SAF URI")
                val fileName = resolveDisplayName(ctx, uri, displayName, fallbackPrefix = "imported")
                if (hasExplicitNonGgufExtension(fileName)) {
                    throw IllegalArgumentException(INVALID_GGUF_MESSAGE)
                }
                val withExt = if (hasGgufExtension(fileName)) fileName else "$fileName.gguf"
                val safeName = withExt.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val dest = File(modelsDir, safeName)
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    val header = readAndValidateGgufHeader(input).getOrThrow()
                    try {
                        FileOutputStream(dest).use { output ->
                            output.write(header)
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    } catch (t: Throwable) {
                        if (dest.exists()) dest.delete()
                        throw t
                    }
                } ?: error("Could not open selected file")

                val info = LocalModelInfo(
                    id = "local-${UUID.randomUUID().toString().take(8)}",
                    name = stripGgufExtension(safeName),
                    filePath = dest.absolutePath,
                    sizeBytes = dest.length(),
                    quant = inferQuant(safeName),
                    sourceUrl = "local-import",
                    isActive = registry.getActiveModel() == null
                )
                registry.upsertModel(info)
                info
            }
        }

    suspend fun importLocalLora(uri: Uri, displayName: String? = null): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ctx = context ?: error("Android Context required to import LoRA adapter")
                val rawName = resolveDisplayName(ctx, uri, displayName, fallbackPrefix = "lora")
                if (hasExplicitNonGgufExtension(rawName)) {
                    throw IllegalArgumentException(INVALID_GGUF_MESSAGE)
                }
                val lorasDir = File(modelsDir.parentFile ?: modelsDir, "loras").apply { mkdirs() }
                val withExt = if (hasGgufExtension(rawName)) rawName else "$rawName.gguf"
                val safeName = withExt.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val dest = File(lorasDir, safeName)
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    val header = readAndValidateGgufHeader(input).getOrThrow()
                    try {
                        FileOutputStream(dest).use { output ->
                            output.write(header)
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    } catch (t: Throwable) {
                        if (dest.exists()) dest.delete()
                        throw t
                    }
                } ?: error("Could not open selected LoRA file")
                dest
            }
        }

    fun deleteInstalledModel(model: LocalModelInfo) {
        val f = File(model.filePath)
        if (f.exists()) f.delete()
        if (LlamaCppBridge.loadedPath() == model.filePath) {
            LlamaCppBridge.unloadModel()
        }
        registry.deleteModel(model.id)
    }

    private fun checkFreeStorageError(neededBytes: Long): String? {
        if (neededBytes <= 0L) return null
        val availBytes = availableStorageBytes()
        if (availBytes <= 0L) return null
        val safetyMargin = if (neededBytes > 10L * 1024L * 1024L) 64L * 1024L * 1024L else 0L
        if (availBytes < neededBytes + safetyMargin) {
            val needMb = (neededBytes / (1024L * 1024L)).coerceAtLeast(1L)
            val availMb = availBytes / (1024L * 1024L)
            return "Not enough free storage: requires ~${needMb} MB, only ${availMb} MB available."
        }
        return null
    }

    companion object {
        private val SPLIT_GGUF_REGEX = Regex("-\\d{5}-of-\\d{5}(?=\\.gguf$|$)", RegexOption.IGNORE_CASE)
        private val GGUF_EXT_REGEX = Regex("(?i)\\.gguf$")
        private val GGUF_MAGIC_BYTES = byteArrayOf(0x47, 0x47, 0x55, 0x46) // "GGUF"
        const val INVALID_GGUF_MESSAGE = "Invalid model file: expected a .gguf file with a valid GGUF header"

        fun isSplitGgufShard(fileName: String): Boolean =
            SPLIT_GGUF_REGEX.containsMatchIn(fileName.substringAfterLast('/'))

        fun hasGgufExtension(fileName: String): Boolean =
            fileName.trim().endsWith(".gguf", ignoreCase = true)

        /**
         * Returns true only when [fileName] carries an explicit non-`.gguf` file extension
         * (e.g., `.apk`, `.txt`, `.bin`). Extensionless opaque SAF fallback IDs (e.g., `21511`)
         * return false so valid GGUF files are still verified by their 4-byte magic header.
         */
        fun hasExplicitNonGgufExtension(fileName: String): Boolean {
            val trimmed = fileName.trim().substringAfterLast('/')
            if (trimmed.isEmpty()) return false
            val dotIdx = trimmed.lastIndexOf('.')
            if (dotIdx <= 0 || dotIdx == trimmed.lastIndex) return false
            return !trimmed.endsWith(".gguf", ignoreCase = true)
        }

        fun hasGgufMagicHeader(bytes: ByteArray): Boolean =
            bytes.size >= 4 &&
                bytes[0] == GGUF_MAGIC_BYTES[0] &&
                bytes[1] == GGUF_MAGIC_BYTES[1] &&
                bytes[2] == GGUF_MAGIC_BYTES[2] &&
                bytes[3] == GGUF_MAGIC_BYTES[3]

        fun stripGgufExtension(fileName: String): String =
            fileName.replace(GGUF_EXT_REGEX, "")

        fun inferQuant(fileName: String): String {
            val match = Regex("(Q[2-8]_[A-Z0-9_]+|IQ[1-4]_[A-Z0-9_]+|F16|BF16)", RegexOption.IGNORE_CASE).find(fileName)
            return match?.value?.uppercase() ?: "GGUF"
        }

        /**
         * Reads up to 4 header bytes from [input] and verifies the GGUF magic header.
         * Returns the header bytes on success so callers can write them before copying the remainder.
         */
        fun readAndValidateGgufHeader(input: java.io.InputStream): Result<ByteArray> {
            val header = ByteArray(4)
            var totalRead = 0
            while (totalRead < 4) {
                val n = input.read(header, totalRead, 4 - totalRead)
                if (n == -1) break
                totalRead += n
            }
            if (totalRead < 4 || !hasGgufMagicHeader(header)) {
                return Result.failure(IllegalArgumentException(INVALID_GGUF_MESSAGE))
            }
            return Result.success(header)
        }

        /**
         * Computes the replacement [LlmConfig] when deleting [deletedModel], or returns null
         * when the current config does not reference the deleted model.
         */
        fun resolveConfigAfterModelDeletion(
            currentConfig: LlmConfig,
            deletedModel: LocalModelInfo,
            loadedGgufPath: String,
            availableCloudProfiles: List<SavedCloudProfile>
        ): LlmConfig? {
            if (currentConfig.providerType != ModelProviderType.LOCAL_GGUF) return null
            val wasLoaded = loadedGgufPath.isNotBlank() && loadedGgufPath == deletedModel.filePath
            val matchesActiveLocalName = loadedGgufPath.isBlank() &&
                currentConfig.modelName.equals(deletedModel.name, ignoreCase = true)
            if (!wasLoaded && !matchesActiveLocalName) return null

            val readyProfiles = availableCloudProfiles.filter { prof ->
                val preset = CloudProviderCatalog.byId(prof.presetId)
                prof.isReady(preset?.requiresApiKey ?: true)
            }
            val fallbackProfile = readyProfiles.firstOrNull { it.presetId != "custom" }
                ?: readyProfiles.firstOrNull {
                    it.presetId == "custom" &&
                        !it.baseUrl.contains("127.0.0.1") &&
                        !it.baseUrl.contains("localhost", ignoreCase = true) &&
                        !it.baseUrl.contains("10.0.2.2")
                }

            return if (fallbackProfile != null) {
                currentConfig.copy(
                    providerType = ModelProviderType.OPENAI_COMPATIBLE,
                    baseUrl = OpenAiCompatibleClient.normalizeBaseUrl(fallbackProfile.baseUrl),
                    apiKey = fallbackProfile.apiKey.trim(),
                    modelName = fallbackProfile.modelName.trim(),
                    contextLength = fallbackProfile.contextLength.coerceAtLeast(8192),
                    maxTokens = fallbackProfile.maxTokens.coerceAtLeast(1024),
                    activeCloudPresetId = fallbackProfile.presetId,
                    activeCloudProfileId = fallbackProfile.effectiveId()
                )
            } else {
                currentConfig.copy(
                    providerType = ModelProviderType.MOCK,
                    modelName = "mock-offline-agent",
                    contextLength = currentConfig.performancePreset.contextLength,
                    maxTokens = currentConfig.performancePreset.maxTokens,
                    activeCloudPresetId = "",
                    activeCloudProfileId = ""
                )
            }
        }
    }
}
