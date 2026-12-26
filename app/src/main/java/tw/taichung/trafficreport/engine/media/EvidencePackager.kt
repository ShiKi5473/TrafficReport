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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.data.model.ReportCase
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

data class PortalUploadFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val isVideo: Boolean
)

/** The files for the portal, and the videos left out of them. */
data class PortalUploadPackage(
    val files: List<PortalUploadFile> = emptyList(),
    /** The portal refuses their format until they are exported. */
    val videosToExport: List<String> = emptyList(),
    /** Missing or unreadable. */
    val unavailableVideos: List<String> = emptyList()
) {
    /** What the user has to know about the videos left out. */
    val leftOutNotes: List<String>
        get() = buildList {
            if (videosToExport.isNotEmpty()) {
                add("官網不接受 ${videosToExport.joinToString("、")} 的格式，沒有附上，請先回案件頁剪輯成 MP4")
            }
            if (unavailableVideos.isNotEmpty()) {
                add("找不到或無法讀取 ${unavailableVideos.joinToString("、")}，沒有附上，請回案件頁重新加入")
            }
        }
}

/** What would be uploaded for one of the case's videos right now: its exported clip, or else the original. */
data class EvidenceVideo(
    val name: String,
    /** The name to show the user. */
    val label: String,
    val sizeBytes: Long,
    val isClip: Boolean,
    /** False when the portal refuses it and it has to be exported first. */
    val isPortalReady: Boolean,
    /** What an export does with this video; the primary one is always cut. */
    val exportStep: ExportStep,
    /** Known for videos that still have to be converted at full length. */
    val durationMs: Long? = null
) {
    /** A new export makes this video's clip (again). A whole conversion does not depend on the range, so once is enough. */
    val isRemadeByExport: Boolean
        get() = exportStep == ExportStep.CUT_WITH_MAIN || (exportStep == ExportStep.CONVERT_WHOLE && !isClip)
}

data class PackageStatus(
    val totalBytes: Long = 0L,
    val main: EvidenceVideo? = null,
    /** By the path in [ReportCase.extraVideoPaths]. */
    val extras: Map<String, EvidenceVideo> = emptyMap(),
    /** Videos of the case that are missing or unreadable. */
    val unavailableVideos: List<String> = emptyList()
) {
    /** Videos the portal refuses until they are exported. */
    val videosToExport: List<String>
        get() = (listOfNotNull(main) + extras.values).filterNot { it.isPortalReady }.map { it.label }

    /** Other-camera videos that would go up at full length next to a primary video that is already cut. */
    val uncutVideos: List<String>
        get() = if (main?.isClip != true) emptyList() else extras.values
            .filter { it.exportStep == ExportStep.CUT_WITH_MAIN && !it.isClip && it.isPortalReady }
            .map { it.label }

    /** Extra videos that were never exported although they should be. */
    val hasPendingExtras: Boolean get() = extras.values.any { it.exportStep != ExportStep.NONE && !it.isClip }

    /** Videos cut to the chosen range by one export: the primary one and its other camera. */
    val cutVideoCount: Int get() = 1 + extras.values.count { it.exportStep == ExportStep.CUT_WITH_MAIN }

    private val remadeExtras: List<EvidenceVideo> get() = extras.values.filter { it.isRemadeByExport }

    /** Files the next export leaves as they are. */
    private val keptBytes: Long
        get() = totalBytes - (main?.sizeBytes ?: 0L) - remadeExtras.sumOf { it.sizeBytes }

    /** The size limit for each video of the next export, given what else is in the package. */
    fun budgetPerVideoMb(targetMb: Int): Int =
        EvidenceVideoRules.budgetPerVideoMb(targetMb, videoCount = 1 + remadeExtras.size, otherBytes = keptBytes)

    /**
     * About how large the package will be after cutting to a range of [clipDurationMs]. A long range can exceed the
     * limit, because the bitrate never drops so far that a plate becomes unreadable.
     */
    fun estimatedBytesAfterExport(clipDurationMs: Long, targetMb: Int): Long {
        val budgetMb = budgetPerVideoMb(targetMb)
        return keptBytes + cutVideoCount * VideoTrimmerEngine.estimateFileSizeBytes(clipDurationMs, budgetMb) +
            remadeExtras.filter { it.exportStep == ExportStep.CONVERT_WHOLE }.sumOf {
                VideoTrimmerEngine.estimateFileSizeBytes(it.durationMs ?: VideoTrimmerEngine.UNKNOWN_DURATION_MS, budgetMb)
            }
    }
}

