package com.localagent.app.core.github

import com.localagent.app.core.model.DownloadProgress
import com.localagent.app.core.model.GitHubApkAsset
import com.localagent.app.core.model.GitHubReleaseInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Lightweight GitHub REST API client powered by OkHttp.
 * Supports unauthenticated public access and optional Personal Access Token (PAT).
 */
class GitHubClient(
    private val tokenProvider: () -> String? = { null },
    private val apiBaseUrl: String = "https://api.github.com",
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val base = apiBaseUrl.trimEnd('/')

    private fun newRequest(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "AI-Assistant-Local-Android")
        val token = tokenProvider()?.trim()
        if (!token.isNullOrEmpty()) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder
    }

    suspend fun getRepoInfo(owner: String, repo: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = newRequest("$base/repos/$owner/$repo").get().build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                val obj = json.parseToJsonElement(body).jsonObject
                buildString {
                    appendLine("Repo: ${obj["full_name"]?.jsonPrimitive?.contentOrNull}")
                    appendLine("Description: ${obj["description"]?.jsonPrimitive?.contentOrNull ?: "(none)"}")
                    appendLine("Default branch: ${obj["default_branch"]?.jsonPrimitive?.contentOrNull}")
                    appendLine("Stars: ${obj["stargazers_count"]?.jsonPrimitive?.intOrNull ?: 0} | Forks: ${obj["forks_count"]?.jsonPrimitive?.intOrNull ?: 0} | Open issues: ${obj["open_issues_count"]?.jsonPrimitive?.intOrNull ?: 0}")
                    appendLine("Language: ${obj["language"]?.jsonPrimitive?.contentOrNull ?: "Unknown"}")
                    appendLine("URL: ${obj["html_url"]?.jsonPrimitive?.contentOrNull}")
                }.trimEnd()
            }
        }
    }

    suspend fun readFile(owner: String, repo: String, path: String, ref: String? = null): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanPath = path.trimStart('/')
                val refQuery = if (!ref.isNullOrBlank()) "?ref=${URLEncoder.encode(ref, "UTF-8")}" else ""
                val req = newRequest("$base/repos/$owner/$repo/contents/$cleanPath$refQuery").get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                    val elem = json.parseToJsonElement(body)
                    if (elem is JsonArray) {
                        return@use elem.joinToString("\n") {
                            val o = it.jsonObject
                            val type = o["type"]?.jsonPrimitive?.contentOrNull ?: "file"
                            val p = o["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            "[$type] $p"
                        }
                    }
                    val obj = elem.jsonObject
                    val encoding = obj["encoding"]?.jsonPrimitive?.contentOrNull
                    val content = obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (encoding.equals("base64", ignoreCase = true)) {
                        val decoded = Base64.getMimeDecoder().decode(content)
                        String(decoded, Charsets.UTF_8).take(14_000)
                    } else {
                        content.take(14_000)
                    }
                }
            }
        }

    suspend fun searchRepos(query: String, limit: Int = 8): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val req = newRequest("$base/search/repositories?q=$encoded&per_page=${limit.coerceIn(1, 20)}")
                .get().build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                val items = json.parseToJsonElement(body).jsonObject["items"]?.jsonArray.orEmpty()
                if (items.isEmpty()) return@use "No repositories found for '$query'."
                items.joinToString("\n") { item ->
                    val o = item.jsonObject
                    val name = o["full_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val stars = o["stargazers_count"]?.jsonPrimitive?.intOrNull ?: 0
                    val desc = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty().take(100)
                    "- $name (★$stars): $desc"
                }
            }
        }
    }

    suspend fun listIssues(owner: String, repo: String, state: String = "open", limit: Int = 10): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val safeState = if (state in setOf("open", "closed", "all")) state else "open"
                val req = newRequest("$base/repos/$owner/$repo/issues?state=$safeState&per_page=${limit.coerceIn(1, 30)}")
                    .get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                    val arr = json.parseToJsonElement(body).jsonArray
                        .filter { !it.jsonObject.containsKey("pull_request") }
                    if (arr.isEmpty()) return@use "No $safeState issues in $owner/$repo."
                    arr.joinToString("\n") { elem ->
                        val o = elem.jsonObject
                        val num = o["number"]?.jsonPrimitive?.intOrNull ?: 0
                        val st = o["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        "#$num [$st] $title"
                    }
                }
            }
        }

    suspend fun listPullRequests(owner: String, repo: String, state: String = "open", limit: Int = 10): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val safeState = if (state in setOf("open", "closed", "all")) state else "open"
                val req = newRequest("$base/repos/$owner/$repo/pulls?state=$safeState&per_page=${limit.coerceIn(1, 30)}")
                    .get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                    val arr = json.parseToJsonElement(body).jsonArray
                    if (arr.isEmpty()) return@use "No $safeState pull requests in $owner/$repo."
                    arr.joinToString("\n") { elem ->
                        val o = elem.jsonObject
                        val num = o["number"]?.jsonPrimitive?.intOrNull ?: 0
                        val st = o["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        "PR #$num [$st] $title"
                    }
                }
            }
        }

    suspend fun createIssue(owner: String, repo: String, title: String, bodyText: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (tokenProvider().isNullOrBlank()) {
                    error("GitHub PAT required to create issues. Add one in Lab -> GitHub & App Updates.")
                }
                val payload = buildJsonObject {
                    put("title", title)
                    put("body", bodyText)
                }.toString()
                val req = newRequest("$base/repos/$owner/$repo/issues")
                    .post(payload.toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val respBody = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${respBody.take(240)}")
                    val obj = json.parseToJsonElement(respBody).jsonObject
                    val num = obj["number"]?.jsonPrimitive?.intOrNull ?: 0
                    val url = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    "Created issue #$num: $title ($url)"
                }
            }
        }

    suspend fun getLatestRelease(owner: String, repo: String): Result<GitHubReleaseInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = newRequest("$base/repos/$owner/$repo/releases/latest").get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub release check HTTP ${resp.code}: ${body.take(200)}")
                    parseLatestReleaseJson(body)
                }
            }
        }

    fun downloadApk(url: String, destFile: File, releaseId: String): Flow<DownloadProgress> = flow {
        destFile.parentFile?.mkdirs()
        emit(DownloadProgress(releaseId, destFile.name, 0L, 0L, isRunning = true))
        try {
            val req = newRequest(url).header("Accept", "application/octet-stream").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    emit(DownloadProgress(releaseId, destFile.name, 0L, 0L, isRunning = false, error = "HTTP ${resp.code}"))
                    return@flow
                }
                val body = resp.body ?: error("Empty APK response")
                val total = body.contentLength().coerceAtLeast(0L)
                FileOutputStream(destFile, false).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var downloaded = 0L
                        var lastEmit = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            out.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit > 200L) {
                                lastEmit = now
                                emit(DownloadProgress(releaseId, destFile.name, downloaded, total, isRunning = true))
                            }
                        }
                        emit(DownloadProgress(releaseId, destFile.name, downloaded, downloaded, isRunning = false, isComplete = true))
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            emit(DownloadProgress(releaseId, destFile.name, 0L, 0L, isRunning = false, error = t.message ?: "APK download failed"))
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private val parseJson = Json { ignoreUnknownKeys = true }

        fun parseLatestReleaseJson(rawJson: String): GitHubReleaseInfo {
            val obj = parseJson.parseToJsonElement(rawJson).jsonObject
            val assets = obj["assets"]?.jsonArray.orEmpty()
            val apkAssets = assets.mapNotNull { elem ->
                val o = elem.jsonObject
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!name.endsWith(".apk", ignoreCase = true)) return@mapNotNull null
                val url = o["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val size = o["size"]?.jsonPrimitive?.longOrNull ?: 0L
                GitHubApkAsset(name = name, downloadUrl = url, sizeBytes = size)
            }
            val preferred = AppUpdater.selectBestApkAsset(apkAssets, listOf("arm64-v8a"))
                ?: apkAssets.firstOrNull()

            return GitHubReleaseInfo(
                tagName = obj["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                body = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                apkAssetName = preferred?.name,
                apkDownloadUrl = preferred?.downloadUrl,
                apkSizeBytes = preferred?.sizeBytes ?: 0L,
                apkAssets = apkAssets,
                publishedAt = obj["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
        }
    }
}
