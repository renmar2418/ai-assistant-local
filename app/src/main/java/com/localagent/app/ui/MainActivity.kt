package com.localagent.app.ui

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider

class MainActivity : ComponentActivity() {
    private val mainViewModel: MainViewModel by lazy {
        ViewModelProvider(this)[MainViewModel::class.java]
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Polite one-time request; foreground service runs gracefully even if declined */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        handleIncomingIntent(intent)
        setContent {
            LocalAgentApp(vm = mainViewModel)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                val sharedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                mainViewModel.handleIncomingShare(sharedText, sharedUri)
            }
            MainViewModel.SHORTCUT_NEW_CHAT,
            MainViewModel.SHORTCUT_VOICE_ASK,
            MainViewModel.SHORTCUT_QUICK_TERMINAL -> {
                mainViewModel.triggerShortcutAction(action)
            }
            Intent.ACTION_VIEW -> {
                val qsShortcut = intent.getStringExtra("shortcut_action")
                if (!qsShortcut.isNullOrBlank()) {
                    mainViewModel.triggerShortcutAction(qsShortcut)
                }
                val dataUri = intent.dataString.orEmpty()
                if (dataUri.startsWith("antigravity-local://", ignoreCase = true)) {
                    mainViewModel.importWorkstationPairing(dataUri)
                }
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Durably commit any pending soft-delete when backgrounded so OS process kill never resurrects deleted items
        mainViewModel.commitPendingDeleteNow()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            mainViewModel.onLowMemoryTrim(level)
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        mainViewModel.onLowMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }
}
