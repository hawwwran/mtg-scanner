package com.hawwwran.mtgscanner.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** One recognised card: the user's photo, what Scryfall matched, and how. */
@Entity(tableName = "scans")
data class ScanEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    /** `CAMERA` or `GALLERY`. */
    val source: String,
    val photoPath: String,
    /** Raw OCR lines, kept to diagnose wrong matches. */
    val ocrText: String,
    val scryfallId: String = "",
    val name: String = "",
    val setCode: String = "",
    val setName: String = "",
    val collectorNumber: String = "",
    val lang: String = "",
    val rarity: String = "",
    val imageUrl: String? = null,
    val priceEur: Double? = null,
    val priceEurFoil: Double? = null,
    val priceUsd: Double? = null,
    val priceUsdFoil: Double? = null,
    /** [com.hawwwran.mtgscanner.recognition.Method] name. */
    val method: String = "",
    /** Whether the OCR'd title matched the resolved card; null when no title was read. */
    val nameAgrees: Boolean? = null,
)

@Dao
interface ScanDao {
    @Insert
    suspend fun insert(scan: ScanEntity): Long

    @Update
    suspend fun update(scan: ScanEntity)

    @Query("SELECT * FROM scans ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ScanEntity>>

    @Query("SELECT * FROM scans WHERE id = :id")
    fun observe(id: Long): Flow<ScanEntity?>

    @Query("SELECT * FROM scans WHERE id = :id")
    suspend fun get(id: Long): ScanEntity?

    @Query("DELETE FROM scans WHERE id = :id")
    suspend fun delete(id: Long)
}

@Database(entities = [ScanEntity::class], version = 1, exportSchema = false)
abstract class ScanDatabase : RoomDatabase() {
    abstract fun scans(): ScanDao
}
