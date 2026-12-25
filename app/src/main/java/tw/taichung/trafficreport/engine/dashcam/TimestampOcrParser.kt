package tw.taichung.trafficreport.engine.dashcam

import tw.taichung.trafficreport.data.model.ExtractedTimestamp
import java.time.LocalDateTime

/**
 * Parses timestamps and GPS coordinates printed directly on dashcam video overlays
 * (top/bottom watermark strips) after ML Kit OCR.
 */
object TimestampOcrParser {

    // Matches 2026/12/25 14:32:18, 2026-12-25 14:32:18, 2026.12.25 14:32:18, or compact 2026/12/25 14:32
    private val YMD_TIME_REGEX = Regex(
        """(20[1-3]\d)\s*[/.\-]\s*([01]?\d)\s*[/.\-]\s*([0-3]?\d)\s+([0-2]?\d)\s*[:.;]\s*([0-5]\d)(?:\s*[:.;]\s*([0-5]\d))?"""
    )

    // Matches DD/MM/YYYY HH:MM:SS (some European/Garmin firmwares)
    private val DMY_TIME_REGEX = Regex(
        """([0-3]?\d)\s*[/.\-]\s*([01]?\d)\s*[/.\-]\s*(20[1-3]\d)\s+([0-2]?\d)\s*[:.;]\s*([0-5]\d)(?:\s*[:.;]\s*([0-5]\d))?"""
    )

    // Matches ROC year 113/12/25 14:32:18 -> 2024/12/25
    private val ROC_TIME_REGEX = Regex(
        """(?<!\d)(1[012]\d)\s*[/.\-]\s*([01]?\d)\s*[/.\-]\s*([0-3]?\d)\s+([0-2]?\d)\s*[:.;]\s*([0-5]\d)(?:\s*[:.;]\s*([0-5]\d))?"""
    )

    // GPS decimal degree overlays: "N24.16234 E120.64012", "24.16234N 120.64012E", "E120.6401 N24.1623"
    private val GPS_PREFIX_NE_REGEX = Regex(
        """([NS])\s*(\d{1,2}\.\d{3,7})[\s,;/]+([EW])\s*(\d{2,3}\.\d{3,7})""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_PREFIX_EN_REGEX = Regex(
        """([EW])\s*(\d{2,3}\.\d{3,7})[\s,;/]+([NS])\s*(\d{1,2}\.\d{3,7})""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_SUFFIX_NE_REGEX = Regex(
        """(\d{1,2}\.\d{3,7})\s*°?\s*([NS])[\s,;/]+(\d{2,3}\.\d{3,7})\s*°?\s*([EW])""",
        RegexOption.IGNORE_CASE
    )
    private val GPS_DMS_REGEX = Regex(
        """(\d{1,2})°\s*(\d{1,2})['′]\s*(\d{1,2}(?:\.\d+)?)["″]?\s*([NS])[\s,;/]+(\d{2,3})°\s*(\d{1,2})['′]\s*(\d{1,2}(?:\.\d+)?)["″]?\s*([EW])""",
        RegexOption.IGNORE_CASE
    )
    // Plain decimal pair in Taiwan bounding box: "24.16234, 120.64012" or "lat: 24.1623 lon: 120.6401"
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

        DMY_TIME_REGEX.find(cleaned)?.let { m ->
            val d1 = m.groupValues[1].toInt()
            val d2 = m.groupValues[2].toInt()
            // Disambiguate DD/MM vs MM/DD: if d1 > 12 it is definitely DD/MM
            val (month, day) = if (d1 > 12) d2 to d1 else d2 to d1
            val dt = buildDateTime(
                m.groupValues[3].toInt(),
                month,
                day,
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                m.groupValues[6].toIntOrNull() ?: 0
            )
            if (dt != null) {
                return ExtractedTimestamp(dt, "影片時間浮水印 OCR (DMY)", 0.90f)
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

    /**
     * Extracts (latitude, longitude) from OCR watermark text or SRT text.
     */
    fun parseCoordinateFromText(rawText: String): Pair<Double, Double>? {
        if (rawText.isBlank()) return null
        val text = rawText.replace('，', ',').replace('：', ':')

        GPS_DMS_REGEX.find(text)?.let { m ->
            val lat = dmsToDecimal(
                m.groupValues[1].toDouble(),
                m.groupValues[2].toDouble(),
                m.groupValues[3].toDouble(),
                m.groupValues[4].uppercase()
            )
            val lon = dmsToDecimal(
                m.groupValues[5].toDouble(),
                m.groupValues[6].toDouble(),
                m.groupValues[7].toDouble(),
                m.groupValues[8].uppercase()
            )
            if (isPlausibleTaiwanOrGlobalCoord(lat, lon)) return lat to lon
        }

        GPS_PREFIX_NE_REGEX.find(text)?.let { m ->
            val lat = applySign(m.groupValues[2].toDoubleOrNull() ?: return@let, m.groupValues[1])
            val lon = applySign(m.groupValues[4].toDoubleOrNull() ?: return@let, m.groupValues[3])
            if (isPlausibleTaiwanOrGlobalCoord(lat, lon)) return lat to lon
        }

        GPS_PREFIX_EN_REGEX.find(text)?.let { m ->
            val lon = applySign(m.groupValues[2].toDoubleOrNull() ?: return@let, m.groupValues[1])
            val lat = applySign(m.groupValues[4].toDoubleOrNull() ?: return@let, m.groupValues[3])
            if (isPlausibleTaiwanOrGlobalCoord(lat, lon)) return lat to lon
        }

        GPS_SUFFIX_NE_REGEX.find(text)?.let { m ->
            val lat = applySign(m.groupValues[1].toDoubleOrNull() ?: return@let, m.groupValues[2])
            val lon = applySign(m.groupValues[3].toDoubleOrNull() ?: return@let, m.groupValues[4])
            if (isPlausibleTaiwanOrGlobalCoord(lat, lon)) return lat to lon
        }

        GPS_TAIWAN_PAIR_REGEX.find(text)?.let { m ->
            val lat = m.groupValues[1].toDoubleOrNull() ?: return@let
            val lon = m.groupValues[2].toDoubleOrNull() ?: return@let
            if (isPlausibleTaiwanOrGlobalCoord(lat, lon)) return lat to lon
        }

        return null
    }

    private fun normalizeNumericOcrNoise(raw: String): String {
        // Fix common OCR confusions inside date/time patterns without wrecking letters like N/E
        return raw
            .replace('：', ':')
            .replace('／', '/')
            .replace('—', '-')
            .replace('–', '-')
            .replace(Regex("""(?<=\d)[Oo](?=\d|[:/\-])|(?<=[:/\-])[Oo](?=\d)"""), "0")
            .replace(Regex("""(?<=\d)[Il|](?=\d|[:/\-])|(?<=[:/\-])[Il|](?=\d)"""), "1")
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

    private fun dmsToDecimal(d: Double, m: Double, s: Double, hemi: String): Double {
        val v = d + (m / 60.0) + (s / 3600.0)
        return applySign(v, hemi)
    }

    private fun applySign(v: Double, hemi: String): Double {
        return if (hemi.equals("S", true) || hemi.equals("W", true)) -v else v
    }

    private fun isPlausibleTaiwanOrGlobalCoord(lat: Double, lon: Double): Boolean {
        return NmeaParser.isValidCoordinate(lat, lon)
    }
}
