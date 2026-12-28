package com.sarthi.app.onboarding

import android.content.Context

data class OnboardingState(
    val introSeen: Boolean,
    val acceptedPrivacyVersion: Int,
) {
    fun needsPrivacyAcceptance(currentVersion: Int = PRIVACY_POLICY_VERSION): Boolean =
        acceptedPrivacyVersion < currentVersion

    companion object {
        const val PRIVACY_POLICY_VERSION = 1
    }
}

object OnboardingStore {
    const val PREFS_NAME = "nextera_onboarding_prefs"
    private const val KEY_INTRO_SEEN = "intro_seen"
    private const val KEY_PRIVACY_VERSION = "accepted_privacy_version"
    private const val KEY_SETUP_GUIDE_SEEN = "setup_guide_seen"

    fun load(context: Context): OnboardingState {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return OnboardingState(
            introSeen = prefs.getBoolean(KEY_INTRO_SEEN, false),
            acceptedPrivacyVersion = prefs.getInt(KEY_PRIVACY_VERSION, 0),
        )
    }

    fun markIntroSeen(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_INTRO_SEEN, true)
            .apply()
    }

    fun acceptPrivacy(context: Context, version: Int = OnboardingState.PRIVACY_POLICY_VERSION) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PRIVACY_VERSION, version)
            .apply()
    }

    fun isSetupGuideSeen(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SETUP_GUIDE_SEEN, false)

    fun markSetupGuideSeen(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SETUP_GUIDE_SEEN, true)
            .apply()
    }
}
