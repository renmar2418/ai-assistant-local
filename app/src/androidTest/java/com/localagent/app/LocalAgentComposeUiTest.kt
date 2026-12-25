package com.localagent.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.localagent.app.ui.MainActivity
import org.junit.Rule
import org.junit.Test

/**
 * On-device Jetpack Compose UI smoke suite for the Google Antigravity Mobile Layout
 * (slide-out sidebar, live streaming chatbox, Auto/Fast/Planning modes, HITL flow).
 */
class LocalAgentComposeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun sidebarNavigatesAcrossAllWorkspaceViews() {
        composeRule.onNodeWithText("AI Assistant Local").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Shell").performClick()
        composeRule.onNodeWithText("Built-in Terminal").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Web").performClick()
        composeRule.onNodeWithText("Ingest Page to RAG").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Files").performClick()
        composeRule.onNodeWithText("Files & Local RAG").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Models").performClick()
        composeRule.onNodeWithText("Discover").assertIsDisplayed()
        composeRule.onNodeWithText("Providers").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Lab").performClick()
        composeRule.onNodeWithText("Appearance").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Chat").performClick()
        composeRule.onNodeWithText("Ask anything...").assertIsDisplayed()
    }

    @Test
    fun antigravityChatboxSheetsAndHitlApprovalFlow() {
        // Open [+] Tools & Context sheet -> check Auto/Fast/Planning + GitHub
        composeRule.onNodeWithContentDescription("Tools and attachments").performClick()
        composeRule.onNodeWithText("Tools & Context").assertIsDisplayed()
        composeRule.onNodeWithText("Auto").assertIsDisplayed()
        composeRule.onNodeWithText("Fast").assertIsDisplayed()
        composeRule.onNodeWithText("Planning").assertIsDisplayed()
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
        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Shell").performClick()
        composeRule.onNodeWithText("calc (12+8)*5").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("100").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun labScreenShowsGitHubUpdatesAndEvalRunner() {
        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Lab").performClick()
        composeRule.onNodeWithText("GitHub & App Updates").assertIsDisplayed()
        composeRule.onNodeWithText("Check Updates").assertIsDisplayed()
        composeRule.onNodeWithText("Run Suite").assertIsDisplayed()
    }
}