data class ImportProgress(val current: Int, val count: Int, val fraction: Float?)

/** Shared videos copied into [dir], waiting for the case they belong to. File names are relative to [dir]. */
data class StagedVideos(
    val dir: File,
    val mainFile: String,
    val mainDisplayName: String,
    val extraFiles: List<String>,
    /** Display names of extra videos that could not be copied. */
    val failedExtras: List<String>
)

/** An import that cannot continue; the message is for the user. */
class ImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Captures unedited full-frame JPEG evidence snapshots from dashcam video,
 * copies shared videos into app-private storage, decides which files the portal gets,
 * and exports evidence files to Android MediaStore (Movies/Pictures/TaichungTrafficReport).
 */
class EvidencePackager(private val context: Context) {

    private fun evidenceRoot(): File = File(context.filesDir, "evidence")

    fun caseEvidenceDir(caseId: Long): File {
        return File(evidenceRoot(), "case_$caseId").apply { mkdirs() }
    }

    /** Held for a whole import, so that [clearImportFolders] never deletes the files of another one. */
    val importMutex = Mutex()

    /** Removes copies that did not become a case, and tells whether there were any. Call with [importMutex] held. */
    suspend fun clearImportFolders(): Boolean = withContext(Dispatchers.IO) {
        val folders = evidenceRoot().listFiles { f -> f.name.startsWith(IMPORT_DIR_PREFIX) }.orEmpty()
        folders.forEach { it.deleteRecursively() }
        folders.isNotEmpty()
    }

    private fun requireSpaceFor(videoBytes: Long) {
        val neededBytes = videoBytes + MIN_FREE_BYTES
        val freeBytes = context.filesDir.usableSpace
        if (neededBytes > freeBytes) {
            throw ImportException(
                "手機儲存空間不足：至少需要 ${formatBytesReadable(neededBytes)}，目前剩餘 ${formatBytesReadable(freeBytes)}"
            )
        }
    }

    /**
     * Copies videos shared by another app into app-private storage, because the permission to read them ends with this
     * process. The first one is the primary video. Call [clearImportFolders] afterwards, however this ends.
     */
    suspend fun stageSharedVideos(uris: List<Uri>, onProgress: (ImportProgress) -> Unit): StagedVideos {
        // In a scope of its own: a read that hangs in the other app cannot be interrupted, only left behind
        val copying = CoroutineScope(Dispatchers.IO).async { copySharedVideos(uris, onProgress) }
        try {
            return copying.await()
        } finally {
            copying.cancel()
        }
    }

