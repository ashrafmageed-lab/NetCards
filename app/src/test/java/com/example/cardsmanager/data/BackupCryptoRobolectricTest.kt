package com.example.cardsmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupCryptoRobolectricTest {

    @Test
    fun encryptAndDecrypt_roundTripsPortableBackup() {
        val plain = """{"app":"HotspotCardsManager","version":2,"cards":[{"name":"user1","password":"secret"}]}"""

        val encrypted = BackupCrypto.encrypt(plain, "correct horse battery staple")

        assertTrue(BackupCrypto.isEncryptedBackup(encrypted))
        assertFalse(encrypted.contains("secret"))
        assertEquals(plain, BackupCrypto.decrypt(encrypted, "correct horse battery staple"))
    }

    @Test
    fun decrypt_rejectsIncorrectPassphrase() {
        val encrypted = BackupCrypto.encrypt("""{"version":2}""", "correct horse battery staple")

        var rejected = false
        try {
            BackupCrypto.decrypt(encrypted, "incorrect phrase")
        } catch (_: SecurityException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun decrypt_rejectsModifiedCiphertext() {
        val encrypted = BackupCrypto.encrypt("""{"version":2}""", "correct horse battery staple")
        val envelope = JSONObject(encrypted)
        val ciphertext = envelope.getString("ciphertext")
        val changed = envelope.put(
            "ciphertext",
            (if (ciphertext.first() == 'A') "B" else "A") + ciphertext.drop(1)
        ).toString()

        var rejected = false
        try {
            BackupCrypto.decrypt(changed, "correct horse battery staple")
        } catch (_: Exception) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test(expected = IllegalArgumentException::class)
    fun encrypt_rejectsShortPassphrase() {
        BackupCrypto.encrypt("""{"version":2}""", "short")
    }

    @Test
    fun decrypt_rejectsAuthenticatedMalformedUtf8InsteadOfReplacingBytes() {
        val encrypted = encryptRawPlaintext(byteArrayOf(0xC3.toByte(), 0x28), "correct horse battery staple")

        var rejected = false
        try {
            BackupCrypto.decrypt(encrypted, "correct horse battery staple")
        } catch (_: SecurityException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    private fun encryptRawPlaintext(plaintext: ByteArray, passphrase: String): String {
        val format = "netcards-encrypted-backup"
        val kdf = "PBKDF2WithHmacSHA256"
        val cipherName = "AES-256-GCM"
        val iterations = 600_000
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val passwordChars = passphrase.toCharArray()
        val spec = PBEKeySpec(passwordChars, salt, iterations, 256)
        val keyBytes = SecretKeyFactory.getInstance(kdf).generateSecret(spec).encoded
        val encrypted = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD("$format:3:$kdf:$iterations:$cipherName".toByteArray(Charsets.UTF_8))
            cipher.doFinal(plaintext)
        } finally {
            keyBytes.fill(0)
            spec.clearPassword()
            passwordChars.fill('\\u0000')
        }

        return JSONObject().apply {
            put("format", format)
            put("version", 3)
            put("kdf", kdf)
            put("iterations", iterations)
            put("cipher", cipherName)
            put("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
            put("nonce", android.util.Base64.encodeToString(nonce, android.util.Base64.NO_WRAP))
            put("ciphertext", android.util.Base64.encodeToString(encrypted, android.util.Base64.NO_WRAP))
        }.toString()
    }

    @Test
    fun plaintextLegacyBackupIsNotDetectedAsEncrypted() {
        assertFalse(BackupCrypto.isEncryptedBackup("""{"app":"HotspotCardsManager","version":2}"""))
    }
}
