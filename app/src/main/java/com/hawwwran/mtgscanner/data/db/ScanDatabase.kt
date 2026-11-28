package com.hawwwran.mtgscanner.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hawwwran.mtgscanner.data.DeckKind
import com.hawwwran.mtgscanner.data.PricedCopy
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

/**
 * A named group of scans: a deck or a binder ([kind], a [DeckKind] name). Deleting it deletes its
 * scans. [inTotal]: its price counts in the sum over all decks (not a deck of printed proxies).
 * [coverPath]: the user's photo of the deck (its box), next to the scans' photos; null for none.
 * [format]: the [com.hawwwran.mtgscanner.data.Format] key it is checked against, null for none;
 * [formatProblems] what the deck screen found then (at [formatCheckedAt]; [FORMAT_UNKNOWN]: no
 * problem, but not every card could be checked), shown in the decks list; null before a check.
 */
@Entity(tableName = "decks")
data class DeckEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "1") val inTotal: Boolean = true,
    val coverPath: String? = null,
    @ColumnInfo(defaultValue = "DECK") val kind: String = DeckKind.DECK.name,
    val format: String? = null,
    val formatProblems: Int? = null,
    val formatCheckedAt: Long? = null,
) {
    val deckKind: DeckKind get() = DeckKind.of(kind)

    /** A deck has parts; a binder's cards are all main. */
    val hasParts: Boolean get() = deckKind == DeckKind.DECK
}

/** [DeckEntity.formatProblems] of a deck with no problem found but cards not checked. */
const val FORMAT_UNKNOWN = -1

/**
 * One recognised card: the user's photo, what Scryfall matched, and how. Each scan is one
 * physical card, so scanning the same card again makes another scan; in a binder one scan can
 * stand for the [copies] in a pocket.
 */
