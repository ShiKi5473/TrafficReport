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

    // Delimited date & time allowing optional trailing 2-3 ms/sequence digits (e.g. VID_20261225_143218123.mp4)
    private val FULL_YEAR_DELIMITED_REGEX = Regex(
        """(?<!\d)(20\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])[-_. T]([01]\d|2[0-3])[-_.:]?([0-5]\d)[-_.:]?([0-5]\d)(?:\d{2,3})?(?!\d)"""
    )

    // Compact 14-digit timestamp (e.g. REC_20261225143218.mp4)
    private val FULL_YEAR_COMPACT_REGEX = Regex(
        """(?<!\d)(20\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])([01]\d|2[0-3])([0-5]\d)([0-5]\d)(?!\d)"""
    )

    // 2-digit year dashcam format e.g. FILE261225-143218F.MP4 or FILE261225-14321801F.MP4
    private val SHORT_YEAR_REGEX = Regex(
        """(?:^|[^0-9])([2-3]\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[-_]([01]\d|2[0-3])([0-5]\d)([0-5]\d)(?:\d{2,3})?(?:[^0-9]|$)"""
    )

    // Pixel/Android UTC naming PXL_20261225_063218123.mp4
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

        (FULL_YEAR_DELIMITED_REGEX.find(nameOnly) ?: FULL_YEAR_COMPACT_REGEX.find(nameOnly))?.let { m ->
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

    fun parseFromMp4MetadataDate(rawDate: String?): ExtractedTimestamp? {
        if (rawDate.isNullOrBlank()) return null
        val trimmed = rawDate.trim()

        if (trimmed.startsWith("1904") || trimmed.startsWith("1970")) return null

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
