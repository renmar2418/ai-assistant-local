package com.localagent.app.core.runtime

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.localagent.app.ui.MainActivity
import com.localagent.app.ui.MainViewModel

/**
 * Antigravity Mobile Android Quick Settings Tile: "New Run".
 * Launches AI Assistant Local directly into a fresh chat thread from the Android notification shade.
 */
class NewRunTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = "New AI Run"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        launchShortcut(MainViewModel.SHORTCUT_NEW_CHAT)
    }

    private fun launchShortcut(shortcutAction: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra("shortcut_action", shortcutAction)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        launchTileIntent(this, intent)
    }
}

/**
 * Antigravity Mobile Android Quick Settings Tile: "Voice Run".
 * Launches AI Assistant Local directly into hands-free voice dictation from anywhere.
 */
class VoiceRunTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = "Voice AI Run"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra("shortcut_action", MainViewModel.SHORTCUT_VOICE_ASK)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        launchTileIntent(this, intent)
    }
}

@SuppressLint("StartActivityAndCollapseDeprecated")
@Suppress("DEPRECATION")
private fun launchTileIntent(service: TileService, intent: Intent) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val pi = PendingIntent.getActivity(
            service,
            intent.getStringExtra("shortcut_action").hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        service.startActivityAndCollapse(pi)
    } else {
        service.startActivityAndCollapse(intent)
    }
}
