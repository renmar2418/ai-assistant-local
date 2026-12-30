package com.localagent.app.core.tools

import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLEncoder

data class PickedBrowserElement(
    val tag: String,
    val selector: String,
    val text: String,
    val ariaLabel: String = "",
    val htmlSnippet: String = "",
    val pageUrl: String = ""
)

enum class BrowserInterventionKind {
    CAPTCHA,
    AUTH_WALL,
    SIGNUP_BLOCK
}

enum class BrowserNavigationSource {
    MANUAL,
    AGENT
}

data class BrowserInterventionDetail(
    val kind: BrowserInterventionKind,
    val toolReason: String
)

data class BrowserUiState(
    val currentUrl: String = "https://example.com",
    val title: String = "Built-in Browser",
    val isLoading: Boolean = false,
    val agentStatusBanner: String? = null,
    val lastExtractedText: String = "",
    val needsHumanIntervention: Boolean = false,
    val humanInterventionReason: String? = null,
    val humanInterventionKind: BrowserInterventionKind? = null,
    val isAgentInitiatedHandoff: Boolean = false,
    val lastBlockedNavigation: String? = null,
    val pickerActive: Boolean = false,
    val pickedElement: PickedBrowserElement? = null
)

interface BrowserBridgeDelegate {
    fun loadUrl(url: String)
    suspend fun evaluateJs(script: String): String
    fun goBack()
    fun reload()
    suspend fun captureScreenshot(): ByteArray? = null
    fun setDesktopMode(enabled: Boolean, reloadIfChanged: Boolean = false) {}
}

/**
 * Reactive controller linking the persistent host-owned Chromium [WebView] (or test delegate)
 * to the agent's browser automation tools and WebView-backed research fallback.
 *
 * All WebView-mutating and page-reading operations are serialized via [webViewMutex] so
 * concurrent `web_fetch`, `deep_research`, and `browser_*` calls never clobber each other.
 */
class BrowserController {
    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private val webViewMutex = Mutex()

    @Volatile
    var delegate: BrowserBridgeDelegate? = null

    @Volatile
    var policyProvider: () -> PermissionPolicy = { PermissionPolicy() }

    @Volatile
    private var pendingPageLoad: CompletableDeferred<Unit>? = null

    @Volatile
    private var activeAgentNavigation: Boolean = false

    @Volatile
    private var dismissedInterventionUrl: String? = null

    fun hasLiveDelegate(): Boolean = delegate != null

    /**
     * Antigravity v2.42.0 Built-in Browser Element Picker (`Add to Chat`):
     * Injects a lightweight click-capture highlight overlay that stores the tapped element
     * on `window.__laPickedElement` without modifying page state permanently.
     */
    suspend fun setElementPickerActive(active: Boolean) {
        _uiState.update { it.copy(pickerActive = active, pickedElement = if (!active) null else it.pickedElement) }
        val d = delegate ?: return
        val script = if (active) {
            """
            (function(){
              if(window.__laPickerInstalled){window.__laPickerActive=true;return 'ON';}
              window.__laPickerInstalled=true;
              window.__laPickerActive=true;
              window.__laPickedElement=null;
              var prevEl=null;
              var prevOutline='';
              function buildSel(el){
                if(!el) return '';
                if(el.id) return '#'+el.id;
                var cls=(el.className&&typeof el.className==='string')?el.className.trim().split(/\s+/).slice(0,2).join('.'):'';
                return el.tagName.toLowerCase()+(cls?'.'+cls:'');
              }
              document.addEventListener('click', function(ev){
                if(!window.__laPickerActive) return;
                ev.preventDefault();
                ev.stopPropagation();
                var el=ev.target;
                if(prevEl){try{prevEl.style.outline=prevOutline;}catch(e){}}
                prevEl=el;
                prevOutline=el.style.outline||'';
                try{el.style.outline='2px solid #3B82F6';}catch(e){}
                window.__laPickedElement={
                  tag:(el.tagName||'').toLowerCase(),
                  selector:buildSel(el),
                  text:((el.innerText||el.textContent||'').trim()).slice(0,500),
                  ariaLabel:el.getAttribute?((el.getAttribute('aria-label')||el.getAttribute('placeholder')||'')+''):'',
                  htmlSnippet:(el.outerHTML||'').slice(0,700),
                  pageUrl:location.href
                };
              }, true);
              return 'ON';
            })();
            """.trimIndent()
        } else {
            "(function(){ window.__laPickerActive=false; window.__laPickedElement=null; return 'OFF'; })();"
        }
        runCatching { d.evaluateJs(script) }
    }

    suspend fun pollPickedElement(): PickedBrowserElement? {
        val d = delegate ?: return null
        val raw = runCatching {
            d.evaluateJs("(function(){ var x=window.__laPickedElement; window.__laPickedElement=null; return x ? JSON.stringify(x) : ''; })();")
        }.getOrNull().orEmpty()
        val parsed = parsePickedElementPayload(raw) ?: return null
        _uiState.update { it.copy(pickedElement = parsed, pickerActive = false) }
        runCatching { d.evaluateJs("(function(){ window.__laPickerActive=false; return 'OFF'; })();") }
        return parsed
    }

    fun clearPickedElement() {
        _uiState.update { it.copy(pickedElement = null, pickerActive = false) }
    }

