package tw.taichung.trafficreport.data.model

import java.time.LocalDateTime

data class GpsTrackPoint(
    val timestampOffsetMs: Long,
    val latitude: Double,
    val longitude: Double,
    val speedKmh: Double? = null,
    val utcTime: LocalDateTime? = null,
    val source: String = ""
)

data class PlateCandidate(
    val fullPlate: String,
    val part1: String,
    val part2: String,
    val inferredVehicleType: VehicleType,
    val confidence: Float,
    val frameTimeMs: Long,
    val rawOcrText: String,
    val cropPreviewPath: String? = null
)

data class ExtractedTimestamp(
    val dateTime: LocalDateTime,
    val source: String,
    val confidence: Float
)

data class StructuredTaichungAddress(
    val district: String = "",
    val road: String = "",
    val lane: String = "",
    val alley: String = "",
    val number: String = "",
    val subNumber: String = "",
    val kilometer: String = "",
    val crossRoad: String = "",
    val locationNote: String = "",
    val rawFormattedAddress: String = "",
    val isInTaichung: Boolean = true
)

data class DashcamAnalysisResult(
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val extractedTimestamp: ExtractedTimestamp? = null,
    val gpsTrack: List<GpsTrackPoint> = emptyList(),
    val primaryCoordinate: GpsTrackPoint? = null,
    val address: StructuredTaichungAddress? = null,
    val plateCandidates: List<PlateCandidate> = emptyList(),
    val diagnosticLogs: List<String> = emptyList()
)
