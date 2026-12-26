package tw.taichung.trafficreport.engine.dashcam

import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.data.model.ReportCase
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Memory-safe MP4 GPS telemetry extractor.
 * Supports:
 * 1. Standard ISO 6709 location metadata (e.g. "+24.1623+120.6401/")
 * 2. Embedded NMEA 0183 streams ($GPRMC/$GNRMC/$GPGGA) in Mio/Garmin/DOD/Polaroid/70mai MP4s
 * 3. Novatek binary `freeGPS ` chunks (including Astro LEO3 `moov/gps ` index + `0x10` / marker+12 layout)
 * 4. Recora clipped/exported MP4 tail `RECGPS01` `free` box
 */
object Mp4GpsExtractor {

    private val ISO6709_REGEX = Regex("""([+-]\d{1,2}\.\d+)([+-]\d{1,3}\.\d+)""")
    private const val CHUNK_SIZE = 256 * 1024 // 256 KB streaming chunks
    private const val OVERLAP_SIZE = 512
    private const val MAX_SCAN_BYTES = 320L * 1024L * 1024L

    private const val MAX_TOP_BOXES = 64
    private const val MAX_MOOV_BYTES = 2 shl 20
    private const val MAX_NOVATEK_RECORDS = 3600
    private const val NOVATEK_RECORD_BYTES = 0x3C

    private const val MAX_RECGPS_RECORDS = 14_400
    private const val RECGPS_HEADER_BYTES = 12
    private const val RECGPS_RECORD_BYTES = 33
    private const val MAX_RECGPS_BYTES = RECGPS_HEADER_BYTES + MAX_RECGPS_RECORDS * RECGPS_RECORD_BYTES
    private const val RECGPS_FLAG_PRESENT = 0x01
    private const val RECGPS_FLAG_FIX = 0x02
    private const val RECGPS_FLAG_HAS_UTC = 0x04

    private val FREE_GPS_MARKER = "freeGPS ".toByteArray(Charsets.US_ASCII)
    private val RECGPS_MAGIC = "RECGPS01".toByteArray(Charsets.US_ASCII)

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
     * Fast seekable MP4 reader for Astro LEO3 (`moov/gps ` index pointing to `freeGPS ` boxes)
     * and Recora exported MP4s (top-level `free` box starting with `RECGPS01`).
     */
    fun extractFromChannel(channel: FileChannel): List<GpsTrackPoint> =
        extractFromSource { offset, length -> readChannelAt(channel, offset, length) }

    /** Pure-Kotlin seekable MP4 reader (easy to unit test without Android APIs). */
    fun extractFromSource(readAt: (offset: Long, length: Int) -> ByteArray): List<GpsTrackPoint> {
        var pos = 0L
        repeat(MAX_TOP_BOXES) {
            val header = readAt(pos, 16)
            if (header.size < 8) return emptyList()
            if (!(4..7).all { header[it] in 0x20..0x7E }) return emptyList()
            var size = u32be(header, 0)
            var headerLen = 8
            if (size == 1L) {
                if (header.size < 16) return emptyList()
                size = ByteBuffer.wrap(header, 8, 8).long
                headerLen = 16
            }
            val boxType = String(header, 4, 4, Charsets.US_ASCII)
            if (size == 0L) {
                return when (boxType) {
                    "moov" -> readNovatekFromIndex(readAt, parseMoovGpsIndex(readAt(pos + headerLen, MAX_MOOV_BYTES)))
                    "free" -> readRecoraFreeBox(readAt, pos + headerLen, MAX_RECGPS_BYTES.toLong(), header, headerLen)
                    else -> emptyList()
                }
            }
            if (size < headerLen) return emptyList()
            val bodyLen = size - headerLen
            when (boxType) {
                "moov" -> if (bodyLen <= MAX_MOOV_BYTES) {
                    val index = parseMoovGpsIndex(readAt(pos + headerLen, bodyLen.toInt()))
                    if (index != null) {
                        val pts = readNovatekFromIndex(readAt, index)
                        if (pts.isNotEmpty()) return pts
                    }
                }
                "free" -> {
                    val pts = readRecoraFreeBox(readAt, pos + headerLen, bodyLen, header, headerLen)
                    if (pts.isNotEmpty()) return pts
                }
            }
            if (size > Long.MAX_VALUE - pos - 16) return emptyList()
            pos += size
        }
        return emptyList()
    }

