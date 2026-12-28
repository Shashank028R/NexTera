package com.sarthi.app.release

import com.sarthi.app.about.CertFingerprintHelper
import com.sarthi.app.onboarding.OnboardingState
import com.sarthi.app.profile.LocalProfile
import com.sarthi.app.profile.LocalProfileStore
import com.sarthi.app.profile.ProfileCipher
import com.sarthi.app.profile.ProfilePrefsBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseReadinessTest {

    private class MemoryPrefs : ProfilePrefsBackend {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private val testCipher = object : ProfileCipher {
        override fun encrypt(plaintext: String): String = "ENC:$plaintext"
        override fun decrypt(encoded: String): String = encoded.removePrefix("ENC:")
    }

    @Test
    fun localProfile_supportsOptionalSaveEditAndDelete() {
        val prefs = MemoryPrefs()
        val store = LocalProfileStore(prefs, testCipher)

        assertTrue(store.load().isEmpty)

        store.save(LocalProfile(displayName = "  Alex  "))
        assertTrue(prefs.map.values.single().startsWith("ENC:"))
        val loaded = store.load()
        assertEquals("Alex", loaded.displayName)
        assertEquals("", loaded.preferredLanguage)
        assertEquals("", loaded.notes)

        store.save(LocalProfile(displayName = "Alex", preferredLanguage = "Hindi", notes = "Local only"))
        assertEquals("Hindi", store.load().preferredLanguage)

        store.delete()
        assertTrue(store.load().isEmpty)
        assertNull(prefs.getString("enc_local_profile_v1"))
    }

    @Test
    fun localProfile_savingAllBlankClearsEntry() {
        val prefs = MemoryPrefs()
        val store = LocalProfileStore(prefs, testCipher)
        store.save(LocalProfile(displayName = "Alex"))
        assertFalse(prefs.map.isEmpty())

        store.save(LocalProfile("   ", "", ""))
        assertTrue(prefs.map.isEmpty())
    }

    @Test
    fun onboardingState_requiresAcceptanceWhenVersionHigher() {
        assertTrue(OnboardingState(introSeen = true, acceptedPrivacyVersion = 0).needsPrivacyAcceptance(1))
        assertFalse(OnboardingState(introSeen = true, acceptedPrivacyVersion = 1).needsPrivacyAcceptance(1))
        assertTrue(OnboardingState(introSeen = true, acceptedPrivacyVersion = 1).needsPrivacyAcceptance(2))
    }

    @Test
    fun certFingerprint_formatsUppercaseColonSeparatedSha256() {
        val fp = CertFingerprintHelper.formatSha256(byteArrayOf(1, 2, 3))
        assertEquals(32, fp.split(":").size)
        assertTrue(fp.matches(Regex("^([0-9A-F]{2}:){31}[0-9A-F]{2}$")))
    }

    @Test
    fun appInfoAttribution_identifiesDeveloperAndOwnerWithoutPhoneNumber() {
        val text = com.sarthi.app.about.AppInfoConstants.formatForSystemPrompt()
        assertTrue(text.contains("Developer and Owner of NexTera: Shashank Kumar"))
        assertTrue(text.contains("MateStay"))
        assertTrue(text.contains("CogniFlow"))
        assertFalse(Regex("""\b\d{10}\b""").containsMatchIn(text))
    }
}
