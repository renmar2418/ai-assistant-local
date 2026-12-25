package com.localagent.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.localagent.app.ui.MainActivity
import org.junit.Rule
import org.junit.Test

/**
 * On-device Jetpack Compose UI smoke suite for the v1.4.0 Pure Chat-First Harness Layout
 * (3-item Hick's Law sidebar, in-chat Browser/CLI/Files overlays, `/` skills palette, HITL flow).
 */
class LocalAgentComposeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun sidebarNavigatesAcrossPureChatFirstDestinations() {
        composeRule.onNodeWithText("AI Assistant Local").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Models").performClick()
        composeRule.onNodeWithText("Discover").assertIsDisplayed()
        composeRule.onNodeWithText("Providers").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Lab").performClick()
        composeRule.onNodeWithText("Appearance").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Chat").performClick()
        composeRule.onNodeWithText("Ask anything or type /grill-me...").assertIsDisplayed()
    }

    @Test
    fun inChatCliOverlayRunsCalcCommand() {
        composeRule.onNodeWithContentDescription("Tools and attachments").performClick()
        composeRule.onNodeWithText("CLI").performClick()
        composeRule.onNodeWithText("Built-in CLI").assertIsDisplayed()
        composeRule.onNodeWithText("calc (12+8)*5").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("100").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun antigravityChatboxSheetsAndHitlApprovalFlow() {
        composeRule.onNodeWithContentDescription("Tools and attachments").performClick()
        composeRule.onNodeWithText("Tools & Context").assertIsDisplayed()
        composeRule.onNodeWithText("Open Live Tool Overlay").assertIsDisplayed()
        composeRule.onNodeWithText("Auto").assertIsDisplayed()
        composeRule.onNodeWithText("Tools & Context").performTouchInput { swipeDown() }

        composeRule.onNodeWithText("Sandboxed").performClick()
        composeRule.onNodeWithText("Permission Mode").assertIsDisplayed()
        composeRule.onNodeWithText("Unrestricted").assertIsDisplayed()
        composeRule.onNodeWithText("Sandboxed").performClick()

        composeRule.onNodeWithText("Ask anything or type /grill-me...").performTextInput("Create file ui_smoke.txt")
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
    fun labScreenShowsGitHubUpdatesAndEvalRunner() {
        composeRule.onNodeWithContentDescription("Open sidebar").performClick()
        composeRule.onNodeWithText("Lab").performClick()
        composeRule.onNodeWithText("GitHub & App Updates").assertIsDisplayed()
        composeRule.onNodeWithText("Check Updates").assertIsDisplayed()
        composeRule.onNodeWithText("Run Suite").assertIsDisplayed()
    }
}