    private fun readChannelAt(channel: FileChannel, offset: Long, length: Int): ByteArray {
        if (offset < 0 || length <= 0) return ByteArray(0)
        val buf = ByteBuffer.allocate(length)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        return buf.array().copyOf(buf.position())
    }

    private fun parseMoovGpsIndex(moov: ByteArray): List<Pair<Long, Int>>? {
        var pos = 0
        while (pos + 8 <= moov.size) {
            val size = u32be(moov, pos)
            if (size < 8 || pos + size > moov.size) return null
            if (String(moov, pos + 4, 4, Charsets.US_ASCII) == "gps ") {
                val start = pos + 8
                val end = pos + size.toInt()
                if (end - start < 8) return null
                val count = u32be(moov, start + 4)
                if (count > (end - start - 8) / 8 || count > MAX_NOVATEK_RECORDS) return null
                return (0 until count.toInt()).map { i ->
                    val p = start + 8 + i * 8
                    u32be(moov, p) to u32be(moov, p + 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            }
            pos += size.toInt()
        }
        return null
    }

    private fun readNovatekFromIndex(
        readAt: (offset: Long, length: Int) -> ByteArray,
        index: List<Pair<Long, Int>>?
    ): List<GpsTrackPoint> {
        if (index == null) return emptyList()
        val points = ArrayList<GpsTrackPoint>(index.size)
        index.forEachIndexed { secIndex, (offset, size) ->
            if (size < NOVATEK_RECORD_BYTES) return@forEachIndexed
            val rec = readAt(offset, NOVATEK_RECORD_BYTES)
            if (rec.size < NOVATEK_RECORD_BYTES || !matchesAt(rec, 4, FREE_GPS_MARKER)) return@forEachIndexed
            // Astro LEO3 layout: 0x04='freeGPS ', 0x10=LE time/date/coord/speed (km/h)
            parseNovatekAtOffset(rec, 0x10, secIndex, speedIsKmh = true)?.let { points += it }
        }
        return points
    }

    private fun readRecoraFreeBox(
        readAt: (offset: Long, length: Int) -> ByteArray,
        bodyPos: Long,
        bodyLen: Long,
        header: ByteArray,
        headerLen: Int
    ): List<GpsTrackPoint> {
        if (bodyLen < RECGPS_HEADER_BYTES) return emptyList()
        if (headerLen == 8 && (header.size < 16 || !matchesAt(header, 8, RECGPS_MAGIC))) {
            return emptyList()
        }
        val toRead = minOf(bodyLen, MAX_RECGPS_BYTES.toLong()).toInt()
        return parseRecoraGpsBody(readAt(bodyPos, toRead))
    }

    internal fun parseRecoraGpsBody(body: ByteArray, offset: Int = 0): List<GpsTrackPoint> {
        val avail = body.size - offset
        if (avail < RECGPS_HEADER_BYTES || !matchesAt(body, offset, RECGPS_MAGIC)) return emptyList()
        val buf = ByteBuffer.wrap(body, offset, avail)
        val countLong = buf.getInt(offset + 8).toLong() and 0xFFFF_FFFFL
        if (countLong == 0L || countLong > MAX_RECGPS_RECORDS) return emptyList()
        val count = countLong.toInt()
        val needed = RECGPS_HEADER_BYTES.toLong() + count.toLong() * RECGPS_RECORD_BYTES.toLong()
        if (avail.toLong() < needed) return emptyList()
        val points = ArrayList<GpsTrackPoint>(count)
        for (i in 0 until count) {
            val recOff = offset + RECGPS_HEADER_BYTES + i * RECGPS_RECORD_BYTES
            val flags = body[recOff].toInt() and 0xFF
            if ((flags and RECGPS_FLAG_PRESENT) == 0 || (flags and RECGPS_FLAG_FIX) == 0) continue
            val epochSec = buf.getLong(recOff + 1)
            val lat = buf.getDouble(recOff + 9)
            val lon = buf.getDouble(recOff + 17)
            val speedRaw = buf.getFloat(recOff + 25).toDouble()
            if (!NmeaParser.isValidCoordinate(lat, lon)) continue
            val taipeiTime = if ((flags and RECGPS_FLAG_HAS_UTC) != 0) {
                runCatching {
                    Instant.ofEpochSecond(epochSec).atZone(ReportCase.TAIPEI_ZONE).toLocalDateTime()
                }.getOrNull()?.takeIf { it.year in 2015..2035 }
            } else {
                null
            }
            points += GpsTrackPoint(
                timestampOffsetMs = i * 1000L,
                latitude = lat,
                longitude = lon,
                speedKmh = if (speedRaw.isFinite() && speedRaw in 0.0..300.0) speedRaw else null,
                utcTime = taipeiTime,
                source = "MP4 Recora GPS 軌跡"
            )
        }
        return points
    }

    private fun u32be(buf: ByteArray, at: Int): Long =
        ((buf[at].toLong() and 0xFF) shl 24) or ((buf[at + 1].toLong() and 0xFF) shl 16) or
            ((buf[at + 2].toLong() and 0xFF) shl 8) or (buf[at + 3].toLong() and 0xFF)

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
            val recoraPts = scanRecoraGpsChunks(combined, minEndExclusive = prevTailLen)
            if (recoraPts.isNotEmpty()) {
                points += recoraPts
            }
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

    private fun scanRecoraGpsChunks(data: ByteArray, minEndExclusive: Int = 0): List<GpsTrackPoint> {
        var i = 0
        while (i <= data.size - RECGPS_HEADER_BYTES) {
            if (matchesAt(data, i, RECGPS_MAGIC)) {
                val count = ByteBuffer.wrap(data, i + 8, 4).int.toLong() and 0xFFFF_FFFFL
                val needed = RECGPS_HEADER_BYTES.toLong() + count * RECGPS_RECORD_BYTES.toLong()
                if (count in 1..MAX_RECGPS_RECORDS && i + needed <= data.size && i + needed > minEndExclusive) {
                    val pts = parseRecoraGpsBody(data, i)
                    if (pts.isNotEmpty()) return pts
                }
            }
            i++
        }
        return emptyList()
    }

    internal fun scanNovatekBinaryChunks(
        data: ByteArray,
        startIndex: Int,
        minEndExclusive: Int = 0
    ): List<GpsTrackPoint> {
        val found = mutableListOf<GpsTrackPoint>()
        var i = 0
        var idx = startIndex
        while (i <= data.size - 52) {
            if (matchesAt(data, i, FREE_GPS_MARKER)) {
                val parsedWithEnd = parseNovatekAtOffset(data, i + 48, idx)?.let { it to (i + 88) }
                    ?: parseNovatekAtOffset(data, i + 16, idx)?.let { it to (i + 56) }
                    ?: parseNovatekAtOffset(data, i + 12, idx, speedIsKmh = true)?.let { it to (i + 52) }
                    ?: parseNovatekAtOffset(data, i + 8, idx)?.let { it to (i + 48) }
                if (parsedWithEnd != null) {
                    val (pt, endPos) = parsedWithEnd
                    if (endPos > minEndExclusive) {
                        found += pt
                        idx++
                    }
                    i += 52
                    continue
                }
            }
            i++
        }
        return found
    }

    private fun parseNovatekAtOffset(
        data: ByteArray,
        offset: Int,
        idx: Int,
        speedIsKmh: Boolean = false
    ): GpsTrackPoint? {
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
        val speedVal = buf.float.toDouble()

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

        val speedKmh = if (speedIsKmh) {
            if (speedVal.isFinite() && speedVal in 0.0..300.0) speedVal else null
        } else {
            if (speedVal.isFinite() && speedVal in 0.0..200.0) speedVal * 1.852 else null
        }

        return GpsTrackPoint(
            timestampOffsetMs = idx * 1000L,
            latitude = lat,
            longitude = lon,
            speedKmh = speedKmh,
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
