package tw.taichung.trafficreport.engine.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.data.model.ReportCase
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

data class PortalUploadFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val isVideo: Boolean
)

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

    suspend fun copyExtraEvidenceVideo(sourceUri: Uri, caseId: Long, displayName: String): File? =
        withContext(Dispatchers.IO) {
            val rawExt = displayName.substringAfterLast('.', "").lowercase()
            val safeExt = if (rawExt in SUPPORTED_VIDEO_EXTENSIONS) rawExt else "mp4"
            val stem = displayName.substringBeforeLast('.')
                .replace(Regex("""[^A-Za-z0-9_\-\u4e00-\u9fa5]"""), "_")
                .trim('_')
                .take(24)
                .ifBlank { "extra_video" }
            val suffix = UUID.randomUUID().toString().take(6)
            val outFile = File(caseEvidenceDir(caseId), "${stem}_$suffix.$safeExt")
            runCatching {
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IOException("Unable to open extra video stream")
                outFile
            }.onFailure {
                runCatching { outFile.delete() }
            }.getOrNull()
        }

    fun resolveUriSizeBytes(uriString: String): Long {
        if (uriString.isBlank()) return 0L
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return 0L
        if (uri.scheme == "file") {
            val f = uri.path?.let { File(it) } ?: return 0L
            return if (f.exists()) f.length() else 0L
        }
        val fromMeta = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()
        if (fromMeta != null && fromMeta > 0L) return fromMeta
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0L) afd.length else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "file") return uri.path?.let { File(it).name } ?: "video.mp4"
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "video.mp4"
    }

    /**
     * Builds the list of uploadable files for the Taichung Police portal:
     * trimmed primary MP4 (or untrimmed original video if not yet trimmed),
     * all extra evidence videos, and all captured snapshots.
     */
    suspend fun preparePortalUploadFiles(reportCase: ReportCase): List<PortalUploadFile> =
        withContext(Dispatchers.IO) {
            val authority = "${context.packageName}.fileprovider"
            val result = mutableListOf<PortalUploadFile>()

            // 1. Primary video (prefer trimmed export, else fall back to original source video)
            val exportedFile = reportCase.exportedVideoPath.takeIf { it.isNotBlank() }?.let { File(it) }
            if (exportedFile != null && exportedFile.exists() && exportedFile.length() > 0L) {
                runCatching { FileProvider.getUriForFile(context, authority, exportedFile) }.getOrNull()?.let { uri ->
                    result += PortalUploadFile(uri, exportedFile.name, exportedFile.length(), isVideo = true)
                }
            } else if (reportCase.sourceVideoUri.isNotBlank()) {
                val srcUri = Uri.parse(reportCase.sourceVideoUri)
                val name = reportCase.sourceVideoName.ifBlank { resolveDisplayName(srcUri) }
                val ext = name.substringAfterLast('.', "").lowercase()
                when (srcUri.scheme) {
                    "file" -> {
                        val f = srcUri.path?.let { File(it) }
                        if (f != null && f.exists() && f.length() > 0L) {
                            val providerUri = runCatching { FileProvider.getUriForFile(context, authority, f) }.getOrNull()
                            if (providerUri != null) {
                                result += PortalUploadFile(providerUri, f.name, f.length(), isVideo = true)
                            }
                        }
                    }
                    "content" -> {
                        val size = resolveUriSizeBytes(reportCase.sourceVideoUri)
                        if (ext in SUPPORTED_VIDEO_EXTENSIONS) {
                            result += PortalUploadFile(srcUri, name, size, isVideo = true)
                        } else {
                            // Copy to a file with a supported .mp4 extension so the portal accepts it
                            val target = File(caseEvidenceDir(reportCase.id), "source_upload.mp4")
                            val ok = if (target.exists() && target.length() > 0L) {
                                true
                            } else {
                                runCatching {
                                    context.contentResolver.openInputStream(srcUri)?.use { input ->
                                        FileOutputStream(target).use { output -> input.copyTo(output, 64 * 1024) }
                                    } ?: throw IOException("Cannot open source video")
                                    true
                                }.getOrElse {
                                    runCatching { target.delete() }
                                    false
                                }
                            }
                            if (ok) {
                                runCatching { FileProvider.getUriForFile(context, authority, target) }.getOrNull()?.let { uri ->
                                    result += PortalUploadFile(uri, target.name, target.length(), isVideo = true)
                                }
                            }
                        }
                    }
                }
            }

            // 2. Extra evidence videos
            reportCase.extraVideoPaths.forEach { path ->
                if (path.isNotBlank()) {
                    val f = File(path)
                    if (f.exists() && f.length() > 0L) {
                        runCatching { FileProvider.getUriForFile(context, authority, f) }.getOrNull()?.let { uri ->
                            result += PortalUploadFile(uri, f.name, f.length(), isVideo = true)
                        }
                    }
                }
            }

            // 3. Snapshots
            reportCase.snapshotPaths.forEach { path ->
                if (path.isNotBlank()) {
                    val f = File(path)
                    if (f.exists() && f.length() > 0L) {
                        runCatching { FileProvider.getUriForFile(context, authority, f) }.getOrNull()?.let { uri ->
                            result += PortalUploadFile(uri, f.name, f.length(), isVideo = false)
                        }
                    }
                }
            }
            result
        }

    fun calculateTotalPackageBytes(
        videoPath: String,
        snapshotPaths: List<String>,
        sourceVideoUri: String = "",
        extraVideoPaths: List<String> = emptyList()
    ): Long {
        var total = 0L
        val exported = videoPath.takeIf { it.isNotBlank() }?.let { File(it) }
        if (exported != null && exported.exists()) {
            total += exported.length()
        } else if (sourceVideoUri.isNotBlank()) {
            total += resolveUriSizeBytes(sourceVideoUri)
        }
        for (p in extraVideoPaths) {
            if (p.isNotBlank()) {
                val f = File(p)
                if (f.exists()) total += f.length()
            }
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

    companion object {
        val SUPPORTED_VIDEO_EXTENSIONS = setOf("mp4", "mov", "wmv", "avi", "3gp")
    }
}
