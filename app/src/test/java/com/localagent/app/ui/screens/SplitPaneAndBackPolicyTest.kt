package com.localagent.app.ui.screens

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.ui.unit.dp
import com.localagent.app.ui.AppBackAction
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.resolveBackStackAction
import com.localagent.app.ui.screens.chat.computeComposerToolbarLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit verification for P1-05 (split-pane gating), P1-06 (system back priority),
 * and P2-08 (swipe-to-delete resting background guard).
 */
class SplitPaneAndBackPolicyTest {

    @Test
    fun shouldShowTwoPaneInspector_respectsOrientationAndWidthBreakpoints() {
        // Phone portrait (411dp): never split pane
        assertFalse(shouldShowTwoPaneInspector(widthDp = 411, isLandscape = false, hasActiveOverlay = true))
        // 600dp portrait (P1-05 regression): fall back to overlay sheet so composer & actions never crush
        assertFalse(shouldShowTwoPaneInspector(widthDp = 600, isLandscape = false, hasActiveOverlay = true))
        // Compact landscape multi-window (< 560dp): fall back to overlay sheet to preserve minimum pane floors
        assertFalse(shouldShowTwoPaneInspector(widthDp = 520, isLandscape = true, hasActiveOverlay = true))
        assertFalse(shouldShowTwoPaneInspector(widthDp = 559, isLandscape = true, hasActiveOverlay = true))
        // 560dp+ landscape: side-by-side split inspector allowed
        assertTrue(shouldShowTwoPaneInspector(widthDp = 560, isLandscape = true, hasActiveOverlay = true))
        // 600dp landscape: side-by-side split inspector allowed
        assertTrue(shouldShowTwoPaneInspector(widthDp = 600, isLandscape = true, hasActiveOverlay = true))
        // Tablet portrait (840dp+): side-by-side split inspector allowed
        assertTrue(shouldShowTwoPaneInspector(widthDp = 840, isLandscape = false, hasActiveOverlay = true))
        // Tablet landscape (1024dp): side-by-side split inspector allowed
        assertTrue(shouldShowTwoPaneInspector(widthDp = 1024, isLandscape = true, hasActiveOverlay = true))
        // No active overlay: never show split pane regardless of width/orientation
        assertFalse(shouldShowTwoPaneInspector(widthDp = 600, isLandscape = true, hasActiveOverlay = false))
        assertFalse(shouldShowTwoPaneInspector(widthDp = 1024, isLandscape = true, hasActiveOverlay = false))
        assertFalse(shouldShowTwoPaneInspector(widthDp = 840, isLandscape = false, hasActiveOverlay = false))
    }

