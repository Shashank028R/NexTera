package com.sarthi.app.agent

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.sarthi.app.safety.SafetyDefaults

/**
 * Checks non-invasive device interrupt signals without requiring extra permissions.
 */
interface InterruptChecker {
    /** Returns a human-readable pause reason, or null if safe to continue. */
    fun checkInterruptReason(foregroundPackage: String): String?
    fun isNetworkConnected(): Boolean
}

class AndroidInterruptChecker(
    private val context: Context,
    private val userTouchedFlag: () -> Boolean,
) : InterruptChecker {
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    override fun checkInterruptReason(foregroundPackage: String): String? {
        if (keyguardManager.isKeyguardLocked) {
            return "Screen is locked. Unlock your phone and tap Resume."
        }
        val mode = audioManager.mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE) {
            return "Phone call active. Tap Resume when the call ends."
        }
        if (foregroundPackage in SafetyDefaults.PERMISSION_CONTROLLER_PACKAGES) {
            return "Permission dialog is on screen. Answer it manually, then tap Resume."
        }
        if (userTouchedFlag()) {
            return "Paused because you touched the screen. Tap Resume to continue."
        }
        return null
    }

    override fun isNetworkConnected(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
