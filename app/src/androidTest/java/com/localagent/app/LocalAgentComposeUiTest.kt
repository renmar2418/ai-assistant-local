package com.localagent.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.localagent.app.ui.MainActivity
import org.junit.Rule
import org.junit.Test

/**
 * On-device Jetpack Compose UI smoke suite for the Antigravity-style floating chatbox,
 * adaptive Light/Dark theme, and 3-tab Models Studio.
 */
class LocalAgentComposeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun allSixTabsNavigateCleanly() {
        composeRule.onNodeWithText("AI Assistant Local").assertIsDisplayed()

        composeRule.onNodeWithText("Shell").performClick()
        composeRule.onNodeWithText("Built-in Terminal").assertIsDisplayed()

        composeRule.onNodeWithText("Web").performClick()
        composeRule.onNodeWithText("Ingest Page to RAG").assertIsDisplayed()

        composeRule.onNodeWithText("Files").performClick()
        composeRule.onNodeWithText("Files & Local RAG").assertIsDisplayed()

        composeRule.onNodeWithText("Models").performClick()
        composeRule.onNodeWithText("Discover").assertIsDisplayed()
        composeRule.onNodeWithText("Providers").assertIsDisplayed()

        composeRule.onNodeWithText("Lab").performClick()
        composeRule.onNodeWithText("Control, MCP & Eval Lab").assertIsDisplayed()
        composeRule.onNodeWithText("Appearance").assertIsDisplayed()

        composeRule.onNodeWithText("Chat").performClick()
        composeRule.onNodeWithText("AI Assistant Local").assertIsDisplayed()
    }

    @Test
    fun antigravityChatboxSheetsAndHitlApprovalFlow() {
        // Open [+] Tools & Context sheet
        composeRule.onNodeWithContentDescription("Tools and attachments").performClick()
        composeRule.onNodeWithText("Tools & Context").assertIsDisplayed()
        composeRule.onNodeWithText("GitHub").assertIsDisplayed()
        composeRule.onNodeWithText("Tools & Context").performTouchInput { swipeDown() }

        // Open [Mode ▾] sheet
        composeRule.onNodeWithText("Sandboxed").performClick()
        composeRule.onNodeWithText("Permission Mode").assertIsDisplayed()
        composeRule.onNodeWithText("Unrestricted").assertIsDisplayed()
        composeRule.onNodeWithText("Sandboxed").performClick()

        // Send a write request in Sandboxed mode -> inline HITL approval card
        composeRule.onNodeWithText("Ask anything...").performTextInput("Create file ui_smoke.txt")
        composeRule.onNodeWithContentDescription("Send").performClick()

        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithText("Approve & Resume").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Approve & Resume").performClick()

        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithText("Completed using local tools:", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun builtInTerminalRunsCalcCommand() {
        composeRule.onNodeWithText("Shell").performClick()
        composeRule.onNodeWithText("calc (12+8)*5").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("100").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun labScreenShowsGitHubUpdatesAndEvalRunner() {
        composeRule.onNodeWithText("Lab").performClick()
        composeRule.onNodeWithText("GitHub & App Updates").assertIsDisplayed()
        composeRule.onNodeWithText("Check Updates").assertIsDisplayed()
        composeRule.onNodeWithText("Run Suite").assertIsDisplayed()
    }
}
