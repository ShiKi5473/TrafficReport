package tw.taichung.trafficreport.engine.dashcam

import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.data.model.ReportCase
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * Parses NMEA 0183 sentences ($GPRMC, $GNRMC, $GPGGA, $GNGGA),
 * GPX tracks, and SRT dashcam subtitle tracks into a time-ordered GPS track.
 */
object NmeaParser {

    private val NMEA_LINE_REGEX = Regex("""\$(?:GP|GN|GL|GA)(?:RMC|GGA),[^\r\n$*]{10,120}(?:\*[0-9A-Fa-f]{2})?""")
    private val GPX_TRKPT_REGEX = Regex(
        """<trkpt[^>]*lat\s*=\s*["'](-?\d+\.\d+)["'][^>]*lon\s*=\s*["'](-?\d+\.\d+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val GPX_TRKPT_LON_FIRST_REGEX = Regex(
        """<trkpt[^>]*lon\s*=\s*["'](-?\d+\.\d+)["'][^>]*lat\s*=\s*["'](-?\d+\.\d+)["']""",
        RegexOption.IGNORE_CASE
    )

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

        // Verify optional XOR checksum if present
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
        // $GPRMC,hhmmss.sss,A,llll.ll,a,yyyyy.yy,a,x.x,x.x,ddmmyy,...
        if (fields.size < 10) return null
        val status = fields[2].trim().uppercase()
        if (status != "A") return null // 'V' = void / no fix

        val lat = parseNmeaDegrees(fields[3], fields[4]) ?: return null
        val lon = parseNmeaDegrees(fields[5], fields[6]) ?: return null
        if (!isValidCoordinate(lat, lon)) return null

        val speedKmh = fields.getOrNull(7)?.toDoubleOrNull()?.times(1.852)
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
        // $GPGGA,hhmmss.sss,llll.ll,a,yyyyy.yy,a,quality,...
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
        for (m in GPX_TRKPT_REGEX.findAll(gpxContent)) {
            val lat = m.groupValues[1].toDoubleOrNull() ?: continue
            val lon = m.groupValues[2].toDoubleOrNull() ?: continue
            if (isValidCoordinate(lat, lon)) {
                points += GpsTrackPoint(idx * 1000L, lat, lon, source = "GPX 軌跡檔")
                idx++
            }
        }
        if (points.isEmpty()) {
            for (m in GPX_TRKPT_LON_FIRST_REGEX.findAll(gpxContent)) {
                val lon = m.groupValues[1].toDoubleOrNull() ?: continue
                val lat = m.groupValues[2].toDoubleOrNull() ?: continue
                if (isValidCoordinate(lat, lon)) {
                    points += GpsTrackPoint(idx * 1000L, lat, lon, source = "GPX 軌跡檔")
                    idx++
                }
            }
        }
        return points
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
        val srtTimeRegex = Regex("""(\d{2}):(\d{2}):(\d{2}),(\d{3})\s*-->""")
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
        if (cleaned.isEmpty() || hemi !in setOf("N", "S", "E", "W")) return null
        val dotIdx = cleaned.indexOf('.')
        val intPartLen = if (dotIdx >= 0) dotIdx else cleaned.length
        if (intPartLen < 3) return null

        val degLen = intPartLen - 2
        val degrees = cleaned.substring(0, degLen).toDoubleOrNull() ?: return null
        val minutes = cleaned.substring(degLen).toDoubleOrNull() ?: return null
        if (minutes < 0.0 || minutes >= 60.0) return null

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

    private fun normalizeTrackTimestamps(points: List<GpsTrackPoint>): List<GpsTrackPoint> {
        if (points.size <= 1) return points
        val firstTimed = points.firstOrNull { it.utcTime != null }?.utcTime ?: return points
        return points.mapIndexed { idx, pt ->
            val offsetMs = if (pt.utcTime != null) {
                java.time.Duration.between(firstTimed, pt.utcTime).toMillis().coerceAtLeast(0L)
            } else {
                idx * 1000L
            }
            pt.copy(timestampOffsetMs = offsetMs)
        }
    }
}
