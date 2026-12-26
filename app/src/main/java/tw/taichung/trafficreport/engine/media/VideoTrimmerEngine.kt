package tw.taichung.trafficreport.engine.media

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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

    /**
     * Writes the range from [startMs] to [endMs] (null: the end of the video, which is [durationMs] long) to
     * [outputFile] as MP4. An existing [outputFile] is only replaced once the new one is complete; [beforeReplace] runs
     * right before that.
     */
    @OptIn(UnstableApi::class)
    suspend fun trimVideo(
        sourceUri: Uri,
        startMs: Long,
        endMs: Long?,
        outputFile: File,
        durationMs: Long? = null,
        targetMaxSizeMb: Int = 45,
        beforeReplace: suspend () -> Unit = {},
        onProgress: (Float) -> Unit = {}
    ): TrimExportResult {
        val safeStart = startMs.coerceAtLeast(0L)
        val safeEnd = endMs?.coerceAtLeast(safeStart + 1000L)
        val requestedDurationMs = (safeEnd ?: durationMs ?: UNKNOWN_DURATION_MS) - safeStart
        val targetBitrateBps = computeTargetVideoBitrateBps(requestedDurationMs, targetMaxSizeMb)

        val partFile = File(outputFile.parentFile, "${outputFile.name}.part")
        try {
            withContext(Dispatchers.IO) {
                outputFile.parentFile?.mkdirs()
                partFile.delete()
            }
            val exportResult = runTransformer(sourceUri, safeStart, safeEnd, targetBitrateBps, partFile, onProgress)
            return withContext(Dispatchers.IO) {
                beforeReplace()
                if (!partFile.renameTo(outputFile)) throw IOException("無法儲存剪輯後的影片")
                TrimExportResult(
                    outputFile = outputFile,
                    fileSizeBytes = outputFile.length(),
                    durationMs = exportResult.approximateDurationMs.takeIf { it > 0L } ?: requestedDurationMs,
                    appliedBitrateBps = targetBitrateBps
                )
            }
        } finally {
            partFile.delete()
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun runTransformer(
        sourceUri: Uri,
        startMs: Long,
        endMs: Long?,
        bitrateBps: Int,
        outputFile: File,
        onProgress: (Float) -> Unit
    ): ExportResult =
        withContext(Dispatchers.Main) {
            val clippingConfig = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .apply { if (endMs != null) setEndPositionMs(endMs) }
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(sourceUri)
                .setClippingConfiguration(clippingConfig)
                .build()

            val editedMediaItem = EditedMediaItem.Builder(mediaItem).build()

            val encoderFactory = DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(bitrateBps)
                        .build()
                )
                .build()

            suspendCancellableCoroutine<ExportResult> { cont ->
                val mainHandler = Handler(Looper.getMainLooper())
                val holder = ProgressHolder()
                var pollRunnable: Runnable? = null

                lateinit var transformer: Transformer
                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        onProgress(1f)
                        if (cont.isActive) cont.resume(exportResult)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (outputFile.exists()) runCatching { outputFile.delete() }
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                }

                transformer = Transformer.Builder(context)
                    .setAssetLoaderFactory(
                        DefaultAssetLoaderFactory(
                            context,
                            DefaultDecoderFactory.Builder(context).build(),
                            Clock.DEFAULT,
                            dashcamMediaSourceFactory(context),
                            DataSourceBitmapLoader.Builder(context).build()
                        )
                    )
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(listener)
                    .build()

                pollRunnable = object : Runnable {
                    override fun run() {
                        if (!cont.isActive) return
                        val state = transformer.getProgress(holder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress((holder.progress / 100f).coerceIn(0f, 0.99f))
                        }
                        if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                            mainHandler.postDelayed(this, 120L)
                        }
                    }
                }

                transformer.start(editedMediaItem, outputFile.absolutePath)
                mainHandler.postDelayed(pollRunnable, 120L)

                cont.invokeOnCancellation {
                    val cancelAction = Runnable {
                        mainHandler.removeCallbacks(pollRunnable)
                        runCatching { transformer.cancel() }
                        if (outputFile.exists()) runCatching { outputFile.delete() }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        cancelAction.run()
                    } else {
                        mainHandler.post(cancelAction)
                    }
                }
            }
        }

    companion object {
        /** Assumed for the bitrate when a whole video has no readable length; dashcams record 1 to 3 minute files. */
        const val UNKNOWN_DURATION_MS = 180_000L

        /**
         * Computes a safe H.264 video bitrate (bps) that keeps file size <= targetMaxSizeMb
         * while prioritizing crisp license plate legibility (2.5 Mbps .. 14 Mbps).
         */
        fun computeTargetVideoBitrateBps(durationMs: Long, targetMaxSizeMb: Int): Int {
            val safeDurationSec = (durationMs / 1000.0).coerceAtLeast(1.0)
            // Reserve 15% overhead for audio + MP4 container + VBR spikes
            val safeMaxMb = targetMaxSizeMb.coerceIn(10, 88)
            val budgetBits = safeMaxMb * 1024.0 * 1024.0 * 8.0 * 0.85
            val computed = (budgetBits / safeDurationSec).toInt()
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
