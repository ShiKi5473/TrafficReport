package tw.taichung.trafficreport.data.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

enum class CaseStatus(val label: String) {
    DRAFT("草稿編輯中"),
    READY_TO_SUBMIT("素材已匯出"),
    SUBMITTED("已送件檢舉"),
    ARCHIVED("已結案歸檔");

    companion object {
        fun fromNameOrDefault(name: String?): CaseStatus =
            entries.firstOrNull { it.name == name } ?: DRAFT
    }
}

data class ValidationIssue(
    val field: String,
    val message: String,
    val isBlocking: Boolean = true
)

data class ReportCase(
    val id: Long = 0L,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val status: CaseStatus = CaseStatus.DRAFT,

    // Source video & trim window
    val sourceVideoUri: String = "",
    val sourceVideoName: String = "",
    val videoDurationMs: Long = 0L,
    val violationAnchorMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,

    // Exported evidence files
    val exportedVideoPath: String = "",
    val exportedVideoSizeBytes: Long = 0L,
    val extraVideoPaths: List<String> = emptyList(),
    val snapshotPaths: List<String> = emptyList(),

    // Violation Date & Time (Taichung format: yyyy-MM-dd + HHmm)
    val violationDate: String = "",       // e.g. "2026-12-25"
    val violationTimeHHmm: String = "",   // e.g. "1432"
    val violationSecond: Int = 0,
    val timestampSource: String = "",

    // License Plate & Vehicle Type
    val platePart1: String = "",          // e.g. "ABC"
    val platePart2: String = "",          // e.g. "1234"
    val vehicleType: VehicleType = VehicleType.PASSENGER_CAR,

    // Location (Taichung Portal structured fields)
    val latitude: Double? = null,
    val longitude: Double? = null,
    val gpsSource: String = "",
    val district: String = "",            // e.g. "西屯區"
    val road: String = "",                // e.g. "臺灣大道三段"
    val lane: String = "",                // 巷
    val alley: String = "",               // 弄
    val number: String = "",              // 號
    val subNumber: String = "",           // 之
    val kilometer: String = "",           // 公里 (如台74線 12.5K)
    val crossRoad: String = "",           // 交叉路口
    val locationNote: String = "",        // 地點備註

    // Violation Details
    val violationItemId: String = "",
    val violationDescription: String = "",

    // Portal Tracking (after submission)
    val portalCaseNumber: String = "",
    val portalQueryPassword: String = ""
) {
    val fullPlate: String
        get() = when {
            platePart1.isNotBlank() && platePart2.isNotBlank() -> "$platePart1-$platePart2"
            platePart1.isNotBlank() -> platePart1
            platePart2.isNotBlank() -> platePart2
            else -> ""
        }

    val formattedTimeDisplay: String
        get() {
            val t = violationTimeHHmm.filter { it.isDigit() }
            return if (t.length == 4) "${t.substring(0, 2)}:${t.substring(2, 4)}" else violationTimeHHmm
        }

    val fullAddressSummary: String
        get() = buildString {
            if (district.isNotBlank()) append("臺中市").append(district)
            if (road.isNotBlank()) append(road)
            if (lane.isNotBlank()) append("${lane}巷")
            if (alley.isNotBlank()) append("${alley}弄")
            if (number.isNotBlank()) {
                append("${number}號")
                if (subNumber.isNotBlank()) append("之$subNumber")
            }
            if (kilometer.isNotBlank()) append(" ${kilometer}公里處")
            if (crossRoad.isNotBlank()) append(" 與 $crossRoad 路口")
            if (locationNote.isNotBlank() && !isGeneratedLocationNote(locationNote.trim())) {
                if (isNotEmpty()) append(" ")
                append("($locationNote)")
            }
        }

    /**
     * 臺中檢舉官網僅受理今天往前 6 天內（含違規日共 7 日，`min: -6`）。
     * Returns remaining days (>= 0 means valid; < 0 means expired; null if date invalid/blank).
     */
    fun remainingReportDays(today: LocalDate = LocalDate.now(TAIPEI_ZONE)): Long? {
        val parsedDate = parseViolationLocalDate() ?: return null
        val deadline = runCatching { parsedDate.plusDays(MAX_REPORT_DAYS_BACK) }.getOrNull() ?: return null
        return runCatching { ChronoUnit.DAYS.between(today, deadline) }.getOrNull()
    }

    fun isExpired(today: LocalDate = LocalDate.now(TAIPEI_ZONE)): Boolean {
        val rem = remainingReportDays(today) ?: return false
        return rem < 0
    }

    /** Starts the case from the moment the video was handed over at; the later analysis keeps these values. */
    fun withMoment(moment: VideoMoment?): ReportCase {
        if (moment == null) return this
        val at = moment.recordedAt
        return copy(
            // 0 means "not chosen yet" and would become the middle of the video
            violationAnchorMs = moment.positionMs?.coerceAtLeast(1L) ?: violationAnchorMs,
            violationDate = at?.format(DATE_FMT) ?: violationDate,
            violationTimeHHmm = at?.format(HHMM_FMT) ?: violationTimeHHmm,
            violationSecond = at?.second ?: violationSecond,
            timestampSource = if (at != null) "Recora 播放位置" else timestampSource,
            latitude = moment.latitude ?: latitude,
            longitude = moment.longitude ?: longitude,
            gpsSource = if (moment.latitude != null) "Recora 播放位置" else gpsSource
        )
    }

    fun parseViolationLocalDate(): LocalDate? {
        if (violationDate.isBlank()) return null
        return runCatching { LocalDate.parse(violationDate.trim(), DATE_FMT) }.getOrNull()
    }

    fun hasPrimaryVideo(): Boolean =
        exportedVideoPath.isNotBlank() || sourceVideoUri.isNotBlank()

    fun totalVideoFileCount(): Int =
        (if (hasPrimaryVideo()) 1 else 0) + extraVideoPaths.count { it.isNotBlank() }

    fun totalEvidenceFileCount(): Int =
        totalVideoFileCount() + snapshotPaths.count { it.isNotBlank() }

    /**
     * Validates all mandatory Taichung Police tvrweb portal constraints,
     * including combined video + snapshot total package bytes (<= 100 MB).
     * The lists name videos of the case: in a format the portal refuses, not cut to the primary video's range, and
     * missing or unreadable.
     */
    fun validateForTaichungPortal(
        today: LocalDate = LocalDate.now(TAIPEI_ZONE),
        nowTime: java.time.LocalTime? = null,
        totalPackageBytesOverride: Long? = null,
        videosToExport: List<String> = emptyList(),
        uncutVideos: List<String> = emptyList(),
        unavailableVideos: List<String> = emptyList()
    ): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()

        if (platePart1.length < 2 || platePart2.length < 2) {
            issues += ValidationIssue("車牌號碼", "請填寫完整車牌前後段（至少各 2 碼，例如 ABC 與 1234）")
        }

        val parsedDate = parseViolationLocalDate()
        if (parsedDate == null) {
            issues += ValidationIssue("違規日期", "請填寫正確的違規日期 (YYYY-MM-DD)")
        } else {
            if (parsedDate.isAfter(today)) {
                issues += ValidationIssue("違規日期", "違規日期不可晚於今天")
            }
            val rem = remainingReportDays(today)
            if (rem != null && rem < 0) {
                issues += ValidationIssue("檢舉期限", "已超過檢舉期限（臺中官網僅受理今天往前 6 天內，已逾期 ${-rem} 天），系統將無法送件")
            }
        }

        val timeDigits = violationTimeHHmm.filter { it.isDigit() }
        val hh = timeDigits.take(2).toIntOrNull()
        val mm = timeDigits.drop(2).take(2).toIntOrNull()
        if (timeDigits.length != 4 || hh == null || mm == null || hh !in 0..23 || mm !in 0..59) {
            issues += ValidationIssue("違規時間", "請填寫 4 碼 24 小時制時間（例如 0830、2145）")
        } else if (parsedDate != null && parsedDate == today && nowTime != null) {
            val entered = java.time.LocalTime.of(hh, mm)
            if (entered.isAfter(nowTime.plusMinutes(5))) {
                issues += ValidationIssue("違規時間", "違規時間不可晚於目前時間")
            }
        }

        if (district.isBlank() || TaichungDistricts.normalizeDistrict(district) == null) {
            issues += ValidationIssue("行政區", "請選擇臺中市行政區（29 區之一）")
        }

        if (road.isBlank()) {
            issues += ValidationIssue("違規路段", "請填寫違規路段名稱（例如 臺灣大道三段）")
        }

        // Exact Taichung tvrweb rule: 路段公里數、巷弄號、交叉路口、地點備註請擇一填寫
        val hasDetailedLocation = kilometer.isNotBlank() ||
            lane.isNotBlank() ||
            alley.isNotBlank() ||
            number.isNotBlank() ||
            crossRoad.isNotBlank() ||
            locationNote.isNotBlank()
        if (!hasDetailedLocation) {
            issues += ValidationIssue(
                "詳細地點",
                "臺中檢舉系統規定：門牌號/巷弄、公里數、交叉路口、地點備註須至少填寫一項"
            )
        }

        if (violationItemId.isBlank()) {
            issues += ValidationIssue("違規項目", "請選擇對應之可檢舉違規項目")
        }

        if (violationDescription.isBlank()) {
            issues += ValidationIssue("違規事實說明", "請填寫簡要違規事實說明")
        } else if (violationDescription.length > 200) {
            issues += ValidationIssue("違規事實說明", "說明字數超過 200 字，部分欄位可能被截斷", isBlocking = false)
        }

        val count = totalEvidenceFileCount()
        if (count == 0) {
            issues += ValidationIssue("佐證檔案", "尚未匯出剪輯影片或擷取違規截圖", isBlocking = false)
        } else if (count > MAX_PORTAL_FILES) {
            issues += ValidationIssue("佐證檔案", "臺中檢舉系統最多僅能上傳 $MAX_PORTAL_FILES 個檔案（目前 $count 個）")
        }

        if (unavailableVideos.isNotEmpty()) {
            issues += ValidationIssue("影片檔案", "找不到或無法讀取 ${unavailableVideos.joinToString("、")}，請重新加入這支影片")
        }
        if (uncutVideos.isNotEmpty()) {
            issues += ValidationIssue(
                "另一鏡頭",
                "${uncutVideos.joinToString("、")} 還沒剪成跟主影片相同的區間，會以完整原檔上傳",
                isBlocking = false
            )
        }
        if (videosToExport.isNotEmpty()) {
            issues += ValidationIssue(
                "影片格式",
                "官網不接受 ${videosToExport.joinToString("、")} 的格式，請先到「影片與截圖」按「剪輯 MP4」"
            )
        }

        val effectiveBytes = totalPackageBytesOverride ?: exportedVideoSizeBytes
        if (effectiveBytes > MAX_PORTAL_TOTAL_BYTES) {
            val mb = effectiveBytes / (1024.0 * 1024.0)
            issues += ValidationIssue("檔案容量", "全部佐證檔案合計 ${"%.1f".format(mb)} MB，超過臺中檢舉系統 100MB 總容量上限，請剪輯或縮短區間，或移除部分影片、截圖")
        }

        return issues
    }

    fun generateDescription(): String {
        val item = ViolationCatalog.findById(violationItemId)
        val plateStr = fullPlate.ifBlank { "違規車輛" }
        val dateStr = violationDate.ifBlank { "當日" }
        val timeStr = formattedTimeDisplay.ifBlank { "" }
        val locStr = fullAddressSummary.ifBlank { "該路段" }
        val actionStr = item?.defaultDescriptionTemplate ?: "發生交通違規行為，全程如檢附影像所示。"
        val generated = "${dateStr} ${timeStr} 於${locStr}，車號 ${plateStr}：${actionStr}".trim()
        return if (generated.length <= 200) generated else generated.take(199) + "。"
    }

    companion object {
        val TAIPEI_ZONE: ZoneId = ZoneId.of("Asia/Taipei")
        val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val HHMM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HHmm")
        const val MAX_PORTAL_FILES = 5
        const val MAX_PORTAL_TOTAL_BYTES = 100L * 1024L * 1024L
        /** Matches the Taichung portal's own date rule (`min: -6`, 7 days inclusive). */
        const val MAX_REPORT_DAYS_BACK = 6L

        fun isGeneratedLocationNote(note: String): Boolean =
            note.startsWith("GPS ") && ("請手動確認路段" in note || "請確認門牌或路口" in note)

        fun fromEpochMillisToTaipei(millis: Long): LocalDateTime =
            Instant.ofEpochMilli(millis).atZone(TAIPEI_ZONE).toLocalDateTime()
    }
}
