package tw.taichung.trafficreport.engine.update

/**
 * Semantic version representation & comparison for GitHub Release tags
 * (supports "v1.2.3", "1.2.3", "1.2.3-debug", "1.2.0-beta1", etc.).
 */
data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String = ""
) : Comparable<SemanticVersion> {

    override fun compareTo(other: SemanticVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        // Stable release (empty preRelease) > pre-release (e.g. 1.1.0 > 1.1.0-beta1)
        return when {
            preRelease.isEmpty() && other.preRelease.isEmpty() -> 0
            preRelease.isEmpty() -> 1
            other.preRelease.isEmpty() -> -1
            else -> preRelease.compareTo(other.preRelease, ignoreCase = true)
        }
    }

    companion object {
        private val VERSION_REGEX = Regex("""^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-(.+))?$""")

        fun parse(raw: String?): SemanticVersion? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim()
            val match = VERSION_REGEX.matchEntire(cleaned) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: 0
            val patch = match.groupValues[3].toIntOrNull() ?: 0
            val suffix = match.groupValues[4].trim()
            // Treat "-debug" suffix from local debug builds as the same base version for comparison
            val normalizedPre = if (suffix.equals("debug", ignoreCase = true)) "" else suffix
            return SemanticVersion(major, minor, patch, normalizedPre)
        }

        fun isNewer(remoteVersion: String, currentVersion: String): Boolean {
            val remote = parse(remoteVersion) ?: return false
            val current = parse(currentVersion) ?: return false
            return remote > current
        }
    }
}

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val htmlUrl: String,
    val sha256Digest: String? = null
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}
