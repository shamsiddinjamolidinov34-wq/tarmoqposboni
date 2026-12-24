package uz.tarmoqposboni.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "outages")
data class Outage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    /** null = davom etmoqda, -1 = noma'lum (kuzatuv to'xtatilgan). */
    val durationMs: Long?,
    val operator: String,
    val netType: String,
    val noNetwork: Boolean,
)

@Entity(tableName = "readings")
data class Reading(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val place: String,
    val at: Long,
    val dbm: Int?,
    val latencyMs: Int?,
    val downMbps: Double?,
    val wifi: Boolean,
)

@Entity(tableName = "tests")
data class TestResult(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val operator: String,
    val at: Long,
    val downMbps: Double,
    val upMbps: Double?,
    val latencyMs: Int?,
    val jitterMs: Int?,
    val dbm: Int?,
    val netType: String,
    /** Boshqa telefondan import qilingan bo'lsa, barqarorlik ma'lumoti ham o'sha yerdan. */
    val imported: Boolean = false,
    val monitoredSec: Long = 0,
    val outageSec: Long = 0,
    val outages: Int = 0,
)

@Entity(tableName = "day_stats", primaryKeys = ["day", "operator"])
data class DayStat(val day: Long, val operator: String, val monitoredSec: Long, val outageSec: Long, val outages: Int)

@Dao
interface AppDao {
    @Insert
    suspend fun insert(outage: Outage): Long

    @Insert
    suspend fun insert(reading: Reading)

    @Insert
    suspend fun insert(test: TestResult)

    @Query("UPDATE outages SET durationMs = :durationMs WHERE id = :id")
    suspend fun closeOutage(id: Long, durationMs: Long)

    @Query("UPDATE outages SET durationMs = -1 WHERE durationMs IS NULL")
    suspend fun closeDangling()

    @Query("SELECT * FROM outages ORDER BY startedAt DESC LIMIT 300")
    fun outages(): Flow<List<Outage>>

    @Query("SELECT * FROM readings ORDER BY at DESC LIMIT 500")
    fun readings(): Flow<List<Reading>>

    @Query("DELETE FROM readings WHERE place = :place")
    suspend fun deletePlace(place: String)

    @Query("SELECT * FROM tests ORDER BY at DESC LIMIT 200")
    fun tests(): Flow<List<TestResult>>

    @Query("SELECT * FROM day_stats WHERE day >= :since")
    fun dayStats(since: Long): Flow<List<DayStat>>

    @Query("SELECT * FROM day_stats WHERE day = :day AND operator = :operator")
    suspend fun dayStat(day: Long, operator: String): DayStat?

    @Upsert
    suspend fun upsert(stat: DayStat)

    @Transaction
    suspend fun addStats(day: Long, operator: String, monitoredSec: Long, outageSec: Long, count: Int) {
        val current = dayStat(day, operator) ?: DayStat(day, operator, 0, 0, 0)
        upsert(
            current.copy(
                monitoredSec = current.monitoredSec + monitoredSec,
                outageSec = current.outageSec + outageSec,
                outages = current.outages + count,
            ),
        )
    }
}

@Database(
    entities = [Outage::class, Reading::class, TestResult::class, DayStat::class],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AppDao
}
