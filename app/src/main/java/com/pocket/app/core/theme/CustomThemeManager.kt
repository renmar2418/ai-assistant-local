package com.pocket.app.core.theme

import com.pocket.app.core.storage.PocketPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Antigravity v2.43.0 Custom Theme Preset stored in `.harness/themes/<id>.json`.
 * Hex colors use `#RRGGBB` or `#AARRGGBB` format.
 */
@Serializable
data class CustomThemePreset(
    val id: String,
    val name: String,
    val description: String = "",
    val darkPrimaryHex: String = "#D97757",
    val lightPrimaryHex: String = "#B54E2E",
    val darkSurfaceTintHex: String = "",
    val lightSurfaceTintHex: String = "",
    val darkCodeBgHex: String = "#0C0C0B",
    val lightCodeBgHex: String = "#F1EFE9",
    val darkLinkHex: String = "#7AA7FF",
    val lightLinkHex: String = "#1D4ED8",
    val wallpaperGradientStartHex: String = "",
    val wallpaperGradientEndHex: String = "",
    val isBuiltIn: Boolean = false
)

/**
 * Loads curated built-in Studio presets plus custom JSON files from `.harness/themes/`,
 * and allows `/theme` (or Settings -> Appearance -> Preset) to create & persist custom themes.
 */
