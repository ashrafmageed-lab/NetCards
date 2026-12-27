package com.example.cardsmanager.data

import android.util.Base64
import java.security.SecureRandom
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/**
 * Portable backup encryption. The passphrase is never persisted by the app.
 * AES-GCM authenticates both the ciphertext and the format parameters.
 */
object BackupCrypto {
    private const val FORMAT = "netcards-encrypted-backup"
    private const val VERSION = 3
    private const val KDF = "PBKDF2WithHmacSHA256"
    private const val CIPHER = "AES-256-GCM"
    private const val ITERATIONS = 600_000
    private const val MIN_ITERATIONS = 300_000
    private const val MAX_ITERATIONS = 1_000_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    fun isEncryptedBackup(json: String): Boolean = try {
        val root = JSONObject(json)
        root.optString("format") == FORMAT && root.optInt("version") == VERSION
    } catch (_: Exception) {
        false
    }

    fun encrypt(plainJson: String, passphrase: String): String {
        require(passphrase.length >= 12) { "يجب أن تتكون عبارة التشفير من 12 حرفًا على الأقل" }
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val nonce = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(passphrase, salt, ITERATIONS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad(ITERATIONS))
        val plaintextBytes = plainJson.toByteArray(Charsets.UTF_8)
        val encrypted = try {
            cipher.doFinal(plaintextBytes)
        } finally {
            plaintextBytes.fill(0)
        }

        return JSONObject().apply {
            put("format", FORMAT)
            put("version", VERSION)
            put("kdf", KDF)
            put("iterations", ITERATIONS)
            put("cipher", CIPHER)
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("nonce", Base64.encodeToString(nonce, Base64.NO_WRAP))
            put("ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }.toString(2)
    }

    fun decrypt(envelopeJson: String, passphrase: String): String {
        require(passphrase.isNotEmpty()) { "أدخل عبارة تشفير النسخة الاحتياطية" }
        val root = JSONObject(envelopeJson)
        require(root.optString("format") == FORMAT && root.optInt("version") == VERSION) {
            "تنسيق النسخة المشفرة غير مدعوم"
        }
        require(root.optString("kdf") == KDF && root.optString("cipher") == CIPHER) {
            "خوارزمية تشفير النسخة غير مدعومة"
        }
        val iterations = root.getInt("iterations")
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "إعدادات اشتقاق المفتاح غير آمنة أو غير مدعومة" }
        val salt = Base64.decode(root.getString("salt"), Base64.NO_WRAP)
        val nonce = Base64.decode(root.getString("nonce"), Base64.NO_WRAP)
        val ciphertext = Base64.decode(root.getString("ciphertext"), Base64.NO_WRAP)
        require(salt.size == SALT_BYTES && nonce.size == NONCE_BYTES && ciphertext.size >= 16) {
            "بيانات النسخة المشفرة غير مكتملة"
        }

        val plaintextBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt, iterations), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad(iterations))
            cipher.doFinal(ciphertext)
        } catch (_: AEADBadTagException) {
            throw SecurityException("عبارة التشفير غير صحيحة أو تم العبث بملف النسخة الاحتياطية")
        }

        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plaintextBytes))
                .toString()
        } catch (_: CharacterCodingException) {
            throw SecurityException("محتوى النسخة المشفرة يحتوي نص UTF-8 غير صالح")
        } finally {
            plaintextBytes.fill(0)
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val passwordChars = passphrase.toCharArray()
        val spec = PBEKeySpec(passwordChars, salt, iterations, KEY_BITS)
        return try {
            val keyBytes = SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
            try {
                SecretKeySpec(keyBytes, "AES")
            } finally {
                keyBytes.fill(0)
            }
        } finally {
            spec.clearPassword()
            passwordChars.fill('\u0000')
        }
    }

    private fun aad(iterations: Int): ByteArray =
        "$FORMAT:$VERSION:$KDF:$iterations:$CIPHER".toByteArray(Charsets.UTF_8)
}
