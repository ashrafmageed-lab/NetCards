package com.example.cardsmanager.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import com.example.cardsmanager.domain.MessageTemplate
import java.nio.ByteBuffer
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
    private val pinAttemptTimeSource: PinAttemptTimeSource = AndroidPinAttemptTimeSource(context),
    private val pinAttemptStateMac: PinAttemptStateMac = AndroidKeystorePinAttemptStateMac()
) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("hotspot_cards_prefs", Context.MODE_PRIVATE)

    // Process-local fail-closed fallback is used only when authenticated persistence is unavailable.
    private var fallbackLockoutUntilElapsedMs: Long = 0L

    private data class PinAttemptState(
        val failedAttempts: Int,
        val lockoutUntilElapsedMs: Long,
        val bootCount: Int,
        val sequence: Long
    )

    companion object {
        private const val KEY_MESSAGE_TEMPLATE = "message_template"
        private const val KEY_LOW_STOCK_THRESHOLD = "low_stock_threshold"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_PIN_LOCK_ENABLED = "pin_lock_enabled"
        private const val KEY_SAVED_PIN = "saved_pin"
        private const val KEY_HAPTICS_ENABLED = "haptics_enabled"

        // Legacy, unsigned TASK-0048 fields. Read once during migration, then removed atomically.
        private const val LEGACY_KEY_PIN_FAILED_ATTEMPTS = "pin_failed_attempts"
        private const val LEGACY_KEY_PIN_LOCKOUT_UNTIL_ELAPSED = "pin_lockout_until_elapsed"
        private const val LEGACY_KEY_PIN_LOCKOUT_BOOT_COUNT = "pin_lockout_boot_count"

        private const val KEY_PIN_ATTEMPT_RECORD = "pin_attempt_state_v1"
        private const val KEY_PIN_ATTEMPT_MAC = "pin_attempt_state_mac_v1"
        private const val PIN_ATTEMPT_RECORD_VERSION = 1
        private const val PIN_ATTEMPT_RECORD_BYTES = 28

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
            val state = loadPinAttemptStateLocked()
            val reset = state.copy(
                failedAttempts = 0,
                lockoutUntilElapsedMs = 0L,
                bootCount = pinAttemptTimeSource.bootCount(),
                sequence = nextSequence(state.sequence)
            )
            val hashedPin = hashPin(pin)
            val committed = persistPinAttemptStateLocked(reset) { editor ->
                editor.putString(KEY_SAVED_PIN, hashedPin)
            }
            if (!committed) {
                armFallbackLockoutLocked()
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
            val parts = saved.split('$')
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
        val state = loadPinAttemptStateLocked()
        val fallbackRemaining = (fallbackLockoutUntilElapsedMs - now).coerceAtLeast(0L)
        if (state.failedAttempts < PIN_LOCKOUT_THRESHOLD) return fallbackRemaining

        val currentBootCount = pinAttemptTimeSource.bootCount()
        if (state.bootCount != currentBootCount) {
            val duration = pinLockoutDurationMillis(state.failedAttempts)
            val rearmed = state.copy(
                lockoutUntilElapsedMs = safeAdd(now, duration),
                bootCount = currentBootCount,
                sequence = nextSequence(state.sequence)
            )
            if (!persistPinAttemptStateLocked(rearmed)) {
                armFallbackLockoutLocked()
                return PIN_LOCKOUT_MAX_MS
            }
            fallbackLockoutUntilElapsedMs = 0L
            return duration
        }

        val storedRemaining = (state.lockoutUntilElapsedMs - now)
            .coerceIn(0L, PIN_LOCKOUT_MAX_MS)
        return maxOf(storedRemaining, fallbackRemaining)
    }

    private fun loadPinAttemptStateLocked(): PinAttemptState {
        val encodedRecord = try {
            prefs.getString(KEY_PIN_ATTEMPT_RECORD, null)
        } catch (_: Exception) {
            null
        }
        val encodedMac = try {
            prefs.getString(KEY_PIN_ATTEMPT_MAC, null)
        } catch (_: Exception) {
            null
        }
        val keyExists = try {
            pinAttemptStateMac.hasKey()
        } catch (_: Exception) {
            armFallbackLockoutLocked()
            return failClosedState()
        }

        if (encodedRecord == null && encodedMac == null && !keyExists) {
            // Migrate TASK-0048's unsigned state conservatively. An active legacy lockout
            // is restarted at the maximum tier because its old deadline was not authenticated.
            val legacyFailures = try {
                prefs.getInt(LEGACY_KEY_PIN_FAILED_ATTEMPTS, 0)
                    .coerceIn(0, PIN_MAX_FAILED_ATTEMPTS)
            } catch (_: Exception) {
                PIN_MAX_FAILED_ATTEMPTS
            }
            val legacyDeadline = try {
                prefs.getLong(LEGACY_KEY_PIN_LOCKOUT_UNTIL_ELAPSED, 0L)
            } catch (_: Exception) {
                Long.MAX_VALUE
            }
            val legacyStateNeedsCooldown =
                legacyFailures >= PIN_LOCKOUT_THRESHOLD || legacyDeadline != 0L
            val migratedFailures = if (legacyStateNeedsCooldown) {
                maxOf(legacyFailures, PIN_LOCKOUT_THRESHOLD)
            } else {
                legacyFailures
            }
            val now = pinAttemptTimeSource.elapsedRealtimeMillis()
            val migrated = PinAttemptState(
                failedAttempts = migratedFailures,
                lockoutUntilElapsedMs = if (legacyStateNeedsCooldown) {
                    safeAdd(now, PIN_LOCKOUT_MAX_MS)
                } else {
                    0L
                },
                bootCount = pinAttemptTimeSource.bootCount(),
                sequence = 1L
            )
            if (persistPinAttemptStateLocked(migrated)) {
                fallbackLockoutUntilElapsedMs = 0L
            } else {
                armFallbackLockoutLocked()
            }
            return migrated
        }

        if (encodedRecord == null || encodedMac == null || !keyExists) {
            return failClosedState()
        }

        return try {
            val payload = Base64.decode(encodedRecord, Base64.NO_WRAP)
            val signature = Base64.decode(encodedMac, Base64.NO_WRAP)
            if (payload.size != PIN_ATTEMPT_RECORD_BYTES ||
                !pinAttemptStateMac.verify(payload, signature)
            ) {
                failClosedState()
            } else {
                decodePinAttemptState(payload) ?: failClosedState()
            }
        } catch (_: Exception) {
            failClosedState()
        }
    }

    private fun failClosedState(): PinAttemptState {
        val now = pinAttemptTimeSource.elapsedRealtimeMillis()
        val state = PinAttemptState(
            failedAttempts = PIN_MAX_FAILED_ATTEMPTS,
            lockoutUntilElapsedMs = safeAdd(now, PIN_LOCKOUT_MAX_MS),
            bootCount = pinAttemptTimeSource.bootCount(),
            sequence = 1L
        )
        if (persistPinAttemptStateLocked(state)) {
            fallbackLockoutUntilElapsedMs = 0L
        } else {
            armFallbackLockoutLocked()
        }
        return state
    }

    private fun encodePinAttemptState(state: PinAttemptState): ByteArray =
        ByteBuffer.allocate(PIN_ATTEMPT_RECORD_BYTES)
            .putInt(PIN_ATTEMPT_RECORD_VERSION)
            .putInt(state.failedAttempts)
            .putLong(state.lockoutUntilElapsedMs)
            .putInt(state.bootCount)
            .putLong(state.sequence)
            .array()

    private fun decodePinAttemptState(payload: ByteArray): PinAttemptState? {
        if (payload.size != PIN_ATTEMPT_RECORD_BYTES) return null
        return try {
            val buffer = ByteBuffer.wrap(payload)
            if (buffer.int != PIN_ATTEMPT_RECORD_VERSION) return null
            val failures = buffer.int
            val deadline = buffer.long
            val bootCount = buffer.int
            val sequence = buffer.long
            if (failures !in 0..PIN_MAX_FAILED_ATTEMPTS ||
                deadline < 0L ||
                bootCount < -1 ||
                sequence < 1L ||
                (failures < PIN_LOCKOUT_THRESHOLD && deadline != 0L)
            ) {
                null
            } else {
                PinAttemptState(failures, deadline, bootCount, sequence)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun persistPinAttemptStateLocked(
        state: PinAttemptState,
        updateEditor: (SharedPreferences.Editor) -> Unit = {}
    ): Boolean {
        val payload = encodePinAttemptState(state)
        val signature = try {
            pinAttemptStateMac.sign(payload)
        } catch (_: Exception) {
            return false
        }
        return try {
            val editor = prefs.edit()
            updateEditor(editor)
            editor.putString(KEY_PIN_ATTEMPT_RECORD, Base64.encodeToString(payload, Base64.NO_WRAP))
                .putString(KEY_PIN_ATTEMPT_MAC, Base64.encodeToString(signature, Base64.NO_WRAP))
                .remove(LEGACY_KEY_PIN_FAILED_ATTEMPTS)
                .remove(LEGACY_KEY_PIN_LOCKOUT_UNTIL_ELAPSED)
                .remove(LEGACY_KEY_PIN_LOCKOUT_BOOT_COUNT)
                .commit()
        } catch (_: Exception) {
            false
        } finally {
            signature.fill(0)
        }
    }

    private fun recordPinFailureLocked() {
        val previous = loadPinAttemptStateLocked()
        val failures = (previous.failedAttempts + 1).coerceAtMost(PIN_MAX_FAILED_ATTEMPTS)
        val now = pinAttemptTimeSource.elapsedRealtimeMillis()
        val duration = pinLockoutDurationMillis(failures)
        val updated = previous.copy(
            failedAttempts = failures,
            lockoutUntilElapsedMs = if (duration > 0L) safeAdd(now, duration) else 0L,
            bootCount = pinAttemptTimeSource.bootCount(),
            sequence = nextSequence(previous.sequence)
        )
        if (!persistPinAttemptStateLocked(updated)) {
            // A failed commit must not silently discard even a pre-threshold failed attempt.
            armFallbackLockoutLocked()
        } else {
            fallbackLockoutUntilElapsedMs = 0L
        }
    }

    private fun clearPinAttemptStateLocked(): Boolean {
        val previous = loadPinAttemptStateLocked()
        val cleared = previous.copy(
            failedAttempts = 0,
            lockoutUntilElapsedMs = 0L,
            bootCount = pinAttemptTimeSource.bootCount(),
            sequence = nextSequence(previous.sequence)
        )
        val committed = persistPinAttemptStateLocked(cleared)
        if (committed) {
            fallbackLockoutUntilElapsedMs = 0L
        } else {
            armFallbackLockoutLocked()
        }
        return committed
    }

    private fun armFallbackLockoutLocked() {
        fallbackLockoutUntilElapsedMs = safeAdd(
            pinAttemptTimeSource.elapsedRealtimeMillis(),
            PIN_LOCKOUT_MAX_MS
        )
    }

    private fun safeAdd(value: Long, increment: Long): Long =
        if (value > Long.MAX_VALUE - increment) Long.MAX_VALUE else value + increment

    private fun nextSequence(value: Long): Long =
        if (value == Long.MAX_VALUE) Long.MAX_VALUE else value + 1L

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
