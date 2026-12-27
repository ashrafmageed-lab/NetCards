package com.example.cardsmanager.data

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException

object BackupManager {
    private const val APP_ID = "HotspotCardsManager"
    private const val PAYLOAD_VERSION = 3
    private const val LEGACY_VERSION = 2
    private const val MAX_PAYLOAD_BYTES = 10 * 1024 * 1024
    const val MAX_ENVELOPE_CHARS = 14 * 1024 * 1024
    private const val MAX_ENVELOPE_BYTES = MAX_ENVELOPE_CHARS
    private const val MAX_CATEGORIES = 5_000
    private const val MAX_CARDS = 100_000
    private const val ENCRYPTED_FORMAT = "netcards-encrypted-backup"

    private data class ParsedV3(
        val categories: List<CategoryEntity>,
        val cards: List<StableCardImport>
    )

    private data class ParsedV2(
        val categories: List<BackupCategoryImport>,
        val cards: List<BackupCardImport>
    )

    suspend fun createBackupJson(dao: CardsDao, passphrase: String): String {
        val snapshot = dao.getBackupSnapshotWithinLimits(MAX_CATEGORIES, MAX_CARDS)
        require(snapshot.categories.size <= MAX_CATEGORIES && snapshot.cards.size <= MAX_CARDS) {
            "حجم المخزون أكبر من الحد المسموح للنسخة الاحتياطية"
        }
        val categoryStableIds = snapshot.categories.associate { it.id to it.stableId }
        require(snapshot.cards.all { categoryStableIds.containsKey(it.categoryId) }) {
            "تعذر إنشاء النسخة: توجد كروت مرتبطة بفئات غير موجودة"
        }

        val root = JSONObject().apply {
            put("app", APP_ID)
            put("backupVersion", PAYLOAD_VERSION)
            put("exportTimestamp", System.currentTimeMillis())
        }
        val categories = JSONArray()
        snapshot.categories.forEach { category ->
            categories.put(JSONObject().apply {
                put("stableId", category.stableId)
                put("name", category.name)
                put("colorArgb", category.colorArgb)
                put("sortOrder", category.sortOrder)
                put("createdAt", category.createdAt)
            })
        }
        root.put("categories", categories)

        val cards = JSONArray()
        snapshot.cards.forEach { card ->
            cards.put(JSONObject().apply {
                put("stableId", card.stableId)
                put("categoryStableId", categoryStableIds.getValue(card.categoryId))
                put("name", card.name)
                put("password", card.password)
                put("plan", card.plan)
                put("status", card.status)
                put("issuedAt", card.issuedAt ?: JSONObject.NULL)
                put("createdAt", card.createdAt)
            })
        }
        root.put("cards", cards)
        val payload = root.toString()
        require(isWithinUtf8Limit(payload, MAX_PAYLOAD_BYTES)) {
            "حجم النسخة الاحتياطية يتجاوز الحد المسموح"
        }
        return BackupCrypto.encrypt(payload, passphrase)
    }

    fun isEncryptedBackup(jsonString: String): Boolean {
        // This classifier is also called for pasted text. Reject oversized input before
        // JSONObject parsing; callers must perform the check off the main thread.
        if (jsonString.length > MAX_ENVELOPE_CHARS) return false
        return BackupCrypto.isEncryptedBackup(jsonString) || looksLikeEncryptedEnvelope(jsonString)
    }

    private fun looksLikeEncryptedEnvelope(jsonString: String): Boolean = try {
        val root = JSONObject(jsonString)
        root.has("format") || root.has("kdf") || root.has("cipher") || root.has("salt") || root.has("nonce") || root.has("ciphertext") || root.optString("format") == ENCRYPTED_FORMAT
    } catch (_: Exception) {
        false
    }

