package com.example.cardsmanager.data

import android.content.Context
import android.database.Cursor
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
    version = 3,
    exportSchema = true
)
abstract class CardsDatabase : RoomDatabase() {

    abstract fun cardsDao(): CardsDao

    companion object {
        private data class LegacyCardRow(
            val id: Long,
            val categoryId: Long,
            val name: String,
            val plaintextPassword: String,
            val plan: String,
            val status: String,
            val issuedAt: Long?,
            val createdAt: Long,
            val stableId: String
        )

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

                // Assign stable UUIDs in bounded keyset batches. Close each cursor
                // before issuing UPDATE statements so large legacy inventories do not
                // require loading every row ID into memory during the migration.
                fun assignStableIds(tableName: String) {
                    require(tableName == "categories" || tableName == "cards")
                    var lastId = Long.MIN_VALUE
                    while (true) {
                        val ids = mutableListOf<Long>()
                        db.query(
                            "SELECT id FROM $tableName WHERE id > ? ORDER BY id ASC LIMIT 256",
                            arrayOf(lastId)
                        ).use { cursor ->
                            while (cursor.moveToNext()) ids += cursor.getLong(0)
                        }
                        if (ids.isEmpty()) break

                        for (id in ids) {
                            db.execSQL(
                                "UPDATE $tableName SET stableId = ? WHERE id = ?",
                                arrayOf(UUID.randomUUID().toString().lowercase(), id)
                            )
                        }
                        lastId = ids.last()
                    }
                }
                assignStableIds("categories")
                assignStableIds("cards")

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

        /**
         * Encrypts every existing plaintext card password and rebuilds only the
         * cards table. Room executes migrations transactionally; any encryption,
         * copy, or validation failure must roll the complete migration back.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Zero deleted SQLite content before dropping the legacy plaintext table.
                db.execSQL("PRAGMA secure_delete = ON")
                val countBefore = db.query("SELECT COUNT(*) FROM cards").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getLong(0)
                }

                db.execSQL(
                    "CREATE TABLE cards_encrypted (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "categoryId INTEGER NOT NULL, " +
                        "name TEXT NOT NULL COLLATE NOCASE, " +
                        "password BLOB NOT NULL, " +
                        "plan TEXT NOT NULL, " +
                        "status TEXT NOT NULL, " +
                        "issuedAt INTEGER, " +
                        "createdAt INTEGER NOT NULL, " +
                        "stableId TEXT NOT NULL DEFAULT '', " +
                        "FOREIGN KEY(categoryId) REFERENCES categories(id) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)"
                )

                // Keyset batches keep memory bounded and close each read cursor before writes.
                var lastId = Long.MIN_VALUE
                while (true) {
                    val batch = mutableListOf<LegacyCardRow>()
                    db.query(
                        "SELECT id, categoryId, name, password, plan, status, issuedAt, createdAt, stableId " +
                            "FROM cards WHERE id > ? ORDER BY id ASC LIMIT 256",
                        arrayOf(lastId)
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            check(cursor.getType(3) == Cursor.FIELD_TYPE_STRING) {
                                "Unexpected non-text password in pre-encryption Room database"
                            }
                            batch += LegacyCardRow(
                                id = cursor.getLong(0),
                                categoryId = cursor.getLong(1),
                                name = cursor.getString(2),
                                plaintextPassword = cursor.getString(3),
                                plan = cursor.getString(4),
                                status = cursor.getString(5),
                                issuedAt = if (cursor.isNull(6)) null else cursor.getLong(6),
                                createdAt = cursor.getLong(7),
                                stableId = cursor.getString(8)
                            )
                        }
                    }
                    if (batch.isEmpty()) break

                    for (row in batch) {
                        val encryptedPassword = CardPasswordCrypto.encrypt(row.plaintextPassword, row.stableId)
                        val verifiedPassword = CardPasswordCrypto.decrypt(encryptedPassword)
                        check(
                            verifiedPassword.cardStableId == row.stableId &&
                                verifiedPassword.plaintext == row.plaintextPassword
                        ) { "Card password verification failed during migration" }
                        db.execSQL(
                            "INSERT INTO cards_encrypted " +
                                "(id, categoryId, name, password, plan, status, issuedAt, createdAt, stableId) " +
                                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            arrayOf(
                                row.id,
                                row.categoryId,
                                row.name,
                                encryptedPassword,
                                row.plan,
                                row.status,
                                row.issuedAt,
                                row.createdAt,
                                row.stableId
                            )
                        )
                    }
                    lastId = batch.last().id
                }

                val encryptedCount = db.query("SELECT COUNT(*) FROM cards_encrypted").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getLong(0)
                }
                check(countBefore == encryptedCount) {
                    "Card count changed while encrypting existing inventory"
                }

                db.execSQL("DROP TABLE cards")
                db.execSQL("ALTER TABLE cards_encrypted RENAME TO cards")
                db.execSQL("CREATE UNIQUE INDEX index_cards_stableId ON cards(stableId)")
                db.execSQL("CREATE UNIQUE INDEX index_cards_categoryId_name ON cards(categoryId, name)")
                db.execSQL("CREATE INDEX index_cards_categoryId_status ON cards(categoryId, status)")
                db.execSQL("CREATE INDEX index_cards_issuedAt ON cards(issuedAt)")

                val countAfter = db.query("SELECT COUNT(*) FROM cards").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getLong(0)
                }
                check(countBefore == countAfter) {
                    "Card count changed after encrypted table replacement"
                }

                db.query("SELECT stableId, password FROM cards").use { cursor ->
                    while (cursor.moveToNext()) {
                        check(cursor.getType(1) == Cursor.FIELD_TYPE_BLOB) {
                            "A card password remained outside encrypted BLOB storage"
                        }
                        val decoded = CardPasswordCrypto.decrypt(cursor.getBlob(1))
                        check(decoded.cardStableId == cursor.getString(0)) {
                            "Encrypted card password is bound to a different stable UUID"
                        }
                    }
                }

                db.query("PRAGMA foreign_key_check").use { cursor ->
                    check(!cursor.moveToFirst()) {
                        "Foreign key violation after card-password encryption migration"
                    }
                }
            }
        }

        internal fun securityCallback(context: Context, databaseName: String): RoomDatabase.Callback =
            CardsDatabaseCallback(context.applicationContext, databaseName)

        @Volatile
        private var INSTANCE: CardsDatabase? = null

        fun getDatabase(context: Context, scope: CoroutineScope): CardsDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    CardsDatabase::class.java,
                    "hotspot_cards.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .addCallback(securityCallback(context, "hotspot_cards.db"))
                    .build()
                INSTANCE = instance
                instance
            }
        }

        private class CardsDatabaseCallback(
            private val context: Context,
            databaseName: String
        ) : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                // Keep future deletes from leaving credential bytes in SQLite free pages.
                db.execSQL("PRAGMA secure_delete = ON")

                val preferences = context.getSharedPreferences(
                    "netcards_db_security_state",
                    Context.MODE_PRIVATE
                )
                val cleanupKey = "room_v3_plaintext_cleanup_complete:$databaseName"
                if (!preferences.getBoolean(cleanupKey, false)) {
                    // Run even when the live card count is zero: deleted legacy rows may
                    // still exist in free pages or old WAL frames.
                    db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                        check(cursor.moveToFirst() && cursor.getInt(0) == 0) {
                            "Could not safely checkpoint the database after password migration"
                        }
                    }
                    db.execSQL("VACUUM")
                    preferences.edit().putBoolean(cleanupKey, true).commit()
                }
            }

            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                // A brand-new database contains no legacy plaintext pages to clean.
                // Mark it complete so onOpen does not run an unnecessary checkpoint/VACUUM.
                val cleanupKey = "room_v3_plaintext_cleanup_complete:$databaseName"
                val preferences = context.getSharedPreferences(
                    "netcards_db_security_state",
                    Context.MODE_PRIVATE
                )
                preferences.edit().putBoolean(cleanupKey, true).apply()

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
