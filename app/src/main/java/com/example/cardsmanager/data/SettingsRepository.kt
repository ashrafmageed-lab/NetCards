package com.example.cardsmanager.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.example.cardsmanager.domain.MessageTemplate
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("hotspot_cards_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_MESSAGE_TEMPLATE = "message_template"
        private const val KEY_LOW_STOCK_THRESHOLD = "low_stock_threshold"
        private const val KEY_THEME_MODE = "theme_mode" // SYSTEM, LIGHT, DARK
        private const val KEY_PIN_LOCK_ENABLED = "pin_lock_enabled"
        private const val KEY_SAVED_PIN = "saved_pin"
        private const val KEY_HAPTICS_ENABLED = "haptics_enabled"
        private const val PIN_HASH_PREFIX = "pbkdf2_sha256$"
        private const val PIN_ITERATIONS = 120_000
        private const val MIN_PIN_ITERATIONS = 100_000
        private const val MAX_PIN_ITERATIONS = 1_000_000
        private const val PIN_SALT_BYTES = 16
        private const val PIN_HASH_BITS = 256
    }

    private val _messageTemplate = MutableStateFlow(
        prefs.getString(KEY_MESSAGE_TEMPLATE, MessageTemplate.DEFAULT_TEMPLATE)
            ?: MessageTemplate.DEFAULT_TEMPLATE
    )
    val messageTemplate: StateFlow<String> = _messageTemplate.asStateFlow()

    private val _lowStockThreshold = MutableStateFlow(
        prefs.getInt(KEY_LOW_STOCK_THRESHOLD, 5)
    )
    val lowStockThreshold: StateFlow<Int> = _lowStockThreshold.asStateFlow()

    private val _themeMode = MutableStateFlow(
        prefs.getString(KEY_THEME_MODE, "SYSTEM") ?: "SYSTEM"
    )
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _pinLockEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_PIN_LOCK_ENABLED, false)
    )
    val pinLockEnabled: StateFlow<Boolean> = _pinLockEnabled.asStateFlow()

    private val _hapticsEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_HAPTICS_ENABLED, true)
    )
    val hapticsEnabled: StateFlow<Boolean> = _hapticsEnabled.asStateFlow()

    fun updateMessageTemplate(newTemplate: String) {
        prefs.edit().putString(KEY_MESSAGE_TEMPLATE, newTemplate).apply()
        _messageTemplate.value = newTemplate
    }

    fun resetMessageTemplate() {
        updateMessageTemplate(MessageTemplate.DEFAULT_TEMPLATE)
    }

    fun updateLowStockThreshold(threshold: Int) {
        val safeThreshold = threshold.coerceAtLeast(1)
        prefs.edit().putInt(KEY_LOW_STOCK_THRESHOLD, safeThreshold).apply()
        _lowStockThreshold.value = safeThreshold
    }

    fun updateThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
        _themeMode.value = mode
    }

    fun setPin(pin: String) {
        if (pin.length != 4 || pin.any { !it.isDigit() }) return
        prefs.edit().putString(KEY_SAVED_PIN, hashPin(pin)).apply()
    }

    fun verifyPin(input: String): Boolean {
        if (input.length != 4 || input.any { !it.isDigit() }) return false
        val saved = prefs.getString(KEY_SAVED_PIN, "") ?: ""
        if (saved.isEmpty()) return false

        // Upgrade legacy plaintext PINs after the first successful verification.
        if (!saved.startsWith(PIN_HASH_PREFIX)) {
            val savedBytes = saved.toByteArray(Charsets.UTF_8)
            val inputBytes = input.toByteArray(Charsets.UTF_8)
            val matches = try {
                MessageDigest.isEqual(savedBytes, inputBytes)
            } finally {
                savedBytes.fill(0)
                inputBytes.fill(0)
            }
            if (matches) setPin(input)
            return matches
        }

        return try {
            val parts = saved.split('$')
            if (parts.size != 4 || parts[0] != PIN_HASH_PREFIX.removeSuffix("$")) {
                return false
            }
            val iterations = parts[1].toInt()
            if (iterations !in MIN_PIN_ITERATIONS..MAX_PIN_ITERATIONS) return false

            val salt = Base64.decode(parts[2], Base64.NO_WRAP)
            val expected = Base64.decode(parts[3], Base64.NO_WRAP)
            if (salt.size != PIN_SALT_BYTES || expected.size * 8 != PIN_HASH_BITS) {
                return false
            }

            val actual = derivePinHash(input, salt, iterations)
            try {
                MessageDigest.isEqual(expected, actual)
            } finally {
                actual.fill(0)
                expected.fill(0)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun hashPin(pin: String): String {
        val salt = ByteArray(PIN_SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = derivePinHash(pin, salt, PIN_ITERATIONS)
        return try {
            "$PIN_HASH_PREFIX$PIN_ITERATIONS$" +
                Base64.encodeToString(salt, Base64.NO_WRAP) + "$" +
                Base64.encodeToString(hash, Base64.NO_WRAP)
        } finally {
            hash.fill(0)
        }
    }

    private fun derivePinHash(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val passwordChars = pin.toCharArray()
        val spec = PBEKeySpec(passwordChars, salt, iterations, PIN_HASH_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            passwordChars.fill('\u0000')
        }
    }

    fun hasPin(): Boolean {
        return (prefs.getString(KEY_SAVED_PIN, "") ?: "").isNotEmpty()
    }

    fun setPinLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PIN_LOCK_ENABLED, enabled).apply()
        _pinLockEnabled.value = enabled
    }

    fun setHapticsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAPTICS_ENABLED, enabled).apply()
        _hapticsEnabled.value = enabled
    }
}
