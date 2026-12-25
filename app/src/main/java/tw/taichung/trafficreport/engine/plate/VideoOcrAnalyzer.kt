package tw.taichung.trafficreport.engine.plate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.data.model.ExtractedTimestamp
import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.data.model.PlateCandidate
import tw.taichung.trafficreport.engine.dashcam.TimestampOcrParser
import java.io.File
import java.io.FileOutputStream

data class FrameOcrResult(
    val timestampAtAnchor: ExtractedTimestamp? = null,
    val watermarkGps: GpsTrackPoint? = null,
    val plateCandidates: List<PlateCandidate> = emptyList(),
    val rawWatermarkText: String = ""
)

/**
 * On-device ML Kit OCR analyzer for dashcam frames.
 * - Reads exact anchor-frame watermark (OPTION_CLOSEST) to prevent keyframe timestamp drift
 * - Runs multi-ROI plate detection (full road band + center focus crop) with strict Bitmap recycling
 * - Supports user-drawn custom zoom crop OCR for distant license plates
 */
class VideoOcrAnalyzer(private val context: Context) {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun analyzeVideoSamples(
        videoUri: Uri,
        anchorMs: Long,
        sampleTimesMs: List<Long>,
        cacheDir: File
    ): FrameOcrResult = withContext(Dispatchers.Default) {
        pruneOldPlateCrops(cacheDir)
        val retriever = MediaMetadataRetriever()
        val allPlates = mutableListOf<PlateCandidate>()
        var exactAnchorTimestamp: ExtractedTimestamp? = null
        var bestWatermarkGps: GpsTrackPoint? = null
        val watermarkTexts = mutableListOf<String>()

        try {
            retriever.setDataSource(context, videoUri)

            // 1. Exact anchor frame (OPTION_CLOSEST) for accurate watermark timestamp & GPS without keyframe drift
            val anchorFrame = retriever.getFrameAtTime(
                anchorMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST
            ) ?: retriever.getFrameAtTime(
                anchorMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            )
            if (anchorFrame != null) {
                try {
                    val wmText = readWatermarkStrips(anchorFrame)
                    if (wmText.isNotBlank()) watermarkTexts += wmText
                    exactAnchorTimestamp = TimestampOcrParser.parseTimestampFromOcr(wmText)
                    TimestampOcrParser.parseCoordinateFromText(wmText)?.let { (lat, lon) ->
                        bestWatermarkGps = GpsTrackPoint(
                            timestampOffsetMs = anchorMs,
                            latitude = lat,
                            longitude = lon,
                            source = "影片浮水印座標 OCR"
                        )
                    }
                    allPlates += detectPlatesInFrame(anchorFrame, anchorMs, cacheDir)
                } finally {
                    anchorFrame.recycle()
                }
            }

            // 2. Sample additional nearby frames for multi-frame plate voting (fast keyframe seek)
            for (timeMs in sampleTimesMs.distinct().filterNot { it == anchorMs }.take(5)) {
                val frame = retriever.getFrameAtTime(
                    timeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: continue
                try {
                    if (exactAnchorTimestamp == null || bestWatermarkGps == null) {
                        val wmText = readWatermarkStrips(frame)
                        if (wmText.isNotBlank()) watermarkTexts += wmText
                        if (exactAnchorTimestamp == null) {
                            TimestampOcrParser.parseTimestampFromOcr(wmText)?.let { ts ->
                                exactAnchorTimestamp = ts
                            }
                        }
                        if (bestWatermarkGps == null) {
                            TimestampOcrParser.parseCoordinateFromText(wmText)?.let { (lat, lon) ->
                                bestWatermarkGps = GpsTrackPoint(
                                    timestampOffsetMs = timeMs,
                                    latitude = lat,
                                    longitude = lon,
                                    source = "影片浮水印座標 OCR"
                                )
                            }
                        }
                    }
                    allPlates += detectPlatesInFrame(frame, timeMs, cacheDir)
                } finally {
                    frame.recycle()
                }
            }
        } finally {
            runCatching { retriever.release() }
        }

        FrameOcrResult(
            timestampAtAnchor = exactAnchorTimestamp,
            watermarkGps = bestWatermarkGps,
            plateCandidates = mergeAndRankCandidates(allPlates),
            rawWatermarkText = watermarkTexts.joinToString("\n")
        )
    }

    /**
     * Runs zoomed, contrast-enhanced OCR on a user-selected crop region (normalized 0f..1f)
     * at a specific video timestamp. Safely normalizes inverted drag coordinates.
     */
    suspend fun recognizePlatesInCustomCrop(
        videoUri: Uri,
        timeMs: Long,
        normalizedCrop: RectF,
        cacheDir: File
    ): List<PlateCandidate> = withContext(Dispatchers.Default) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, videoUri)
            val frame = retriever.getFrameAtTime(
                timeMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST
            ) ?: retriever.getFrameAtTime(
                timeMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: return@withContext emptyList()

            try {
                val normLeft = minOf(normalizedCrop.left, normalizedCrop.right).coerceIn(0f, 0.95f)
                val normRight = maxOf(normalizedCrop.left, normalizedCrop.right).coerceIn(0.05f, 1f)
                val normTop = minOf(normalizedCrop.top, normalizedCrop.bottom).coerceIn(0f, 0.95f)
                val normBottom = maxOf(normalizedCrop.top, normalizedCrop.bottom).coerceIn(0.05f, 1f)

                val left = (normLeft * frame.width).toInt().coerceIn(0, (frame.width - 1).coerceAtLeast(0))
                val top = (normTop * frame.height).toInt().coerceIn(0, (frame.height - 1).coerceAtLeast(0))
                val right = (normRight * frame.width).toInt().coerceIn(left + 1, frame.width)
                val bottom = (normBottom * frame.height).toInt().coerceIn(top + 1, frame.height)
                val w = (right - left).coerceAtLeast(1)
                val h = (bottom - top).coerceAtLeast(1)

                val cropped = Bitmap.createBitmap(frame, left, top, w, h)
                try {
                    val cropFile = savePreviewCrop(cropped, cacheDir, "crop_${timeMs}")
                    val resultNormal = recognizeText(cropped)
                    val enhanced = upscaleAndEnhance(cropped, scaleFactor = 2.5f)
                    val resultEnhanced = try {
                        recognizeText(enhanced)
                    } finally {
                        enhanced.recycle()
                    }
                    val combinedText = buildString {
                        appendLine(resultNormal.text)
                        appendLine(resultEnhanced.text)
                    }
                    TaiwanPlateParser.extractCandidates(
                        ocrText = combinedText,
                        frameTimeMs = timeMs,
                        cropPreviewPath = cropFile?.absolutePath
                    )
                } finally {
                    cropped.recycle()
                }
            } finally {
                frame.recycle()
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Extracts exact watermark timestamp & GPS at a single frame.
     */
    suspend fun readWatermarkAtTime(videoUri: Uri, timeMs: Long): Pair<ExtractedTimestamp?, GpsTrackPoint?> =
        withContext(Dispatchers.Default) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, videoUri)
                val frame = retriever.getFrameAtTime(
                    timeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: return@withContext (null to null)
                try {
                    val wmText = readWatermarkStrips(frame)
                    val ts = TimestampOcrParser.parseTimestampFromOcr(wmText)
                    val gps = TimestampOcrParser.parseCoordinateFromText(wmText)?.let { (lat, lon) ->
                        GpsTrackPoint(timeMs, lat, lon, source = "影片浮水印座標 OCR")
                    }
                    ts to gps
                } finally {
                    frame.recycle()
                }
            } finally {
                runCatching { retriever.release() }
            }
        }