    @Test
    fun resolveBackStackAction_enforcesDrawerThenOverlayThenTabThenExit() {
        // Drawer always takes highest priority
        assertEquals(
            AppBackAction.CLOSE_DRAWER,
            resolveBackStackAction(isDrawerOpen = true, hasChatOverlay = true, activeTab = AppTab.SETTINGS)
        )
        assertEquals(
            AppBackAction.CLOSE_DRAWER,
            resolveBackStackAction(isDrawerOpen = true, hasChatOverlay = false, activeTab = AppTab.CHAT)
        )
        // Overlay on Chat closes before exiting app; overlay flag on another tab returns to Chat
        assertEquals(
            AppBackAction.DISMISS_CHAT_OVERLAY,
            resolveBackStackAction(isDrawerOpen = false, hasChatOverlay = true, activeTab = AppTab.CHAT)
        )
        assertEquals(
            AppBackAction.NAVIGATE_TO_CHAT,
            resolveBackStackAction(isDrawerOpen = false, hasChatOverlay = true, activeTab = AppTab.MODELS)
        )
        // Non-Chat tab returns to Chat
        assertEquals(
            AppBackAction.NAVIGATE_TO_CHAT,
            resolveBackStackAction(isDrawerOpen = false, hasChatOverlay = false, activeTab = AppTab.SETTINGS)
        )
        // Only exit app when on Chat with drawer and overlays closed
        assertEquals(
            AppBackAction.EXIT_APP,
            resolveBackStackAction(isDrawerOpen = false, hasChatOverlay = false, activeTab = AppTab.CHAT)
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun shouldRenderSwipeDeleteBackground_onlyWhenEndToStartSwipeActive() {
        // Resting / settled row must not show red delete background or trash icon
        assertFalse(
            shouldRenderSwipeDeleteBackground(
                dismissDirection = SwipeToDismissBoxValue.Settled,
                targetValue = SwipeToDismissBoxValue.Settled,
                currentValue = SwipeToDismissBoxValue.Settled
            )
        )
        // Opposite direction must not trigger delete background
        assertFalse(
            shouldRenderSwipeDeleteBackground(
                dismissDirection = SwipeToDismissBoxValue.StartToEnd,
                targetValue = SwipeToDismissBoxValue.Settled,
                currentValue = SwipeToDismissBoxValue.Settled
            )
        )
        // Active EndToStart drag before crossing threshold reveals delete background
        assertTrue(
            shouldRenderSwipeDeleteBackground(
                dismissDirection = SwipeToDismissBoxValue.EndToStart,
                targetValue = SwipeToDismissBoxValue.Settled,
                currentValue = SwipeToDismissBoxValue.Settled
            )
        )
        // Crossing EndToStart threshold reveals delete background
        assertTrue(
            shouldRenderSwipeDeleteBackground(
                dismissDirection = SwipeToDismissBoxValue.EndToStart,
                targetValue = SwipeToDismissBoxValue.EndToStart,
                currentValue = SwipeToDismissBoxValue.Settled
            )
        )
        // Settled in EndToStart state reveals delete background
        assertTrue(
            shouldRenderSwipeDeleteBackground(
                dismissDirection = SwipeToDismissBoxValue.Settled,
                targetValue = SwipeToDismissBoxValue.Settled,
                currentValue = SwipeToDismissBoxValue.EndToStart
            )
        )
    }

    @Test
    fun clampSplitWeight_enforcesMinimumChatAndInspectorPaneWidths() {
        // 600dp total (592dp usable): Chat >= 280dp (0.473f), Inspector >= 260dp (max 0.561f)
        val min600 = clampSplitWeight(requestedWeight = 0.20f, totalWidthDp = 600)
        val max600 = clampSplitWeight(requestedWeight = 0.90f, totalWidthDp = 600)
        assertEquals(280f / (600 - SPLIT_DIVIDER_WIDTH_DP), min600, 0.002f)
        assertEquals((600 - SPLIT_DIVIDER_WIDTH_DP - 260f) / (600 - SPLIT_DIVIDER_WIDTH_DP), max600, 0.002f)
        assertTrue("Chat pane width at 600dp must be >= 280dp", min600 * (600 - SPLIT_DIVIDER_WIDTH_DP) >= MIN_CHAT_PANE_WIDTH_DP - 0.1f)
        assertTrue("Inspector pane width at 600dp must be >= 260dp", (1f - max600) * (600 - SPLIT_DIVIDER_WIDTH_DP) >= MIN_INSPECTOR_PANE_WIDTH_DP - 0.1f)

        // 840dp total (832dp usable): floor 0.35f, max 572/832 = 0.6875f
        val min840 = clampSplitWeight(requestedWeight = 0.10f, totalWidthDp = 840)
        val max840 = clampSplitWeight(requestedWeight = 0.95f, totalWidthDp = 840)
        assertEquals(0.35f, min840, 0.001f)
        assertEquals((840 - SPLIT_DIVIDER_WIDTH_DP - 260f) / (840 - SPLIT_DIVIDER_WIDTH_DP), max840, 0.002f)

        // 1024dp total (1016dp usable): floor 0.35f, ceiling 0.72f
        val min1024 = clampSplitWeight(requestedWeight = 0.10f, totalWidthDp = 1024)
        val max1024 = clampSplitWeight(requestedWeight = 0.95f, totalWidthDp = 1024)
        assertEquals(0.35f, min1024, 0.001f)
        assertEquals(0.72f, max1024, 0.001f)

        // Mid-range weight passes through unchanged
        assertEquals(0.54f, clampSplitWeight(requestedWeight = 0.54f, totalWidthDp = 840), 0.0001f)
    }

    @Test
    fun computeComposerToolbarLayout_adaptsMarginsButtonSizesAndPermissionLabelToPaneWidth() {
        val narrow280 = computeComposerToolbarLayout(paneWidthDp = 280)
        assertTrue(narrow280.adaptive.isNarrow)
        assertEquals(8.dp, narrow280.adaptive.composerOuterHorizontal)
        assertEquals(32.dp, narrow280.adaptive.composerButtonSize)
        assertEquals(34.dp, narrow280.adaptive.composerSendSize)
        assertEquals(30.dp, narrow280.adaptive.composerPillHeight)
        assertFalse("Permission text label must hide below 328dp to protect Send button", narrow280.showPermissionLabel)

        val threshold328 = computeComposerToolbarLayout(paneWidthDp = 328)
        assertTrue(threshold328.adaptive.isNarrow)
        assertTrue("Permission text label appears at >= 328dp", threshold328.showPermissionLabel)

        val expanded600 = computeComposerToolbarLayout(paneWidthDp = 600)
        assertFalse(expanded600.adaptive.isNarrow)
        assertTrue(expanded600.adaptive.isExpanded)
        assertEquals(20.dp, expanded600.adaptive.composerOuterHorizontal)
        assertTrue(expanded600.showPermissionLabel)
    }
}
