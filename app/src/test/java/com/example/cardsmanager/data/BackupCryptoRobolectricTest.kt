package com.example.cardsmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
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
    fun plaintextLegacyBackupIsNotDetectedAsEncrypted() {
        assertFalse(BackupCrypto.isEncryptedBackup("""{"app":"HotspotCardsManager","version":2}"""))
    }
}
