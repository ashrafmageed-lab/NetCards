package com.example.cardsmanager.data

import javax.crypto.spec.SecretKeySpec

internal object TestCardPasswordKeys {
    private val keyBytes = ByteArray(32) { index -> (index + 1).toByte() }

    fun install() {
        CardPasswordCrypto.setKeyProviderForTests {
            SecretKeySpec(keyBytes.copyOf(), "AES")
        }
    }

    fun reset() {
        CardPasswordCrypto.setKeyProviderForTests(null)
    }
}
