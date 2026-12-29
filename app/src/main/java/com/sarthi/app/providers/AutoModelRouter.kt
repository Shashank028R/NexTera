package com.sarthi.app.providers

import com.sarthi.app.safety.AgentAction

enum class AutoRouteTier {
    LOCAL_COMMAND,
    LITE,
    FLASH,
    LIVE_VOICE,
}

data class LocalCommandMatch(
    val action: AgentAction,
    val label: String,
)

data class ConfiguredProviderInfo(
    val provider: ProviderType,
    val isPaid: Boolean,
)

data class AutoRouteDecision(
    val tier: AutoRouteTier,
    val provider: ProviderType?,
    val model: String,
    val reason: String,
    val requiresPaidConfirm: Boolean = false,
    val localCommand: LocalCommandMatch? = null,
    val isUnavailable: Boolean = false,
)

/**
 * Rule-based local router (zero extra model calls) for NexTera Auto mode:
 * - Simple commands -> local Android action (no model, still goes through SafetyGate)
 * - Easy questions  -> Flash-Lite (or OpenAI gpt-4o-mini if only OpenAI is configured)
 * - Planning / research / complex / image -> Flash (or OpenAI gpt-4o)
 * - Voice -> always Gemini Live
 */
object AutoModelRouter {
    const val AUTO_MODEL_ID = "auto"
    const val LOCAL_COMMAND_MODEL_LABEL = "Local (no model)"

    private val SETTINGS_KEYWORDS: Map<String, String> = mapOf(
        "wifi" to "wifi",
        "wi-fi" to "wifi",
        "wi fi" to "wifi",
        "bluetooth" to "bluetooth",
        "display" to "display",
        "screen" to "display",
        "brightness" to "display",
        "sound" to "sound",
        "volume" to "sound",
        "battery" to "battery",
        "app" to "apps",
        "apps" to "apps",
        "application" to "apps",
        "applications" to "apps",
        "accessibility" to "accessibility",
        "security" to "security",
        "privacy" to "privacy",
        "notification" to "notifications",
        "notifications" to "notifications",
        "storage" to "storage",
        "location" to "location",
        "gps" to "location",
        "network" to "network",
        "internet" to "network",
        "mobile data" to "network",
        "nfc" to "nfc",
        "airplane" to "airplane",
        "airplane mode" to "airplane",
        "hotspot" to "hotspot",
        "dark mode" to "dark_mode",
        "dark theme" to "dark_mode",
        "date" to "date",
        "time" to "date",
        "date and time" to "date",
        "language" to "language",
        "about" to "about",
        "developer" to "developer",
        "developer options" to "developer",
        "vpn" to "vpn",
        "dnd" to "dnd",
        "do not disturb" to "dnd",
    )

    private val NON_APP_WORDS = setOf(
        "and", "then", "search", "find", "send", "call", "dial", "message", "msg",
        "text", "play", "type", "click", "tap", "scroll", "write", "read", "check",
        "show", "tell", "explain", "help", "me", "my", "to", "for", "with", "in",
        "on", "from", "the", "a", "an", "file", "pdf", "doc", "document", "photo",
        "image", "video", "link", "url", "website", "page", "settings", "setting",
    )

