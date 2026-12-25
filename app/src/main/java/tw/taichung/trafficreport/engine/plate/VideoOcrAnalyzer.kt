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
    val timestamp: ExtractedTimestamp? = null,
    val watermarkGps: GpsTrackPoint? = null,
    val plateCandidates: List<PlateCandidate> = emptyList(),
    val rawWatermarkText: String = ""
)

/**
 * On-device ML Kit OCR analyzer for dashcam frames.
 * - Extracts timestamp & GPS overlays from top/bottom watermark strips
 * - Runs multi-ROI plate detection (full frame + road center/lower crops)
 * - Supports user-drawn custom zoom crop OCR for distant license plates
 */
class VideoOcrAnalyzer(private val context: Context) {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun analyzeVideoSamples(
        videoUri: Uri,
        sampleTimesMs: List<Long>,
        cacheDir: File
    ): FrameOcrResult = withContext(Dispatchers.Default) {
        val retriever = MediaMetadataRetriever()
        val allPlates = mutableListOf<PlateCandidate>()
        var bestTimestamp: ExtractedTimestamp? = null
        var bestWatermarkGps: GpsTrackPoint? = null
        val watermarkTexts = mutableListOf<String>()

        try {
            retriever.setDataSource(context, videoUri)
            for (timeMs in sampleTimesMs.distinct().take(6)) {
                val frame = retriever.getFrameAtTime(
                    timeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: continue

                try {
                    // 1. Watermark strips (top 16% and bottom 18% where dashcams print date/time/GPS)
                    if (bestTimestamp == null || bestWatermarkGps == null) {
                        val wmText = readWatermarkStrips(frame)
                        if (wmText.isNotBlank()) watermarkTexts += wmText
                        if (bestTimestamp == null) {
                            TimestampOcrParser.parseTimestampFromOcr(wmText)?.let { ts ->
                                // Adjust watermark timestamp back to video t=0 or keep exact anchor time
                                bestTimestamp = ts.copy(
                                    dateTime = ts.dateTime.minusNanos(timeMs * 1_000_000L)
                                )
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

                    // 2. License plates in the road region (avoiding sky/hood watermarks)
                    allPlates += detectPlatesInFrame(frame, timeMs, cacheDir)
                } finally {
                    frame.recycle()
                }
            }
        } finally {
            runCatching { retriever.release() }
        }

        val mergedPlates = mergeAndRankCandidates(allPlates)
        FrameOcrResult(
            timestamp = bestTimestamp,
            watermarkGps = bestWatermarkGps,
            plateCandidates = mergedPlates,
            rawWatermarkText = watermarkTexts.joinToString("\n")
        )
    }

    /**
     * Runs zoomed, contrast-enhanced OCR on a user-selected crop region (normalized 0f..1f)
     * at a specific video timestamp. Ideal for reading small/distant plates!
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
                val left = (normalizedCrop.left.coerceIn(0f, 0.95f) * frame.width).toInt()
                val top = (normalizedCrop.top.coerceIn(0f, 0.95f) * frame.height).toInt()
                val right = (normalizedCrop.right.coerceIn(0.05f, 1f) * frame.width).toInt()
                val bottom = (normalizedCrop.bottom.coerceIn(0.05f, 1f) * frame.height).toInt()
                val w = (right - left).coerceAtLeast(32).coerceAtMost(frame.width - left)
                val h = (bottom - top).coerceAtLeast(24).coerceAtMost(frame.height - top)

                val cropped = Bitmap.createBitmap(frame, left, top, w, h)
                val enhanced = upscaleAndEnhance(cropped, scaleFactor = 2.5f)
                val cropFile = savePreviewCrop(cropped, cacheDir, "crop_${timeMs}")
                try {
                    val resultNormal = recognizeText(cropped)
                    val resultEnhanced = recognizeText(enhanced)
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
                    enhanced.recycle()
                }
            } finally {
                frame.recycle()
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Extracts exact watermark timestamp & GPS at a single frame (e.g. when user jumps to violation moment).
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
        val sb = StringBuilder()
        val topH = (frame.height * 0.16f).toInt().coerceAtLeast(32).coerceAtMost(frame.height)
        val botStart = (frame.height * 0.80f).toInt().coerceAtLeast(0)
        val botH = (frame.height - botStart).coerceAtLeast(32).coerceAtMost(frame.height)

        val topStrip = Bitmap.createBitmap(frame, 0, 0, frame.width, topH)
        val botStrip = Bitmap.createBitmap(frame, 0, botStart, frame.width, botH)
        try {
            val topRes = recognizeText(topStrip)
            if (topRes.text.isNotBlank()) sb.appendLine(topRes.text)
            val botRes = recognizeText(botStrip)
            if (botRes.text.isNotBlank()) sb.appendLine(botRes.text)
        } finally {
            topStrip.recycle()
            botStrip.recycle()
        }
        return sb.toString()
    }

    private suspend fun detectPlatesInFrame(
        frame: Bitmap,
        timeMs: Long,
        cacheDir: File
    ): List<PlateCandidate> {
        val found = mutableListOf<PlateCandidate>()

        // Define 2 smart road ROIs: full road band (22%..84% Y) + center focus zoom (32%..78% Y, 20%..80% X)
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
            val w = (roi.width()).coerceAtLeast(32)
            val h = (roi.height()).coerceAtLeast(32)
            val roiBmp = Bitmap.createBitmap(frame, roi.left, roi.top, w, h)
            val ocrInput = if (roiIdx == 1 && w < 1400) upscaleAndEnhance(roiBmp, 1.5f) else roiBmp
            try {
                val visionText = recognizeText(ocrInput)
                // Inspect individual text blocks & lines so we can crop each candidate plate cleanly
                for (block in visionText.textBlocks) {
                    val blockCandidates = TaiwanPlateParser.extractCandidates(block.text, timeMs)
                    if (blockCandidates.isNotEmpty()) {
                        val previewPath = block.boundingBox?.let { box ->
                            cropPlatePreviewFromOcrBox(ocrInput, box, cacheDir, "p_${timeMs}_${roiIdx}")
                        }
                        found += blockCandidates.map { it.copy(cropPreviewPath = previewPath) }
                    }
                }
                // Also run full ROI text in case characters were split across adjacent blocks
                found += TaiwanPlateParser.extractCandidates(visionText.text, timeMs)
            } finally {
                if (ocrInput !== roiBmp) ocrInput.recycle()
                roiBmp.recycle()
            }
        }

        return found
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

    private fun upscaleAndEnhance(src: Bitmap, scaleFactor: Float): Bitmap {
        val targetW = (src.width * scaleFactor).toInt().coerceAtMost(2400)
        val targetH = (src.height * scaleFactor).toInt().coerceAtMost(1600)
        val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Mild contrast boost to help ML Kit distinguish plate digits in glare or night shots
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
        if (scaled !== src) scaled.recycle()
        return out
    }

    private suspend fun recognizeText(bitmap: Bitmap): Text {
        val image = InputImage.fromBitmap(bitmap, 0)
        return recognizer.process(image).await()
    }

    /**
     * Multi-frame voting: plates observed cleanly across multiple frames get a confidence boost!
     */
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