@Entity(
    tableName = "scans",
    foreignKeys = [ForeignKey(entity = DeckEntity::class, parentColumns = ["id"], childColumns = ["deckId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deckId")],
)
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
    override val setCode: String = "",
    val setName: String = "",
    override val collectorNumber: String = "",
    val lang: String = "",
    val rarity: String = "",
    val imageUrl: String? = null,
    override val priceEur: Double? = null,
    override val priceEurFoil: Double? = null,
    override val priceUsd: Double? = null,
    override val priceUsdFoil: Double? = null,
    override val priceUsdEtched: Double? = null,
    override val pricesAt: Long = 0,
    /** [com.hawwwran.mtgscanner.recognition.Method] name. */
    val method: String = "",
    /** Whether the OCR'd title matched the resolved card; null when no title was read. */
    val nameAgrees: Boolean? = null,
    override val finishes: String = "",
    override val starLines: String = "",
    override val finishByHand: String? = null,
    /** The deck it was scanned into; null = Unsorted. */
    val deckId: Long? = null,
    /**
     * Scryfall's color identity in WUBRG order ("WG"; "" = colorless). Null for scans made
     * before it was stored, until the backfill fills it in.
     */
    val colorIdentity: String? = null,
    /** [com.hawwwran.mtgscanner.data.Board] name: commander, main deck, sideboard or maybe. */
    @ColumnInfo(defaultValue = "MAIN") val board: String = "MAIN",
    /**
     * The language of the printing whose data (id, prices) the scan keeps: English whenever
     * Scryfall has the printing in English, while [lang] is the physical card's (see
     * [com.hawwwran.mtgscanner.data.Localized]).
     */
    @ColumnInfo(defaultValue = "en") val printingLang: String = "en",
    @ColumnInfo(defaultValue = "1") override val copies: Int = 1,
    @ColumnInfo(defaultValue = "1") override val inTotal: Boolean = true,
) : PricedCopy {
    /** A card added by name has none ([photoPath] empty). */
    val hasPhoto: Boolean get() = photoPath.isNotEmpty()

    /** Scryfall's bigger image of the same card (672x936). */
    val largeImageUrl: String? get() = imageUrl?.replace("/normal/", "/large/")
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

    /** [deckId] null = Unsorted. */
    @Query("SELECT * FROM scans WHERE deckId IS :deckId ORDER BY createdAt DESC")
    fun observeInDeck(deckId: Long?): Flow<List<ScanEntity>>

    @Query("SELECT * FROM scans ORDER BY createdAt")
    suspend fun all(): List<ScanEntity>

    @Query("DELETE FROM scans")
    suspend fun deleteAll()

    /** Cards, copies included. */
    @Query("SELECT COALESCE(SUM(copies), 0) FROM scans WHERE deckId IS :deckId")
    fun observeCountInDeck(deckId: Long?): Flow<Int>

    /** The deck's [limit] newest scans, newest first. */
    @Query("SELECT * FROM scans WHERE deckId IS :deckId ORDER BY createdAt DESC LIMIT :limit")
    fun observeNewestInDeck(deckId: Long?, limit: Int): Flow<List<ScanEntity>>

    @Query(
        "SELECT deckId, name, board, copies, colorIdentity, pricesAt, setCode, collectorNumber, priceEur, priceEurFoil, priceUsd, " +
            "priceUsdFoil, priceUsdEtched, finishes, starLines, finishByHand, inTotal, scryfallId, createdAt FROM scans",
    )
    fun observeDeckCards(): Flow<List<DeckCard>>

    @Query("DELETE FROM scans WHERE deckId IS NULL")
    suspend fun deleteUnsorted()

    /** [deckId] null = Unsorted. */
    @Query("SELECT photoPath FROM scans WHERE deckId IS :deckId")
    suspend fun photosInDeck(deckId: Long?): List<String>

    @Query("SELECT photoPath FROM scans")
    suspend fun photoPaths(): List<String>

    /**
     * Unsorted and binders have no parts: a card moved there is main. A commander is one only in
     * its own deck: moved to another, it is main there.
     */
    @Query(
        "UPDATE scans SET deckId = :deckId, board = CASE WHEN :deckId IS NULL THEN 'MAIN' " +
            "WHEN (SELECT kind FROM decks WHERE id = :deckId) = 'BINDER' THEN 'MAIN' " +
            "WHEN board = 'COMMANDER' AND deckId IS NOT :deckId THEN 'MAIN' ELSE board END WHERE id = :id",
    )
    suspend fun moveToDeck(id: Long, deckId: Long?)

    @Query("UPDATE scans SET board = 'MAIN' WHERE deckId = :deckId")
    suspend fun allToMain(deckId: Long)

    /** The cards in decks (not binders: no parts there) with their set and part. */
    @Query("SELECT id, setCode, board FROM scans WHERE deckId IN (SELECT id FROM decks WHERE kind = 'DECK')")
    suspend fun partsInDecks(): List<ScanPart>

    @Query("SELECT COALESCE(SUM(copies), 0) FROM scans WHERE deckId = :deckId AND board != 'MAIN'")
    suspend fun countInParts(deckId: Long): Int

    @Query("UPDATE scans SET board = :board WHERE id = :id")
    suspend fun setBoard(id: Long, board: String)

    /** A flip, not a value: two quick taps on the switch cancel out instead of both setting what the first saw. */
    @Query("UPDATE scans SET inTotal = NOT inTotal WHERE id = :id")
    suspend fun flipInTotal(id: Long)

    /** Relative, so quick taps add up instead of each setting the count it saw. */
    @Query("UPDATE scans SET copies = MAX(1, MIN(:max, copies + :delta)) WHERE id = :id")
    suspend fun addCopies(id: Long, delta: Int, max: Int)

    @Query("UPDATE scans SET photoPath = :photoPath WHERE id = :id")
    suspend fun setPhoto(id: Long, photoPath: String)

    /** The prices of these printings' scans (at most 999: SQLite's argument limit on older versions). */
    @Query("SELECT id, scryfallId, pricesAt, priceEur, priceEurFoil, priceUsd, priceUsdFoil, priceUsdEtched FROM scans WHERE scryfallId IN (:printings)")
    suspend fun pricesOf(printings: List<String>): List<ScanPrices>

    @Query(
        "UPDATE scans SET priceEur = :eur, priceEurFoil = :eurFoil, priceUsd = :usd, priceUsdFoil = :usdFoil, " +
            "priceUsdEtched = :usdEtched, pricesAt = :at WHERE id = :id",
    )
    suspend fun setPricesOf(id: Long, eur: Double?, eurFoil: Double?, usd: Double?, usdFoil: Double?, usdEtched: Double?, at: Long)

    /** Prices belong to the printing: every scan of it gets them. [keepUsdFoil] leaves the stored foil price. */
    @Query(
        "UPDATE scans SET priceEur = :eur, priceEurFoil = :eurFoil, priceUsd = :usd, " +
            "priceUsdFoil = CASE WHEN :keepUsdFoil THEN priceUsdFoil ELSE :usdFoil END, " +
            "priceUsdEtched = :usdEtched, pricesAt = :at WHERE scryfallId = :scryfallId",
    )
    suspend fun setPrices(
        scryfallId: String, eur: Double?, eurFoil: Double?, usd: Double?, usdFoil: Double?, keepUsdFoil: Boolean, usdEtched: Double?, at: Long,
    )

    /**
     * The TCGplayer foil price the printing's scans hold (a refresh that couldn't read one keeps
     * it): the newest card's, as copies can hold different ones until a refresh.
     */
    @Query("SELECT priceUsdFoil FROM scans WHERE scryfallId = :scryfallId AND priceUsdFoil IS NOT NULL ORDER BY createdAt DESC LIMIT 1")
    suspend fun usdFoilOf(scryfallId: String): Double?

    /** A foil sold apart (TcgplayerFoils): its price, read now or the copies' kept one, on every scan of the printing. */
    @Query("UPDATE scans SET priceUsdFoil = :price WHERE scryfallId = :scryfallId")
    suspend fun setUsdFoil(scryfallId: String, price: Double)

    @Query("SELECT DISTINCT scryfallId FROM scans WHERE colorIdentity IS NULL")
    suspend fun scryfallIdsWithoutColorIdentity(): List<String>

    @Query("UPDATE scans SET colorIdentity = :identity WHERE scryfallId = :scryfallId AND colorIdentity IS NULL")
    suspend fun setColorIdentity(scryfallId: String, identity: String)
}

