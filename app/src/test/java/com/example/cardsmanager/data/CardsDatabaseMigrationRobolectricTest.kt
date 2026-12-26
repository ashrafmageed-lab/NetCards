package com.example.cardsmanager.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardsDatabaseMigrationRobolectricTest {

    @Test
    fun migration_1_to_2_preservesRowsAndAssignsUniqueStableIds() = runBlocking {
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
            .addMigrations(CardsDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        try {
            val categories = migrated.cardsDao().getAllCategoriesList()
            val cards = migrated.cardsDao().getAllCardsList()

            assertEquals(2, migrated.openHelper.writableDatabase.version)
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
