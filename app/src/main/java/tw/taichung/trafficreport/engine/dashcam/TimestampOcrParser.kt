package tw.taichung.trafficreport.engine.dashcam

import tw.taichung.trafficreport.data.model.ExtractedTimestamp
import java.time.LocalDateTime

/**
 * Parses timestamps and GPS coordinates printed directly on dashcam video overlays
 * (top/bottom watermark strips) after ML Kit OCR.
 */
object TimestampOcrParser {

    private val YMD_TIME_REGEX = Regex(
        """(?<!\d)(20[1-3]\d)\s*[/.\-]\s*([01]?\d)\s*[/.\-]\s*([0-3]?\d)\s+([0-2]?\d)\s*[:.;]\s*([0-5]\d)(?:\s*[:.;]\s*([0-5]\d))?"""
    )

    // Matches both DD/MM/YYYY and MM/DD/YYYY HH:MM:SS
    private val DMY_OR_MDY_TIME_REGEX = Regex(
        """(?<!\d)([0-3]?\d)\s*[/.\-]\s*([0-3]?\d)\s*[/.\-]\s*(20[1-3]\d)\s+([0-2]?\d)\s*[:.;]\s*([0-5]\d)(?:\s*[:.;]\s*([0-5]\d))?"""
    )

    private val ROC_TIME_REGEX = Regex(
        """(?<!\d)(1[012]\d)\s*[/.\-]\s*([01]?\d)\s*[/.\-]\s*([0-3]?\d)\s+([0-2]?\d)\s*[:.;]\s*([0-5]\d)(?:\s*[:.;]\s*([0-5]\d))?"""
    )