/** A scan in a deck as its tokens are sorted: its set and part. */
data class ScanPart(val id: Long, val setCode: String, val board: String)

/** A scan's prices and their printing, as copies of a printing are brought to its newest. */
data class ScanPrices(
    val id: Long,
    val scryfallId: String,
    val pricesAt: Long,
    val priceEur: Double?,
    val priceEurFoil: Double?,
    val priceUsd: Double?,
    val priceUsdFoil: Double?,
    val priceUsdEtched: Double?,
)

/** A scan as the deck list and the value history need it: without the photo and OCR text they don't use. */
data class DeckCard(
    val deckId: Long?,
    val name: String,
    val board: String,
    override val copies: Int,
    val colorIdentity: String?,
    override val pricesAt: Long,
    override val setCode: String,
    override val collectorNumber: String,
    override val priceEur: Double?,
    override val priceEurFoil: Double?,
    override val priceUsd: Double?,
    override val priceUsdFoil: Double?,
    override val priceUsdEtched: Double?,
    override val finishes: String,
    override val starLines: String,
    override val finishByHand: String?,
    override val inTotal: Boolean,
    val scryfallId: String,
    val createdAt: Long,
) : PricedCopy

/**
 * A deleted scan, kept until restored, emptied or [com.hawwwran.mtgscanner.data.TRASH_DAYS] days old: [scanId] its id (given back on
 * restore), [data] its other columns as a backup's JSON, [deckId] the deck it was in (no foreign
 * key: the deck may go meanwhile), [photoPath] its photo, which stays on disk meanwhile.
 */
@Entity(tableName = "trash")
data class TrashEntity(
    @PrimaryKey val scanId: Long,
    val deletedAt: Long,
    val deckId: Long?,
    val photoPath: String,
    val data: String,
)

@Dao
interface TrashDao {
    @Insert
    suspend fun insert(entry: TrashEntity)

    @Query("SELECT * FROM trash WHERE scanId = :scanId")
    suspend fun get(scanId: Long): TrashEntity?

    @Query("DELETE FROM trash WHERE scanId = :scanId")
    suspend fun delete(scanId: Long)

    @Query("SELECT * FROM trash ORDER BY deletedAt DESC")
    fun observeAll(): Flow<List<TrashEntity>>

    @Query("SELECT * FROM trash WHERE deletedAt < :before")
    suspend fun olderThan(before: Long): List<TrashEntity>

    @Query("SELECT photoPath FROM trash")
    suspend fun photoPaths(): List<String>
}

@Dao
interface DeckDao {
    @Insert
    suspend fun insert(deck: DeckEntity): Long

    @Query("UPDATE decks SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE decks SET inTotal = :inTotal WHERE id = :id")
    suspend fun setInTotal(id: Long, inTotal: Boolean)

    @Query("UPDATE decks SET kind = :kind WHERE id = :id")
    suspend fun setKind(id: Long, kind: String)

    @Query("UPDATE decks SET coverPath = :coverPath WHERE id = :id")
    suspend fun setCover(id: Long, coverPath: String?)

    /** The last check's result goes with the old format. */
    @Query("UPDATE decks SET format = :format, formatProblems = NULL, formatCheckedAt = NULL WHERE id = :id")
    suspend fun setFormat(id: Long, format: String?)

    /** Only for the format checked: one picked meanwhile keeps its own (none yet). */
    @Query("UPDATE decks SET formatProblems = :problems, formatCheckedAt = :at WHERE id = :id AND format = :format")
    suspend fun setFormatCheck(id: Long, format: String, problems: Int, at: Long)

