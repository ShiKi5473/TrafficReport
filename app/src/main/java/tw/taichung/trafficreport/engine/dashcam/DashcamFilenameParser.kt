package tw.taichung.trafficreport.engine.dashcam

import tw.taichung.trafficreport.data.model.ExtractedTimestamp
import tw.taichung.trafficreport.data.model.ReportCase
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Extracts recording start timestamps from common Taiwan dashcam filenames
 * (Mio, Garmin, Viofo, 70mai, DOD, Polaroid, Masigo, Nextbase, Android phones)
 * as well as MP4 METADATA_KEY_DATE values.
 */
object DashcamFilenameParser {

    // Pattern 1: 4-digit year with separators e.g. 2026_12_25_14_32_18, 2026-12-25_14-32-18, 20261225_143218, 2026_1225_143218
    private val FULL_YEAR_REGEX = Regex(
        """(?<!\d)(20\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])[-_. T]?([01]\d|2[0-3])[-_.:]?([0-5]\d)[-_.:]?([0-5]\d)(?!\d)"""
    )

    // Pattern 2: 2-digit year dashcam format e.g. FILE261225-143218F.MP4, 261225_143218.mp4
    private val SHORT_YEAR_REGEX = Regex(
        """(?:^|[^0-9])([2-3]\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[-_]([01]\d|2[0-3])([0-5]\d)([0-5]\d)(?:[^0-9]|$)"""
    )

    // Pattern 3: Pixel/Android UTC naming PXL_20261225_063218123.mp4
    private val PIXEL_UTC_REGEX = Regex(
        """PXL_(20\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])_([01]\d|2[0-3])([0-5]\d)([0-5]\d)""",
        RegexOption.IGNORE_CASE
    )

    fun parseFromFilename(filename: String?): ExtractedTimestamp? {
        if (filename.isNullOrBlank()) return null
        val nameOnly = filename.substringAfterLast('/').substringAfterLast('\\')

        PIXEL_UTC_REGEX.find(nameOnly)?.let { m ->
            val utcDt = buildLocalDateTime(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toInt()
            ) ?: return@let
            val taipei = utcDt.atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(ReportCase.TAIPEI_ZONE)
                .toLocalDateTime()
            return ExtractedTimestamp(taipei, "檔名解析 (Pixel UTC→台北時間)", 0.85f)
        }

        FULL_YEAR_REGEX.find(nameOnly)?.let { m ->
            val dt = buildLocalDateTime(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toInt()
            ) ?: return@let
            return ExtractedTimestamp(dt, "行車記錄器檔名解析", 0.82f)
        }

        SHORT_YEAR_REGEX.find(nameOnly)?.let { m ->
            val dt = buildLocalDateTime(
                2000 + m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toInt()
            ) ?: return@let
            return ExtractedTimestamp(dt, "行車記錄器短年份檔名解析", 0.78f)
        }

        return null
    }

    /**
     * Parses MP4 METADATA_KEY_DATE values such as:
     * - "20261225T063218.000Z" (Android MediaMetadataRetriever standard)
     * - "2026-12-25T14:32:18+08:00"
     * - "2026-12-25 14:32:18"
     */
    fun parseFromMp4MetadataDate(rawDate: String?): ExtractedTimestamp? {
        if (rawDate.isNullOrBlank()) return null
        val trimmed = rawDate.trim()

        // Guard against epoch zero / unset dashcam RTC (e.g. 1904, 1970, 2000)
        if (trimmed.startsWith("1904") || trimmed.startsWith("1970")) return null

        // Standard compact UTC format: 20261225T063218.000Z or 20261225T063218Z
        val compactUtc = Regex("""^(20\d{2})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})(?:\.\d+)?Z$""")
        compactUtc.matchEntire(trimmed)?.let { m ->
            val dt = buildLocalDateTime(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toInt()
            ) ?: return null
            val taipei = dt.atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(ReportCase.TAIPEI_ZONE)
                .toLocalDateTime()
            return ExtractedTimestamp(taipei, "MP4 內嵌建立時間 (UTC→台北時間)", 0.75f)
        }

        // ISO OffsetDateTime / Instant
        runCatching {
            val odt = OffsetDateTime.parse(trimmed)
            val taipei = odt.atZoneSameInstant(ReportCase.TAIPEI_ZONE).toLocalDateTime()
            if (taipei.year >= 2015) {
                return ExtractedTimestamp(taipei, "MP4 內嵌時間 (ISO)", 0.78f)
            }
        }

        runCatching {
            val instant = Instant.parse(trimmed)
            val taipei = instant.atZone(ReportCase.TAIPEI_ZONE).toLocalDateTime()
            if (taipei.year >= 2015) {
                return ExtractedTimestamp(taipei, "MP4 內嵌時間 (UTC)", 0.75f)
            }
        }

        // Local date-time without timezone
        val localFormats = listOf(
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
        )
        for (fmt in localFormats) {
            runCatching {
                val dt = LocalDateTime.parse(trimmed, fmt)
                if (dt.year >= 2015) {
                    return ExtractedTimestamp(dt, "MP4 內嵌建立時間", 0.72f)
                }
            }
        }

        return null
    }

    private fun buildLocalDateTime(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int
    ): LocalDateTime? {
        if (year !in 2015..2035) return null
        return runCatching { LocalDateTime.of(year, month, day, hour, minute, second) }.getOrNull()
    }
}
