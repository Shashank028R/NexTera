package com.sarthi.app.voice

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.sarthi.app.safety.SafetyDefaults

enum class AssistInvokeDecision {
    OPEN_VOICE_AND_BUBBLE,
    ASK_UNLOCK_FIRST,
}

data class DefaultAssistantStatus(
    val isDefaultAssistant: Boolean,
    val currentHolderPackage: String?,
)

object AssistantPolicy {
    fun resolveInvokeDecision(isKeyguardLocked: Boolean): AssistInvokeDecision =
        if (isKeyguardLocked) AssistInvokeDecision.ASK_UNLOCK_FIRST else AssistInvokeDecision.OPEN_VOICE_AND_BUBBLE

    /**
     * Strict privacy rule: never ingest Android assist structure/content/screenshot
     * unless the user explicitly asked for it, and never from blocked apps.
     */
    fun shouldAcceptAssistScreenData(
        userExplicitlyAsked: Boolean,
        foregroundPackage: String?,
        blockedPackages: Set<String> = SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES,
    ): Boolean {
        if (!userExplicitlyAsked) return false
        val pkg = foregroundPackage?.trim().orEmpty()
        if (pkg.isNotEmpty() && pkg in blockedPackages) return false
        return true
    }

    fun isPackageDefaultAssistant(
        expectedPackage: String,
        assistantSetting: String?,
        voiceServiceSetting: String?,
        hasAssistantRole: Boolean,
    ): Boolean {
        if (hasAssistantRole) return true
        val matchesAssistant = extractPackage(assistantSetting) == expectedPackage
        val matchesVoice = extractPackage(voiceServiceSetting) == expectedPackage
        return matchesAssistant || matchesVoice
    }

    fun extractPackage(componentOrPkg: String?): String? {
        val raw = componentOrPkg?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return raw.substringBefore('/').takeIf { it.isNotBlank() }
    }
}

object DefaultAssistantHelper {
    fun getStatus(context: Context): DefaultAssistantStatus {
        val appCtx = context.applicationContext
        val roleHeld = runCatching {
            val rm = appCtx.getSystemService(RoleManager::class.java)
            rm?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        }.getOrDefault(false)
        val assistantSetting = runCatching {
            Settings.Secure.getString(appCtx.contentResolver, "assistant")
        }.getOrNull()
        val voiceSetting = runCatching {
            Settings.Secure.getString(appCtx.contentResolver, "voice_interaction_service")
        }.getOrNull()
        val isDefault = AssistantPolicy.isPackageDefaultAssistant(
            expectedPackage = appCtx.packageName,
            assistantSetting = assistantSetting,
            voiceServiceSetting = voiceSetting,
            hasAssistantRole = roleHeld,
        )
        val holder = if (isDefault) {
            appCtx.packageName
        } else {
            AssistantPolicy.extractPackage(assistantSetting)
                ?: AssistantPolicy.extractPackage(voiceSetting)
        }
        return DefaultAssistantStatus(
            isDefaultAssistant = isDefault,
            currentHolderPackage = holder,
        )
    }

    fun currentHolderLabel(context: Context, holderPackage: String?): String {
        val pkg = holderPackage?.takeIf { it.isNotBlank() } ?: return "None"
        return runCatching {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    fun buildSettingsIntent(context: Context): Intent {
        val pm = context.packageManager
        val voiceInput = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
        if (voiceInput.resolveActivity(pm) != null) return voiceInput
        val defaultApps = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        if (defaultApps.resolveActivity(pm) != null) return defaultApps
        return Intent(Settings.ACTION_SETTINGS)
    }

    fun openDefaultAssistantSettings(context: Context): Boolean {
        return runCatching {
            val intent = buildSettingsIntent(context).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun componentName(context: Context): ComponentName =
        ComponentName(context, NexTeraVoiceInteractionService::class.java)
}
