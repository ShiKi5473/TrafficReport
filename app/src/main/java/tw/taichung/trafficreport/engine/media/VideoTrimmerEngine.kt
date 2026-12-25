package tw.taichung.trafficreport.engine.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class TrimExportResult(
    val outputFile: File,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val appliedBitrateBps: Int
)

/**
 * Hardware-accelerated video trimmer built on AndroidX Media3 Transformer.
 * Automatically calculates an H.264 bitrate budget to keep exported clips sharp
 * (preserving license plates & timestamp watermark) while staying well under
 * Taichung Police's 100 MB total upload limit.
 */
class VideoTrimmerEngine(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun trimVideo(
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        outputFile: File,
        targetMaxSizeMb: Int = 45,
        onProgress: (Float) -> Unit = {}
    ): TrimExportResult = withContext(Dispatchers.Main) {
        val safeStart = startMs.coerceAtLeast(0L)
        val safeEnd = endMs.coerceAtLeast(safeStart + 1000L)
        val durationMs = safeEnd - safeStart

        val targetBitrateBps = computeTargetVideoBitrateBps(durationMs, targetMaxSizeMb)
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val clippingConfig = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(safeStart)
            .setEndPositionMs(safeEnd)
            .build()

        val mediaItem = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(clippingConfig)
            .build()

        val editedMediaItem = EditedMediaItem.Builder(mediaItem).build()

        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(targetBitrateBps)
                    .build()
            )
            .build()

        var transformerRef: Transformer? = null
        try {
            suspendCancellableCoroutine<ExportResult> { cont ->
                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        onProgress(1f)
                        if (cont.isActive) cont.resume(exportResult)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                }

                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(listener)
                    .build()

                transformerRef = transformer
                transformer.start(editedMediaItem, outputFile.absolutePath)

                // Poll progress on Main handler loop
                val handler = android.os.Handler(android.os.Looper.getMainLooper())
                val holder = ProgressHolder()
                val pollRunnable = object : Runnable {
                    override fun run() {
                        if (!cont.isActive) return
                        val state = transformer.getProgress(holder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress((holder.progress / 100f).coerceIn(0f, 0.99f))
                        }
                        if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                            handler.postDelayed(this, 120L)
                        }
                    }
                }
                handler.postDelayed(pollRunnable, 120L)

                cont.invokeOnCancellation {
                    handler.removeCallbacks(pollRunnable)
                    runCatching { transformer.cancel() }
                    if (outputFile.exists()) outputFile.delete()
                }
            }

            TrimExportResult(
                outputFile = outputFile,
                fileSizeBytes = outputFile.length(),
                durationMs = durationMs,
                appliedBitrateBps = targetBitrateBps
            )
        } finally {
            transformerRef = null
        }
    }

    companion object {
        /**
         * Computes a safe H.264 video bitrate (bps) that keeps file size <= targetMaxSizeMb
         * while prioritizing crisp license plate legibility (3 Mbps .. 14 Mbps).
         */
        fun computeTargetVideoBitrateBps(durationMs: Long, targetMaxSizeMb: Int): Int {
            val safeDurationSec = (durationMs / 1000.0).coerceAtLeast(1.0)
            // Reserve 15% overhead for audio + MP4 container + VBR spikes
            val safeMaxMb = targetMaxSizeMb.coerceIn(10, 88)
            val budgetBits = safeMaxMb * 1024.0 * 1024.0 * 8.0 * 0.85
            val computed = (budgetBits / safeDurationSec).toInt()
            // Cap at 14 Mbps (plenty for crisp 1080p/1440p dashcam) and floor at 2.5 Mbps
            return computed.coerceIn(2_500_000, 14_000_000)
        }

        fun estimateFileSizeBytes(durationMs: Long, targetMaxSizeMb: Int): Long {
            val bps = computeTargetVideoBitrateBps(durationMs, targetMaxSizeMb)
            val audioBps = 128_000L
            val sec = (durationMs / 1000.0).coerceAtLeast(1.0)
            return (((bps + audioBps) / 8.0) * sec).toLong()
        }
    }
}
