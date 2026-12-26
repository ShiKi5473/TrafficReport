package tw.taichung.trafficreport.engine.media

import kotlin.math.ceil

/** What an export has to do with an extra video. */
enum class ExportStep {
    /** Uploaded as it is. */
    NONE,

    /** The other camera of the same recording: cut to the same range as the primary video. */
    CUT_WITH_MAIN,

    /** Not a format the portal takes: converted to MP4 at full length. */
    CONVERT_WHOLE
}

/** Which videos the police portal takes, which ones show the same moment, and how large an export may be. */
object EvidenceVideoRules {

    /** Video types in the `accept` list of the portal's upload field; it refuses any other extension. */
    val PORTAL_EXTENSIONS = setOf("mp4", "mov", "wmv", "avi", "3gp")

    /** Enough of a file's start to recognise its container. */
    const val HEADER_BYTES = 512

    private const val BYTES_PER_MB = 1024.0 * 1024.0

    /** Below the portal's 100 MB, because an encoder can overshoot its bitrate. */
    private const val SAFE_TOTAL_MB = 95
    private const val MIN_BUDGET_MB = 10

    // Same names as Recora's FileNames.CAMERA_RE: FILE260923-131459F, 20260814081925_002902R, with a clip range after it
    private val CAMERA_RE = Regex("""^([A-Za-z]+\d{6}-\d{6}|\d{14}_\d+)([FR])(.*)$""", RegexOption.IGNORE_CASE)
    private val COPY_SUFFIX_RE = Regex("""_[0-9a-f]{6}$""")

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    /** Dashcam .TS files start every 188 bytes (192 in M2TS, after a 4-byte time code) with 0x47. */
    fun isMpegTs(header: ByteArray): Boolean {
        fun syncAt(first: Int, packet: Int) = (0..2).all { header.getOrNull(first + it * packet) == 0x47.toByte() }
        return syncAt(0, 188) || syncAt(4, 192)
    }

    private fun isMp4Family(header: ByteArray): Boolean =
        header.size >= 8 && String(header, 4, 4, Charsets.ISO_8859_1) == "ftyp"

    /**
     * Whether the police can take and play this video without converting it. The content decides, not only the name:
     * v1.2.2 and older saved .TS recordings under an .mp4 name.
     */
    fun isPortalReady(name: String, header: ByteArray): Boolean = when {
        isMpegTs(header) -> false
        isMp4Family(header) -> true
        else -> extensionOf(name) in PORTAL_EXTENSIONS
    }

    /** The extension for our own copy of a video, matching what is really inside. */
    fun storedExtension(name: String, header: ByteArray): String {
        val ext = extensionOf(name).filter { it in 'a'..'z' || it in '0'..'9' }.take(5)
        return when {
            isMpegTs(header) -> "ts"
            ext in PORTAL_EXTENSIONS -> ext
            isMp4Family(header) -> "mp4"
            else -> ext.ifBlank { "video" }
        }
    }

    /** The file name without its extension, limited to characters that are safe in our evidence folder. */
    fun safeStem(name: String): String =
        name.substringBeforeLast('.')
            .replace(Regex("""[^A-Za-z0-9_\-\u4e00-\u9fa5]"""), "_")
            .trim('_')
            .take(60)
            .trimEnd('_')

    /**
     * Whether two file names are the front and rear camera of the same recording, so that a position in one is the
     * same moment in the other. [storedName] is the name of our copy (see [copyName]).
     */
    fun isOtherCamera(mainName: String, storedName: String): Boolean {
        val main = CAMERA_RE.matchEntire(safeStem(mainName))?.groupValues ?: return false
        val other = CAMERA_RE.matchEntire(safeStem(storedName.substringBeforeLast('.').replace(COPY_SUFFIX_RE, "")))?.groupValues ?: return false
        return main[1].equals(other[1], ignoreCase = true) &&
            !main[2].equals(other[2], ignoreCase = true) &&
            withoutPart(main[3]).equals(withoutPart(other[3]), ignoreCase = true)
    }

    /** The dashcam maker's app also numbers the cameras: …F_P1.mp4 and …R_P2.mp4. */
    private fun withoutPart(rest: String): String =
        if (rest.startsWith("_P1", ignoreCase = true) || rest.startsWith("_P2", ignoreCase = true)) rest.drop(3) else rest

    /** The name of our copy of an extra video; [unique] is 6 hex digits, so two videos of the same name can coexist. */
    fun copyName(displayName: String, unique: String, extension: String): String =
        "${safeStem(displayName).ifBlank { "extra_video" }}_$unique.$extension"

    fun exportStep(isOtherCamera: Boolean, isPortalReady: Boolean): ExportStep = when {
        isOtherCamera -> ExportStep.CUT_WITH_MAIN
        !isPortalReady -> ExportStep.CONVERT_WHOLE
        else -> ExportStep.NONE
    }

    /**
     * The size limit for each of [videoCount] videos made in one export, so that together with [otherBytes]
     * (snapshots and videos uploaded as they are) they stay below the portal's total.
     */
    fun budgetPerVideoMb(targetMb: Int, videoCount: Int, otherBytes: Long): Int {
        val room = SAFE_TOTAL_MB - ceil(otherBytes / BYTES_PER_MB).toInt()
        return minOf(targetMb, room / videoCount.coerceAtLeast(1)).coerceAtLeast(MIN_BUDGET_MB)
    }
}
