package com.example.cardsmanager.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupManagerRobolectricTest {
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
    fun exportV3_omitsLocalIds_andRestoreIsIdempotent() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "5GB"))
        dao.insertCard(CardEntity(categoryId = categoryId, name = "user-1", password = "secret-1"))

        val encrypted = BackupManager.createBackupJson(dao, "correct horse battery staple")
        val payload = JSONObject(BackupCrypto.decrypt(encrypted, "correct horse battery staple"))
        assertEquals(3, payload.getInt("backupVersion"))
        val category = payload.getJSONArray("categories").getJSONObject(0)
        val card = payload.getJSONArray("cards").getJSONObject(0)
        assertFalse(category.has("id"))
        assertFalse(card.has("id"))
        assertFalse(card.has("categoryId"))
        assertTrue(category.has("stableId"))
        assertEquals(category.getString("stableId"), card.getString("categoryStableId"))

        val targetDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            CardsDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val targetDao = targetDb.cardsDao()
            val first = BackupManager.restoreBackupJson(targetDao, encrypted, "correct horse battery staple")
            assertTrue(first.isSuccess)
            assertEquals(1, targetDao.getAllCategoriesList().size)
            assertEquals(1, targetDao.getAllCardsList().size)

            val stableCardId = targetDao.getAllCardsList().single().stableId
            val replay = BackupManager.restoreBackupJson(targetDao, encrypted, "correct horse battery staple")
            assertTrue(replay.isSuccess)
            assertEquals(1, targetDao.getAllCategoriesList().size)
            assertEquals(1, targetDao.getAllCardsList().size)
            assertEquals(stableCardId, targetDao.getAllCardsList().single().stableId)
        } finally {
            targetDb.close()
        }
    }

    @Test
    fun restoreV3_rejectsSameUuidWithChangedContentWithoutPartialWrites() = runBlocking {
        val categoryUuid = UUID.randomUUID().toString()
        val cardUuid = UUID.randomUUID().toString()
        val categoryId = dao.insertCategory(
            CategoryEntity(name = "5GB", createdAt = 100L, stableId = categoryUuid)
        )
        dao.insertCard(
            CardEntity(
                categoryId = categoryId,
                name = "user-1",
                password = "original-secret",
                createdAt = 200L,
                stableId = cardUuid
            )
        )

        val payload = JSONObject().apply {
            put("app", "HotspotCardsManager")
            put("backupVersion", 3)
            put("exportTimestamp", 300L)
            put("categories", JSONArray().put(JSONObject().apply {
                put("stableId", categoryUuid)
                put("name", "5GB")
                put("colorArgb", 0xFF2563EB.toInt())
                put("sortOrder", 0)
                put("createdAt", 100L)
            }))
            put("cards", JSONArray().put(JSONObject().apply {
                put("stableId", cardUuid)
                put("categoryStableId", categoryUuid)
                put("name", "user-1")
                put("password", "changed-secret")
                put("plan", "")
                put("status", "AVAILABLE")
                put("issuedAt", JSONObject.NULL)
                put("createdAt", 200L)
            }))
        }
        val encrypted = BackupCrypto.encrypt(payload.toString(), "correct horse battery staple")
        val result = BackupManager.restoreBackupJson(dao, encrypted, "correct horse battery staple")

        assertTrue(result.isFailure)
        assertEquals(1, dao.getAllCategoriesList().size)
        assertEquals(1, dao.getAllCardsList().size)
        assertEquals("original-secret", dao.getAllCardsList().single().password)
    }

    @Test
    fun restoreV3_rejectsDifferentUuidWithExistingNoCaseUsernameConflict() = runBlocking {
        val categoryUuid = UUID.randomUUID().toString()
        val categoryId = dao.insertCategory(
            CategoryEntity(name = "5GB", createdAt = 100L, stableId = categoryUuid)
        )
        dao.insertCard(
            CardEntity(categoryId = categoryId, name = "User-ABC", password = "existing-secret", createdAt = 200L)
        )

        val payload = JSONObject().apply {
            put("app", "HotspotCardsManager")
            put("backupVersion", 3)
            put("exportTimestamp", 300L)
            put("categories", JSONArray().put(JSONObject().apply {
                put("stableId", categoryUuid)
                put("name", "5GB")
                put("colorArgb", 0xFF2563EB.toInt())
                put("sortOrder", 0)
                put("createdAt", 100L)
            }))
            put("cards", JSONArray().put(JSONObject().apply {
                put("stableId", UUID.randomUUID().toString())
                put("categoryStableId", categoryUuid)
                put("name", "user-abc")
                put("password", "incoming-secret")
                put("plan", "")
                put("status", "AVAILABLE")
                put("issuedAt", JSONObject.NULL)
                put("createdAt", 200L)
            }))
        }
        val encrypted = BackupCrypto.encrypt(payload.toString(), "correct horse battery staple")
        val result = BackupManager.restoreBackupJson(dao, encrypted, "correct horse battery staple")

        assertTrue(result.isFailure)
        assertEquals(1, dao.getAllCategoriesList().size)
        assertEquals(1, dao.getAllCardsList().size)
        assertEquals("existing-secret", dao.getAllCardsList().single().password)
    }

    @Test
    fun restoreV3_rejectsMalformedStatusBeforeWritingAnything() = runBlocking {
        val categoryUuid = UUID.randomUUID().toString()
        val payload = JSONObject().apply {
            put("app", "HotspotCardsManager")
            put("backupVersion", 3)
            put("exportTimestamp", 300L)
            put("categories", JSONArray().put(JSONObject().apply {
                put("stableId", categoryUuid)
                put("name", "5GB")
                put("colorArgb", 1)
                put("sortOrder", 0)
                put("createdAt", 100L)
            }))
            put("cards", JSONArray().put(JSONObject().apply {
                put("stableId", UUID.randomUUID().toString())
                put("categoryStableId", categoryUuid)
                put("name", "user-1")
                put("password", "secret")
                put("plan", "")
                put("status", "UNKNOWN")
                put("issuedAt", JSONObject.NULL)
                put("createdAt", 200L)
            }))
        }
        val encrypted = BackupCrypto.encrypt(payload.toString(), "correct horse battery staple")
        val result = BackupManager.restoreBackupJson(dao, encrypted, "correct horse battery staple")

        assertTrue(result.isFailure)
        assertTrue(dao.getAllCategoriesList().isEmpty())
        assertTrue(dao.getAllCardsList().isEmpty())
    }

    @Test
    fun legacyV2_exactPayloadReplayIsRejectedByReceipt() = runBlocking {
        val legacy = JSONObject().apply {
            put("app", "HotspotCardsManager")
            put("version", 2)
            put("exportTimestamp", 1000L)
            put("categories", JSONArray().put(JSONObject().apply {
                put("id", 10L)
                put("name", "Legacy")
                put("colorArgb", 1)
                put("sortOrder", 0)
                put("createdAt", 100L)
            }))
            put("cards", JSONArray().put(JSONObject().apply {
                put("id", 20L)
                put("categoryId", 10L)
                put("name", "legacy-user")
                put("password", "legacy-secret")
                put("plan", "5GB")
                put("status", "ISSUED")
                put("issuedAt", 500L)
                put("createdAt", 200L)
            }))
        }.toString()

        val first = BackupManager.restoreBackupJson(dao, legacy, allowLegacyPlaintext = true)
        assertTrue(first.isSuccess)
        assertEquals(1, dao.getAllCategoriesList().size)
        assertEquals(1, dao.getAllCardsList().size)

        val replay = BackupManager.restoreBackupJson(dao, legacy, allowLegacyPlaintext = true)
        assertTrue(replay.isFailure)
        assertEquals(1, dao.getAllCategoriesList().size)
        assertEquals(1, dao.getAllCardsList().size)
        assertEquals(1, dao.getBackupImportReceiptCount(
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(legacy.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        ))
    }

    @Test
    fun categoryStableId_isProtectedByUniqueIndex() = runBlocking {
        val stableId = UUID.randomUUID().toString()
        dao.insertCategory(CategoryEntity(name = "first", stableId = stableId))
        var failed = false
        try {
            dao.insertCategory(CategoryEntity(name = "second", stableId = stableId))
        } catch (_: Exception) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(1, dao.getAllCategoriesList().size)
    }

    @Test
    fun legacyV2_importFailureRollsBackCategoriesAndReceiptTogether() = runBlocking {
        val legacy = JSONObject().apply {
            put("app", "HotspotCardsManager")
            put("version", 2)
            put("exportTimestamp", 1000L)
            put("categories", JSONArray().put(JSONObject().apply {
                put("id", 10L)
                put("name", "Legacy rollback")
                put("colorArgb", 1)
                put("sortOrder", 0)
                put("createdAt", 100L)
            }))
            put("cards", JSONArray().put(JSONObject().apply {
                put("id", 20L)
                put("categoryId", 10L)
                put("name", "force-failure")
                put("password", "legacy-secret")
                put("plan", "5GB")
                put("status", "AVAILABLE")
                put("issuedAt", JSONObject.NULL)
                put("createdAt", 200L)
            }))
        }.toString()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_legacy_import BEFORE INSERT ON cards " +
                "WHEN NEW.name = 'force-failure' BEGIN SELECT RAISE(ABORT, 'injected legacy failure'); END"
        )
        val fingerprint = java.security.MessageDigest.getInstance("SHA-256")
            .digest(legacy.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val result = BackupManager.restoreBackupJson(dao, legacy, allowLegacyPlaintext = true)

        assertTrue(result.isFailure)
        assertTrue(dao.getAllCategoriesList().isEmpty())
        assertTrue(dao.getAllCardsList().isEmpty())
        assertEquals(0, dao.getBackupImportReceiptCount(fingerprint))
    }

    @Test
    fun restoreV3_rejectsDanglingCategoryStableIdBeforeWritingAnything() = runBlocking {
        val categoryUuid = UUID.randomUUID().toString()
        val payload = JSONObject().apply {
            put("app", "HotspotCardsManager")
            put("backupVersion", 3)
            put("exportTimestamp", 300L)
            put("categories", JSONArray().put(JSONObject().apply {
                put("stableId", categoryUuid)
                put("name", "5GB")
                put("colorArgb", 1)
                put("sortOrder", 0)
                put("createdAt", 100L)
            }))
            put("cards", JSONArray().put(JSONObject().apply {
                put("stableId", UUID.randomUUID().toString())
                put("categoryStableId", UUID.randomUUID().toString())
                put("name", "user-1")
                put("password", "secret")
                put("plan", "")
                put("status", "AVAILABLE")
                put("issuedAt", JSONObject.NULL)
                put("createdAt", 200L)
            }))
        }
        val encrypted = BackupCrypto.encrypt(payload.toString(), "correct horse battery staple")
        val result = BackupManager.restoreBackupJson(dao, encrypted, "correct horse battery staple")
        assertTrue(result.isFailure)
        assertTrue(dao.getAllCategoriesList().isEmpty())
        assertTrue(dao.getAllCardsList().isEmpty())
    }

    @Test
    fun malformedEncryptedEnvelope_isNotTreatedAsLegacyPlaintext() = runBlocking {
        val malformed = """{"format":"netcards-encrypted-backup","version":99,"app":"HotspotCardsManager"}"""
        val result = BackupManager.restoreBackupJson(dao, malformed, allowLegacyPlaintext = true)
        assertTrue(result.isFailure)
        assertTrue(dao.getAllCategoriesList().isEmpty())
    }


    @Test
    fun pastedBackupClassification_rejectsOversizedEnvelopeBeforeJsonParsing() {
        val oversized = " ".repeat(BackupManager.MAX_ENVELOPE_CHARS + 1)
        assertFalse(BackupManager.isEncryptedBackup(oversized))

        val malformedEncryptedEnvelope =
            """{"format":"netcards-encrypted-backup","version":999}"""
        assertTrue(BackupManager.isEncryptedBackup(malformedEncryptedEnvelope))
    }

    @Test
    fun backupDocumentIO_roundTripsStrictUtf8WithoutChangingContent() {
        val original = """{"format":"netcards-encrypted-backup","label":"نسخة احتياطية"}"""
        val output = ByteArrayOutputStream()
        BackupDocumentIO.writeEncryptedBackup(output, original)
        val restored = BackupDocumentIO.readEncryptedBackup(ByteArrayInputStream(output.toByteArray()))
        assertEquals(original, restored)
    }

    @Test
    fun backupDocumentIO_rejectsOversizedStreamAtTheReadBoundary() {
        val source = object : InputStream() {
            private var remaining = BackupDocumentIO.MAX_BACKUP_BYTES + 1
            override fun read(): Int {
                if (remaining <= 0) return -1
                remaining--
                return 0x41
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining <= 0) return -1
                val count = minOf(length, remaining)
                buffer.fill(0x41.toByte(), offset, offset + count)
                remaining -= count
                return count
            }
        }
        assertTrue(runCatching { BackupDocumentIO.readEncryptedBackup(source) }.isFailure)
    }

    @Test
    fun backupDocumentIO_rejectsMalformedUtf8() {
        val malformed = byteArrayOf(0xC3.toByte(), 0x28)
        assertTrue(
            runCatching {
                BackupDocumentIO.readEncryptedBackup(ByteArrayInputStream(malformed))
            }.isFailure
        )
    }

    @Test
    fun backupDocumentIO_rejectsOversizedWriteBeforeTouchingDestination() {
        val destination = ByteArrayOutputStream()
        val oversized = "a".repeat(BackupDocumentIO.MAX_BACKUP_BYTES + 1)
        assertTrue(runCatching {
            BackupDocumentIO.writeEncryptedBackup(destination, oversized)
        }.isFailure)
        assertEquals(0, destination.size())
    }

    @Test
    fun backupDocumentIO_rejectsUnpairedSurrogateOnWrite() {
        val destination = ByteArrayOutputStream()
        assertTrue(runCatching {
            BackupDocumentIO.writeEncryptedBackup(destination, "bad\uD800text")
        }.isFailure)
        assertEquals(0, destination.size())
    }

    @Test
    fun backupSnapshotWithinLimits_rejectsOversizedCountsBeforeReturningSnapshot() = runBlocking {
        val categoryId = dao.insertCategory(CategoryEntity(name = "5GB"))
        dao.insertCard(CardEntity(categoryId = categoryId, name = "user-1", password = "secret"))

        val result = runCatching {
            dao.getBackupSnapshotWithinLimits(maxCategories = 1, maxCards = 0)
        }

        assertTrue(result.isFailure)
        assertEquals(1, dao.getBackupCardCount())
    }


    @Test
    fun restoreBackupJson_rejectsOversizedEnvelopeBeforeParsing() = runBlocking {
        val oversized = "a".repeat(BackupManager.MAX_ENVELOPE_CHARS + 1)
        val result = BackupManager.restoreBackupJson(dao, oversized, allowLegacyPlaintext = true)
        assertTrue(result.isFailure)
        assertTrue(dao.getAllCategoriesList().isEmpty())
        assertTrue(dao.getAllCardsList().isEmpty())
    }

}