    suspend fun restoreBackupJson(
        dao: CardsDao,
        jsonString: String,
        passphrase: String = "",
        allowLegacyPlaintext: Boolean = false
    ): Result<String> = try {
        require(isWithinUtf8Limit(jsonString, MAX_ENVELOPE_BYTES)) {
            "حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح"
        }
        val sourceJson = when {
            BackupCrypto.isEncryptedBackup(jsonString) -> BackupCrypto.decrypt(jsonString, passphrase)
            looksLikeEncryptedEnvelope(jsonString) -> throw SecurityException(
                "غلاف النسخة المشفرة تالف أو يستخدم إصدارًا غير مدعوم؛ لن تتم معاملته كنسخة نصية قديمة"
            )
            else -> {
                if (!allowLegacyPlaintext) {
                    throw SecurityException("هذه نسخة قديمة غير مشفرة. يلزم تأكيد الاستعادة بعد قراءة التحذير الأمني.")
                }
                jsonString
            }
        }
        require(isWithinUtf8Limit(sourceJson, MAX_PAYLOAD_BYTES)) {
            "محتوى النسخة بعد فك التشفير يتجاوز الحد المسموح"
        }

        val root = JSONObject(sourceJson)
        require(requiredString(root, "app") == APP_ID) { "ملف النسخة الاحتياطية لا يخص هذا التطبيق" }
        requiredNonNegativeLong(root, "exportTimestamp")
        val importedCards = when {
            root.has("backupVersion") -> {
                require(requiredInt(root, "backupVersion") == PAYLOAD_VERSION) {
                    "إصدار بيانات النسخة الاحتياطية غير مدعوم"
                }
                val parsed = parseV3(root)
                dao.restoreBackupV3(parsed.categories, parsed.cards)
            }
            root.has("version") -> {
                require(requiredInt(root, "version") == LEGACY_VERSION) {
                    "إصدار النسخة الاحتياطية غير مدعوم"
                }
                val parsed = parseV2(root)
                dao.restoreLegacyBackupDataWithReceipt(parsed.categories, parsed.cards, sha256(sourceJson))
            }
            else -> throw IllegalArgumentException("إصدار النسخة الاحتياطية مفقود")
        }
        val categoryCount = root.getJSONArray("categories").length()
        Result.success("تم استيراد $importedCards كارت ضمن $categoryCount فئة. لم يتم حذف أو استبدال المخزون الحالي.")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun parseV3(root: JSONObject): ParsedV3 {
        val categoryArray = requiredArray(root, "categories")
        val cardArray = requiredArray(root, "cards")
        require(categoryArray.length() <= MAX_CATEGORIES) { "عدد الفئات يتجاوز الحد المسموح" }
        require(cardArray.length() <= MAX_CARDS) { "عدد الكروت يتجاوز الحد المسموح" }

        val categories = ArrayList<CategoryEntity>(categoryArray.length())
        val categoryIds = HashSet<String>()
        for (i in 0 until categoryArray.length()) {
            val item = categoryArray.getJSONObject(i)
            val stableId = requiredUuid(item, "stableId")
            require(categoryIds.add(stableId)) { "النسخة تحتوي UUID مكررًا لفئة" }
            val name = requiredString(item, "name")
            require(name.isNotBlank()) { "اسم الفئة لا يمكن أن يكون فارغًا" }
            categories += CategoryEntity(
                name = name,
                colorArgb = requiredInt(item, "colorArgb"),
                sortOrder = requiredInt(item, "sortOrder"),
                createdAt = requiredNonNegativeLong(item, "createdAt"),
                stableId = stableId
            )
        }

        val cards = ArrayList<StableCardImport>(cardArray.length())
        val cardIds = HashSet<String>()
        val usernames = HashSet<String>()
        for (i in 0 until cardArray.length()) {
            val item = cardArray.getJSONObject(i)
            val stableId = requiredUuid(item, "stableId")
            require(cardIds.add(stableId)) { "النسخة تحتوي UUID مكررًا لكارت" }
            val categoryStableId = requiredUuid(item, "categoryStableId")
            require(categoryStableId in categoryIds) { "يوجد كارت يشير إلى فئة غير موجودة في النسخة" }
            val name = requiredString(item, "name")
            val password = requiredString(item, "password")
            require(name.isNotBlank() && password.isNotBlank()) { "اسم المستخدم وكلمة المرور مطلوبان لكل كارت" }
            val usernameKey = categoryStableId + ":" + sqliteNoCaseKey(name)
            require(usernames.add(usernameKey)) { "النسخة تحتوي اسم مستخدم مكررًا داخل الفئة نفسها" }
            val status = requiredString(item, "status")
            require(status == CardStatus.AVAILABLE.name || status == CardStatus.ISSUED.name || status == CardStatus.TRASH.name) {
                "حالة كارت غير معروفة في النسخة"
            }
            cards += StableCardImport(
                categoryStableId = categoryStableId,
                card = CardEntity(
                    categoryId = 0,
                    name = name,
                    password = password,
                    plan = requiredString(item, "plan"),
                    status = status,
                    issuedAt = optionalNonNegativeLong(item, "issuedAt"),
                    createdAt = requiredNonNegativeLong(item, "createdAt"),
                    stableId = stableId
                )
            )
        }
        return ParsedV3(categories, cards)
    }

    private fun parseV2(root: JSONObject): ParsedV2 {
        val categoryArray = requiredArray(root, "categories")
        val cardArray = requiredArray(root, "cards")
        require(categoryArray.length() <= MAX_CATEGORIES) { "عدد الفئات يتجاوز الحد المسموح" }
        require(cardArray.length() <= MAX_CARDS) { "عدد الكروت يتجاوز الحد المسموح" }

        val categories = ArrayList<BackupCategoryImport>(categoryArray.length())
        val categoryIds = HashSet<Long>()
        for (i in 0 until categoryArray.length()) {
            val item = categoryArray.getJSONObject(i)
            val oldId = requiredPositiveLong(item, "id")
            require(categoryIds.add(oldId)) { "النسخة تحتوي معرف فئة مكررًا" }
            val name = requiredString(item, "name")
            require(name.isNotBlank()) { "اسم الفئة لا يمكن أن يكون فارغًا" }
            categories += BackupCategoryImport(
                oldId = oldId,
                category = CategoryEntity(
                    name = name,
                    colorArgb = requiredInt(item, "colorArgb"),
                    sortOrder = requiredInt(item, "sortOrder"),
                    createdAt = requiredNonNegativeLong(item, "createdAt")
                )
            )
        }

        val cards = ArrayList<BackupCardImport>(cardArray.length())
        val cardIds = HashSet<Long>()
        val usernames = HashSet<String>()
        for (i in 0 until cardArray.length()) {
            val item = cardArray.getJSONObject(i)
            val oldCardId = requiredPositiveLong(item, "id")
            require(cardIds.add(oldCardId)) { "النسخة تحتوي معرف كارت مكررًا" }
            val oldCategoryId = requiredPositiveLong(item, "categoryId")
            require(oldCategoryId in categoryIds) { "يوجد كارت يشير إلى فئة غير موجودة في النسخة" }
            val name = requiredString(item, "name")
            val password = requiredString(item, "password")
            require(name.isNotBlank() && password.isNotBlank()) { "اسم المستخدم وكلمة المرور مطلوبان لكل كارت" }
            require(usernames.add(oldCategoryId.toString() + ":" + sqliteNoCaseKey(name))) {
                "النسخة تحتوي اسم مستخدم مكررًا داخل الفئة نفسها"
            }
            val status = requiredString(item, "status")
            require(status == CardStatus.AVAILABLE.name || status == CardStatus.ISSUED.name || status == CardStatus.TRASH.name) {
                "حالة كارت غير معروفة في النسخة"
            }
            cards += BackupCardImport(
                oldCategoryId = oldCategoryId,
                card = CardEntity(
                    categoryId = oldCategoryId,
                    name = name,
                    password = password,
                    plan = requiredString(item, "plan"),
                    status = status,
                    issuedAt = optionalNonNegativeLong(item, "issuedAt"),
                    createdAt = requiredNonNegativeLong(item, "createdAt")
                )
            )
        }
        return ParsedV2(categories, cards)
    }

    private fun requiredArray(root: JSONObject, key: String): JSONArray {
        require(root.has(key) && !root.isNull(key)) { "الحقل $key مفقود" }
        return root.get(key) as? JSONArray ?: throw IllegalArgumentException("الحقل $key يجب أن يكون مصفوفة")
    }

    private fun requiredString(root: JSONObject, key: String): String {
        require(root.has(key) && !root.isNull(key)) { "الحقل $key مفقود" }
        return root.get(key) as? String ?: throw IllegalArgumentException("الحقل $key يجب أن يكون نصًا")
    }

    private fun requiredNumber(root: JSONObject, key: String): Number {
        require(root.has(key) && !root.isNull(key)) { "الحقل $key مفقود" }
        return root.get(key) as? Number ?: throw IllegalArgumentException("الحقل $key يجب أن يكون رقمًا")
    }

    private fun requiredLong(root: JSONObject, key: String): Long {
        val number = requiredNumber(root, key)
        return try {
            BigDecimal(number.toString()).longValueExact()
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("الحقل " + key + " يجب أن يكون عددًا صحيحًا ضمن النطاق")
        } catch (_: NumberFormatException) {
            throw IllegalArgumentException("الحقل " + key + " يجب أن يكون عددًا صحيحًا")
        }
    }

    private fun requiredInt(root: JSONObject, key: String): Int {
        val value = requiredLong(root, key)
        require(value in Int.MIN_VALUE..Int.MAX_VALUE) { "الحقل $key خارج النطاق" }
        return value.toInt()
    }

    private fun requiredNonNegativeLong(root: JSONObject, key: String): Long =
        requiredLong(root, key).also { require(it >= 0) { "الحقل $key لا يمكن أن يكون سالبًا" } }

    private fun requiredPositiveLong(root: JSONObject, key: String): Long =
        requiredLong(root, key).also { require(it > 0) { "الحقل $key يجب أن يكون موجبًا" } }

    private fun optionalNonNegativeLong(root: JSONObject, key: String): Long? {
        require(root.has(key)) { "الحقل $key مفقود" }
        if (root.isNull(key)) return null
        return requiredNonNegativeLong(root, key)
    }

    private fun requiredUuid(root: JSONObject, key: String): String {
        val value = requiredString(root, key)
        val canonical = try {
            UUID.fromString(value).toString()
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("الحقل $key لا يحتوي UUID صالحًا")
        }
        require(canonical == value) { "الحقل $key يجب أن يحتوي UUID بصيغته القياسية lowercase" }
        return value
    }

    private fun sqliteNoCaseKey(value: String): String = buildString(value.length) {
        value.forEach { char ->
            append(if (char in 'A'..'Z') (char.code + 32).toChar() else char)
        }
    }

    private fun isWithinUtf8Limit(value: String, maximumBytes: Int): Boolean {
        var total = 0
        var index = 0
        while (index < value.length) {
            val current = value[index]
            val count = when {
                current.code <= 0x7F -> 1
                current.code <= 0x7FF -> 2
                Character.isHighSurrogate(current) -> {
                    if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) return false
                    index++
                    4
                }
                Character.isLowSurrogate(current) -> return false
                else -> 3
            }
            if (total > maximumBytes - count) return false
            total += count
            index++
        }
        return true
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}