    fun parsePickedElementPayload(rawJsResult: String): PickedBrowserElement? {
        val unwrapped = unwrapJsString(rawJsResult).trim()
        if (unwrapped.isBlank() || unwrapped == "null") return null
        val obj = runCatching { Json.parseToJsonElement(unwrapped).jsonObject }.getOrNull() ?: return null
        val tag = obj["tag"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val selector = obj["selector"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (tag.isBlank() && selector.isBlank()) return null
        return PickedBrowserElement(
            tag = tag,
            selector = selector,
            text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            ariaLabel = obj["ariaLabel"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            htmlSnippet = obj["htmlSnippet"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            pageUrl = obj["pageUrl"]?.jsonPrimitive?.contentOrNull ?: _uiState.value.currentUrl
        )
    }

    fun formatPickedElementContext(el: PickedBrowserElement): String = buildString {
        appendLine("Picked Browser Element (`<${el.tag}>` · `${el.selector}`)")
        if (el.pageUrl.isNotBlank()) appendLine("URL: ${el.pageUrl}")
        if (el.ariaLabel.isNotBlank()) appendLine("ARIA/Label: ${el.ariaLabel}")
        if (el.text.isNotBlank()) appendLine("Visible Text: ${el.text.take(400)}")
        if (el.htmlSnippet.isNotBlank()) appendLine("HTML: ${el.htmlSnippet.take(500)}")
    }.trim()

    private fun unwrapJsString(raw: String): String {
        val t = raw.trim()
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return runCatching { Json.parseToJsonElement(t).jsonPrimitive.content }.getOrDefault(t.trim('"'))
        }
        return t
    }

    fun onPageStarted(url: String) {
        if (url.isNotBlank() && url != dismissedInterventionUrl) {
            dismissedInterventionUrl = null
        }
        _uiState.update { it.copy(currentUrl = url, isLoading = true, lastBlockedNavigation = null) }
    }

    fun onTitleChanged(title: String) {
        if (title.isNotBlank()) {
            _uiState.update { it.copy(title = title) }
        }
    }

    fun onPageFinished(url: String, title: String) {
        val effectiveUrl = url.ifBlank { _uiState.value.currentUrl }
        val detected = detectHumanInterventionDetail(
            url = effectiveUrl,
            title = title,
            bodyText = "",
            hasPasswordInput = false
        )
        val suppressed = detected != null && effectiveUrl.isNotBlank() && effectiveUrl == dismissedInterventionUrl
        if (detected == null) {
            dismissedInterventionUrl = null
        }
        _uiState.update { cur ->
            when {
                detected != null && !suppressed -> {
                    val agentHandoff = activeAgentNavigation || cur.isAgentInitiatedHandoff
                    cur.copy(
                        currentUrl = effectiveUrl,
                        title = title.ifBlank { cur.title },
                        isLoading = false,
                        needsHumanIntervention = true,
                        humanInterventionReason = detected.toolReason,
                        humanInterventionKind = detected.kind,
                        isAgentInitiatedHandoff = agentHandoff,
                        agentStatusBanner = if (agentHandoff) {
                            detected.toolReason
                        } else {
                            cur.agentStatusBanner?.takeUnless { it == cur.humanInterventionReason }
                        }
                    )
                }
                detected == null -> {
                    cur.copy(
                        currentUrl = effectiveUrl,
                        title = title.ifBlank { cur.title },
                        isLoading = false,
                        needsHumanIntervention = false,
                        humanInterventionReason = null,
                        humanInterventionKind = null,
                        isAgentInitiatedHandoff = false,
                        agentStatusBanner = cur.agentStatusBanner?.takeUnless { it == cur.humanInterventionReason }
                    )
                }
                else -> {
                    cur.copy(
                        currentUrl = effectiveUrl,
                        title = title.ifBlank { cur.title },
                        isLoading = false
                    )
                }
            }
        }
        pendingPageLoad?.complete(Unit)
    }

    fun onPageLoadError(url: String, description: String) {
        _uiState.update { cur ->
            cur.copy(
                isLoading = false,
                agentStatusBanner = "Page error (${description.take(80)})"
            )
        }
        pendingPageLoad?.complete(Unit)
    }

    /**
     * Host-level main-frame navigation & redirect security check invoked by
     * `WebViewClient.shouldOverrideUrlLoading` and `shouldInterceptRequest`.
     * Returns `null` when allowed, or a non-null rejection reason when blocked.
     */
    fun shouldBlockNavigation(url: String, policy: PermissionPolicy = policyProvider()): String? {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return "Empty navigation URL"
        val check = GuardrailsEngine.checkEgressAllowed(trimmed, policy)
        if (check.isFailure) {
            val reason = check.exceptionOrNull()?.message ?: "Navigation blocked by permission policy"
            onNavigationBlocked(trimmed, reason)
            return reason
        }
        return null
    }

    /**
     * Host-level subresource security check invoked by `WebViewClient.shouldInterceptRequest`
     * for non-main-frame requests: allows benign `data:`/`blob:` URIs and public CDN assets
     * while blocking non-HTTP(S) schemes, [PermissionPolicy.blockedDomains], and SSRF targets
     * unless explicitly allowlisted in [PermissionPolicy.allowedDomains].
     */
    fun shouldBlockSubresource(url: String, policy: PermissionPolicy = policyProvider()): String? {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("data:") || lower.startsWith("blob:")) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return "Malformed subresource URL"
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return "Blocked non-HTTP(S) subresource scheme: $scheme"
        }
        val host = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.').orEmpty()
        if (host.isBlank()) return "Invalid subresource host"

        if (policy.blockedDomains.any { dom ->
                val norm = dom.trim().lowercase().trimEnd('.')
                norm.isNotEmpty() && (host == norm || host.endsWith(".$norm"))
            }
        ) {
            return "Blocked subresource domain: $host"
        }

        val explicitlyAllowlisted = policy.allowedDomains.any { dom ->
            val norm = dom.trim().lowercase().trimEnd('.')
            norm.isNotEmpty() && (host == norm || host.endsWith(".$norm"))
        }
        if (GuardrailsEngine.isSsrfBlockedHost(host) && !explicitlyAllowlisted) {
            GuardrailsEngine.recordSecurityEvent("SSRF_BLOCK", "browser_subresource", "Blocked SSRF subresource host: $host")
            return "Blocked SSRF subresource target host: $host"
        }
        return null
    }

    fun onNavigationBlocked(url: String, reason: String) {
        _uiState.update {
            it.copy(
                isLoading = false,
                lastBlockedNavigation = reason,
                agentStatusBanner = "Blocked navigation: $reason"
            )
        }
        pendingPageLoad?.completeExceptionally(SecurityException(reason))
    }

    fun clearHumanInterventionNotice() {
        _uiState.update { cur ->
            dismissedInterventionUrl = cur.currentUrl.takeIf { it.isNotBlank() }
            cur.copy(
                needsHumanIntervention = false,
                humanInterventionReason = null,
                humanInterventionKind = null,
                isAgentInitiatedHandoff = false,
                agentStatusBanner = if (cur.agentStatusBanner == cur.humanInterventionReason) null else cur.agentStatusBanner
            )
        }
    }

    /**
     * Records a headless/external URL visit (e.g. from `WebResearchTools`) for UI history/display
     * WITHOUT touching [pendingPageLoad], so concurrent WebView `navigate()` awaits are never completed prematurely.
     */
    fun recordExternalUrlVisited(url: String, title: String) {
        _uiState.update { it.copy(currentUrl = url, title = title) }
    }

    fun setAgentBanner(message: String?) {
        _uiState.update { it.copy(agentStatusBanner = message) }
    }

    fun checkEgressAllowed(url: String, policy: PermissionPolicy): Result<String> =
        GuardrailsEngine.checkEgressAllowed(url, policy)

    private suspend fun <T> runOnMainOrDirect(block: suspend () -> T): T {
        return try {
            withContext(Dispatchers.Main.immediate) { block() }
        } catch (_: IllegalStateException) {
            // JVM unit tests without Android Main looper
            block()
        }
    }

    suspend fun navigate(
        url: String,
        policy: PermissionPolicy,
        waitForLoadMs: Long = 12_000L,
        source: BrowserNavigationSource = BrowserNavigationSource.AGENT
    ): Result<String> = webViewMutex.withLock {
        navigateUnlocked(url, policy, waitForLoadMs, source)
    }

    private suspend fun navigateUnlocked(
        url: String,
        policy: PermissionPolicy,
        waitForLoadMs: Long = 12_000L,
        source: BrowserNavigationSource = BrowserNavigationSource.AGENT
    ): Result<String> = runCatching {
        val safeUrl = checkEgressAllowed(url, policy).getOrThrow()
        val isAgentSource = source == BrowserNavigationSource.AGENT
        if (safeUrl != dismissedInterventionUrl) {
            dismissedInterventionUrl = null
        }
        activeAgentNavigation = isAgentSource
        if (isAgentSource) {
            setAgentBanner("Agent navigating to $safeUrl")
        }
        val d = delegate
        val deferred = if (d != null) CompletableDeferred<Unit>().also { pendingPageLoad = it } else null
        try {
            _uiState.update {
                it.copy(
                    currentUrl = safeUrl,
                    lastBlockedNavigation = null,
                    isAgentInitiatedHandoff = if (isAgentSource) it.isAgentInitiatedHandoff else false
                )
            }
            runOnMainOrDirect {
                d?.loadUrl(safeUrl)
            }
            if (deferred != null) {
                try {
                    val loaded = withTimeoutOrNull(waitForLoadMs.coerceIn(500L, 25_000L)) { deferred.await() } != null
                    if (isAgentSource && !_uiState.value.needsHumanIntervention) {
                        setAgentBanner(null)
                    }
                    val handoffSuffix = _uiState.value.humanInterventionReason?.let {
                        " [HUMAN HANDOFF REQUIRED: $it]"
                    }.orEmpty()
                    if (loaded) "Navigated built-in browser to $safeUrl (page loaded)$handoffSuffix"
                    else "Navigated built-in browser to $safeUrl (still loading; you can call browser_read_page shortly)$handoffSuffix"
                } finally {
                    if (pendingPageLoad === deferred) pendingPageLoad = null
                }
            } else {
                "Navigated built-in browser to $safeUrl"
            }
        } finally {
            activeAgentNavigation = false
        }
    }

    suspend fun readPageText(
        maxChars: Int = 6_000,
        focusQuery: String = "",
        includeInteractiveElements: Boolean = true,
        fromAgent: Boolean = true
    ): Result<String> = webViewMutex.withLock {
        readPageTextUnlocked(maxChars, focusQuery, includeInteractiveElements, fromAgent)
    }

    private suspend fun readPageTextUnlocked(
        maxChars: Int = 6_000,
        focusQuery: String = "",
        includeInteractiveElements: Boolean = true,
        fromAgent: Boolean = true
    ): Result<String> = runCatching {
        val d = delegate ?: return@runCatching _uiState.value.lastExtractedText.ifBlank {
            "Built-in browser WebView is unavailable in this environment (last URL: ${_uiState.value.currentUrl})."
        }
        if (fromAgent) {
            setAgentBanner("Agent reading current page...")
        }
        val js = buildReadPageJs(includeInteractiveElements)
        val raw = withTimeoutOrNull(10_000L) {
            runOnMainOrDirect { d.evaluateJs(js) }
        } ?: error("Timed out reading page")
        val decoded = unescapeJsString(raw)
        val formatted = formatExtractedPage(
            rawPayload = decoded,
            fallbackUrl = _uiState.value.currentUrl,
            maxChars = maxChars.coerceIn(500, 14_000),
            focusQuery = focusQuery,
            includeInteractiveElements = includeInteractiveElements
        )
        val detail = formatted.humanInterventionDetail
        val effectiveUrl = formatted.url.ifBlank { _uiState.value.currentUrl }
        val suppressed = detail != null && effectiveUrl.isNotBlank() && effectiveUrl == dismissedInterventionUrl
        if (detail == null) {
            dismissedInterventionUrl = null
        }
        _uiState.update { cur ->
            when {
                detail != null && !suppressed -> {
                    val agentHandoff = fromAgent || cur.isAgentInitiatedHandoff
                    cur.copy(
                        currentUrl = effectiveUrl,
                        title = formatted.title.ifBlank { cur.title },
                        lastExtractedText = formatted.renderedText,
                        needsHumanIntervention = true,
                        humanInterventionReason = detail.toolReason,
                        humanInterventionKind = detail.kind,
                        isAgentInitiatedHandoff = agentHandoff,
                        agentStatusBanner = if (agentHandoff) {
                            detail.toolReason
                        } else {
                            cur.agentStatusBanner?.takeUnless { it == cur.humanInterventionReason }
                        }
                    )
                }
                detail == null -> {
                    cur.copy(
                        currentUrl = effectiveUrl,
                        title = formatted.title.ifBlank { cur.title },
                        lastExtractedText = formatted.renderedText,
                        needsHumanIntervention = false,
                        humanInterventionReason = null,
                        humanInterventionKind = null,
                        isAgentInitiatedHandoff = false,
                        agentStatusBanner = if (fromAgent) null else cur.agentStatusBanner?.takeUnless { it == cur.humanInterventionReason }
                    )
                }
                else -> {
                    cur.copy(
                        currentUrl = effectiveUrl,
                        title = formatted.title.ifBlank { cur.title },
                        lastExtractedText = formatted.renderedText
                    )
                }
            }
        }
        formatted.renderedText
    }

    /**
     * Atomically loads [url] in the persistent Chromium WebView, waits [settleMs] for JS SPA
     * hydration, and extracts clean structured metadata + passage-reranked text under [webViewMutex].
     */
    suspend fun renderPageForResearch(
        url: String,
        policy: PermissionPolicy,
        maxChars: Int = 5_000,
        focusQuery: String = "",
        settleMs: Long = 750L,
        waitForLoadMs: Long = 14_000L
    ): Result<String> = webViewMutex.withLock {
        if (delegate == null) {
            return@withLock Result.failure(IllegalStateException("Persistent WebView host is not available"))
        }
        val nav = navigateUnlocked(url, policy, waitForLoadMs)
        if (nav.isFailure) return@withLock Result.failure(nav.exceptionOrNull()!!)
        if (settleMs > 0L) delay(settleMs)
        readPageTextUnlocked(
            maxChars = maxChars,
            focusQuery = focusQuery,
            includeInteractiveElements = false
        )
    }

    /**
     * Executes a live Chromium WebView search across [searchUrlTemplates] (DuckDuckGo -> Brave -> Bing)
     * under [webViewMutex], returning structured [WebSearchHit] items extracted from the rendered DOM.
     */
    suspend fun searchViaWebView(
        query: String,
        policy: PermissionPolicy,
        maxResults: Int = 6,
        settleMs: Long = 850L,
        waitForLoadMs: Long = 14_000L,
        searchUrlTemplates: List<String> = DEFAULT_WEBVIEW_SEARCH_TEMPLATES
    ): Result<List<WebSearchHit>> = webViewMutex.withLock {
        val d = delegate ?: return@withLock Result.failure(
            IllegalStateException("Persistent WebView host is not available")
        )
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        var lastError: Throwable? = null

        for (template in searchUrlTemplates) {
            val searchUrl = template.replace("{query}", encoded)
            if (checkEgressAllowed(searchUrl, policy).isFailure) continue

            val nav = navigateUnlocked(searchUrl, policy, waitForLoadMs)
            if (nav.isFailure) {
                lastError = nav.exceptionOrNull()
                continue
            }
            if (settleMs > 0L) delay(settleMs)

            val raw = withTimeoutOrNull(8_000L) {
                runOnMainOrDirect { d.evaluateJs(buildSearchExtractionJs(maxResults.coerceIn(1, 12))) }
            } ?: continue

            val decoded = unescapeJsString(raw)
            val hits = parseWebViewSearchResultsJson(decoded, maxResults)
            if (hits.isNotEmpty()) {
                setAgentBanner(null)
                return@withLock Result.success(hits)
            }
        }
        if (!_uiState.value.needsHumanIntervention) {
            setAgentBanner(null)
        }
        if (lastError != null) Result.failure(lastError) else Result.success(emptyList())
    }

    suspend fun clickElement(selectorOrText: String): Result<String> = webViewMutex.withLock {
        runCatching {
            val d = delegate ?: error("Browser WebView is unavailable in this environment.")
            val trimmed = selectorOrText.trim()
            if (trimmed.isEmpty()) error("Missing click target")
            setAgentBanner("Agent clicking: $trimmed")
            val jsLiteral = JsonPrimitive(trimmed).toString()
            val js = """
                (function() {
                    var q = $jsLiteral;
                    var el = null;
                    var idxMatch = q.match(/^\s*\[?(\d+)\]?\s*$/);
                    if (idxMatch) {
                        el = document.querySelector('[data-la-idx="' + idxMatch[1] + '"]');
                    }
                    if (!el) {
                        try { el = document.querySelector(q); } catch (e) { el = null; }
                    }
                    if (!el) {
                        var ql = q.toLowerCase();
                        var candidates = Array.from(document.querySelectorAll(
                            'a,button,[role="button"],[role="link"],input[type="submit"],input[type="button"],summary,label'
                        ));
                        el = candidates.find(function(n) {
                            var a = (n.getAttribute('aria-label') || '').trim().toLowerCase();
                            var t = (n.innerText || n.textContent || n.value || n.getAttribute('title') || '').trim().toLowerCase();
                            return a === ql || t === ql;
                        }) || candidates.find(function(n) {
                            var a = (n.getAttribute('aria-label') || '').toLowerCase();
                            var p = (n.getAttribute('placeholder') || '').toLowerCase();
                            var t = (n.innerText || n.textContent || n.value || n.getAttribute('title') || '').toLowerCase();
                            return a.indexOf(ql) >= 0 || p.indexOf(ql) >= 0 || t.indexOf(ql) >= 0;
                        });
                    }
                    if (el) {
                        try { el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (e) {}
                        try { el.focus(); } catch (e) {}
                        el.click();
                        var desc = (el.innerText || el.getAttribute('aria-label') || el.value || el.tagName || '').trim().slice(0, 80);
                        return 'CLICKED:' + desc;
                    }
                    return 'NOT_FOUND';
                })();
            """.trimIndent()
            val res = unescapeJsString(runOnMainOrDirect { d.evaluateJs(js) })
            setAgentBanner(null)
            res
        }
    }

    suspend fun fillInput(
        selector: String,
        value: String,
        submit: Boolean = false
    ): Result<String> = webViewMutex.withLock {
        runCatching {
            val d = delegate ?: error("Browser WebView is unavailable in this environment.")
            setAgentBanner("Agent filling field: $selector")
            val jsSel = JsonPrimitive(selector.trim()).toString()
            val jsVal = JsonPrimitive(value).toString()
            val jsSubmit = if (submit) "true" else "false"
            val js = """
                (function() {
                    var q = $jsSel;
                    var val = $jsVal;
                    var doSubmit = $jsSubmit;
                    var el = null;
                    var idxMatch = q.match(/^\s*\[?(\d+)\]?\s*$/);
                    if (idxMatch) {
                        el = document.querySelector('[data-la-idx="' + idxMatch[1] + '"]');
                    }
                    if (!el && q) {
                        try { el = document.querySelector(q); } catch (e) { el = null; }
                    }
                    if (!el && q) {
                        var ql = q.toLowerCase();
                        var inputs = Array.from(document.querySelectorAll(
                            'input:not([type="hidden"]),textarea,select,[contenteditable="true"],[role="textbox"]'
                        ));
                        el = inputs.find(function(n) {
                            var aria = (n.getAttribute('aria-label') || '').toLowerCase();
                            var ph = (n.getAttribute('placeholder') || '').toLowerCase();
                            var nm = (n.getAttribute('name') || '').toLowerCase();
                            var id = (n.getAttribute('id') || '').toLowerCase();
                            var lbl = '';
                            if (n.id) {
                                var l = document.querySelector('label[for="' + CSS.escape(n.id) + '"]');
                                if (l) lbl = (l.innerText || '').toLowerCase();
                            }
                            return aria.indexOf(ql) >= 0 || ph.indexOf(ql) >= 0 || nm === ql || id === ql || lbl.indexOf(ql) >= 0;
                        });
                    }
                    if (!el && !q) {
                        el = document.querySelector('input:not([type="hidden"]),textarea,[contenteditable="true"]');
                    }
                    if (!el) return 'NOT_FOUND';
                    try { el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (e) {}
                    try { el.focus(); } catch (e) {}
                    if (el.isContentEditable) {
                        el.innerText = val;
                    } else {
                        var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                        var setter = Object.getOwnPropertyDescriptor(proto, 'value');
                        if (setter && setter.set) { setter.set.call(el, val); } else { el.value = val; }
                    }
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    var submitted = false;
                    if (doSubmit) {
                        try {
                            el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                            el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                            if (el.form) {
                                if (typeof el.form.requestSubmit === 'function') { el.form.requestSubmit(); }
                                else { el.form.submit(); }
                                submitted = true;
                            }
                        } catch (e) {}
                    }
                    return 'FILLED:' + (el.name || el.id || el.getAttribute('aria-label') || el.tagName) + (submitted ? ' (submitted)' : '');
                })();
            """.trimIndent()
            val res = unescapeJsString(runOnMainOrDirect { d.evaluateJs(js) })
            setAgentBanner(null)
            res
        }
    }

    suspend fun scrollPage(
        direction: String = "down",
        amountPx: Int? = null
    ): Result<String> = webViewMutex.withLock {
        runCatching {
            val d = delegate ?: error("Browser WebView is unavailable in this environment.")
            val dir = direction.trim().lowercase().ifBlank { "down" }
            if (dir !in setOf("down", "up", "top", "bottom")) {
                error("Invalid scroll direction '$direction'. Use 'down', 'up', 'top', or 'bottom'.")
            }
            setAgentBanner("Agent scrolling page ($dir)...")
            val jsDir = JsonPrimitive(dir).toString()
            val jsAmount = amountPx?.coerceIn(100, 10_000)?.toString() ?: "null"
            val js = """
                (function() {
                    var dir = $jsDir;
                    var amt = $jsAmount;
                    var step = amt || Math.max(400, Math.round((window.innerHeight || 1200) * 0.75));
                    var doc = document.documentElement || document.body;
                    var maxY = Math.max(0, (doc ? doc.scrollHeight : 0) - (window.innerHeight || 0));
                    if (dir === 'top') window.scrollTo(0, 0);
                    else if (dir === 'bottom') window.scrollTo(0, maxY);
                    else if (dir === 'up') window.scrollBy(0, -step);
                    else window.scrollBy(0, step);
                    var y = Math.round(window.scrollY || window.pageYOffset || 0);
                    var pct = maxY > 0 ? Math.min(100, Math.round((y / maxY) * 100)) : 100;
                    return 'SCROLLED:' + dir + ' (y=' + y + '/' + maxY + ', ' + pct + '%)';
                })();
            """.trimIndent()
            val res = unescapeJsString(runOnMainOrDirect { d.evaluateJs(js) })
            setAgentBanner(null)
            res
        }
    }

    fun goBack() { delegate?.goBack() }
    fun reload() { delegate?.reload() }

    suspend fun captureScreenshotToFile(destDir: java.io.File): Result<java.io.File> = webViewMutex.withLock {
        runCatching {
            val d = delegate ?: throw IllegalStateException("Built-in Browser WebView is unavailable in this environment.")
            setAgentBanner("Agent capturing browser screenshot...")
            val bytes = d.captureScreenshot() ?: throw IllegalStateException("Unable to capture WebView screenshot right now.")
            destDir.mkdirs()
            val outFile = java.io.File(destDir, "browser_shot_${System.currentTimeMillis()}.jpg")
            outFile.writeBytes(bytes)
            setAgentBanner(null)
            outFile
        }
    }

    private data class FormattedPageResult(
        val title: String,
        val url: String,
        val renderedText: String,
        val humanInterventionDetail: BrowserInterventionDetail?
    )

    private fun formatExtractedPage(
        rawPayload: String,
        fallbackUrl: String,
        maxChars: Int,
        focusQuery: String,
        includeInteractiveElements: Boolean
    ): FormattedPageResult {
        val trimmed = rawPayload.trim()
        val parsedObj = if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
        } else null

        if (parsedObj == null) {
            val detail = detectHumanInterventionDetail(fallbackUrl, _uiState.value.title, trimmed, hasPasswordInput = false)
            val textOut = buildString {
                append(trimmed)
                if (detail != null) {
                    appendLine()
                    appendLine()
                    append("[HUMAN HANDOFF REQUIRED] ${detail.toolReason}")
                }
            }
            return FormattedPageResult(
                title = _uiState.value.title,
                url = fallbackUrl,
                renderedText = textOut,
                humanInterventionDetail = detail
            )
        }

        val title = parsedObj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val url = parsedObj["url"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { fallbackUrl }
        val rawText = parsedObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val hasPassword = parsedObj["hasPasswordInput"]?.jsonPrimitive?.booleanOrNull == true

        val facts = LinkedHashSet<String>()
        parsedObj["metaFacts"]?.let { el ->
            (el as? JsonArray)?.forEach { item ->
                item.jsonPrimitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { facts.add(it) }
            }
        }
        parsedObj["jsonLd"]?.let { el ->
            (el as? JsonArray)?.forEach { block ->
                val rawLd = block.jsonPrimitive.contentOrNull.orEmpty()
                if (rawLd.isNotBlank()) {
                    val syntheticHtml = """<script type="application/ld+json">$rawLd</script>"""
                    WebResearchParser.extractStructuredMetadata(syntheticHtml).forEach { facts.add(it) }
                }
            }
        }

        val bodyText = WebResearchParser.selectRelevantPassages(rawText, focusQuery, maxChars)
        val elements = (parsedObj["elements"] as? JsonArray).orEmpty()
        val detail = detectHumanInterventionDetail(url, title, rawText, hasPassword)

        val rendered = buildString {
            if (title.isNotBlank()) appendLine("TITLE: $title")
            appendLine("URL: $url")
            if (facts.isNotEmpty()) {
                appendLine("[STRUCTURED PAGE FACTS]")
                facts.take(10).forEach { appendLine("- $it") }
            }
            appendLine()
            if (bodyText.isNotBlank()) {
                appendLine(bodyText)
            } else if (facts.isEmpty()) {
                appendLine("(Page currently has no visible text.)")
            }
            if (includeInteractiveElements && elements.isNotEmpty()) {
                appendLine()
                appendLine("[INTERACTIVE ELEMENTS]")
                for (elem in elements.take(35)) {
                    val obj = elem as? JsonObject ?: continue
                    val idx = obj["idx"]?.jsonPrimitive?.intOrNull ?: continue
                    val tag = obj["tag"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val selector = obj["selector"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val href = obj["href"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val tagDesc = if (type.isNotBlank()) "<$tag type=\"$type\">" else "<$tag>"
                    append("[$idx] $tagDesc")
                    if (label.isNotBlank()) append(" \"$label\"")
                    if (href.isNotBlank()) append(" -> $href")
                    if (selector.isNotBlank()) append(" (selector: $selector)")
                    appendLine()
                }
            }
            if (detail != null) {
                appendLine()
                appendLine("[HUMAN HANDOFF REQUIRED] ${detail.toolReason} (Persistent WebView cookies are preserved once you complete verification in the Live Browser overlay.)")
            }
        }.trimEnd()

        return FormattedPageResult(
            title = title,
            url = url,
            renderedText = rendered,
            humanInterventionDetail = detail
        )
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        val DEFAULT_WEBVIEW_SEARCH_TEMPLATES = listOf(
            "https://duckduckgo.com/?q={query}&ia=web",
            "https://search.brave.com/search?q={query}",
            "https://www.bing.com/search?q={query}"
        )

        private val CAPTCHA_SIGNALS = listOf(
            "just a moment...",
            "attention required! | cloudflare",
            "verify you are human",
            "checking your browser before accessing",
            "are you a robot",
            "complete the captcha",
            "solve the captcha",
            "hcaptcha",
            "recaptcha",
            "cloudflare turnstile",
            "press & hold",
            "unusual traffic from your computer network",
            "please verify that you are not a robot"
        )

        private val LOGIN_URL_HINTS = listOf(
            "/login",
            "/signin",
            "/sign-in",
            "/accounts/login",
            "/oauth/authorize",
            "accounts.google.com",
            "login.microsoftonline.com",
            "github.com/login"
        )

        private val LOGIN_TEXT_HINTS = listOf(
            "sign in to continue",
            "log in to continue",
            "please sign in",
            "please log in",
            "two-factor authentication",
            "enter verification code"
        )

        private val SIGNUP_BLOCK_URL_HINTS = listOf(
            "signup_blocked",
            "signup-blocked",
            "registration_blocked"
        )

        private val SIGNUP_BLOCK_TEXT_HINTS = listOf(
            "signup_blocked",
            "code signup_blocked",
            "sign up is blocked",
            "signup is blocked",
            "unable to sign up",
            "account creation blocked",
            "disallowed_useragent"
        )

        /**
         * Detects common anti-bot/CAPTCHA interstitials, provider sign-up blocks, or login walls
         * without bypassing them, returning structured detail for tool output and UI banners.
         */
        fun detectHumanInterventionDetail(
            url: String,
            title: String,
            bodyText: String,
            hasPasswordInput: Boolean = false
        ): BrowserInterventionDetail? {
            val urlLower = url.lowercase()
            val titleLower = title.lowercase()
            val bodySample = bodyText.take(2_500).lowercase()
            val combined = "$titleLower\n$bodySample"

            if (CAPTCHA_SIGNALS.any { combined.contains(it) }) {
                return BrowserInterventionDetail(
                    kind = BrowserInterventionKind.CAPTCHA,
                    toolReason = "Anti-bot / CAPTCHA verification detected — open the Live Browser overlay to verify manually, then tap Resume Agent."
                )
            }

            val signupBlockInUrl = SIGNUP_BLOCK_URL_HINTS.any { urlLower.contains(it) }
            val signupBlockInShortPage = bodyText.length < 1_800 &&
                SIGNUP_BLOCK_TEXT_HINTS.any { combined.contains(it) }
            if (signupBlockInUrl || signupBlockInShortPage) {
                return BrowserInterventionDetail(
                    kind = BrowserInterventionKind.SIGNUP_BLOCK,
                    toolReason = "Provider blocked sign-up or embedded browser access — open the page in your system browser (and check if a VPN is active)."
                )
            }

            val looksLikeLoginUrl = LOGIN_URL_HINTS.any { urlLower.contains(it) }
            val looksLikeLoginTitle = titleLower.startsWith("sign in") ||
                titleLower.startsWith("log in") ||
                titleLower.contains(" · sign in") ||
                titleLower.contains(" - sign in") ||
                titleLower.contains(" | login")
            val looksLikeLoginPrompt = LOGIN_TEXT_HINTS.any { combined.contains(it) }

            if (looksLikeLoginUrl || (hasPasswordInput && (looksLikeLoginTitle || looksLikeLoginPrompt || bodyText.length < 1_400))) {
                return BrowserInterventionDetail(
                    kind = BrowserInterventionKind.AUTH_WALL,
                    toolReason = "Sign-in / authentication wall detected — open the Live Browser overlay to sign in manually, then tap Resume Agent."
                )
            }
            return null
        }

        /**
         * Detects common anti-bot/CAPTCHA interstitials or login walls without bypassing them,
         * returning a clear user-facing handoff message when manual intervention is needed.
         */
        fun detectHumanIntervention(
            url: String,
            title: String,
            bodyText: String,
            hasPasswordInput: Boolean = false
        ): String? = detectHumanInterventionDetail(url, title, bodyText, hasPasswordInput)?.toolReason

        internal fun buildReadPageJs(includeInteractiveElements: Boolean): String {
            val extractElementsFlag = if (includeInteractiveElements) "true" else "false"
            return """
                (function() {
                    var metaFacts = [];
                    var seenMeta = {};
                    function addFact(s) {
                        if (!s || seenMeta[s]) return;
                        seenMeta[s] = true;
                        metaFacts.push(s);
                    }
                    var metas = {};
                    Array.from(document.querySelectorAll('meta')).slice(0, 120).forEach(function(m) {
                        var k = (m.getAttribute('property') || m.getAttribute('name') || m.getAttribute('itemprop') || '').toLowerCase().trim();
                        var c = (m.getAttribute('content') || '').trim();
                        if (k && c) metas[k] = c;
                    });
                    var pAmt = metas['product:price:amount'] || metas['og:price:amount'] || metas['price'];
                    var pCur = metas['product:price:currency'] || metas['og:price:currency'] || metas['pricecurrency'];
                    if (pAmt) addFact('Price: ' + [pCur, pAmt].filter(Boolean).join(' '));
                    if (metas['product:availability']) addFact('Availability: ' + metas['product:availability']);
                    if (metas['product:brand']) addFact('Brand: ' + metas['product:brand']);
                    var desc = metas['og:description'] || metas['description'] || metas['twitter:description'];
                    if (desc && desc.length >= 20) addFact('Summary: ' + desc.slice(0, 260));

                    var jsonLd = [];
                    Array.from(document.querySelectorAll('script[type="application/ld+json"]')).slice(0, 5).forEach(function(s) {
                        var t = (s.textContent || '').trim();
                        if (t && t.length <= 25000) jsonLd.push(t);
                    });

                    var mainEl = document.querySelector('main, article, [role="main"]');
                    var mainText = mainEl && mainEl.innerText ? mainEl.innerText.trim() : '';
                    var bodyText = document.body && document.body.innerText ? document.body.innerText.trim() : '';
                    var text = (mainText.length >= 220 && mainText.length >= bodyText.length * 0.35) ? mainText : bodyText;
                    text = text.replace(/\n{3,}/g, '\n\n').slice(0, 14000);

                    var hasPassword = !!document.querySelector('input[type="password"]');
                    var elements = [];
                    if ($extractElementsFlag) {
                        var rawEls = Array.from(document.querySelectorAll(
                            'a[href],button,input:not([type="hidden"]),textarea,select,[role="button"],[role="link"],[role="textbox"],[contenteditable="true"]'
                        ));
                        var idx = 0;
                        for (var i = 0; i < rawEls.length && idx < 35; i++) {
                            var el = rawEls[i];
                            var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
                            if (style && (style.display === 'none' || style.visibility === 'hidden')) continue;
                            var tag = (el.tagName || '').toLowerCase();
                            var type = (el.getAttribute('type') || '').toLowerCase();
                            var label = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.value || el.getAttribute('title') || el.getAttribute('name') || '').replace(/\s+/g, ' ').trim().slice(0, 70);
                            var href = tag === 'a' ? (el.href || '') : '';
                            if (!label && !href && tag !== 'input' && tag !== 'textarea' && tag !== 'select') continue;
                            idx++;
                            el.setAttribute('data-la-idx', String(idx));
                            var sel = el.id ? ('#' + el.id) : (el.getAttribute('name') ? (tag + '[name="' + el.getAttribute('name') + '"]') : ('[data-la-idx="' + idx + '"]'));
                            elements.push({ idx: idx, tag: tag, type: type, label: label, selector: sel, href: href.slice(0, 180) });
                        }
                    }

                    return JSON.stringify({
                        title: document.title || '',
                        url: location.href || '',
                        metaFacts: metaFacts,
                        jsonLd: jsonLd,
                        text: text,
                        hasPasswordInput: hasPassword,
                        elements: elements
                    });
                })();
            """.trimIndent()
        }

        internal fun buildSearchExtractionJs(maxResults: Int): String = """
            (function() {
                var results = [];
                var seen = {};
                function pushHit(title, url, snippet) {
                    if (!title || !url || results.length >= $maxResults) return;
                    if (!/^https?:\/\//i.test(url)) return;
                    if (seen[url]) return;
                    var lower = url.toLowerCase();
                    if (lower.indexOf('duckduckgo.com/?') >= 0 || lower.indexOf('bing.com/search') >= 0 || lower.indexOf('search.brave.com/search') >= 0) return;
                    seen[url] = true;
                    results.push({
                        title: title.replace(/\s+/g, ' ').trim().slice(0, 140),
                        url: url.trim(),
                        snippet: (snippet || '').replace(/\s+/g, ' ').trim().slice(0, 260)
                    });
                }
                var containers = Array.from(document.querySelectorAll(
                    'article[data-testid="result"], [data-testid="result"], .result, .results_links, #results .snippet, [data-type="web"], li.b_algo'
                ));
                containers.forEach(function(c) {
                    var a = c.querySelector('a[data-testid="result-title-a"], a.result__a, h2 a[href], h3 a[href], a.heading-serpresult[href], a[href]');
                    if (!a) return;
                    var title = (a.innerText || a.textContent || '').trim();
                    var snEl = c.querySelector('[data-result="snippet"], .result__snippet, .snippet-description, .b_caption p, p');
                    var snippet = snEl ? (snEl.innerText || snEl.textContent || '') : '';
                    pushHit(title, a.href || '', snippet);
                });
                if (results.length === 0) {
                    Array.from(document.querySelectorAll('main a[href], article a[href], h2 a[href], h3 a[href]')).forEach(function(a) {
                        var t = (a.innerText || '').trim();
                        if (t.length >= 12) pushHit(t, a.href || '', '');
                    });
                }
                return JSON.stringify(results);
            })();
        """.trimIndent()

        fun parseWebViewSearchResultsJson(rawJson: String, maxResults: Int = 6): List<WebSearchHit> {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty() || !trimmed.startsWith("[")) return emptyList()
            val arr = runCatching { json.parseToJsonElement(trimmed).jsonArray }.getOrNull() ?: return emptyList()
            val hits = mutableListOf<WebSearchHit>()
            val seen = HashSet<String>()
            for (elem in arr) {
                if (hits.size >= maxResults) break
                val obj = elem as? JsonObject ?: continue
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val cleanUrl = WebResearchParser.unwrapDuckDuckGoRedirect(rawUrl)
                val snippet = obj["snippet"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (title.isNotBlank() && cleanUrl.startsWith("http") && seen.add(cleanUrl)) {
                    hits.add(WebSearchHit(title = title, url = cleanUrl, snippet = snippet))
                }
            }
            return hits
        }

        /**
         * Safely decodes a JSON-encoded string returned by Android `WebView.evaluateJavascript`
         * so escape sequences like `\\n`, `\"`, `\\`, and `\uXXXX` are never corrupted.
         */
        fun unescapeJsString(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return ""
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
                runCatching { return json.decodeFromString<String>(trimmed) }
            }
            // Safe fallback if evaluateJavascript returned a raw unquoted scalar or malformed string
            return trimmed.removeSurrounding("\"")
        }
    }
}

fun createBrowserTools(
    controller: BrowserController,
    scratchDir: java.io.File? = null
): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_open",
            description = "Open a URL inside the persistent built-in Chromium browser WebView (works in the background even when the Browser sheet is closed).",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_READ,
            parametersSchemaJson = """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val url = parseArgs(argumentsJson)["url"].orEmpty()
            if (url.isBlank()) return ToolResult(false, "", "Missing 'url'")
            return controller.navigate(url, context.policy).fold(
                onSuccess = { ToolResult(true, it, untrustedContent = true) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_read_page",
            description = "Read page title, URL, structured JSON-LD/OpenGraph facts, main visible text, and numbered interactive elements ([1], [2], ...) from the built-in browser.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_READ,
            parametersSchemaJson = """{"type":"object","properties":{"focusQuery":{"type":"string"},"maxChars":{"type":"integer"}}}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val focusQuery = args["focusQuery"].orEmpty()
            val maxChars = args["maxChars"]?.toIntOrNull() ?: 6_000
            return controller.readPageText(maxChars = maxChars, focusQuery = focusQuery).fold(
                onSuccess = { ToolResult(true, it, untrustedContent = true) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_click",
            description = "Click a button, link, or control in the built-in browser by element index (e.g. '3' or '[3]'), CSS selector, ARIA label, placeholder, or visible text.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_WRITE,
            parametersSchemaJson = """{"type":"object","properties":{"target":{"type":"string"}},"required":["target"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val target = parseArgs(argumentsJson)["target"].orEmpty()
            if (target.isBlank()) return ToolResult(false, "", "Missing 'target'")
            return controller.clickElement(target).fold(
                onSuccess = { ToolResult(true, it, untrustedContent = true) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_fill",
            description = "Fill an input, textarea, or editable field in the built-in browser by element index, CSS selector, ARIA label, placeholder, or name. Optional submit=true submits the form.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_WRITE,
            parametersSchemaJson = """{"type":"object","properties":{"selector":{"type":"string"},"value":{"type":"string"},"submit":{"type":"boolean"}},"required":["selector","value"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val selector = args["selector"].orEmpty().ifBlank { args["target"].orEmpty() }
            val submit = args["submit"]?.equals("true", ignoreCase = true) == true
            return controller.fillInput(selector, args["value"].orEmpty(), submit = submit).fold(
                onSuccess = { ToolResult(true, it) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_scroll",
            description = "Scroll the built-in browser viewport ('down', 'up', 'top', or 'bottom') to reveal more page content or interactive controls.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_READ,
            parametersSchemaJson = """{"type":"object","properties":{"direction":{"type":"string","enum":["down","up","top","bottom"]},"amount":{"type":"integer"}}}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val direction = args["direction"].orEmpty().ifBlank { "down" }
            val amount = args["amount"]?.toIntOrNull()
            return controller.scrollPage(direction = direction, amountPx = amount).fold(
                onSuccess = { ToolResult(true, it, untrustedContent = true) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_search",
            description = "Open a DuckDuckGo web search inside the persistent built-in browser.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_READ,
            parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val q = parseArgs(argumentsJson)["query"].orEmpty()
            if (q.isBlank()) return ToolResult(false, "", "Missing 'query'")
            val encoded = URLEncoder.encode(q, "UTF-8")
            val url = "https://duckduckgo.com/?q=$encoded"
            return controller.navigate(url, context.policy).fold(
                onSuccess = { ToolResult(true, it, untrustedContent = true) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_screenshot",
            description = "Capture a compressed JPEG screenshot of the persistent built-in browser viewport (works offscreen in the background too) for visual inspection.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_READ,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val dir = scratchDir ?: java.io.File(System.getProperty("java.io.tmpdir"), "localagent_browser")
            return controller.captureScreenshotToFile(dir).fold(
                onSuccess = { f ->
                    ToolResult(
                        success = true,
                        output = "Captured browser screenshot (${f.length() / 1024} KB) at `${f.absolutePath}` for page `${controller.uiState.value.currentUrl}`.",
                        untrustedContent = true
                    )
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    }
)
