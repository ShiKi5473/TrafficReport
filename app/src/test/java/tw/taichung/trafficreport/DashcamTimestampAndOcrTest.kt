package tw.taichung.trafficreport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tw.taichung.trafficreport.engine.dashcam.DashcamFilenameParser
import tw.taichung.trafficreport.engine.dashcam.TimestampOcrParser

class DashcamTimestampAndOcrTest {

    @Test
    fun parsesCommonTaiwanDashcamFilenames() {
        val mio = DashcamFilenameParser.parseFromFilename("20261225_143218_F.mp4")
        assertNotNull(mio)
        assertEquals(2026, mio!!.dateTime.year)
        assertEquals(12, mio.dateTime.monthValue)
        assertEquals(25, mio.dateTime.dayOfMonth)
        assertEquals(14, mio.dateTime.hour)
        assertEquals(32, mio.dateTime.minute)

        val viofo = DashcamFilenameParser.parseFromFilename("2026_1225_081530_000123F.MP4")
        assertNotNull(viofo)
        assertEquals(8, viofo!!.dateTime.hour)
        assertEquals(15, viofo.dateTime.minute)

        val shortYr = DashcamFilenameParser.parseFromFilename("FILE261225-190512F.MP4")
        assertNotNull(shortYr)
        assertEquals(2026, shortYr!!.dateTime.year)
        assertEquals(19, shortYr.dateTime.hour)

        val pixelUtc = DashcamFilenameParser.parseFromFilename("PXL_20261225_063218123.mp4")
        assertNotNull(pixelUtc)
        assertEquals(14, pixelUtc!!.dateTime.hour) // UTC+8 Taipei
    }

    @Test
    fun parsesMp4MetadataDateAndRejectsUnsetRtc() {
        val utc = DashcamFilenameParser.parseFromMp4MetadataDate("20261225T063218.000Z")
        assertNotNull(utc)
        assertEquals(14, utc!!.dateTime.hour)

        assertNull(DashcamFilenameParser.parseFromMp4MetadataDate("19040101T000000.000Z"))
        assertNull(DashcamFilenameParser.parseFromMp4MetadataDate("1970-01-01T00:00:00Z"))
    }

    @Test
    fun parsesWatermarkOcrTimestampsIncludingNoiseAndRocYear() {
        val noisy = TimestampOcrParser.parseTimestampFromOcr("MIO 2O26/12/25 14:32:18 55KM/H")
        assertNotNull(noisy)
        assertEquals(2026, noisy!!.dateTime.year)
        assertEquals(14, noisy.dateTime.hour)
        assertEquals(32, noisy.dateTime.minute)

        val roc = TimestampOcrParser.parseTimestampFromOcr("115/12/25 09:45:10")
        assertNotNull(roc)
        assertEquals(2026, roc!!.dateTime.year)
        assertEquals(9, roc.dateTime.hour)
    }

    @Test
    fun parsesWatermarkGpsFormats() {
        val ne = TimestampOcrParser.parseCoordinateFromText("N24.16234 E120.64012 48KMH")
        assertNotNull(ne)
        assertEquals(24.16234, ne!!.first, 0.0001)
        assertEquals(120.64012, ne.second, 0.0001)

        val en = TimestampOcrParser.parseCoordinateFromText("E120.64012 N24.16234")
        assertNotNull(en)
        assertEquals(24.16234, en!!.first, 0.0001)
        assertEquals(120.64012, en.second, 0.0001)

        val dms = TimestampOcrParser.parseCoordinateFromText("""24°09'44.4"N 120°38'24.4"E""")
        assertNotNull(dms)
        assertEquals(24.16233, dms!!.first, 0.0005)
        assertEquals(120.64011, dms.second, 0.0005)
    }
}
