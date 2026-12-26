package tw.taichung.trafficreport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.engine.geo.TaichungAddressParser
import tw.taichung.trafficreport.engine.media.VideoTrimmerEngine
import java.time.LocalDate
import java.time.LocalTime

class TaichungAddressAndValidationTest {

    @Test
    fun parsesComplexTaichungAddressIntoPortalFields() {
        val addr = TaichungAddressParser.parse("407臺中市西屯區臺灣大道三段99號")
        assertTrue(addr.isInTaichung)
        assertEquals("西屯區", addr.district)
        assertEquals("臺灣大道三段", addr.road)
        assertEquals("99", addr.number)

        // Bare road starting with 臺灣大道 must NOT lose "臺灣"
        val bareRoad = TaichungAddressParser.parse("臺灣大道三段99號")
        assertEquals("臺灣大道三段", bareRoad.road)
        assertEquals("99", bareRoad.number)

        // House number 401 must NOT be mistaken for postal code 401 (東區)
        val house401 = TaichungAddressParser.parse("文心路四段401號")
        assertEquals("", house401.district)
        assertEquals("文心路四段", house401.road)
        assertEquals("401", house401.number)

        // Greedy road regex must NOT swallow "50號" into road
        val roadBeforeCross = TaichungAddressParser.parse("臺中市南屯區向上路一段50號路口")
        assertEquals("向上路一段", roadBeforeCross.road)
        assertEquals("50", roadBeforeCross.number)

        // Both "5之1號" and "256號之1" sub-number formats
        val alleyAddr = TaichungAddressParser.parse("台中市南屯區文心路一段123巷4弄5之1號")
        assertEquals("南屯區", alleyAddr.district)
        assertEquals("文心路一段", alleyAddr.road)
        assertEquals("123", alleyAddr.lane)
        assertEquals("4", alleyAddr.alley)
        assertEquals("5", alleyAddr.number)
        assertEquals("1", alleyAddr.subNumber)

        val subAfterNo = TaichungAddressParser.parse("臺中市西區公益路256號之1")
        assertEquals("256", subAfterNo.number)
        assertEquals("1", subAfterNo.subNumber)

        val crossAddr = TaichungAddressParser.parse("臺中市西屯區臺灣大道三段與朝富路口")
        assertEquals("西屯區", crossAddr.district)
        assertEquals("臺灣大道三段", crossAddr.road)
        assertEquals("朝富路", crossAddr.crossRoad)

        val highwayAddr = TaichungAddressParser.parse("臺中市北屯區台74線 18.5K")
        assertEquals("北屯區", highwayAddr.district)
        assertEquals("台74線", highwayAddr.road)
        assertEquals("18.5", highwayAddr.kilometer)
    }

    @Test
    fun flagsNonTaichungAddressIncludingSimplifiedTaiVariant() {
        val changhua = TaichungAddressParser.parse("500彰化縣彰化市中正路二段100號", lat = 24.076, lon = 120.541)
        assertFalse(changhua.isInTaichung)

        val taipeiSimplified = TaichungAddressParser.parse("台北市信義區市府路1號")
        assertFalse(taipeiSimplified.isInTaichung)
    }

    @Test
    fun validatesTaiwanNationalIdChecksum() {
        assertTrue(ReporterProfile.isValidTaiwanIdOrArc("A123456789"))
        assertFalse(ReporterProfile.isValidTaiwanIdOrArc("A123456780"))
        assertFalse(ReporterProfile.isValidTaiwanIdOrArc("1234567890"))
        assertFalse(ReporterProfile.isValidTaiwanIdOrArc("A12345"))
    }

