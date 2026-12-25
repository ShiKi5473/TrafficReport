package tw.taichung.trafficreport.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ReportCaseDao {
    @Query("SELECT * FROM report_cases ORDER BY updatedAtMillis DESC")
    fun observeAllCases(): Flow<List<ReportCaseEntity>>

    @Query("SELECT * FROM report_cases WHERE id = :id LIMIT 1")
    suspend fun getCaseById(id: Long): ReportCaseEntity?

    @Query("SELECT * FROM report_cases WHERE id = :id LIMIT 1")
    fun observeCaseById(id: Long): Flow<ReportCaseEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ReportCaseEntity): Long

    @Update
    suspend fun update(entity: ReportCaseEntity)

    @Query("DELETE FROM report_cases WHERE id = :id")
    suspend fun deleteById(id: Long)
}