class CustomThemeManager(
    private val workspaceDir: File,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    val themesDir: File = pocketPaths.themesDir
    val legacyThemesDir: File = File(workspaceDir, ".harness/themes")

    fun listThemes(): List<CustomThemePreset> {
        val byId = LinkedHashMap<String, CustomThemePreset>()
        BUILT_IN_PRESETS.forEach { byId[it.id] = it }
        listOf(themesDir, legacyThemesDir).forEach { dir ->
            dir.takeIf { it.exists() && it.isDirectory }
                ?.listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    runCatching {
                        val parsed = json.decodeFromString<CustomThemePreset>(file.readText(Charsets.UTF_8))
                        if (parsed.id.isNotBlank() && parsed.name.isNotBlank()) {
                            byId[parsed.id] = parsed.copy(isBuiltIn = false)
                        }
                    }
                }
        }
        return byId.values.toList()
    }

    fun findById(id: String): CustomThemePreset {
        val norm = id.trim().lowercase()
        return listThemes().firstOrNull { it.id.equals(norm, ignoreCase = true) }
            ?: BUILT_IN_PRESETS.first()
    }

    fun saveCustomTheme(preset: CustomThemePreset): Result<CustomThemePreset> = runCatching {
        val slug = sanitizeId(preset.id.ifBlank { preset.name })
        require(slug.isNotBlank()) { "Theme id/name cannot be blank" }
        val normalized = preset.copy(
            id = slug,
            name = preset.name.trim().ifBlank { slug },
            darkPrimaryHex = normalizeHex(preset.darkPrimaryHex, "#D97757"),
            lightPrimaryHex = normalizeHex(preset.lightPrimaryHex, "#B54E2E"),
            darkCodeBgHex = normalizeHex(preset.darkCodeBgHex, "#0C0C0B"),
            lightCodeBgHex = normalizeHex(preset.lightCodeBgHex, "#F1EFE9"),
            darkLinkHex = normalizeHex(preset.darkLinkHex, "#7AA7FF"),
            lightLinkHex = normalizeHex(preset.lightLinkHex, "#1D4ED8"),
            darkSurfaceTintHex = preset.darkSurfaceTintHex.trim().takeIf { isValidHex(it) }.orEmpty(),
            lightSurfaceTintHex = preset.lightSurfaceTintHex.trim().takeIf { isValidHex(it) }.orEmpty(),
            wallpaperGradientStartHex = preset.wallpaperGradientStartHex.trim().takeIf { isValidHex(it) }.orEmpty(),
            wallpaperGradientEndHex = preset.wallpaperGradientEndHex.trim().takeIf { isValidHex(it) }.orEmpty(),
            isBuiltIn = false
        )
        themesDir.mkdirs()
        val target = File(themesDir, "$slug.json")
        target.writeText(json.encodeToString(normalized), Charsets.UTF_8)
        normalized
    }

    fun deleteCustomTheme(id: String): Boolean {
        val slug = sanitizeId(id)
        if (BUILT_IN_PRESETS.any { it.id == slug }) return false
        val target = File(themesDir, "$slug.json")
        return target.exists() && target.delete()
    }

    companion object {
        val BUILT_IN_PRESETS: List<CustomThemePreset> = listOf(
            CustomThemePreset(
                id = "studio_default",
                name = "Studio Default",
                description = "Warm Obsidian & tactile Paper with editorial terracotta accents.",
                darkPrimaryHex = "#D97757",
                lightPrimaryHex = "#B54E2E",
                isBuiltIn = true
            ),
            CustomThemePreset(
                id = "zenith_blue",
                name = "Zenith Blue",
                description = "Crisp Antigravity cobalt palette with subtle midnight/sky surface tint.",
                darkPrimaryHex = "#60A5FA",
                lightPrimaryHex = "#1D4ED8",
                darkCodeBgHex = "#0B1120",
                lightCodeBgHex = "#EFF6FF",
                darkLinkHex = "#93C5FD",
                lightLinkHex = "#1E40AF",
                wallpaperGradientStartHex = "#162038",
                wallpaperGradientEndHex = "#11131A",
                isBuiltIn = true
            ),
            CustomThemePreset(
                id = "emerald_forest",
                name = "Emerald Forest",
                description = "Calm botanical green accent with slate code blocks.",
                darkPrimaryHex = "#34D399",
                lightPrimaryHex = "#047857",
                darkCodeBgHex = "#0A1410",
                lightCodeBgHex = "#ECFDF5",
                darkLinkHex = "#6EE7B7",
                lightLinkHex = "#065F46",
                wallpaperGradientStartHex = "#10241C",
                wallpaperGradientEndHex = "#111412",
                isBuiltIn = true
            ),
            CustomThemePreset(
                id = "solarized_warm",
                name = "Solarized Warm",
                description = "Golden amber accent with warm reading surfaces.",
                darkPrimaryHex = "#F59E0B",
                lightPrimaryHex = "#B45309",
                darkCodeBgHex = "#002B36",
                lightCodeBgHex = "#FDF6E3",
                darkLinkHex = "#38BDF8",
                lightLinkHex = "#0369A1",
                wallpaperGradientStartHex = "#1C1914",
                wallpaperGradientEndHex = "#13120F",
                isBuiltIn = true
            ),
            CustomThemePreset(
                id = "cyberpunk_neon",
                name = "Neon Violet",
                description = "High-contrast violet & cyan syntax theme with subtle twilight gradient.",
                darkPrimaryHex = "#C084FC",
                lightPrimaryHex = "#7E22CE",
                darkCodeBgHex = "#110B1E",
                lightCodeBgHex = "#F5F3FF",
                darkLinkHex = "#38BDF8",
                lightLinkHex = "#6D28D9",
                wallpaperGradientStartHex = "#1D1330",
                wallpaperGradientEndHex = "#121018",
                isBuiltIn = true
            )
        )

        fun sanitizeId(raw: String): String =
            raw.trim().lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').take(48)

        fun isValidHex(raw: String): Boolean {
            val clean = raw.trim().removePrefix("#")
            return (clean.length == 6 || clean.length == 8) && clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }

        fun normalizeHex(raw: String, fallback: String): String {
            val trimmed = raw.trim()
            return if (isValidHex(trimmed)) {
                if (trimmed.startsWith("#")) trimmed.uppercase() else "#${trimmed.uppercase()}"
            } else fallback
        }

        fun parseColorArgb(hex: String): Long? {
            if (!isValidHex(hex)) return null
            val clean = hex.trim().removePrefix("#")
            val full = if (clean.length == 6) "FF$clean" else clean
            return full.toLongOrNull(16)
        }
    }
}
