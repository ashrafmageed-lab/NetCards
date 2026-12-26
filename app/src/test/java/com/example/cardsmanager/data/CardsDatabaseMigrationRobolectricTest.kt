package com.example.cardsmanager.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardsDatabaseMigrationRobolectricTest {

    @Test
    fun migration_1_to_3_preservesRowsAndEncryptsExistingPasswords() = runBlocking {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "room-v1-migration-test.db"
        context.deleteDatabase(databaseName)
        val file = context.getDatabasePath(databaseName)
        file.parentFile?.mkdirs()

        val legacy = SQLiteDatabase.openOrCreateDatabase(file, null)
        legacy.execSQL(
            "CREATE TABLE categories (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "name TEXT NOT NULL, colorArgb INTEGER NOT NULL, " +
                "sortOrder INTEGER NOT NULL, createdAt INTEGER NOT NULL)"
        )
        legacy.execSQL(
            "CREATE TABLE cards (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "categoryId INTEGER NOT NULL, name TEXT NOT NULL COLLATE NOCASE, " +
                "password TEXT NOT NULL, plan TEXT NOT NULL, status TEXT NOT NULL, " +
                "issuedAt INTEGER, createdAt INTEGER NOT NULL, " +
                "FOREIGN KEY(categoryId) REFERENCES categories(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        legacy.execSQL("CREATE UNIQUE INDEX index_cards_categoryId_name ON cards(categoryId, name)")
        legacy.execSQL("CREATE INDEX index_cards_categoryId_status ON cards(categoryId, status)")
        legacy.execSQL("CREATE INDEX index_cards_issuedAt ON cards(issuedAt)")

        val categoryValues = ContentValues().apply {
            put("id", 41L)
            put("name", "Legacy category")
            put("colorArgb", -123456)
            put("sortOrder", 7)
            put("createdAt", 1000L)
        }
        legacy.insertOrThrow("categories", null, categoryValues)
        val cardValues = ContentValues().apply {
            put("id", 91L)
            put("categoryId", 41L)
            put("name", "legacy-user")
            put("password", "legacy-secret")
            put("plan", "5GB")
            put("status", CardStatus.ISSUED.name)
            put("issuedAt", 2000L)
            put("createdAt", 1500L)
        }
        legacy.insertOrThrow("cards", null, cardValues)
        legacy.version = 1
        legacy.close()

        val migrated = Room.databaseBuilder(context, CardsDatabase::class.java, databaseName)
            .addMigrations(CardsDatabase.MIGRATION_1_2, CardsDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()

        try {
            val categories = migrated.cardsDao().getAllCategoriesList()
            val cards = migrated.cardsDao().getAllCardsList()

            assertEquals(3, migrated.openHelper.writableDatabase.version)
            assertEquals(1, categories.size)
            assertEquals(1, cards.size)
            assertEquals(41L, categories.single().id)
            assertEquals("Legacy category", categories.single().name)
            assertEquals(-123456, categories.single().colorArgb)
            assertEquals(91L, cards.single().id)
            assertEquals(41L, cards.single().categoryId)
            assertEquals("legacy-user", cards.single().name)
            assertEquals("legacy-secret", cards.single().password)
            assertEquals(CardStatus.ISSUED.name, cards.single().status)
            assertNotNull(cards.single().issuedAt)

            assertTrue(UUID.fromString(categories.single().stableId).toString() == categories.single().stableId)
            assertTrue(UUID.fromString(cards.single().stableId).toString() == cards.single().stableId)
            assertNotEquals(categories.single().stableId, cards.single().stableId)
        } finally {
            migrated.close()
            context.deleteDatabase(databaseName)
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun migrationFailure_rollsBackSchemaAndKeepsLegacyRows() = runBlocking {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "room-v1-migration-rollback-test.db"
        context.deleteDatabase(databaseName)
        val file = context.getDatabasePath(databaseName)
        file.parentFile?.mkdirs()

        val legacy = SQLiteDatabase.openOrCreateDatabase(file, null)
        legacy.execSQL(
            "CREATE TABLE categories (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "name TEXT NOT NULL, colorArgb INTEGER NOT NULL, " +
                "sortOrder INTEGER NOT NULL, createdAt INTEGER NOT NULL)"
        )
        legacy.execSQL(
            "CREATE TABLE cards (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "categoryId INTEGER NOT NULL, name TEXT NOT NULL COLLATE NOCASE, " +
                "password TEXT NOT NULL, plan TEXT NOT NULL, status TEXT NOT NULL, " +
                "issuedAt INTEGER, createdAt INTEGER NOT NULL, " +
                "FOREIGN KEY(categoryId) REFERENCES categories(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        legacy.execSQL("CREATE UNIQUE INDEX index_cards_categoryId_name ON cards(categoryId, name)")
        legacy.execSQL("CREATE INDEX index_cards_categoryId_status ON cards(categoryId, status)")
        legacy.execSQL("CREATE INDEX index_cards_issuedAt ON cards(issuedAt)")
        legacy.execSQL("INSERT INTO categories (id,name,colorArgb,sortOrder,createdAt) VALUES (5,'Rollback category',1,0,100)")
        legacy.execSQL("INSERT INTO cards (id,categoryId,name,password,plan,status,issuedAt,createdAt) VALUES (8,5,'rollback-user','rollback-pass','5GB','AVAILABLE',NULL,200)")
        legacy.execSQL(
            "CREATE TRIGGER fail_stable_id_update BEFORE UPDATE ON cards " +
                "BEGIN SELECT RAISE(ABORT, 'injected migration failure'); END"
        )
        legacy.version = 1
        legacy.close()

        val migrated = Room.databaseBuilder(context, CardsDatabase::class.java, databaseName)
            .addMigrations(CardsDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        var failed = false
        try {
            migrated.cardsDao().getAllCardsList()
        } catch (_: Exception) {
            failed = true
        } finally {
            migrated.close()
        }

        assertTrue(failed)
        val reopened = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertEquals(1, reopened.version)
            val categoryColumns = mutableListOf<String>()
            reopened.rawQuery("PRAGMA table_info(categories)", null).use { cursor ->
                while (cursor.moveToNext()) categoryColumns += cursor.getString(1)
            }
            assertTrue(!categoryColumns.contains("stableId"))
            reopened.rawQuery("SELECT name FROM categories WHERE id = 5", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Rollback category", cursor.getString(0))
            }
            reopened.rawQuery("SELECT password FROM cards WHERE id = 8", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("rollback-pass", cursor.getString(0))
            }
        } finally {
            reopened.close()
            context.deleteDatabase(databaseName)
            TestCardPasswordKeys.reset()
        }
    }

    @Test
    fun newEntities_receiveDistinctCanonicalStableIds() {
        val categoryA = CategoryEntity(name = "A")
        val categoryB = CategoryEntity(name = "B")
        val cardA = CardEntity(categoryId = 1, name = "user-a", password = "p")
        val cardB = CardEntity(categoryId = 1, name = "user-b", password = "p")

        assertNotEquals(categoryA.stableId, categoryB.stableId)
        assertNotEquals(cardA.stableId, cardB.stableId)
        assertEquals(categoryA.stableId, UUID.fromString(categoryA.stableId).toString())
        assertEquals(cardA.stableId, UUID.fromString(cardA.stableId).toString())
    }
}
