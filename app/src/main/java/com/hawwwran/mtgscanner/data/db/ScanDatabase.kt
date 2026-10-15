package com.hawwwran.mtgscanner.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.finishOf
import com.hawwwran.mtgscanner.recognition.StarLine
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
    /** Scryfall has no Cardmarket price for etched foils. */
    val priceUsdEtched: Double? = null,
    /** [com.hawwwran.mtgscanner.recognition.Method] name. */
    val method: String = "",
    /** Whether the OCR'd title matched the resolved card; null when no title was read. */
    val nameAgrees: Boolean? = null,
    /** The matched printing's finishes as Scryfall lists them, comma-separated ("nonfoil,foil"). */
    val finishes: String = "",
    /**
     * Bottom lines read with the foil star (★) in frames of this card ([StarLine.joinAll]);
     * one counts while it is the matched printing's.
     */
    val starLines: String = "",
    /** The [Finish] the user picked on the detail screen; null until they pick one. */
    val finishByHand: String? = null,
) {
    // Evidence is stored rather than the result, so a corrected printing re-decides the finish.

    /** The printing's finishes; non-foil and foil when not known (scans from before they were stored). */
    val finishOptions: List<Finish>
        get() = finishes.split(',').mapNotNull { f -> Finish.entries.firstOrNull { it.scryfall == f } }
            .ifEmpty { listOf(Finish.NONFOIL, Finish.FOIL) }

    val starRead: Boolean get() = StarLine.parseAll(starLines).any { it.isOf(setCode, collectorNumber) }

    val finish: Finish get() = finishOf(finishOptions, Finish.entries.firstOrNull { it.name == finishByHand }, starRead)

    val pricesEur: Map<Finish, Double?> get() = mapOf(Finish.NONFOIL to priceEur, Finish.FOIL to priceEurFoil)
    val pricesUsd: Map<Finish, Double?> get() = mapOf(Finish.NONFOIL to priceUsd, Finish.FOIL to priceUsdFoil, Finish.ETCHED to priceUsdEtched)

    val priceEurOwned: Double? get() = pricesEur[finish]
    val priceUsdOwned: Double? get() = pricesUsd[finish]
}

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

    @Query("UPDATE scans SET finishByHand = :finish WHERE id = :id")
    suspend fun setFinishByHand(id: Long, finish: String)

    @Query("UPDATE scans SET starLines = :lines WHERE id = :id")
    suspend fun setStarLines(id: Long, lines: String)
}

@Database(entities = [ScanEntity::class], version = 2, exportSchema = false)
abstract class ScanDatabase : RoomDatabase() {
    abstract fun scans(): ScanDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scans ADD COLUMN priceUsdEtched REAL")
                db.execSQL("ALTER TABLE scans ADD COLUMN finishes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE scans ADD COLUMN starLines TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE scans ADD COLUMN finishByHand TEXT")
            }
        }
    }
}
