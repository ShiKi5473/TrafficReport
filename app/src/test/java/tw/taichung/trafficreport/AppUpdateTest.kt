package tw.taichung.trafficreport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.engine.update.GitHubUpdateChecker
import tw.taichung.trafficreport.engine.update.SemanticVersion
import tw.taichung.trafficreport.engine.update.UpdateCheckResult

class AppUpdateTest {

    @Test
    fun comparesSemanticVersionsAccurately() {
        assertTrue(SemanticVersion.isNewer("v1.2.0", "1.1.0"))
        assertTrue(SemanticVersion.isNewer("v2.0.0", "1.9.9"))
        assertTrue(SemanticVersion.isNewer("1.1.1", "1.1.0-debug"))
        assertTrue(SemanticVersion.isNewer("v1.1.0", "1.1.0-beta1"))

        assertFalse(SemanticVersion.isNewer("v1.1.0", "1.1.0"))
        assertFalse(SemanticVersion.isNewer("v1.1.0", "1.1.0-debug"))
        assertFalse(SemanticVersion.isNewer("v1.0.9", "1.1.0"))
        assertFalse(SemanticVersion.isNewer("invalid-tag", "1.1.0"))
    }

    @Test
    fun validatesTrustedGitHubHttpsUrlsStrictly() {
        assertTrue(GitHubUpdateChecker.isTrustedGitHubUrl("https://github.com/ShiKi5473/TrafficReport/releases/download/v1.2.0/app-release.apk"))
        assertTrue(GitHubUpdateChecker.isTrustedGitHubUrl("https://objects.githubusercontent.com/github-production-release-asset/app.apk"))

        assertFalse(GitHubUpdateChecker.isTrustedGitHubUrl("http://github.com/ShiKi5473/TrafficReport/releases/download/v1.2.0/app.apk"))
        assertFalse(GitHubUpdateChecker.isTrustedGitHubUrl("https://evil-github.com/app.apk"))
        assertFalse(GitHubUpdateChecker.isTrustedGitHubUrl("https://example.com/app.apk"))
    }

    @Test
    fun parsesGitHubReleaseJsonAndPrefersReleaseApk() {
        val json = """
            {
              "tag_name": "v1.2.0",
              "name": "v1.2.0 效能優化",
              "body": "- 新增自動更新功能\n- 改善夜間車牌辨識",
              "draft": false,
              "html_url": "https://github.com/ShiKi5473/TrafficReport/releases/tag/v1.2.0",
              "assets": [
                {
                  "name": "app-debug.apk",
                  "size": 110000000,
                  "browser_download_url": "https://github.com/ShiKi5473/TrafficReport/releases/download/v1.2.0/app-debug.apk"
                },
                {
                  "name": "TaichungTrafficReport-v1.2.0-release.apk",
                  "size": 47000000,
                  "digest": "sha256:abcdef1234567890",
                  "browser_download_url": "https://github.com/ShiKi5473/TrafficReport/releases/download/v1.2.0/TaichungTrafficReport-v1.2.0-release.apk"
                }
              ]
            }
        """.trimIndent()

        val res = GitHubUpdateChecker.parseReleaseResponse(json, currentVersionName = "1.1.0")
        assertTrue(res is UpdateCheckResult.UpdateAvailable)
        val release = (res as UpdateCheckResult.UpdateAvailable).release
        assertEquals("v1.2.0", release.tagName)
        assertEquals("TaichungTrafficReport-v1.2.0-release.apk", release.apkFileName)
        assertEquals("abcdef1234567890", release.sha256Digest)

        val upToDate = GitHubUpdateChecker.parseReleaseResponse(json, currentVersionName = "1.2.0")
        assertTrue(upToDate is UpdateCheckResult.UpToDate)
    }

    @Test
    fun rejectsUntrustedAssetDownloadUrl() {
        val maliciousJson = """
            {
              "tag_name": "v9.9.9",
              "name": "Malicious",
              "body": "",
              "draft": false,
              "html_url": "https://github.com/ShiKi5473/TrafficReport/releases/tag/v9.9.9",
              "assets": [
                {
                  "name": "app-release.apk",
                  "size": 1000,
                  "browser_download_url": "https://evil-github.com/malware.apk"
                }
              ]
            }
        """.trimIndent()

        val res = GitHubUpdateChecker.parseReleaseResponse(maliciousJson, currentVersionName = "1.1.0")
        assertTrue(res is UpdateCheckResult.Error)
    }
}
