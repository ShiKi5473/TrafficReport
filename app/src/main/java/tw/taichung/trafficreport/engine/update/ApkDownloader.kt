package tw.taichung.trafficreport.engine.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Downloads verified GitHub Release APKs into app cache (`cacheDir/updates/`)
 * and hands them off cleanly to Android's system package installer via FileProvider.
 */
class ApkDownloader(private val context: Context) {

    suspend fun downloadApk(
        release: ReleaseInfo,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        if (!GitHubUpdateChecker.isTrustedGitHubUrl(release.apkDownloadUrl)) {
            throw SecurityException("拒絕從非 GitHub HTTPS 來源下載 APK")
        }

        val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean up older downloaded APKs
        updateDir.listFiles()?.forEach { runCatching { it.delete() } }

        val safeName = release.apkFileName.replace(Regex("""[^A-Za-z0-9._\-]"""), "_").ifBlank { "update.apk" }
        val partFile = File(updateDir, "$safeName.part")
        val finalFile = File(updateDir, safeName)

        var currentUrl = release.apkDownloadUrl
        var conn: HttpURLConnection? = null
        try {
            // Follow up to 5 HTTPS redirects (GitHub Releases redirects to objects.githubusercontent.com)
            var redirects = 0
            while (redirects < 5) {
                if (!GitHubUpdateChecker.isTrustedGitHubUrl(currentUrl)) {
                    throw SecurityException("重新導向至非受信任網域：$currentUrl")
                }
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "TaichungTrafficReport-Updater/1.0 (Android)")
                }
                val code = c.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = c.getHeaderField("Location")
                    c.disconnect()
                    if (location.isNullOrBlank()) throw IOException("重新導向缺少 Location")
                    currentUrl = location
                    redirects++
                    continue
                }
                conn = c
                break
            }

            val activeConn = conn ?: throw IOException("超過重新導向次數上限")
            if (activeConn.responseCode != 200) {
                throw IOException("下載失敗（HTTP ${activeConn.responseCode}）")
            }

            val totalBytes = activeConn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            if (totalBytes > MAX_APK_BYTES) {
                throw IOException("APK 檔案大小異常（超過 200MB 限制）")
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L

            activeConn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        downloaded += n
                        if (downloaded > MAX_APK_BYTES) {
                            throw IOException("下載大小超過 200MB 安全上限")
                        }
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        if (totalBytes > 0L) {
                            onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f))
                        }
                    }
                }
            }

            // Verify SHA-256 checksum if provided by GitHub Release asset digest
            val expectedSha = release.sha256Digest
            if (!expectedSha.isNullOrBlank()) {
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    throw SecurityException("APK SHA-256 校驗失敗，檔案可能受損或遭竄改")
                }
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            onProgress(1f)
            finalFile
        } catch (e: Exception) {
            runCatching { partFile.delete() }
            runCatching { finalFile.delete() }
            throw e
        } finally {
            conn?.disconnect()
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun buildInstallPermissionSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildInstallApkIntent(apkFile: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    companion object {
        private const val MAX_APK_BYTES = 200L * 1024L * 1024L
    }
}
