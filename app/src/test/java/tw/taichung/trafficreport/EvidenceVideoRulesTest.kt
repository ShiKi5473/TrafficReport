package tw.taichung.trafficreport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.engine.media.EvidenceVideo
import tw.taichung.trafficreport.engine.media.EvidenceVideoRules
import tw.taichung.trafficreport.engine.media.ExportStep
import tw.taichung.trafficreport.engine.media.PackageStatus
import tw.taichung.trafficreport.engine.media.VideoTrimmerEngine

class EvidenceVideoRulesTest {

    private val ts = ByteArray(512).also { for (i in 0 until 512 step 188) it[i] = 0x47 }
    private val m2ts = ByteArray(512).also { for (i in 4 until 512 step 192) it[i] = 0x47 }
    private val mp4 = ByteArray(512).also { "ftypisom".toByteArray().copyInto(it, 4) }
    private val unknown = ByteArray(512)

    @Test
    fun transportStreamsNeedConvertingWhateverTheirName() {
        assertFalse(EvidenceVideoRules.isPortalReady("FILE260923-131459F.TS", ts))
        assertFalse(EvidenceVideoRules.isPortalReady("FILE260923-131459F.TS", unknown))
        // v1.2.2 stored .TS recordings under an .mp4 name
        assertFalse(EvidenceVideoRules.isPortalReady("FILE260923-131459R_ab12cd.mp4", ts))
        assertFalse(EvidenceVideoRules.isPortalReady("clip.mp4", m2ts))
    }

    @Test
    fun portalFormatsAreUploadedAsTheyAre() {
        assertTrue(EvidenceVideoRules.isPortalReady("20260814081925_002902F.MP4", mp4))
        assertTrue(EvidenceVideoRules.isPortalReady("clip.avi", unknown))
        assertTrue(EvidenceVideoRules.isPortalReady("no-extension", mp4))
        assertFalse(EvidenceVideoRules.isPortalReady("clip.mkv", unknown))
        assertFalse(EvidenceVideoRules.isPortalReady("clip.avi.ts", ByteArray(0)))
    }

    @Test
    fun aCopyIsNamedAfterItsRealContent() {
        assertEquals("ts", EvidenceVideoRules.storedExtension("a.mp4", ts))
        assertEquals("ts", EvidenceVideoRules.storedExtension("a.TS", unknown))
        assertEquals("mov", EvidenceVideoRules.storedExtension("a.MOV", mp4))
        assertEquals("mp4", EvidenceVideoRules.storedExtension("a", mp4))
        assertEquals("video", EvidenceVideoRules.storedExtension("影片", unknown))
    }

    @Test
    fun recognisesTheOtherCameraOfTheSameRecording() {
        fun pair(main: String, extra: String) = EvidenceVideoRules.isOtherCamera(
            main,
            EvidenceVideoRules.copyName(extra, "ab12cd", EvidenceVideoRules.extensionOf(extra))
        )
        assertTrue(pair("FILE260923-131459F.TS", "FILE260923-131459R.TS"))
        assertTrue(pair("FILE260923-131459R.TS", "FILE260923-131459F.TS"))
        assertTrue(pair("20260814081925_002902F.MP4", "20260814081925_002902R.MP4"))
        assertTrue(pair("EMER260909-090223F_P1.mp4", "EMER260909-090223R_P2.mp4"))
        assertTrue(pair("FILE260923-131459F_0m10s0-0m15s0_靜音.mp4", "FILE260923-131459R_0m10s0-0m15s0_靜音.mp4"))
        // Long enough that the name of our copy is cut off
        listOf("_0m10s0-0m15s0_靜音_0m01s0-0m04s0_靜音", "_0m10s0-0m15s0_靜音_0m01s0-0m04s0_靜音_0m01s0-0m02s0_靜音").forEach {
            assertTrue(pair("20260814081925_002902F$it.mp4", "20260814081925_002902R$it.mp4"))
        }
        // Stored by v1.2.2, which gave every .TS an .mp4 name
        assertTrue(EvidenceVideoRules.isOtherCamera("FILE260923-131459F.TS", "FILE260923-131459R_ab12cd.mp4"))
    }

    @Test
    fun unrelatedVideosAreNeverCutWithTheMainOne() {
        fun pair(main: String, extra: String) =
            EvidenceVideoRules.isOtherCamera(main, EvidenceVideoRules.copyName(extra, "ab12cd", "mp4"))
        assertFalse(pair("FILE260923-131459F.TS", "FILE260923-131559R.TS"))
        assertFalse(pair("FILE260923-131459F.TS", "FILE260923-131459F.TS"))
        assertFalse(pair("FILE260923-131459F.TS", "EMER260923-131459R.TS"))
        assertFalse(pair("FILE260923-131459F_0m10s0-0m15s0.mp4", "FILE260923-131459R_0m20s0-0m25s0.mp4"))
        assertFalse(pair("FILE260923-131459F_0m10s0-0m15s0.mp4", "FILE260923-131459R.TS"))
        assertFalse(pair("VID_20260923.mp4", "VID_20260923.mp4"))
        assertFalse(pair("", ""))
    }

