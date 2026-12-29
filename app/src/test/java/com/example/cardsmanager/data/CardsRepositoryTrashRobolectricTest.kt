package com.example.cardsmanager.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardsRepositoryTrashRobolectricTest {
    private lateinit var db: CardsDatabase
    private lateinit var dao: CardsDao

    @Before
    fun createDb() {
        TestCardPasswordKeys.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CardsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.cardsDao()
    }

    @After
    fun closeDb() {
        db.close()
        TestCardPasswordKeys.reset()
    }

    @Test
    fun restoreFromTrash_preservesIssuedStateAndTimestamp() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Issued trash"))
        val issuedAt = 1_735_689_600_000L
        val cardId = dao.insertCard(
            CardEntity(
                categoryId = categoryId,
                name = "issued-user",
                password = "secret",
                status = CardStatus.ISSUED.name,
                issuedAt = issuedAt
            )
        )

        assertEquals(1, dao.softDeleteCard(cardId))
        assertEquals(1, dao.restoreFromTrash(cardId))

        val restored = dao.getAllCardsList().single()
        assertEquals(CardStatus.ISSUED.name, restored.status)
        assertEquals(issuedAt, restored.issuedAt)
    }

    @Test
    fun restoreFromTrash_keepsAvailableCardAvailable() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Available trash"))
        val cardId = dao.insertCard(
            CardEntity(categoryId = categoryId, name = "available-user", password = "secret")
        )

        assertEquals(1, dao.softDeleteCard(cardId))
        assertEquals(1, dao.restoreFromTrash(cardId))

        val restored = dao.getAllCardsList().single()
        assertEquals(CardStatus.AVAILABLE.name, restored.status)
        assertEquals(null, restored.issuedAt)
    }

    @Test
    fun restoreAllFromTrash_restoresEachCardToItsPriorState() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Restore all"))
        val issuedAt = 1_735_689_600_000L
        dao.insertCard(
            CardEntity(
                categoryId = categoryId,
                name = "issued-user",
                password = "issued-secret",
                status = CardStatus.ISSUED.name,
                issuedAt = issuedAt
            )
        )
        dao.insertCard(
            CardEntity(categoryId = categoryId, name = "available-user", password = "available-secret")
        )

        assertEquals(2, dao.softDeleteAllCardsInCategory(categoryId))
        assertEquals(2, dao.restoreAllFromTrash())

        val cards = dao.getAllCardsList().associateBy { it.name }
        assertEquals(CardStatus.ISSUED.name, cards.getValue("issued-user").status)
        assertEquals(issuedAt, cards.getValue("issued-user").issuedAt)
        assertEquals(CardStatus.AVAILABLE.name, cards.getValue("available-user").status)
        assertEquals(null, cards.getValue("available-user").issuedAt)
    }

    @Test
    fun undoDispense_onlyRevertsCardsCurrentlyIssued() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "Undo guard"))
        val issuedId = dao.insertCard(
            CardEntity(
                categoryId = categoryId,
                name = "issued-user",
                password = "issued-secret",
                status = CardStatus.ISSUED.name,
                issuedAt = 1_735_689_600_000L
            )
        )
        val availableId = dao.insertCard(
            CardEntity(categoryId = categoryId, name = "available-user", password = "available-secret")
        )

        assertEquals(1, dao.undoDispense(issuedId))
        assertEquals(0, dao.undoDispense(availableId))

        val cards = dao.getAllCardsList().associateBy { it.id }
        assertEquals(CardStatus.AVAILABLE.name, cards.getValue(issuedId).status)
        assertEquals(null, cards.getValue(issuedId).issuedAt)
        assertEquals(CardStatus.AVAILABLE.name, cards.getValue(availableId).status)
        assertEquals(null, cards.getValue(availableId).issuedAt)
        assertNotNull(cards.getValue(issuedId).stableId)
    }
}
