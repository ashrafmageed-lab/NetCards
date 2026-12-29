package com.example.cardsmanager.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class BackupCategoryImport(val oldId: Long, val category: CategoryEntity)
data class BackupCardImport(val oldCategoryId: Long, val card: CardEntity)
data class BackupSnapshot(val categories: List<CategoryEntity>, val cards: List<CardEntity>)
data class StableCardImport(val categoryStableId: String, val card: CardEntity)

@Dao
interface CardsDao {
    @Query("SELECT * FROM categories ORDER BY sortOrder ASC, id ASC")
    fun getAllCategories(): Flow<List<CategoryEntity>>

    @Query("""
        SELECT
            c.id AS category_id,
            c.name AS category_name,
            c.colorArgb AS category_colorArgb,
            c.sortOrder AS category_sortOrder,
            c.createdAt AS category_createdAt,
            c.stableId AS category_stableId,
            SUM(CASE WHEN cards.status = 'AVAILABLE' THEN 1 ELSE 0 END) AS availableCount,
            SUM(CASE WHEN cards.status = 'ISSUED' THEN 1 ELSE 0 END) AS issuedCount,
            COUNT(cards.id) AS totalCount
        FROM categories AS c
        LEFT JOIN cards ON cards.categoryId = c.id
        GROUP BY c.id
        ORDER BY c.sortOrder ASC, c.id ASC
    """)
    fun getCategoryStats(): Flow<List<CategoryStatsProjection>>
    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getCategoryById(id: Long): CategoryEntity?
    @Query("SELECT * FROM categories WHERE stableId = :stableId LIMIT 1")
    suspend fun getCategoryByStableId(stableId: String): CategoryEntity?
    @Query("SELECT * FROM categories")
    suspend fun getAllCategoriesList(): List<CategoryEntity>
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(category: CategoryEntity): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategoryIgnore(category: CategoryEntity): Long
    @Update
    suspend fun updateCategory(category: CategoryEntity)
    @Delete
    suspend fun deleteCategory(category: CategoryEntity)
    @Query("SELECT COUNT(*) FROM categories")
    suspend fun getCategoryCount(): Int

    @Query("SELECT * FROM cards ORDER BY createdAt DESC")
    fun getAllCards(): Flow<List<CardEntity>>
    @Query("SELECT * FROM cards WHERE categoryId = :categoryId ORDER BY status ASC, id ASC LIMIT :limit")
    fun getCardsByCategory(categoryId: Long, limit: Int): Flow<List<CardEntity>>
    @Query("SELECT * FROM cards WHERE categoryId = :categoryId AND status = 'AVAILABLE' ORDER BY id ASC")
    fun getAvailableCardsByCategory(categoryId: Long): Flow<List<CardEntity>>
    @Query("SELECT * FROM cards WHERE categoryId = :categoryId AND status = 'AVAILABLE' ORDER BY id ASC")
    suspend fun getAvailableCardsList(categoryId: Long): List<CardEntity>
    @Query("SELECT * FROM cards WHERE categoryId = :categoryId ORDER BY id ASC")
    suspend fun getAllCardsListInCategory(categoryId: Long): List<CardEntity>
    @Query("SELECT * FROM cards WHERE status = 'ISSUED' ORDER BY issuedAt DESC, id DESC")
    fun getIssuedCards(): Flow<List<CardEntity>>
    @Query("""
        SELECT * FROM cards
        WHERE status = 'ISSUED'
          AND (:categoryId IS NULL OR categoryId = :categoryId)
          AND (
              :query = ''
              OR name LIKE '%' || :query || '%'
              OR plan LIKE '%' || :query || '%'
          )
        ORDER BY issuedAt DESC, id DESC
        LIMIT :limit
    """)
    fun searchIssuedCards(query: String, categoryId: Long?, limit: Int): Flow<List<CardEntity>>

