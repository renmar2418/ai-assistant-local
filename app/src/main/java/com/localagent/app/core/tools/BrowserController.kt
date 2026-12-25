package com.localagent.app.core.tools

import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI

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
}

/**
 * Reactive controller linking the embedded Compose Android WebView to the agent's browser tools.
 */
class BrowserController {
    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    @Volatile
    var delegate: BrowserBridgeDelegate? = null

    fun onPageStarted(url: String) {
        _uiState.value = _uiState.value.copy(currentUrl = url, isLoading = true)
    }

    fun onPageFinished(url: String, title: String) {
        _uiState.value = _uiState.value.copy(currentUrl = url, title = title, isLoading = false)
    }

    fun setAgentBanner(message: String?) {
        _uiState.value = _uiState.value.copy(agentStatusBanner = message)
    }

    fun checkEgressAllowed(url: String, policy: PermissionPolicy): Result<String> = runCatching {
        val uri = URI(url.trim())
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            throw SecurityException("Blocked non-HTTP(S) scheme: $scheme")
        }
        val host = uri.host?.lowercase() ?: throw SecurityException("Invalid URL host: $url")
        if (policy.blockedDomains.any { host == it.lowercase() || host.endsWith(".${it.lowercase()}") }) {
            throw SecurityException("Blocked egress to restricted domain: $host")
        }
        if (policy.mode != PermissionMode.UNRESTRICTED && policy.allowedDomains.isNotEmpty()) {
            val allowed = policy.allowedDomains.any { host == it.lowercase() || host.endsWith(".${it.lowercase()}") }
            if (!allowed) throw SecurityException("Domain '$host' is not in allowedDomains list")
        }
        url.trim()
    }

    suspend fun navigate(url: String, policy: PermissionPolicy): Result<String> = runCatching {
        val safeUrl = checkEgressAllowed(url, policy).getOrThrow()
        setAgentBanner("Agent navigating to $safeUrl")
        withContext(Dispatchers.Main.immediate) {
            delegate?.loadUrl(safeUrl)
        }
        _uiState.value = _uiState.value.copy(currentUrl = safeUrl)
        "Navigated built-in browser to $safeUrl"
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
            withContext(Dispatchers.Main.immediate) { d.evaluateJs(js) }
        } ?: error("Timed out reading page")
        val cleaned = unescapeJsString(raw)
        _uiState.value = _uiState.value.copy(lastExtractedText = cleaned, agentStatusBanner = null)
        cleaned
    }

    suspend fun clickElement(selectorOrText: String): Result<String> = runCatching {
        val d = delegate ?: error("Browser WebView not attached. Open the Browser tab first.")
        setAgentBanner("Agent clicking: $selectorOrText")
        val escaped = selectorOrText.replace("\\", "\\\\").replace("'", "\\'")
        val js = """
            (function() {
                var q = '$escaped';
                var el = document.querySelector(q);
                if (!el) {
                    el = Array.from(document.querySelectorAll('a,button,input[type=submit]'))
                        .find(n => (n.innerText || n.value || '').toLowerCase().includes(q.toLowerCase()));
                }
                if (el) { el.click(); return 'CLICKED:' + (el.innerText || el.tagName); }
                return 'NOT_FOUND';
            })();
        """.trimIndent()
        val res = unescapeJsString(withContext(Dispatchers.Main.immediate) { d.evaluateJs(js) })
        setAgentBanner(null)
        res
    }

    suspend fun fillInput(selector: String, value: String): Result<String> = runCatching {
        val d = delegate ?: error("Browser WebView not attached. Open the Browser tab first.")
        setAgentBanner("Agent filling field: $selector")
        val escSel = selector.replace("\\", "\\\\").replace("'", "\\'")
        val escVal = value.replace("\\", "\\\\").replace("'", "\\'")
        val js = """
            (function() {
                var el = document.querySelector('$escSel') || document.querySelector('input,textarea');
                if (!el) return 'NOT_FOUND';
                el.value = '$escVal';
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
                return 'FILLED:' + (el.name || el.id || el.tagName);
            })();
        """.trimIndent()
        val res = unescapeJsString(withContext(Dispatchers.Main.immediate) { d.evaluateJs(js) })
        setAgentBanner(null)
        res
    }

    fun goBack() { delegate?.goBack() }
    fun reload() { delegate?.reload() }

    private fun unescapeJsString(raw: String): String {
        val s = raw.trim().removeSurrounding("\"")
        return s.replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\u003C", "<")
            .replace("\\u003E", ">")
    }
}

fun createBrowserTools(controller: BrowserController): List<AgentTool> = listOf(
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
    }
)
