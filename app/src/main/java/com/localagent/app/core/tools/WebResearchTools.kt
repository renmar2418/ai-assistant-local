package com.localagent.app.core.tools

import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.llm.LocalEmbedder
import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.rag.HybridRagEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String
)

/**
 * Context-engineered headless Web Search, Page Fetch & Deep Research engine:
 * 1. Extracts structured OpenGraph / Product `<meta>` tags and `application/ld+json` (prices, currency,
 *    availability, brand, ratings, specs) BEFORE stripping `<head>` and `<script>`.
 * 2. Prunes boilerplate (`<nav>`, `<footer>`, `<aside>`) and uses `LocalEmbedder` query-focused passage
 *    reranking so high-signal paragraphs (kept in document order) beat top-of-page nav menus.
 * 3. Sends realistic browser navigation headers, validates every HTTP redirect target against SSRF/egress
 *    rules, bounds response bodies to 2 MB, and safely falls back to `r.jina.ai` Markdown Reader ONLY on
 *    public non-secret URLs returning bot-WAF HTTP 403/418/429/503 (never on HTTP 401 or private/auth URLs).
 */
object WebResearchParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonLdRegex = Regex(
        """<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val metaTagRegex = Regex("""<meta\s+([^>]+)>""", RegexOption.IGNORE_CASE)
    private val attrRegex = Regex("""([a-zA-Z0-9_:-]+)\s*=\s*["']([^"']*)["']""")
    private val boilerplateBlockRegex = Regex(
        "<(script|style|noscript|svg|head|nav|footer|aside)[^>]*>.*?</\\1>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val titleRegex = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val htmlTagRegex = Regex("<[^>]+>")
    private val whitespaceRegex = Regex("[ \\t\\x0B\\f\\r]+")
    private val multiNewlineRegex = Regex("\\n{3,}")
    private val priceNumberRegex = Regex("(?:₱|\\$|€|£|¥|PHP|USD|EUR)\\s*[0-9][0-9,.]*|[0-9][0-9,]*\\s*(?:php|usd|pesos|g|kg|mm)", RegexOption.IGNORE_CASE)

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

    /**
     * Extracts structured facts (OpenGraph, Product price/currency meta tags, and JSON-LD Product/Offer/Article schemas)
     * BEFORE `<head>` and `<script>` are stripped from HTML.
     */
    fun extractStructuredMetadata(html: String): List<String> {
        val facts = LinkedHashSet<String>()

        // 1) OpenGraph & Product <meta> tags
        val metaMap = LinkedHashMap<String, String>()
        for (m in metaTagRegex.findAll(html.take(60_000))) {
            val attrs = attrRegex.findAll(m.groupValues[1]).associate {
                it.groupValues[1].lowercase() to decodeHtmlEntities(it.groupValues[2]).trim()
            }
            val key = (attrs["property"] ?: attrs["name"] ?: attrs["itemprop"]).orEmpty().lowercase()
            val content = attrs["content"].orEmpty()
            if (key.isNotBlank() && content.isNotBlank()) {
                metaMap[key] = content
            }
        }
        val priceAmt = metaMap["product:price:amount"] ?: metaMap["og:price:amount"] ?: metaMap["price"]
        val priceCur = metaMap["product:price:currency"] ?: metaMap["og:price:currency"] ?: metaMap["pricecurrency"]
        if (!priceAmt.isNullOrBlank()) {
            facts.add("Price: ${listOfNotNull(priceCur, priceAmt).joinToString(" ").trim()}")
        }
        metaMap["product:availability"]?.takeIf { it.isNotBlank() }?.let { facts.add("Availability: $it") }
        metaMap["product:brand"]?.takeIf { it.isNotBlank() }?.let { facts.add("Brand: $it") }
        (metaMap["og:description"] ?: metaMap["description"] ?: metaMap["twitter:description"])
            ?.takeIf { it.length >= 20 }
            ?.let { facts.add("Summary: ${it.take(260)}") }

        // 2) JSON-LD (<script type="application/ld+json">) Product / Offer / Article blocks
        for (m in jsonLdRegex.findAll(html)) {
            val rawJson = decodeHtmlEntities(m.groupValues[1]).trim()
            if (rawJson.isEmpty()) continue
            runCatching {
                val elem = json.parseToJsonElement(rawJson)
                collectJsonLdFacts(elem, facts)
            }
        }
        return facts.take(10)
    }

    private fun collectJsonLdFacts(elem: JsonElement, out: MutableSet<String>) {
        when (elem) {
            is JsonArray -> elem.forEach { collectJsonLdFacts(it, out) }
            is JsonObject -> {
                elem["@graph"]?.let { collectJsonLdFacts(it, out) }
                val type = elem["@type"]?.let {
                    when (it) {
                        is JsonPrimitive -> it.contentOrNull
                        is JsonArray -> it.firstOrNull()?.jsonPrimitive?.contentOrNull
                        else -> null
                    }
                }.orEmpty().lowercase()

                if (type.contains("product")) {
                    elem["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { out.add("Product: $it") }
                    val brand = elem["brand"]?.let { b ->
                        (b as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull ?: (b as? JsonPrimitive)?.contentOrNull
                    }
                    if (!brand.isNullOrBlank()) out.add("Brand: $brand")
                    elem["sku"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { out.add("SKU: $it") }
                    elem["description"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                        out.add("Product Info: ${stripHtml(it).take(240)}")
                    }
                    elem["offers"]?.let { collectJsonLdFacts(it, out) }
                    elem["aggregateRating"]?.let { r ->
                        val rv = (r as? JsonObject)?.get("ratingValue")?.jsonPrimitive?.contentOrNull
                        val rc = (r as? JsonObject)?.get("reviewCount")?.jsonPrimitive?.contentOrNull
                        if (!rv.isNullOrBlank()) out.add("Rating: $rv${if (!rc.isNullOrBlank()) " ($rc reviews)" else ""}")
                    }
                } else if (type.contains("offer")) {
                    val cur = elem["priceCurrency"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val price = elem["price"]?.jsonPrimitive?.contentOrNull
                    val low = elem["lowPrice"]?.jsonPrimitive?.contentOrNull
                    val high = elem["highPrice"]?.jsonPrimitive?.contentOrNull
                    val avail = elem["availability"]?.jsonPrimitive?.contentOrNull?.substringAfterLast('/')
                    val priceStr = when {
                        !price.isNullOrBlank() -> "$cur $price".trim()
                        !low.isNullOrBlank() && !high.isNullOrBlank() -> "$cur $low - $high".trim()
                        !low.isNullOrBlank() -> "$cur $low".trim()
                        else -> ""
                    }
                    if (priceStr.isNotBlank()) {
                        out.add("Offer Price: $priceStr${if (!avail.isNullOrBlank()) " ($avail)" else ""}")
                    }
                }
            }
            else -> Unit
        }
    }

    /**
     * Context-engineered HTML extraction:
     * 1. Pins JSON-LD & OpenGraph structured facts at the top.
     * 2. Removes nav/footer/script noise.
     * 3. Reranks passages against [focusQuery] via `LocalEmbedder` while preserving document order!
     */
    fun extractReadablePage(
        html: String,
        url: String,
        maxChars: Int = 6_000,
        focusQuery: String = ""
    ): String {
        val title = titleRegex.find(html)?.groupValues?.get(1)?.let { stripHtml(it) }.orEmpty()
        val structuredFacts = extractStructuredMetadata(html)
        val noBoilerplate = boilerplateBlockRegex.replace(html, " ")
        val withBreaks = noBoilerplate
            .replace(Regex("</?(p|div|br|li|h[1-6]|tr|section|article)[^>]*>", RegexOption.IGNORE_CASE), "\n")
        val plain = stripHtmlPreserveNewlines(withBreaks)
        val bodyText = selectRelevantPassages(plain, focusQuery, maxChars)

        return buildString {
            if (title.isNotBlank()) appendLine("TITLE: $title")
            appendLine("URL: $url")
            if (structuredFacts.isNotEmpty()) {
                appendLine("[STRUCTURED PAGE FACTS]")
                structuredFacts.forEach { appendLine("- $it") }
            }
            appendLine()
            if (bodyText.isNotBlank()) {
                append(bodyText)
            } else if (structuredFacts.isEmpty()) {
                append("(Page contained no readable static text.)")
            }
        }.trimEnd()
    }

    /**
     * Reranks text passages against [focusQuery] using `LocalEmbedder` cosine similarity
     * (+ numeric/currency bonus for price/spec queries) and reassembles top passages in original order.
     */
    fun selectRelevantPassages(text: String, focusQuery: String, maxChars: Int): String {
        val clean = text.trim()
        if (clean.length <= maxChars) return clean
        if (focusQuery.isBlank()) return clean.take(maxChars) + "\n...[truncated]"

        // Group lines into ~250-450 char passages
        val passages = mutableListOf<String>()
        val cur = StringBuilder()
        for (line in clean.lines()) {
            val t = line.trim()
            if (t.isEmpty() || isLikelyNoiseLine(t)) continue
            if (cur.length + t.length + 1 > 380 && cur.isNotEmpty()) {
                passages.add(cur.toString().trim())
                cur.clear()
            }
            if (cur.isNotEmpty()) cur.append('\n')
            cur.append(t)
        }
        if (cur.isNotEmpty()) passages.add(cur.toString().trim())
        if (passages.isEmpty()) return clean.take(maxChars)

        val qLower = focusQuery.lowercase()
        val wantsPriceOrSpec = listOf("price", "how much", "cost", "peso", "usd", "spec", "weight", "size", "mm").any { qLower.contains(it) }
        val qVec = LocalEmbedder.embed(focusQuery)

        val scored = passages.mapIndexed { idx, p ->
            var score = LocalEmbedder.cosineSimilarity(qVec, LocalEmbedder.embed(p))
            // Slight lead-paragraph bonus so title/intro context stays anchored
            if (idx == 0) score += 0.12
            if (wantsPriceOrSpec && priceNumberRegex.containsMatchIn(p)) score += 0.18
            idx to score
        }.sortedByDescending { it.second }

        val chosenIndices = mutableListOf<Int>()
        var used = 0
        for ((idx, _) in scored) {
            val len = passages[idx].length + 2
            if (used + len > maxChars && chosenIndices.isNotEmpty()) continue
            if (used + len > maxChars) break
            chosenIndices.add(idx)
            used += len
        }
        chosenIndices.sort()
        return chosenIndices.joinToString("\n\n") { passages[it] }
    }

    private fun isLikelyNoiseLine(line: String): Boolean {
        val lower = line.lowercase()
        if (line.length < 3) return true
        return lower in setOf("skip to content", "menu", "search", "cart", "login", "sign in", "cookie policy", "accept cookies")
    }

    fun hasInsufficientStaticBody(html: String): Boolean {
        val facts = extractStructuredMetadata(html)
        val noBoilerplate = boilerplateBlockRegex.replace(html, " ")
        val plain = stripHtml(noBoilerplate)
        return facts.isEmpty() && plain.length < 180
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
        .replace("&#8369;", "₱")
}

private const val MAX_WEB_RESPONSE_BYTES = 2 * 1024 * 1024
private const val MAX_WEB_REDIRECTS = 5
private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
private val WAF_FALLBACK_CODES = setOf(403, 418, 429, 503) // Never 401!
private val SENSITIVE_QUERY_KEYS = setOf(
    "token", "access_token", "refresh_token", "id_token", "auth", "authorization",
    "key", "api_key", "apikey", "secret", "password", "passwd", "pwd",
    "session", "session_id", "sessionid", "sid", "sig", "signature",
    "credential", "credentials", "bearer", "jwt", "oauth",
    "x-amz-credential", "x-amz-signature", "x-amz-security-token"
)

private class NoFallbackHttpException(message: String) : IllegalStateException(message)

internal fun hasSensitiveUrlCredentials(targetUrl: String): Boolean {
    val targetUri = runCatching { URI(targetUrl.trim()) }.getOrNull() ?: return true
    // Never send URLs containing credentials in userinfo (user:pass@host)
    if (!targetUri.rawUserInfo.isNullOrBlank()) return true

    // Never pass URLs carrying auth/token/key query parameters to fallback renderers
    val rawQuery = targetUri.rawQuery.orEmpty()
    if (rawQuery.isNotBlank()) {
        for (pair in rawQuery.split('&')) {
            val key = runCatching { URLDecoder.decode(pair.substringBefore('='), "UTF-8") }
                .getOrDefault(pair.substringBefore('='))
                .lowercase()
                .trim()
            if (key in SENSITIVE_QUERY_KEYS || key.endsWith("_token") || key.endsWith("_key") || key.endsWith("_secret")) {
                return true
            }
        }
    }
    return false
}

internal fun isEligibleForReaderFallback(targetUrl: String, jinaReaderBaseUrl: String): Boolean {
    if (jinaReaderBaseUrl.isBlank()) return false
    if (hasSensitiveUrlCredentials(targetUrl)) return false
    val targetUri = runCatching { URI(targetUrl.trim()) }.getOrNull() ?: return false
    val readerUri = runCatching { URI(jinaReaderBaseUrl.trim()) }.getOrNull() ?: return false

    val targetHost = targetUri.host?.lowercase().orEmpty()
    if (targetHost.isBlank()) return false

    val isPrivateTarget = GuardrailsEngine.isSsrfBlockedHost(targetHost) ||
        targetHost.endsWith(".local") ||
        targetHost.endsWith(".internal") ||
        targetHost.endsWith(".lan")
    if (isPrivateTarget) {
        // Only allow in JVM MockWebServer tests where the injected reader mock shares the exact same loopback host:port
        val readerHost = readerUri.host?.lowercase().orEmpty()
        val sameLoopbackMock = readerHost == targetHost &&
            readerUri.port == targetUri.port &&
            (readerHost == "localhost" || readerHost == "127.0.0.1" || readerHost == "::1")
        if (!sameLoopbackMock) return false
    }
    return true
}

private fun readResponseBodyBounded(resp: Response, maxBytes: Int = MAX_WEB_RESPONSE_BYTES): String {
    val body = resp.body ?: return ""
    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val out = ByteArrayOutputStream()
    body.byteStream().use { stream ->
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val remaining = maxBytes - total
            val n = stream.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
    }
    return out.toString(charset.name())
}

fun createWebResearchTools(
    browserController: BrowserController,
    ragEngine: HybridRagEngine? = null,
    httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    searchHtmlBaseUrl: String = "https://html.duckduckgo.com/html/",
    instantApiBaseUrl: String = "https://api.duckduckgo.com/",
    jinaReaderBaseUrl: String = "https://r.jina.ai",
    webViewSearchTemplates: List<String> = BrowserController.DEFAULT_WEBVIEW_SEARCH_TEMPLATES,
    webViewSettleMs: Long = 750L
): List<AgentTool> {
    val json = Json { ignoreUnknownKeys = true }
    val ua = PersistentWebViewHost.MOBILE_CHROME_UA

    // Share connection pool/dispatcher with caller's httpClient while strictly disabling automatic redirects
    val noRedirectClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    // Support injected loopback MockWebServer base URLs in unit tests without weakening production SSRF guards
    val injectedTestLoopbackAuthorities: Set<String> = listOf(
        searchHtmlBaseUrl to "https://html.duckduckgo.com/html/",
        instantApiBaseUrl to "https://api.duckduckgo.com/",
        jinaReaderBaseUrl to "https://r.jina.ai"
    ).mapNotNull { (actual, defaultVal) ->
        if (actual == defaultVal || actual.isBlank()) return@mapNotNull null
        val uri = runCatching { URI(actual) }.getOrNull() ?: return@mapNotNull null
        val host = uri.host?.lowercase().orEmpty()
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") "$host:${uri.port}" else null
    }.toSet()

    fun effectivePolicyForUrl(url: String, policy: PermissionPolicy, isRedirect: Boolean): PermissionPolicy {
        val uri = runCatching { URI(url.trim()) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val authority = if (uri != null) "$host:${uri.port}" else ""

        // Redirect targets NEVER inherit injected test loopback exemptions and ALWAYS enforce strict SSRF checks
        return if (!isRedirect &&
            policy.mode == PermissionMode.UNRESTRICTED &&
            authority.isNotEmpty() &&
            authority in injectedTestLoopbackAuthorities
        ) {
            policy.copy(allowedDomains = (policy.allowedDomains + host).distinct())
        } else {
            policy
        }
    }

    fun validateEgress(url: String, policy: PermissionPolicy, isRedirect: Boolean): Result<String> {
        val uri = runCatching { URI(url.trim()) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val effectivePolicy = effectivePolicyForUrl(url, policy, isRedirect)

        val check = GuardrailsEngine.checkEgressAllowed(url, effectivePolicy)
        if (check.isFailure) return check

        // Defense-in-depth: also enforce SSRF host check explicitly on every redirect hop
        if (isRedirect && GuardrailsEngine.isSsrfBlockedHost(host) && policy.allowedDomains.none { it.equals(host, ignoreCase = true) }) {
            return Result.failure(SecurityException("Blocked SSRF redirect target host: $host"))
        }
        return check
    }

    fun executeWithSafeRedirects(
        initialUrl: String,
        policy: PermissionPolicy,
        buildRequest: (String) -> Request
    ): Response {
        var currentUrl = validateEgress(initialUrl, policy, isRedirect = false).getOrThrow()
        var hops = 0
        while (true) {
            val req = buildRequest(currentUrl)
            val resp = noRedirectClient.newCall(req).execute()
            if (resp.code in REDIRECT_CODES) {
                val location = resp.header("Location")
                val resolved = if (!location.isNullOrBlank()) {
                    resp.request.url.resolve(location)?.toString()
                } else null
                resp.close()
                if (resolved.isNullOrBlank()) {
                    throw IllegalStateException("HTTP ${resp.code} redirect missing valid Location header")
                }
                hops++
                if (hops > MAX_WEB_REDIRECTS) {
                    throw IllegalStateException("Too many redirects (>$MAX_WEB_REDIRECTS) fetching $initialUrl")
                }
                currentUrl = validateEgress(resolved, policy, isRedirect = true).getOrThrow()
                continue
            }
            return resp
        }
    }

    fun Request.Builder.applyBrowserHeaders(): Request.Builder = this
        .header("User-Agent", ua)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Sec-Fetch-Dest", "document")
        .header("Sec-Fetch-Mode", "navigate")
        .header("Sec-Fetch-Site", "none")
        .header("Upgrade-Insecure-Requests", "1")

    suspend fun runSingleSearch(query: String, maxResults: Int, context: ToolExecutionContext): List<WebSearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val htmlUrl = "${searchHtmlBaseUrl.trimEnd('/')}/?q=$encoded"

        val hits = mutableListOf<WebSearchHit>()
        if (validateEgress(htmlUrl, context.policy, isRedirect = false).isSuccess) {
            runCatching {
                executeWithSafeRedirects(htmlUrl, context.policy) { target ->
                    Request.Builder().url(target).applyBrowserHeaders().get().build()
                }.use { resp ->
                    if (resp.isSuccessful) {
                        hits.addAll(WebResearchParser.parseDuckDuckGoHtml(readResponseBodyBounded(resp), maxResults))
                    }
                }
            }
        }
        if (hits.isEmpty()) {
            val apiUrl = "${instantApiBaseUrl.trimEnd('/')}/?q=$encoded&format=json&no_html=1&skip_disambig=1"
            if (validateEgress(apiUrl, context.policy, isRedirect = false).isSuccess) {
                runCatching {
                    executeWithSafeRedirects(apiUrl, context.policy) { target ->
                        Request.Builder().url(target).header("User-Agent", ua).get().build()
                    }.use { resp ->
                        if (resp.isSuccessful) {
                            val root = json.parseToJsonElement(readResponseBodyBounded(resp)).jsonObject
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
        }
        if (hits.isEmpty() && browserController.hasLiveDelegate()) {
            browserController.searchViaWebView(
                query = query,
                policy = context.policy,
                maxResults = maxResults,
                settleMs = webViewSettleMs,
                searchUrlTemplates = webViewSearchTemplates
            ).onSuccess { webViewHits ->
                hits.addAll(webViewHits)
            }
        }
        return hits
    }

    suspend fun fetchViaWebView(
        safeUrl: String,
        maxChars: Int,
        focusQuery: String,
        context: ToolExecutionContext
    ): Result<String> {
        if (!browserController.hasLiveDelegate()) {
            return Result.failure(IllegalStateException("Persistent WebView host is unavailable"))
        }
        if (hasSensitiveUrlCredentials(safeUrl)) {
            return Result.failure(NoFallbackHttpException("WebView fallback skipped for sensitive/authenticated URL"))
        }
        val effectivePolicy = effectivePolicyForUrl(safeUrl, context.policy, isRedirect = false)
        return browserController.renderPageForResearch(
            url = safeUrl,
            policy = effectivePolicy,
            maxChars = maxChars,
            focusQuery = focusQuery,
            settleMs = webViewSettleMs
        ).mapCatching { rendered ->
            val trimmed = rendered.trim()
            if (trimmed.isBlank() || trimmed.endsWith("(Page currently has no visible text.)")) {
                error("WebView rendered empty page body")
            }
            if (trimmed.contains("URL:")) {
                "$trimmed\n\n[Rendered via persistent Chromium WebView]"
            } else {
                "URL: $safeUrl (via Chromium WebView)\n\n$trimmed"
            }
        }
    }

    suspend fun fetchViaJinaReader(safeUrl: String, maxChars: Int, focusQuery: String, context: ToolExecutionContext): Result<String> {
        if (!isEligibleForReaderFallback(safeUrl, jinaReaderBaseUrl)) {
            return Result.failure(IllegalStateException("Reader fallback disallowed for private/authenticated URL"))
        }
        val readerUrl = "${jinaReaderBaseUrl.trimEnd('/')}/$safeUrl"
        validateEgress(readerUrl, context.policy, isRedirect = false).onFailure { return Result.failure(it) }
        return runCatching {
            executeWithSafeRedirects(readerUrl, context.policy) { target ->
                Request.Builder()
                    .url(target)
                    .header("User-Agent", ua)
                    .header("Accept", "text/plain")
                    .header("X-Return-Format", "markdown")
                    .get()
                    .build()
            }.use { resp ->
                if (!resp.isSuccessful) error("Reader fallback HTTP ${resp.code}")
                val md = readResponseBodyBounded(resp).trim()
                if (md.isBlank()) error("Reader fallback returned empty body")
                val focused = WebResearchParser.selectRelevantPassages(md, focusQuery, maxChars)
                "URL: $safeUrl (via Reader fallback)\n\n$focused"
            }
        }
    }

    suspend fun tryWebViewThenReaderFallback(
        safeUrl: String,
        maxChars: Int,
        focusQuery: String,
        context: ToolExecutionContext,
        reason: String
    ): Result<String> {
        if (hasSensitiveUrlCredentials(safeUrl)) {
            return Result.failure(NoFallbackHttpException("$reason (fallback skipped for sensitive/authenticated URL)"))
        }
        if (browserController.hasLiveDelegate()) {
            val webViewTry = fetchViaWebView(safeUrl, maxChars, focusQuery, context)
            if (webViewTry.isSuccess) return webViewTry
            val wvErr = webViewTry.exceptionOrNull()
            if (wvErr is SecurityException) {
                return Result.failure(wvErr)
            }
        }
        if (isEligibleForReaderFallback(safeUrl, jinaReaderBaseUrl)) {
            return fetchViaJinaReader(safeUrl, maxChars, focusQuery, context)
        }
        return Result.failure(NoFallbackHttpException("$reason (Reader fallback skipped for private/authenticated URL)"))
    }

    suspend fun fetchPageSmart(safeUrl: String, maxChars: Int, focusQuery: String, context: ToolExecutionContext): Result<String> {
        val sensitiveUrl = hasSensitiveUrlCredentials(safeUrl)
        val allowReaderFallback = isEligibleForReaderFallback(safeUrl, jinaReaderBaseUrl)
        val directResult = runCatching {
            executeWithSafeRedirects(safeUrl, context.policy) { target ->
                Request.Builder().url(target).applyBrowserHeaders().get().build()
            }.use { resp ->
                val code = resp.code
                if (code == 401) {
                    throw NoFallbackHttpException("HTTP 401 Unauthorized fetching $safeUrl (fallback disabled for authenticated resources)")
                }
                if (code in WAF_FALLBACK_CODES) {
                    return tryWebViewThenReaderFallback(
                        safeUrl = safeUrl,
                        maxChars = maxChars,
                        focusQuery = focusQuery,
                        context = context,
                        reason = "HTTP $code fetching $safeUrl"
                    )
                }
                if (!resp.isSuccessful) {
                    throw NoFallbackHttpException("HTTP $code fetching $safeUrl")
                }
                val body = readResponseBodyBounded(resp)
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("html") || body.trimStart().startsWith("<")) {
                    if (!sensitiveUrl && WebResearchParser.hasInsufficientStaticBody(body)) {
                        val fallbackTry = tryWebViewThenReaderFallback(
                            safeUrl = safeUrl,
                            maxChars = maxChars,
                            focusQuery = focusQuery,
                            context = context,
                            reason = "Insufficient static HTML body"
                        )
                        if (fallbackTry.isSuccess) return fallbackTry
                        if (fallbackTry.exceptionOrNull() is SecurityException) {
                            return fallbackTry
                        }
                    }
                    WebResearchParser.extractReadablePage(body, safeUrl, maxChars, focusQuery)
                } else {
                    "URL: $safeUrl\n\n${WebResearchParser.selectRelevantPassages(body, focusQuery, maxChars)}"
                }
            }
        }
        if (directResult.isSuccess) return directResult
        val err = directResult.exceptionOrNull()
        if (err is SecurityException || err is NoFallbackHttpException || sensitiveUrl) {
            return directResult
        }
        if (browserController.hasLiveDelegate() || allowReaderFallback) {
            val fallback = tryWebViewThenReaderFallback(
                safeUrl = safeUrl,
                maxChars = maxChars,
                focusQuery = focusQuery,
                context = context,
                reason = err?.message ?: "Direct fetch failed"
            )
            if (fallback.isSuccess) return fallback
            if (fallback.exceptionOrNull() is SecurityException) return fallback
        }
        return directResult
    }

    return listOf(
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "web_search",
                description = "Search the live web (supports single `query` or parallel `queries` array) with automatic persistent Chromium WebView fallback when static search returns empty, returning ranked titles, URLs, and snippets.",
                category = ToolCategory.BROWSER,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"queries":{"type":"array","items":{"type":"string"}},"maxResults":{"type":"integer"}}}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                withContext(Dispatchers.IO) {
                    val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                    val single = obj?.get("query")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val multi = obj?.get("queries")?.let { elem ->
                        runCatching { elem.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } } }.getOrDefault(emptyList())
                    }.orEmpty()
                    val allQueries = (if (multi.isNotEmpty()) multi else listOfNotNull(single.takeIf { it.isNotBlank() })).distinct().take(4)
                    if (allQueries.isEmpty()) return@withContext ToolResult(false, "", "Provide 'query' or 'queries'")
                    val maxResults = obj?.get("maxResults")?.jsonPrimitive?.intOrNull?.coerceIn(1, 10) ?: 6

                    val combined = coroutineScope {
                        allQueries.map { q -> async { runSingleSearch(q, maxResults, context) } }.awaitAll().flatten()
                    }.distinctBy { it.url }

                    val primaryQuery = allQueries.joinToString(" ")
                    val qVec = LocalEmbedder.embed(primaryQuery)
                    val ranked = combined
                        .sortedByDescending { LocalEmbedder.cosineSimilarity(qVec, LocalEmbedder.embed("${it.title} ${it.snippet}")) }
                        .take(maxResults + 2)

                    val encoded = URLEncoder.encode(allQueries.first(), "UTF-8")
                    browserController.recordExternalUrlVisited("https://duckduckgo.com/?q=$encoded", "Search: ${allQueries.first()}")

                    if (ranked.isEmpty()) {
                        ToolResult(true, "No web results returned for '${allQueries.joinToString(", ")}'.", untrustedContent = true)
                    } else {
                        val formatted = buildString {
                            appendLine("Web search results (${allQueries.joinToString(" | ")}):")
                            ranked.forEachIndexed { i, h ->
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
                description = "Fetch a webpage with JSON-LD price/metadata extraction, query-focused passage reranking, SSRF redirect protection, and automatic local Chromium WebView rendering fallback (then Reader fallback) on WAF-blocked (403/418/429/503) or JS-rendered SPA pages.",
                category = ToolCategory.BROWSER,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"url":{"type":"string"},"focusQuery":{"type":"string","description":"What facts/prices/specs to prioritize on the page"},"maxChars":{"type":"integer"}},"required":["url"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                withContext(Dispatchers.IO) {
                    val args = parseArgs(argumentsJson)
                    val url = args["url"].orEmpty().trim()
                    if (url.isBlank()) return@withContext ToolResult(false, "", "Missing required 'url'")
                    val focusQuery = args["focusQuery"].orEmpty().trim()
                    val maxChars = args["maxChars"]?.toIntOrNull()?.coerceIn(600, 14_000) ?: 5_000

                    val safeUrl = validateEgress(url, context.policy, isRedirect = false).getOrElse { err ->
                        return@withContext ToolResult(false, "", err.message)
                    }

                    fetchPageSmart(safeUrl, maxChars, focusQuery, context).fold(
                        onSuccess = { extracted ->
                            val title = extracted.lineSequence().firstOrNull()?.removePrefix("TITLE: ") ?: safeUrl
                            browserController.recordExternalUrlVisited(safeUrl, title)
                            ToolResult(success = true, output = extracted, untrustedContent = true)
                        },
                        onFailure = { err ->
                            ToolResult(false, "", "Failed fetching $safeUrl: ${err.message}")
                        }
                    )
                }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "deep_research",
                description = "High-speed compound research tool: runs multi-angle web searches AND concurrently fetches top pages (extracting JSON-LD prices/specs & reranked passages) in ONE call.",
                category = ToolCategory.BROWSER,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"topic":{"type":"string"},"queries":{"type":"array","items":{"type":"string"}},"maxPages":{"type":"integer"},"saveToRag":{"type":"boolean"}},"required":["topic"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                withContext(Dispatchers.IO) {
                    val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                        ?: return@withContext ToolResult(false, "", "Invalid JSON arguments")
                    val topic = obj["topic"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (topic.isBlank()) return@withContext ToolResult(false, "", "Missing required 'topic'")
                    val customQueries = obj["queries"]?.let { el ->
                        runCatching { el.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } } }.getOrDefault(emptyList())
                    }.orEmpty()
                    val queries = if (customQueries.isNotEmpty()) customQueries.take(3) else listOf(topic, "$topic specs price details")
                    val maxPages = obj["maxPages"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 4) ?: 2
                    val saveToRag = obj["saveToRag"]?.jsonPrimitive?.booleanOrNull == true

                    val allHits = coroutineScope {
                        queries.map { q -> async { runSingleSearch(q, 6, context) } }.awaitAll().flatten()
                    }.distinctBy { it.url }

                    if (allHits.isEmpty()) {
                        return@withContext ToolResult(true, "No web search hits found for '$topic'.", untrustedContent = true)
                    }

                    val topicVec = LocalEmbedder.embed(topic)
                    val rankedHits = allHits.sortedByDescending {
                        LocalEmbedder.cosineSimilarity(topicVec, LocalEmbedder.embed("${it.title} ${it.snippet}"))
                    }
                    val topToFetch = rankedHits.take(maxPages)

                    val fetchedPages = coroutineScope {
                        topToFetch.map { hit ->
                            async {
                                hit to fetchPageSmart(hit.url, maxChars = 2_400, focusQuery = topic, context = context).getOrNull()
                            }
                        }.awaitAll()
                    }

                    val dossier = buildString {
                        appendLine("# Deep Research Dossier: $topic")
                        appendLine("Queries executed: ${queries.joinToString(" | ")}")
                        appendLine()
                        appendLine("## Search Overview")
                        rankedHits.take(6).forEachIndexed { idx, h ->
                            appendLine("${idx + 1}. [${h.title}](${h.url}) — ${h.snippet}")
                        }
                        appendLine()
                        appendLine("## Extracted Page Evidence")
                        fetchedPages.forEachIndexed { idx, (hit, content) ->
                            appendLine("### Source ${idx + 1}: ${hit.title}")
                            if (!content.isNullOrBlank()) {
                                appendLine(content)
                            } else {
                                appendLine("URL: ${hit.url}\nSnippet: ${hit.snippet}")
                            }
                            appendLine()
                        }
                    }.trimEnd()

                    if (saveToRag && ragEngine != null) {
                        runCatching {
                            ragEngine.ingestText(
                                title = "Research: $topic",
                                content = dossier,
                                sourceUri = topToFetch.first().url
                            )
                        }
                    }
                    browserController.recordExternalUrlVisited(topToFetch.first().url, topToFetch.first().title)
                    ToolResult(success = true, output = dossier, untrustedContent = true)
                }
        }
    )
}
