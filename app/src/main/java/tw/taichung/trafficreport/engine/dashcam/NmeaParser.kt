package tw.taichung.trafficreport.engine.dashcam

import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.data.model.ReportCase
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Parses NMEA 0183 sentences ($GPRMC, $GNRMC, $GPGGA, $GNGGA),
 * GPX tracks (including <time>), and SRT/VTT dashcam subtitle tracks into a time-ordered GPS track.
 */
object NmeaParser {

    private val NMEA_LINE_REGEX = Regex("""\$(?:GP|GN|GL|GA)(?:RMC|GGA),[^\r\n$*]{10,120}(?:\*[0-9A-Fa-f]{2})?""")
    private val GPX_TRKPT_BLOCK_REGEX = Regex(
        """<trkpt\b([^>]*)>(.*?)</trkpt>|<trkpt\b([^>]*)/?>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val ATTR_LAT_REGEX = Regex("""lat\s*=\s*["'](-?\d+\.\d+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_LON_REGEX = Regex("""lon\s*=\s*["'](-?\d+\.\d+)["']""", RegexOption.IGNORE_CASE)
    private val GPX_TIME_REGEX = Regex("""<time>\s*([^<]+?)\s*</time>""", RegexOption.IGNORE_CASE)

    fun extractAllNmeaPoints(text: String, sourceLabel: String = "NMEA GPS 軌跡"): List<GpsTrackPoint> {
        val rawPoints = mutableListOf<GpsTrackPoint>()
        var index = 0
        for (match in NMEA_LINE_REGEX.findAll(text)) {
            val pt = parseNmeaSentence(match.value, index * 1000L, sourceLabel) ?: continue
            rawPoints += pt
            index++
        }
        return normalizeTrackTimestamps(rawPoints)
    }

    fun parseNmeaSentence(
        sentence: String,
        fallbackOffsetMs: Long = 0L,
        sourceLabel: String = "NMEA GPS"
    ): GpsTrackPoint? {
        val trimmed = sentence.trim()
        if (!trimmed.startsWith("$")) return null

        val starIdx = trimmed.indexOf('*')
        val body = if (starIdx > 1) {
            val expectedHex = trimmed.substring(starIdx + 1).take(2)
            val payload = trimmed.substring(1, starIdx)
            if (expectedHex.length == 2 && !verifyChecksum(payload, expectedHex)) {
                return null
            }
            payload
        } else {
            trimmed.substring(1)
        }

        val fields = body.split(',')
        if (fields.size < 7) return null
        val type = fields[0].uppercase()

        return when {
            type.endsWith("RMC") -> parseRmc(fields, fallbackOffsetMs, sourceLabel)
            type.endsWith("GGA") -> parseGga(fields, fallbackOffsetMs, sourceLabel)
            else -> null
        }
    }

    private fun parseRmc(
        fields: List<String>,
        fallbackOffsetMs: Long,
        sourceLabel: String
    ): GpsTrackPoint? {
        if (fields.size < 10) return null
        val status = fields[2].trim().uppercase()
        if (status != "A") return null

        val lat = parseNmeaDegrees(fields[3], fields[4]) ?: return null
        val lon = parseNmeaDegrees(fields[5], fields[6]) ?: return null
        if (!isValidCoordinate(lat, lon)) return null

        val speedKmh = fields.getOrNull(7)?.toDoubleOrNull()
            ?.takeIf { it in 0.0..200.0 }
            ?.times(1.852)
        val utcDateTime = parseNmeaDateTime(fields[1], fields[9])

        return GpsTrackPoint(
            timestampOffsetMs = fallbackOffsetMs,
            latitude = lat,
            longitude = lon,
            speedKmh = speedKmh,
            utcTime = utcDateTime,
            source = sourceLabel
        )
    }

    private fun parseGga(
        fields: List<String>,
        fallbackOffsetMs: Long,
        sourceLabel: String
    ): GpsTrackPoint? {
        if (fields.size < 7) return null
        val fixQuality = fields[6].trim().toIntOrNull() ?: 0
        if (fixQuality <= 0) return null

        val lat = parseNmeaDegrees(fields[2], fields[3]) ?: return null
        val lon = parseNmeaDegrees(fields[4], fields[5]) ?: return null
        if (!isValidCoordinate(lat, lon)) return null

        return GpsTrackPoint(
            timestampOffsetMs = fallbackOffsetMs,
            latitude = lat,
            longitude = lon,
            speedKmh = null,
            utcTime = null,
            source = sourceLabel
        )
    }

    fun parseGpx(gpxContent: String): List<GpsTrackPoint> {
        val points = mutableListOf<GpsTrackPoint>()
        var idx = 0
        for (m in GPX_TRKPT_BLOCK_REGEX.findAll(gpxContent)) {
            val attrs = m.groupValues[1].ifBlank { m.groupValues[3] }
            val inner = m.groupValues[2]
            val lat = ATTR_LAT_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: continue
            val lon = ATTR_LON_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: continue
            if (!isValidCoordinate(lat, lon)) continue

            val parsedTime = GPX_TIME_REGEX.find(inner)?.groupValues?.getOrNull(1)?.let { raw ->
                parseIsoToTaipei(raw)
            }
            points += GpsTrackPoint(
                timestampOffsetMs = idx * 1000L,
                latitude = lat,
                longitude = lon,
                utcTime = parsedTime,
                source = "GPX 軌跡檔"
            )
            idx++
        }
        return normalizeTrackTimestamps(points)
    }

    fun parseSidecarText(content: String, extension: String): List<GpsTrackPoint> {
        return when (extension.lowercase()) {
            "gpx" -> parseGpx(content)
            else -> {
                val nmea = extractAllNmeaPoints(content, "外掛 GPS 軌跡檔")
                if (nmea.isNotEmpty()) nmea else parseSrtCoordinates(content)
            }
        }
    }

    fun parseSrtCoordinates(content: String): List<GpsTrackPoint> {
        val points = mutableListOf<GpsTrackPoint>()
        val blocks = content.split(Regex("""\r?\n\r?\n"""))
        val srtTimeRegex = Regex("""(\d{2}):(\d{2}):(\d{2})[,.](\d{3})\s*-->""")
        for ((idx, block) in blocks.withIndex()) {
            val coord = TimestampOcrParser.parseCoordinateFromText(block) ?: continue
            val offsetMs = srtTimeRegex.find(block)?.let { m ->
                val h = m.groupValues[1].toLong()
                val min = m.groupValues[2].toLong()
                val s = m.groupValues[3].toLong()
                val ms = m.groupValues[4].toLong()
                ((h * 3600 + min * 60 + s) * 1000) + ms
            } ?: (idx * 1000L)
            points += GpsTrackPoint(
                timestampOffsetMs = offsetMs,
                latitude = coord.first,
                longitude = coord.second,
                source = "SRT 字幕 GPS 軌跡"
            )
        }
        return points
    }

    fun parseNmeaDegrees(rawValue: String, hemisphere: String): Double? {
        val cleaned = rawValue.trim()
        val hemi = hemisphere.trim().uppercase()
        if (cleaned.isEmpty() || cleaned.startsWith("-") || hemi !in setOf("N", "S", "E", "W")) return null
        val dotIdx = cleaned.indexOf('.')
        val intPartLen = if (dotIdx >= 0) dotIdx else cleaned.length
        if (intPartLen < 3) return null

        val degLen = intPartLen - 2
        val degrees = cleaned.substring(0, degLen).toDoubleOrNull() ?: return null
        val minutes = cleaned.substring(degLen).toDoubleOrNull() ?: return null
        if (degrees < 0.0 || minutes < 0.0 || minutes >= 60.0) return null

        var decimal = degrees + (minutes / 60.0)
        if (hemi == "S" || hemi == "W") decimal = -decimal
        return decimal
    }

    fun verifyChecksum(payload: String, hexChecksum: String): Boolean {
        var xor = 0
        for (ch in payload) {
            xor = xor xor ch.code
        }
        val expected = hexChecksum.toIntOrNull(16) ?: return false
        return xor == expected
    }

    fun isValidCoordinate(lat: Double, lon: Double): Boolean {
        if (lat == 0.0 && lon == 0.0) return false
        return lat in -90.0..90.0 && lon in -180.0..180.0
    }

    private fun parseIsoToTaipei(raw: String): LocalDateTime? {
        return runCatching {
            Instant.parse(raw).atZone(ReportCase.TAIPEI_ZONE).toLocalDateTime()
        }.getOrElse {
            runCatching {
                OffsetDateTime.parse(raw).atZoneSameInstant(ReportCase.TAIPEI_ZONE).toLocalDateTime()
            }.getOrNull()
        }
    }

    private fun parseNmeaDateTime(timeRaw: String, dateRaw: String): LocalDateTime? {
        val t = timeRaw.trim().substringBefore('.')
        val d = dateRaw.trim()
        if (t.length != 6 || d.length != 6) return null
        val hh = t.substring(0, 2).toIntOrNull() ?: return null
        val mm = t.substring(2, 4).toIntOrNull() ?: return null
        val ss = t.substring(4, 6).toIntOrNull() ?: return null
        val day = d.substring(0, 2).toIntOrNull() ?: return null
        val month = d.substring(2, 4).toIntOrNull() ?: return null
        val year = 2000 + (d.substring(4, 6).toIntOrNull() ?: return null)
        return runCatching {
            val utc = LocalDateTime.of(LocalDate.of(year, month, day), LocalTime.of(hh, mm, ss))
            utc.atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(ReportCase.TAIPEI_ZONE)
                .toLocalDateTime()
        }.getOrNull()
    }

    /**
     * Normalizes track offsets cleanly even when alternating RMC (timed) and GGA (untimed)
     * sentences appear together, preventing 2x timestamp drift.
     */
    internal fun normalizeTrackTimestamps(points: List<GpsTrackPoint>): List<GpsTrackPoint> {
        if (points.size <= 1) return points
        val firstTimed = points.firstOrNull { it.utcTime != null }?.utcTime ?: return points

        // First compute exact offsets for timed points
        val computed = LongArray(points.size) { -1L }
        for (i in points.indices) {
            val t = points[i].utcTime
            if (t != null) {
                computed[i] = java.time.Duration.between(firstTimed, t).toMillis().coerceAtLeast(0L)
            }
        }

        // Inherit/interpolate offsets for untimed (e.g. GGA) points from nearest timed neighbors
        var lastKnown = 0L
        for (i in points.indices) {
            if (computed[i] >= 0L) {
                lastKnown = computed[i]
            } else {
                var nextKnown = -1L
                for (j in (i + 1) until points.size) {
                    if (computed[j] >= 0L) {
                        nextKnown = computed[j]
                        break
                    }
                }
                computed[i] = if (nextKnown >= 0L && lastKnown > 0L) {
                    (lastKnown + nextKnown) / 2L
                } else if (lastKnown >= 0L) {
                    lastKnown
                } else {
                    nextKnown.coerceAtLeast(0L)
                }
            }
        }

        return points.mapIndexed { i, pt -> pt.copy(timestampOffsetMs = computed[i]) }
    }
}
