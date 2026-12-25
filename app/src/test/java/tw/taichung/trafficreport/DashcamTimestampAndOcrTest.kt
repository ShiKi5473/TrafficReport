package tw.taichung.trafficreport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.engine.dashcam.DashcamFilenameParser
import tw.taichung.trafficreport.engine.dashcam.TimestampOcrParser

class DashcamTimestampAndOcrTest {

    @Test
    fun parsesCommonTaiwanDashcamFilenamesIncludingTrailingMs() {
        val mio = DashcamFilenameParser.parseFromFilename("20261225_143218_F.mp4")
        assertNotNull(mio)
        assertEquals(2026, mio!!.dateTime.year)
        assertEquals(14, mio.dateTime.hour)
        assertEquals(32, mio.dateTime.minute)

        val viofo = DashcamFilenameParser.parseFromFilename("2026_1225_081530_000123F.MP4")
        assertNotNull(viofo)
        assertEquals(8, viofo!!.dateTime.hour)

        val vidMs = DashcamFilenameParser.parseFromFilename("VID_20261225_143218123.mp4")
        assertNotNull(vidMs)
        assertEquals(14, vidMs!!.dateTime.hour)
        assertEquals(18, vidMs.dateTime.second)

        val shortYrSeq = DashcamFilenameParser.parseFromFilename("FILE261225-19051201F.MP4")
        assertNotNull(shortYrSeq)
        assertEquals(2026, shortYrSeq!!.dateTime.year)
        assertEquals(19, shortYrSeq.dateTime.hour)

        val pixelUtc = DashcamFilenameParser.parseFromFilename("PXL_20261225_063218123.mp4")
        assertNotNull(pixelUtc)
        assertEquals(14, pixelUtc!!.dateTime.hour)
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
    fun parsesWatermarkOcrTimestampsIncludingMdyDmyAndRocYear() {
        val noisy = TimestampOcrParser.parseTimestampFromOcr("MIO 2O26/12/25 14:32:18 55KM/H")
        assertNotNull(noisy)
        assertEquals(2026, noisy!!.dateTime.year)
        assertEquals(14, noisy.dateTime.hour)

        val mdy = TimestampOcrParser.parseTimestampFromOcr("12/25/2026 14:32:18")
        assertNotNull(mdy)
        assertEquals(12, mdy!!.dateTime.monthValue)
        assertEquals(25, mdy.dateTime.dayOfMonth)

        val dmy = TimestampOcrParser.parseTimestampFromOcr("25/12/2026 14:32:18")
        assertNotNull(dmy)
        assertEquals(12, dmy!!.dateTime.monthValue)
        assertEquals(25, dmy.dateTime.dayOfMonth)

        val roc = TimestampOcrParser.parseTimestampFromOcr("115/12/25 09:45:10")
        assertNotNull(roc)
        assertEquals(2026, roc!!.dateTime.year)
    }

    @Test
    fun parsesWatermarkGpsFormatsAndEnforcesBoundaries() {
        val ne = TimestampOcrParser.parseCoordinateFromText("N24.16234 E120.64012 48KMH")
        assertNotNull(ne)
        assertEquals(24.16234, ne!!.first, 0.0001)
        assertEquals(120.64012, ne.second, 0.0001)

        val suffixEn = TimestampOcrParser.parseCoordinateFromText("120.64012E 24.16234N")
        assertNotNull(suffixEn)
        assertEquals(24.16234, suffixEn!!.first, 0.0001)
        assertEquals(120.64012, suffixEn.second, 0.0001)

        val dms = TimestampOcrParser.parseCoordinateFromText("""24°09'44.4"N 120°38'24.4"E""")
        assertNotNull(dms)
        assertEquals(24.16233, dms!!.first, 0.0005)

        // Word-bounded hemisphere prevents "NEW" from flipping longitude negative!
        val wordText = TimestampOcrParser.parseCoordinateFromText("ON 24.16234 NEW 120.64012")
        assertNotNull(wordText)
        assertTrue("Longitude should stay positive East, got ${wordText!!.second}", wordText.second > 0.0)
    }
}