    @Query("SELECT coverPath FROM decks WHERE coverPath IS NOT NULL")
    suspend fun coverPaths(): List<String>

    @Query("DELETE FROM decks WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM decks ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DeckEntity>>

    @Query("SELECT * FROM decks WHERE id = :id")
    fun observe(id: Long): Flow<DeckEntity?>

    @Query("SELECT * FROM decks WHERE id = :id")
    suspend fun get(id: Long): DeckEntity?

    @Query("SELECT * FROM decks ORDER BY createdAt")
    suspend fun all(): List<DeckEntity>

    @Query("DELETE FROM decks")
    suspend fun deleteAll()
}

/**
 * A card's deck rules as Scryfall last gave them to the app (a refresh, an add), kept by name
 * like the bundled card database's `cards` table, and taking its place when newer
 * ([com.hawwwran.mtgscanner.data.CardRulesRepository]). [legalities]: "format:letter" pairs, the
 * letters the card database uses.
 */
@Entity(tableName = "card_rules")
data class CardRulesEntity(
    @PrimaryKey val name: String,
    val legalities: String,
    val typeLine: String,
    val oracleText: String,
    val fetchedAt: Long,
)

@Dao
interface CardRulesDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(rules: List<CardRulesEntity>)

    @Query("SELECT * FROM card_rules WHERE name IN (:names)")
    suspend fun get(names: List<String>): List<CardRulesEntity>
}

/**
 * A printing's prices as the app got them from Scryfall at [at] (epoch ms), in the scans' price
 * columns' terms; null where Scryfall had none. One row per printing and local [day] ([dayOf]):
 * Scryfall's prices change once a day, and the day's newest retrieval is its row, whole
 * ([com.hawwwran.mtgscanner.data.merged]). Local, as the charts read the end of each
 * local day: a retrieval after midnight mustn't replace the one the day before ended with. Kept
 * by printing, not by scan: deleting a card or a deck leaves its printing's history.
 */
@Entity(tableName = "price_history", primaryKeys = ["scryfallId", "day"])
data class PricePoint(
    val scryfallId: String,
    val day: Long,
    val at: Long,
    val eur: Double?,
    val eurFoil: Double?,
    val usd: Double?,
    val usdFoil: Double?,
    val usdEtched: Double?,
)

/** The day [PricePoint.day] files a retrieval at [at] under: its date in [zone], as an epoch day. */
fun dayOf(at: Long, zone: ZoneId = ZoneId.systemDefault()): Long = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()

@Dao
interface PriceHistoryDao {
    /** At most 999 printings and days together (SQLite's argument limit on older versions). */
    @Query("SELECT * FROM price_history WHERE scryfallId IN (:printings) AND day IN (:days)")
    suspend fun onDays(printings: List<String>, days: List<Long>): List<PricePoint>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(points: List<PricePoint>)
}

@Database(entities = [ScanEntity::class, DeckEntity::class, TrashEntity::class, CardRulesEntity::class, PricePoint::class], version = 13)
abstract class ScanDatabase : RoomDatabase() {
    abstract fun scans(): ScanDao

    abstract fun decks(): DeckDao

    abstract fun trash(): TrashDao

    abstract fun cardRules(): CardRulesDao