    @Test
    fun exportStepPutsTheSharedRangeFirst() {
        assertEquals(ExportStep.CUT_WITH_MAIN, EvidenceVideoRules.exportStep(isOtherCamera = true, isPortalReady = true))
        assertEquals(ExportStep.CUT_WITH_MAIN, EvidenceVideoRules.exportStep(isOtherCamera = true, isPortalReady = false))
        assertEquals(ExportStep.CONVERT_WHOLE, EvidenceVideoRules.exportStep(isOtherCamera = false, isPortalReady = false))
        assertEquals(ExportStep.NONE, EvidenceVideoRules.exportStep(isOtherCamera = false, isPortalReady = true))
    }

    @Test
    fun videosOfOneExportShareTheSizeLimit() {
        assertEquals(45, EvidenceVideoRules.budgetPerVideoMb(45, videoCount = 1, otherBytes = 0L))
        assertEquals(45, EvidenceVideoRules.budgetPerVideoMb(45, videoCount = 2, otherBytes = 0L))
        assertEquals(47, EvidenceVideoRules.budgetPerVideoMb(85, videoCount = 2, otherBytes = 0L))
        assertEquals(35, EvidenceVideoRules.budgetPerVideoMb(85, videoCount = 2, otherBytes = 25 * mb))
        assertEquals(10, EvidenceVideoRules.budgetPerVideoMb(45, videoCount = 2, otherBytes = 200 * mb))
        // Two 60 s clips at the shared budget stay below the portal's 100 MB
        val each = EvidenceVideoRules.budgetPerVideoMb(85, videoCount = 2, otherBytes = 0L)
        assertTrue(2 * VideoTrimmerEngine.estimateFileSizeBytes(60_000L, each) < 100 * mb)
    }

    private val mb = 1024L * 1024L

    private fun video(step: ExportStep, sizeMb: Long, isClip: Boolean = false) =
        EvidenceVideo("v", "v", sizeMb * mb, isClip, isPortalReady = true, exportStep = step)

    @Test
    fun anUncutOtherCameraIsReportedOnlyNextToACutPrimaryVideo() {
        val rear = mapOf("rear" to video(ExportStep.CUT_WITH_MAIN, 200))
        assertEquals(emptyList<String>(), PackageStatus(main = video(ExportStep.CUT_WITH_MAIN, 200), extras = rear).uncutVideos)
        val cutMain = video(ExportStep.CUT_WITH_MAIN, 20, isClip = true)
        assertEquals(listOf("v"), PackageStatus(main = cutMain, extras = rear).uncutVideos)
        assertEquals(emptyList<String>(), PackageStatus(main = cutMain, extras = rear.mapValues { it.value.copy(isClip = true) }).uncutVideos)
        assertEquals(emptyList<String>(), PackageStatus(main = cutMain, extras = mapOf("o" to video(ExportStep.NONE, 20))).uncutVideos)
    }

    @Test
    fun aRangeTooLongForThePortalIsKnownBeforeExporting() {
        val frontAndRear = PackageStatus(
            totalBytes = 400 * mb,
            main = video(ExportStep.CUT_WITH_MAIN, 200),
            extras = mapOf("rear" to video(ExportStep.CUT_WITH_MAIN, 200))
        )
        assertTrue(frontAndRear.estimatedBytesAfterExport(20_000L, 45) < 100 * mb)
        assertTrue(frontAndRear.estimatedBytesAfterExport(180_000L, 45) > 100 * mb)
        // A video converted at full length counts with its own length
        fun withWhole(durationMs: Long) = frontAndRear.copy(
            extras = mapOf("other" to video(ExportStep.CONVERT_WHOLE, 200).copy(isPortalReady = false, durationMs = durationMs))
        )
        assertTrue(withWhole(60_000L).estimatedBytesAfterExport(20_000L, 45) < 100 * mb)
        assertTrue(withWhole(300_000L).estimatedBytesAfterExport(20_000L, 45) > 100 * mb)
        // A video that stays as it is counts too
        val withOther = frontAndRear.copy(
            totalBytes = 490 * mb,
            extras = frontAndRear.extras + ("other" to video(ExportStep.NONE, 90))
        )
        assertTrue(withOther.estimatedBytesAfterExport(20_000L, 45) > 100 * mb)
    }
}
