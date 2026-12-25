package tw.taichung.trafficreport.engine.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Captures unedited full-frame JPEG evidence snapshots from dashcam video,
 * persists shared temporary ACTION_SEND videos into app-private storage,
 * and exports evidence files to Android MediaStore (Movies/Pictures/TaichungTrafficReport).
 */
class EvidencePackager(private val context: Context) {

    fun caseEvidenceDir(caseId: Long): File {
        return File(context.filesDir, "evidence/case_$caseId").apply { mkdirs() }
    }

    /**
     * Copies a temporary ACTION_SEND content:// video into app-private storage so the
     * draft remains playable and trimmable across process restarts after temporary grants expire.
     */
    suspend fun persistSharedSourceVideo(sourceUri: Uri, caseId: Long, extension: String = "mp4"): File? =
        withContext(Dispatchers.IO) {
            val safeExt = extension.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "mp4" }
            val outFile = File(caseEvidenceDir(caseId), "source_shared.$safeExt")
            runCatching {
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IOException("Unable to open shared video stream")
                outFile
            }.onFailure {
                runCatching { outFile.delete() }
            }.getOrNull()
        }

    /**
     * Captures a high-quality, unedited full-frame JPEG snapshot at the exact timestamp.
     * Police require unedited original frames showing the dashcam timestamp watermark and plate.
     */
    suspend fun captureEvidenceSnapshot(
        videoUri: Uri,
        timeMs: Long,
        caseId: Long
    ): File? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, videoUri)
            val bitmap = retriever.getFrameAtTime(
                timeMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST
            ) ?: retriever.getFrameAtTime(
                timeMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: return@withContext null

            try {
                val outDir = caseEvidenceDir(caseId)
                val suffix = UUID.randomUUID().toString().take(8)
                val outFile = File(outDir, "evidence_${timeMs}ms_$suffix.jpg")
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos)
                }
                outFile
            } finally {
                bitmap.recycle()
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Saves trimmed MP4 into public Movies/TaichungTrafficReport/ via Scoped Storage MediaStore.
     */
    suspend fun saveVideoToPublicGallery(sourceFile: File, displayName: String): Uri? =
        withContext(Dispatchers.IO) {
            if (!sourceFile.exists()) return@withContext null
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/TaichungTrafficReport"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            try {
                val out = resolver.openOutputStream(uri)
                    ?: throw IOException("MediaStore openOutputStream returned null for video")
                out.use { stream ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(stream)
                    }
                }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (_: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        }

    /**
     * Saves JPEG snapshot into public Pictures/TaichungTrafficReport/ via Scoped Storage MediaStore.
     */
    suspend fun saveImageToPublicGallery(sourceFile: File, displayName: String): Uri? =
        withContext(Dispatchers.IO) {
            if (!sourceFile.exists()) return@withContext null
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/TaichungTrafficReport"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            try {
                val out = resolver.openOutputStream(uri)
                    ?: throw IOException("MediaStore openOutputStream returned null for image")
                out.use { stream ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(stream)
                    }
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (_: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        }

    fun calculateTotalPackageBytes(videoPath: String, snapshotPaths: List<String>): Long {
        var total = 0L
        if (videoPath.isNotBlank()) {
            val f = File(videoPath)
            if (f.exists()) total += f.length()
        }
        for (p in snapshotPaths) {
            if (p.isNotBlank()) {
                val f = File(p)
                if (f.exists()) total += f.length()
            }
        }
        return total
    }

    fun formatBytesReadable(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) "%.2f MB".format(mb) else "%.0f KB".format(bytes / 1024.0)
    }
}