    private suspend fun readWatermarkStrips(frame: Bitmap): String {
        if (frame.width < 2 || frame.height < 2) return ""
        val sb = StringBuilder()
        val topH = (frame.height * 0.16f).toInt().coerceIn(1, frame.height)
        val topStrip = Bitmap.createBitmap(frame, 0, 0, frame.width, topH)
        try {
            val topRes = recognizeText(topStrip)
            if (topRes.text.isNotBlank()) sb.appendLine(topRes.text)
        } finally {
            topStrip.recycle()
        }

        val botH = (frame.height * 0.20f).toInt().coerceIn(1, frame.height)
        val botStart = (frame.height - botH).coerceAtLeast(0)
        val botStrip = Bitmap.createBitmap(frame, 0, botStart, frame.width, botH)
        try {
            val botRes = recognizeText(botStrip)
            if (botRes.text.isNotBlank()) sb.appendLine(botRes.text)
        } finally {
            botStrip.recycle()
        }
        return sb.toString()
    }

    private suspend fun detectPlatesInFrame(
        frame: Bitmap,
        timeMs: Long,
        cacheDir: File
    ): List<PlateCandidate> {
        if (frame.width < 32 || frame.height < 32) return emptyList()
        val found = mutableListOf<PlateCandidate>()

        val rois = listOf(
            Rect(
                0,
                (frame.height * 0.22f).toInt(),
                frame.width,
                (frame.height * 0.84f).toInt()
            ),
            Rect(
                (frame.width * 0.20f).toInt(),
                (frame.height * 0.34f).toInt(),
                (frame.width * 0.80f).toInt(),
                (frame.height * 0.78f).toInt()
            )
        )

        for ((roiIdx, roi) in rois.withIndex()) {
            val l = roi.left.coerceIn(0, frame.width - 1)
            val t = roi.top.coerceIn(0, frame.height - 1)
            val w = roi.width().coerceIn(1, frame.width - l)
            val h = roi.height().coerceIn(1, frame.height - t)
            val roiBmp = Bitmap.createBitmap(frame, l, t, w, h)
            try {
                if (roiIdx == 1 && w < 1400) {
                    val enhanced = upscaleAndEnhance(roiBmp, 1.5f)
                    try {
                        collectPlatesFromBitmap(enhanced, timeMs, roiIdx, cacheDir, found)
                    } finally {
                        enhanced.recycle()
                    }
                } else {
                    collectPlatesFromBitmap(roiBmp, timeMs, roiIdx, cacheDir, found)
                }
            } finally {
                roiBmp.recycle()
            }
        }

        return found
    }

