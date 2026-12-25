package com.localagent.app.core.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import java.io.File

data class SafFolderGrant(
    val uriString: String,
    val displayName: String
)

data class UnifiedFileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val source: String
)

/**
 * Manages unified file access across:
 * 1) App Workspace (always allowed, sandboxed)
 * 2) Authorized Android SAF folders (ACTION_OPEN_DOCUMENT_TREE, least privilege)
 * 3) Optional All Files Access (MANAGE_EXTERNAL_STORAGE) when granted & toggled on
 */
class FileAccessManager(
    private val context: Context?,
    val workspaceDir: File
) {
    private val prefs = context?.getSharedPreferences("local_agent_saf", Context.MODE_PRIVATE)

    init {
        if (!workspaceDir.exists()) workspaceDir.mkdirs()
    }

    fun isAllFilesAccessGranted(): Boolean {
        return if (context == null) false
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun listSafGrants(): List<SafFolderGrant> {
        val raw = prefs?.getStringSet("saf_uris", emptySet()).orEmpty()
        return raw.mapNotNull { uriStr ->
            val ctx = context ?: return@mapNotNull null
            val uri = Uri.parse(uriStr)
            val doc = runCatching { DocumentFile.fromTreeUri(ctx, uri) }.getOrNull()
            SafFolderGrant(
                uriString = uriStr,
                displayName = doc?.name ?: uri.lastPathSegment ?: uriStr
            )
        }.sortedBy { it.displayName }
    }

    fun addSafGrant(treeUri: Uri) {
        val ctx = context ?: return
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ctx.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        val current = prefs?.getStringSet("saf_uris", emptySet()).orEmpty().toMutableSet()
        current.add(treeUri.toString())
        prefs?.edit()?.putStringSet("saf_uris", current)?.apply()
    }

    fun removeSafGrant(uriString: String) {
        val ctx = context
        if (ctx != null) {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                ctx.contentResolver.releasePersistableUriPermission(Uri.parse(uriString), flags)
            }
        }
        val current = prefs?.getStringSet("saf_uris", emptySet()).orEmpty().toMutableSet()
        current.remove(uriString)
        prefs?.edit()?.putStringSet("saf_uris", current)?.apply()
    }

    /**
     * Resolves a user/agent-supplied path strictly within authorized roots.
     * Blocks path traversal outside the sandbox unless All Files Access is BOTH granted & enabled.
     */
    fun resolveLocalFile(requestedPath: String, allFilesEnabled: Boolean): Result<File> = runCatching {
        val trimmed = requestedPath.trim().ifBlank { "." }
        val allowFullStorage = allFilesEnabled && isAllFilesAccessGranted()
        val workspaceCanonical = workspaceDir.canonicalFile

        val candidate = if (File(trimmed).isAbsolute) {
            File(trimmed).canonicalFile
        } else {
            File(workspaceCanonical, trimmed).canonicalFile
        }

        val insideWorkspace = candidate.path == workspaceCanonical.path ||
            candidate.path.startsWith(workspaceCanonical.path + File.separator)

        if (insideWorkspace) return@runCatching candidate

        if (allowFullStorage) {
            val extRoot = Environment.getExternalStorageDirectory().canonicalFile
            val insideExt = candidate.path == extRoot.path ||
                candidate.path.startsWith(extRoot.path + File.separator)
            if (insideExt) return@runCatching candidate
        }

        throw SecurityException(
            "Access denied for path '$requestedPath'. Outside authorized workspace" +
                if (allFilesEnabled) " (All Files Access permission not granted in Android Settings)." else " (enable All Files Access or grant folder via SAF)."
        )
    }

    fun listEntries(relativePath: String, allFilesEnabled: Boolean): Result<List<UnifiedFileEntry>> = runCatching {
        val dir = resolveLocalFile(relativePath, allFilesEnabled).getOrThrow()
        if (!dir.exists()) throw IllegalArgumentException("Directory does not exist: ${dir.path}")
        if (!dir.isDirectory) {
            return@runCatching listOf(
                UnifiedFileEntry(dir.name, dir.path, false, dir.length(), "workspace")
            )
        }
        val entries = dir.listFiles().orEmpty().sortedWith(
            compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() }
        ).map { f ->
            UnifiedFileEntry(
                name = f.name,
                path = relativizeIfWorkspace(f),
                isDirectory = f.isDirectory,
                sizeBytes = if (f.isDirectory) 0L else f.length(),
                source = if (f.canonicalPath.startsWith(workspaceDir.canonicalPath)) "workspace" else "storage"
            )
        }.toMutableList()

        // Include SAF granted folder roots when listing "."
        if (relativePath.isBlank() || relativePath == ".") {
            for (grant in listSafGrants()) {
                entries.add(
                    UnifiedFileEntry(
                        name = "[SAF] ${grant.displayName}",
                        path = "saf://${grant.uriString}",
                        isDirectory = true,
                        sizeBytes = 0L,
                        source = "saf"
                    )
                )
            }
        }
        entries
    }

    fun readTextFromSafOrLocal(path: String, allFilesEnabled: Boolean): Result<String> = runCatching {
        if (path.startsWith("saf://")) {
            val ctx = context ?: error("Android Context required for SAF reads")
            val rawUri = Uri.parse(path.removePrefix("saf://"))
            ctx.contentResolver.openInputStream(rawUri)?.bufferedReader()?.use { it.readText() }
                ?: error("Unable to open SAF URI: $rawUri")
        } else {
            val file = resolveLocalFile(path, allFilesEnabled).getOrThrow()
            if (!file.exists()) error("File not found: $path")
            if (file.isDirectory) error("Path is a directory: $path")
            file.readText(Charsets.UTF_8)
        }
    }

    fun relativizeIfWorkspace(file: File): String {
        val ws = workspaceDir.canonicalFile.path
        val fp = file.canonicalFile.path
        return if (fp == ws) "." else if (fp.startsWith(ws + File.separator)) fp.removePrefix(ws + File.separator) else fp
    }
}
