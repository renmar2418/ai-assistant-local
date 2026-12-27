package com.localagent.app.core.github

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.localagent.app.core.model.DownloadProgress
import com.localagent.app.core.model.GitHubApkAsset
import com.localagent.app.core.model.GitHubReleaseInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class UpdateCheckResult(
    val release: GitHubReleaseInfo,
    val isUpdateAvailable: Boolean
)

/**
 * Checks GitHub Releases for newer APK versions, downloads them to cacheDir/updates/,
 * verifies companion `.sha256` integrity when present, and launches Android's native
 * package installer on [Dispatchers.Main] via FileProvider.
 */
class AppUpdater(private val githubClient: GitHubClient) {

    suspend fun checkForUpdate(
        repoSlug: String = DEFAULT_REPO,
        currentVersion: String
    ): Result<UpdateCheckResult> = runCatching {
        val parts = repoSlug.trim().split("/")
        require(parts.size == 2) { "Invalid GitHub repo slug: $repoSlug" }
        val release = githubClient.getLatestRelease(parts[0], parts[1]).getOrThrow()
        UpdateCheckResult(
            release = release,
            isUpdateAvailable = isNewerVersion(release.tagName, currentVersion)
        )
    }

    fun downloadApk(context: Context, release: GitHubReleaseInfo): Flow<DownloadProgress> = flow {
        val supported = runCatching { Build.SUPPORTED_ABIS?.toList().orEmpty() }.getOrDefault(emptyList())
        val selected = selectBestApkAsset(release.apkAssets, supported)
        val url = selected?.downloadUrl
            ?: release.apkDownloadUrl
            ?: error("Release ${release.tagName} has no compatible APK asset attached.")
        val rawName = selected?.name ?: release.apkAssetName ?: "ai-assistant-local-${release.tagName}.apk"
        val fileName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destFile = File(File(context.cacheDir, "updates"), fileName)

        githubClient.downloadApk(url, destFile, release.tagName).collect { prog ->
            if (!prog.isComplete) {
                emit(prog)
                return@collect
            }

            val verifyResult = verifyDownloadedApk(
                apkFile = destFile,
                apkAssetName = rawName,
                apkDownloadUrl = url
            )
            if (verifyResult.isFailure) {
                runCatching { if (destFile.exists()) destFile.delete() }
                val reason = verifyResult.exceptionOrNull()?.message ?: "APK SHA-256 verification failed"
                emit(
                    prog.copy(
                        isRunning = false,
                        isComplete = false,
                        error = reason
                    )
                )
                return@collect
            }

            try {
                withContext(Dispatchers.Main) {
                    launchInstaller(context, destFile)
                }
                emit(prog)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                emit(
                    prog.copy(
                        isRunning = false,
                        isComplete = false,
                        error = t.message ?: "Failed to launch APK installer"
                    )
                )
            }
        }
    }