    private suspend fun copySharedVideos(uris: List<Uri>, onProgress: (ImportProgress) -> Unit): StagedVideos =
        withContext(Dispatchers.IO) {
            val sizes = uris.map { resolveUriSizeBytes(it.toString()) }
            val totalBytes = sizes.sum()
            requireSpaceFor(totalBytes)
            ensureActive()
            val dir = File(evidenceRoot(), IMPORT_DIR_PREFIX + UUID.randomUUID()).apply { mkdirs() }
            var copiedBytes = 0L
            val failedExtras = mutableListOf<String>()
            val extraFiles = mutableListOf<String>()
            var mainFile = ""
            val mainDisplayName = resolveDisplayName(uris.first())
            uris.forEachIndexed { index, uri ->
                val name = if (index == 0) mainDisplayName else resolveDisplayName(uri)
                fun report() = onProgress(
                    ImportProgress(
                        current = index + 1,
                        count = uris.size,
                        fraction = if (sizes.all { it > 0L }) (copiedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
                    )
                )
                report()
                try {
                    val copy = copyVideo(
                        uri,
                        dir,
                        nameFor = { ext -> if (index == 0) "source_shared.$ext" else extraCopyName(name, ext) },
                        onCopied = {
                            copiedBytes += it
                            report()
                        }
                    )
                    if (index == 0) mainFile = copy.name else extraFiles += copy.name
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (index == 0) throw ImportException("無法讀取影片「$name」，請確認檔案仍在手機上、儲存空間足夠後再試一次", e)
                    failedExtras += name
                }
            }
            StagedVideos(dir, mainFile, mainDisplayName, extraFiles, failedExtras)
        }

    private fun extraCopyName(displayName: String, extension: String): String =
        EvidenceVideoRules.copyName(displayName, UUID.randomUUID().toString().take(6), extension)

    /**
     * Copies a video into [dir] under the name [nameFor] gives for its real extension. The final name only appears once
     * the copy is complete.
     */
    private suspend fun copyVideo(
        source: Uri,
        dir: File,
        nameFor: (extension: String) -> String,
        onCopied: (Long) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val part = File(dir, "copy_${UUID.randomUUID()}.part")
        try {
            val input = context.contentResolver.openInputStream(source) ?: throw IOException("Unable to open video stream")
            input.use {
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val n = input.read(buffer)
                        ensureActive()
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        onCopied(n.toLong())
                    }
                }
            }
            if (part.length() == 0L) throw IOException("Video is empty")
            val extension = EvidenceVideoRules.storedExtension(resolveDisplayName(source), readHeader(part.inputStream()))
            val target = File(dir, nameFor(extension))
            if (!part.renameTo(target)) throw IOException("Unable to rename the copied video")
            target
        } finally {
            part.delete()
        }
    }

    private fun readHeader(input: InputStream): ByteArray = input.use {
        val header = ByteArray(EvidenceVideoRules.HEADER_BYTES)
        var size = 0
        while (size < header.size) {
            val n = it.read(header, size, header.size - size)
            if (n < 0) break
            size += n
        }
        header.copyOf(size)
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

    /** Copies a video the user adds to an existing case; an [ImportException] tells why it did not work. */
    suspend fun copyExtraEvidenceVideo(sourceUri: Uri, caseId: Long): File = withContext(Dispatchers.IO) {
        requireSpaceFor(resolveUriSizeBytes(sourceUri.toString()))
        val name = resolveDisplayName(sourceUri)
        try {
            copyVideo(sourceUri, caseEvidenceDir(caseId), nameFor = { extraCopyName(name, it) })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            throw ImportException("無法讀取影片「$name」", e)
        }
    }

    /** Where an export puts the converted version of an extra video. The original stays, for exporting another range. */
    fun clipFileFor(extraVideoPath: String): File =
        File(extraVideoPath).let { File(it.parentFile, "${it.nameWithoutExtension}_clip.mp4") }

    /** Removes the other camera's clips once the primary video or its range is a different one. */
    suspend fun deleteClipsCutWithMain(reportCase: ReportCase) = withContext(Dispatchers.IO) {
        reportCase.extraVideoPaths
            .filter { EvidenceVideoRules.isOtherCamera(reportCase.sourceVideoName, File(it).name) }
            .forEach { clipFileFor(it).delete() }
    }

    private fun videoDurationMs(file: File): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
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

    private class UploadVideo(val uri: Uri, val info: EvidenceVideo)

    /** Everything the case would upload now, apart from the snapshots. */
    private class CaseVideos(val main: UploadVideo?, val extras: Map<String, UploadVideo>, val unavailable: List<String>)

    private fun caseVideos(reportCase: ReportCase): CaseVideos {
        val main = mainUpload(reportCase)
        val extras = reportCase.extraVideoPaths.mapNotNull { path -> extraUpload(reportCase, path)?.let { path to it } }.toMap()
        val unavailable = buildList {
            if (main == null && reportCase.sourceVideoUri.isNotBlank()) add(reportCase.sourceVideoName.ifBlank { "主影片" })
            reportCase.extraVideoPaths.filterNot { it in extras }.forEach { add(File(it).name) }
        }
        return CaseVideos(main, extras, unavailable)
    }

    /** The primary video as it would be uploaded now: the trimmed export, else the original; null when unreadable. */
    private fun mainUpload(reportCase: ReportCase): UploadVideo? {
        existingFile(reportCase.exportedVideoPath)?.let { return clipUpload(it, ExportStep.CUT_WITH_MAIN) }
        if (reportCase.sourceVideoUri.isBlank()) return null
        val uri = Uri.parse(reportCase.sourceVideoUri)
        val name = if (uri.scheme == "file") {
            existingFile(uri.path.orEmpty())?.name ?: return null
        } else {
            reportCase.sourceVideoName.ifBlank { resolveDisplayName(uri) }
        }
        val header = runCatching { context.contentResolver.openInputStream(uri)?.let(::readHeader) }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return null
        val info = EvidenceVideo(
            name = name,
            label = reportCase.sourceVideoName.ifBlank { name },
            sizeBytes = resolveUriSizeBytes(reportCase.sourceVideoUri),
            isClip = false,
            isPortalReady = EvidenceVideoRules.isPortalReady(name, header),
            exportStep = ExportStep.CUT_WITH_MAIN
        )
        return UploadVideo(uri, info)
    }

    /** An extra video as it would be uploaded now: its exported clip, else the original; null when it is gone. */
    private fun extraUpload(reportCase: ReportCase, path: String): UploadVideo? {
        val original = existingFile(path) ?: return null
        val originalReady = EvidenceVideoRules.isPortalReady(original.name, readHeader(original.inputStream()))
        val step = EvidenceVideoRules.exportStep(
            isOtherCamera = EvidenceVideoRules.isOtherCamera(reportCase.sourceVideoName, original.name),
            isPortalReady = originalReady
        )
        if (step != ExportStep.NONE) {
            existingFile(clipFileFor(path).path)?.let { return clipUpload(it, step) }
        }
        return UploadVideo(
            Uri.fromFile(original),
            EvidenceVideo(
                name = original.name,
                label = original.name,
                sizeBytes = original.length(),
                isClip = false,
                isPortalReady = originalReady,
                exportStep = step,
                durationMs = if (step == ExportStep.CONVERT_WHOLE) videoDurationMs(original) else null
            )
        )
    }

    private fun clipUpload(clip: File, step: ExportStep) = UploadVideo(
        Uri.fromFile(clip),
        EvidenceVideo(
            name = clip.name,
            label = clip.name,
            sizeBytes = clip.length(),
            isClip = true,
            isPortalReady = true,
            exportStep = step
        )
    )

    private fun existingFile(path: String): File? =
        path.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile && it.length() > 0L }

    /** What the case would upload right now, and what still has to be exported. */
    suspend fun packageStatus(reportCase: ReportCase): PackageStatus = withContext(Dispatchers.IO) {
        val videos = caseVideos(reportCase)
        val main = videos.main?.info
        val extras = videos.extras.mapValues { it.value.info }
        PackageStatus(
            totalBytes = (main?.sizeBytes ?: 0L) +
                extras.values.sumOf { it.sizeBytes } +
                reportCase.snapshotPaths.sumOf { existingFile(it)?.length() ?: 0L },
            main = main,
            extras = extras,
            unavailableVideos = videos.unavailable
        )
    }

    /**
     * Builds the files for the Taichung Police portal: the primary video, the extra videos and the snapshots.
     * Videos in a format the portal refuses and unreadable ones are left out and named instead.
     */
    suspend fun preparePortalUploadFiles(reportCase: ReportCase): PortalUploadPackage =
        withContext(Dispatchers.IO) {
            val files = mutableListOf<PortalUploadFile>()
            val videosToExport = mutableListOf<String>()
            val videos = caseVideos(reportCase)
            val unavailable = videos.unavailable.toMutableList()

            (listOfNotNull(videos.main) + videos.extras.values).forEach { video ->
                if (video.info.isPortalReady) {
                    portalFile(video, reportCase.id)?.let { files += it } ?: run { unavailable += video.info.label }
                } else {
                    videosToExport += video.info.label
                }
            }
            reportCase.snapshotPaths.forEach { path ->
                existingFile(path)?.let { f ->
                    providerUri(f)?.let { files += PortalUploadFile(it, f.name, f.length(), isVideo = false) }
                }
            }
            PortalUploadPackage(files, videosToExport, unavailable)
        }

    private suspend fun portalFile(video: UploadVideo, caseId: Long): PortalUploadFile? {
        val uri = video.uri
        if (EvidenceVideoRules.extensionOf(video.info.name) in EvidenceVideoRules.PORTAL_EXTENSIONS) {
            val shared = if (uri.scheme == "file") uri.path?.let { providerUri(File(it)) } else uri
            return shared?.let { PortalUploadFile(it, video.info.name, video.info.sizeBytes, isVideo = true) }
        }
        // MP4 content under a name the portal refuses: upload a copy with an .mp4 name
        val dir = caseEvidenceDir(caseId)
        val targetName = "upload_${Integer.toHexString(uri.toString().hashCode())}.mp4"
        val target = existingFile(File(dir, targetName).path) ?: try {
            copyVideo(uri, dir, nameFor = { targetName })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return null
        }
        return providerUri(target)?.let { PortalUploadFile(it, target.name, target.length(), isVideo = true) }
    }

    private fun providerUri(file: File): Uri? =
        runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }.getOrNull()

    fun formatBytesReadable(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) "%.2f MB".format(mb) else "%.0f KB".format(bytes / 1024.0)
    }

    private companion object {
        const val IMPORT_DIR_PREFIX = "import_"
        const val COPY_BUFFER_BYTES = 256 * 1024

        /** Left free after an import, so the phone and the export still have room to work. */
        const val MIN_FREE_BYTES = 100L * 1024L * 1024L
    }
}
