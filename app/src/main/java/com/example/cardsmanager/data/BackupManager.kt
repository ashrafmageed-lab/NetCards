package com.example.cardsmanager.data

import org.json.JSONArray
import org.json.JSONObject

object BackupManager {
    suspend fun createBackupJson(dao: CardsDao, passphrase: String): String {
        val snapshot = dao.getBackupSnapshot()
        val root = JSONObject().apply {
            put("version", 2)
            put("app", "HotspotCardsManager")
            put("exportTimestamp", System.currentTimeMillis())
        }
        val categories = JSONArray()
        for (category in snapshot.categories) {
            categories.put(JSONObject().apply {
                put("id", category.id)
                put("name", category.name)
                put("colorArgb", category.colorArgb)
                put("sortOrder", category.sortOrder)
                put("createdAt", category.createdAt)
            })
        }
        root.put("categories", categories)

        val cards = JSONArray()
        for (card in snapshot.cards) {
            cards.put(JSONObject().apply {
                put("id", card.id)
                put("categoryId", card.categoryId)
                put("name", card.name)
                put("password", card.password)
                put("plan", card.plan)
                put("status", card.status)
                put("issuedAt", card.issuedAt ?: JSONObject.NULL)
                put("createdAt", card.createdAt)
            })
        }
        root.put("cards", cards)
        return BackupCrypto.encrypt(root.toString(2), passphrase)
    }

    fun isEncryptedBackup(jsonString: String): Boolean = BackupCrypto.isEncryptedBackup(jsonString)

    suspend fun restoreBackupJson(
        dao: CardsDao,
        jsonString: String,
        passphrase: String = "",
        allowLegacyPlaintext: Boolean = false
    ): Result<String> = try {
        val sourceJson = if (BackupCrypto.isEncryptedBackup(jsonString)) {
            BackupCrypto.decrypt(jsonString, passphrase)
        } else {
            if (!allowLegacyPlaintext) {
                throw SecurityException("هذه نسخة قديمة غير مشفرة. يلزم تأكيد الاستعادة بعد قراءة التحذير الأمني.")
            }
            jsonString
        }

        val root = JSONObject(sourceJson)
        require(root.optString("app") == "HotspotCardsManager" && root.optInt("version") == 2) {
            "ملف النسخة الاحتياطية غير صالح أو غير مدعوم"
        }
        val categoryArray = root.getJSONArray("categories")
        val cardArray = root.getJSONArray("cards")

        val categories = mutableListOf<BackupCategoryImport>()
        val categoryIds = HashSet<Long>()
        for (i in 0 until categoryArray.length()) {
            val item = categoryArray.getJSONObject(i)
            val oldId = item.getLong("id")
            require(categoryIds.add(oldId)) {
                "النسخة تحتوي معرّف فئة مكررًا: $oldId"
            }
            categories += BackupCategoryImport(
                oldId = oldId,
                category = CategoryEntity(
                    name = item.getString("name"),
                    colorArgb = item.optInt("colorArgb", 0xFF2563EB.toInt()),
                    sortOrder = item.optInt("sortOrder", i),
                    createdAt = item.optLong("createdAt", System.currentTimeMillis())
                )
            )
        }

        val cards = mutableListOf<BackupCardImport>()
        for (i in 0 until cardArray.length()) {
            val item = cardArray.getJSONObject(i)
            val name = item.optString("name", "")
            val password = item.optString("password", "")
            require(name.isNotBlank() && password.isNotBlank()) {
                "بيانات الكارت في الصف ${i + 1} ناقصة: اسم المستخدم وكلمة المرور مطلوبان"
            }
            val oldCategoryId = item.getLong("categoryId")
            cards += BackupCardImport(
                oldCategoryId = oldCategoryId,
                card = CardEntity(
                    categoryId = oldCategoryId,
                    name = name,
                    password = password,
                    plan = item.optString("plan", ""),
                    status = item.optString("status", CardStatus.AVAILABLE.name).also { status ->
                        require(
                            status == CardStatus.AVAILABLE.name ||
                                status == CardStatus.ISSUED.name ||
                                status == CardStatus.TRASH.name
                        ) {
                            "حالة كارت غير معروفة في الصف ${i + 1}: $status"
                        }
                    },
                    issuedAt = if (item.isNull("issuedAt")) null else item.optLong("issuedAt"),
                    createdAt = item.optLong("createdAt", System.currentTimeMillis())
                )
            )
        }

        val importedCards = dao.restoreBackupData(categories, cards)
        Result.success("تمت استعادة ${categories.size} فئة و $importedCards كارت بنجاح")
    } catch (e: Exception) {
        Result.failure(e)
    }
}