    @Test
    fun validatesTaichungPortalRulesCombined100MbAndSameDayFutureTime() {
        val today = LocalDate.of(2026, 12, 26)
        val validCase = ReportCase(
            platePart1 = "BQA",
            platePart2 = "8899",
            violationDate = "2026-12-23",
            violationTimeHHmm = "1432",
            district = "西屯區",
            road = "臺灣大道三段",
            crossRoad = "朝富路",
            violationItemId = "art42_turn_signal_lane_change",
            violationDescription = "變換車道未打方向燈。",
            exportedVideoPath = "/tmp/clip.mp4",
            exportedVideoSizeBytes = 80L * 1024L * 1024L
        )
        assertEquals(3L, validCase.remainingReportDays(today))
        assertTrue(validCase.validateForTaichungPortal(today).isEmpty())

        // Portal boundary (`min: -6`): 6 days ago is still valid (0 days left); 7 days ago is expired (-1)
        val sixDaysAgo = validCase.copy(violationDate = "2026-12-20")
        assertEquals(0L, sixDaysAgo.remainingReportDays(today))
        assertFalse(sixDaysAgo.isExpired(today))
        assertTrue(sixDaysAgo.validateForTaichungPortal(today).none { it.field == "檢舉期限" })

        val sevenDaysAgo = validCase.copy(violationDate = "2026-12-19")
        assertEquals(-1L, sevenDaysAgo.remainingReportDays(today))
        assertTrue(sevenDaysAgo.isExpired(today))
        assertTrue(sevenDaysAgo.validateForTaichungPortal(today).any { it.field == "檢舉期限" && it.isBlocking })

        // Combined package (video + snapshots) exceeding 100MB must be blocked
        val over100MbIssues = validCase.validateForTaichungPortal(
            today = today,
            totalPackageBytesOverride = 105L * 1024L * 1024L
        )
        assertTrue(over100MbIssues.any { it.field == "檔案容量" && it.isBlocking })

        // Same-day future time must be blocked
        val futureTimeIssues = validCase.copy(
            violationDate = "2026-12-26",
            violationTimeHHmm = "1830"
        ).validateForTaichungPortal(today = today, nowTime = LocalTime.of(10, 0))
        assertTrue(futureTimeIssues.any { it.field == "違規時間" && it.isBlocking })

        val expiredCase = validCase.copy(violationDate = "2026-12-10")
        assertTrue(expiredCase.isExpired(today))
        assertTrue(expiredCase.validateForTaichungPortal(today).any { it.field == "檢舉期限" && it.isBlocking })

        val missingDetailLoc = validCase.copy(crossRoad = "", number = "", lane = "", kilometer = "", locationNote = "")
        assertTrue(missingDetailLoc.validateForTaichungPortal(today).any { it.field == "詳細地點" && it.isBlocking })
    }

    @Test
    fun videosThePortalRefusesBlockTheReport() {
        val issues = ReportCase().validateForTaichungPortal(videosToExport = listOf("FILE260923-131459F.TS"))
        val issue = issues.single { it.field == "影片格式" }
        assertTrue(issue.isBlocking)
        assertTrue(issue.message.contains("FILE260923-131459F.TS"))
        assertTrue(ReportCase().validateForTaichungPortal().none { it.field == "影片格式" })
    }

    @Test
    fun missingVideosBlockTheReportAndUncutOnesWarn() {
        val issues = ReportCase().validateForTaichungPortal(
            uncutVideos = listOf("20260814081925_002902R.mp4"),
            unavailableVideos = listOf("FILE260923-131459F.TS")
        )
        assertTrue(issues.single { it.field == "影片檔案" }.isBlocking)
        assertFalse(issues.single { it.field == "另一鏡頭" }.isBlocking)
    }

    @Test
    fun computesSafeBitrateUnderTaichungSizeLimit() {
        val bitrate20s = VideoTrimmerEngine.computeTargetVideoBitrateBps(20_000L, targetMaxSizeMb = 45)
        assertTrue(bitrate20s in 2_500_000..14_000_000)

        val bitrate120s = VideoTrimmerEngine.computeTargetVideoBitrateBps(120_000L, targetMaxSizeMb = 45)
        val estBytes120s = VideoTrimmerEngine.estimateFileSizeBytes(120_000L, targetMaxSizeMb = 45)
        assertTrue("Expected estimated size <= 50MB, got $estBytes120s", estBytes120s <= 50L * 1024L * 1024L)
        assertTrue(bitrate120s < bitrate20s)
    }

    @Test
    fun countsUntrimmedPrimaryExtraVideosAndSnapshotsAndStripsGeneratedGpsNote() {
        val today = LocalDate.of(2026, 12, 26)
        val multiCase = ReportCase(
            sourceVideoUri = "content://media/external/video/media/1",
            extraVideoPaths = listOf("/tmp/extra1.mp4", "/tmp/extra2.mp4"),
            snapshotPaths = listOf("/tmp/s1.jpg", "/tmp/s2.jpg"),
            platePart1 = "ABC",
            platePart2 = "1234",
            violationDate = "2026-12-23",
            violationTimeHHmm = "0830",
            district = "西屯區",
            road = "臺灣大道三段",
            locationNote = "GPS 約 24.16180, 120.64680 附近（請確認門牌或路口）",
            violationItemId = "art45_wrong_way",
            violationDescription = "逆向行駛"
        )
        assertEquals(3, multiCase.totalVideoFileCount())
        assertEquals(5, multiCase.totalEvidenceFileCount())
        assertTrue(multiCase.validateForTaichungPortal(today).none { it.field == "佐證檔案" })

        val sixFiles = multiCase.copy(snapshotPaths = multiCase.snapshotPaths + "/tmp/s3.jpg")
        assertEquals(6, sixFiles.totalEvidenceFileCount())
        assertTrue(sixFiles.validateForTaichungPortal(today).any { it.field == "佐證檔案" && it.isBlocking })

        val desc = multiCase.generateDescription()
        assertFalse("Generated GPS note should not appear in description: $desc", desc.contains("請確認門牌或路口"))
    }
}
