package tw.taichung.trafficreport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.data.model.VehicleType
import tw.taichung.trafficreport.engine.plate.TaiwanPlateParser

class TaiwanPlateParserTest {

    @Test
    fun parsesStandardNew7CharPassengerCarPlate() {
        val c = TaiwanPlateParser.parseSingleCandidate("BQA-8899")
        assertNotNull(c)
        assertEquals("BQA-8899", c!!.fullPlate)
        assertEquals("BQA", c.part1)
        assertEquals("8899", c.part2)
        assertEquals(VehicleType.PASSENGER_CAR, c.inferredVehicleType)
        assertTrue(c.confidence >= 0.90f)
    }

    @Test
    fun fixesOcrConfusionsInDigitPositions() {
        val c = TaiwanPlateParser.parseSingleCandidate("ABC-123O")
        assertNotNull(c)
        assertEquals("ABC-1230", c!!.fullPlate)

        val c2 = TaiwanPlateParser.parseSingleCandidate("BQA-8B9S")
        assertNotNull(c2)
        assertEquals("BQA-8895", c2!!.fullPlate)
    }

    @Test
    fun parsesMotorcycleAndHeavyMotorcycleAndLegacyPlates() {
        val moto = TaiwanPlateParser.parseSingleCandidate("MAB-123")
        assertNotNull(moto)
        assertEquals("MAB-123", moto!!.fullPlate)
        assertEquals(VehicleType.ORDINARY_HEAVY_MOTORCYCLE, moto.inferredVehicleType)

        val heavyMoto = TaiwanPlateParser.parseSingleCandidate("LAA-5678")
        assertNotNull(heavyMoto)
        assertEquals(VehicleType.LARGE_HEAVY_MOTORCYCLE, heavyMoto!!.inferredVehicleType)

        val legacy = TaiwanPlateParser.parseSingleCandidate("1234-AB")
        assertNotNull(legacy)
        assertEquals("1234-AB", legacy!!.fullPlate)
        assertEquals("1234", legacy.part1)
        assertEquals("AB", legacy.part2)

        val microEv = TaiwanPlateParser.parseSingleCandidate("AA-12345")
        assertNotNull(microEv)
        assertEquals(VehicleType.MICRO_ELECTRIC_TWO_WHEELER, microEv!!.inferredVehicleType)
    }

    @Test
    fun rejectsDashcamOverlaysAndTimestamps() {
        assertNull(TaiwanPlateParser.parseSingleCandidate("KMH-123"))
        assertNull(TaiwanPlateParser.parseSingleCandidate("GPS-1234"))
        assertNull(TaiwanPlateParser.parseSingleCandidate("N241623"))
        assertNull(TaiwanPlateParser.parseSingleCandidate("E1206401"))
        assertNull(TaiwanPlateParser.parseSingleCandidate("1080P60"))
        assertNull(TaiwanPlateParser.parseSingleCandidate("20261225"))
    }

    @Test
    fun extractsSplitTokensAcrossRoadSceneOcr() {
        val sceneOcr = """
            2026/12/25 14:32:18 N24.16234 E120.64012 52KMH
            STOP
            EAB 7788
            MIO 890D
        """.trimIndent()

        val candidates = TaiwanPlateParser.extractCandidates(sceneOcr, frameTimeMs = 5000L)
        assertTrue(candidates.any { it.fullPlate == "EAB-7788" })
        assertTrue(candidates.none { it.fullPlate.startsWith("MIO") })
    }
}
