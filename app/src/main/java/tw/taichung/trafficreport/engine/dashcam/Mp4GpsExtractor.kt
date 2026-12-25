package tw.taichung.trafficreport.engine.dashcam

import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.data.model.ReportCase
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Memory-safe streaming MP4 GPS telemetry extractor.
 * Supports:
 * 1. Standard ISO 6709 location metadata (e.g. "+24.1623+120.6401/")
 * 2. Embedded NMEA 0183 streams ($GPRMC/$GNRMC/$GPGGA) in Mio/Garmin/DOD/Polaroid/70mai MP4s
 * 3. Novatek binary `freeGPS ` chunks (Viofo, Masigo, DOD, NT96660/NT96670/NT98529 dashcams)
 */
object Mp4GpsExtractor {

    private val ISO6709_REGEX = Regex("""([+-]\d{1,2}\.\d+)([+-]\d{1,3}\.\d+)""")
    private const val CHUNK_SIZE = 256 * 1024 // 256 KB streaming chunks
    private const val OVERLAP_SIZE = 512
    private const val MAX_SCAN_BYTES = 180L * 1024L * 1024L // cap raw scan safely for huge files

    /**
     * Parses Android MediaMetadataRetriever.METADATA_KEY_LOCATION string (ISO 6709).
     */
    fun parseIso6709Location(locationMeta: String?): GpsTrackPoint? {
        if (locationMeta.isNullOrBlank()) return null
        val match = ISO6709_REGEX.find(locationMeta.trim()) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        if (!NmeaParser.isValidCoordinate(lat, lon)) return null
        return GpsTrackPoint(
            timestampOffsetMs = 0L,
            latitude = lat,
            longitude = lon,
            source = "MP4 ISO-6709 GPS 座標"
        )
    }

    /**
     * Streams through an MP4 InputStream in bounded 256KB chunks (zero OOM risk on 4K dashcam files)
     * and extracts embedded NMEA sentences and Novatek `freeGPS ` records.
     */
    fun extractFromStream(
        inputStream: InputStream,
        videoDurationMs: Long = 0L
    ): List<GpsTrackPoint> {
        val points = mutableListOf<GpsTrackPoint>()
        val readBuf = ByteArray(CHUNK_SIZE)
        var tail = ByteArray(0)
        var totalScanned = 0L
        var nmeaIndex = 0

        while (totalScanned < MAX_SCAN_BYTES) {
            val read = inputStream.read(readBuf)
            if (read <= 0) break
            totalScanned += read

            val combined = ByteArray(tail.size + read)
            if (tail.isNotEmpty()) {
                System.arraycopy(tail, 0, combined, 0, tail.size)
            }
            System.arraycopy(readBuf, 0, combined, tail.size, read)

            // 1. Scan for Novatek "freeGPS " binary records
            points += scanNovatekBinaryChunks(combined, points.size)

            // 2. Scan for ASCII NMEA sentences ($GPRMC / $GNRMC / $GPGGA / $GNGGA)
            val ascii = extractPrintableNmeaSlices(combined)
            if (ascii.isNotEmpty()) {
                for (line in ascii) {
                    val pt = NmeaParser.parseNmeaSentence(
                        sentence = line,
                        fallbackOffsetMs = nmeaIndex * 1000L,
                        sourceLabel = "MP4 內嵌 NMEA GPS"
                    )
                    if (pt != null) {
                        points += pt
                        nmeaIndex++
                    }
                }
            }

            // Keep overlap tail so boundary-spanning records are never split and missed
            val nextTailSize = minOf(OVERLAP_SIZE, combined.size)
            tail = combined.copyOfRange(combined.size - nextTailSize, combined.size)
        }

        val deduplicated = deduplicateConsecutive(points)
        return distributeTimestamps(deduplicated, videoDurationMs)
    }

    /**
     * Scans a byte slice for Novatek `freeGPS ` binary telemetry blocks.
     * Standard Novatek NT96660/NT96670/NT98529 GPS struct layout after "freeGPS ":
     * Offset +0..3:  "free" (or box header)
     * Offset +4..7:  "GPS "
     * Depending on firmware revision, the payload either starts with 40-byte header + RMC binary struct:
     *   int32 hour, minute, second, year, month, day (little endian)
     *   byte active ('A'), byte ns ('N'/'S'), byte ew ('E'/'W'), byte reserved
     *   float32 lat (DDMM.MMMM), float32 lon (DDDMM.MMMM), float32 speed (knots)
     */
    internal fun scanNovatekBinaryChunks(data: ByteArray, startIndex: Int): List<GpsTrackPoint> {
        val found = mutableListOf<GpsTrackPoint>()
        val marker = byteArrayOf(
            'f'.code.toByte(), 'r'.code.toByte(), 'e'.code.toByte(), 'e'.code.toByte(),
            'G'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte(), ' '.code.toByte()
        )
        var i = 0
        var idx = startIndex
        while (i <= data.size - 80) {
            if (matchesAt(data, i, marker)) {
                // Try known Novatek payload offsets (some firmwares use +48, some +16, some +8)
                val parsed = parseNovatekAtOffset(data, i + 48, idx)
                    ?: parseNovatekAtOffset(data, i + 16, idx)
                    ?: parseNovatekAtOffset(data, i + 8, idx)
                if (parsed != null) {
                    found += parsed
                    idx++
                    i += 64
                    continue
                }
            }
            i++
        }
        return found
    }

