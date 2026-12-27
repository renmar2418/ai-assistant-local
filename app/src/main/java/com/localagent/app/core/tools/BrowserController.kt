package com.localagent.app.core.tools

import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

data class BrowserUiState(
    val currentUrl: String = "https://example.com",
    val title: String = "Built-in Browser",
    val isLoading: Boolean = false,
    val agentStatusBanner: String? = null,
    val lastExtractedText: String = ""
)

interface BrowserBridgeDelegate {
    fun loadUrl(url: String)
    suspend fun evaluateJs(script: String): String
    fun goBack()
    fun reload()
    suspend fun captureScreenshot(): ByteArray? = null
}

/**
 * Reactive controller linking the embedded Compose Android WebView to the agent's browser tools.
 */
class BrowserController {
    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    @Volatile
    var delegate: BrowserBridgeDelegate? = null

    @Volatile
    private var pendingPageLoad: CompletableDeferred<Unit>? = null

    fun onPageStarted(url: String) {
        _uiState.update { it.copy(currentUrl = url, isLoading = true) }
    }

    fun onPageFinished(url: String, title: String) {
        _uiState.update { it.copy(currentUrl = url, title = title, isLoading = false) }
        pendingPageLoad?.complete(Unit)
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

    suspend fun navigate(url: String, policy: PermissionPolicy, waitForLoadMs: Long = 12_000L): Result<String> = runCatching {
        val safeUrl = checkEgressAllowed(url, policy).getOrThrow()
        setAgentBanner("Agent navigating to $safeUrl")
        val d = delegate
        val deferred = if (d != null) CompletableDeferred<Unit>().also { pendingPageLoad = it } else null
        runOnMainOrDirect {
            d?.loadUrl(safeUrl)
        }
        _uiState.update { it.copy(currentUrl = safeUrl) }
        if (deferred != null) {
            val loaded = withTimeoutOrNull(waitForLoadMs.coerceIn(500L, 25_000L)) { deferred.await() } != null
            if (pendingPageLoad === deferred) pendingPageLoad = null
            setAgentBanner(null)
            if (loaded) "Navigated built-in browser to $safeUrl (page loaded)"
            else "Navigated built-in browser to $safeUrl (still loading; you can call browser_read_page shortly)"
        } else {
            "Navigated built-in browser to $safeUrl"
        }
    }

    suspend fun readPageText(): Result<String> = runCatching {
        val d = delegate ?: return@runCatching _uiState.value.lastExtractedText.ifBlank {
            "Built-in browser tab is not attached yet. Open the Browser tab first to load: ${_uiState.value.currentUrl}"
        }
        setAgentBanner("Agent reading current page...")
        val js = """
            (function() {
                var text = document.body ? document.body.innerText : '';
                var links = Array.from(document.querySelectorAll('a[href]')).slice(0, 12)
                    .map(a => a.innerText.trim() + ' -> ' + a.href).join('\n');
                return 'TITLE: ' + document.title + '\nURL: ' + location.href + '\n\n' + text.slice(0, 6000) + (links ? '\n\nLINKS:\n' + links : '');
            })();
        """.trimIndent()
        val raw = withTimeoutOrNull(8_000L) {
            runOnMainOrDirect { d.evaluateJs(js) }
        } ?: error("Timed out reading page")
        val cleaned = unescapeJsString(raw)
        _uiState.update { it.copy(lastExtractedText = cleaned, agentStatusBanner = null) }
        cleaned
    }

    suspend fun clickElement(selectorOrText: String): Result<String> = runCatching {
        val d = delegate ?: error("Browser WebView not attached. Open the Browser tab first.")
        setAgentBanner("Agent clicking: $selectorOrText")
        val jsLiteral = JsonPrimitive(selectorOrText).toString()
        val js = """
            (function() {
                var q = $jsLiteral;
                var el = null;
                try { el = document.querySelector(q); } catch (e) { el = null; }
                if (!el) {
                    el = Array.from(document.querySelectorAll('a,button,input[type=submit]'))
                        .find(n => (n.innerText || n.value || '').toLowerCase().includes(q.toLowerCase()));
                }
                if (el) { el.click(); return 'CLICKED:' + (el.innerText || el.tagName); }
                return 'NOT_FOUND';
            })();
        """.trimIndent()
        val res = unescapeJsString(runOnMainOrDirect { d.evaluateJs(js) })
        setAgentBanner(null)
        res
    }

    suspend fun fillInput(selector: String, value: String): Result<String> = runCatching {
        val d = delegate ?: error("Browser WebView not attached. Open the Browser tab first.")
        setAgentBanner("Agent filling field: $selector")
        val jsSel = JsonPrimitive(selector).toString()
        val jsVal = JsonPrimitive(value).toString()
        val js = """
            (function() {
                var el = null;
                try { el = document.querySelector($jsSel); } catch (e) { el = null; }
                if (!el) el = document.querySelector('input,textarea');
                if (!el) return 'NOT_FOUND';
                el.value = $jsVal;
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
                return 'FILLED:' + (el.name || el.id || el.tagName);
            })();
        """.trimIndent()
        val res = unescapeJsString(runOnMainOrDirect { d.evaluateJs(js) })
        setAgentBanner(null)
        res
    }

    fun goBack() { delegate?.goBack() }
    fun reload() { delegate?.reload() }

    suspend fun captureScreenshotToFile(destDir: java.io.File): Result<java.io.File> = runCatching {
        val d = delegate ?: throw IllegalStateException("Built-in Browser view is not open. Open the Browser overlay first.")
        setAgentBanner("Agent capturing browser screenshot...")
        val bytes = d.captureScreenshot() ?: throw IllegalStateException("Unable to capture WebView screenshot right now.")
        destDir.mkdirs()
        val outFile = java.io.File(destDir, "browser_shot_${System.currentTimeMillis()}.jpg")
        outFile.writeBytes(bytes)
        setAgentBanner(null)
        outFile
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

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
            description = "Open a URL inside the built-in browser WebView.",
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
            description = "Read visible text and links from the page currently open in the built-in browser.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_READ,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            return controller.readPageText().fold(
                onSuccess = { ToolResult(true, it, untrustedContent = true) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_click",
            description = "Click a button or link in the built-in browser by CSS selector or visible label.",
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
            description = "Fill an input field in the built-in browser.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_WRITE,
            parametersSchemaJson = """{"type":"object","properties":{"selector":{"type":"string"},"value":{"type":"string"}},"required":["selector","value"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            return controller.fillInput(args["selector"].orEmpty(), args["value"].orEmpty()).fold(
                onSuccess = { ToolResult(true, it) },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "browser_search",
            description = "Open a DuckDuckGo web search inside the built-in browser.",
            category = ToolCategory.BROWSER,
            riskLevel = ToolRiskLevel.NETWORK_READ,
            parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val q = parseArgs(argumentsJson)["query"].orEmpty()
            if (q.isBlank()) return ToolResult(false, "", "Missing 'query'")
            val encoded = java.net.URLEncoder.encode(q, "UTF-8")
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
            description = "Capture a compressed JPEG screenshot of the current built-in browser viewport for visual inspection.",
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
