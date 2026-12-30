package com.sarthi.app.voice

import android.content.Context

/**
 * Persisted Live Voice UX preferences.
 * Controls whether NexTera starts Live Voice automatically when the app opens
 * (only after onboarding, privacy acceptance, API key setup, mic permission, and while unlocked).
 */
object VoicePreferences {
    private const val PREFS_NAME = "nextera_voice_prefs"
    private const val KEY_AUTO_START_ON_OPEN = "auto_start_voice_on_open"

    fun isAutoStartOnOpen(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_START_ON_OPEN, true)

    fun setAutoStartOnOpen(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_START_ON_OPEN, enabled)
            .apply()
    }
}
