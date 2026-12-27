package com.example.cardsmanager.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Authenticates the local PIN-attempt record. This protects record integrity,
 * not rollback: an older record with a valid MAC cannot be distinguished from
 * the current record without a hardware-backed monotonic counter.
 */
internal interface PinAttemptStateMac {
    fun hasKey(): Boolean
    fun sign(payload: ByteArray): ByteArray
    fun verify(payload: ByteArray, signature: ByteArray): Boolean
}

internal class AndroidKeystorePinAttemptStateMac : PinAttemptStateMac {
    override fun hasKey(): Boolean = loadKeyStore().let { keyStore ->
        keyStore.containsAlias(KEY_ALIAS) && keyStore.getKey(KEY_ALIAS, null) is SecretKey
    }

    override fun sign(payload: ByteArray): ByteArray {
        return try {
            calculateMac(payload, getOrCreateKey())
        } catch (error: KeyPermanentlyInvalidatedException) {
            // Replace an unusable per-install key so the caller can persist its current state.
            // When authentication failed, SettingsRepository supplies the bounded fail-closed state.
            synchronized(KEY_LOCK) {
                loadKeyStore().deleteEntry(KEY_ALIAS)
                calculateMac(payload, generateKey())
            }
        }
    }

    override fun verify(payload: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != MAC_BYTES) return false
        val key = getExistingKey() ?: return false
        val expected = calculateMac(payload, key)
        return try {
            MessageDigest.isEqual(expected, signature)
        } finally {
            expected.fill(0)
        }
    }

    private fun getExistingKey(): SecretKey? {
        val keyStore = loadKeyStore()
        if (!keyStore.containsAlias(KEY_ALIAS)) return null
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey = synchronized(KEY_LOCK) {
        getExistingKey() ?: generateKey()
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setKeySize(256)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun calculateMac(payload: ByteArray, key: SecretKey): ByteArray {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(key)
        return mac.doFinal(payload)
    }

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val HMAC_SHA256 = "HmacSHA256"
        const val KEY_ALIAS = "netcards.pin-attempt-state.hmac.v1"
        const val MAC_BYTES = 32
        val KEY_LOCK = Any()
    }
}
