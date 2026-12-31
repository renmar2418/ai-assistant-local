package com.pocket.app.core.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.pocket.app.core.storage.PocketPaths
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder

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

data class ParsedSafPath(
    val treeUriString: String,
    val relativeSegments: List<String>,
    val isLegacyDirectUri: Boolean = false
) {
    val relativePath: String
        get() = relativeSegments.joinToString("/")
}

data class FileWriteResult(
    val displayPath: String,
    val previousContent: String,
    val bytesWritten: Int
)

/**
 * Manages unified file access across:
 * 1) App Workspace (always allowed, sandboxed)
 * 2) Authorized Android SAF folders (ACTION_OPEN_DOCUMENT_TREE, least privilege) via
 *    `saf://<treeUriEncoded>/<relative/path>` (and legacy `saf://<treeUri>`)
 * 3) Optional All Files Access (MANAGE_EXTERNAL_STORAGE / legacy external storage) when granted & toggled on
 */
class FileAccessManager(
    private val context: Context?,
    val workspaceDir: File,
    val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    private val prefs = context?.getSharedPreferences("local_agent_saf", Context.MODE_PRIVATE)

    init {
        if (!workspaceDir.exists()) workspaceDir.mkdirs()
    }

    fun isAllFilesAccessGranted(): Boolean {
        val ctx = context ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readGranted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            val writeGranted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            readGranted && writeGranted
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

    fun parseSafPath(path: String): Result<ParsedSafPath> {
        val grantedUris = prefs?.getStringSet("saf_uris", emptySet()).orEmpty()
        return Companion.parseSafPath(path, grantedUris)
    }

    /**
     * Resolves a user/agent-supplied local path strictly within authorized roots:
     * 1) `.pocket/...` -> confined inside [pocketPaths.rootDir] (blocking secrets/DBs)
     * 2) Relative/absolute workspace paths -> confined inside [workspaceDir]
     * 3) External storage -> only when All Files Access is BOTH granted & enabled
     */
    fun resolveLocalFile(requestedPath: String, allFilesEnabled: Boolean): Result<File> = runCatching {
        val trimmed = requestedPath.trim().ifBlank { "." }
        if (isSafPath(trimmed)) {
            throw IllegalArgumentException("Path '$requestedPath' is a SAF virtual URI; use SAF-aware file operations.")
        }

        val normalizedSlash = trimmed.replace('\\', '/').trimStart('/')
        if (normalizedSlash == PocketPaths.POCKET_ROOT_DIR_NAME ||
            normalizedSlash.startsWith("${PocketPaths.POCKET_ROOT_DIR_NAME}/")
        ) {
            val pocketRootCanon = pocketPaths.rootDir.canonicalFile
            val sub = normalizedSlash.removePrefix(PocketPaths.POCKET_ROOT_DIR_NAME).trimStart('/')
            val candidate = if (sub.isEmpty()) pocketRootCanon else File(pocketRootCanon, sub).canonicalFile
            val insidePocket = candidate.path == pocketRootCanon.path ||
                candidate.path.startsWith(pocketRootCanon.path + File.separator)
            if (!insidePocket) {
                throw SecurityException("Access denied for path '$requestedPath': traversal outside .pocket root.")
            }
            if (isBlockedPocketSecretPath(pocketRootCanon, candidate)) {
                throw SecurityException("Access denied for protected secret/database path '$requestedPath'.")
            }
            return@runCatching candidate
        }

        val allowFullStorage = allFilesEnabled && isAllFilesAccessGranted()
        val workspaceCanonical = workspaceDir.canonicalFile

        val candidate = if (File(trimmed).isAbsolute || trimmed.startsWith("/")) {
            File(trimmed).canonicalFile
        } else {
            File(workspaceCanonical, trimmed).canonicalFile
        }

        val insideWorkspace = candidate.path == workspaceCanonical.path ||
            candidate.path.startsWith(workspaceCanonical.path + File.separator)

        if (insideWorkspace) return@runCatching candidate

        val pocketRootCanon = pocketPaths.rootDir.canonicalFile
        val insidePocket = candidate.path == pocketRootCanon.path ||
            candidate.path.startsWith(pocketRootCanon.path + File.separator)
        if (insidePocket) {
            if (isBlockedPocketSecretPath(pocketRootCanon, candidate)) {
                throw SecurityException("Access denied for protected secret/database path '$requestedPath'.")
            }
            return@runCatching candidate
        }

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

    fun isReadOnlyPocketFile(file: File): Boolean {
        val pocketCanon = runCatching { pocketPaths.rootDir.canonicalFile }.getOrNull() ?: return false
        val targetCanon = runCatching { file.canonicalFile }.getOrNull() ?: return false
        if (targetCanon.path == pocketCanon.path) return true
        if (!targetCanon.path.startsWith(pocketCanon.path + File.separator)) return false
        val rel = targetCanon.relativeTo(pocketCanon).path.replace('\\', '/').lowercase()
        return isReadOnlyPocketRelativePath(rel)
    }

    fun listPocketEntries(subPath: String = "."): Result<List<UnifiedFileEntry>> = runCatching {
        val targetRel = if (subPath.trim().let { it.isEmpty() || it == "." }) {
            PocketPaths.POCKET_ROOT_DIR_NAME
        } else {
            val clean = subPath.trim().replace('\\', '/').trimStart('/')
            if (clean == PocketPaths.POCKET_ROOT_DIR_NAME || clean.startsWith("${PocketPaths.POCKET_ROOT_DIR_NAME}/")) {
                clean
            } else {
                "${PocketPaths.POCKET_ROOT_DIR_NAME}/$clean"
            }
        }
        val dir = resolveLocalFile(targetRel, allFilesEnabled = false).getOrThrow()
        if (!dir.exists() || !dir.isDirectory) return@runCatching emptyList()
        val pocketCanon = pocketPaths.rootDir.canonicalFile
        dir.listFiles()
            ?.filter { !isBlockedPocketSecretPath(pocketCanon, it.canonicalFile) }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            ?.map { f ->
                UnifiedFileEntry(
                    name = f.name,
                    path = f.absolutePath,
                    isDirectory = f.isDirectory,
                    sizeBytes = if (f.isFile) f.length() else 0L,
                    source = "pocket"
                )
            }
            ?: emptyList()
    }

    fun listEntries(relativePath: String, allFilesEnabled: Boolean): Result<List<UnifiedFileEntry>> = runCatching {
        val trimmed = relativePath.trim().ifBlank { "." }
        if (isSafPath(trimmed)) {
            val parsed = parseSafPath(trimmed).getOrThrow()
            val doc = resolveSafDocument(parsed) ?: throw IllegalArgumentException("SAF path does not exist: $trimmed")
            if (!doc.exists()) throw IllegalArgumentException("SAF path does not exist: $trimmed")
            if (!doc.isDirectory) {
                return@runCatching listOf(
                    UnifiedFileEntry(
                        name = doc.name ?: parsed.relativeSegments.lastOrNull() ?: "file",
                        path = buildSafPath(parsed.treeUriString, parsed.relativePath),
                        isDirectory = false,
                        sizeBytes = doc.length().coerceAtLeast(0L),
                        source = "saf"
                    )
                )
            }
            val basePrefix = parsed.relativePath
            return@runCatching doc.listFiles()
                .sortedWith(compareBy<DocumentFile> { !it.isDirectory }.thenBy { (it.name ?: "").lowercase() })
                .mapNotNull { child ->
                    val childName = child.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val childRel = if (basePrefix.isEmpty()) childName else "$basePrefix/$childName"
                    UnifiedFileEntry(
                        name = childName,
                        path = buildSafPath(parsed.treeUriString, childRel),
                        isDirectory = child.isDirectory,
                        sizeBytes = if (child.isDirectory) 0L else child.length().coerceAtLeast(0L),
                        source = "saf"
                    )
                }
        }

        val dir = resolveLocalFile(trimmed, allFilesEnabled).getOrThrow()
        if (!dir.exists()) throw IllegalArgumentException("Directory does not exist: ${dir.path}")
        if (!dir.isDirectory) {
            return@runCatching listOf(
                UnifiedFileEntry(dir.name, relativizeIfWorkspace(dir), false, dir.length(), "workspace")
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
        if (trimmed == ".") {
            for (grant in listSafGrants()) {
                entries.add(
                    UnifiedFileEntry(
                        name = "[SAF] ${grant.displayName}",
                        path = buildSafPath(grant.uriString),
                        isDirectory = true,
                        sizeBytes = 0L,
                        source = "saf"
                    )
                )
            }
        }
        entries
    }

    fun readTextFromSafOrLocal(
        path: String,
        allFilesEnabled: Boolean,
        maxBytes: Long = MAX_READ_BYTES
    ): Result<String> = runCatching {
        val trimmed = path.trim()
        if (isSafPath(trimmed)) {
            val ctx = context ?: error("Android Context required for SAF reads")
            val parsed = parseSafPath(trimmed).getOrThrow()
            val doc = resolveSafDocument(parsed)
            if (doc != null) {
                if (!doc.exists()) error("File not found: $trimmed")
                if (doc.isDirectory) error("Path is a directory: $trimmed")
                val declaredLen = doc.length()
                if (declaredLen > maxBytes) {
                    error("File '$trimmed' exceeds maximum read limit of ${maxBytes / (1024 * 1024)} MB ($declaredLen bytes)")
                }
                ctx.contentResolver.openInputStream(doc.uri)?.use { stream ->
                    readStreamBounded(stream, maxBytes, trimmed)
                } ?: error("Unable to open SAF file stream: $trimmed")
            } else if (parsed.isLegacyDirectUri) {
                val granted = prefs?.getStringSet("saf_uris", emptySet()).orEmpty()
                if (granted.none { parsed.treeUriString == it || parsed.treeUriString.startsWith(it) }) {
                    throw SecurityException("SAF URI is not authorized: $trimmed")
                }
                val rawUri = Uri.parse(parsed.treeUriString)
                ctx.contentResolver.openInputStream(rawUri)?.use { stream ->
                    readStreamBounded(stream, maxBytes, trimmed)
                } ?: error("Unable to open SAF URI: $rawUri")
            } else {
                error("File not found: $trimmed")
            }
        } else {
            val file = resolveLocalFile(trimmed, allFilesEnabled).getOrThrow()
            if (!file.exists()) error("File not found: $path")
            if (file.isDirectory) error("Path is a directory: $path")
            val len = file.length()
            if (len > maxBytes) {
                error("File '$path' exceeds maximum read limit of ${maxBytes / (1024 * 1024)} MB ($len bytes)")
            }
            file.inputStream().use { stream ->
                readStreamBounded(stream, maxBytes, path)
            }
        }
    }

    fun writeText(
        path: String,
        content: String,
        allFilesEnabled: Boolean
    ): Result<FileWriteResult> = runCatching {
        val trimmed = path.trim()
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (isSafPath(trimmed)) {
            val ctx = context ?: error("Android Context required for SAF writes")
            val parsed = parseSafPath(trimmed).getOrThrow()
            if (parsed.relativeSegments.isEmpty()) {
                throw IllegalArgumentException("Cannot overwrite SAF root folder as a file: $trimmed")
            }
            val (parentDoc, fileName) = resolveSafParent(parsed, createMissingDirs = true)
            val existing = parentDoc.findFile(fileName)
            if (existing != null && existing.isDirectory) {
                throw IllegalArgumentException("Cannot overwrite SAF directory as a file: $trimmed")
            }
            val before = if (existing != null && existing.exists() && existing.length() <= MAX_READ_BYTES) {
                runCatching {
                    ctx.contentResolver.openInputStream(existing.uri)?.use { readStreamBounded(it, MAX_READ_BYTES, trimmed) }
                }.getOrNull().orEmpty()
            } else ""

            val target = existing ?: parentDoc.createFile(guessMimeType(fileName), fileName)
                ?: error("Failed to create SAF file '$fileName' inside authorized folder")

            val outStream = runCatching { ctx.contentResolver.openOutputStream(target.uri, "wt") }.getOrNull()
                ?: ctx.contentResolver.openOutputStream(target.uri, "w")
                ?: error("Unable to open SAF output stream for '$trimmed'")
            outStream.use { os ->
                os.write(bytes)
                os.flush()
            }
            FileWriteResult(
                displayPath = buildSafPath(parsed.treeUriString, parsed.relativePath),
                previousContent = before,
                bytesWritten = bytes.size
            )
        } else {
            val file = resolveLocalFile(trimmed, allFilesEnabled).getOrThrow()
            if (isReadOnlyPocketFile(file)) {
                throw SecurityException("Read-only system path in .pocket: '$path'")
            }
            if (file.exists() && file.isDirectory) {
                throw IllegalArgumentException("Cannot overwrite directory as a file: $path")
            }
            val before = if (file.exists() && file.isFile && file.length() <= MAX_READ_BYTES) {
                runCatching {
                    file.inputStream().use { readStreamBounded(it, MAX_READ_BYTES, path) }
                }.getOrDefault("")
            } else ""
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            FileWriteResult(
                displayPath = relativizeIfWorkspace(file),
                previousContent = before,
                bytesWritten = bytes.size
            )
        }
    }

    fun deletePath(path: String, allFilesEnabled: Boolean): Result<String> = runCatching {
        val trimmed = path.trim()
        if (isSafPath(trimmed)) {
            val parsed = parseSafPath(trimmed).getOrThrow()
            if (parsed.relativeSegments.isEmpty()) {
                throw SecurityException("Refusing to delete SAF root folder")
            }
            val doc = resolveSafDocument(parsed) ?: error("File not found: $trimmed")
            if (!doc.exists()) error("File not found: $trimmed")
            if (!doc.delete()) error("Failed to delete $trimmed")
            "Deleted ${buildSafPath(parsed.treeUriString, parsed.relativePath)}"
        } else {
            val file = resolveLocalFile(trimmed, allFilesEnabled).getOrThrow()
            if (!file.exists()) error("File not found: $path")
            if (file.canonicalFile == workspaceDir.canonicalFile || isReadOnlyPocketFile(file)) {
                throw SecurityException("Refusing to delete protected root or read-only .pocket path: $path")
            }
            val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
            if (!ok) error("Failed to delete $path")
            "Deleted $path"
        }
    }

    fun globFiles(
        path: String,
        patternRegex: Regex,
        allFilesEnabled: Boolean,
        maxDepth: Int = 8,
        maxResults: Int = 80
    ): Result<List<String>> = runCatching {
        val trimmed = path.trim().ifBlank { "." }
        if (isSafPath(trimmed)) {
            val parsed = parseSafPath(trimmed).getOrThrow()
            val rootDoc = resolveSafDocument(parsed) ?: error("Path not found: $trimmed")
            if (!rootDoc.exists()) error("Path not found: $trimmed")
            val hits = mutableListOf<String>()

            fun walk(doc: DocumentFile, relPath: String, depth: Int) {
                if (hits.size >= maxResults || depth > maxDepth) return
                if (!doc.isDirectory) {
                    val name = doc.name ?: relPath.substringAfterLast('/')
                    if (patternRegex.matches(relPath) || patternRegex.matches(name)) {
                        hits.add(buildSafPath(parsed.treeUriString, relPath))
                    }
                    return
                }
                for (child in doc.listFiles()) {
                    if (hits.size >= maxResults) break
                    val childName = child.name?.takeIf { it.isNotBlank() } ?: continue
                    val childRel = if (relPath.isEmpty()) childName else "$relPath/$childName"
                    walk(child, childRel, depth + 1)
                }
            }

            walk(rootDoc, parsed.relativePath, 0)
            hits
        } else {
            val root = resolveLocalFile(trimmed, allFilesEnabled).getOrThrow()
            if (!root.exists()) error("Path not found: $path")
            root.walkTopDown()
                .maxDepth(maxDepth)
                .filter { it.isFile }
                .map { relativizeIfWorkspace(it).replace('\\', '/') }
                .filter { rel ->
                    val name = rel.substringAfterLast('/')
                    patternRegex.matches(rel) || patternRegex.matches(name)
                }
                .take(maxResults)
                .toList()
        }
    }

    fun searchFiles(
        path: String,
        query: String,
        allFilesEnabled: Boolean,
        maxDepth: Int = 6,
        maxMatches: Int = 40,
        maxFileBytes: Long = 512_000L,
        isRegex: Boolean = false,
        glob: String? = null,
        contextLines: Int = 0
    ): Result<List<String>> = runCatching {
        val trimmed = path.trim().ifBlank { "." }
        val matches = mutableListOf<String>()
        val searchRegex = if (isRegex) {
            Regex(query, RegexOption.IGNORE_CASE)
        } else null
        val globRegex = glob?.takeIf { it.isNotBlank() }?.let { globToSearchRegex(it) }
        val ctx = contextLines.coerceIn(0, 5)

        fun matchesLine(line: String): Boolean =
            if (searchRegex != null) searchRegex.containsMatchIn(line)
            else line.contains(query, ignoreCase = true)

        fun matchesGlob(relPath: String): Boolean {
            if (globRegex == null) return true
            val clean = relPath.replace('\\', '/')
            val name = clean.substringAfterLast('/')
            return globRegex.matches(clean) || globRegex.matches(name)
        }

        fun collectMatches(display: String, text: String) {
            val lines = text.lines()
            var idx = 0
            while (idx < lines.size && matches.size < maxMatches) {
                if (matchesLine(lines[idx])) {
                    if (ctx == 0) {
                        matches.add("$display:${idx + 1}: ${lines[idx].trim().take(180)}")
                    } else {
                        val start = (idx - ctx).coerceAtLeast(0)
                        val end = (idx + ctx).coerceAtMost(lines.lastIndex)
                        val block = buildString {
                            for (k in start..end) {
                                val sep = if (k == idx) ":" else "-"
                                append("$display$sep${k + 1}$sep ${lines[k].trimEnd().take(180)}")
                                if (k < end) append('\n')
                            }
                        }
                        matches.add(block)
                    }
                }
                idx++
            }
        }

        if (isSafPath(trimmed)) {
            val androidCtx = context ?: error("Android Context required for SAF search")
            val parsed = parseSafPath(trimmed).getOrThrow()
            val rootDoc = resolveSafDocument(parsed) ?: error("Path not found: $trimmed")
            if (!rootDoc.exists()) error("Path not found: $trimmed")

            fun walk(doc: DocumentFile, relPath: String, depth: Int) {
                if (matches.size >= maxMatches || depth > maxDepth) return
                val docName = doc.name ?: relPath.substringAfterLast('/')
                if (doc.isDirectory) {
                    if (docName in DEFAULT_IGNORED_DIRS) return
                    for (child in doc.listFiles()) {
                        if (matches.size >= maxMatches) break
                        val childName = child.name?.takeIf { it.isNotBlank() } ?: continue
                        val childRel = if (relPath.isEmpty()) childName else "$relPath/$childName"
                        walk(child, childRel, depth + 1)
                    }
                    return
                }
                if (!matchesGlob(relPath) || isLikelyBinaryName(docName)) return
                val len = doc.length()
                if (len in 0..maxFileBytes) {
                    runCatching {
                        val bytes = androidCtx.contentResolver.openInputStream(doc.uri)?.use {
                            readStreamBytesBounded(it, maxFileBytes, relPath)
                        } ?: return@runCatching
                        if (looksBinaryBytes(bytes)) return@runCatching
                        val display = buildSafPath(parsed.treeUriString, relPath)
                        collectMatches(display, String(bytes, Charsets.UTF_8))
                    }
                }
            }

            walk(rootDoc, parsed.relativePath, 0)
            matches
        } else {
            val root = resolveLocalFile(trimmed, allFilesEnabled).getOrThrow()
            if (!root.exists()) error("Path not found: $path")
            val gitIgnorePatterns = loadGitIgnorePatterns(root)

            root.walkTopDown()
                .onEnter { dir ->
                    if (dir == root) return@onEnter true
                    if (dir.name in DEFAULT_IGNORED_DIRS) return@onEnter false
                    val relDir = relativizeIfWorkspace(dir).replace('\\', '/')
                    if (relDir == ".harness/snapshots" || relDir.startsWith(".harness/snapshots/")) return@onEnter false
                    gitIgnorePatterns.none { it.matches(relDir) || it.matches(dir.name) }
                }
                .maxDepth(maxDepth)
                .filter { it.isFile && it.length() <= maxFileBytes && !isLikelyBinaryName(it.name) }
                .forEach { f ->
                    if (matches.size >= maxMatches) return@forEach
                    val rel = relativizeIfWorkspace(f).replace('\\', '/')
                    if (gitIgnorePatterns.any { it.matches(rel) || it.matches(f.name) }) return@forEach
                    if (!matchesGlob(rel)) return@forEach
                    runCatching {
                        val bytes = f.inputStream().use { readStreamBytesBounded(it, maxFileBytes, rel) }
                        if (looksBinaryBytes(bytes)) return@runCatching
                        collectMatches(rel, String(bytes, Charsets.UTF_8))
                    }
                }
            matches
        }
    }

    private fun loadGitIgnorePatterns(root: File): List<Regex> {
        val candidates = listOf(File(workspaceDir, ".gitignore"), File(root, ".gitignore")).distinctBy { it.canonicalPath }
        val patterns = mutableListOf<Regex>()
        for (gi in candidates) {
            if (!gi.exists() || !gi.isFile || gi.length() > 64_000L) continue
            runCatching {
                gi.readLines().forEach { raw ->
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) return@forEach
                    val cleaned = line.trimStart('/').trimEnd('/')
                    if (cleaned.isNotEmpty()) {
                        patterns.add(globToSearchRegex(cleaned))
                        if (!cleaned.contains('/')) {
                            patterns.add(globToSearchRegex("**/$cleaned"))
                            patterns.add(globToSearchRegex("**/$cleaned/**"))
                        }
                    }
                }
            }
        }
        return patterns
    }

    private fun readStreamBytesBounded(input: InputStream, maxBytes: Long, label: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalStateException("File '$label' exceeds limit ($maxBytes bytes)")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun looksBinaryBytes(bytes: ByteArray): Boolean {
        val sample = minOf(bytes.size, 4096)
        for (i in 0 until sample) {
            if (bytes[i].toInt() == 0) return true
        }
        return false
    }

    private fun isLikelyBinaryName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in BINARY_EXTENSIONS
    }

    private fun globToSearchRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < glob.length) {
            val c = glob[i]
            when {
                c == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
                    if (i + 2 < glob.length && glob[i + 2] == '/') {
                        sb.append("(?:.*/)?")
                        i += 3
                    } else {
                        sb.append(".*")
                        i += 2
                    }
                }
                c == '*' -> { sb.append("[^/]*"); i++ }
                c == '?' -> { sb.append("[^/]"); i++ }
                c in ".()+-^$|[]\\{}" -> { sb.append('\\').append(c); i++ }
                else -> { sb.append(c); i++ }
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    private fun resolveSafTreeRoot(treeUriString: String): DocumentFile {
        val ctx = context ?: error("Android Context required for SAF access")
        val granted = prefs?.getStringSet("saf_uris", emptySet()).orEmpty()
        if (treeUriString !in granted) {
            throw SecurityException("SAF folder is not authorized: '$treeUriString'. Grant folder access in Files & RAG first.")
        }
        return DocumentFile.fromTreeUri(ctx, Uri.parse(treeUriString))
            ?: error("Unable to access SAF tree root: $treeUriString")
    }

    private fun resolveSafDocument(parsed: ParsedSafPath): DocumentFile? {
        val root = runCatching { resolveSafTreeRoot(parsed.treeUriString) }.getOrElse { err ->
            if (parsed.isLegacyDirectUri) return null
            throw err
        }
        var current: DocumentFile = root
        for (segment in parsed.relativeSegments) {
            if (!current.isDirectory) return null
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    private fun resolveSafParent(parsed: ParsedSafPath, createMissingDirs: Boolean): Pair<DocumentFile, String> {
        val root = resolveSafTreeRoot(parsed.treeUriString)
        val segments = parsed.relativeSegments
        require(segments.isNotEmpty()) { "SAF path must include a file name" }
        var current: DocumentFile = root
        for (i in 0 until segments.lastIndex) {
            val seg = segments[i]
            if (!current.isDirectory) {
                throw IllegalArgumentException("Parent segment '${current.name}' is not a directory")
            }
            val next = current.findFile(seg) ?: if (createMissingDirs) {
                current.createDirectory(seg) ?: error("Failed to create SAF directory '$seg'")
            } else {
                error("SAF directory not found: '$seg'")
            }
            if (!next.isDirectory) {
                throw IllegalArgumentException("Path segment '$seg' is a file, not a directory")
            }
            current = next
        }
        return current to segments.last()
    }

    fun relativizeIfWorkspace(file: File): String {
        pocketPaths.toVirtualPath(file)?.let { return it }
        val ws = workspaceDir.canonicalFile.path
        val fp = file.canonicalFile.path
        return if (fp == ws) "." else if (fp.startsWith(ws + File.separator)) fp.removePrefix(ws + File.separator) else fp
    }

    companion object {
        const val SAF_PREFIX = "saf://"
        const val MAX_READ_BYTES: Long = 2L * 1024L * 1024L
        private val DEFAULT_IGNORED_DIRS = setOf(".git", "node_modules", "build", ".gradle", ".idea", "__pycache__", ".venv")
        private val BINARY_EXTENSIONS = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "mp3", "mp4", "wav", "ogg",
            "pdf", "zip", "gz", "tar", "7z", "apk", "jar", "dex", "so", "gguf", "bin", "db", "sqlite"
        )
        private val BLOCKED_POCKET_EXTENSIONS = setOf("jks", "p12", "pfx", "pem", "key", "keystore", "bks", "db", "db-wal", "db-shm", "sqlite")
        private val BLOCKED_POCKET_SEGMENTS = setOf("shared_prefs", "databases", "secrets", "oauth", "tokens")

        fun isReadOnlyPocketRelativePath(relLower: String): Boolean {
            val p = relLower.trimStart('/')
            if (p.isEmpty()) return true
            if (p == "config/.migrated") return true
            if (p == "pocket/mcp" || p.startsWith("pocket/mcp/")) return true
            if (p == "pocket/builtin" || p.startsWith("pocket/builtin/")) return true
            if (p == "pocket/media_cas" || p.startsWith("pocket/media_cas/")) return true
            if (p == "pocket/crashes" || p.startsWith("pocket/crashes/")) return true
            if (p.startsWith("pocket/brain/") && (p.contains("/.system_generated/") || p.endsWith("/.system_generated"))) return true
            return false
        }

        fun isBlockedPocketSecretPath(pocketRootCanon: File, candidateCanon: File): Boolean {
            if (candidateCanon.path == pocketRootCanon.path) return false
            if (!candidateCanon.path.startsWith(pocketRootCanon.path + File.separator)) return true
            val rel = candidateCanon.relativeTo(pocketRootCanon).path.replace('\\', '/')
            val segments = rel.split('/')
            return segments.any { seg ->
                val lower = seg.lowercase()
                lower == ".env" || lower.startsWith(".env.") ||
                    lower.contains("secret") || lower.contains("keystore") ||
                    lower in BLOCKED_POCKET_SEGMENTS ||
                    lower.substringAfterLast('.', "") in BLOCKED_POCKET_EXTENSIONS
            }
        }

        fun isSafPath(path: String): Boolean = path.trim().startsWith(SAF_PREFIX, ignoreCase = true)

        fun buildSafPath(treeUriString: String, relativePath: String = ""): String {
            val encodedTree = URLEncoder.encode(treeUriString, "UTF-8")
            val cleanRel = relativePath.replace('\\', '/').trim('/')
            return if (cleanRel.isEmpty()) "$SAF_PREFIX$encodedTree" else "$SAF_PREFIX$encodedTree/$cleanRel"
        }

        fun parseSafPath(path: String, grantedUris: Set<String> = emptySet()): Result<ParsedSafPath> = runCatching {
            val trimmed = path.trim()
            if (!isSafPath(trimmed)) {
                throw IllegalArgumentException("Not a SAF virtual path: '$path'")
            }
            val body = trimmed.substring(SAF_PREFIX.length)
            if (body.isBlank()) {
                throw IllegalArgumentException("Empty SAF path")
            }

            val treeUri: String
            val relRaw: String
            var isLegacyDirect = false

            if (body.startsWith("content://", ignoreCase = true) || body.startsWith("file://", ignoreCase = true)) {
                // Legacy unencoded format: saf://content://.../tree/... or saf://content://.../tree/.../sub/file.txt
                val matchedGrant = grantedUris
                    .sortedByDescending { it.length }
                    .firstOrNull { g -> body == g || body.startsWith("$g/") }
                if (matchedGrant != null) {
                    treeUri = matchedGrant
                    relRaw = if (body.length > matchedGrant.length) body.substring(matchedGrant.length + 1) else ""
                } else {
                    if (body.contains("/..") || body.contains("\\..") || body.lowercase().contains("%2e%2e")) {
                        throw SecurityException("Blocked path traversal in SAF virtual path: '$path'")
                    }
                    treeUri = body
                    relRaw = ""
                    isLegacyDirect = true
                }
            } else {
                val slashIdx = body.indexOf('/')
                val encodedTree = if (slashIdx >= 0) body.substring(0, slashIdx) else body
                relRaw = if (slashIdx >= 0) body.substring(slashIdx + 1) else ""
                treeUri = URLDecoder.decode(encodedTree, "UTF-8")
                if (treeUri.isBlank()) {
                    throw IllegalArgumentException("Invalid encoded SAF tree URI in '$path'")
                }
            }

            val segments = mutableListOf<String>()
            if (relRaw.isNotBlank()) {
                for (rawSeg in relRaw.split('/', '\\')) {
                    if (rawSeg.isEmpty() || rawSeg == ".") continue
                    val decoded = runCatching { URLDecoder.decode(rawSeg, "UTF-8") }.getOrDefault(rawSeg)
                    if (rawSeg == ".." ||
                        decoded == ".." ||
                        rawSeg.contains('\u0000') ||
                        decoded.contains('\u0000') ||
                        decoded.contains('/') ||
                        decoded.contains('\\')
                    ) {
                        throw SecurityException("Blocked path traversal segment '$rawSeg' in SAF virtual path: '$path'")
                    }
                    segments.add(rawSeg)
                }
            }
            ParsedSafPath(treeUriString = treeUri, relativeSegments = segments, isLegacyDirectUri = isLegacyDirect)
        }

        internal fun readStreamBounded(
            input: InputStream,
            maxBytes: Long = MAX_READ_BYTES,
            label: String = "stream"
        ): String {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IllegalStateException(
                        "File '$label' exceeds maximum read limit of ${maxBytes / (1024 * 1024)} MB ($maxBytes bytes)"
                    )
                }
                out.write(buf, 0, n)
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private fun guessMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
            "txt", "log" -> "text/plain"
            "md", "markdown" -> "text/markdown"
            "json" -> "application/json"
            "html", "htm" -> "text/html"
            "csv" -> "text/csv"
            else -> "application/octet-stream"
        }
    }
}
