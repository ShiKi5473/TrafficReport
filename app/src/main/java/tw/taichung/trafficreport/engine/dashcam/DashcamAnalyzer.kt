package tw.taichung.trafficreport.engine.dashcam

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.data.model.DashcamAnalysisResult
import tw.taichung.trafficreport.data.model.ExtractedTimestamp
import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.engine.geo.ReverseGeocoderService
import tw.taichung.trafficreport.engine.media.probeDurationMs
import tw.taichung.trafficreport.engine.plate.VideoOcrAnalyzer

/**
 * Unified one-tap dashcam video analysis pipeline:
 * 1. Extracts video duration, dimensions, ISO-6709 location, and MP4 date metadata
 * 2. Parses dashcam filename timestamp
 * 3. Streams MP4 binary to extract embedded NMEA / Novatek GPS tracks
 * 4. Runs on-device ML Kit OCR on sampled frames for watermark timestamp, watermark GPS, & license plates
 * 5. Reverse geocodes best GPS coordinate into structured Taichung address fields
 */
class DashcamAnalyzer(
    private val context: Context,
    private val ocrAnalyzer: VideoOcrAnalyzer,
    private val geocoderService: ReverseGeocoderService
) {

    fun queryDisplayName(uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "dashcam_video.mp4"
    }

    suspend fun analyze(
        videoUri: Uri,
        displayName: String,
        anchorMs: Long? = null,
        /** Where [anchorMs] is, when the app that shared the video already told us. */
        knownCoordinate: GpsTrackPoint? = null,
        onStageUpdate: (String) -> Unit = {}
    ): DashcamAnalysisResult = withContext(Dispatchers.IO) {
        val logs = mutableListOf<String>()

        onStageUpdate("讀取影片中繼資料...")
        var durationMs = 0L
        var width = 0
        var height = 0
        var mp4DateRaw: String? = null
        var mp4LocationRaw: String? = null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, videoUri)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            mp4DateRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            mp4LocationRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
        } catch (e: Exception) {
            logs += "讀取影片中繼資料失敗: ${e.message}"
        } finally {
            runCatching { retriever.release() }
        }

        // The moment, its time, place and plate all follow from the length, so it has to be known first
        if (durationMs <= 0L) durationMs = probeDurationMs(context, videoUri) ?: 0L

        val effectiveAnchorMs = resolveAnchorMs(durationMs, anchorMs)
        logs += "影片長度 ${durationMs / 1000} 秒 (${width}x${height})"

        // 1. Parse filename & MP4 metadata timestamps
        val filenameTs = DashcamFilenameParser.parseFromFilename(displayName)
        val mp4Ts = DashcamFilenameParser.parseFromMp4MetadataDate(mp4DateRaw)
        if (filenameTs != null) logs += "檔名時間: ${filenameTs.dateTime}"
        if (mp4Ts != null) logs += "MP4建立時間: ${mp4Ts.dateTime}"

        // 2. Parse MP4 GPS (fast seekable Astro `moov/gps ` & Recora `RECGPS01`, then streaming NMEA/Novatek fallback)
        onStageUpdate("掃描行車記錄器內嵌 GPS 軌跡 (NMEA / Novatek / Recora)...")
        val isoPoint = Mp4GpsExtractor.parseIso6709Location(mp4LocationRaw)
        val indexedTrack = runCatching {
            context.contentResolver.openFileDescriptor(videoUri, "r")?.use { pfd ->
                ParcelFileDescriptor.AutoCloseInputStream(pfd).channel.use { channel ->
                    Mp4GpsExtractor.extractFromChannel(channel)
                }
            } ?: emptyList()
        }.getOrElse {
            logs += "讀取 MP4 GPS 索引時略過: ${it.message}"
            emptyList()
        }
        val streamTrack = if (indexedTrack.isNotEmpty()) {
            indexedTrack
        } else {
            runCatching {
                context.contentResolver.openInputStream(videoUri)?.use { stream ->
                    Mp4GpsExtractor.extractFromStream(stream, durationMs)
                } ?: emptyList()
            }.getOrElse {
                logs += "掃描 MP4 內嵌 GPS 時略過: ${it.message}"
                emptyList()
            }
        }
        if (streamTrack.isNotEmpty()) {
            logs += "成功解析內嵌 GPS 軌跡點：${streamTrack.size} 筆 (${streamTrack.first().source})"
        } else if (isoPoint != null) {
            logs += "成功解析 MP4 ISO-6709 GPS 座標"
        }

        // 3. On-device ML Kit OCR across sampled frames around anchor
        onStageUpdate("AI 離線辨識時間浮水印、座標與臺灣車牌...")
        val sampleTimes = buildSampleTimestamps(durationMs, effectiveAnchorMs)
        val ocrResult = runCatching {
            ocrAnalyzer.analyzeVideoSamples(videoUri, effectiveAnchorMs, sampleTimes, context.cacheDir)
        }.getOrNull()

        if (ocrResult?.timestampAtAnchor != null) {
            logs += "影片浮水印時間 OCR 成功: ${ocrResult.timestampAtAnchor.dateTime}"
        }
        if (ocrResult?.watermarkGps != null) {
            logs += "影片浮水印 GPS OCR 成功: ${ocrResult.watermarkGps.latitude}, ${ocrResult.watermarkGps.longitude}"
        }
        if (ocrResult != null && ocrResult.plateCandidates.isNotEmpty()) {
            logs += "偵測到 ${ocrResult.plateCandidates.size} 組候選車牌: ${ocrResult.plateCandidates.take(3).joinToString { it.fullPlate }}"
        }

        // 4. Fuse best GPS track & primary coordinate at anchorMs
        val combinedTrack: List<GpsTrackPoint> = when {
            streamTrack.isNotEmpty() -> streamTrack
            ocrResult?.watermarkGps != null -> listOf(ocrResult.watermarkGps)
            isoPoint != null -> listOf(isoPoint)
            else -> emptyList()
        }
        val closestTrackPoint = Mp4GpsExtractor.findClosestPoint(combinedTrack, effectiveAnchorMs)
        val primaryCoord = knownCoordinate ?: closestTrackPoint

        // 5. Fuse best timestamp (prefer exact anchor Watermark OCR > GPS RMC UTC > Filename > MP4 Metadata)
        val gpsRmcTs = (primaryCoord?.utcTime ?: closestTrackPoint?.utcTime)?.let {
            ExtractedTimestamp(it, "MP4 內嵌 GPS 衛星時間", 0.96f)
        }
        val bestStartOrExactTs: ExtractedTimestamp? = when {
            ocrResult?.timestampAtAnchor != null -> ocrResult.timestampAtAnchor
            gpsRmcTs != null -> gpsRmcTs
            filenameTs != null -> filenameTs.copy(
                dateTime = filenameTs.dateTime.plusNanos(effectiveAnchorMs * 1_000_000L)
            )
            mp4Ts != null -> mp4Ts.copy(
                dateTime = mp4Ts.dateTime.plusNanos(effectiveAnchorMs * 1_000_000L)
            )
            else -> null
        }

        // 6. Reverse Geocode coordinate to Taichung structured address
        val address = if (primaryCoord != null) {
            onStageUpdate("正在反查臺中市行政區與路段門牌...")
            geocoderService.reverseGeocode(primaryCoord.latitude, primaryCoord.longitude)
        } else {
            logs += "此影片未偵測到內嵌或浮水印 GPS 座標，可於「地點」頁匯入 GPX/NMEA 或點選地圖定位。"
            null
        }

        DashcamAnalysisResult(
            durationMs = durationMs,
            width = width,
            height = height,
            extractedTimestamp = bestStartOrExactTs,
            gpsTrack = combinedTrack,
            primaryCoordinate = primaryCoord,
            address = address,
            plateCandidates = ocrResult?.plateCandidates.orEmpty(),
            diagnosticLogs = logs
        )
    }

    private fun buildSampleTimestamps(durationMs: Long, anchorMs: Long): List<Long> {
        if (durationMs <= 0L) return listOf(anchorMs.coerceAtLeast(0L))
        if (durationMs <= 1000L) return listOf(anchorMs.coerceIn(0L, durationMs))
        val candidates = listOf(
            (anchorMs - 2000L).coerceAtLeast(0L),
            (anchorMs - 800L).coerceAtLeast(0L),
            anchorMs.coerceIn(0L, durationMs - 200L),
            (anchorMs + 800L).coerceAtMost(durationMs - 200L),
            (anchorMs + 2000L).coerceAtMost(durationMs - 200L)
        )
        return candidates.distinct()
    }

    internal companion object {
        /** Keeps a handed-over anchor when metadata duration cannot be read (durationMs == 0). */
        fun resolveAnchorMs(durationMs: Long, requestedAnchorMs: Long?): Long {
            val raw = requestedAnchorMs ?: (durationMs / 2L)
            return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
        }
    }
}
