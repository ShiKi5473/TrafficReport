package tw.taichung.trafficreport.data.repository

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.data.local.ReportCaseDao
import tw.taichung.trafficreport.data.local.ReportCaseEntity
import tw.taichung.trafficreport.data.model.ReportCase
import java.io.File

class ReportRepository(
    private val dao: ReportCaseDao,
    private val appContext: Context
) {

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

    suspend fun deleteCase(reportCase: ReportCase) {
        withContext(Dispatchers.IO) {
            // Remove entire case evidence directory (cleans up re-exported clips, copied source & snapshots)
            val caseDir = File(appContext.filesDir, "evidence/case_${reportCase.id}")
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
        dao.deleteById(reportCase.id)
    }
}
