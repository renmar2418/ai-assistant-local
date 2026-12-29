package com.localagent.app.core.theme

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.localagent.app.core.model.LauncherIconVariant

/**
 * Dynamic adaptive launcher icon switcher via `<activity-alias>` components in `AndroidManifest.xml`.
 * Enables instant switching between Studio Default, Obsidian Dark, and Paper Light launcher icons.
 */
object LauncherIconSwitcher {

    private const val ALIAS_DEFAULT = "com.localagent.app.ui.MainActivityDefault"
    private const val ALIAS_DARK = "com.localagent.app.ui.MainActivityDark"
    private const val ALIAS_LIGHT = "com.localagent.app.ui.MainActivityLight"

    fun aliasClassFor(variant: LauncherIconVariant): String = when (variant) {
        LauncherIconVariant.DEFAULT -> ALIAS_DEFAULT
        LauncherIconVariant.DARK -> ALIAS_DARK
        LauncherIconVariant.LIGHT -> ALIAS_LIGHT
    }

    fun applyVariant(context: Context, variant: LauncherIconVariant): Boolean {
        val pm = context.packageManager ?: return false
        val pkg = context.packageName
        val targetAlias = aliasClassFor(variant)
        return runCatching {
            val allAliases = listOf(ALIAS_DEFAULT, ALIAS_DARK, ALIAS_LIGHT)
            // Enable the target alias first so Android never observes zero enabled launchers
            pm.setComponentEnabledSetting(
                ComponentName(pkg, targetAlias),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            allAliases.filter { it != targetAlias }.forEach { alias ->
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, alias),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
            true
        }.getOrDefault(false)
    }
}
