package com.localagent.app.core.github

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.localagent.app.core.model.DownloadProgress
import com.localagent.app.core.model.GitHubReleaseInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import java.io.File

data class UpdateCheckResult(
    val release: GitHubReleaseInfo,
    val isUpdateAvailable: Boolean
)

/**
 * Checks GitHub Releases for newer APK versions, downloads them to cacheDir/updates/,
 * and launches Android's native package installer via FileProvider.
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

    fun downloadApk(context: Context, release: GitHubReleaseInfo): Flow<DownloadProgress> {
        val url = requireNotNull(release.apkDownloadUrl) { "Release ${release.tagName} has no APK asset attached." }
        val fileName = (release.apkAssetName ?: "ai-assistant-local-${release.tagName}.apk")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destFile = File(File(context.cacheDir, "updates"), fileName)
        return githubClient.downloadApk(url, destFile, release.tagName).onEach { prog ->
            if (prog.isComplete) {
                launchInstaller(context, destFile)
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

        /**
         * Compares semantic version tags (e.g. "v1.2.3" vs "1.2.0" or "1.2.3-beta.1").
         */
        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val remote = parseSemver(remoteTag) ?: return false
            val current = parseSemver(currentVersion) ?: return false
            for (i in 0..2) {
                if (remote[i] != current[i]) return remote[i] > current[i]
            }
            return false
        }

        private fun parseSemver(raw: String): List<Int>? {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
            val parts = cleaned.split(".")
            if (parts.isEmpty()) return null
            val nums = parts.mapNotNull { it.toIntOrNull() }
            if (nums.isEmpty()) return null
            return List(3) { idx -> nums.getOrElse(idx) { 0 } }
        }
    }
}
