package com.pocket.app.core.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.pocket.app.R
import com.pocket.app.core.storage.PocketPaths
import com.pocket.app.core.tools.FileAccessManager
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/**
 * Hardened rootless Android Storage Access Framework (`DocumentsProvider`) exposing:
 * 1) `Pocket` (`workspace:`) — `<filesDir>/workspace` (user projects & files)
 * 2) `Pocket Harness (.pocket)` (`pocket:`) — `<filesDir>/.pocket` (config, skills, plugins, brain)
 *
 * Security guarantees:
 * - Canonical path confinement strictly inside each root
 * - Denies access to secrets, keystores, OAuth tokens, `.env` files, private keys, and databases
 * - Enforces read-only protection on `.pocket` system-generated logs, lazy MCP schemas, builtin, and CAS
 */
class WorkspaceDocumentsProvider : DocumentsProvider() {

    private val rootDir: File by lazy {
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        File(ctx.filesDir, "workspace").apply { mkdirs() }
    }

    private val pocketRootDir: File by lazy {
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        PocketPaths(ctx.filesDir).ensureLayout().rootDir
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols = projection ?: DEFAULT_ROOT_PROJECTION
        val result = MatrixCursor(cols)
        val wsRow = result.newRow()
        wsRow.add(Root.COLUMN_ROOT_ID, ROOT_ID)
        wsRow.add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
        wsRow.add(Root.COLUMN_TITLE, "Pocket")
        wsRow.add(Root.COLUMN_SUMMARY, "Workspace & Projects")
        wsRow.add(
            Root.COLUMN_FLAGS,
            Root.FLAG_SUPPORTS_CREATE or
                Root.FLAG_SUPPORTS_SEARCH or
                Root.FLAG_SUPPORTS_IS_CHILD or
                Root.FLAG_LOCAL_ONLY
        )
        wsRow.add(Root.COLUMN_AVAILABLE_BYTES, rootDir.usableSpace)
        wsRow.add(Root.COLUMN_MIME_TYPES, "*/*")
        wsRow.add(Root.COLUMN_ICON, R.mipmap.ic_launcher)

        val pocketRow = result.newRow()
        pocketRow.add(Root.COLUMN_ROOT_ID, POCKET_ROOT_ID)
        pocketRow.add(Root.COLUMN_DOCUMENT_ID, POCKET_ROOT_DOC_ID)
        pocketRow.add(Root.COLUMN_TITLE, "Pocket Harness (.pocket)")
        pocketRow.add(Root.COLUMN_SUMMARY, "Config, Skills, Plugins & Brain")
        pocketRow.add(
            Root.COLUMN_FLAGS,
            Root.FLAG_SUPPORTS_CREATE or
                Root.FLAG_SUPPORTS_SEARCH or
                Root.FLAG_SUPPORTS_IS_CHILD or
                Root.FLAG_LOCAL_ONLY
        )
        pocketRow.add(Root.COLUMN_AVAILABLE_BYTES, pocketRootDir.usableSpace)
        pocketRow.add(Root.COLUMN_MIME_TYPES, "*/*")
        pocketRow.add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cols = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val result = MatrixCursor(cols)
        val file = resolveFileForDocId(documentId)
        includeFile(result, documentId, file)
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val cols = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val result = MatrixCursor(cols)
        val (baseRootId, baseRootDir) = rootForDocId(parentDocumentId)
        val parent = resolveFileForDocId(parentDocumentId)
        val children = parent.listFiles()
            ?.filter { !isBlockedFile(baseRootDir, it) }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }))
            ?: emptyList()
        for (child in children) {
            includeFile(result, docIdForFile(baseRootId, baseRootDir, child), child)
        }
        return result
    }

    override fun querySearchDocuments(
        rootId: String,
        query: String,
        projection: Array<out String>?
    ): Cursor {
        val cols = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val result = MatrixCursor(cols)
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return result
        val (baseRootId, baseRootDir) = if (rootId == POCKET_ROOT_ID) {
            POCKET_ROOT_ID to pocketRootDir
        } else {
            ROOT_ID to rootDir
        }
        var hits = 0
        baseRootDir.walkTopDown()
            .onEnter { dir -> dir == baseRootDir || !isBlockedFile(baseRootDir, dir) }
            .forEach { file ->
                if (hits >= 100 || file == baseRootDir) return@forEach
                if (!isBlockedFile(baseRootDir, file) && file.name.lowercase(Locale.ROOT).contains(q)) {
                    includeFile(result, docIdForFile(baseRootId, baseRootDir, file), file)
                    hits++
                }
            }
        return result
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        return runCatching {
            val (pRoot, _) = rootForDocId(parentDocumentId)
            val (cRoot, _) = rootForDocId(documentId)
            if (pRoot != cRoot) return false
            val parent = resolveFileForDocId(parentDocumentId).canonicalPath
            val child = resolveFileForDocId(documentId).canonicalPath
            child == parent || child.startsWith("$parent${File.separator}")
        }.getOrDefault(false)
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val file = resolveFileForDocId(documentId)
        val wantsWrite = mode.contains("w", ignoreCase = true) || mode.contains("t", ignoreCase = true)
        if (wantsWrite && isReadOnlyDoc(documentId, file)) {
            throw FileNotFoundException("Read-only system document: $documentId")
        }
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(file, accessMode)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val (baseRootId, baseRootDir) = rootForDocId(parentDocumentId)
        val parent = resolveFileForDocId(parentDocumentId)
        if (isReadOnlyDoc(parentDocumentId, parent)) {
            throw FileNotFoundException("Read-only system directory: $parentDocumentId")
        }
        val cleanName = sanitizeDisplayName(displayName)
        if (isBlockedName(cleanName)) {
            throw FileNotFoundException("Blocked filename: $cleanName")
        }
        val target = resolveConfinedChild(baseRootDir, parent, cleanName)
        val created = if (Document.MIME_TYPE_DIR == mimeType) {
            target.mkdir()
        } else {
            runCatching { target.createNewFile() }.getOrDefault(false)
        }
        if (!created) {
            throw FileNotFoundException("Unable to create document: $cleanName")
        }
        return docIdForFile(baseRootId, baseRootDir, target)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        if (documentId == ROOT_DOC_ID || documentId == POCKET_ROOT_DOC_ID) {
            throw FileNotFoundException("Cannot rename root directory")
        }
        val (baseRootId, baseRootDir) = rootForDocId(documentId)
        val source = resolveFileForDocId(documentId)
        if (isReadOnlyDoc(documentId, source)) {
            throw FileNotFoundException("Cannot rename read-only system document: $documentId")
        }
        val parent = source.parentFile ?: throw FileNotFoundException("No parent directory")
        val cleanName = sanitizeDisplayName(displayName)
        if (isBlockedName(cleanName)) {
            throw FileNotFoundException("Blocked filename: $cleanName")
        }
        val dest = resolveConfinedChild(baseRootDir, parent, cleanName)
        if (!source.renameTo(dest)) {
            throw FileNotFoundException("Rename failed for $displayName")
        }
        return docIdForFile(baseRootId, baseRootDir, dest)
    }

    override fun deleteDocument(documentId: String) {
        if (documentId == ROOT_DOC_ID || documentId == POCKET_ROOT_DOC_ID) {
            throw FileNotFoundException("Cannot delete root directory")
        }
        val file = resolveFileForDocId(documentId)
        if (isReadOnlyDoc(documentId, file)) {
            throw FileNotFoundException("Cannot delete read-only system document: $documentId")
        }
        val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
        if (!ok) {
            throw FileNotFoundException("Failed to delete ${file.name}")
        }
    }

    private fun includeFile(result: MatrixCursor, docId: String, file: File) {
        val isDir = file.isDirectory
        val readOnly = isReadOnlyDoc(docId, file)
        var flags = 0
        if (!readOnly) {
            if (isDir) {
                if (file.canWrite()) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
            } else {
                if (file.canWrite()) flags = flags or Document.FLAG_SUPPORTS_WRITE
            }
            if (docId != ROOT_DOC_ID && docId != POCKET_ROOT_DOC_ID && file.parentFile?.canWrite() == true) {
                flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
            }
        }
        val row = result.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, docId)
        val displayName = when (docId) {
            ROOT_DOC_ID -> "Workspace"
            POCKET_ROOT_DOC_ID -> ".pocket"
            else -> file.name
        }
        row.add(Document.COLUMN_DISPLAY_NAME, displayName)
        row.add(Document.COLUMN_SIZE, if (isDir) 0L else file.length())
        row.add(Document.COLUMN_MIME_TYPE, if (isDir) Document.MIME_TYPE_DIR else mimeTypeForFile(file))
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(Document.COLUMN_FLAGS, flags)
    }

    private fun rootForDocId(documentId: String): Pair<String, File> = when {
        documentId == POCKET_ROOT_DOC_ID || documentId.startsWith("$POCKET_ROOT_ID:") ->
            POCKET_ROOT_ID to pocketRootDir
        documentId == ROOT_DOC_ID || documentId.startsWith("$ROOT_ID:") ->
            ROOT_ID to rootDir
        else -> throw FileNotFoundException("Unknown documentId: $documentId")
    }

    private fun isReadOnlyDoc(documentId: String, file: File): Boolean {
        if (!documentId.startsWith("$POCKET_ROOT_ID:")) return false
        val rootCanon = runCatching { pocketRootDir.canonicalFile }.getOrNull() ?: return true
        val targetCanon = runCatching { file.canonicalFile }.getOrNull() ?: return true
        if (targetCanon.path == rootCanon.path) return true
        val rel = targetCanon.relativeTo(rootCanon).path.replace('\\', '/').lowercase(Locale.ROOT)
        return FileAccessManager.isReadOnlyPocketRelativePath(rel)
    }

    private fun docIdForFile(baseRootId: String, baseRootDir: File, file: File): String {
        val rootCanonical = baseRootDir.canonicalPath
        val targetCanonical = file.canonicalPath
        if (targetCanonical == rootCanonical) return "$baseRootId:"
        val rel = targetCanonical.removePrefix(rootCanonical).trimStart(File.separatorChar)
        return "$baseRootId:${rel.replace(File.separatorChar, '/')}"
    }

    private fun resolveFileForDocId(documentId: String): File {
        val (baseRootId, baseRootDir) = rootForDocId(documentId)
        if (documentId == "$baseRootId:") return baseRootDir
        val rel = documentId.removePrefix("$baseRootId:")
        val candidate = File(baseRootDir, rel)
        val rootCanonical = baseRootDir.canonicalFile
        val targetCanonical = try {
            candidate.canonicalFile
        } catch (e: IOException) {
            throw FileNotFoundException("Invalid path: $documentId")
        }
        val confined = targetCanonical == rootCanonical ||
            targetCanonical.path.startsWith(rootCanonical.path + File.separator)
        if (!confined || !targetCanonical.exists() || isBlockedFile(rootCanonical, targetCanonical)) {
            throw FileNotFoundException("Document not found or restricted: $documentId")
        }
        return targetCanonical
    }

    private fun resolveConfinedChild(baseRootDir: File, parent: File, name: String): File {
        val candidate = File(parent, name)
        val rootCanonical = baseRootDir.canonicalFile
        val targetCanonical = candidate.canonicalFile
        if (!targetCanonical.path.startsWith(rootCanonical.path + File.separator)) {
            throw FileNotFoundException("Path traversal rejected")
        }
        if (isBlockedFile(rootCanonical, targetCanonical)) {
            throw FileNotFoundException("Restricted path rejected")
        }
        return targetCanonical
    }

    companion object {
        const val AUTHORITY = "com.pocket.app.documents"
        const val ROOT_ID = "workspace"
        const val ROOT_DOC_ID = "workspace:"
        const val POCKET_ROOT_ID = "pocket"
        const val POCKET_ROOT_DOC_ID = "pocket:"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )

        private val BLOCKED_EXTENSIONS = setOf(
            "jks", "p12", "pfx", "pem", "key", "keystore", "bks", "db", "db-wal", "db-shm"
        )

        private val BLOCKED_SEGMENTS = setOf(
            "shared_prefs", "databases", "secrets", "oauth", "tokens"
        )

        fun sanitizeDisplayName(name: String): String =
            name.trim().replace('/', '_').replace('\\', '_').ifBlank { "untitled.txt" }

        fun isBlockedName(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            if (lower == ".env" || lower.startsWith(".env.")) return true
            if (lower.contains("secret") || lower.contains("token") || lower.contains("keystore")) return true
            if (lower in BLOCKED_SEGMENTS) return true
            val ext = lower.substringAfterLast('.', "")
            if (ext in BLOCKED_EXTENSIONS) return true
            return false
        }

        fun isBlockedFile(rootDir: File, file: File): Boolean {
            val rootPath = runCatching { rootDir.canonicalPath }.getOrDefault(rootDir.absolutePath)
            val filePath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            if (filePath == rootPath) return false
            if (!filePath.startsWith(rootPath + File.separator)) return true
            val rel = filePath.removePrefix(rootPath + File.separator)
            val segments = rel.split(File.separatorChar, '/')
            if (segments.any { seg -> isBlockedName(seg) }) return true
            if (rel.replace('\\', '/').startsWith(".harness/secrets")) return true
            return false
        }

        fun mimeTypeForFile(file: File): String {
            val ext = file.extension.lowercase(Locale.ROOT)
            return when (ext) {
                "md", "markdown" -> "text/markdown"
                "kt", "java", "py", "js", "ts", "json", "xml", "yaml", "yml", "sh", "txt", "csv", "log" -> "text/plain"
                "html", "htm" -> "text/html"
                "svg" -> "image/svg+xml"
                "pdf" -> "application/pdf"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            }
        }
    }
}
