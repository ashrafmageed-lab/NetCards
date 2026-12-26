package com.example.cardsmanager.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Per-install encryption for card credentials stored in Room.
 *
 * The AES key is non-exportable and held by Android Keystore. Portable backups
 * continue to use BackupCrypto and a user-supplied passphrase.
 */
object CardPasswordCrypto {
    private const val KEY_ALIAS = "netcards.card-passwords.aes-gcm.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val VERSION = 1
    private val MAGIC = byteArrayOf(0x4E, 0x43, 0x50, 0x57) // NCPW
    private val AAD = "NetCards++:cards.password:v1".toByteArray(Charsets.UTF_8)

    @Volatile
    private var keyProvider: () -> SecretKey = { getOrCreateAndroidKey() }

    @Volatile
    private var cachedAndroidKey: SecretKey? = null

    fun encrypt(plaintext: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        cipher.updateAAD(AAD)
        val nonce = cipher.iv
        check(nonce.size == NONCE_BYTES) { "Unexpected AES-GCM nonce size" }
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))

        return ByteArray(MAGIC.size + 1 + nonce.size + ciphertext.size).also { output ->
            MAGIC.copyInto(output, 0)
            output[MAGIC.size] = VERSION.toByte()
            nonce.copyInto(output, MAGIC.size + 1)
            ciphertext.copyInto(output, MAGIC.size + 1 + nonce.size)
        }
    }

    fun decrypt(envelope: ByteArray): String {
        val headerSize = MAGIC.size + 1 + NONCE_BYTES
        require(envelope.size >= headerSize + TAG_BITS / 8) {
            "بيانات كلمة المرور المشفرة غير مكتملة"
        }
        require(envelope.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            "تنسيق كلمة المرور المشفرة غير معروف"
        }
        require((envelope[MAGIC.size].toInt() and 0xFF) == VERSION) {
            "إصدار تشفير كلمة المرور غير مدعوم"
        }

        val nonceStart = MAGIC.size + 1
        val nonce = envelope.copyOfRange(nonceStart, nonceStart + NONCE_BYTES)
        val ciphertext = envelope.copyOfRange(nonceStart + NONCE_BYTES, envelope.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(AAD)

        val plaintext = try {
            cipher.doFinal(ciphertext)
        } catch (error: AEADBadTagException) {
            throw SecurityException("تعذر التحقق من سلامة كلمة المرور أو مفتاح تشفير الجهاز", error)
        }
        return StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(plaintext))
            .toString()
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
    fun encryptForRoom(value: String): ByteArray = CardPasswordCrypto.encrypt(value)

    @androidx.room.TypeConverter
    fun decryptFromRoom(value: ByteArray): String = CardPasswordCrypto.decrypt(value)
}
