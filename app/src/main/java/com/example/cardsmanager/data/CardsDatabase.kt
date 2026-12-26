package com.example.cardsmanager.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import java.util.UUID

@Database(
    entities = [
        CategoryEntity::class,
        CardEntity::class,
        BackupImportReceiptEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class CardsDatabase : RoomDatabase() {

    abstract fun cardsDao(): CardsDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val categoryCountBefore = db.query("SELECT COUNT(*) FROM categories").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getInt(0)
                }
                val cardCountBefore = db.query("SELECT COUNT(*) FROM cards").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getInt(0)
                }

                db.execSQL("ALTER TABLE categories ADD COLUMN stableId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cards ADD COLUMN stableId TEXT NOT NULL DEFAULT ''")

                val categoryIds = mutableListOf<Long>()
                db.query("SELECT id FROM categories").use { cursor ->
                    while (cursor.moveToNext()) categoryIds += cursor.getLong(0)
                }
                categoryIds.forEach { id ->
                    db.execSQL(
                        "UPDATE categories SET stableId = ? WHERE id = ?",
                        arrayOf(UUID.randomUUID().toString().lowercase(), id)
                    )
                }

                val cardIds = mutableListOf<Long>()
                db.query("SELECT id FROM cards").use { cursor ->
                    while (cursor.moveToNext()) cardIds += cursor.getLong(0)
                }
                cardIds.forEach { id ->
                    db.execSQL(
                        "UPDATE cards SET stableId = ? WHERE id = ?",
                        arrayOf(UUID.randomUUID().toString().lowercase(), id)
                    )
                }

                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_categories_stableId ON categories(stableId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_cards_stableId ON cards(stableId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS backup_import_receipts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, fingerprint TEXT NOT NULL, importedAt INTEGER NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_backup_import_receipts_fingerprint ON backup_import_receipts(fingerprint)")

                val categoryCountAfter = db.query("SELECT COUNT(*) FROM categories").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getInt(0)
                }
                val cardCountAfter = db.query("SELECT COUNT(*) FROM cards").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getInt(0)
                }
                check(categoryCountBefore == categoryCountAfter) { "Category rows changed during migration" }
                check(cardCountBefore == cardCountAfter) { "Card rows changed during migration" }

                val invalidStableIds = db.query(
                    "SELECT (SELECT COUNT(*) FROM categories WHERE stableId = '') + " +
                        "(SELECT COUNT(*) FROM cards WHERE stableId = '')"
                ).use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getInt(0)
                }
                check(invalidStableIds == 0) { "Stable ID migration produced empty IDs" }

                db.query("PRAGMA foreign_key_check").use { cursor ->
                    check(!cursor.moveToFirst()) { "Foreign key violation after stable ID migration" }
                }
            }
        }

        @Volatile
        private var INSTANCE: CardsDatabase? = null

        fun getDatabase(context: Context, scope: CoroutineScope): CardsDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    CardsDatabase::class.java,
                    "hotspot_cards.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .addCallback(CardsDatabaseCallback())
                    .build()
                INSTANCE = instance
                instance
            }
        }

        private class CardsDatabaseCallback : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                val now = System.currentTimeMillis()

                // Prepopulate 4 default hotspot categories atomically in the DB creation transaction.
                insertDefaultCategory(db, "الدور الثالث - 5 جيجا", -14327061, 1, now)
                insertDefaultCategory(db, "الدور الثالث - 10 جيجا", -15887208, 2, now)
                insertDefaultCategory(db, "الدور الخامس - 5 جيجا", -2525146, 3, now)
                insertDefaultCategory(db, "الدور الخامس - 10 جيجا", -8635923, 4, now)

                // Never seed demo credentials into a real inventory database.
            }

            private fun insertDefaultCategory(
                db: SupportSQLiteDatabase,
                name: String,
                colorArgb: Int,
                sortOrder: Int,
                createdAt: Long
            ) {
                db.execSQL(
                    "INSERT INTO categories (name, colorArgb, sortOrder, createdAt, stableId) VALUES (?, ?, ?, ?, ?)",
                    arrayOf(name, colorArgb, sortOrder, createdAt, UUID.randomUUID().toString().lowercase())
                )
            }
        }
    }
}
