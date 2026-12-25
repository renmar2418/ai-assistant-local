package com.localagent.app

import com.localagent.app.core.github.AppUpdater
import com.localagent.app.core.github.GitHubClient
import com.localagent.app.core.github.createGitHubTools
import com.localagent.app.core.graph.ControlsDecision
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.model.*
import com.localagent.app.core.tools.ToolRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class GitHubAndUpdaterTest {

    @Test
    fun semverComparisonHandlesStandardAndEdgeCases() {
        assertTrue(AppUpdater.isNewerVersion("v1.0.1", "1.0.0"))
        assertTrue(AppUpdater.isNewerVersion("v2.0.0", "1.9.9"))
        assertTrue(AppUpdater.isNewerVersion("1.2.0", "v1.1.9"))
        assertTrue(AppUpdater.isNewerVersion("v1.0.1-rc.1", "1.0.0"))
        assertFalse(AppUpdater.isNewerVersion("v1.0.0", "1.0.0"))
        assertFalse(AppUpdater.isNewerVersion("v0.9.9", "1.0.0"))
        assertFalse(AppUpdater.isNewerVersion("invalid", "1.0.0"))
    }

    @Test
    fun parsesLatestReleaseJsonWithApkAsset() {
        val sampleJson = """
            {
              "tag_name": "v1.2.0",
              "name": "AI Assistant Local v1.2.0",
              "body": "Added native llama.cpp inference",
              "html_url": "https://github.com/renmar2418/ai-assistant-local/releases/tag/v1.2.0",
              "published_at": "2026-12-25T00:00:00Z",
              "assets": [
                {
                  "name": "ai-assistant-local-v1.2.0-arm64-llama.apk",
                  "size": 45123456,
                  "browser_download_url": "https://github.com/renmar2418/ai-assistant-local/releases/download/v1.2.0/ai-assistant-local-v1.2.0-arm64-llama.apk"
                }
              ]
            }
        """.trimIndent()
        val info = GitHubClient.parseLatestReleaseJson(sampleJson)
        assertEquals("v1.2.0", info.tagName)
        assertEquals("ai-assistant-local-v1.2.0-arm64-llama.apk", info.apkAssetName)
        assertEquals(45123456L, info.apkSizeBytes)
        assertTrue(info.apkDownloadUrl!!.endsWith(".apk"))
        assertEquals(1, info.apkAssets.size)
    }

    @Test
    fun parsesMultiApkReleaseAndSelectsBestAbiAsset() {
        val sampleJson = """
            {
              "tag_name": "v1.0.2",
              "name": "AI Assistant Local v1.0.2",
              "body": "arm64 + universal APKs",
              "html_url": "https://github.com/renmar2418/ai-assistant-local/releases/tag/v1.0.2",
              "published_at": "2026-12-25T03:00:00Z",
              "assets": [
                {
                  "name": "ai-assistant-local-v1.0.2-universal-llama.apk",
                  "size": 25000000,
                  "browser_download_url": "https://example.com/universal.apk"
                },
                {
                  "name": "ai-assistant-local-v1.0.2-arm64-llama.apk",
                  "size": 19340000,
                  "browser_download_url": "https://example.com/arm64.apk"
                }
              ]
            }
        """.trimIndent()
        val info = GitHubClient.parseLatestReleaseJson(sampleJson)
        assertEquals(2, info.apkAssets.size)
        assertEquals("ai-assistant-local-v1.0.2-arm64-llama.apk", info.apkAssetName)

        assertEquals(
            "ai-assistant-local-v1.0.2-arm64-llama.apk",
            AppUpdater.selectBestApkAsset(info.apkAssets, listOf("arm64-v8a", "armeabi-v7a"))?.name
        )
        assertEquals(
            "ai-assistant-local-v1.0.2-universal-llama.apk",
            AppUpdater.selectBestApkAsset(info.apkAssets, listOf("x86_64", "x86"))?.name
        )
        assertEquals(
            "ai-assistant-local-v1.0.2-universal-llama.apk",
            AppUpdater.selectBestApkAsset(info.apkAssets, listOf("armeabi-v7a"))?.name
        )
    }

    @Test
    fun controlsNodeGovernsGitHubReadWriteAndToggles() = runTest {
        val registry = ToolRegistry().apply {
            registerAll(createGitHubTools(GitHubClient()))
        }
        val ctrl = ControlsNode(registry)
        val base = AgentGraphState("t-gh", "tr-gh", "check github")

        val readCall = ToolCallRequest("gh1", "github_read_file", """{"path":"README.md"}""")
        val issueCall = ToolCallRequest("gh2", "github_create_issue", """{"title":"Bug report","body":"Details"}""")

        // Sandboxed allows read, pauses write
        assertTrue(ctrl.evaluate(base.copy(policy = PermissionPolicy(mode = PermissionMode.SANDBOXED)), readCall) is ControlsDecision.Allow)
        assertTrue(ctrl.evaluate(base.copy(policy = PermissionPolicy(mode = PermissionMode.SANDBOXED)), issueCall) is ControlsDecision.RequireApproval)

        // Balanced also pauses network write
        assertTrue(ctrl.evaluate(base.copy(policy = PermissionPolicy(mode = PermissionMode.BALANCED)), issueCall) is ControlsDecision.RequireApproval)

        // Lethal Trifecta flags github_create_issue when tainted
        val tainted = base.copy(untrustedTaint = true, privateDataTaint = true, policy = PermissionPolicy(mode = PermissionMode.BALANCED))
        val verdict = ctrl.evaluate(tainted, issueCall)
        assertTrue(verdict is ControlsDecision.RequireApproval && verdict.approval.lethalTrifectaFlagged)

        // Toggling GitHub OFF blocks even in Unrestricted mode
        val offPolicy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED, toggles = ToolToggles(githubEnabled = false))
        assertTrue(ctrl.evaluate(base.copy(policy = offPolicy), readCall) is ControlsDecision.Deny)
        assertTrue(ctrl.evaluate(base.copy(policy = offPolicy), issueCall) is ControlsDecision.Deny)
    }
}
