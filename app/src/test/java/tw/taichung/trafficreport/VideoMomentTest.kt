package tw.taichung.trafficreport

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.VideoMoment
import tw.taichung.trafficreport.engine.dashcam.DashcamAnalyzer
import tw.taichung.trafficreport.ui.viewmodel.computeMomentSync
import tw.taichung.trafficreport.ui.viewmodel.trimRangeAround

class VideoMomentTest {

    @Test
    fun caseStartsFromTheHandedOverMoment() {
        val moment = VideoMoment.fromExtras(12_500L, "2026-12-23T08:45:07.500", 24.16, 120.64)
        val case = ReportCase().withMoment(moment)
        assertEquals(12_500L, case.violationAnchorMs)
        assertEquals("2026-12-23", case.violationDate)
        assertEquals("0845", case.violationTimeHHmm)
        assertEquals(7, case.violationSecond)
        assertEquals(24.16, case.latitude!!, 0.0)
        assertEquals(120.64, case.longitude!!, 0.0)
    }

    @Test
    fun positionZeroStaysTheStartOfTheVideo() {
        assertEquals(1L, ReportCase().withMoment(VideoMoment(positionMs = 0L)).violationAnchorMs)
    }

    @Test
    fun unusableExtrasAreDropped() {
        assertNull(VideoMoment.fromExtras(null, null, null, null))
        assertNull(VideoMoment.fromExtras(-1L, "昨天", Double.NaN, 120.0))
        assertNull(VideoMoment.fromExtras(null, null, 24.0, null))
        assertEquals(VideoMoment(positionMs = 5L), VideoMoment.fromExtras(5L, "", 124.0, 24.0))
        assertEquals(ReportCase(createdAtMillis = 1, updatedAtMillis = 1), ReportCase(createdAtMillis = 1, updatedAtMillis = 1).withMoment(null))
    }

    @Test
    fun outOfRangeRecordedAtYearsAreDropped() {
        assertNull(VideoMoment.fromExtras(null, "+999999999-12-31T00:00:00", null, null))
        assertNull(VideoMoment.fromExtras(null, "1999-01-01T00:00:00", null, null))
        assertNull(VideoMoment.fromExtras(null, "2050-01-01T00:00:00", null, null))
    }

    @Test
    fun onCreateIntentIsOnlyHandledOnFreshNonHistoryLaunch() {
        assertTrue(MainActivity.shouldHandleOnCreateIntent(savedInstanceStateNull = true, intentFlags = 0))
        assertFalse(MainActivity.shouldHandleOnCreateIntent(savedInstanceStateNull = false, intentFlags = 0))
        assertFalse(
            MainActivity.shouldHandleOnCreateIntent(
                savedInstanceStateNull = true,
                intentFlags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
            )
        )
    }

    @Test
    fun unknownDurationKeepsHandedOverAnchor() {
        assertEquals(12_500L, DashcamAnalyzer.resolveAnchorMs(0L, 12_500L))
        assertEquals(5_000L, DashcamAnalyzer.resolveAnchorMs(10_000L, 5_000L))
        assertEquals(10_000L, DashcamAnalyzer.resolveAnchorMs(10_000L, 15_000L))
    }

    @Test
    fun trimRangeSurroundsTheAnchorUntilTheUserChoseOne() {
        assertEquals(34_600L to 54_600L, trimRangeAround(ReportCase(), 44_600L, 59_900L, 10_000L))
        assertEquals(49_000L to 59_900L, trimRangeAround(ReportCase(), 59_000L, 59_900L, 10_000L))
        val chosen = ReportCase(trimStartMs = 5_000L, trimEndMs = 9_000L)
        assertEquals(5_000L to 9_000L, trimRangeAround(chosen, 44_600L, 59_900L, 10_000L))
        // A whole video by the player's length, which the system puts a little shorter
        assertEquals(5_000L to 8_900L, trimRangeAround(chosen, 44_600L, 8_900L, 10_000L))
        // No room for it at all
        assertEquals(0L to 5_500L, trimRangeAround(chosen, 3_000L, 5_500L, 10_000L))
        assertEquals(0L to 13_000L, trimRangeAround(ReportCase(), 3_000L, 59_900L, 10_000L))
        assertEquals(0L to 0L, trimRangeAround(ReportCase(), 44_600L, 0L, 10_000L))
    }

    @Test
    fun momentSyncShiftsTimeAndClearsStaleRecoraLocationOnly() {
        val recoraCase = ReportCase(
            videoDurationMs = 30_000L,
            violationAnchorMs = 10_000L,
            violationDate = "2026-12-23",
            violationTimeHHmm = "0845",
            violationSecond = 50,
            timestampSource = "Recora 播放位置",
            latitude = 24.16,
            longitude = 120.64,
            gpsSource = "Recora 播放位置",
            district = "西屯區",
            road = "臺灣大道三段"
        )
        val outcome = computeMomentSync(
            old = recoraCase,
            positionMs = 25_000L,
            positionLabel = "00:25.0",
            padMs = 10_000L,
            wmTs = null,
            trackPoint = null,
            geocoded = null
        )
        assertEquals("2026-12-23", outcome.updatedCase.violationDate)
        assertEquals("0846", outcome.updatedCase.violationTimeHHmm)
        assertEquals(5, outcome.updatedCase.violationSecond)
        assertEquals("Recora 播放位置（依秒數差推算）", outcome.updatedCase.timestampSource)
        assertNull(outcome.updatedCase.latitude)
        assertNull(outcome.updatedCase.longitude)
        assertEquals("", outcome.updatedCase.district)
        assertEquals("", outcome.updatedCase.road)
        assertTrue(outcome.bannerMessage.contains("推算"))
        assertTrue(outcome.bannerMessage.contains("清除"))

        val manualCase = recoraCase.copy(gpsSource = "手動座標反查")
        val manualOutcome = computeMomentSync(
            old = manualCase,
            positionMs = 25_000L,
            positionLabel = "00:25.0",
            padMs = 10_000L,
            wmTs = null,
            trackPoint = null,
            geocoded = null
        )
        assertEquals("西屯區", manualOutcome.updatedCase.district)
        assertEquals("臺灣大道三段", manualOutcome.updatedCase.road)
        assertEquals(24.16, manualOutcome.updatedCase.latitude!!, 0.0)
        assertTrue(manualOutcome.bannerMessage.contains("地點未變動"))
    }

    @Test
    fun goingBackToTheStartGivesTheStartTimeAgain() {
        // 09:00:00 plus 29.999 s, kept as 09:00:29
        val case = ReportCase(
            videoDurationMs = 59_999L,
            violationAnchorMs = 29_999L,
            violationDate = "2026-12-25",
            violationTimeHHmm = "0900",
            violationSecond = 29
        )
        val updated = computeMomentSync(case, 0L, "00:00.0", 10_000L, wmTs = null, trackPoint = null, geocoded = null).updatedCase
        assertEquals("0900", updated.violationTimeHHmm)
        assertEquals(0, updated.violationSecond)
    }
}
