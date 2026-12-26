package tw.taichung.trafficreport.engine.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Checks GitHub Releases API (`GET /repos/{owner}/{repo}/releases/latest`) for newer APK builds.
 * Validates HTTPS download URLs strictly against official GitHub hosts.
 */
class GitHubUpdateChecker(
    private val owner: String,
    private val repo: String,
    private val currentVersionName: String
) {
    suspend fun checkLatestRelease(): UpdateCheckResult = withContext(Dispatchers.IO) {
        runCatching {
            val apiUrl = URL("https://api.github.com/repos/$owner/$repo/releases/latest")
            val conn = (apiUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "TaichungTrafficReport/$currentVersionName (Android)")
            }
            try {
                when (conn.responseCode) {
                    200 -> {
                        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        parseReleaseResponse(body, currentVersionName)
                    }
                    404 -> UpdateCheckResult.UpToDate(currentVersionName, latestTag = null)
                    403 -> UpdateCheckResult.Error("GitHub API 暫時達到查詢頻率上限，請稍後再試")
                    else -> UpdateCheckResult.Error("檢查更新失敗（HTTP ${conn.responseCode}）")
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { e ->
            UpdateCheckResult.Error("無法連線檢查更新：${e.message ?: "請檢查網路連線"}")
        }
    }

    companion object {
        fun isTrustedGitHubUrl(rawUrl: String): Boolean {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase().orEmpty()
            return host == "github.com" ||
                host.endsWith(".github.com") ||
                host == "githubusercontent.com" ||
                host.endsWith(".githubusercontent.com")
        }

        internal fun parseReleaseResponse(
            jsonBody: String,
            currentVersionName: String
        ): UpdateCheckResult {
            val root = JSONObject(jsonBody)
            if (root.optBoolean("draft", false)) {
                return UpdateCheckResult.UpToDate(currentVersionName, null)
            }

            val tagName = root.optString("tag_name", "").trim()
            if (tagName.isBlank()) {
                return UpdateCheckResult.Error("遠端版本資訊格式不完整")
            }

            if (!SemanticVersion.isNewer(tagName, currentVersionName)) {
                return UpdateCheckResult.UpToDate(currentVersionName, tagName)
            }

            val assets = root.optJSONArray("assets") ?: JSONArray()
            val selectedAsset = selectBestApkAsset(assets)
                ?: return UpdateCheckResult.Error("偵測到新版本 $tagName，但尚未附帶 APK 安裝檔")

            val downloadUrl = selectedAsset.optString("browser_download_url", "").trim()
            if (!isTrustedGitHubUrl(downloadUrl)) {
                return UpdateCheckResult.Error("更新檔來源網域未通過安全驗證")
            }

            val rawDigest = selectedAsset.optString("digest", "").trim()
            val sha256 = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
                rawDigest.substringAfter(':').lowercase()
            } else {
                null
            }

            val htmlUrl = root.optString("html_url", "https://github.com")
            val release = ReleaseInfo(
                tagName = tagName,
                versionName = tagName.removePrefix("v").removePrefix("V"),
                title = root.optString("name", tagName).ifBlank { tagName },
                releaseNotes = root.optString("body", "").trim().ifBlank { "效能最佳化與問題修正。" },
                apkDownloadUrl = downloadUrl,
                apkFileName = selectedAsset.optString("name", "update.apk"),
                apkSizeBytes = selectedAsset.optLong("size", 0L),
                htmlUrl = htmlUrl,
                sha256Digest = sha256
            )
            return UpdateCheckResult.UpdateAvailable(release)
        }

        private fun selectBestApkAsset(assets: JSONArray): JSONObject? {
            val apkAssets = mutableListOf<JSONObject>()
            for (i in 0 until assets.length()) {
                val obj = assets.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").lowercase()
                if (name.endsWith(".apk")) {
                    apkAssets += obj
                }
            }
            if (apkAssets.isEmpty()) return null
            // Prefer non-debug release APK
            return apkAssets.firstOrNull { obj ->
                val n = obj.optString("name", "").lowercase()
                !n.contains("debug")
            } ?: apkAssets.first()
        }
    }
}