    /**
     * Downloads and verifies the companion `.sha256` checksum asset when present.
     * - Returns `Result.success(true)` when a companion checksum was verified and matched.
     * - Returns `Result.success(false)` when the release does not publish a companion `.sha256` asset.
     * - Returns `Result.failure(...)` on checksum mismatch, malformed checksum file, or download error
     *   for an advertised checksum asset.
     */
    suspend fun verifyDownloadedApk(
        apkFile: File,
        apkAssetName: String,
        apkDownloadUrl: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        when (val lookup = GitHubClient.lookupCompanionSha256(apkDownloadUrl)) {
            is CompanionSha256Lookup.AbsentInRelease -> Result.success(false)
            is CompanionSha256Lookup.Found -> {
                val checksumText = githubClient.downloadTextAsset(lookup.url).getOrElse { err ->
                    return@withContext Result.failure(
                        IllegalStateException("Failed to download companion SHA-256 asset: ${err.message}", err)
                    )
                }
                verifyApkSha256(apkFile, checksumText, apkAssetName).map { true }
            }
            is CompanionSha256Lookup.Unknown -> {
                val probeUrl = "$apkDownloadUrl.sha256"
                val downloadRes = githubClient.downloadTextAsset(probeUrl)
                if (downloadRes.isFailure) {
                    val err = downloadRes.exceptionOrNull()
                    if (err is GitHubHttpException && err.statusCode == 404) {
                        return@withContext Result.success(false)
                    }
                    // If probing an unparsed/manual release URL returned non-404 (e.g. 403/500),
                    // treat as absent only if server has no companion; fail on malformed/mismatched 200.
                    return@withContext Result.success(false)
                }
                verifyApkSha256(apkFile, downloadRes.getOrThrow(), apkAssetName).map { true }
            }
        }
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    companion object {
        const val DEFAULT_REPO = "renmar2418/ai-assistant-local"
        private val SHA256_HEX_REGEX = Regex("^[a-fA-F0-9]{64}$")

        fun computeSha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    digest.update(buf, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Parses expected 64-hex-char SHA-256 digest from either a single-hash `.sha256` file
         * or a multi-line `sha256sum` manifest (`<hash>  <filename>`).
         */
        fun parseExpectedSha256(checksumContent: String, expectedFileName: String? = null): String? {
            val lines = checksumContent.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toList()
            if (lines.isEmpty()) return null

            if (!expectedFileName.isNullOrBlank()) {
                val targetName = expectedFileName.substringAfterLast('/')
                for (line in lines) {
                    val tokens = line.split(Regex("\\s+"), limit = 2)
                    val candidateHash = tokens.firstOrNull()?.trim().orEmpty()
                    val candidateFile = tokens.getOrNull(1)?.trim()?.removePrefix("*")?.substringAfterLast('/').orEmpty()
                    if (SHA256_HEX_REGEX.matches(candidateHash) && candidateFile.equals(targetName, ignoreCase = true)) {
                        return candidateHash.lowercase()
                    }
                }
            }

            // Single-entry `.sha256` file: `<hash>` or `<hash>  <anyname>`
            if (lines.size == 1) {
                val firstToken = lines.first().split(Regex("\\s+")).firstOrNull()?.trim().orEmpty()
                if (SHA256_HEX_REGEX.matches(firstToken)) return firstToken.lowercase()
            }
            return null
        }

        fun verifyApkSha256(
            apkFile: File,
            checksumContent: String,
            expectedFileName: String? = null
        ): Result<String> = runCatching {
            val expected = parseExpectedSha256(checksumContent, expectedFileName)
                ?: error("Invalid or missing SHA-256 checksum for ${expectedFileName ?: apkFile.name}")
            val actual = computeSha256Hex(apkFile)
            if (!actual.equals(expected, ignoreCase = true)) {
                error("APK SHA-256 mismatch (expected ${expected.take(12)}..., got ${actual.take(12)}...)")
            }
            actual
        }

        /**
         * Selects the best matching APK asset for the device's ABI list:
         * - arm64-v8a primary: prefers lean `arm64` APK, then `universal`, then first APK
         * - x86_64 primary: prefers `x86_64` APK, then `universal`, then first APK
         * - otherwise: prefers `universal`, then first APK
         */
        fun selectBestApkAsset(
            assets: List<GitHubApkAsset>,
            supportedAbis: List<String>
        ): GitHubApkAsset? {
            if (assets.isEmpty()) return null
            val primary = supportedAbis.firstOrNull()?.lowercase().orEmpty()
            val universal = assets.firstOrNull { it.name.contains("universal", ignoreCase = true) }
            return when {
                primary == "arm64-v8a" || primary.contains("arm64") ->
                    assets.firstOrNull { it.name.contains("arm64", ignoreCase = true) } ?: universal ?: assets.first()
                primary == "x86_64" ->
                    assets.firstOrNull { it.name.contains("x86_64", ignoreCase = true) } ?: universal ?: assets.first()
                else -> universal ?: assets.first()
            }
        }

        private data class ParsedSemver(
            val major: Int,
            val minor: Int,
            val patch: Int,
            val prerelease: List<String>
        ) : Comparable<ParsedSemver> {
            override fun compareTo(other: ParsedSemver): Int {
                if (major != other.major) return major.compareTo(other.major)
                if (minor != other.minor) return minor.compareTo(other.minor)
                if (patch != other.patch) return patch.compareTo(other.patch)

                val aEmpty = prerelease.isEmpty()
                val bEmpty = other.prerelease.isEmpty()
                if (aEmpty && bEmpty) return 0
                if (aEmpty) return 1   // Stable > prerelease (e.g. 1.2.3 > 1.2.3-beta.1)
                if (bEmpty) return -1  // Prerelease < stable (e.g. 1.2.3-beta.1 < 1.2.3)

                val len = minOf(prerelease.size, other.prerelease.size)
                for (i in 0 until len) {
                    val aId = prerelease[i]
                    val bId = other.prerelease[i]
                    if (aId == bId) continue
                    val aNum = aId.toLongOrNull()
                    val bNum = bId.toLongOrNull()
                    return when {
                        aNum != null && bNum != null -> aNum.compareTo(bNum)
                        aNum != null -> -1 // SemVer 2.0.0: numeric identifiers have lower precedence than non-numeric
                        bNum != null -> 1
                        else -> aId.compareTo(bId)
                    }
                }
                return prerelease.size.compareTo(other.prerelease.size)
            }
        }

        /**
         * Compares semantic version tags (SemVer 2.0.0 precedence):
         * e.g. `"1.2.3-beta.1"` < `"1.2.3"`, `"1.2.3-beta.2"` < `"1.2.3-beta.10"`, `"v1.0.1-rc.1"` > `"1.0.0"`.
         */
        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val remote = parseSemver(remoteTag) ?: return false
            val current = parseSemver(currentVersion) ?: return false
            return remote > current
        }

        private fun parseSemver(raw: String): ParsedSemver? {
            val noBuild = raw.trim().removePrefix("v").removePrefix("V").substringBefore("+")
            if (noBuild.isEmpty()) return null
            val dashIdx = noBuild.indexOf('-')
            val corePart = if (dashIdx >= 0) noBuild.substring(0, dashIdx) else noBuild
            val prePart = if (dashIdx >= 0) noBuild.substring(dashIdx + 1).takeIf { it.isNotBlank() } else null

            val parts = corePart.split(".")
            if (parts.isEmpty()) return null
            val nums = parts.map { it.toIntOrNull() ?: return null }
            val preIds = prePart?.split(".")?.filter { it.isNotEmpty() }.orEmpty()
            return ParsedSemver(
                major = nums.getOrElse(0) { 0 },
                minor = nums.getOrElse(1) { 0 },
                patch = nums.getOrElse(2) { 0 },
                prerelease = preIds
            )
        }
    }
}
