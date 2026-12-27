package com.example.cardsmanager.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryRobolectricTest {

    private lateinit var context: Context
    private lateinit var repository: SettingsRepository
    private lateinit var timeSource: FakePinAttemptTimeSource
    private lateinit var pinAttemptStateMac: FakePinAttemptStateMac

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        timeSource = FakePinAttemptTimeSource()
        pinAttemptStateMac = FakePinAttemptStateMac()
        repository = SettingsRepository(context, timeSource, pinAttemptStateMac)
    }

    @Test
    fun setPin_storesDerivedValueAndVerifiesCorrectPin() {
        repository.setPin("4826")

        val stored = savedPin()
        assertTrue(stored.startsWith("pbkdf2_sha256$"))
        assertNotEquals("4826", stored)
        assertTrue(repository.verifyPin("4826"))
        assertFalse(repository.verifyPin("4827"))
    }

    @Test
    fun verifyPin_upgradesLegacyPlaintextPinAfterSuccessfulVerification() {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(SAVED_PIN_KEY, "1357")
            .commit()

        assertTrue(repository.verifyPin("1357"))

        val upgraded = savedPin()
        assertTrue(upgraded.startsWith("pbkdf2_sha256$"))
        assertNotEquals("1357", upgraded)
        assertTrue(repository.verifyPin("1357"))
    }

    @Test
    fun verifyPin_doesNotUpgradeLegacyPinWhenInputIsWrong() {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(SAVED_PIN_KEY, "1357")
            .commit()

        assertFalse(repository.verifyPin("9999"))
        assertTrue(savedPin() == "1357")
    }

    @Test
    fun setPin_rejectsInvalidLengthAndNonDigitValuesWithoutReplacingExistingPin() {
        repository.setPin("4826")
        val original = savedPin()

        repository.setPin("123")
        repository.setPin("12a4")

        assertTrue(savedPin() == original)
        assertTrue(repository.verifyPin("4826"))
    }

    @Test
    fun failedAttemptsPersistAndApplyProgressiveCooldown() {
        repository.setPin("4826")

        repeat(4) {
            assertFalse(repository.verifyPin("0000"))
        }
        assertEquals(0L, repository.getPinLockoutRemainingSeconds())

        assertFalse(repository.verifyPin("0000"))
        assertEquals(30L, repository.getPinLockoutRemainingSeconds())

        val recreatedRepository = SettingsRepository(context, timeSource, pinAttemptStateMac)
        assertEquals(30L, recreatedRepository.getPinLockoutRemainingSeconds())
        assertFalse(recreatedRepository.verifyPin("0000"))
        assertEquals(30L, recreatedRepository.getPinLockoutRemainingSeconds())

        timeSource.advanceBy(30_000L)
        assertEquals(0L, recreatedRepository.getPinLockoutRemainingSeconds())
        assertFalse(recreatedRepository.verifyPin("0000"))
        assertEquals(60L, recreatedRepository.getPinLockoutRemainingSeconds())
    }

    @Test
    fun activeCooldownIsRearmedAfterDeviceReboot() {
        repository.setPin("4826")
        repeat(5) {
            assertFalse(repository.verifyPin("0000"))
        }
        assertEquals(30L, repository.getPinLockoutRemainingSeconds())

        timeSource.reboot()
        assertEquals(30L, repository.getPinLockoutRemainingSeconds())

        timeSource.advanceBy(10_000L)
        assertEquals(20L, repository.getPinLockoutRemainingSeconds())
    }

    @Test
    fun successfulVerificationClearsFailureCounterAndCooldown() {
        repository.setPin("4826")
        repeat(4) {
            assertFalse(repository.verifyPin("0000"))
        }

        assertTrue(repository.verifyPin("4826"))
        assertEquals(0L, repository.getPinLockoutRemainingSeconds())

        repeat(4) {
            assertFalse(repository.verifyPin("0000"))
        }
        assertEquals(0L, repository.getPinLockoutRemainingSeconds())
        assertFalse(repository.verifyPin("0000"))
        assertEquals(30L, repository.getPinLockoutRemainingSeconds())
    }

    @Test
    fun cooldownCapsAtTenMinutesAndNeverCreatesPermanentLockout() {
        repository.setPin("4826")
        val expectedSeconds = listOf(0L, 0L, 0L, 0L, 30L, 60L, 120L, 240L, 480L, 600L)

        expectedSeconds.forEach { expected ->
            assertFalse(repository.verifyPin("0000"))
            assertEquals(expected, repository.getPinLockoutRemainingSeconds())
            if (expected > 0L) {
                timeSource.advanceBy(expected * 1_000L)
            }
        }

        assertFalse(repository.verifyPin("0000"))
        assertEquals(600L, repository.getPinLockoutRemainingSeconds())

        timeSource.advanceBy(600_000L)
        assertTrue(repository.verifyPin("4826"))
        assertEquals(0L, repository.getPinLockoutRemainingSeconds())
    }

    @Test
    fun corruptedPersistedDeadlineCannotExceedTenMinuteCap() {
        repository.setPin("4826")
        repeat(5) {
            assertFalse(repository.verifyPin("0000"))
        }

        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("pin_attempt_state_v1", "AAAA")
            .commit()

        assertEquals(600L, repository.getPinLockoutRemainingSeconds())
    }


    @Test
    fun tamperedAttemptStateMacFailsClosed() {
        repository.setPin("4826")
        repeat(5) { assertFalse(repository.verifyPin("0000")) }

        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("pin_attempt_state_mac_v1", "AAAA")
            .commit()

        assertEquals(600L, repository.getPinLockoutRemainingSeconds())
        assertFalse(repository.verifyPin("4826"))
    }

    @Test
    fun missingAuthenticatedAttemptRecordWhileKeyExistsFailsClosed() {
        repository.setPin("4826")

        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("pin_attempt_state_v1")
            .remove("pin_attempt_state_mac_v1")
            .commit()

        assertEquals(600L, repository.getPinLockoutRemainingSeconds())
        assertFalse(repository.verifyPin("4826"))
    }

    @Test
    fun missingKeystoreKeyWithPersistedRecordFailsClosedAndRekeys() {
        repository.setPin("4826")
        pinAttemptStateMac.clearKey()

        assertEquals(600L, repository.getPinLockoutRemainingSeconds())
        assertTrue(pinAttemptStateMac.hasKey())

        val recreatedRepository = SettingsRepository(context, timeSource, pinAttemptStateMac)
        assertEquals(600L, recreatedRepository.getPinLockoutRemainingSeconds())
    }

    @Test
    fun legacyUnsignedAttemptStateMigratesWithConservativeCooldown() {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt("pin_failed_attempts", 5)
            .putLong("pin_lockout_until_elapsed", 0L)
            .putInt("pin_lockout_boot_count", timeSource.bootCount())
            .commit()

        assertEquals(600L, repository.getPinLockoutRemainingSeconds())

        val prefs = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        assertTrue(prefs.contains("pin_attempt_state_v1"))
        assertTrue(prefs.contains("pin_attempt_state_mac_v1"))
        assertFalse(prefs.contains("pin_failed_attempts"))
    }

    @Test
    fun settingANewPinClearsPriorFailureHistory() {
        repository.setPin("4826")
        repeat(4) {
            assertFalse(repository.verifyPin("0000"))
        }

        repository.setPin("1357")
        repeat(4) {
            assertFalse(repository.verifyPin("0000"))
        }
        assertEquals(0L, repository.getPinLockoutRemainingSeconds())
        assertTrue(repository.verifyPin("1357"))
    }

    private fun savedPin(): String =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(SAVED_PIN_KEY, "") ?: ""


    private class FakePinAttemptStateMac : PinAttemptStateMac {
        private var key: javax.crypto.SecretKey? = null

        override fun hasKey(): Boolean = key != null

        override fun sign(payload: ByteArray): ByteArray {
            val activeKey = key ?: javax.crypto.spec.SecretKeySpec(
                ByteArray(32) { 0x5A.toByte() },
                "HmacSHA256"
            ).also { key = it }
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(activeKey)
            return mac.doFinal(payload)
        }

        override fun verify(payload: ByteArray, signature: ByteArray): Boolean {
            val activeKey = key ?: return false
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(activeKey)
            val expected = mac.doFinal(payload)
            return try {
                java.security.MessageDigest.isEqual(expected, signature)
            } finally {
                expected.fill(0)
            }
        }

        fun clearKey() {
            key = null
        }
    }

    private class FakePinAttemptTimeSource(
        private var elapsedMillis: Long = 10_000L,
        private var currentBootCount: Int = 1
    ) : PinAttemptTimeSource {
        override fun elapsedRealtimeMillis(): Long = elapsedMillis

        override fun bootCount(): Int = currentBootCount

        fun advanceBy(millis: Long) {
            elapsedMillis += millis
        }

        fun reboot() {
            currentBootCount += 1
            elapsedMillis = 1_000L
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "hotspot_cards_prefs"
        const val SAVED_PIN_KEY = "saved_pin"
    }
}
