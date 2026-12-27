package com.localagent.app.core.github

import com.localagent.app.core.model.DownloadProgress
import com.localagent.app.core.model.GitHubApkAsset
import com.localagent.app.core.model.GitHubReleaseInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal sealed class CompanionSha256Lookup {
    data class Found(val url: String) : CompanionSha256Lookup()
    data object AbsentInRelease : CompanionSha256Lookup()
    data object Unknown : CompanionSha256Lookup()
}

internal class GitHubHttpException(val statusCode: Int, message: String) : RuntimeException(message)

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

    private fun buildApiUrl(
        pathSegments: List<String>,
        queryParams: Map<String, String> = emptyMap()
    ): HttpUrl {
        val builder = base.toHttpUrl().newBuilder()
        for (rawSeg in pathSegments) {
            val seg = rawSeg.trim()
            require(seg.isNotEmpty() && seg != "." && seg != "..") {
                "Invalid GitHub URL segment: '$rawSeg'"
            }
            builder.addPathSegment(seg)
        }
        for ((k, v) in queryParams) {
            builder.addQueryParameter(k, v)
        }
        return builder.build()
    }

    private fun newRequest(url: HttpUrl): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", USER_AGENT)
        val token = tokenProvider()?.trim()
        if (!token.isNullOrEmpty()) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder
    }

    private fun newAssetRequest(url: String, acceptHeader: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", acceptHeader)
            .header("User-Agent", USER_AGENT)
        if (isGitHubAuthHost(url)) {
            val token = tokenProvider()?.trim()
            if (!token.isNullOrEmpty()) {
                builder.header("Authorization", "Bearer $token")
            }
        }
        return builder
    }

    suspend fun getRepoInfo(owner: String, repo: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = buildApiUrl(listOf("repos", owner, repo))
            val req = newRequest(url).get().build()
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
                val pathParts = path.trimStart('/').trimEnd('/')
                    .split('/')
                    .filter { it.isNotEmpty() }
                val segments = buildList {
                    add("repos")
                    add(owner)
                    add(repo)
                    add("contents")
                    addAll(pathParts)
                }
                val query = if (!ref.isNullOrBlank()) mapOf("ref" to ref.trim()) else emptyMap()
                val url = buildApiUrl(segments, query)
                val req = newRequest(url).get().build()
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
            val url = buildApiUrl(
                listOf("search", "repositories"),
                mapOf("q" to query.trim(), "per_page" to limit.coerceIn(1, 20).toString())
            )
            val req = newRequest(url).get().build()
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
                val url = buildApiUrl(
                    listOf("repos", owner, repo, "issues"),
                    mapOf("state" to safeState, "per_page" to limit.coerceIn(1, 30).toString())
                )
                val req = newRequest(url).get().build()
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
                val url = buildApiUrl(
                    listOf("repos", owner, repo, "pulls"),
                    mapOf("state" to safeState, "per_page" to limit.coerceIn(1, 30).toString())
                )
                val req = newRequest(url).get().build()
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
                val url = buildApiUrl(listOf("repos", owner, repo, "issues"))
                val req = newRequest(url)
                    .post(payload.toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val respBody = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${respBody.take(240)}")
                    val obj = json.parseToJsonElement(respBody).jsonObject
                    val num = obj["number"]?.jsonPrimitive?.intOrNull ?: 0
                    val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    "Created issue #$num: $title ($htmlUrl)"
                }
            }
        }

    suspend fun getIssueOrPr(owner: String, repo: String, number: Int): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val issueUrl = buildApiUrl(listOf("repos", owner, repo, "issues", number.toString()))
                val issueObj = httpClient.newCall(newRequest(issueUrl).get().build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                    json.parseToJsonElement(body).jsonObject
                }
                val commentsUrl = buildApiUrl(
                    listOf("repos", owner, repo, "issues", number.toString(), "comments"),
                    mapOf("per_page" to "15")
                )
                val comments = runCatching {
                    httpClient.newCall(newRequest(commentsUrl).get().build()).execute().use { resp ->
                        if (!resp.isSuccessful) emptyList()
                        else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray.toList()
                    }
                }.getOrDefault(emptyList())

                val isPr = issueObj.containsKey("pull_request")
                val author = issueObj["user"]?.jsonObject?.get("login")?.jsonPrimitive?.contentOrNull ?: "unknown"
                val title = issueObj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val state = issueObj["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val bodyText = issueObj["body"]?.jsonPrimitive?.contentOrNull.orEmpty().take(6000)
                buildString {
                    appendLine("${if (isPr) "PR" else "Issue"} #$number [$state] $title")
                    appendLine("Author: @$author | URL: ${issueObj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()}")
                    appendLine()
                    appendLine(bodyText.ifBlank { "(empty description)" })
                    if (comments.isNotEmpty()) {
                        appendLine()
                        appendLine("--- Comments (${comments.size}) ---")
                        comments.forEach { elem ->
                            val c = elem.jsonObject
                            val who = c["user"]?.jsonObject?.get("login")?.jsonPrimitive?.contentOrNull ?: "user"
                            val txt = c["body"]?.jsonPrimitive?.contentOrNull.orEmpty().take(800)
                            appendLine("@$who: $txt")
                        }
                    }
                }.trimEnd()
            }
        }

    suspend fun getPrDiff(owner: String, repo: String, number: Int, maxChars: Int = 14_000): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = buildApiUrl(listOf("repos", owner, repo, "pulls", number.toString()))
                val req = newRequest(url)
                    .header("Accept", "application/vnd.github.v3.diff")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                    if (body.length > maxChars) {
                        body.take(maxChars) + "\n...[diff truncated at $maxChars chars]"
                    } else body
                }
            }
        }

    suspend fun searchCode(query: String, owner: String? = null, repo: String? = null, limit: Int = 10): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val scopedQuery = if (!owner.isNullOrBlank() && !repo.isNullOrBlank() && !query.contains("repo:")) {
                    "${query.trim()} repo:$owner/$repo"
                } else query.trim()
                val url = buildApiUrl(
                    listOf("search", "code"),
                    mapOf("q" to scopedQuery, "per_page" to limit.coerceIn(1, 20).toString())
                )
                val req = newRequest(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                    val items = json.parseToJsonElement(body).jsonObject["items"]?.jsonArray.orEmpty()
                    if (items.isEmpty()) return@use "No code matches for '$scopedQuery'."
                    items.joinToString("\n") { elem ->
                        val o = elem.jsonObject
                        val repoName = o["repository"]?.jsonObject?.get("full_name")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val path = o["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val html = o["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        "- $repoName/$path ($html)"
                    }
                }
            }
        }

    suspend fun addComment(owner: String, repo: String, number: Int, bodyText: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (tokenProvider().isNullOrBlank()) {
                    error("GitHub PAT required to post comments. Add one in Lab -> GitHub & App Updates.")
                }
                val payload = buildJsonObject { put("body", bodyText) }.toString()
                val url = buildApiUrl(listOf("repos", owner, repo, "issues", number.toString(), "comments"))
                val req = newRequest(url)
                    .post(payload.toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val respBody = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${respBody.take(240)}")
                    val obj = json.parseToJsonElement(respBody).jsonObject
                    val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    "Posted comment on #$number ($htmlUrl)"
                }
            }
        }

    suspend fun listCommits(owner: String, repo: String, ref: String? = null, limit: Int = 12): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val query = buildMap {
                    put("per_page", limit.coerceIn(1, 30).toString())
                    if (!ref.isNullOrBlank()) put("sha", ref.trim())
                }
                val url = buildApiUrl(listOf("repos", owner, repo, "commits"), query)
                val req = newRequest(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}: ${body.take(240)}")
                    val arr = json.parseToJsonElement(body).jsonArray
                    if (arr.isEmpty()) return@use "No commits found in $owner/$repo."
                    arr.joinToString("\n") { elem ->
                        val o = elem.jsonObject
                        val sha = o["sha"]?.jsonPrimitive?.contentOrNull.orEmpty().take(7)
                        val commit = o["commit"]?.jsonObject
                        val msg = commit?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty().lineSequence().firstOrNull().orEmpty()
                        val author = commit?.get("author")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: "unknown"
                        "- $sha $msg ($author)"
                    }
                }
            }
        }

    suspend fun getLatestRelease(owner: String, repo: String): Result<GitHubReleaseInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = buildApiUrl(listOf("repos", owner, repo, "releases", "latest"))
                val req = newRequest(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub release check HTTP ${resp.code}: ${body.take(200)}")
                    parseLatestReleaseJson(body)
                }
            }
        }

    /**
     * Downloads a small UTF-8 text release asset (such as a `.sha256` checksum file).
     * Never sends the GitHub PAT to hosts other than `api.github.com` or `github.com`.
     */
    suspend fun downloadTextAsset(url: String, maxBytes: Int = 16 * 1024): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = newAssetRequest(url, "text/plain, application/octet-stream").get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw GitHubHttpException(resp.code, "Checksum download HTTP ${resp.code}")
                    }
                    val body = resp.body ?: error("Empty checksum asset response")
                    val bytes = body.byteStream().use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        var total = 0
                        while (total < maxBytes) {
                            val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                            if (read == -1) break
                            out.write(buf, 0, read)
                            total += read
                        }
                        out.toByteArray()
                    }
                    String(bytes, Charsets.UTF_8)
                }
            }
        }

    fun downloadApk(url: String, destFile: File, releaseId: String): Flow<DownloadProgress> = flow {
        destFile.parentFile?.mkdirs()
        emit(DownloadProgress(releaseId, destFile.name, 0L, 0L, isRunning = true))
        var completed = false
        try {
            val req = newAssetRequest(url, "application/octet-stream").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    deletePartialFile(destFile)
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
                            currentCoroutineContext().ensureActive()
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
                        out.flush()
                        completed = true
                        emit(DownloadProgress(releaseId, destFile.name, downloaded, downloaded, isRunning = false, isComplete = true))
                    }
                }
            }
        } catch (ce: CancellationException) {
            if (!completed) deletePartialFile(destFile)
            throw ce
        } catch (t: Throwable) {
            if (!completed) deletePartialFile(destFile)
            emit(DownloadProgress(releaseId, destFile.name, 0L, 0L, isRunning = false, error = t.message ?: "APK download failed"))
        }
    }.flowOn(Dispatchers.IO)

    private fun deletePartialFile(file: File) {
        runCatching {
            if (file.exists()) file.delete()
        }
    }

    companion object {
        private const val USER_AGENT = "AI-Assistant-Local-Android"
        private val parseJson = Json { ignoreUnknownKeys = true }

        // Maps APK download URL -> CompanionSha256Lookup for releases parsed via parseLatestReleaseJson.
        private val companionSha256ByApkUrl = ConcurrentHashMap<String, CompanionSha256Lookup>()

        /**
         * Returns true ONLY for official GitHub hosts where sending the GitHub PAT is safe.
         */
        fun isGitHubAuthHost(url: String): Boolean {
            val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return false
            return host == "api.github.com" || host == "github.com"
        }

        internal fun lookupCompanionSha256(apkDownloadUrl: String): CompanionSha256Lookup =
            companionSha256ByApkUrl[apkDownloadUrl] ?: CompanionSha256Lookup.Unknown

        fun parseLatestReleaseJson(rawJson: String): GitHubReleaseInfo {
            val obj = parseJson.parseToJsonElement(rawJson).jsonObject
            val assets = obj["assets"]?.jsonArray.orEmpty()
            val apkAssets = mutableListOf<GitHubApkAsset>()
            val checksumAssets = mutableMapOf<String, String>() // lowercase name -> downloadUrl

            for (elem in assets) {
                val o = elem.jsonObject
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val url = o["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: continue
                val size = o["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val lower = name.lowercase()
                when {
                    lower.endsWith(".apk") -> {
                        apkAssets.add(GitHubApkAsset(name = name, downloadUrl = url, sizeBytes = size))
                    }
                    lower.endsWith(".sha256") ||
                        lower == "sha256sums" ||
                        lower == "sha256sums.txt" ||
                        lower == "checksums.txt" ||
                        lower == "checksums.sha256" -> {
                        checksumAssets[lower] = url
                    }
                }
            }

            if (companionSha256ByApkUrl.size > 128) {
                companionSha256ByApkUrl.clear()
            }
            val manifestChecksumUrl = checksumAssets["sha256sums"]
                ?: checksumAssets["sha256sums.txt"]
                ?: checksumAssets["checksums.sha256"]
                ?: checksumAssets["checksums.txt"]

            for (apk in apkAssets) {
                val exactCompanion = checksumAssets["${apk.name.lowercase()}.sha256"]
                val singleFallback = if (apkAssets.size == 1 && checksumAssets.size == 1) {
                    checksumAssets.values.firstOrNull()
                } else null
                val resolvedUrl = exactCompanion ?: manifestChecksumUrl ?: singleFallback
                companionSha256ByApkUrl[apk.downloadUrl] = if (resolvedUrl != null) {
                    CompanionSha256Lookup.Found(resolvedUrl)
                } else {
                    CompanionSha256Lookup.AbsentInRelease
                }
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