    private val COMPLEX_OR_PLANNING_REGEX = Regex(
        """\b(plan|research|compare|comparison|analyze|analyse|debug|refactor|architecture|strategy|step[\s-]+by[\s-]+step|in[\s-]+detail|detailed|thoroughly|write\s+(?:a\s+)?(?:code|script|function|class|program|app|essay|report|email|letter)|implement|pros\s+and\s+cons|trade[\s-]*offs?|and\s+then|after\s+that|summarize|summarise|calculate|solve|proof|algorithm|design\s+a|build\s+a|create\s+a\s+plan|explain\s+how\s+to|why\s+does|difference\s+between|roadmap|schedule|itinerary|budget|multi[\s-]*step|phir|uske\s+baad)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val NUMBERED_LIST_REGEX = Regex("""(?m)^\s*1[.)]\s+""")

    fun isAuto(modelId: String): Boolean = modelId.trim().equals(AUTO_MODEL_ID, ignoreCase = true)

    /**
     * Resolves a configured model preference into concrete Gemini REST model IDs.
     * Prevents literal `"auto"` or OpenAI model names from ever being sent to the
     * Gemini REST API (which causes HTTP 404 on Voice/TaskRunner/SubtaskPlanner/Research).
     */
    fun resolveGeminiRestModels(
        primaryModel: String,
        fallbackModel: String,
        preferFlashForTasks: Boolean = true,
    ): Pair<String, String> {
        val rawPrimary = primaryModel.trim()
        val rawFallback = fallbackModel.trim()
        val resolvedPrimary = when {
            rawPrimary.isEmpty() || isAuto(rawPrimary) ->
                if (preferFlashForTasks) "gemini-3.8-flash" else "gemini-3.5-flash-lite"
            JobModelConfig.providerForModel(rawPrimary) != ProviderType.GEMINI ->
                if (preferFlashForTasks) "gemini-3.8-flash" else "gemini-3.5-flash-lite"
            else -> rawPrimary
        }
        val alternate = if (resolvedPrimary == "gemini-3.8-flash") {
            "gemini-3.5-flash-lite"
        } else {
            "gemini-3.8-flash"
        }
        val resolvedFallback = when {
            rawFallback.isEmpty() || isAuto(rawFallback) -> alternate
            JobModelConfig.providerForModel(rawFallback) != ProviderType.GEMINI -> alternate
            else -> rawFallback
        }
        return resolvedPrimary to resolvedFallback
    }

    /**
     * Strictly matches whole simple phone commands that need ZERO LLM call.
     * Returned actions are still executed through [SarthiAccessibilityService.executeAction]
     * so SafetyGate checks are never bypassed.
     */
    fun matchLocalCommand(input: String): LocalCommandMatch? {
        val raw = input.trim().trimEnd('.', '!', '?', '।')
        if (raw.isEmpty() || raw.length > 60) return null
        val lower = raw.lowercase().replace(Regex("""\s+"""), " ")

        return when (lower) {
            "back", "go back", "navigate back" ->
                LocalCommandMatch(AgentAction.Back, "Go back")

            "home", "go home", "home screen" ->
                LocalCommandMatch(AgentAction.Home, "Go home")

            "recents", "recent apps", "open recents", "show recents", "show recent apps" ->
                LocalCommandMatch(AgentAction.Recents, "Open recent apps")

            "notifications", "open notifications", "open the notifications", "show notifications",
            "show notification", "pull down notifications", "notification shade", "notification panel" ->
                LocalCommandMatch(AgentAction.Notifications, "Open notifications")

            "open settings", "settings", "go to settings" ->
                LocalCommandMatch(AgentAction.OpenSettings("home"), "Open Settings")

            else -> matchOpenSettingsOrApp(lower, raw)
        }
    }

    private fun matchOpenSettingsOrApp(lower: String, original: String): LocalCommandMatch? {
        val settingsMatch = Regex("""^(?:open\s+)?([a-z\s-]+?)\s+settings?$""").matchEntire(lower)
        if (settingsMatch != null) {
            val key = settingsMatch.groupValues[1].trim()
            val mapped = SETTINGS_KEYWORDS[key]
            if (mapped != null) {
                return LocalCommandMatch(AgentAction.OpenSettings(mapped), "Open $key settings")
            }
            return null
        }

        val openMatch = Regex("""^(?:open|launch)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(original)
            ?: return null
        val target = openMatch.groupValues[1].trim()
        if (target.isEmpty() || target.length > 32) return null
        // Must be only simple app-name characters (no punctuation clauses like commas/colons/etc.)
        if (!Regex("""^[A-Za-z0-9][A-Za-z0-9\s+\-'.&]*$""").matches(target)) return null
        val words = target.lowercase().split(Regex("""\s+"""))
        if (words.size > 3) return null
        if (words.any { it in NON_APP_WORDS }) return null
        return LocalCommandMatch(AgentAction.OpenApp(target), "Open $target")
    }

    fun isComplexOrPlanningQuery(input: String): Boolean {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.length > 180) return true
        if (trimmed.lines().count { it.isNotBlank() } >= 4) return true
        if (trimmed.contains(';')) return true
        if (NUMBERED_LIST_REGEX.containsMatchIn(trimmed)) return true
        return COMPLEX_OR_PLANNING_REGEX.containsMatchIn(trimmed)
    }

    fun route(
        selectedModel: String,
        input: String,
        isPlanningOrResearchOrTask: Boolean = false,
        hasImage: Boolean = false,
        isVoice: Boolean = false,
        configuredProviders: List<ConfiguredProviderInfo>,
    ): AutoRouteDecision {
        // Voice always stays strictly on Gemini Live.
        if (isVoice) {
            val gemini = configuredProviders.firstOrNull { it.provider == ProviderType.GEMINI }
            return if (gemini == null) {
                AutoRouteDecision(
                    tier = AutoRouteTier.LIVE_VOICE,
                    provider = ProviderType.GEMINI,
                    model = JobModelConfig.DEFAULT_VOICE_MODEL,
                    reason = "Gemini API key is required for Live Voice.",
                    isUnavailable = true,
                )
            } else {
                AutoRouteDecision(
                    tier = AutoRouteTier.LIVE_VOICE,
                    provider = ProviderType.GEMINI,
                    model = JobModelConfig.DEFAULT_VOICE_MODEL,
                    reason = "Voice stays on Gemini Live",
                    requiresPaidConfirm = gemini.isPaid,
                )
            }
        }

        // Manual selection bypasses Auto routing completely while respecting configured providers.
        if (!isAuto(selectedModel)) {
            val cleanModel = selectedModel.trim().ifEmpty { JobModelConfig.DEFAULT_CHAT_MODEL }
            val provider = JobModelConfig.providerForModel(cleanModel)
            val configured = configuredProviders.firstOrNull { it.provider == provider }
            if (configured == null) {
                return AutoRouteDecision(
                    tier = tierForExplicitModel(cleanModel),
                    provider = provider,
                    model = cleanModel,
                    reason = "${provider.displayName} is not configured. Add or enable a ${provider.displayName} key in Settings.",
                    isUnavailable = true,
                )
            }
            return AutoRouteDecision(
                tier = tierForExplicitModel(cleanModel),
                provider = provider,
                model = cleanModel,
                reason = "Manual selection",
                requiresPaidConfirm = configured.isPaid,
            )
        }

        // Auto mode: 1) Check simple local commands first (zero model call).
        if (!hasImage) {
            val local = matchLocalCommand(input)
            if (local != null) {
                return AutoRouteDecision(
                    tier = AutoRouteTier.LOCAL_COMMAND,
                    provider = null,
                    model = LOCAL_COMMAND_MODEL_LABEL,
                    reason = "Simple local command (no model call)",
                    localCommand = local,
                )
            }
        }

        // Auto mode: 2) Pick tier via simple deterministic rules.
        val tier = if (isPlanningOrResearchOrTask || hasImage || isComplexOrPlanningQuery(input)) {
            AutoRouteTier.FLASH
        } else {
            AutoRouteTier.LITE
        }
        val reason = when {
            isPlanningOrResearchOrTask -> "Planning/task/research uses Flash"
            hasImage -> "Image understanding uses Flash"
            tier == AutoRouteTier.FLASH -> "Complex prompt uses Flash"
            else -> "Easy question uses Flash-Lite"
        }

        // Auto mode: 3) Respect configured providers; prefer free over paid, and Gemini over OpenAI when tied.
        val chosen = pickProvider(configuredProviders)
            ?: return AutoRouteDecision(
                tier = tier,
                provider = null,
                model = if (tier == AutoRouteTier.FLASH) "gemini-3.8-flash" else "gemini-3.5-flash-lite",
                reason = "No AI provider is configured. Add a Gemini or OpenAI key in Settings.",
                isUnavailable = true,
            )

        val model = modelForTier(tier, chosen.provider)
        return AutoRouteDecision(
            tier = tier,
            provider = chosen.provider,
            model = model,
            reason = reason,
            requiresPaidConfirm = chosen.isPaid,
        )
    }

    private fun pickProvider(configured: List<ConfiguredProviderInfo>): ConfiguredProviderInfo? {
        if (configured.isEmpty()) return null
        val freeGemini = configured.firstOrNull { it.provider == ProviderType.GEMINI && !it.isPaid }
        if (freeGemini != null) return freeGemini
        val freeOther = configured.firstOrNull { !it.isPaid }
        if (freeOther != null) return freeOther
        val paidGemini = configured.firstOrNull { it.provider == ProviderType.GEMINI }
        if (paidGemini != null) return paidGemini
        return configured.first()
    }

    private fun modelForTier(tier: AutoRouteTier, provider: ProviderType): String = when (provider) {
        ProviderType.GEMINI -> if (tier == AutoRouteTier.FLASH) "gemini-3.8-flash" else "gemini-3.5-flash-lite"
        ProviderType.OPENAI -> if (tier == AutoRouteTier.FLASH) "gpt-4o" else "gpt-4o-mini"
    }

    private val LITE_OR_MINI_REGEX = Regex("""(^|[-_\s])(lite|mini)($|[-_\s])""", RegexOption.IGNORE_CASE)

    private fun tierForExplicitModel(model: String): AutoRouteTier {
        val lower = model.lowercase()
        return when {
            lower.contains("live") -> AutoRouteTier.LIVE_VOICE
            LITE_OR_MINI_REGEX.containsMatchIn(lower) -> AutoRouteTier.LITE
            else -> AutoRouteTier.FLASH
        }
    }

    fun strengthRank(model: String): Int {
        val lower = model.trim().lowercase()
        return when {
            lower == LOCAL_COMMAND_MODEL_LABEL.lowercase() -> 0
            LITE_OR_MINI_REGEX.containsMatchIn(lower) -> 1
            lower.contains("flash") || lower.startsWith("gpt-4o") || lower.startsWith("o") -> 2
            else -> 1
        }
    }

    fun isStrongerModel(candidate: String, current: String): Boolean =
        strengthRank(candidate) > strengthRank(current)

    /**
     * Retrying/escalating on a stronger model is allowed ONLY if no UI action has executed yet.
     */
    fun shouldEscalateToStrongerModel(
        hasExecutedAnyAction: Boolean,
        isFailureOrLowConfidence: Boolean,
    ): Boolean = !hasExecutedAnyAction && isFailureOrLowConfidence

    fun shortLabel(modelId: String): String {
        val clean = modelId.trim()
        return when {
            isAuto(clean) -> "Auto"
            clean == "gemini-3.5-flash-lite" -> "Lite"
            clean == "gemini-3.8-flash" -> "Flash"
            clean == "gemini-3.8-live" -> "Live"
            clean == "gpt-4o-mini" -> "4o-mini"
            clean == "gpt-4o" -> "GPT-4o"
            else -> clean.take(12)
        }
    }

    fun configuredProvidersFrom(
        keyManager: KeyManagerStore?,
        hasLegacyGeminiKey: Boolean,
    ): List<ConfiguredProviderInfo> {
        val out = mutableListOf<ConfiguredProviderInfo>()
        if (keyManager != null) {
            val keys = keyManager.listKeys()
            for (provider in ProviderType.entries) {
                val active = keys.firstOrNull { it.provider == provider && it.isEnabled }
                if (active != null) {
                    out.add(ConfiguredProviderInfo(provider = provider, isPaid = active.isPaid))
                }
            }
        }
        if (hasLegacyGeminiKey && out.none { it.provider == ProviderType.GEMINI }) {
            out.add(ConfiguredProviderInfo(provider = ProviderType.GEMINI, isPaid = false))
        }
        return out
    }
}

/**
 * Lightweight zero-migration tag stored inside persisted assistant/task message text so the UI
 * can always show which model answered (even after app restart) without changing the Room schema.
 */
object ChatModelTag {
    private val TAG_REGEX = Regex("""^<!--model:([^>]+)-->\n?""")

    fun attach(modelLabel: String, body: String): String {
        val cleanLabel = modelLabel.trim().replace("-->", "").take(64)
        if (cleanLabel.isEmpty()) return body
        val (_, stripped) = strip(body)
        return "<!--model:$cleanLabel-->\n$stripped"
    }

    fun strip(text: String): Pair<String?, String> {
        val match = TAG_REGEX.find(text) ?: return null to text
        val label = match.groupValues[1].trim().ifEmpty { null }
        val rest = text.substring(match.range.last + 1)
        return label to rest
    }

    fun bodyOnly(text: String): String = strip(text).second
}
