package com.localagent.app.ui.screens

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBoxValue
import com.localagent.app.ui.AppBackAction
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.resolveBackStackAction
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
}
