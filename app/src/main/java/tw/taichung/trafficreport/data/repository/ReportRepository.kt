package tw.taichung.trafficreport.data.repository

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.data.local.AppDatabase
import tw.taichung.trafficreport.data.local.ReportCaseEntity
import tw.taichung.trafficreport.data.model.ReportCase
import java.io.File
import java.io.IOException

class ReportRepository(
    private val database: AppDatabase,
    private val appContext: Context
) {
    private val dao = database.reportCaseDao()

    fun observeAllCases(): Flow<List<ReportCase>> =
        dao.observeAllCases().map { list -> list.map { it.toDomain() } }

    fun observeCaseById(id: Long): Flow<ReportCase?> =
        dao.observeCaseById(id).map { it?.toDomain() }

    suspend fun getCaseById(id: Long): ReportCase? =
        dao.getCaseById(id)?.toDomain()

    suspend fun saveCase(reportCase: ReportCase): Long {
        val now = System.currentTimeMillis()
        val stamped = reportCase.copy(
            createdAtMillis = if (reportCase.id == 0L) now else reportCase.createdAtMillis,
            updatedAtMillis = now
        )
        return if (stamped.id == 0L) {
            dao.insert(ReportCaseEntity.fromDomain(stamped))
        } else {
            dao.update(ReportCaseEntity.fromDomain(stamped))
            stamped.id
        }
    }

    /**
     * Adds a case together with its files: [stagingDir] becomes the case's evidence folder. The case shows up in the
     * list only when both are in place. [build] makes the case for the folder its files are in.
     */
    suspend fun createCaseWithFiles(stagingDir: File, build: (dir: File) -> ReportCase): Long =
        // Not cancellable: a cancellation after the commit would look like a failure and delete the case's files
        withContext(NonCancellable) {
            var caseDir: File? = null
            try {
                database.withTransaction {
                    val id = saveCase(build(stagingDir))
                    val dir = evidenceDir(id)
                    // The id is new, so anything there was left by an attempt that never became a case
                    dir.deleteRecursively()
                    if (!stagingDir.renameTo(dir)) throw IOException("Unable to move the imported videos")
                    caseDir = dir
                    saveCase(build(dir).copy(id = id))
                }
            } catch (e: Exception) {
                caseDir?.deleteRecursively()
                throw e
            }
        }

    private fun evidenceDir(caseId: Long): File = File(appContext.filesDir, "evidence/case_$caseId")

    suspend fun deleteCase(reportCase: ReportCase) {
        // Not cancellable: leaving the app halfway must not keep a case in the list whose videos are gone
        withContext(NonCancellable + Dispatchers.IO) {
            dao.deleteById(reportCase.id)
            // Remove entire case evidence directory (cleans up re-exported clips, copied source & snapshots)
            val caseDir = evidenceDir(reportCase.id)
            if (caseDir.exists()) {
                runCatching { caseDir.deleteRecursively() }
            }
            if (reportCase.exportedVideoPath.isNotBlank()) {
                runCatching { File(reportCase.exportedVideoPath).delete() }
            }
            reportCase.extraVideoPaths.forEach { path ->
                runCatching { File(path).delete() }
            }
            reportCase.snapshotPaths.forEach { path ->
                runCatching { File(path).delete() }
            }
        }
    }
}
