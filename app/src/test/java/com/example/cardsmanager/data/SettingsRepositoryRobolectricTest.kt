package com.example.cardsmanager.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        repository = SettingsRepository(context)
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

    private fun savedPin(): String =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(SAVED_PIN_KEY, "") ?: ""

    private companion object {
        const val PREFERENCES_NAME = "hotspot_cards_prefs"
        const val SAVED_PIN_KEY = "saved_pin"
    }
}
