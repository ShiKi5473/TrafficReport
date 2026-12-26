package tw.taichung.trafficreport.data.model

import java.time.LocalDateTime

/**
 * The moment a dashcam app (Recora) was showing when it handed a video over: position in the video,
 * when it was recorded, and where. Every part is optional.
 */
data class VideoMoment(
    val positionMs: Long? = null,
    val recordedAt: LocalDateTime? = null,
    val latitude: Double? = null,
    val longitude: Double? = null
) {
    companion object {
        // Extras next to ACTION_SEND's EXTRA_STREAM. Recora sends the same names (ui/player/TrafficReport.kt).
        const val EXTRA_POSITION_MS = "tw.taichung.trafficreport.extra.POSITION_MS"
        const val EXTRA_RECORDED_AT = "tw.taichung.trafficreport.extra.RECORDED_AT"
        const val EXTRA_LATITUDE = "tw.taichung.trafficreport.extra.LATITUDE"
        const val EXTRA_LONGITUDE = "tw.taichung.trafficreport.extra.LONGITUDE"

        /** Any app can send these, so values that make no sense are dropped. Null when nothing is usable. */
        fun fromExtras(positionMs: Long?, recordedAt: String?, latitude: Double?, longitude: Double?): VideoMoment? {
            val validCoordinate = latitude != null && longitude != null &&
                latitude in -90.0..90.0 && longitude in -180.0..180.0
            return VideoMoment(
                positionMs = positionMs?.takeIf { it >= 0L },
                recordedAt = recordedAt?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
                    ?.takeIf { it.year in 2015..2035 },
                latitude = latitude.takeIf { validCoordinate },
                longitude = longitude.takeIf { validCoordinate }
            ).takeIf { it != VideoMoment() }
        }
    }
}