    // Word-bounded GPS regexes so "ON 24.1623 NEW 120.6401" never steals N/W from English words
    private val GPS_PREFIX_NE_REGEX = Regex(
        """(?<![A-Za-z])([NS])\s*(\d{1,2}\.\d{3,7})[\s,;/]+(?<![A-Za-z])([EW])\s*(\d{2,3}\.\d{3,7})""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_PREFIX_EN_REGEX = Regex(
        """(?<![A-Za-z])([EW])\s*(\d{2,3}\.\d{3,7})[\s,;/]+(?<![A-Za-z])([NS])\s*(\d{1,2}\.\d{3,7})""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_SUFFIX_NE_REGEX = Regex(
        """(\d{1,2}\.\d{3,7})\s*°?\s*([NS])(?![A-Za-z])[\s,;/]+(\d{2,3}\.\d{3,7})\s*°?\s*([EW])(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_SUFFIX_EN_REGEX = Regex(
        """(\d{2,3}\.\d{3,7})\s*°?\s*([EW])(?![A-Za-z])[\s,;/]+(\d{1,2}\.\d{3,7})\s*°?\s*([NS])(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_DMS_REGEX = Regex(
        """(\d{1,2})°\s*(\d{1,2})['′]\s*(\d{1,2}(?:\.\d+)?)["″]?\s*([NS])(?![A-Za-z])[\s,;/]+(\d{2,3})°\s*(\d{1,2})['′]\s*(\d{1,2}(?:\.\d+)?)["″]?\s*([EW])(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_TAIWAN_PAIR_REGEX = Regex(
        """(?<!\d)(2[1-6]\.\d{4,7})\D{1,15}(1(?:1[89]|2[0-2])\.\d{4,7})(?!\d)"""
    )

    fun parseTimestampFromOcr(rawOcrText: String): ExtractedTimestamp? {
        if (rawOcrText.isBlank()) return null
        val cleaned = normalizeNumericOcrNoise(rawOcrText)

        YMD_TIME_REGEX.find(cleaned)?.let { m ->
            val dt = buildDateTime(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toIntOrNull() ?: 0
            )
            if (dt != null) {
                return ExtractedTimestamp(dt, "影片時間浮水印 OCR", 0.94f)
            }
        }

        DMY_OR_MDY_TIME_REGEX.find(cleaned)?.let { m ->
            val d1 = m.groupValues[1].toInt()
            val d2 = m.groupValues[2].toInt()
            val (month, day) = when {
                d1 > 12 -> d2 to d1 // definitely DD/MM/YYYY
                d2 > 12 -> d1 to d2 // definitely MM/DD/YYYY
                else -> d2 to d1    // default DD/MM/YYYY
            }
            val dt = buildDateTime(
                m.groupValues[3].toInt(),
                month,
                day,
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toIntOrNull() ?: 0
            )
            if (dt != null) {
                return ExtractedTimestamp(dt, "影片時間浮水印 OCR (DMY/MDY)", 0.90f)
            }
        }

        ROC_TIME_REGEX.find(cleaned)?.let { m ->
            val year = 1911 + m.groupValues[1].toInt()
            val dt = buildDateTime(
                year,
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toIntOrNull() ?: 0
            )
            if (dt != null) {
                return ExtractedTimestamp(dt, "影片時間浮水印 OCR (民國年)", 0.88f)
            }
        }

        return null
    }

    fun parseCoordinateFromText(rawText: String): Pair<Double, Double>? {
        if (rawText.isBlank()) return null
        val text = normalizeNumericOcrNoise(rawText)
            .replace('，', ',')
            .replace('：', ':')

        GPS_DMS_REGEX.find(text)?.let { m ->
            val lat = dmsToDecimal(
                m.groupValues[1].toDouble(),
                m.groupValues[2].toDouble(),
                m.groupValues[3].toDouble(),
                m.groupValues[4].uppercase()
            ) ?: return@let
            val lon = dmsToDecimal(
                m.groupValues[5].toDouble(),
                m.groupValues[6].toDouble(),
                m.groupValues[7].toDouble(),
                m.groupValues[8].uppercase()
            ) ?: return@let
            if (NmeaParser.isValidCoordinate(lat, lon)) return lat to lon
        }

        GPS_PREFIX_NE_REGEX.find(text)?.let { m ->
            val lat = applySign(m.groupValues[2].toDoubleOrNull() ?: return@let, m.groupValues[1])
            val lon = applySign(m.groupValues[4].toDoubleOrNull() ?: return@let, m.groupValues[3])
            if (NmeaParser.isValidCoordinate(lat, lon)) return lat to lon
        }

        GPS_PREFIX_EN_REGEX.find(text)?.let { m ->
            val lon = applySign(m.groupValues[2].toDoubleOrNull() ?: return@let, m.groupValues[1])
            val lat = applySign(m.groupValues[4].toDoubleOrNull() ?: return@let, m.groupValues[3])
            if (NmeaParser.isValidCoordinate(lat, lon)) return lat to lon
        }

        GPS_SUFFIX_NE_REGEX.find(text)?.let { m ->
            val lat = applySign(m.groupValues[1].toDoubleOrNull() ?: return@let, m.groupValues[2])
            val lon = applySign(m.groupValues[3].toDoubleOrNull() ?: return@let, m.groupValues[4])
            if (NmeaParser.isValidCoordinate(lat, lon)) return lat to lon
        }

        GPS_SUFFIX_EN_REGEX.find(text)?.let { m ->
            val lon = applySign(m.groupValues[1].toDoubleOrNull() ?: return@let, m.groupValues[2])
            val lat = applySign(m.groupValues[3].toDoubleOrNull() ?: return@let, m.groupValues[4])
            if (NmeaParser.isValidCoordinate(lat, lon)) return lat to lon
        }

        GPS_TAIWAN_PAIR_REGEX.find(text)?.let { m ->
            val lat = m.groupValues[1].toDoubleOrNull() ?: return@let
            val lon = m.groupValues[2].toDoubleOrNull() ?: return@let
            if (NmeaParser.isValidCoordinate(lat, lon)) return lat to lon
        }

        return null
    }

    private fun normalizeNumericOcrNoise(raw: String): String {
        return raw
            .replace('：', ':')
            .replace('／', '/')
            .replace('—', '-')
            .replace('–', '-')
            .replace(Regex("""(?<=\d)[Oo](?=\d|[:/.\-])|(?<=[:/.\-])[Oo](?=\d)"""), "0")
            .replace(Regex("""(?<=\d)[Il|](?=\d|[:/.\-])|(?<=[:/.\-])[Il|](?=\d)"""), "1")
    }

    private fun buildDateTime(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int
    ): LocalDateTime? {
        if (year !in 2015..2035) return null
        if (month !in 1..12 || day !in 1..31) return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        return runCatching { LocalDateTime.of(year, month, day, hour, minute, second) }.getOrNull()
    }

    private fun dmsToDecimal(d: Double, m: Double, s: Double, hemi: String): Double? {
        if (m < 0.0 || m >= 60.0 || s < 0.0 || s >= 60.0) return null
        val v = d + (m / 60.0) + (s / 3600.0)
        return applySign(v, hemi)
    }

    private fun applySign(v: Double, hemi: String): Double {
        return if (hemi.equals("S", true) || hemi.equals("W", true)) -v else v
    }
}
