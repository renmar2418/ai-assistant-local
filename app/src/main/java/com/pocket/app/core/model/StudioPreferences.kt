package com.pocket.app.core.model

import kotlinx.serialization.Serializable

/**
 * Interface layout mode inspired by Antigravity Settings -> General -> Interface Layout.
 * - [SOFTWARE_ENGINEERING]: Full IDE workflow with Terminal, Bridges, Localhost Preview, and Marketplace.
 * - [KNOWLEDGE_WORK]: Focused research & writing layout that de-emphasizes developer-only tool chrome.
 */
@Serializable
enum class InterfaceLayoutMode(val label: String, val description: String) {
    SOFTWARE_ENGINEERING(
        label = "Full Harness (Developer)",
        description = "All tools enabled: Terminal, Quick Keys, Local App Preview, Device Bridges, and Marketplace."
    ),
    KNOWLEDGE_WORK(
        label = "Everyday & Research",
        description = "Clean, focused workspace centered on Chat, Documents, Voice, and Smart File Memory."
    )
}

/**
 * Persisted Chat & Terminal input bar visibility controls.
 */
@Serializable
data class ChatInputBarPrefs(
    val showPermissionsSelector: Boolean = true,
    val showVoiceButton: Boolean = true,
    val showTerminalExtraKeys: Boolean = true
)

/**
 * Privacy preferences for masking account labels, repo owners, and host details in UI surfaces.
 */
@Serializable
data class PrivacyPrefs(
    val hideAccountDetails: Boolean = false
)

/**
 * Smart foreground service and WakeLock power management preferences.
 */
@Serializable
data class PowerControlPrefs(
    val wakeLockOnDemand: Boolean = true,
    val idleAutoStopMinutes: Int = 15,
    val swipeToStopEnabled: Boolean = true
) {
    companion object {
        val ALLOWED_IDLE_MINUTES = listOf(0, 5, 15, 30, 60)
    }
}

/**
 * Launcher icon variant controlled via manifest `<activity-alias>` components.
 */
@Serializable
enum class LauncherIconVariant(val label: String) {
    DEFAULT("Studio Default"),
    DARK("Obsidian Dark"),
    LIGHT("Paper Light")
}

/**
 * Consolidated Studio UX, layout, privacy, power, and browser display preferences.
 */
@Serializable
data class StudioUxPreferences(
    val layoutMode: InterfaceLayoutMode = InterfaceLayoutMode.SOFTWARE_ENGINEERING,
    val inputBar: ChatInputBarPrefs = ChatInputBarPrefs(),
    val privacy: PrivacyPrefs = PrivacyPrefs(),
    val power: PowerControlPrefs = PowerControlPrefs(),
    val browserDesktopMode: Boolean = false,
    val launcherIcon: LauncherIconVariant = LauncherIconVariant.DEFAULT,
    val appLanguageTag: String = "en",
    val activeThemePresetId: String = "studio_default",
    val externalMarkdownImagesClickToLoad: Boolean = true,
    val redactLockScreenNotifications: Boolean = true,
    val activeWorkstationId: String = "",
    val activeOutputStyleId: String = "default"
)
