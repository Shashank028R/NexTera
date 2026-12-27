package com.sarthi.app.voice

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import com.sarthi.app.MainActivity

/**
 * Handles assistant gesture/button invocations.
 * - Checks lock screen first: if locked, asks to unlock before starting voice or mic.
 * - Starts NexTera Live Voice & floating bubble via MainActivity (so Android 14/15 mic FGS
 *   starts cleanly from a visible activity).
 * - Does NOT ingest assist screen structure, assist content, or screenshots unless the user
 *   explicitly asks, and never from blocked apps.
 */
class NexTeraVoiceInteractionSession(
    context: Context,
) : VoiceInteractionSession(context) {

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val decision = AssistantPolicy.resolveInvokeDecision(keyguard.isKeyguardLocked)

        val action = when (decision) {
            AssistInvokeDecision.ASK_UNLOCK_FIRST -> {
                Log.i(TAG, "Assist session invoked while locked; requesting unlock first (mic stays off)")
                MainActivity.ACTION_ASSIST_UNLOCK_PROMPT
            }

            AssistInvokeDecision.OPEN_VOICE_AND_BUBBLE -> {
                Log.i(TAG, "Assist session invoked while unlocked; opening NexTera bubble & starting voice")
                MainActivity.ACTION_ASSIST_START_VOICE
            }
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { context.startActivity(intent) }
        // Hide the default empty session plate so NexTera's own frosted bubble & UI stay unobstructed.
        hide()
    }

    override fun onHandleAssist(state: AssistState) {
        // Privacy by default: do NOT read or send assistStructure / assistContent / assistData
        // unless the user explicitly asks, and never from blocked apps.
        val allowed = AssistantPolicy.shouldAcceptAssistScreenData(
            userExplicitlyAsked = false,
            foregroundPackage = state.assistContent?.structuredData?.takeIf { it.isNotBlank() },
        )
        if (!allowed) {
            Log.i(TAG, "Assist screen structure/content ignored (on-demand privacy policy)")
        }
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        // Privacy by default: ignore system-captured assist screenshots unless the user explicitly asks.
        if (screenshot != null) {
            Log.i(TAG, "Assist screenshot ignored (on-demand privacy policy)")
        }
    }

    companion object {
        private const val TAG = "Sarthi"
    }
}
