package com.localagent.app.core.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.localagent.app.R
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/**
 * Hardened rootless Android Storage Access Framework (`DocumentsProvider`) exposing the
 * `AI Assistant Local` workspace directly to Android's native Files app and external editors.
 *
 * Security guarantees (mirroring Antigravity's hardened SAF DocumentsProvider):
 * - Canonical path confinement strictly inside `<filesDir>/workspace`
 * - Denies access to secrets, keystores, OAuth tokens, `.env` files, private keys, and databases
 */
class WorkspaceDocumentsProvider : DocumentsProvider() {

    private val rootDir: File by lazy {
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        File(ctx.filesDir, "workspace").apply { mkdirs() }
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols = projection ?: DEFAULT_ROOT_PROJECTION
        val result = MatrixCursor(cols)
        val row = result.newRow()
        row.add(Root.COLUMN_ROOT_ID, ROOT_ID)
        row.add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
        row.add(Root.COLUMN_TITLE, "AI Assistant Local")
        row.add(Root.COLUMN_SUMMARY, "Workspace & Projects")
        row.add(
            Root.COLUMN_FLAGS,
            Root.FLAG_SUPPORTS_CREATE or
                Root.FLAG_SUPPORTS_SEARCH or
                Root.FLAG_SUPPORTS_IS_CHILD or
                Root.FLAG_LOCAL_ONLY
        )
        row.add(Root.COLUMN_AVAILABLE_BYTES, rootDir.usableSpace)
        row.add(Root.COLUMN_MIME_TYPES, "*/*")
        row.add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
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
        val parent = resolveFileForDocId(parentDocumentId)
        val children = parent.listFiles()
            ?.filter { !isBlockedFile(rootDir, it) }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }))
            ?: emptyList()
        for (child in children) {
            includeFile(result, docIdForFile(child), child)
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
        var hits = 0
        rootDir.walkTopDown()
            .onEnter { dir -> dir == rootDir || !isBlockedFile(rootDir, dir) }
            .forEach { file ->
                if (hits >= 100 || file == rootDir) return@forEach
                if (!isBlockedFile(rootDir, file) && file.name.lowercase(Locale.ROOT).contains(q)) {
                    includeFile(result, docIdForFile(file), file)
                    hits++
                }
            }
        return result
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        return runCatching {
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
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(file, accessMode)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = resolveFileForDocId(parentDocumentId)
        val cleanName = sanitizeDisplayName(displayName)
        if (isBlockedName(cleanName)) {
            throw FileNotFoundException("Blocked filename: $cleanName")
        }
        val target = resolveConfinedChild(parent, cleanName)
        val created = if (Document.MIME_TYPE_DIR == mimeType) {
            target.mkdir()
        } else {
            runCatching { target.createNewFile() }.getOrDefault(false)
        }
        if (!created) {
            throw FileNotFoundException("Unable to create document: $cleanName")
        }
        return docIdForFile(target)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        if (documentId == ROOT_DOC_ID) {
            throw FileNotFoundException("Cannot rename workspace root")
        }
        val source = resolveFileForDocId(documentId)
        val parent = source.parentFile ?: throw FileNotFoundException("No parent directory")
        val cleanName = sanitizeDisplayName(displayName)
        if (isBlockedName(cleanName)) {
            throw FileNotFoundException("Blocked filename: $cleanName")
        }
        val dest = resolveConfinedChild(parent, cleanName)
        if (!source.renameTo(dest)) {
            throw FileNotFoundException("Rename failed for $displayName")
        }
        return docIdForFile(dest)
    }

    override fun deleteDocument(documentId: String) {
        if (documentId == ROOT_DOC_ID) {
            throw FileNotFoundException("Cannot delete workspace root")
        }
        val file = resolveFileForDocId(documentId)
        val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
        if (!ok) {
            throw FileNotFoundException("Failed to delete ${file.name}")
        }
    }

    private fun includeFile(result: MatrixCursor, docId: String, file: File) {
        val isDir = file.isDirectory
        var flags = 0
        if (isDir) {
            if (file.canWrite()) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else {
            if (file.canWrite()) flags = flags or Document.FLAG_SUPPORTS_WRITE
        }
        if (docId != ROOT_DOC_ID && file.parentFile?.canWrite() == true) {
            flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        }
        val row = result.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, docId)
        row.add(Document.COLUMN_DISPLAY_NAME, if (docId == ROOT_DOC_ID) "Workspace" else file.name)
        row.add(Document.COLUMN_SIZE, if (isDir) 0L else file.length())
        row.add(Document.COLUMN_MIME_TYPE, if (isDir) Document.MIME_TYPE_DIR else mimeTypeForFile(file))
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(Document.COLUMN_FLAGS, flags)
    }

    private fun docIdForFile(file: File): String {
        val rootCanonical = rootDir.canonicalPath
        val targetCanonical = file.canonicalPath
        if (targetCanonical == rootCanonical) return ROOT_DOC_ID
        val rel = targetCanonical.removePrefix(rootCanonical).trimStart(File.separatorChar)
        return "$ROOT_ID:${rel.replace(File.separatorChar, '/')}"
    }

    private fun resolveFileForDocId(documentId: String): File {
        if (documentId == ROOT_DOC_ID) return rootDir
        if (!documentId.startsWith("$ROOT_ID:")) {
            throw FileNotFoundException("Unknown documentId: $documentId")
        }
        val rel = documentId.removePrefix("$ROOT_ID:")
        val candidate = File(rootDir, rel)
        val rootCanonical = rootDir.canonicalFile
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

    private fun resolveConfinedChild(parent: File, name: String): File {
        val candidate = File(parent, name)
        val rootCanonical = rootDir.canonicalFile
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
        const val AUTHORITY = "com.localagent.app.documents"
        const val ROOT_ID = "workspace"
        const val ROOT_DOC_ID = "workspace:"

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
