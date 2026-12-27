package com.example.cardsmanager.data

import java.security.KeyStore
import javax.crypto.SecretKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class PinAttemptStateMacInstrumentedTest {

    @Test
    fun keystoreHmac_roundTripsAndRejectsModifiedPayloadAndSignature() {
        val protector = AndroidKeystorePinAttemptStateMac()
        val payload = byteArrayOf(1, 2, 3, 4, 5)

        val signature = protector.sign(payload)

        assertTrue(protector.hasKey())
        assertTrue(protector.verify(payload, signature))
        assertFalse(protector.verify(payload + 1, signature))

        val modifiedSignature = signature.copyOf().also {
            it[0] = (it[0].toInt() xor 1).toByte()
        }
        assertFalse(protector.verify(payload, modifiedSignature))

        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "netcards.pin-attempt-state.hmac.v1"
        val storedKey = keyStore.getKey(alias, null) as SecretKey
        assertNull("Keystore HMAC key must not be exportable", storedKey.encoded)

        // Simulate per-install key loss. The protector must create a new non-exportable key.
        keyStore.deleteEntry(alias)
        assertFalse(protector.hasKey())
        val signatureAfterKeyLoss = protector.sign(payload)
        assertTrue(protector.verify(payload, signatureAfterKeyLoss))
        val refreshedKeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val recreatedKey = refreshedKeyStore.getKey(alias, null) as SecretKey
        assertNull("Recreated Keystore HMAC key must not be exportable", recreatedKey.encoded)
    }
}
