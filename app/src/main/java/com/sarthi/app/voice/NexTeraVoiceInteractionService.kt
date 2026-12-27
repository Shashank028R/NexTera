package com.sarthi.app.voice

import android.content.Intent
import android.service.voice.VoiceInteractionService
import android.util.Log
import com.sarthi.app.MainActivity

/**
 * Default digital assistant entry point for Android.
 * - NO always-on wake word / hotword detector.
 * - Microphone stays OFF until invoked explicitly by assistant gesture/button.
 */
class NexTeraVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        Log.i(TAG, "NexTeraVoiceInteractionService ready (no wake word; mic off until invoked)")
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        Log.i(TAG, "Assistant invoked from keyguard; asking user to unlock before starting mic")
        val intent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_ASSIST_UNLOCK_PROMPT
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(intent) }
    }

    override fun onShutdown() {
        Log.i(TAG, "NexTeraVoiceInteractionService shutting down")
        super.onShutdown()
    }

    companion object {
        private const val TAG = "Sarthi"
    }
}
