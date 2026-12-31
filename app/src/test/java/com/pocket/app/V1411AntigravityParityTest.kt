package com.pocket.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.pocket.app.core.bridges.ShizukuShellBridge
import com.pocket.app.core.bridges.UsbOtgBridgeServer
import com.pocket.app.core.i18n.AppLanguage
import com.pocket.app.core.i18n.AppLanguageManager
import com.pocket.app.core.marketplace.MarketplaceItemKind
import com.pocket.app.core.marketplace.PluginMarketplaceRepository
import com.pocket.app.core.model.ChatInputBarPrefs
import com.pocket.app.core.model.InterfaceLayoutMode
import com.pocket.app.core.model.LauncherIconVariant
import com.pocket.app.core.model.McpServerConfig
import com.pocket.app.core.model.PowerControlPrefs
import com.pocket.app.core.model.PrivacyPrefs
import com.pocket.app.core.model.StudioUxPreferences
import com.pocket.app.core.provider.WorkspaceDocumentsProvider
import com.pocket.app.core.storage.McpServerConfigStore
import com.pocket.app.core.theme.LauncherIconSwitcher
import com.pocket.app.core.voice.NativeVoiceAudioEngine
import com.pocket.app.ui.components.StickyModifierState
import com.pocket.app.ui.components.TerminalExtraKeyReducer
import com.pocket.app.ui.components.normalizePreviewUrl
import com.pocket.app.ui.components.parseDelimitedTable
import com.pocket.app.ui.components.tableToCsv
import com.pocket.app.ui.components.tableToMarkdown
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class V1411AntigravityParityTest {

    @Test
    fun stickyModifierStateCyclesAndConsumesOneShotCorrectly() {
        assertEquals(StickyModifierState.ARMED, StickyModifierState.OFF.nextTap())
        assertEquals(StickyModifierState.LOCKED, StickyModifierState.ARMED.nextTap())
        assertEquals(StickyModifierState.OFF, StickyModifierState.LOCKED.nextTap())

        assertEquals(StickyModifierState.OFF, StickyModifierState.ARMED.consumeOneShot())
        assertEquals(StickyModifierState.LOCKED, StickyModifierState.LOCKED.consumeOneShot())
        assertEquals(StickyModifierState.OFF, StickyModifierState.OFF.consumeOneShot())
    }

    @Test
    fun terminalExtraKeysReducerHandlesCtrlAndAltShortcutsAndAutocomplete() {
        var cleared = false
        var cancelled = false
        val start = TextFieldValue("git status --short", TextRange(10))

        // Ctrl+A -> home, Ctrl+E -> end
        val (atStart, consumedA) = TerminalExtraKeyReducer.applyTextInput(
            start, "a", StickyModifierState.ARMED, StickyModifierState.OFF
        )
        assertTrue(consumedA)
        assertEquals(TextRange(0), atStart.selection)

        val (atEnd, consumedE) = TerminalExtraKeyReducer.applyTextInput(
            atStart, "e", StickyModifierState.LOCKED, StickyModifierState.OFF
        )
        assertTrue(consumedE)
        assertEquals(TextRange(start.text.length), atEnd.selection)

        // Ctrl+W deletes previous word
        val (afterW, consumedW) = TerminalExtraKeyReducer.applyTextInput(
            atEnd, "w", StickyModifierState.ARMED, StickyModifierState.OFF
        )
        assertTrue(consumedW)
        assertEquals("git status ", afterW.text)

        // Ctrl+L clears terminal
        val (_, consumedL) = TerminalExtraKeyReducer.applyTextInput(
            afterW, "l", StickyModifierState.ARMED, StickyModifierState.OFF,
            onClearTerminal = { cleared = true }
        )
        assertTrue(consumedL)
        assertTrue(cleared)

        // Ctrl+C cancels and empties input
        val (afterC, consumedC) = TerminalExtraKeyReducer.applyTextInput(
            afterW, "c", StickyModifierState.ARMED, StickyModifierState.OFF,
            onCancelInput = { cancelled = true }
        )
        assertTrue(consumedC)
        assertTrue(cancelled)
        assertEquals("", afterC.text)

        // Alt+B moves word left
        val (wordLeft, consumedB) = TerminalExtraKeyReducer.applyTextInput(
            TextFieldValue("ls -la workspace", TextRange(16)),
            "b",
            StickyModifierState.OFF,
            StickyModifierState.ARMED
        )
        assertTrue(consumedB)
        assertEquals(TextRange(7), wordLeft.selection)

        // TAB autocompletion
        val completed = TerminalExtraKeyReducer.autocompleteToken(
            TextFieldValue("shiz", TextRange(4)),
            listOf("help", "shizuku", "ls")
        )
        assertEquals("shizuku", completed.text)
        assertEquals(TextRange(7), completed.selection)
    }

    @Test
    fun workspaceDocumentsProviderBlocksSecretsKeystoresAndPathTraversal() {
        val root = Files.createTempDirectory("saf_provider_test").toFile()
        try {
            val safeFile = File(root, "projects/demo/main.kt").apply {
                parentFile?.mkdirs()
                writeText("fun main() {}")
            }
            val envFile = File(root, ".env").apply { writeText("API_KEY=123") }
            val envLocal = File(root, ".env.local").apply { writeText("SECRET=abc") }
            val keystore = File(root, "release.jks").apply { writeText("binary") }
            val oauthToken = File(root, "oauth/token.json").apply {
                parentFile?.mkdirs()
                writeText("{}")
            }
            val harnessSecret = File(root, ".harness/secrets/keys.json").apply {
                parentFile?.mkdirs()
                writeText("{}")
            }
            val outside = File(root.parentFile, "escape_test.txt").apply { writeText("nope") }

            assertFalse(WorkspaceDocumentsProvider.isBlockedFile(root, safeFile))
            assertTrue(WorkspaceDocumentsProvider.isBlockedFile(root, envFile))
            assertTrue(WorkspaceDocumentsProvider.isBlockedFile(root, envLocal))
            assertTrue(WorkspaceDocumentsProvider.isBlockedFile(root, keystore))
            assertTrue(WorkspaceDocumentsProvider.isBlockedFile(root, oauthToken))
            assertTrue(WorkspaceDocumentsProvider.isBlockedFile(root, harnessSecret))
            assertTrue(WorkspaceDocumentsProvider.isBlockedFile(root, outside))
            outside.delete()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun usbOtgLoopbackServerEnforcesBearerAuthAndServesHealthAndDevices() {
        val server = UsbOtgBridgeServer(context = null, preferredPort = 0)
        val started = server.start().getOrThrow()
        try {
            assertTrue(started.running)
            assertEquals("127.0.0.1", started.host)
            assertTrue(started.port > 0)

            // Unauthenticated request MUST be rejected with 401
            val unauthConn = (URL("http://127.0.0.1:${started.port}/health").openConnection() as HttpURLConnection)
            assertEquals(401, unauthConn.responseCode)
            unauthConn.disconnect()

            // Authenticated /health MUST return 200 OK
            val authConn = (URL("http://127.0.0.1:${started.port}/health").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Authorization", "Bearer ${server.bearerToken}")
            }
            assertEquals(200, authConn.responseCode)
            val body = authConn.inputStream.bufferedReader().readText()
            assertTrue(body.contains("\"ok\":true"))
            authConn.disconnect()

            // Authenticated /devices returns valid JSON array
            val devConn = (URL("http://127.0.0.1:${started.port}/devices").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Authorization", "Bearer ${server.bearerToken}")
            }
            assertEquals(200, devConn.responseCode)
            assertEquals("[]", devConn.inputStream.bufferedReader().readText().trim())
            devConn.disconnect()
        } finally {
            server.stop()
            assertFalse(server.status.value.running)
        }
    }

    @Test
    fun shizukuBridgeInspectsGracefullyWithoutAndroidContext() {
        val dir = Files.createTempDirectory("shizuku_test").toFile()
        try {
            val bridge = ShizukuShellBridge(context = null, workspaceDir = dir)
            val status = bridge.inspectStatus()
            assertFalse(status.installed)
            assertFalse(status.binderAlive)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sevenLanguageI18nSupportsArabicRtlAndFallbacks() {
        assertEquals(7, AppLanguage.entries.size)
        assertTrue(AppLanguage.AR.isRtl)
        assertFalse(AppLanguage.EN.isRtl)
        assertEquals(AppLanguage.PT_BR, AppLanguage.fromTag("pt-BR"))
        assertEquals(AppLanguage.ZH_TW, AppLanguage.fromTag("zh-TW"))
        assertEquals(AppLanguage.EN, AppLanguage.fromTag("unknown-tag"))

        for (lang in AppLanguage.entries) {
            val strings = AppLanguageManager.stringsFor(lang)
            assertTrue("Missing settings title for $lang", strings.settingsTitle.isNotBlank())
            assertTrue("Missing builtForAndroid for $lang", strings.builtForAndroid.isNotBlank())
        }
    }

    @Test
    fun marketplaceInstallsAndUninstallsMcpPresetsAndSkills() {
        val dir = Files.createTempDirectory("marketplace_test").toFile()
        try {
            val inMemoryMcpStore = object : McpServerConfigStore {
                private val items = mutableListOf<McpServerConfig>()
                override fun listServers(): List<McpServerConfig> = items.toList()
                override fun upsertServer(config: McpServerConfig) {
                    items.removeAll { it.id == config.id }
                    items.add(config)
                }
                override fun deleteServer(id: String) {
                    items.removeAll { it.id == id }
                }
            }
            val repo = PluginMarketplaceRepository(dir, inMemoryMcpStore)
            val mcpItem = repo.catalogItems().first { it.kind == MarketplaceItemKind.MCP_SERVER }
            val skillItem = repo.catalogItems().first { it.kind == MarketplaceItemKind.SKILL }

            assertFalse(repo.isInstalled(mcpItem))
            assertTrue(repo.installItem(mcpItem).isSuccess)
            assertTrue(repo.isInstalled(mcpItem))
            assertTrue(repo.uninstallItem(mcpItem).isSuccess)
            assertFalse(repo.isInstalled(mcpItem))

            assertFalse(repo.isInstalled(skillItem))
            assertTrue(repo.installItem(skillItem).isSuccess)
            assertTrue(repo.isInstalled(skillItem))
            val paths = com.pocket.app.core.storage.PocketPaths.forWorkspace(dir)
            assertTrue(File(paths.pluginDir(skillItem.id), "skills/${skillItem.skillCommand}/SKILL.md").exists())
            assertTrue(File(paths.pluginDir(skillItem.id), "plugin.json").exists())
            assertTrue(repo.uninstallItem(skillItem).isSuccess)
            assertFalse(repo.isInstalled(skillItem))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun richPreviewHelpersAndVoiceRmsAndStudioPrefsRoundTrip() {
        val csv = "Name,Role,Note\n\"Alice, M.\",Engineer,\"Quoted \"\"ok\"\"\"\nBob,Researcher,Fast"
        val parsed = parseDelimitedTable(csv)
        assertEquals(3, parsed.size)
        assertEquals("Alice, M.", parsed[1][0])
        assertEquals("Quoted \"ok\"", parsed[1][2])
        assertTrue(tableToCsv(parsed.first(), parsed.drop(1)).contains("\"Alice, M.\""))
        assertTrue(tableToMarkdown(parsed.first(), parsed.drop(1)).contains("| Name | Role | Note |"))

        assertEquals("http://127.0.0.1:5173", normalizePreviewUrl(":5173"))
        assertEquals("http://localhost:3000", normalizePreviewUrl("localhost:3000"))

        val silenceRms = NativeVoiceAudioEngine.computeNormalizedRms(ShortArray(160), 160)
        assertEquals(0f, silenceRms, 0.001f)
        val loud = ShortArray(160) { 12000 }
        assertTrue(NativeVoiceAudioEngine.computeNormalizedRms(loud, 160) > 0.5f)

        val prefs = StudioUxPreferences(
            layoutMode = InterfaceLayoutMode.KNOWLEDGE_WORK,
            inputBar = ChatInputBarPrefs(showPermissionsSelector = false, showVoiceButton = true, showTerminalExtraKeys = false),
            privacy = PrivacyPrefs(hideAccountDetails = true),
            power = PowerControlPrefs(wakeLockOnDemand = false, idleAutoStopMinutes = 30, swipeToStopEnabled = false),
            browserDesktopMode = true,
            launcherIcon = LauncherIconVariant.DARK,
            appLanguageTag = "ar"
        )
        val encoded = Json.encodeToString(prefs)
        val decoded = Json.decodeFromString<StudioUxPreferences>(encoded)
        assertEquals(prefs, decoded)
        assertEquals("com.pocket.app.ui.MainActivityDark", LauncherIconSwitcher.aliasClassFor(LauncherIconVariant.DARK))
    }
}
