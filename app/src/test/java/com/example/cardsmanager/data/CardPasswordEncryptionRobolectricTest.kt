package com.example.cardsmanager.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardPasswordEncryptionRobolectricTest {

    @Test
    fun migration_2_to_3_encryptsPasswordsAndPreservesRows() {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "password-encryption-migration.db"
        context.deleteDatabase(name)
        clearCleanupMarker(context, name)
        val file = createV2Database(context, name)
        val database = Room.databaseBuilder(context, CardsDatabase::class.java, name)
            .addMigrations(CardsDatabase.MIGRATION_2_3)
            .addCallback(CardsDatabase.securityCallback(context, name))
            .allowMainThreadQueries()
            .build()

        try {
            val cards = database.cardsDao().getAllCardsList().associateBy { it.id }
            assertEquals(3, database.openHelper.writableDatabase.version)
            assertEquals(2, cards.size)
            assertEquals("legacy-secret-a", cards.getValue(91L).password)
            assertEquals("legacy-secret-b", cards.getValue(92L).password)
            assertEquals(CardStatus.ISSUED.name, cards.getValue(92L).status)
            assertEquals(2_000L, cards.getValue(92L).issuedAt)
            database.close()

            val raw = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            try {
                var affinity = ""
                raw.rawQuery("PRAGMA table_info(cards)", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        if (cursor.getString(1) == "password") affinity = cursor.getString(2)
                    }
                }
                assertEquals("BLOB", affinity)
                raw.rawQuery("SELECT password FROM cards WHERE id = 91", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(Cursor.FIELD_TYPE_BLOB, cursor.getType(0))
                    val encrypted = cursor.getBlob(0)
                    assertFalse(String(encrypted, Charsets.UTF_8).contains("legacy-secret-a"))
                    assertEquals("legacy-secret-a", CardPasswordCrypto.decrypt(encrypted).plaintext)
                }
                raw.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                    assertFalse(cursor.moveToFirst())
                }
            } finally {
                raw.close()
            }
            val databaseBytes = String(file.readBytes(), Charsets.ISO_8859_1)
            assertFalse(databaseBytes.contains("legacy-secret-a"))
            assertFalse(databaseBytes.contains("legacy-secret-b"))
            val walFile = java.io.File(file.absolutePath + "-wal")
            if (walFile.exists()) {
                val walBytes = String(walFile.readBytes(), Charsets.ISO_8859_1)
                assertFalse(walBytes.contains("legacy-secret-a"))
                assertFalse(walBytes.contains("legacy-secret-b"))
            }
        } finally {
            if (database.isOpen) database.close()
            context.deleteDatabase(name)
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun migrationFailure_rollsBackAndRetainsOriginalPlaintextRows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "password-encryption-rollback.db"
        context.deleteDatabase(name)
        val file = createV2Database(context, name)
        var calls = 0
        val key = SecretKeySpec(ByteArray(32) { index -> (index + 1).toByte() }, "AES")
        CardPasswordCrypto.setKeyProviderForTests {
            calls++
            if (calls > 2) throw IllegalStateException("injected migration failure after first copied row")
            key
        }

        val database = Room.databaseBuilder(context, CardsDatabase::class.java, name)
            .addMigrations(CardsDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        var failed = false
        try {
            database.cardsDao().getAllCardsList()
        } catch (_: Exception) {
            failed = true
        } finally {
            database.close()
        }

        assertTrue(failed)
        val raw = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertEquals(2, raw.version)
            var affinity = ""
            raw.rawQuery("PRAGMA table_info(cards)", null).use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == "password") affinity = cursor.getString(2)
                }
            }
            assertEquals("TEXT", affinity)
            raw.rawQuery("SELECT password FROM cards ORDER BY id", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("legacy-secret-a", cursor.getString(0))
                assertTrue(cursor.moveToNext())
                assertEquals("legacy-secret-b", cursor.getString(0))
                assertFalse(cursor.moveToNext())
            }
        } finally {
            raw.close()
            context.deleteDatabase(name)
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun newlyInsertedPasswordsAreEncryptedAtRestAndRemainReadableThroughRoom() {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, CardsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.cardsDao()
            val categoryId = dao.insertCategory(CategoryEntity(name = "New encrypted cards"))
            dao.insertCard(
                CardEntity(
                    categoryId = categoryId,
                    name = "new-user",
                    password = "new-secret"
                )
            )

            assertEquals("new-secret", dao.getAllCardsList().single().password)
            database.openHelper.writableDatabase.query(
                "SELECT password FROM cards WHERE name = 'new-user'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(Cursor.FIELD_TYPE_BLOB, cursor.getType(0))
                val encrypted = cursor.getBlob(0)
                assertFalse(String(encrypted, Charsets.UTF_8).contains("new-secret"))
                assertEquals("new-secret", CardPasswordCrypto.decrypt(encrypted).plaintext)
            }
        } finally {
            database.close()
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun ciphertextCannotBeMovedBetweenCardsWithDifferentStableUuids() {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, CardsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.cardsDao()
            val categoryId = dao.insertCategory(CategoryEntity(name = "AAD binding"))
            val first = CardEntity(categoryId = categoryId, name = "first", password = "first-secret")
            val second = CardEntity(categoryId = categoryId, name = "second", password = "second-secret")
            val firstId = dao.insertCard(first)
            val secondId = dao.insertCard(second)
            var firstCiphertext = ByteArray(0)
            database.openHelper.writableDatabase.query(
                "SELECT password FROM cards WHERE id = $firstId"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                firstCiphertext = cursor.getBlob(0)
            }

            database.openHelper.writableDatabase.execSQL(
                "UPDATE cards SET password = ? WHERE id = ?",
                arrayOf(firstCiphertext, secondId)
            )
            val moved = dao.getCardByStableId(second.stableId)!!
            var rejected = false
            try {
                moved.password
            } catch (_: IllegalStateException) {
                rejected = true
            }
            assertTrue(rejected)
        } finally {
            database.close()
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun ciphertextIsRandomizedAndTamperingIsRejected() {
        TestCardPasswordKeys.install()
        try {
            val stableId = UUID.randomUUID().toString()
            val first = CardPasswordCrypto.encrypt("same-password", stableId)
            val second = CardPasswordCrypto.encrypt("same-password", stableId)
            assertFalse(first.contentEquals(second))
            assertEquals("same-password", CardPasswordCrypto.decrypt(first).plaintext)

            first[first.lastIndex] = (first[first.lastIndex].toInt() xor 0x01).toByte()
            var rejected = false
            try {
                CardPasswordCrypto.decrypt(first)
            } catch (_: SecurityException) {
                rejected = true
            }
            assertTrue(rejected)
        } finally {
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun ciphertextCannotBeOpenedWithAnotherKeystoreKey() {
        val keyA = SecretKeySpec(ByteArray(32) { index -> (index + 1).toByte() }, "AES")
        val keyB = SecretKeySpec(ByteArray(32) { index -> (index + 33).toByte() }, "AES")
        val stableId = UUID.randomUUID().toString()
        CardPasswordCrypto.setKeyProviderForTests { keyA }
        val encrypted = CardPasswordCrypto.encrypt("key-bound-secret", stableId)

        CardPasswordCrypto.setKeyProviderForTests { keyB }
        var rejected = false
        try {
            CardPasswordCrypto.decrypt(encrypted)
        } catch (_: SecurityException) {
            rejected = true
        } finally {
            TestCardPasswordKeys.reset()
        }
        assertTrue(rejected)
    }

    @Test
    fun encryptedPortableBackupRestoresAcrossDifferentInstallationKeys() = kotlinx.coroutines.runBlocking {
        try {
            val keyA = SecretKeySpec(ByteArray(32) { index -> (index + 1).toByte() }, "AES")
        val keyB = SecretKeySpec(ByteArray(32) { index -> (index + 65).toByte() }, "AES")
        val context = ApplicationProvider.getApplicationContext<Context>()

        CardPasswordCrypto.setKeyProviderForTests { keyA }
        val source = Room.inMemoryDatabaseBuilder(context, CardsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val backup = try {
            val dao = source.cardsDao()
            val categoryId = dao.insertCategory(CategoryEntity(name = "Portable restore"))
            dao.insertCard(
                CardEntity(
                    categoryId = categoryId,
                    name = "portable-user",
                    password = "portable-secret"
                )
            )
            BackupManager.createBackupJson(dao, "correct horse battery staple")
        } finally {
            source.close()
        }

        CardPasswordCrypto.setKeyProviderForTests { keyB }
        val target = Room.inMemoryDatabaseBuilder(context, CardsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val result = BackupManager.restoreBackupJson(
                target.cardsDao(),
                backup,
                "correct horse battery staple"
            )
            assertTrue(result.isSuccess)
            assertEquals("portable-secret", target.cardsDao().getAllCardsList().single().password)
        } finally {
            target.close()
        }
        } finally {
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun migration_2_to_3_preservesRowsAcrossThe256CardBatchBoundary() {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "password-encryption-257-batch.db"
        context.deleteDatabase(name)
        clearCleanupMarker(context, name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val legacy = SQLiteDatabase.openOrCreateDatabase(file, null)
        legacy.execSQL("CREATE TABLE categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, colorArgb INTEGER NOT NULL, sortOrder INTEGER NOT NULL, createdAt INTEGER NOT NULL, stableId TEXT NOT NULL DEFAULT '')")
        legacy.execSQL("CREATE TABLE cards (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, categoryId INTEGER NOT NULL, name TEXT NOT NULL COLLATE NOCASE, password TEXT NOT NULL, plan TEXT NOT NULL, status TEXT NOT NULL, issuedAt INTEGER, createdAt INTEGER NOT NULL, stableId TEXT NOT NULL DEFAULT '', FOREIGN KEY(categoryId) REFERENCES categories(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        legacy.execSQL("CREATE TABLE backup_import_receipts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, fingerprint TEXT NOT NULL, importedAt INTEGER NOT NULL)")
        legacy.execSQL("CREATE UNIQUE INDEX index_categories_stableId ON categories(stableId)")
        legacy.execSQL("CREATE UNIQUE INDEX index_cards_stableId ON cards(stableId)")
        legacy.execSQL("CREATE UNIQUE INDEX index_cards_categoryId_name ON cards(categoryId, name)")
        legacy.execSQL("CREATE INDEX index_cards_categoryId_status ON cards(categoryId, status)")
        legacy.execSQL("CREATE INDEX index_cards_issuedAt ON cards(issuedAt)")
        legacy.execSQL("CREATE UNIQUE INDEX index_backup_import_receipts_fingerprint ON backup_import_receipts(fingerprint)")
        legacy.execSQL("INSERT INTO categories (id,name,colorArgb,sortOrder,createdAt,stableId) VALUES (41,'Batch category',1,1,1000,?)", arrayOf(UUID.randomUUID().toString().lowercase()))

        val expectedStableIds = mutableMapOf<Long, String>()
        for (index in 0 until 257) {
            val id = 1_000L + index
            val stableId = UUID.randomUUID().toString().lowercase()
            expectedStableIds[id] = stableId
            val status = if (index % 2 == 0) CardStatus.AVAILABLE.name else CardStatus.ISSUED.name
            val issuedAt: Long? = if (status == CardStatus.ISSUED.name) 50_000L + index else null
            legacy.execSQL(
                "INSERT INTO cards (id,categoryId,name,password,plan,status,issuedAt,createdAt,stableId) VALUES (?,?,?,?,?,?,?,?,?)",
                arrayOf(id, 41L, "batch-user-$index", "batch-secret-$index", "plan-$index", status, issuedAt, 60_000L + index, stableId)
            )
        }
        legacy.version = 2
        legacy.close()

        val database = Room.databaseBuilder(context, CardsDatabase::class.java, name)
            .addMigrations(CardsDatabase.MIGRATION_2_3)
            .addCallback(CardsDatabase.securityCallback(context, name))
            .allowMainThreadQueries()
            .build()
        try {
            val cards = database.cardsDao().getAllCardsList().associateBy { it.id }
            assertEquals(257, cards.size)
            for (index in 0 until 257) {
                val id = 1_000L + index
                val card = cards.getValue(id)
                val expectedStatus = if (index % 2 == 0) CardStatus.AVAILABLE.name else CardStatus.ISSUED.name
                assertEquals(expectedStableIds.getValue(id), card.stableId)
                assertEquals("batch-user-$index", card.name)
                assertEquals("batch-secret-$index", card.password)
                assertEquals("plan-$index", card.plan)
                assertEquals(expectedStatus, card.status)
                assertEquals(if (index % 2 == 0) null else 50_000L + index, card.issuedAt)
                assertEquals(60_000L + index, card.createdAt)
            }
            assertEquals(3, database.openHelper.writableDatabase.version)
        } finally {
            database.close()
            context.deleteDatabase(name)
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun freshDatabaseCreationMarksLegacyCleanupAsAlreadyComplete() {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "fresh-database-no-legacy-cleanup.db"
        context.deleteDatabase(name)
        clearCleanupMarker(context, name)
        val database = Room.databaseBuilder(context, CardsDatabase::class.java, name)
            .addMigrations(CardsDatabase.MIGRATION_1_2, CardsDatabase.MIGRATION_2_3)
            .addCallback(CardsDatabase.securityCallback(context, name))
            .allowMainThreadQueries()
            .build()
        try {
            database.cardsDao().getAllCardsList()
            val cleanupKey = "room_v3_plaintext_cleanup_complete:$name"
            assertTrue(
                context.getSharedPreferences("netcards_db_security_state", Context.MODE_PRIVATE)
                    .getBoolean(cleanupKey, false)
            )
            assertEquals(4, database.cardsDao().getAllCategoriesList().size)
        } finally {
            database.close()
            context.deleteDatabase(name)
            clearCleanupMarker(context, name)
            TestCardPasswordKeys.reset()
        }
    }

    private fun clearCleanupMarker(context: Context, name: String) {
        context.getSharedPreferences("netcards_db_security_state", Context.MODE_PRIVATE)
            .edit()
            .remove("room_v3_plaintext_cleanup_complete:$name")
            .commit()
    }

    private fun createV2Database(context: Context, name: String): java.io.File {
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL("CREATE TABLE categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, colorArgb INTEGER NOT NULL, sortOrder INTEGER NOT NULL, createdAt INTEGER NOT NULL, stableId TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE cards (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, categoryId INTEGER NOT NULL, name TEXT NOT NULL COLLATE NOCASE, password TEXT NOT NULL, plan TEXT NOT NULL, status TEXT NOT NULL, issuedAt INTEGER, createdAt INTEGER NOT NULL, stableId TEXT NOT NULL DEFAULT '', FOREIGN KEY(categoryId) REFERENCES categories(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE backup_import_receipts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, fingerprint TEXT NOT NULL, importedAt INTEGER NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX index_categories_stableId ON categories(stableId)")
        db.execSQL("CREATE UNIQUE INDEX index_cards_stableId ON cards(stableId)")
        db.execSQL("CREATE UNIQUE INDEX index_cards_categoryId_name ON cards(categoryId, name)")
        db.execSQL("CREATE INDEX index_cards_categoryId_status ON cards(categoryId, status)")
        db.execSQL("CREATE INDEX index_cards_issuedAt ON cards(issuedAt)")
        db.execSQL("CREATE UNIQUE INDEX index_backup_import_receipts_fingerprint ON backup_import_receipts(fingerprint)")
        db.execSQL("INSERT INTO categories (id,name,colorArgb,sortOrder,createdAt,stableId) VALUES (41,'Legacy category',1,7,1000,?)", arrayOf(UUID.randomUUID().toString().lowercase()))
        db.execSQL("INSERT INTO cards (id,categoryId,name,password,plan,status,issuedAt,createdAt,stableId) VALUES (91,41,'legacy-user-a','legacy-secret-a','5GB','AVAILABLE',NULL,1500,?)", arrayOf(UUID.randomUUID().toString().lowercase()))
        db.execSQL("INSERT INTO cards (id,categoryId,name,password,plan,status,issuedAt,createdAt,stableId) VALUES (92,41,'legacy-user-b','legacy-secret-b','5GB','ISSUED',2000,1600,?)", arrayOf(UUID.randomUUID().toString().lowercase()))
        db.version = 2
        db.close()
        return file
    }
}