    private fun parseNovatekAtOffset(data: ByteArray, offset: Int, idx: Int): GpsTrackPoint? {
        if (offset + 40 > data.size) return null
        val buf = ByteBuffer.wrap(data, offset, 40).order(ByteOrder.LITTLE_ENDIAN)
        val hour = buf.int
        val minute = buf.int
        val second = buf.int
        val rawYear = buf.int
        val month = buf.int
        val day = buf.int

        val active = buf.get().toInt().toChar()
        val ns = buf.get().toInt().toChar()
        val ew = buf.get().toInt().toChar()
        buf.get() // reserved

        val latRaw = buf.float.toDouble()
        val lonRaw = buf.float.toDouble()
        val speedKnots = buf.float.toDouble()

        if (active != 'A') return null
        if (ns != 'N' && ns != 'S') return null
        if (ew != 'E' && ew != 'W') return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        if (month !in 1..12 || day !in 1..31) return null

        val year = if (rawYear in 15..40) 2000 + rawYear else rawYear
        if (year !in 2015..2035) return null

        val lat = convertDdmmFloatToDecimal(latRaw, ns) ?: return null
        val lon = convertDdmmFloatToDecimal(lonRaw, ew) ?: return null
        if (!NmeaParser.isValidCoordinate(lat, lon)) return null

        val taipeiTime = runCatching {
            LocalDateTime.of(year, month, day, hour, minute, second)
                .atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(ReportCase.TAIPEI_ZONE)
                .toLocalDateTime()
        }.getOrNull()

        return GpsTrackPoint(
            timestampOffsetMs = idx * 1000L,
            latitude = lat,
            longitude = lon,
            speedKmh = if (speedKnots in 0.0..200.0) speedKnots * 1.852 else null,
            utcTime = taipeiTime,
            source = "MP4 Novatek GPS 軌跡"
        )
    }

    private fun convertDdmmFloatToDecimal(ddmm: Double, hemisphere: Char): Double? {
        if (!ddmm.isFinite() || ddmm <= 0.0) return null
        // Some Novatek firmwares already store decimal degrees (< 180), most store DDMM.MMMM (>= 100)
        val decimal = if (ddmm > 180.0) {
            val degrees = (ddmm / 100.0).toInt()
            val minutes = ddmm - (degrees * 100.0)
            if (minutes < 0.0 || minutes >= 60.0) return null
            degrees + (minutes / 60.0)
        } else {
            ddmm
        }
        return if (hemisphere == 'S' || hemisphere == 'W') -decimal else decimal
    }

    private fun matchesAt(data: ByteArray, offset: Int, pattern: ByteArray): Boolean {
        for (j in pattern.indices) {
            if (data[offset + j] != pattern[j]) return false
        }
        return true
    }

    /**
     * Fast byte-level scan for `$GP` or `$GN` sentences without decoding the whole binary chunk as UTF-8.
     */
    private fun extractPrintableNmeaSlices(data: ByteArray): List<String> {
        val result = mutableListOf<String>()
        var i = 0
        val dollar = '$'.code.toByte()
        val gByte = 'G'.code.toByte()
        while (i < data.size - 16) {
            if (data[i] == dollar && data[i + 1] == gByte) {
                val sb = StringBuilder(96)
                var j = i
                while (j < data.size && sb.length < 120) {
                    val b = data[j].toInt() and 0xFF
                    if (b == '\r'.code || b == '\n'.code || b == 0) break
                    if (b < 0x20 || b > 0x7E) break
                    sb.append(b.toChar())
                    j++
                }
                val candidate = sb.toString()
                if (candidate.length >= 25 && (candidate.contains("RMC,") || candidate.contains("GGA,"))) {
                    result += candidate
                    i = j
                    continue
                }
            }
            i++
        }
        return result
    }

    private fun deduplicateConsecutive(points: List<GpsTrackPoint>): List<GpsTrackPoint> {
        if (points.size <= 1) return points
        val out = ArrayList<GpsTrackPoint>(points.size)
        for (pt in points) {
            val prev = out.lastOrNull()
            val sameCoordAndTime = prev != null &&
                kotlin.math.abs(prev.latitude - pt.latitude) < 1e-7 &&
                kotlin.math.abs(prev.longitude - pt.longitude) < 1e-7 &&
                prev.utcTime == pt.utcTime
            if (!sameCoordAndTime) out += pt
        }
        return out
    }

    private fun distributeTimestamps(
        points: List<GpsTrackPoint>,
        videoDurationMs: Long
    ): List<GpsTrackPoint> {
        if (points.isEmpty()) return emptyList()
        val firstTime = points.firstOrNull { it.utcTime != null }?.utcTime
        if (firstTime != null) {
            val timed = points.mapIndexed { idx, pt ->
                val offset = if (pt.utcTime != null) {
                    java.time.Duration.between(firstTime, pt.utcTime).toMillis().coerceAtLeast(0L)
                } else {
                    idx * 1000L
                }
                pt.copy(timestampOffsetMs = offset)
            }
            if (timed.last().timestampOffsetMs > 0L) return timed
        }
        if (videoDurationMs > 0L && points.size > 1) {
            val step = videoDurationMs.toDouble() / (points.size - 1)
            return points.mapIndexed { idx, pt ->
                pt.copy(timestampOffsetMs = (idx * step).toLong())
            }
        }
        return points
    }

    /**
     * Picks the GPS point closest to the user's selected video timestamp.
     */
    fun findClosestPoint(track: List<GpsTrackPoint>, targetMs: Long): GpsTrackPoint? {
        if (track.isEmpty()) return null
        return track.minByOrNull { kotlin.math.abs(it.timestampOffsetMs - targetMs) }
    }
}
