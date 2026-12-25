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
        // Taichung City Hall area ~ 24.1618 N, 120.6468 E -> 2409.7080,N,12038.8080,E
        // UTC 06:32:18 on 25/12/26 -> Taipei 14:32:18 on 2026-12-25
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
    fun rejectsInvalidChecksumAndVoidFix() {
        val badChecksum = "\$GPRMC,063218.00,A,2409.7080,N,12038.8080,E,25.0,180.0,251226,,,A*00"
        assertNull(NmeaParser.parseNmeaSentence(badChecksum))

        val voidPayload = "GPRMC,063218.00,V,2409.7080,N,12038.8080,E,0.0,0.0,251226,,,N"
        val voidSentence = "$$voidPayload*${computeNmeaChecksum(voidPayload)}"
        assertNull(NmeaParser.parseNmeaSentence(voidSentence))
    }

    @Test
    fun parsesIso6709LocationAndGpxAndSrt() {
        val iso = Mp4GpsExtractor.parseIso6709Location("+24.1618+120.6468/")
        assertNotNull(iso)
        assertEquals(24.1618, iso!!.latitude, 0.0001)
        assertEquals(120.6468, iso.longitude, 0.0001)

        val gpx = """<gpx><trk><trkseg><trkpt lat="24.1500" lon="120.6600"></trkpt></trkseg></trk></gpx>"""
        val gpxPts = NmeaParser.parseGpx(gpx)
        assertEquals(1, gpxPts.size)
        assertEquals(24.1500, gpxPts[0].latitude, 0.0001)

        val srt = """
            1
            00:00:05,000 --> 00:00:06,000
            N24.16234 E120.64012 45km/h
        """.trimIndent()
        val srtPts = NmeaParser.parseSrtCoordinates(srt)
        assertEquals(1, srtPts.size)
        assertEquals(5000L, srtPts[0].timestampOffsetMs)
        assertEquals(24.16234, srtPts[0].latitude, 0.0001)
    }

    @Test
    fun extractsEmbeddedNmeaAndNovatekChunksFromMp4BinaryStream() {
        val payload = "GNRMC,063218.00,A,2409.7080,N,12038.8080,E,10.0,90.0,251226,,,A"
        val nmeaBytes = ("$$payload*${computeNmeaChecksum(payload)}\r\n").toByteArray(Charsets.US_ASCII)

        // Build synthetic Novatek freeGPS block (8-byte marker + 40-byte header + 40-byte struct)
        val novatek = ByteArray(100)
        "freeGPS ".toByteArray(Charsets.US_ASCII).copyInto(novatek, 0)
        val struct = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(6)      // hour UTC
            putInt(32)     // min
            putInt(20)     // sec
            putInt(2026)   // year
            putInt(12)     // month
            putInt(25)     // day
            put('A'.code.toByte())
            put('N'.code.toByte())
            put('E'.code.toByte())
            put(0)
            putFloat(2409.8000f)   // DDMM.MMMM
            putFloat(12038.9000f)  // DDDMM.MMMM
            putFloat(20.0f)        // knots
        }.array()
        struct.copyInto(novatek, 48)

        val fakeMp4 = ByteArray(128) + nmeaBytes + ByteArray(64) + novatek + ByteArray(64)
        val track = Mp4GpsExtractor.extractFromStream(ByteArrayInputStream(fakeMp4), videoDurationMs = 30_000L)
        assertTrue("Expected at least 2 GPS points, got ${track.size}", track.size >= 2)
        assertTrue(track.any { it.source.contains("NMEA") })
        assertTrue(track.any { it.source.contains("Novatek") })
    }

    private fun computeNmeaChecksum(payload: String): String {
        var xor = 0
        for (ch in payload) xor = xor xor ch.code
        return "%02X".format(xor)
    }
}
