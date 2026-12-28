package com.sarthi.app.providers

import kotlinx.coroutines.delay

/**
 * Deterministic Phase 18 multi-model, multi-provider router:
 * 1. Tries the configured provider & model for the given [JobRole] using at most ONE enabled key
 *    per provider (never rotates across multiple free Gemini keys/projects).
 * 2. On HTTP 429: respects the Retry-After delay (capped cleanly), tries the next model on the
 *    same provider, then falls back to the next configured provider.
 * 3. Before switching to a paid provider, calls [confirmPaidSwitch] and stops cleanly if declined.
 * 4. Reports clearly which provider/model answered.
 * 5. Filters out any tool calls already present in [alreadyExecutedActionKeys] so switching
 *    models/providers mid-task NEVER repeats an already executed action.
 */
class ProviderRouter(
    private val keyManager: KeyManagerStore,
    private val clients: Map<ProviderType, LlmProviderClient>,
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val maxRetryDelayMs: Long = 5_000L,
) {

    suspend fun route(
        job: JobRole,
        systemPrompt: String,
        messages: List<UnifiedChatMessage>,
        tools: List<UnifiedToolSpec> = emptyList(),
        modelConfig: JobModelConfig = keyManager.loadJobModelConfig(),
        alreadyExecutedActionKeys: Set<String> = emptySet(),
        confirmPaidSwitch: suspend (from: ProviderType, to: ProviderType, model: String) -> Boolean = { _, _, _ -> false },
    ): RoutedResult {
        val configuredModel = modelConfig.modelFor(job)
        val resolvedAuto = if (job != JobRole.VOICE && AutoModelRouter.isAuto(configuredModel)) {
            val lastUserText = messages.lastOrNull { it.role == "user" }?.text.orEmpty()
            val hasImage = messages.any { !it.imageBase64.isNullOrBlank() }
            val configuredProviders = ProviderType.entries.mapNotNull { provider ->
                keyManager.activeKeyFor(provider)?.let { (entry, _) ->
                    ConfiguredProviderInfo(provider = provider, isPaid = entry.isPaid)
                }
            }
            AutoModelRouter.route(
                selectedModel = configuredModel,
                input = lastUserText,
                isPlanningOrResearchOrTask = (job == JobRole.PLANNER || job == JobRole.RESEARCH),
                hasImage = hasImage,
                isVoice = false,
                configuredProviders = configuredProviders,
            )
        } else {
            null
        }
        val primaryModel = resolvedAuto?.model ?: configuredModel
        val primaryProvider = if (job == JobRole.VOICE) {
            ProviderType.GEMINI // Voice stays strictly on Gemini Live.
        } else {
            resolvedAuto?.provider ?: JobModelConfig.providerForModel(primaryModel)
        }

        val providerOrder = buildList {
            add(primaryProvider)
            if (job != JobRole.VOICE) {
                val other = if (primaryProvider == ProviderType.GEMINI) ProviderType.OPENAI else ProviderType.GEMINI
                add(other)
            }
        }

        val failures = mutableListOf<String>()
        var declinedPaidSwitch = false

        for ((providerIdx, provider) in providerOrder.withIndex()) {
            val client = clients[provider] ?: continue
            val activeKey = keyManager.activeKeyFor(provider)
            if (activeKey == null) {
                failures.add("${provider.displayName}: no enabled key")
                continue
            }
            val (keyEntry, secret) = activeKey

            // Before switching to another provider that is paid, ask the user first.
            val models = if (providerIdx == 0) {
                JobModelConfig.fallbackChainFor(provider, primaryModel)
            } else {
                JobModelConfig.fallbackChainFor(
                    provider,
                    if (provider == ProviderType.OPENAI) "gpt-4o-mini" else "gemini-3.5-flash-lite",
                )
            }

            if (providerIdx > 0 && keyEntry.isPaid) {
                val allowed = confirmPaidSwitch(primaryProvider, provider, models.first())
                if (!allowed) {
                    declinedPaidSwitch = true
                    failures.add("${provider.displayName}: paid switch declined")
                    continue
                }
            }

            for ((modelIdx, model) in models.withIndex()) {
                when (val resp = client.generate(secret, model, systemPrompt, messages, tools)) {
                    is UnifiedResponse.Success -> {
                        val filtered = filterUnexecutedToolCalls(resp.toolCalls, alreadyExecutedActionKeys)
                        val skippedCount = resp.toolCalls.size - filtered.size
                        val notice = when {
                            providerIdx > 0 -> "Switched from ${primaryProvider.displayName} → ${provider.displayName} ($model)"
                            modelIdx > 0 -> "Switched model on ${provider.displayName}: $primaryModel → $model"
                            else -> "Using ${provider.displayName} ($model)"
                        }
                        return RoutedResult(
                            success = resp,
                            filteredToolCalls = filtered,
                            skippedDuplicateActions = skippedCount,
                            activeNotice = notice,
                        )
                    }

                    is UnifiedResponse.RateLimited -> {
                        failures.add("${provider.displayName}/$model: rate-limited (429)")
                        val waitMs = resp.retryAfterMs.coerceIn(0L, maxRetryDelayMs)
                        if (waitMs > 0L) delayFn(waitMs)
                        // Continue to next model in this provider, then next provider.
                    }

                    is UnifiedResponse.InvalidKey -> {
                        failures.add("${provider.displayName}: invalid API key")
                        // No point retrying other models with the same invalid key.
                        break
                    }

                    is UnifiedResponse.Error -> {
                        failures.add("${provider.displayName}/$model: ${resp.message}")
                    }
                }
            }
        }

        val summary = if (failures.isEmpty()) {
            "No AI providers are configured. Add a Gemini or OpenAI API key in Settings."
        } else {
            "All configured models/providers are unavailable (${failures.joinToString("; ")}). Check your quota or add a fallback provider in Settings."
        }
        return RoutedResult(
            exhaustedReason = summary,
            paidSwitchDeclined = declinedPaidSwitch,
        )
    }

    companion object {
        fun filterUnexecutedToolCalls(
            calls: List<UnifiedToolCall>,
            alreadyExecutedActionKeys: Set<String>,
        ): List<UnifiedToolCall> {
            if (alreadyExecutedActionKeys.isEmpty()) return calls
            return calls.filterNot { it.actionKey() in alreadyExecutedActionKeys }
        }
    }
}
