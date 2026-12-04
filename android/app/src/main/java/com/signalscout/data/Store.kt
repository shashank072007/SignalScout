package com.signalscout.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity
data class CachedRegion(
    @PrimaryKey val key: String, val body: String, val etag: String?,
    val checkedAt: Long, val bytes: Long,
)

@Entity
data class PendingSample(
    @PrimaryKey val id: String, val body: String, val createdAt: Long,
)

@Dao
interface ScoutDao {
    @Query("SELECT * FROM CachedRegion ORDER BY checkedAt DESC") fun watchRegions(): Flow<List<CachedRegion>>
    @Query("SELECT * FROM CachedRegion ORDER BY checkedAt DESC") suspend fun regions(): List<CachedRegion>
    @Query("SELECT * FROM CachedRegion WHERE `key` = :key") suspend fun region(key: String): CachedRegion?
    @Upsert suspend fun store(region: CachedRegion)
    @Query("DELETE FROM CachedRegion WHERE `key` IN (:keys)") suspend fun remove(keys: List<String>)
    @Query("DELETE FROM CachedRegion") suspend fun clearRegions()
    @Query("SELECT COUNT(*) FROM PendingSample") fun watchPending(): Flow<Int>
    @Query("SELECT * FROM PendingSample ORDER BY createdAt LIMIT 1") suspend fun next(): PendingSample?
    @Query("SELECT * FROM PendingSample ORDER BY createdAt LIMIT :limit") suspend fun nextBatch(limit: Int): List<PendingSample>
    @Query("DELETE FROM PendingSample WHERE createdAt < :before") suspend fun expire(before: Long)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun enqueue(sample: PendingSample)
    @Query("DELETE FROM PendingSample WHERE id = :id") suspend fun sent(id: String)
    @Query("DELETE FROM PendingSample WHERE id IN (:ids)") suspend fun sentBatch(ids: List<String>)
    @Query("DELETE FROM PendingSample") suspend fun clearPending()
}

@Database(entities = [CachedRegion::class, PendingSample::class], version = 1, exportSchema = false)
abstract class ScoutDb : RoomDatabase() {
    abstract fun dao(): ScoutDao
}

data class Preferences(
    val standby: Boolean = true, val auto: Boolean = true, val wifi: Boolean = true,
    val contribute: Boolean = false, val limitMb: Int = 10, val endpoint: String = "http://localhost:8000/",
)

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("scout", Context.MODE_PRIVATE)
    fun read() = Preferences(
        prefs.getBoolean("standby", true), prefs.getBoolean("auto", true),
        prefs.getBoolean("wifi", true), prefs.getBoolean("contribute", false),
        prefs.getInt("limit", 10), prefs.getString("endpoint", "http://localhost:8000/")!!,
    )

    fun write(value: Preferences) {
        prefs.edit().putBoolean("standby", value.standby).putBoolean("auto", value.auto)
            .putBoolean("wifi", value.wifi).putBoolean("contribute", value.contribute)
            .putInt("limit", value.limitMb).putString("endpoint", value.endpoint).apply()
    }
}
