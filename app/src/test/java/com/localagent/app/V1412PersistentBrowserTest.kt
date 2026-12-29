package com.localagent.app

import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.tools.BrowserBridgeDelegate
import com.localagent.app.core.tools.BrowserController
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.createBrowserTools
import com.localagent.app.core.tools.createWebResearchTools
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * v1.4.12 Persistent Host-Owned Chromium WebView & Web Research Fallback Test Suite:
 * 1) Mutex serialization of concurrent WebView operations
 * 2) Upgraded browser_read_page (JSON-LD + OpenGraph + numbered interactive elements) & Human Handoff detection
 * 3) browser_scroll, element-index / ARIA / placeholder targeting in browser_click & browser_fill (with submit)
 * 4) Host-level navigation, redirect & subresource egress security enforcement
 * 5) WebResearchTools WebView fallback on HTTP 403/503 and JS-only empty SPA HTML (preferring WebView over Jina)
 * 6) WebResearchTools WebView fallback for web_search when OkHttp returns empty
 * 7) Strict preservation of SSRF, HTTP 401, and sensitive-URL protections even with live WebView attached
 */
class V1412PersistentBrowserTest {

    @Test
    fun browserController_mutexSerializesConcurrentWebViewOperations() = runTest {
        val controller = BrowserController()
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        var lastLoadedUrl = ""

        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {
                val now = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(now, ::maxOf)
                lastLoadedUrl = url
                launch {
                    delay(40)
                    controller.onPageFinished(url, "Title for $url")
                }
            }

            override suspend fun evaluateJs(script: String): String {
                delay(25)
                val current = lastLoadedUrl
                inFlight.decrementAndGet()
                val payload = """{"title":"Page $current","url":"$current","metaFacts":[],"jsonLd":[],"text":"Rendered content for $current","hasPasswordInput":false,"elements":[]}"""
                return JsonPrimitive(payload).toString()
            }

            override fun goBack() {}
            override fun reload() {}
        }

