package com.localagent.app.core.tools

import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String
)

/**
 * Real headless Web Search & Web Fetch tools powered by OkHttp so the agent can search the live web
 * and read pages directly from Chat without requiring a separate WebView tab to be open.
 */
object WebResearchParser {
    private val scriptStyleRegex = Regex("<(script|style|noscript|svg|head)[^>]*>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val titleRegex = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val htmlTagRegex = Regex("<[^>]+>")
    private val whitespaceRegex = Regex("[ \\t\\x0B\\f\\r]+")
    private val multiNewlineRegex = Regex("\\n{3,}")

    private val ddgResultLinkRegex = Regex(
        """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val ddgSnippetRegex = Regex(
        """<(?:a|div|span)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div|span)>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    fun parseDuckDuckGoHtml(html: String, maxResults: Int = 6): List<WebSearchHit> {
        val links = ddgResultLinkRegex.findAll(html).toList()
        val snippets = ddgSnippetRegex.findAll(html).map { stripHtml(it.groupValues[1]) }.toList()
        val hits = mutableListOf<WebSearchHit>()
        for ((idx, m) in links.withIndex()) {
            if (hits.size >= maxResults) break
            val rawHref = decodeHtmlEntities(m.groupValues[1])
            val cleanUrl = unwrapDuckDuckGoRedirect(rawHref)
            val title = stripHtml(m.groupValues[2])
            val snippet = snippets.getOrNull(idx).orEmpty()
            if (title.isNotBlank() && cleanUrl.startsWith("http")) {
                hits.add(WebSearchHit(title = title, url = cleanUrl, snippet = snippet))
            }
        }
        return hits
    }

    fun unwrapDuckDuckGoRedirect(href: String): String {
        val trimmed = href.trim()
        val uddgIdx = trimmed.indexOf("uddg=")
        if (uddgIdx >= 0) {
            val encoded = trimmed.substring(uddgIdx + 5).substringBefore('&')
            return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(trimmed)
        }
        return if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
    }

    fun extractReadablePage(html: String, url: String, maxChars: Int = 8_000): String {
        val title = titleRegex.find(html)?.groupValues?.get(1)?.let { stripHtml(it) }.orEmpty()
        val noScripts = scriptStyleRegex.replace(html, " ")
        val withBreaks = noScripts
            .replace(Regex("</?(p|div|br|li|h[1-6]|tr|section|article)[^>]*>", RegexOption.IGNORE_CASE), "\n")
        val plain = stripHtmlPreserveNewlines(withBreaks)
        val clipped = if (plain.length > maxChars) plain.take(maxChars) + "\n...[truncated]" else plain
        return buildString {
            if (title.isNotBlank()) appendLine("TITLE: $title")
            appendLine("URL: $url")
            appendLine()
            append(clipped.ifBlank { "(Page contained no readable static text; open in Live Browser if JS-rendered.)" })
        }.trimEnd()
    }

    fun stripHtml(input: String): String =
        decodeHtmlEntities(htmlTagRegex.replace(input, " "))
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun stripHtmlPreserveNewlines(input: String): String {
        val noTags = decodeHtmlEntities(htmlTagRegex.replace(input, " "))
        val lines = noTags.lines().map { whitespaceRegex.replace(it, " ").trim() }.filter { it.isNotEmpty() }
        return multiNewlineRegex.replace(lines.joinToString("\n"), "\n\n").trim()
    }

    fun decodeHtmlEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")
        .replace("&#x27;", "'")
        .replace("&#x2F;", "/")
}

fun createWebResearchTools(
    browserController: BrowserController,
    httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
    searchHtmlBaseUrl: String = "https://html.duckduckgo.com/html/",
    instantApiBaseUrl: String = "https://api.duckduckgo.com/"
): List<AgentTool> {
    val json = Json { ignoreUnknownKeys = true }
    val ua = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    return listOf(
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "web_search",
                description = "Search the live web (DuckDuckGo) and return top titles, URLs, and snippets directly in chat. Use this for general info, products, docs, news, or unfamiliar terms.",
                category = ToolCategory.BROWSER,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"maxResults":{"type":"integer"}},"required":["query"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                withContext(Dispatchers.IO) {
                    val args = parseArgs(argumentsJson)
                    val query = args["query"].orEmpty().trim()
                    if (query.isBlank()) return@withContext ToolResult(false, "", "Missing required 'query'")
                    val maxResults = args["maxResults"]?.toIntOrNull()?.coerceIn(1, 10) ?: 6
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    val htmlUrl = "${searchHtmlBaseUrl.trimEnd('/')}/?q=$encoded"

                    browserController.checkEgressAllowed(htmlUrl, context.policy).onFailure { err ->
                        return@withContext ToolResult(false, "", err.message)
                    }

                    val hits = mutableListOf<WebSearchHit>()
                    runCatching {
                        val req = Request.Builder()
                            .url(htmlUrl)
                            .header("User-Agent", ua)
                            .header("Accept-Language", "en-US,en;q=0.9")
                            .get()
                            .build()
                        httpClient.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val body = resp.body?.string().orEmpty()
                                hits.addAll(WebResearchParser.parseDuckDuckGoHtml(body, maxResults))
                            }
                        }
                    }

                    // Fallback to DuckDuckGo Instant Answer JSON API if HTML returned 0 hits
                    if (hits.isEmpty()) {
                        runCatching {
                            val apiUrl = "${instantApiBaseUrl.trimEnd('/')}/?q=$encoded&format=json&no_html=1&skip_disambig=1"
                            val req = Request.Builder().url(apiUrl).header("User-Agent", ua).get().build()
                            httpClient.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                                    val abs = root["AbstractText"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    val absUrl = root["AbstractURL"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    val heading = root["Heading"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    if (abs.isNotBlank()) {
                                        hits.add(WebSearchHit(heading.ifBlank { query }, absUrl.ifBlank { "https://duckduckgo.com/?q=$encoded" }, abs))
                                    }
                                    root["RelatedTopics"]?.jsonArray?.take(maxResults)?.forEach { elem ->
                                        val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@forEach
                                        val text = obj["Text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                        val firstUrl = obj["FirstURL"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                        if (text.isNotBlank() && firstUrl.startsWith("http") && hits.size < maxResults) {
                                            hits.add(WebSearchHit(text.substringBefore(" - ").take(80), firstUrl, text))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Sync search URL to browserController so tapping "Open Browser" shows the live page!
                    browserController.onPageFinished("https://duckduckgo.com/?q=$encoded", "Search: $query")

                    if (hits.isEmpty()) {
                        ToolResult(
                            success = true,
                            output = "No web results returned for '$query'.",
                            untrustedContent = true
                        )
                    } else {
                        val formatted = buildString {
                            appendLine("Web search results for \"$query\":")
                            hits.forEachIndexed { i, h ->
                                appendLine("${i + 1}. ${h.title}")
                                appendLine("   URL: ${h.url}")
                                if (h.snippet.isNotBlank()) appendLine("   ${h.snippet}")
                            }
                        }.trimEnd()
                        ToolResult(success = true, output = formatted, untrustedContent = true)
                    }
                }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "web_fetch",
                description = "Fetch a webpage over HTTP and extract its clean readable text directly inside chat (faster than opening WebView).",
                category = ToolCategory.BROWSER,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"url":{"type":"string"},"maxChars":{"type":"integer"}},"required":["url"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                withContext(Dispatchers.IO) {
                    val args = parseArgs(argumentsJson)
                    val url = args["url"].orEmpty().trim()
                    if (url.isBlank()) return@withContext ToolResult(false, "", "Missing required 'url'")
                    val maxChars = args["maxChars"]?.toIntOrNull()?.coerceIn(500, 14_000) ?: 6_000

                    val safeUrl = browserController.checkEgressAllowed(url, context.policy).getOrElse { err ->
                        return@withContext ToolResult(false, "", err.message)
                    }

                    runCatching {
                        val req = Request.Builder()
                            .url(safeUrl)
                            .header("User-Agent", ua)
                            .header("Accept", "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.8")
                            .get()
                            .build()
                        httpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                return@withContext ToolResult(false, "", "HTTP ${resp.code} fetching $safeUrl")
                            }
                            val body = resp.body?.string().orEmpty()
                            val ct = resp.header("Content-Type").orEmpty().lowercase()
                            val extracted = if (ct.contains("html") || body.trimStart().startsWith("<")) {
                                WebResearchParser.extractReadablePage(body, safeUrl, maxChars)
                            } else {
                                "URL: $safeUrl\n\n${body.take(maxChars)}"
                            }
                            browserController.onPageFinished(safeUrl, extracted.lineSequence().firstOrNull()?.removePrefix("TITLE: ") ?: safeUrl)
                            ToolResult(success = true, output = extracted, untrustedContent = true)
                        }
                    }.getOrElse { err ->
                        ToolResult(false, "", "Failed fetching $safeUrl: ${err.message}")
                    }
                }
        }
    )
}
