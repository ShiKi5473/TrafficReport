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
    private const val MAX_SCAN_BYTES = 320L * 1024L * 1024L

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
     * and extracts embedded NMEA sentences and Novatek `freeGPS ` records without overlap duplicates.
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

            val prevTailLen = tail.size
            val combined = ByteArray(prevTailLen + read)
            if (prevTailLen > 0) {
                System.arraycopy(tail, 0, combined, 0, prevTailLen)
            }
            System.arraycopy(readBuf, 0, combined, prevTailLen, read)

            // Only emit records that end in the newly read region (>= prevTailLen) to avoid overlap duplicates
            points += scanNovatekBinaryChunks(combined, points.size, minEndExclusive = prevTailLen)

            val ascii = extractPrintableNmeaSlices(combined, minEndExclusive = prevTailLen)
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

            val nextTailSize = minOf(OVERLAP_SIZE, combined.size)
            tail = combined.copyOfRange(combined.size - nextTailSize, combined.size)
        }

        val deduplicated = deduplicateRecentWindow(points)
        return distributeTimestamps(deduplicated, videoDurationMs)
    }

    internal fun scanNovatekBinaryChunks(
        data: ByteArray,
        startIndex: Int,
        minEndExclusive: Int = 0
    ): List<GpsTrackPoint> {
        val found = mutableListOf<GpsTrackPoint>()
        val marker = byteArrayOf(
            'f'.code.toByte(), 'r'.code.toByte(), 'e'.code.toByte(), 'e'.code.toByte(),
            'G'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte(), ' '.code.toByte()
        )
        var i = 0
        var idx = startIndex
        while (i <= data.size - 80) {
            if (matchesAt(data, i, marker)) {
                val parsedWithEnd = parseNovatekAtOffset(data, i + 48, idx)?.let { it to (i + 88) }
                    ?: parseNovatekAtOffset(data, i + 16, idx)?.let { it to (i + 56) }
                    ?: parseNovatekAtOffset(data, i + 8, idx)?.let { it to (i + 48) }
                if (parsedWithEnd != null) {
                    val (pt, endPos) = parsedWithEnd
                    if (endPos > minEndExclusive) {
                        found += pt
                        idx++
                    }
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
        buf.get()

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
     * Byte-level scanner for `$GP`/`$GN` NMEA sentences.
     * Stops cleanly at any subsequent `$` byte so packed sentences (`$GPGGA...$GPRMC...`) never merge.
     */
    private fun extractPrintableNmeaSlices(data: ByteArray, minEndExclusive: Int = 0): List<String> {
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
                    if (j > i && b == dollar.toInt()) break
                    if (b == '\r'.code || b == '\n'.code || b == 0) break
                    if (b < 0x20 || b > 0x7E) break
                    sb.append(b.toChar())
                    j++
                }
                val candidate = sb.toString()
                if (candidate.length >= 25 && (candidate.contains("RMC,") || candidate.contains("GGA,"))) {
                    if (j > minEndExclusive) {
                        result += candidate
                    }
                    i = j
                    continue
                }
            }
            i++
        }
        return result
    }

    private fun deduplicateRecentWindow(points: List<GpsTrackPoint>): List<GpsTrackPoint> {
        if (points.size <= 1) return points
        val out = ArrayList<GpsTrackPoint>(points.size)
        for (pt in points) {
            val recentStart = (out.size - 4).coerceAtLeast(0)
            var isDup = false
            for (k in recentStart until out.size) {
                val prev = out[k]
                if (kotlin.math.abs(prev.latitude - pt.latitude) < 1e-7 &&
                    kotlin.math.abs(prev.longitude - pt.longitude) < 1e-7 &&
                    prev.utcTime == pt.utcTime
                ) {
                    isDup = true
                    break
                }
            }
            if (!isDup) out += pt
        }
        return out
    }

    private fun distributeTimestamps(
        points: List<GpsTrackPoint>,
        videoDurationMs: Long
    ): List<GpsTrackPoint> {
        if (points.isEmpty()) return emptyList()
        val timedNormalized = NmeaParser.normalizeTrackTimestamps(points)
        if (timedNormalized.any { it.utcTime != null } && timedNormalized.last().timestampOffsetMs > 0L) {
            return timedNormalized
        }
        if (videoDurationMs > 0L && points.size > 1) {
            val step = videoDurationMs.toDouble() / (points.size - 1)
            return points.mapIndexed { idx, pt ->
                pt.copy(timestampOffsetMs = (idx * step).toLong())
            }
        }
        return timedNormalized
    }

    fun findClosestPoint(track: List<GpsTrackPoint>, targetMs: Long): GpsTrackPoint? {
        if (track.isEmpty()) return null
        return track.minByOrNull { kotlin.math.abs(it.timestampOffsetMs - targetMs) }
    }
}
