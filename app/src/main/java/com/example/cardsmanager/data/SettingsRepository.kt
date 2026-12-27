package com.example.cardsmanager.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import com.example.cardsmanager.domain.MessageTemplate
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal interface PinAttemptTimeSource {
    fun elapsedRealtimeMillis(): Long
    fun bootCount(): Int
}

private class AndroidPinAttemptTimeSource(
    private val context: Context
) : PinAttemptTimeSource {
    override fun elapsedRealtimeMillis(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Int = try {
        Settings.Global.getInt(
            context.contentResolver,
            Settings.Global.BOOT_COUNT,
            -1
        )
    } catch (_: Exception) {
        -1
    }
}

class SettingsRepository internal constructor(
    context: Context,
    private val pinAttemptTimeSource: PinAttemptTimeSource = AndroidPinAttemptTimeSource(context)
) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("hotspot_cards_prefs", Context.MODE_PRIVATE)

    // A process-local fallback keeps verification fail-closed if SharedPreferences cannot commit.
    private var fallbackLockoutUntilElapsedMs: Long = 0L

    companion object {
        private const val KEY_MESSAGE_TEMPLATE = "message_template"
        private const val KEY_LOW_STOCK_THRESHOLD = "low_stock_threshold"
        private const val KEY_THEME_MODE = "theme_mode" // SYSTEM, LIGHT, DARK
        private const val KEY_PIN_LOCK_ENABLED = "pin_lock_enabled"
        private const val KEY_SAVED_PIN = "saved_pin"
        private const val KEY_HAPTICS_ENABLED = "haptics_enabled"

        private const val KEY_PIN_FAILED_ATTEMPTS = "pin_failed_attempts"
        private const val KEY_PIN_LOCKOUT_UNTIL_ELAPSED = "pin_lockout_until_elapsed"
        private const val KEY_PIN_LOCKOUT_BOOT_COUNT = "pin_lockout_boot_count"
        private const val PIN_LOCKOUT_THRESHOLD = 5
        private const val PIN_MAX_FAILED_ATTEMPTS = 10
        private const val PIN_LOCKOUT_BASE_MS = 30_000L
        private const val PIN_LOCKOUT_MAX_MS = 600_000L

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

        synchronized(prefs) {
            val committed = prefs.edit()
                .putString(KEY_SAVED_PIN, hashPin(pin))
                .putInt(KEY_PIN_FAILED_ATTEMPTS, 0)
                .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, 0L)
                .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, pinAttemptTimeSource.bootCount())
                .commit()
            if (!committed) {
                fallbackLockoutUntilElapsedMs =
                    pinAttemptTimeSource.elapsedRealtimeMillis() + PIN_LOCKOUT_MAX_MS
                throw IllegalStateException("تعذر حفظ إعدادات PIN بأمان")
            }
            fallbackLockoutUntilElapsedMs = 0L
        }
    }

    fun verifyPin(input: String): Boolean = synchronized(prefs) {
        if (input.length != 4 || input.any { !it.isDigit() }) return@synchronized false
        if (pinLockoutRemainingMillisLocked() > 0L) return@synchronized false

        val saved = prefs.getString(KEY_SAVED_PIN, "") ?: ""
        if (saved.isEmpty()) return@synchronized false

        // Upgrade legacy plaintext PINs only after a successful verification.
        val isLegacyPin = !saved.startsWith(PIN_HASH_PREFIX)
        val matches = if (isLegacyPin) {
            val savedBytes = saved.toByteArray(Charsets.UTF_8)
            val inputBytes = input.toByteArray(Charsets.UTF_8)
            try {
                MessageDigest.isEqual(savedBytes, inputBytes)
            } finally {
                savedBytes.fill(0)
                inputBytes.fill(0)
            }
        } else {
            verifyHashedPin(saved, input)
        }

        if (matches) {
            // A valid PIN is accepted only if the persisted failure state can be cleared.
            if (isLegacyPin) {
                setPin(input)
            } else if (!clearPinAttemptStateLocked()) {
                return@synchronized false
            }
            true
        } else {
            recordPinFailureLocked()
            false
        }
    }

    private fun verifyHashedPin(saved: String, input: String): Boolean {
        return try {
            val parts = saved.split('

    fun getPinLockoutRemainingSeconds(): Long = synchronized(prefs) {
        val remainingMillis = pinLockoutRemainingMillisLocked()
        if (remainingMillis <= 0L) 0L else (remainingMillis + 999L) / 1_000L
    }

    private fun pinLockoutRemainingMillisLocked(): Long {
        val now = pinAttemptTimeSource.elapsedRealtimeMillis()
        val fallbackRemaining = (fallbackLockoutUntilElapsedMs - now).coerceAtLeast(0L)
        val failures = prefs.getInt(KEY_PIN_FAILED_ATTEMPTS, 0)
            .coerceIn(0, PIN_MAX_FAILED_ATTEMPTS)
        if (failures < PIN_LOCKOUT_THRESHOLD) return fallbackRemaining

        val currentBootCount = pinAttemptTimeSource.bootCount()
        val savedBootCount = prefs.getInt(KEY_PIN_LOCKOUT_BOOT_COUNT, currentBootCount)
        if (savedBootCount != currentBootCount) {
            // elapsedRealtime resets at reboot; re-arm the current tier instead of clearing it.
            val duration = pinLockoutDurationMillis(failures)
            val committed = prefs.edit()
                .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, now + duration)
                .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, currentBootCount)
                .commit()
            if (!committed) {
                fallbackLockoutUntilElapsedMs = now + PIN_LOCKOUT_MAX_MS
                return PIN_LOCKOUT_MAX_MS
            }
            fallbackLockoutUntilElapsedMs = 0L
            return duration
        }

        val storedRemaining = (
            prefs.getLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, 0L) - now
        ).coerceAtLeast(0L)
        return maxOf(storedRemaining, fallbackRemaining)
    }

    private fun recordPinFailureLocked() {
        val previousFailures = prefs.getInt(KEY_PIN_FAILED_ATTEMPTS, 0)
            .coerceIn(0, PIN_MAX_FAILED_ATTEMPTS)
        val failures = (previousFailures + 1).coerceAtMost(PIN_MAX_FAILED_ATTEMPTS)
        val duration = if (failures >= PIN_LOCKOUT_THRESHOLD) {
            pinLockoutDurationMillis(failures)
        } else {
            0L
        }
        val now = pinAttemptTimeSource.elapsedRealtimeMillis()
        val committed = prefs.edit()
            .putInt(KEY_PIN_FAILED_ATTEMPTS, failures)
            .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, if (duration > 0L) now + duration else 0L)
            .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, pinAttemptTimeSource.bootCount())
            .commit()
        if (!committed) {
            // If durable accounting fails, block this process rather than fail open.
            fallbackLockoutUntilElapsedMs = now + PIN_LOCKOUT_MAX_MS
        }
    }

    private fun clearPinAttemptStateLocked(): Boolean {
        val committed = prefs.edit()
            .putInt(KEY_PIN_FAILED_ATTEMPTS, 0)
            .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, 0L)
            .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, pinAttemptTimeSource.bootCount())
            .commit()
        if (committed) {
            fallbackLockoutUntilElapsedMs = 0L
        } else {
            fallbackLockoutUntilElapsedMs =
                pinAttemptTimeSource.elapsedRealtimeMillis() + PIN_LOCKOUT_MAX_MS
        }
        return committed
    }

    private fun pinLockoutDurationMillis(failures: Int): Long {
        if (failures < PIN_LOCKOUT_THRESHOLD) return 0L
        var duration = PIN_LOCKOUT_BASE_MS
        repeat((failures - PIN_LOCKOUT_THRESHOLD).coerceIn(0, 5)) {
            duration = (duration * 2L).coerceAtMost(PIN_LOCKOUT_MAX_MS)
        }
        return duration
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
)
            if (parts.size != 4 || parts[0] != PIN_HASH_PREFIX.removeSuffix("$")) {
                false
            } else {
                val iterations = parts[1].toInt()
                if (iterations !in MIN_PIN_ITERATIONS..MAX_PIN_ITERATIONS) {
                    false
                } else {
                    val salt = Base64.decode(parts[2], Base64.NO_WRAP)
                    val expected = Base64.decode(parts[3], Base64.NO_WRAP)
                    if (salt.size != PIN_SALT_BYTES || expected.size * 8 != PIN_HASH_BITS) {
                        false
                    } else {
                        val actual = derivePinHash(input, salt, iterations)
                        try {
                            MessageDigest.isEqual(expected, actual)
                        } finally {
                            actual.fill(0)
                            expected.fill(0)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getPinLockoutRemainingSeconds(): Long = synchronized(prefs) {
        val remainingMillis = pinLockoutRemainingMillisLocked()
        if (remainingMillis <= 0L) 0L else (remainingMillis + 999L) / 1_000L
    }

    private fun pinLockoutRemainingMillisLocked(): Long {
        val now = pinAttemptTimeSource.elapsedRealtimeMillis()
        val fallbackRemaining = (fallbackLockoutUntilElapsedMs - now).coerceAtLeast(0L)
        val failures = prefs.getInt(KEY_PIN_FAILED_ATTEMPTS, 0)
            .coerceIn(0, PIN_MAX_FAILED_ATTEMPTS)
        if (failures < PIN_LOCKOUT_THRESHOLD) return fallbackRemaining

        val currentBootCount = pinAttemptTimeSource.bootCount()
        val savedBootCount = prefs.getInt(KEY_PIN_LOCKOUT_BOOT_COUNT, currentBootCount)
        if (savedBootCount != currentBootCount) {
            // elapsedRealtime resets at reboot; re-arm the current tier instead of clearing it.
            val duration = pinLockoutDurationMillis(failures)
            val committed = prefs.edit()
                .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, now + duration)
                .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, currentBootCount)
                .commit()
            if (!committed) {
                fallbackLockoutUntilElapsedMs = now + PIN_LOCKOUT_MAX_MS
                return PIN_LOCKOUT_MAX_MS
            }
            fallbackLockoutUntilElapsedMs = 0L
            return duration
        }

        val storedRemaining = (
            prefs.getLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, 0L) - now
        ).coerceAtLeast(0L)
        return maxOf(storedRemaining, fallbackRemaining)
    }

    private fun recordPinFailureLocked() {
        val failures = (
            prefs.getInt(KEY_PIN_FAILED_ATTEMPTS, 0) + 1
        ).coerceAtMost(PIN_MAX_FAILED_ATTEMPTS)
        val duration = if (failures >= PIN_LOCKOUT_THRESHOLD) {
            pinLockoutDurationMillis(failures)
        } else {
            0L
        }
        val now = pinAttemptTimeSource.elapsedRealtimeMillis()
        val committed = prefs.edit()
            .putInt(KEY_PIN_FAILED_ATTEMPTS, failures)
            .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, if (duration > 0L) now + duration else 0L)
            .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, pinAttemptTimeSource.bootCount())
            .commit()
        if (!committed && duration > 0L) {
            fallbackLockoutUntilElapsedMs = now + PIN_LOCKOUT_MAX_MS
        }
    }

    private fun clearPinAttemptStateLocked(): Boolean {
        val committed = prefs.edit()
            .putInt(KEY_PIN_FAILED_ATTEMPTS, 0)
            .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, 0L)
            .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, pinAttemptTimeSource.bootCount())
            .commit()
        if (committed) {
            fallbackLockoutUntilElapsedMs = 0L
        } else {
            fallbackLockoutUntilElapsedMs =
                pinAttemptTimeSource.elapsedRealtimeMillis() + PIN_LOCKOUT_MAX_MS
        }
        return committed
    }

    private fun pinLockoutDurationMillis(failures: Int): Long {
        if (failures < PIN_LOCKOUT_THRESHOLD) return 0L
        var duration = PIN_LOCKOUT_BASE_MS
        repeat((failures - PIN_LOCKOUT_THRESHOLD).coerceIn(0, 5)) {
            duration = (duration * 2L).coerceAtMost(PIN_LOCKOUT_MAX_MS)
        }
        return duration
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