        val policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED)
        val results = coroutineScope {
            listOf("https://alpha.example.com/a", "https://beta.example.com/b", "https://gamma.example.com/c")
                .map { url ->
                    async {
                        url to controller.renderPageForResearch(
                            url = url,
                            policy = policy,
                            settleMs = 15L
                        )
                    }
                }
                .awaitAll()
        }

        assertEquals("Mutex must strictly serialize concurrent WebView operations", 1, maxConcurrent.get())
        for ((url, res) in results) {
            assertTrue("Expected success for $url: ${res.exceptionOrNull()}", res.isSuccess)
            val body = res.getOrThrow()
            assertTrue("Output for $url must contain its own content, got: $body", body.contains("Rendered content for $url"))
        }
    }

    @Test
    fun browserController_readPageExtractsStructuredMetadataElementsAndDetectsHumanHandoff() = runTest {
        val controller = BrowserController()
        var currentPayload = ""

        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {
                controller.onPageFinished(url, "Shop")
            }
            override suspend fun evaluateJs(script: String): String = JsonPrimitive(currentPayload).toString()
            override fun goBack() {}
            override fun reload() {}
        }

        val tools = createBrowserTools(controller).associateBy { it.definition.name }
        val ctx = ToolExecutionContext("t-read", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))

        // 1) Rich ecommerce page with JSON-LD, OpenGraph, and interactive elements
        currentPayload = """
            {
              "title": "Carbon Fork Pro",
              "url": "https://shop.example.com/fork",
              "metaFacts": ["Brand: Tsunami", "Summary: Lightweight 700c carbon fork for fixed gear builds."],
              "jsonLd": ["{\"@context\":\"https://schema.org\",\"@type\":\"Product\",\"name\":\"Tsunami Pro Fork\",\"offers\":{\"@type\":\"Offer\",\"price\":\"4990\",\"priceCurrency\":\"PHP\",\"availability\":\"https://schema.org/InStock\"}}"],
              "text": "Full UD carbon fork with 35mm rake and 375g weight.",
              "hasPasswordInput": false,
              "elements": [
                {"idx": 1, "tag": "input", "type": "search", "label": "Search store", "selector": "input[name=\"q\"]", "href": ""},
                {"idx": 2, "tag": "button", "type": "button", "label": "Add to Cart", "selector": "#add-cart", "href": ""},
                {"idx": 3, "tag": "a", "type": "", "label": "Geometry Chart", "selector": "[data-la-idx=\"3\"]", "href": "https://shop.example.com/geo"}
              ]
            }
        """.trimIndent()

        val readRes = tools["browser_read_page"]!!.execute("{}", ctx)
        assertTrue(readRes.success)
        assertTrue(readRes.output.contains("TITLE: Carbon Fork Pro"))
        assertTrue(readRes.output.contains("URL: https://shop.example.com/fork"))
        assertTrue(readRes.output.contains("[STRUCTURED PAGE FACTS]"))
        assertTrue(readRes.output.contains("PHP 4990"))
        assertTrue(readRes.output.contains("Brand: Tsunami"))
        assertTrue(readRes.output.contains("[INTERACTIVE ELEMENTS]"))
        assertTrue(readRes.output.contains("[1] <input type=\"search\"> \"Search store\""))
        assertTrue(readRes.output.contains("[2] <button type=\"button\"> \"Add to Cart\" (selector: #add-cart)"))
        assertTrue(readRes.output.contains("[3] <a> \"Geometry Chart\" -> https://shop.example.com/geo"))
        assertFalse(controller.uiState.value.needsHumanIntervention)

        // 2) CAPTCHA / Cloudflare Turnstile interstitial triggers Human Handoff banner + tool hint
        currentPayload = """
            {
              "title": "Just a moment...",
              "url": "https://protected.example.com/checkout",
              "metaFacts": [],
              "jsonLd": [],
              "text": "Verify you are human by completing the action below. Cloudflare Turnstile security check.",
              "hasPasswordInput": false,
              "elements": []
            }
        """.trimIndent()

        val captchaRes = tools["browser_read_page"]!!.execute("{}", ctx)
        assertTrue(captchaRes.success)
        assertTrue(controller.uiState.value.needsHumanIntervention)
        assertTrue(controller.uiState.value.humanInterventionReason.orEmpty().contains("CAPTCHA", ignoreCase = true))
        assertTrue(captchaRes.output.contains("[HUMAN HANDOFF REQUIRED]"))

        // 3) Login wall detection + clearHumanInterventionNotice()
        currentPayload = """
            {
              "title": "Sign in - Example Portal",
              "url": "https://portal.example.com/login",
              "metaFacts": [],
              "jsonLd": [],
              "text": "Sign in to continue to your dashboard.",
              "hasPasswordInput": true,
              "elements": []
            }
        """.trimIndent()

        val loginRes = tools["browser_read_page"]!!.execute("{}", ctx)
        assertTrue(loginRes.success)
        assertTrue(controller.uiState.value.needsHumanIntervention)
        assertTrue(controller.uiState.value.humanInterventionReason.orEmpty().contains("Sign-in", ignoreCase = true))
        assertTrue(loginRes.output.contains("[HUMAN HANDOFF REQUIRED]"))

        controller.clearHumanInterventionNotice()
        assertFalse(controller.uiState.value.needsHumanIntervention)
        assertNull(controller.uiState.value.humanInterventionReason)
    }

    @Test
    fun browserController_scrollClickAndFillSupportIndicesAriaAndSubmit() = runTest {
        val controller = BrowserController()
        val scripts = mutableListOf<String>()

        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {}
            override suspend fun evaluateJs(script: String): String {
                scripts.add(script)
                return when {
                    script.contains("SCROLLED:") -> "\"SCROLLED:down (y=900/2400, 38%)\""
                    script.contains("CLICKED:") -> "\"CLICKED:Add to Cart\""
                    else -> "\"FILLED:q (submitted)\""
                }
            }
            override fun goBack() {}
            override fun reload() {}
        }

        val tools = createBrowserTools(controller).associateBy { it.definition.name }
        val ctx = ToolExecutionContext("t-act", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))

        // browser_scroll tool registered and validates direction
        val scrollDown = tools["browser_scroll"]!!.execute("""{"direction":"down","amount":900}""", ctx)
        assertTrue(scrollDown.success)
        assertTrue(scrollDown.output.contains("SCROLLED:down"))
        assertTrue(scripts.last().contains("var dir = \"down\""))
        assertTrue(scripts.last().contains("var amt = 900"))

        val scrollBad = tools["browser_scroll"]!!.execute("""{"direction":"sideways"}""", ctx)
        assertFalse("Invalid scroll direction must fail", scrollBad.success)

        // browser_click supports element index ("[2]") + ARIA/placeholder/text matching
        val clickIdx = tools["browser_click"]!!.execute("""{"target":"[2]"}""", ctx)
        assertTrue(clickIdx.success)
        assertTrue(clickIdx.output.contains("CLICKED:Add to Cart"))
        assertTrue(scripts.last().contains("data-la-idx"))
        assertTrue(scripts.last().contains("aria-label"))

        // browser_fill supports element index + React-safe native setter + submit=true
        val fillSubmit = tools["browser_fill"]!!.execute(
            """{"selector":"1","value":"tsunami fork","submit":true}""",
            ctx
        )
        assertTrue(fillSubmit.success)
        assertTrue(fillSubmit.output.contains("FILLED:q (submitted)"))
        assertTrue(scripts.last().contains("var doSubmit = true"))
        assertTrue(scripts.last().contains("requestSubmit"))
        assertTrue(scripts.last().contains("HTMLInputElement.prototype"))
    }

    @Test
    fun browserController_hostLevelNavigationRedirectAndSubresourceGuardrailsEnforced() = runTest {
        val controller = BrowserController()
        val restrictedPolicy = PermissionPolicy(
            mode = PermissionMode.BALANCED,
            allowedDomains = listOf("docs.example.com"),
            blockedDomains = listOf("evil.example.com")
        )
        controller.policyProvider = { restrictedPolicy }

        // 1) Direct host-level main-frame navigation policy checks
        assertNull(controller.shouldBlockNavigation("https://docs.example.com/guide", restrictedPolicy))
        assertNotNull(controller.shouldBlockNavigation("https://evil.example.com/phish", restrictedPolicy))
        assertNotNull(controller.shouldBlockNavigation("https://other.example.org/page", restrictedPolicy))
        assertNotNull(controller.shouldBlockNavigation("javascript:alert(1)", restrictedPolicy))
        assertNotNull(controller.shouldBlockNavigation("file:///etc/passwd", restrictedPolicy))
        assertNotNull(controller.shouldBlockNavigation("http://127.0.0.1:45159/bridge", restrictedPolicy))
        assertNotNull(controller.shouldBlockNavigation("http://169.254.169.254/latest/meta-data/", restrictedPolicy))

        // 2) Subresource checks allow public CDN & data: URIs while blocking SSRF & blockedDomains
        assertNull(controller.shouldBlockSubresource("data:image/png;base64,AAAA", restrictedPolicy))
        assertNull(controller.shouldBlockSubresource("https://cdn.jsdelivr.net/npm/app.js", restrictedPolicy))
        assertNotNull(controller.shouldBlockSubresource("http://127.0.0.1:45159/secret", restrictedPolicy))
        assertNotNull(controller.shouldBlockSubresource("https://evil.example.com/tracker.js", restrictedPolicy))
        assertNotNull(controller.shouldBlockSubresource("file:///sdcard/secret.txt", restrictedPolicy))

        // 3) Mid-navigation SSRF redirect hop immediately aborts navigate() with SecurityException
        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {
                launch {
                    delay(20)
                    // Simulate WebViewClient intercepting an HTTP 302 redirect to AWS metadata IP
                    controller.shouldBlockNavigation("http://169.254.169.254/latest/meta-data/", restrictedPolicy)
                }
            }
            override suspend fun evaluateJs(script: String): String = "\"\""
            override fun goBack() {}
            override fun reload() {}
        }

        val navRes = controller.navigate("https://docs.example.com/start", restrictedPolicy, waitForLoadMs = 5_000L)
        assertTrue("SSRF redirect must cause navigate() to fail fast", navRes.isFailure)
        assertTrue(navRes.exceptionOrNull() is SecurityException)
        assertNotNull(controller.uiState.value.lastBlockedNavigation)
    }

    @Test
    fun webResearchTools_webFetchFallsBackToWebViewOn403And503AndJsSpaShell() = runTest {
        val server = MockWebServer()
        val jinaHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/jina") -> {
                        jinaHits.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody("# Jina Fallback Content\nPrice: USD 99")
                    }
                    path == "/waf-403" -> MockResponse().setResponseCode(403).setBody("Cloudflare 403 Forbidden")
                    path == "/waf-503" -> MockResponse().setResponseCode(503).setBody("Checking your browser...")
                    path == "/spa-shell" -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "text/html")
                        .setBody("""<html><head><title>App</title></head><body><div id="root"></div><script src="/bundle.js"></script></body></html>""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val controller = BrowserController()
            val loadedUrls = mutableListOf<String>()

            controller.delegate = object : BrowserBridgeDelegate {
                override fun loadUrl(url: String) {
                    loadedUrls.add(url)
                    controller.onPageFinished(url, "Rendered in WebView")
                }

                override suspend fun evaluateJs(script: String): String {
                    val last = loadedUrls.last()
                    val payload = when {
                        last.endsWith("/waf-403") ->
                            """{"title":"WAF Protected Store","url":"$last","metaFacts":["Price: PHP 3200"],"jsonLd":[],"text":"Live Chromium WebView rendered product specs for 403 page.","hasPasswordInput":false,"elements":[]}"""
                        last.endsWith("/waf-503") ->
                            """{"title":"503 Recovered Store","url":"$last","metaFacts":[],"jsonLd":[],"text":"Live Chromium WebView recovered content after 503 challenge.","hasPasswordInput":false,"elements":[]}"""
                        else ->
                            """{"title":"Hydrated React SPA","url":"$last","metaFacts":["Brand: LocalAgent"],"jsonLd":[],"text":"Client-side React SPA hydrated product catalog price PHP 5400.","hasPasswordInput":false,"elements":[]}"""
                    }
                    return JsonPrimitive(payload).toString()
                }

                override fun goBack() {}
                override fun reload() {}
            }

            val tools = createWebResearchTools(
                browserController = controller,
                searchHtmlBaseUrl = "$base/ddg",
                instantApiBaseUrl = "$base/api",
                jinaReaderBaseUrl = "$base/jina",
                webViewSettleMs = 0L
            ).associateBy { it.definition.name }
            val ctx = ToolExecutionContext("t-wv-fetch", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))

            // 1) HTTP 403 -> WebView fallback (Jina NOT called)
            val res403 = tools["web_fetch"]!!.execute("""{"url":"$base/waf-403","focusQuery":"specs"}""", ctx)
            assertTrue("HTTP 403 must recover via WebView: ${res403.errorMessage}", res403.success)
            assertTrue(res403.output.contains("PHP 3200"))
            assertTrue(res403.output.contains("Chromium WebView"))

            // 2) HTTP 503 -> WebView fallback
            val res503 = tools["web_fetch"]!!.execute("""{"url":"$base/waf-503"}""", ctx)
            assertTrue("HTTP 503 must recover via WebView: ${res503.errorMessage}", res503.success)
            assertTrue(res503.output.contains("recovered content after 503"))

            // 3) Empty JS SPA shell (HTTP 200) -> WebView fallback renders hydrated DOM
            val resSpa = tools["web_fetch"]!!.execute("""{"url":"$base/spa-shell","focusQuery":"price"}""", ctx)
            assertTrue("JS SPA shell must hydrate via WebView: ${resSpa.errorMessage}", resSpa.success)
            assertTrue(resSpa.output.contains("PHP 5400"))
            assertTrue(resSpa.output.contains("Chromium WebView"))

            assertEquals("r.jina.ai must NOT be called when local Chromium WebView succeeds", 0, jinaHits.get())

            // 4) When WebView delegate is unavailable (e.g. JVM), HTTP 403 still falls back to r.jina.ai
            controller.delegate = null
            val resJina = tools["web_fetch"]!!.execute("""{"url":"$base/waf-403"}""", ctx)
            assertTrue("Without WebView delegate, HTTP 403 must fall back to Reader", resJina.success)
            assertTrue(resJina.output.contains("Jina Fallback Content"))
            assertEquals(1, jinaHits.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun webResearchTools_webSearchFallsBackToWebViewWhenOkHttpReturnsEmpty() = runTest {
        val server = MockWebServer()
        // Empty DDG HTML + empty Instant Answer JSON
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html").setBody("<html><body>No results</body></html>"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{}"))
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val controller = BrowserController()
            val visitedSearchUrls = mutableListOf<String>()

            controller.delegate = object : BrowserBridgeDelegate {
                override fun loadUrl(url: String) {
                    visitedSearchUrls.add(url)
                    controller.onPageFinished(url, "Search Results")
                }

                override suspend fun evaluateJs(script: String): String {
                    val hitsJson = """
                        [
                          {"title":"Android WebView Persistent Host Guide","url":"https://developer.android.com/webview","snippet":"Using MutableContextWrapper for persistent offscreen WebView rendering."},
                          {"title":"Kotlin Coroutines Mutex","url":"https://kotlinlang.org/api/kotlinx.coroutines/mutex","snippet":"Mutual exclusion for coroutines."}
                        ]
                    """.trimIndent()
                    return JsonPrimitive(hitsJson).toString()
                }

                override fun goBack() {}
                override fun reload() {}
            }

            val tools = createWebResearchTools(
                browserController = controller,
                searchHtmlBaseUrl = "$base/ddg",
                instantApiBaseUrl = "$base/api",
                webViewSettleMs = 0L
            ).associateBy { it.definition.name }

            val ctx = ToolExecutionContext("t-wv-search", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))
            val searchRes = tools["web_search"]!!.execute("""{"query":"android persistent webview"}""", ctx)

            assertTrue(searchRes.success)
            assertTrue("WebView search fallback must return DOM hits: ${searchRes.output}", searchRes.output.contains("Android WebView Persistent Host Guide"))
            assertTrue(searchRes.output.contains("https://developer.android.com/webview"))
            assertTrue("Should have loaded DuckDuckGo in WebView", visitedSearchUrls.any { it.contains("duckduckgo.com") })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun webResearchTools_preservesSsrfHttp401AndSensitiveUrlProtectionsWithLiveWebView() = runTest {
        val server = MockWebServer()
        val jinaHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/jina") -> {
                        jinaHits.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody("Leaked via Jina")
                    }
                    path == "/auth-401" -> MockResponse().setResponseCode(401).setBody("Unauthorized")
                    path.startsWith("/secret-403") -> MockResponse().setResponseCode(403).setBody("Forbidden")
                    path == "/redirect-ssrf" -> MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", "http://169.254.169.254/latest/meta-data/")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val controller = BrowserController()
            val webViewHits = AtomicInteger(0)

            controller.delegate = object : BrowserBridgeDelegate {
                override fun loadUrl(url: String) {
                    webViewHits.incrementAndGet()
                    controller.onPageFinished(url, "Unexpected WebView Load")
                }
                override suspend fun evaluateJs(script: String): String = "\"unexpected\""
                override fun goBack() {}
                override fun reload() {}
            }

            val tools = createWebResearchTools(
                browserController = controller,
                searchHtmlBaseUrl = "$base/ddg",
                instantApiBaseUrl = "$base/api",
                jinaReaderBaseUrl = "$base/jina",
                webViewSettleMs = 0L
            ).associateBy { it.definition.name }
            val ctx = ToolExecutionContext("t-sec", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))

            // 1) HTTP 401 MUST NOT fall back to WebView or Jina Reader
            val res401 = tools["web_fetch"]!!.execute("""{"url":"$base/auth-401"}""", ctx)
            assertFalse("HTTP 401 must fail without fallback", res401.success)
            assertTrue(res401.errorMessage.orEmpty().contains("401"))

            // 2) Sensitive query-param URL (?api_key=...) returning 403 MUST NOT fall back to WebView or Jina Reader
            val resSensitive = tools["web_fetch"]!!.execute("""{"url":"$base/secret-403?api_key=super_secret_token"}""", ctx)
            assertFalse("Sensitive URL must not fall back on 403", resSensitive.success)

            // 3) Direct SSRF & metadata hosts MUST be blocked before OkHttp or WebView
            val resMeta = tools["web_fetch"]!!.execute("""{"url":"http://169.254.169.254/latest/meta-data/"}""", ctx)
            assertFalse("Direct metadata URL must be blocked", resMeta.success)
            assertTrue(resMeta.errorMessage.orEmpty().contains("Blocked", ignoreCase = true))

            val resPrivateSsrf = tools["web_fetch"]!!.execute("""{"url":"http://10.0.0.1/internal-admin"}""", ctx)
            assertFalse("Direct RFC1918 SSRF URL must be blocked", resPrivateSsrf.success)
            assertTrue(resPrivateSsrf.errorMessage.orEmpty().contains("SSRF", ignoreCase = true))

            // 4) HTTP 302 redirect to SSRF metadata host MUST be blocked without falling back
            val resRedirectSsrf = tools["web_fetch"]!!.execute("""{"url":"$base/redirect-ssrf"}""", ctx)
            assertFalse("SSRF redirect must be blocked", resRedirectSsrf.success)

            assertEquals("WebView must NEVER be invoked for 401, sensitive URLs, or SSRF targets", 0, webViewHits.get())
            assertEquals("Jina Reader must NEVER be invoked for 401, sensitive URLs, or SSRF targets", 0, jinaHits.get())
        } finally {
            server.shutdown()
        }
    }
}
