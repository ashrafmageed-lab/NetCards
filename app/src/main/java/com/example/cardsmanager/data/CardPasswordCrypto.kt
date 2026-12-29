package com.example.cardsmanager.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Per-install encryption for card credentials stored in Room.
 * Each ciphertext is authenticated against the card's immutable stable UUID.
 * Portable backups continue to use BackupCrypto and a user-supplied passphrase.
 */
object CardPasswordCrypto {
    private const val KEY_ALIAS = "netcards.card-passwords.aes-gcm.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val VERSION = 1
    private val MAGIC = byteArrayOf(0x4E, 0x43, 0x50, 0x57) // NCPW
    private val AAD_PREFIX = "NetCards++:cards.password:v1:".toByteArray(Charsets.UTF_8)

    @Volatile
    private var keyProvider: () -> SecretKey = { getOrCreateAndroidKey() }

    @Volatile
    private var cachedAndroidKey: SecretKey? = null

    fun encrypt(plaintext: String, cardStableId: String): ByteArray {
        val stableIdBytes = validateStableId(cardStableId)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        cipher.updateAAD(AAD_PREFIX + stableIdBytes)
        val nonce = cipher.iv
        check(nonce.size == NONCE_BYTES) { "Unexpected AES-GCM nonce size" }
        val plaintextBytes = plaintext.toByteArray(StandardCharsets.UTF_8)
        val ciphertext = try {
            cipher.doFinal(plaintextBytes)
        } finally {
            plaintextBytes.fill(0)
        }

        return ByteArray(MAGIC.size + 1 + 1 + stableIdBytes.size + nonce.size + ciphertext.size).also { output ->
            var offset = 0
            MAGIC.copyInto(output, offset)
            offset += MAGIC.size
            output[offset++] = VERSION.toByte()
            output[offset++] = stableIdBytes.size.toByte()
            stableIdBytes.copyInto(output, offset)
            offset += stableIdBytes.size
            nonce.copyInto(output, offset)
            offset += nonce.size
            ciphertext.copyInto(output, offset)
        }
    }

    fun decrypt(envelope: ByteArray): CardPasswordValue {
        val minimumSize = MAGIC.size + 1 + 1 + 36 + NONCE_BYTES + TAG_BITS / 8
        require(envelope.size >= minimumSize) {
            "بيانات كلمة المرور المشفرة غير مكتملة"
        }
        require(envelope.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            "تنسيق كلمة المرور المشفرة غير معروف"
        }

        var offset = MAGIC.size
        require((envelope[offset++].toInt() and 0xFF) == VERSION) {
            "إصدار تشفير كلمة المرور غير مدعوم"
        }
        val stableIdLength = envelope[offset++].toInt() and 0xFF
        require(stableIdLength == 36 && envelope.size >= offset + stableIdLength + NONCE_BYTES + TAG_BITS / 8) {
            "هوية الكارت داخل بيانات التشفير غير صالحة"
        }
        val stableIdBytes = envelope.copyOfRange(offset, offset + stableIdLength)
        val stableId = String(stableIdBytes, StandardCharsets.UTF_8)
        validateStableId(stableId)
        offset += stableIdLength

        val nonce = envelope.copyOfRange(offset, offset + NONCE_BYTES)
        offset += NONCE_BYTES
        val ciphertext = envelope.copyOfRange(offset, envelope.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(AAD_PREFIX + stableIdBytes)

        val plaintext = try {
            cipher.doFinal(ciphertext)
        } catch (error: AEADBadTagException) {
            throw SecurityException("تعذر التحقق من سلامة كلمة المرور أو هوية الكارت أو مفتاح الجهاز", error)
        }
        return try {
            val decoded = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(plaintext))
                .toString()
            CardPasswordValue(stableId, decoded)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun validateStableId(value: String): ByteArray {
        val canonical = try {
            UUID.fromString(value).toString()
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Card password encryption requires a valid stable UUID")
        }
        require(canonical == value) { "Card stable UUID must be canonical lowercase text" }
        return value.toByteArray(StandardCharsets.UTF_8)
    }

    @Synchronized
    private fun getOrCreateAndroidKey(): SecretKey {
        cachedAndroidKey?.let { return it }
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
            cachedAndroidKey = it
            return it
        }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey().also { cachedAndroidKey = it }
    }

    /**
     * Test-only seam. Production callers must leave this unset so the Android
     * Keystore-backed provider remains in use.
     */
    internal fun setKeyProviderForTests(provider: (() -> SecretKey)?) {
        keyProvider = provider ?: { getOrCreateAndroidKey() }
    }
}

class CardPasswordConverters {
    @androidx.room.TypeConverter
    fun encryptForRoom(value: CardPasswordValue): ByteArray =
        CardPasswordCrypto.encrypt(value.plaintext, value.cardStableId)

    @androidx.room.TypeConverter
    fun decryptFromRoom(value: ByteArray): CardPasswordValue =
        CardPasswordCrypto.decrypt(value)
}
