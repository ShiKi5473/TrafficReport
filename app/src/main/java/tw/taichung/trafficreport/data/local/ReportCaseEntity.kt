package tw.taichung.trafficreport.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import tw.taichung.trafficreport.data.model.CaseStatus
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.VehicleType

@Entity(tableName = "report_cases")
data class ReportCaseEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val status: String,

    val sourceVideoUri: String,
    val sourceVideoName: String,
    val videoDurationMs: Long,
    val violationAnchorMs: Long,
    val trimStartMs: Long,
    val trimEndMs: Long,

    val exportedVideoPath: String,
    val exportedVideoSizeBytes: Long,
    val extraVideoPathsSerialized: String = "",
    val snapshotPathsSerialized: String,

    val violationDate: String,
    val violationTimeHHmm: String,
    val violationSecond: Int,
    val timestampSource: String,

    val platePart1: String,
    val platePart2: String,
    val vehicleType: String,

    val latitude: Double?,
    val longitude: Double?,
    val gpsSource: String,
    val district: String,
    val road: String,
    val lane: String,
    val alley: String,
    val number: String,
    val subNumber: String,
    val kilometer: String,
    val crossRoad: String,
    val locationNote: String,

    val violationItemId: String,
    val violationDescription: String,

    val portalCaseNumber: String,
    val portalQueryPassword: String
) {
    fun toDomain(): ReportCase = ReportCase(
        id = id,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        status = CaseStatus.fromNameOrDefault(status),
        sourceVideoUri = sourceVideoUri,
        sourceVideoName = sourceVideoName,
        videoDurationMs = videoDurationMs,
        violationAnchorMs = violationAnchorMs,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        exportedVideoPath = exportedVideoPath,
        exportedVideoSizeBytes = exportedVideoSizeBytes,
        extraVideoPaths = extraVideoPathsSerialized
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() },
        snapshotPaths = snapshotPathsSerialized
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() },
        violationDate = violationDate,
        violationTimeHHmm = violationTimeHHmm,
        violationSecond = violationSecond,
        timestampSource = timestampSource,
        platePart1 = platePart1,
        platePart2 = platePart2,
        vehicleType = VehicleType.fromNameOrDefault(vehicleType),
        latitude = latitude,
        longitude = longitude,
        gpsSource = gpsSource,
        district = district,
        road = road,
        lane = lane,
        alley = alley,
        number = number,
        subNumber = subNumber,
        kilometer = kilometer,
        crossRoad = crossRoad,
        locationNote = locationNote,
        violationItemId = violationItemId,
        violationDescription = violationDescription,
        portalCaseNumber = portalCaseNumber,
        portalQueryPassword = portalQueryPassword
    )

    companion object {
        fun fromDomain(model: ReportCase): ReportCaseEntity = ReportCaseEntity(
            id = model.id,
            createdAtMillis = model.createdAtMillis,
            updatedAtMillis = model.updatedAtMillis,
            status = model.status.name,
            sourceVideoUri = model.sourceVideoUri,
            sourceVideoName = model.sourceVideoName,
            videoDurationMs = model.videoDurationMs,
            violationAnchorMs = model.violationAnchorMs,
            trimStartMs = model.trimStartMs,
            trimEndMs = model.trimEndMs,
            exportedVideoPath = model.exportedVideoPath,
            exportedVideoSizeBytes = model.exportedVideoSizeBytes,
            extraVideoPathsSerialized = model.extraVideoPaths
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n"),
            snapshotPathsSerialized = model.snapshotPaths
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n"),
            violationDate = model.violationDate,
            violationTimeHHmm = model.violationTimeHHmm,
            violationSecond = model.violationSecond,
            timestampSource = model.timestampSource,
            platePart1 = model.platePart1,
            platePart2 = model.platePart2,
            vehicleType = model.vehicleType.name,
            latitude = model.latitude,
            longitude = model.longitude,
            gpsSource = model.gpsSource,
            district = model.district,
            road = model.road,
            lane = model.lane,
            alley = model.alley,
            number = model.number,
            subNumber = model.subNumber,
            kilometer = model.kilometer,
            crossRoad = model.crossRoad,
            locationNote = model.locationNote,
            violationItemId = model.violationItemId,
            violationDescription = model.violationDescription,
            portalCaseNumber = model.portalCaseNumber,
            portalQueryPassword = model.portalQueryPassword
        )
    }
}