    abstract fun priceHistory(): PriceHistoryDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scans ADD COLUMN priceUsdEtched REAL")
                db.execSQL("ALTER TABLE scans ADD COLUMN finishes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE scans ADD COLUMN starLines TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE scans ADD COLUMN finishByHand TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `decks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
                // A column added with REFERENCES is a foreign key like one in CREATE TABLE.
                db.execSQL("ALTER TABLE scans ADD COLUMN deckId INTEGER REFERENCES decks(id) ON UPDATE NO ACTION ON DELETE CASCADE")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_scans_deckId` ON `scans` (`deckId`)")
                db.execSQL("ALTER TABLE scans ADD COLUMN colorIdentity TEXT")
                // Prices were fetched while scanning.
                db.execSQL("ALTER TABLE scans ADD COLUMN pricesAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE scans SET pricesAt = createdAt")
            }
        }

        /** Recently deleted cards. The SQL is Room's own (schemas/5.json). */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `trash` (`scanId` INTEGER NOT NULL, `deletedAt` INTEGER NOT NULL, `deckId` INTEGER, " +
                        "`photoPath` TEXT NOT NULL, `data` TEXT NOT NULL, PRIMARY KEY(`scanId`))",
                )
            }
        }

        /** Decks left out of the sum over all decks; every deck so far counts. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE decks ADD COLUMN inTotal INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** The stored printing's language; until now a scan's data was in the card's own language. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scans ADD COLUMN printingLang TEXT NOT NULL DEFAULT 'en'")
                db.execSQL("UPDATE scans SET printingLang = lang")
            }
        }

        /** Deck covers; no deck has one yet. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE decks ADD COLUMN coverPath TEXT")
            }
        }

        /** Binders; every deck so far is a deck. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE decks ADD COLUMN kind TEXT NOT NULL DEFAULT 'DECK'")
            }
        }

        /** Copies in a binder pocket; every scan so far is one card. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scans ADD COLUMN copies INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** Deck formats (none so far) and the card rules Scryfall gives; the SQL is Room's own (schemas/11.json). */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE decks ADD COLUMN format TEXT")
                db.execSQL("ALTER TABLE decks ADD COLUMN formatProblems INTEGER")
                db.execSQL("ALTER TABLE decks ADD COLUMN formatCheckedAt INTEGER")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `card_rules` (`name` TEXT NOT NULL, `legalities` TEXT NOT NULL, `typeLine` TEXT NOT NULL, " +
                        "`oracleText` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`name`))",
                )
            }
        }

        /** Cards left out of the price sums; every card so far counts. */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scans ADD COLUMN inTotal INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * Price history; the SQL creating it is Room's own (schemas/13.json). It starts with what
         * the scans hold: each scan's prices as fetched at its pricesAt (scans of one printing
         * added on different days keep different ones), the newest of a local day ([dayOf]: the
         * date in the device's zone, as an epoch day) per printing, as recording keeps it.
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `price_history` (`scryfallId` TEXT NOT NULL, `day` INTEGER NOT NULL, `at` INTEGER NOT NULL, " +
                        "`eur` REAL, `eurFoil` REAL, `usd` REAL, `usdFoil` REAL, `usdEtched` REAL, PRIMARY KEY(`scryfallId`, `day`))",
                )
                // Inserted oldest first, so a day's newest replaces the others; of scans with the same
                // retrieval (a cached card) the one with the most prices. Times a clock got wrong
                // stay out, as pricePoint keeps them out: before HISTORY_BEGINS (1970), or over an
                // hour after now (a clock that was ahead).
                db.execSQL(
                    "INSERT OR REPLACE INTO price_history (scryfallId, day, at, eur, eurFoil, usd, usdFoil, usdEtched) " +
                        "SELECT scryfallId, CAST(julianday(date(pricesAt / 1000, 'unixepoch', 'localtime')) - 2440587.5 AS INTEGER), pricesAt, " +
                        "priceEur, priceEurFoil, priceUsd, priceUsdFoil, priceUsdEtched FROM scans " +
                        "WHERE scryfallId != '' AND pricesAt >= 1790812800000 AND pricesAt <= strftime('%s', 'now') * 1000 + 3600000 " +
                        "AND COALESCE(priceEur, priceEurFoil, priceUsd, priceUsdFoil, priceUsdEtched) IS NOT NULL " +
                        "ORDER BY pricesAt, (priceEur IS NOT NULL) + (priceEurFoil IS NOT NULL) + (priceUsd IS NOT NULL) + " +
                        "(priceUsdFoil IS NOT NULL) + (priceUsdEtched IS NOT NULL)",
                )
                // What the others of that retrieval hold fills its gaps, as recording does.
                db.execSQL(
                    "UPDATE price_history SET " +
                        "eur = COALESCE(eur, (SELECT MAX(priceEur) FROM scans s WHERE s.scryfallId = price_history.scryfallId AND s.pricesAt = price_history.at)), " +
                        "eurFoil = COALESCE(eurFoil, (SELECT MAX(priceEurFoil) FROM scans s WHERE s.scryfallId = price_history.scryfallId AND s.pricesAt = price_history.at)), " +
                        "usd = COALESCE(usd, (SELECT MAX(priceUsd) FROM scans s WHERE s.scryfallId = price_history.scryfallId AND s.pricesAt = price_history.at)), " +
                        "usdFoil = COALESCE(usdFoil, (SELECT MAX(priceUsdFoil) FROM scans s WHERE s.scryfallId = price_history.scryfallId AND s.pricesAt = price_history.at)), " +
                        "usdEtched = COALESCE(usdEtched, (SELECT MAX(priceUsdEtched) FROM scans s WHERE s.scryfallId = price_history.scryfallId AND s.pricesAt = price_history.at))",
                )
            }
        }

        /** Deck parts; every card so far is in the main deck. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scans ADD COLUMN board TEXT NOT NULL DEFAULT 'MAIN'")
            }
        }
    }
}
