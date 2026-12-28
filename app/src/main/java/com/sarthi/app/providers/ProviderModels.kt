package com.sarthi.app.providers

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ProviderType(
    val displayName: String,
    val isPaidByDefault: Boolean,
) {
    GEMINI("Gemini", isPaidByDefault = false),
    OPENAI("OpenAI", isPaidByDefault = true),
}

@Serializable
enum class JobRole(val label: String) {
    VOICE("Voice (Gemini Live)"),
    PLANNER("Planner"),
    CHAT("Chat"),
    RESEARCH("Research"),
}

/**
 * Non-secret metadata for a stored API key.
 * Plaintext secrets are encrypted separately via Android Keystore AES-256-GCM
 * and NEVER included in this model, logs, or UI except [last4].
 */
@Serializable
data class ManagedKeyEntry(
    val id: String,
    val provider: ProviderType,
    val label: String,
    val last4: String,
    val isEnabled: Boolean = true,
    val isPaid: Boolean = provider.isPaidByDefault,
    val createdAtMs: Long = 0L,
) {
    fun maskedDisplay(): String = "••••$last4"
}

/**
 * Per-job model configuration defaulting to the cheapest fast models to conserve quota.
 * Voice stays strictly on Gemini Live.
 */
@Serializable
data class JobModelConfig(
    val voiceModel: String = DEFAULT_VOICE_MODEL,
    val plannerModel: String = DEFAULT_PLANNER_MODEL,
    val chatModel: String = DEFAULT_CHAT_MODEL,
    val researchModel: String = DEFAULT_RESEARCH_MODEL,
    val plannerFallbackProvider: ProviderType? = ProviderType.OPENAI,
    val chatFallbackProvider: ProviderType? = ProviderType.OPENAI,
    val researchFallbackProvider: ProviderType? = ProviderType.OPENAI,
) {
    fun modelFor(job: JobRole): String = when (job) {
        JobRole.VOICE -> voiceModel
        JobRole.PLANNER -> plannerModel
        JobRole.CHAT -> chatModel
        JobRole.RESEARCH -> researchModel
    }

    companion object {
        const val AUTO_MODEL_ID = AutoModelRouter.AUTO_MODEL_ID
        const val DEFAULT_VOICE_MODEL = "gemini-3.8-live"
        const val DEFAULT_PLANNER_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_CHAT_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_RESEARCH_MODEL = "gemini-3.5-flash-lite"

        val GEMINI_TEXT_MODELS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
        )
        val GEMINI_VOICE_MODELS = listOf(
            "gemini-3.8-live",
        )
        val OPENAI_TEXT_MODELS = listOf(
            "gpt-4o-mini",
            "gpt-4o",
        )

        fun providerForModel(model: String): ProviderType {
            val lower = model.trim().lowercase()
            return if (lower.startsWith("gpt-") || lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4")) {
                ProviderType.OPENAI
            } else {
                ProviderType.GEMINI
            }
        }

        fun fallbackChainFor(provider: ProviderType, requestedModel: String): List<String> {
            val catalog = when (provider) {
                ProviderType.GEMINI -> GEMINI_TEXT_MODELS
                ProviderType.OPENAI -> OPENAI_TEXT_MODELS
            }
            if (AutoModelRouter.isAuto(requestedModel)) return catalog
            return buildList {
                add(requestedModel)
                for (m in catalog) {
                    if (m != requestedModel) add(m)
                }
            }
        }
    }
}

data class UnifiedToolCall(
    val id: String,
    val name: String,
    val argsJson: JsonObject,
) {
    /** Stable key to prevent re-executing an already-run action after switching model/provider. */
    fun actionKey(): String = "$name:${argsJson}"
}

data class UnifiedToolSpec(
    val name: String,
    val description: String,
    val parametersJson: JsonObject,
)

data class UnifiedChatMessage(
    val role: String, // "user", "assistant", "tool"
    val text: String,
    val imageBase64: String? = null,
    val imageMimeType: String = "image/jpeg",
    val toolCalls: List<UnifiedToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
)

sealed class UnifiedResponse {
    data class Success(
        val text: String,
        val toolCalls: List<UnifiedToolCall> = emptyList(),
        val provider: ProviderType,
        val model: String,
    ) : UnifiedResponse()

    data class RateLimited(
        val provider: ProviderType,
        val model: String,
        val retryAfterMs: Long,
        val message: String,
    ) : UnifiedResponse()

    data class InvalidKey(
        val provider: ProviderType,
        val message: String,
    ) : UnifiedResponse()

    data class Error(
        val provider: ProviderType,
        val model: String,
        val message: String,
        val httpCode: Int? = null,
    ) : UnifiedResponse()
}

data class RoutedResult(
    val success: UnifiedResponse.Success? = null,
    val filteredToolCalls: List<UnifiedToolCall> = emptyList(),
    val skippedDuplicateActions: Int = 0,
    val activeNotice: String = "",
    val exhaustedReason: String? = null,
    val paidSwitchDeclined: Boolean = false,
)

interface LlmProviderClient {
    val provider: ProviderType
    suspend fun testKey(apiKey: String, model: String? = null): KeyValidationResult
    suspend fun generate(
        apiKey: String,
        model: String,
        systemPrompt: String,
        messages: List<UnifiedChatMessage>,
        tools: List<UnifiedToolSpec> = emptyList(),
    ): UnifiedResponse
}

sealed class KeyValidationResult {
    data class Valid(val message: String) : KeyValidationResult()
    data class Invalid(val message: String) : KeyValidationResult()
}