    private suspend fun collectPlatesFromBitmap(
        bitmap: Bitmap,
        timeMs: Long,
        roiIdx: Int,
        cacheDir: File,
        out: MutableList<PlateCandidate>
    ) {
        val visionText = recognizeText(bitmap)
        for (block in visionText.textBlocks) {
            val blockCandidates = TaiwanPlateParser.extractCandidates(block.text, timeMs)
            if (blockCandidates.isNotEmpty()) {
                val previewPath = block.boundingBox?.let { box ->
                    cropPlatePreviewFromOcrBox(bitmap, box, cacheDir, "p_${timeMs}_${roiIdx}")
                }
                out += blockCandidates.map { it.copy(cropPreviewPath = previewPath) }
            }
        }
        out += TaiwanPlateParser.extractCandidates(visionText.text, timeMs)
    }

    private fun cropPlatePreviewFromOcrBox(
        source: Bitmap,
        box: Rect,
        cacheDir: File,
        prefix: String
    ): String? {
        val padX = (box.width() * 0.35f).toInt().coerceAtLeast(24)
        val padY = (box.height() * 0.6f).toInt().coerceAtLeast(20)
        val l = (box.left - padX).coerceAtLeast(0)
        val t = (box.top - padY).coerceAtLeast(0)
        val r = (box.right + padX).coerceAtMost(source.width)
        val b = (box.bottom + padY).coerceAtMost(source.height)
        val w = r - l
        val h = b - t
        if (w < 16 || h < 12) return null
        val crop = Bitmap.createBitmap(source, l, t, w, h)
        return try {
            savePreviewCrop(crop, cacheDir, "${prefix}_${l}_${t}")?.absolutePath
        } finally {
            crop.recycle()
        }
    }

    private fun savePreviewCrop(bitmap: Bitmap, cacheDir: File, name: String): File? {
        return runCatching {
            val dir = File(cacheDir, "plate_crops").apply { mkdirs() }
            val file = File(dir, "$name.jpg")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            file
        }.getOrNull()
    }

    private fun pruneOldPlateCrops(cacheDir: File) {
        runCatching {
            val dir = File(cacheDir, "plate_crops")
            if (!dir.exists()) return
            val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
            if (files.size > 60) {
                files.drop(40).forEach { runCatching { it.delete() } }
            }
        }
    }

    private fun upscaleAndEnhance(src: Bitmap, scaleFactor: Float): Bitmap {
        // Uniform aspect-preserving scale factor within safe max dimensions
        val uniformScale = minOf(
            scaleFactor,
            2400f / src.width.coerceAtLeast(1),
            1600f / src.height.coerceAtLeast(1)
        ).coerceAtLeast(0.1f)
        val targetW = (src.width * uniformScale).toInt().coerceAtLeast(1)
        val targetH = (src.height * uniformScale).toInt().coerceAtLeast(1)

        val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        try {
            val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val contrast = 1.25f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            val cm = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            paint.colorFilter = ColorMatrixColorFilter(cm)
            canvas.drawBitmap(scaled, 0f, 0f, paint)
            return out
        } finally {
            if (scaled !== src) scaled.recycle()
        }
    }

    private suspend fun recognizeText(bitmap: Bitmap): Text {
        val image = InputImage.fromBitmap(bitmap, 0)
        return recognizer.process(image).await()
    }

    private fun mergeAndRankCandidates(all: List<PlateCandidate>): List<PlateCandidate> {
        if (all.isEmpty()) return emptyList()
        return all.groupBy { it.fullPlate }
            .values
            .map { group ->
                val best = group.maxBy { it.confidence }
                val withPreview = group.firstOrNull { !it.cropPreviewPath.isNullOrBlank() }?.cropPreviewPath
                val multiFrameBonus = ((group.size - 1) * 0.04f).coerceAtMost(0.12f)
                best.copy(
                    confidence = (best.confidence + multiFrameBonus).coerceAtMost(0.99f),
                    cropPreviewPath = withPreview ?: best.cropPreviewPath
                )
            }
            .sortedByDescending { it.confidence }
            .take(8)
    }

    fun close() {
        runCatching { recognizer.close() }
    }
}
