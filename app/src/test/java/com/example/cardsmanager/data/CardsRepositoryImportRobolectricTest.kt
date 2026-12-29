package com.example.cardsmanager.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import com.example.cardsmanager.domain.CardTextParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardsRepositoryImportRobolectricTest {
    private lateinit var db: CardsDatabase
    private lateinit var dao: CardsDao
    private lateinit var repository: CardsRepository

    @Before
    fun createDb() {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CardsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.cardsDao()
        repository = CardsRepository(dao)
    }

    @After
    fun closeDb() {
        db.close()
        TestCardPasswordKeys.reset()
    }

    @Test
    fun replaceImport_rollsBackDeleteAndEarlierInsertsWhenLaterInsertFails() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Import test"))
        dao.insertCard(CardEntity(categoryId = categoryId, name = "old-stock", password = "old-secret"))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_selected_import BEFORE INSERT ON cards " +
                "WHEN NEW.name = 'force-failure' BEGIN SELECT RAISE(ABORT, 'injected import failure'); END"
        )

        var failed = false
        try {
            dao.importCardsBatchAtomically(
                categoryId = categoryId,
                cards = listOf(
                    CardEntity(categoryId = categoryId, name = "new-stock", password = "new-secret"),
                    CardEntity(categoryId = categoryId, name = "force-failure", password = "failure-secret")
                ),
                replaceExisting = true
            )
        } catch (_: Exception) {
            failed = true
        }

        assertTrue(failed)
        val cards = dao.getAllCardsListInCategory(categoryId)
        assertEquals(1, cards.size)
        assertEquals("old-stock", cards.single().name)
        assertEquals("old-secret", cards.single().password)
    }

    @Test
    fun replaceImport_withInvalidSourceRowsRejectsWholeBatchAndPreservesStock() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Invalid row test"))
        dao.insertCard(CardEntity(categoryId = categoryId, name = "keep-me", password = "keep-secret"))

        val summary = repository.importCardsBatch(
            categoryId = categoryId,
            parsedCards = listOf(CardTextParser.ParsedCard("new-user", "new-secret", "5GB")),
            replaceExisting = true,
            invalidRowCount = 1
        )

        assertEquals(0, summary.importedCount)
        assertEquals(1, dao.getAllCardsListInCategory(categoryId).size)
        assertEquals("keep-me", dao.getAllCardsListInCategory(categoryId).single().name)
    }

    @Test
    fun replaceImport_withEmptySourceDoesNotDeleteAvailableStock() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Empty replace test"))
        dao.insertCard(CardEntity(categoryId = categoryId, name = "keep-me", password = "keep-secret"))

        val summary = repository.importCardsBatch(
            categoryId = categoryId,
            parsedCards = emptyList(),
            replaceExisting = true,
            invalidRowCount = 0
        )

        assertEquals(0, summary.importedCount)
        assertEquals(1, dao.getAllCardsListInCategory(categoryId).size)
        assertEquals("keep-me", dao.getAllCardsListInCategory(categoryId).single().name)
    }

    @Test
    fun nonReplaceImport_canAddValidRowsWhenSourceContainsInvalidRows() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Append import test"))
        dao.insertCard(CardEntity(categoryId = categoryId, name = "existing", password = "p"))

        val summary = repository.importCardsBatch(
            categoryId = categoryId,
            parsedCards = listOf(CardTextParser.ParsedCard("new-user", "new-secret", "5GB")),
            replaceExisting = false,
            invalidRowCount = 1
        )

        assertEquals(1, summary.importedCount)
        assertEquals(2, dao.getAllCardsListInCategory(categoryId).size)
    }
}
