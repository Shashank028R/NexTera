package com.sarthi.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantPolicyTest {

    @Test
    fun resolveInvokeDecision_requiresUnlockOnLockScreen() {
        assertEquals(
            AssistInvokeDecision.ASK_UNLOCK_FIRST,
            AssistantPolicy.resolveInvokeDecision(isKeyguardLocked = true),
        )
        assertEquals(
            AssistInvokeDecision.OPEN_VOICE_AND_BUBBLE,
            AssistantPolicy.resolveInvokeDecision(isKeyguardLocked = false),
        )
    }

    @Test
    fun shouldAcceptAssistScreenData_deniesByDefaultAndForBlockedApps() {
        assertFalse(
            AssistantPolicy.shouldAcceptAssistScreenData(
                userExplicitlyAsked = false,
                foregroundPackage = "com.android.chrome",
            ),
        )
        assertFalse(
            AssistantPolicy.shouldAcceptAssistScreenData(
                userExplicitlyAsked = true,
                foregroundPackage = "com.google.android.apps.nbu.paisa.user",
                blockedPackages = setOf("com.google.android.apps.nbu.paisa.user"),
            ),
        )
        assertTrue(
            AssistantPolicy.shouldAcceptAssistScreenData(
                userExplicitlyAsked = true,
                foregroundPackage = "com.android.chrome",
                blockedPackages = setOf("com.google.android.apps.nbu.paisa.user"),
            ),
        )
    }

    @Test
    fun isPackageDefaultAssistant_detectsRoleOrSecureSettings() {
        assertTrue(
            AssistantPolicy.isPackageDefaultAssistant(
                expectedPackage = "com.sarthi.app",
                assistantSetting = null,
                voiceServiceSetting = null,
                hasAssistantRole = true,
            ),
        )
        assertTrue(
            AssistantPolicy.isPackageDefaultAssistant(
                expectedPackage = "com.sarthi.app",
                assistantSetting = "com.sarthi.app/com.sarthi.app.voice.NexTeraVoiceInteractionService",
                voiceServiceSetting = null,
                hasAssistantRole = false,
            ),
        )
        assertTrue(
            AssistantPolicy.isPackageDefaultAssistant(
                expectedPackage = "com.sarthi.app",
                assistantSetting = "",
                voiceServiceSetting = "com.sarthi.app/.voice.NexTeraVoiceInteractionService",
                hasAssistantRole = false,
            ),
        )
        assertFalse(
            AssistantPolicy.isPackageDefaultAssistant(
                expectedPackage = "com.sarthi.app",
                assistantSetting = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService",
                voiceServiceSetting = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService",
                hasAssistantRole = false,
            ),
        )
    }

    @Test
    fun extractPackage_handlesNullBlankAndComponentNames() {
        assertNull(AssistantPolicy.extractPackage(null))
        assertNull(AssistantPolicy.extractPackage("   "))
        assertEquals(
            "com.google.android.googlequicksearchbox",
            AssistantPolicy.extractPackage(
                "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService",
            ),
        )
    }
}