    @Query("""
        SELECT COUNT(*) FROM cards
        WHERE status = 'ISSUED'
          AND (:categoryId IS NULL OR categoryId = :categoryId)
          AND (
              :query = ''
              OR name LIKE '%' || :query || '%'
              OR plan LIKE '%' || :query || '%'
          )
    """)
    fun countSearchIssuedCards(query: String, categoryId: Long?): Flow<Int>
    @Query("SELECT * FROM cards")
    suspend fun getAllCardsList(): List<CardEntity>
    @Query("SELECT * FROM cards WHERE stableId = :stableId LIMIT 1")
    suspend fun getCardByStableId(stableId: String): CardEntity?
    @Query("SELECT * FROM cards WHERE categoryId = :categoryId AND name = :name COLLATE NOCASE LIMIT 1")
    suspend fun getCardByCategoryAndName(categoryId: Long, name: String): CardEntity?
    @Query("SELECT COUNT(*) FROM backup_import_receipts WHERE fingerprint = :fingerprint")
    suspend fun getBackupImportReceiptCount(fingerprint: String): Int
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBackupImportReceipt(receipt: BackupImportReceiptEntity): Long

    @Query("SELECT COUNT(*) FROM cards WHERE categoryId = :categoryId AND status = 'AVAILABLE'")
    fun countAvailableCards(categoryId: Long): Flow<Int>
    @Query("SELECT COUNT(*) FROM cards WHERE categoryId = :categoryId AND status = 'ISSUED'")
    fun countIssuedCards(categoryId: Long): Flow<Int>
    @Query("SELECT COUNT(*) FROM cards WHERE categoryId = :categoryId")
    fun countTotalCards(categoryId: Long): Flow<Int>
    @Query("SELECT COUNT(*) FROM cards WHERE status = 'AVAILABLE'")
    fun countTotalAvailable(): Flow<Int>
    @Query("SELECT COUNT(*) FROM cards WHERE status = 'ISSUED'")
    fun countTotalIssued(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCardIgnore(card: CardEntity): Long
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCard(card: CardEntity): Long
    @Update
    suspend fun updateCard(card: CardEntity)
    @Delete
    suspend fun deleteCard(card: CardEntity)

    @Query("SELECT * FROM cards WHERE categoryId = :categoryId AND status = 'AVAILABLE' ORDER BY id ASC LIMIT 1")
    suspend fun getOldestAvailableCard(categoryId: Long): CardEntity?
    @Query("SELECT * FROM cards WHERE categoryId = :categoryId AND status = 'AVAILABLE' ORDER BY id ASC LIMIT :limit")
    suspend fun getOldestAvailableCards(categoryId: Long, limit: Int): List<CardEntity>

    @Transaction
    suspend fun restoreBackupV3(
        categories: List<CategoryEntity>,
        cards: List<StableCardImport>
    ): Int {
        val categoryIds = mutableMapOf<String, Long>()
        for (incoming in categories) {
            val existing = getCategoryByStableId(incoming.stableId)
            if (existing != null) {
                check(
                    existing.name == incoming.name &&
                        existing.colorArgb == incoming.colorArgb &&
                        existing.sortOrder == incoming.sortOrder &&
                        existing.createdAt == incoming.createdAt
                ) { "Category stable ID conflicts with existing content" }
                categoryIds[incoming.stableId] = existing.id
            } else {
                val insertedId = insertCategoryIgnore(incoming.copy(id = 0))
                check(insertedId != -1L) { "Category stable ID could not be inserted" }
                categoryIds[incoming.stableId] = insertedId
            }
        }

        var importedCards = 0
        for (entry in cards) {
            val targetCategoryId = categoryIds[entry.categoryStableId]
                ?: throw IllegalArgumentException("Backup card references an unknown category UUID")
            val incoming = entry.card.copy(categoryId = targetCategoryId, id = 0)
            val existingByUuid = getCardByStableId(incoming.stableId)
            if (existingByUuid != null) {
                check(
                    existingByUuid.categoryId == incoming.categoryId &&
                        existingByUuid.name == incoming.name &&
                        existingByUuid.password == incoming.password &&
                        existingByUuid.plan == incoming.plan &&
                        existingByUuid.status == incoming.status &&
                        existingByUuid.issuedAt == incoming.issuedAt &&
                        existingByUuid.createdAt == incoming.createdAt
                ) { "Card stable ID conflicts with existing content" }
                continue
            }

            check(getCardByCategoryAndName(targetCategoryId, incoming.name) == null) {
                "Card username conflicts with an existing card in the category"
            }
            val insertedId = insertCardIgnore(incoming)
            check(insertedId != -1L) { "Card could not be inserted without conflict" }
            importedCards++
        }
        return importedCards
    }

    @Transaction
    suspend fun restoreLegacyBackupDataWithReceipt(
        categories: List<BackupCategoryImport>,
        cards: List<BackupCardImport>,
        fingerprint: String
    ): Int {
        check(getBackupImportReceiptCount(fingerprint) == 0) {
            "This exact legacy backup payload has already been imported"
        }

        val categoryIds = mutableMapOf<Long, Long>()
        for (entry in categories) {
            val insertedId = insertCategoryIgnore(entry.category.copy(id = 0))
            check(insertedId != -1L) { "Legacy category could not be inserted" }
            categoryIds[entry.oldId] = insertedId
        }

        var importedCards = 0
        for (entry in cards) {
            val targetCategoryId = categoryIds[entry.oldCategoryId]
                ?: throw IllegalArgumentException("Legacy backup card references an unknown category")
            val insertedId = insertCardIgnore(entry.card.copy(id = 0, categoryId = targetCategoryId))
            check(insertedId != -1L) { "Legacy backup card conflicts with imported data" }
            importedCards++
        }

        val receiptId = insertBackupImportReceipt(BackupImportReceiptEntity(fingerprint = fingerprint))
        check(receiptId != -1L) { "Legacy backup receipt could not be recorded" }
        return importedCards
    }

    @Query("UPDATE cards SET status = :status, issuedAt = :issuedAt WHERE id = :cardId")
    suspend fun updateCardStatus(cardId: Long, status: String, issuedAt: Long?)

    @Transaction
    suspend fun dispenseNextCard(categoryId: Long): CardEntity? {
        val next = getOldestAvailableCard(categoryId) ?: return null
        val now = System.currentTimeMillis()
        updateCardStatus(next.id, CardStatus.ISSUED.name, now)
        return next.copy(status = CardStatus.ISSUED.name, issuedAt = now)
    }

    @Transaction
    suspend fun dispenseNextCards(categoryId: Long, count: Int): List<CardEntity> {
        val availableList = getOldestAvailableCards(categoryId, count)
        val now = System.currentTimeMillis()
        val result = mutableListOf<CardEntity>()
        for (card in availableList) {
            updateCardStatus(card.id, CardStatus.ISSUED.name, now)
            result.add(card.copy(status = CardStatus.ISSUED.name, issuedAt = now))
        }
        return result
    }

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun getBackupCategoryCount(): Int

    @Query("SELECT COUNT(*) FROM cards")
    suspend fun getBackupCardCount(): Int

    @Transaction
    suspend fun getBackupSnapshot(): BackupSnapshot =
        BackupSnapshot(getAllCategoriesList(), getAllCardsList())

    // Reject oversized inventories before loading every credential row into memory.
    // The transaction keeps the preflight counts and snapshot on one database view.
    @Transaction
    suspend fun getBackupSnapshotWithinLimits(maxCategories: Int, maxCards: Int): BackupSnapshot {
        require(maxCategories >= 0 && maxCards >= 0) { "حدود النسخة الاحتياطية غير صالحة" }
        require(getBackupCategoryCount() <= maxCategories) {
            "عدد الفئات يتجاوز الحد المسموح للنسخة الاحتياطية"
        }
        require(getBackupCardCount() <= maxCards) {
            "عدد الكروت يتجاوز الحد المسموح للنسخة الاحتياطية"
        }
        return BackupSnapshot(getAllCategoriesList(), getAllCardsList())
    }

    @Transaction
    suspend fun importCardsBatchAtomically(
        categoryId: Long,
        cards: List<CardEntity>,
        replaceExisting: Boolean
    ): Int {
        if (replaceExisting) deleteAvailableCards(categoryId)
        var imported = 0
        for (card in cards) {
            check(card.categoryId == categoryId) { "Import batch contains a card for another category" }
            if (insertCardIgnore(card.copy(id = 0)) != -1L) imported++
        }
        return imported
    }

    @Transaction
    suspend fun restoreBackupData(categories: List<BackupCategoryImport>, cards: List<BackupCardImport>): Int {
        val categoryIds = mutableMapOf<Long, Long>()
        for (entry in categories) categoryIds[entry.oldId] = insertCategory(entry.category)

        var importedCards = 0
        for (entry in cards) {
            val targetCategoryId = categoryIds[entry.oldCategoryId]
                ?: throw IllegalArgumentException("النسخة تحتوي كارتًا يشير إلى فئة غير موجودة")
            if (insertCardIgnore(entry.card.copy(categoryId = targetCategoryId)) != -1L) importedCards++
        }
        return importedCards
    }

    // Undo is an explicit local inventory correction; never changes cards outside ISSUED.
    @Query("UPDATE cards SET status = 'AVAILABLE', issuedAt = NULL WHERE id = :cardId AND status = 'ISSUED'")
    suspend fun undoDispense(cardId: Long): Int
    @Query("DELETE FROM cards WHERE categoryId = :categoryId AND status = 'AVAILABLE'")
    suspend fun deleteAvailableCards(categoryId: Long): Int
    @Query("DELETE FROM cards WHERE categoryId = :categoryId")
    suspend fun deleteAllCardsInCategory(categoryId: Long): Int
    @Query("DELETE FROM cards WHERE status = 'AVAILABLE'")
    suspend fun deleteAllAvailableCards(): Int
    @Query("DELETE FROM cards")
    suspend fun clearAllCards(): Int
    @Query("DELETE FROM categories")
    suspend fun clearAllCategories(): Int

    // Keep the explicit full reset atomic: cards are removed before their categories.
    @Transaction
    suspend fun clearAllDataAtomically() {
        clearAllCards()
        clearAllCategories()
    }

    @Query("SELECT * FROM cards WHERE status = 'TRASH' ORDER BY id DESC LIMIT :limit")
    fun getTrashCards(limit: Int): Flow<List<CardEntity>>
    @Query("SELECT COUNT(*) FROM cards WHERE status = 'TRASH'")
    fun countTrashCards(): Flow<Int>
    @Query("UPDATE cards SET status = 'TRASH' WHERE id = :cardId")
    suspend fun softDeleteCard(cardId: Long): Int
    @Query("UPDATE cards SET status = 'TRASH' WHERE categoryId = :categoryId AND status = 'AVAILABLE'")
    suspend fun softDeleteAvailableCards(categoryId: Long): Int
    @Query("UPDATE cards SET status = 'TRASH' WHERE categoryId = :categoryId")
    suspend fun softDeleteAllCardsInCategory(categoryId: Long): Int
    // issuedAt is retained while a card is in TRASH, so it is the durable marker
    // of the pre-trash state without adding a destructive schema migration.
    @Query("UPDATE cards SET status = CASE WHEN issuedAt IS NULL THEN 'AVAILABLE' ELSE 'ISSUED' END WHERE id = :cardId AND status = 'TRASH'")
    suspend fun restoreFromTrash(cardId: Long): Int
    @Query("UPDATE cards SET status = CASE WHEN issuedAt IS NULL THEN 'AVAILABLE' ELSE 'ISSUED' END WHERE status = 'TRASH'")
    suspend fun restoreAllFromTrash(): Int
    @Query("DELETE FROM cards WHERE status = 'TRASH'")
    suspend fun emptyTrash(): Int
}
