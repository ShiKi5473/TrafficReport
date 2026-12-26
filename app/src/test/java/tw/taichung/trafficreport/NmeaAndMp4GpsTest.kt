package tw.taichung.trafficreport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.engine.dashcam.Mp4GpsExtractor
import tw.taichung.trafficreport.engine.dashcam.NmeaParser
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NmeaAndMp4GpsTest {

    @Test
    fun parsesValidGprmcTaichungCoordinateAndTaipeiTime() {
        val payload = "GPRMC,063218.00,A,2409.7080,N,12038.8080,E,25.0,180.0,251226,,,A"
        val checksum = computeNmeaChecksum(payload)
        val sentence = "$$payload*$checksum"

        val pt = NmeaParser.parseNmeaSentence(sentence)
        assertNotNull(pt)
        assertEquals(24.1618, pt!!.latitude, 0.0005)
        assertEquals(120.6468, pt.longitude, 0.0005)
        assertEquals(46.3, pt.speedKmh!!, 0.2)
        val utcTime = pt.utcTime
        assertNotNull(utcTime)
        assertEquals(2026, utcTime!!.year)
        assertEquals(12, utcTime.monthValue)
        assertEquals(25, utcTime.dayOfMonth)
        assertEquals(14, utcTime.hour)
        assertEquals(32, utcTime.minute)
    }

    @Test
    fun rejectsInvalidChecksumVoidFixAndNegativeDegrees() {
        val badChecksum = "\$GPRMC,063218.00,A,2409.7080,N,12038.8080,E,25.0,180.0,251226,,,A*00"
        assertNull(NmeaParser.parseNmeaSentence(badChecksum))

        val voidPayload = "GPRMC,063218.00,V,2409.7080,N,12038.8080,E,0.0,0.0,251226,,,N"
        val voidSentence = "$$voidPayload*${computeNmeaChecksum(voidPayload)}"
        assertNull(NmeaParser.parseNmeaSentence(voidSentence))

        assertNull(NmeaParser.parseNmeaDegrees("-2409.5000", "N"))
    }

    @Test
    fun parsesIso6709GpxWithTimestampsAndSrt() {
        val iso = Mp4GpsExtractor.parseIso6709Location("+24.1618+120.6468/")
        assertNotNull(iso)
        assertEquals(24.1618, iso!!.latitude, 0.0001)
        assertEquals(120.6468, iso.longitude, 0.0001)

        val gpx = """
            <gpx><trk><trkseg>
              <trkpt lat="24.1500" lon="120.6600"><time>2026-12-25T06:30:00Z</time></trkpt>
              <trkpt lat="24.1510" lon="120.6610"><time>2026-12-25T06:30:05Z</time></trkpt>
            </trkseg></trk></gpx>
        """.trimIndent()
        val gpxPts = NmeaParser.parseGpx(gpx)
        assertEquals(2, gpxPts.size)
        assertEquals(0L, gpxPts[0].timestampOffsetMs)
        assertEquals(5000L, gpxPts[1].timestampOffsetMs)

        val srt = """
            1
            00:00:05.000 --> 00:00:06.000
            N24.16234 E120.64012 45km/h
        """.trimIndent()
        val srtPts = NmeaParser.parseSrtCoordinates(srt)
        assertEquals(1, srtPts.size)
        assertEquals(5000L, srtPts[0].timestampOffsetMs)
    }

    @Test
    fun avoids2xDriftOnAlternatingRmcAndGgaAndHandlesPackedStreams() {
        val rmc1 = "GPRMC,063218.00,A,2409.7080,N,12038.8080,E,10.0,90.0,251226,,,A"
        val gga1 = "GPGGA,063218.00,2409.7080,N,12038.8080,E,1,08,0.9,100.0,M,15.0,M,,"
        val rmc2 = "GPRMC,063220.00,A,2409.7200,N,12038.8200,E,10.0,90.0,251226,,,A"
        val gga2 = "GPGGA,063220.00,2409.7200,N,12038.8200,E,1,08,0.9,100.0,M,15.0,M,,"

        // Packed with NO newlines between sentences
        val packed = "$$rmc1*${computeNmeaChecksum(rmc1)}" +
            "$$gga1*${computeNmeaChecksum(gga1)}" +
            "$$rmc2*${computeNmeaChecksum(rmc2)}" +
            "$$gga2*${computeNmeaChecksum(gga2)}"

        val track = Mp4GpsExtractor.extractFromStream(
            ByteArrayInputStream(packed.toByteArray(Charsets.US_ASCII)),
            videoDurationMs = 10_000L
        )
        assertTrue("Expected at least 3 points, got ${track.size}", track.size >= 3)
        // Maximum offset should be <= 2000ms (06:32:18 -> 06:32:20), NOT 3000-4000ms!
        assertTrue("Unexpected timestamp drift: ${track.last().timestampOffsetMs}", track.last().timestampOffsetMs <= 2000L)
    }

    @Test
    fun extractsEmbeddedNmeaAndNovatekChunksFromMp4BinaryStream() {
        val payload = "GNRMC,063218.00,A,2409.7080,N,12038.8080,E,10.0,90.0,251226,,,A"
        val nmeaBytes = ("$$payload*${computeNmeaChecksum(payload)}\r\n").toByteArray(Charsets.US_ASCII)

        val novatek = ByteArray(100)
        "freeGPS ".toByteArray(Charsets.US_ASCII).copyInto(novatek, 0)
        val struct = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(6)
            putInt(32)
            putInt(20)
            putInt(2026)
            putInt(12)
            putInt(25)
            put('A'.code.toByte())
            put('N'.code.toByte())
            put('E'.code.toByte())
            put(0)
            putFloat(2409.8000f)
            putFloat(12038.9000f)
            putFloat(20.0f)
        }.array()
        struct.copyInto(novatek, 48)

        val fakeMp4 = ByteArray(128) + nmeaBytes + ByteArray(64) + novatek + ByteArray(64)
        val track = Mp4GpsExtractor.extractFromStream(ByteArrayInputStream(fakeMp4), videoDurationMs = 30_000L)
        assertTrue("Expected at least 2 GPS points, got ${track.size}", track.size >= 2)
        assertTrue(track.any { it.source.contains("NMEA") })
        assertTrue(track.any { it.source.contains("Novatek") })
    }

    @Test
    fun extractsAstroLeo3MoovGpsIndexAndPlus12StreamLayout() {
        // Build one Astro LEO3 freeGPS box (0x3C bytes): 0x04='freeGPS ', 0x10=LE fields, speed in km/h
        val freeGpsBox = ByteArray(0x3C)
        ByteBuffer.wrap(freeGpsBox).putInt(0, 0x3C)
        "freeGPS ".toByteArray(Charsets.US_ASCII).copyInto(freeGpsBox, 4)
        ByteBuffer.wrap(freeGpsBox, 0x10, 0x2C).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(6)      // hour UTC
            putInt(30)     // minute
            putInt(15)     // second
            putInt(2026)   // year
            putInt(12)     // month
            putInt(24)     // day
            put('A'.code.toByte())
            put('N'.code.toByte())
            put('E'.code.toByte())
            put(0)
            putFloat(2409.7080f)  // ~24.1618
            putFloat(12038.8080f) // ~120.6468
            putFloat(42.5f)       // km/h directly
            putFloat(90.0f)       // course
        }

        // Build top-level moov box with child 'gps ' box pointing to offset 64
        val gpsChild = ByteBuffer.allocate(24).apply {
            putInt(24)
            put("gps ".toByteArray(Charsets.US_ASCII))
            putInt(0x101) // version
            putInt(1)     // count
            putInt(64)    // offset of freeGPS box in file
            putInt(0x3C)  // size
        }.array()
        val moovBox = ByteBuffer.allocate(8 + gpsChild.size).apply {
            putInt(8 + gpsChild.size)
            put("moov".toByteArray(Charsets.US_ASCII))
            put(gpsChild)
        }.array()

        val fakeMp4 = ByteArray(64 + freeGpsBox.size)
        moovBox.copyInto(fakeMp4, 0)
        freeGpsBox.copyInto(fakeMp4, 64)

        val indexed = Mp4GpsExtractor.extractFromSource { offset, length ->
            val start = offset.toInt().coerceIn(0, fakeMp4.size)
            val end = (start + length).coerceAtMost(fakeMp4.size)
            fakeMp4.copyOfRange(start, end)
        }
        assertEquals(1, indexed.size)
        assertEquals(24.1618, indexed[0].latitude, 0.0005)
        assertEquals(120.6468, indexed[0].longitude, 0.0005)
        assertEquals(42.5, indexed[0].speedKmh!!, 0.1)
        assertEquals(14, indexed[0].utcTime!!.hour) // UTC 06 -> Taipei 14

        // Streaming fallback at marker + 12 should also parse the exact same box
        val streamed = Mp4GpsExtractor.extractFromStream(ByteArrayInputStream(freeGpsBox + ByteArray(16)))
        assertEquals(1, streamed.size)
        assertEquals(24.1618, streamed[0].latitude, 0.0005)
        assertEquals(42.5, streamed[0].speedKmh!!, 0.1)
    }

    @Test
    fun extractsRecoraTailRecgps01BoxFromSourceAndStream() {
        val count = 2
        val bodyLen = 12 + count * 33
        val box = ByteBuffer.allocate(8 + bodyLen).apply {
            putInt(8 + bodyLen)
            put("free".toByteArray(Charsets.US_ASCII))
            put("RECGPS01".toByteArray(Charsets.US_ASCII))
            putInt(count)
            // Record 0: invalid fix (skipped)
            put(0x01)
            position(position() + 32)
            // Record 1: valid fix with UTC (2026-12-24T00:30:05Z -> Taipei 08:30:05)
            put(0x07) // PRESENT | FIX | HAS_UTC
            putLong(java.time.Instant.parse("2026-12-24T00:30:05Z").epochSecond)
            putDouble(24.1618)
            putDouble(120.6468)
            putFloat(50.0f)
            putFloat(180.0f)
        }.array()

        val dummyMoov = ByteBuffer.allocate(16).apply {
            putInt(16)
            put("moov".toByteArray(Charsets.US_ASCII))
            putLong(0L)
        }.array()
        val fakeMp4 = dummyMoov + box

        val indexed = Mp4GpsExtractor.extractFromSource { offset, length ->
            val start = offset.toInt().coerceIn(0, fakeMp4.size)
            val end = (start + length).coerceAtMost(fakeMp4.size)
            fakeMp4.copyOfRange(start, end)
        }
        assertEquals(1, indexed.size)
        assertEquals(1000L, indexed[0].timestampOffsetMs)
        assertEquals(24.1618, indexed[0].latitude, 0.0001)
        assertEquals(120.6468, indexed[0].longitude, 0.0001)
        assertEquals(50.0, indexed[0].speedKmh!!, 0.1)
        assertEquals(8, indexed[0].utcTime!!.hour)
        assertEquals(30, indexed[0].utcTime!!.minute)
        assertTrue(indexed[0].source.contains("Recora"))

        val streamed = Mp4GpsExtractor.extractFromStream(ByteArrayInputStream(fakeMp4))
        assertEquals(1, streamed.size)
        assertEquals(24.1618, streamed[0].latitude, 0.0001)
        assertEquals(120.6468, streamed[0].longitude, 0.0001)
    }

    private fun computeNmeaChecksum(payload: String): String {
        var xor = 0
        for (ch in payload) xor = xor xor ch.code
        return "%02X".format(xor)
    }
}
