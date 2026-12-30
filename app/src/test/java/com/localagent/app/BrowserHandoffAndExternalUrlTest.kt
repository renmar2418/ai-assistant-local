package com.localagent.app

import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.tools.BrowserBridgeDelegate
import com.localagent.app.core.tools.BrowserController
import com.localagent.app.core.tools.BrowserInterventionKind
import com.localagent.app.core.tools.BrowserNavigationSource
import com.localagent.app.core.tools.BrowserUiState
import com.localagent.app.ui.sanitizeExternalHttpUrl
import com.localagent.app.ui.screens.resolveBrowserInterventionBanner
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserHandoffAndExternalUrlTest {

    @Test
    fun manualNavigationToLoginPage_doesNotTriggerAgentInitiatedHandoff() = runTest {
        val controller = BrowserController()
        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {
                controller.onPageStarted(url)
                controller.onPageFinished(url, "Sign in - Google Accounts")
            }
            override suspend fun evaluateJs(script: String): String = "\"\""
            override fun goBack() {}
            override fun reload() {}
        }

        val policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED)
        val res = controller.navigate(
            url = "https://accounts.google.com/v3/signin",
            policy = policy,
            source = BrowserNavigationSource.MANUAL
        )
        assertTrue(res.isSuccess)
        val ui = controller.uiState.value
        assertTrue(ui.needsHumanIntervention)
        assertEquals(BrowserInterventionKind.AUTH_WALL, ui.humanInterventionKind)
        assertFalse("Manual browsing must not mark isAgentInitiatedHandoff", ui.isAgentInitiatedHandoff)

        val banner = resolveBrowserInterventionBanner(ui, canOpenExternal = true)
        assertNotNull(banner)
        assertFalse("Manual auth-wall banner must not show Resume Agent", banner!!.showResumeAgent)
        assertTrue(banner.showOpenInBrowser)
        assertFalse("Manual auth-wall should use calm non-error style", banner.useErrorStyle)
        assertFalse(
            "In-browser banner must never tell user to open the Live Browser overlay",
            banner.message.contains("open the Live Browser overlay", ignoreCase = true)
        )
    }

    @Test
    fun agentNavigationToLoginPage_setsAgentHandoffAndPreservesAcrossOAuthRedirect() = runTest {
        val controller = BrowserController()
        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {
                controller.onPageStarted(url)
                controller.onPageFinished(url, "Sign in - Portal")
            }
            override suspend fun evaluateJs(script: String): String = "\"\""
            override fun goBack() {}
            override fun reload() {}
        }

        val policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED)
        val res = controller.navigate(
            url = "https://console.example.com/login",
            policy = policy,
            source = BrowserNavigationSource.AGENT
        )
        assertTrue(res.isSuccess)
        assertTrue(controller.uiState.value.needsHumanIntervention)
        assertTrue(controller.uiState.value.isAgentInitiatedHandoff)

        // OAuth redirect after agent navigation finishes should preserve agent handoff flag
        controller.onPageStarted("https://accounts.google.com/o/oauth2/v2/auth")
        controller.onPageFinished("https://accounts.google.com/o/oauth2/v2/auth", "Sign in - Google Accounts")
        assertTrue(controller.uiState.value.needsHumanIntervention)
        assertTrue(
            "OAuth redirect during active agent handoff must preserve isAgentInitiatedHandoff",
            controller.uiState.value.isAgentInitiatedHandoff
        )

        val banner = resolveBrowserInterventionBanner(controller.uiState.value, canOpenExternal = true)
        assertNotNull(banner)
        assertTrue("Agent-initiated handoff must show Resume Agent", banner!!.showResumeAgent)
        assertTrue(banner.useErrorStyle)
        assertFalse(banner.message.contains("open the Live Browser overlay", ignoreCase = true))

        // Navigating to an authenticated non-login page clears intervention and handoff state
        controller.onPageStarted("https://console.example.com/dashboard")
        controller.onPageFinished("https://console.example.com/dashboard", "Dashboard")
        assertFalse(controller.uiState.value.needsHumanIntervention)
        assertFalse(controller.uiState.value.isAgentInitiatedHandoff)
        assertNull(controller.uiState.value.humanInterventionKind)
    }

    @Test
    fun clearHumanInterventionNotice_suppressesDuplicateOnPageFinishedForSameUrl() {
        val controller = BrowserController()
        val loginUrl = "https://accounts.google.com/signin"
        controller.onPageStarted(loginUrl)
        controller.onPageFinished(loginUrl, "Sign in - Google Accounts")
        assertTrue(controller.uiState.value.needsHumanIntervention)

        controller.clearHumanInterventionNotice()
        assertFalse(controller.uiState.value.needsHumanIntervention)
        assertNull(controller.uiState.value.humanInterventionKind)
        assertFalse(controller.uiState.value.isAgentInitiatedHandoff)

        // Duplicate/late onPageFinished for the exact same URL must not resurrect dismissed banner
        controller.onPageFinished(loginUrl, "Sign in - Google Accounts")
        assertFalse("Dismissed banner must stay dismissed on duplicate onPageFinished", controller.uiState.value.needsHumanIntervention)

        // Navigating to a different auth URL re-enables detection
        val nextAuthUrl = "https://github.com/login"
        controller.onPageStarted(nextAuthUrl)
        controller.onPageFinished(nextAuthUrl, "Sign in to GitHub")
        assertTrue(controller.uiState.value.needsHumanIntervention)
    }

    @Test
    fun manualReadPage_doesNotSetAgentInitiatedHandoff() = runTest {
        val controller = BrowserController()
        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {}
            override suspend fun evaluateJs(script: String): String {
                val payload = """{"title":"Sign in","url":"https://console.example.com/login","metaFacts":[],"jsonLd":[],"text":"Sign in to continue","hasPasswordInput":true,"elements":[]}"""
                return JsonPrimitive(payload).toString()
            }
            override fun goBack() {}
            override fun reload() {}
        }

        val res = controller.readPageText(fromAgent = false)
        assertTrue(res.isSuccess)
        assertTrue(controller.uiState.value.needsHumanIntervention)
        assertFalse("Manual RAG clip readPageText(fromAgent = false) must not mark agent handoff", controller.uiState.value.isAgentInitiatedHandoff)
    }

    @Test
    fun detectHumanInterventionDetail_detectsSignupBlockWithoutFalsePositivesOnLongDocs() {
        val urlBlock = BrowserController.detectHumanInterventionDetail(
            url = "https://console.groq.com/error?code=signup_blocked",
            title = "GroqCloud",
            bodyText = "Unable to sign up. Code signup_blocked."
        )
        assertNotNull(urlBlock)
        assertEquals(BrowserInterventionKind.SIGNUP_BLOCK, urlBlock!!.kind)

        val shortPageBlock = BrowserController.detectHumanInterventionDetail(
            url = "https://console.groq.com/signup",
            title = "Unable to complete sign up",
            bodyText = "We could not create your account right now. Code signup_blocked."
        )
        assertNotNull(shortPageBlock)
        assertEquals(BrowserInterventionKind.SIGNUP_BLOCK, shortPageBlock!!.kind)

        // Long documentation article mentioning signup_blocked must not false-positive
        val longDocBody = "Troubleshooting API providers. ".repeat(100) + "Sometimes providers return signup_blocked."
        val docCheck = BrowserController.detectHumanInterventionDetail(
            url = "https://docs.example.com/troubleshooting",
            title = "Troubleshooting Guide",
            bodyText = longDocBody
        )
        assertNull("Long documentation page must not false-positive as SIGNUP_BLOCK", docCheck)

        // Banner guidance for SIGNUP_BLOCK mentions system browser and VPN without overlay contradiction
        val manualBanner = resolveBrowserInterventionBanner(
            BrowserUiState(
                currentUrl = "https://console.groq.com/error?code=signup_blocked",
                needsHumanIntervention = true,
                humanInterventionReason = urlBlock.toolReason,
                humanInterventionKind = BrowserInterventionKind.SIGNUP_BLOCK,
                isAgentInitiatedHandoff = false
            ),
            canOpenExternal = true
        )
        assertNotNull(manualBanner)
        assertTrue(manualBanner!!.useErrorStyle)
        assertFalse(manualBanner.showResumeAgent)
        assertTrue(manualBanner.message.contains("system browser", ignoreCase = true))
        assertTrue(manualBanner.message.contains("VPN", ignoreCase = true))
        assertFalse(manualBanner.message.contains("open the Live Browser overlay", ignoreCase = true))
    }

    @Test
    fun resolveBrowserInterventionBanner_neverContradictsInBrowserContextAcrossAllKinds() {
        for (kind in BrowserInterventionKind.entries) {
            for (agent in listOf(false, true)) {
                val state = BrowserUiState(
                    currentUrl = "https://accounts.google.com/signin",
                    needsHumanIntervention = true,
                    humanInterventionReason = "Fallback reason",
                    humanInterventionKind = kind,
                    isAgentInitiatedHandoff = agent
                )
                val banner = resolveBrowserInterventionBanner(state, canOpenExternal = true)
                assertNotNull("Expected banner for kind=$kind agent=$agent", banner)
                assertFalse(
                    "Banner for kind=$kind agent=$agent must never say 'open the Live Browser overlay': ${banner!!.message}",
                    banner.message.contains("open the Live Browser overlay", ignoreCase = true)
                )
                assertEquals(agent, banner.showResumeAgent)
                assertTrue(banner.showOpenInBrowser)
            }
        }
    }

    @Test
    fun sanitizeExternalHttpUrl_enforcesStrictHttpAndHttpsAllowlist() {
        assertEquals("https://console.groq.com/keys", sanitizeExternalHttpUrl("https://console.groq.com/keys"))
        assertEquals("https://console.groq.com/keys", sanitizeExternalHttpUrl("  https://console.groq.com/keys  "))
        assertEquals("http://example.com/docs?q=1#top", sanitizeExternalHttpUrl("http://example.com/docs?q=1#top"))

        assertNull(sanitizeExternalHttpUrl(""))
        assertNull(sanitizeExternalHttpUrl("   "))
        assertNull(sanitizeExternalHttpUrl("about:blank"))
        assertNull(sanitizeExternalHttpUrl("javascript:alert(1)"))
        assertNull(sanitizeExternalHttpUrl("file:///etc/passwd"))
        assertNull(sanitizeExternalHttpUrl("content://com.localagent.app/file"))
        assertNull(sanitizeExternalHttpUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(sanitizeExternalHttpUrl("data:text/html,<script>alert(1)</script>"))
        assertNull(sanitizeExternalHttpUrl("https://"))
        assertNull(sanitizeExternalHttpUrl("https://example.com/bad\nheader"))
        assertNull(sanitizeExternalHttpUrl("https://example.com/bad\rheader"))
        assertNull(sanitizeExternalHttpUrl("https://example.com/bad\theader"))
    }
}
