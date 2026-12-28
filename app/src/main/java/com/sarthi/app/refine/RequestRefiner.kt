package com.sarthi.app.refine

import com.sarthi.app.fastactions.FastActionParser
import com.sarthi.app.providers.AutoModelRouter
import java.util.Locale

enum class MissingField {
    ACTION,
    TARGET,
    CONTENT,
    CONFIRM_RECIPIENT,
}

data class ConversationContextHint(
    val lastApp: String? = null,
    val lastRecipient: String? = null,
    val lastAction: String? = null,
)

sealed class RefinedRequest {
    data class ClearFastAction(val command: String, val elapsedMs: Long) : RefinedRequest()
    data class ClearLocalCommand(val command: String, val elapsedMs: Long) : RefinedRequest()
    data class AskUser(
        val question: String,
        val missingField: MissingField,
        val partialApp: String? = null,
        val partialRecipient: String? = null,
        val partialText: String? = null,
        val elapsedMs: Long = 0L,
    ) : RefinedRequest()
    data class NeedsLightModel(
        val rawInput: String,
        val reason: String,
        val elapsedMs: Long = 0L,
    ) : RefinedRequest()
    data class NormalChat(val rawInput: String, val elapsedMs: Long = 0L) : RefinedRequest()
}

/**
 * Rule-based request refiner — runs strictly locally BEFORE any LLM call:
 * - Clear action + target + content -> execute immediately (0 model calls).
 * - Missing target/content -> asks ONE short question (NEVER guesses a recipient or text).
 * - Uses the light model ONLY when local rules cannot parse an action-like request.
 */
object RequestRefiner {

    private val NEW_PERSON_EXPLICIT_REGEX = Regex(
        """\b(new\s+(?:person|contact|chat|account)|never\s+chatted|stranger|even\s+if\s+new)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val PRONOUN_TARGETS = setOf(
        "him", "her", "them", "someone", "somebody", "anyone", "that person", "that guy", "that girl", "uska", "usko",
    )

    fun explicitlyAllowsNewPerson(input: String): Boolean =
        NEW_PERSON_EXPLICIT_REGEX.containsMatchIn(input)

    fun refine(
        rawInput: String,
        contextHint: ConversationContextHint = ConversationContextHint(),
        clockMs: () -> Long = { System.currentTimeMillis() },
    ): RefinedRequest {
        val startMs = clockMs()
        val raw = rawInput.trim().trimEnd('.', '!', '?', '।')
        if (raw.isEmpty()) {
            return RefinedRequest.AskUser("What would you like me to do?", MissingField.ACTION, elapsedMs = clockMs() - startMs)
        }

        // 1. Complete Fast Action (action + target + content all present) -> run immediately, 0 model calls.
        if (FastActionParser.parse(raw) != null) {
            return RefinedRequest.ClearFastAction(raw, elapsedMs = clockMs() - startMs)
        }

        // 2. Complete simple local phone command -> run immediately, 0 model calls.
        if (AutoModelRouter.matchLocalCommand(raw) != null) {
            return RefinedRequest.ClearLocalCommand(raw, elapsedMs = clockMs() - startMs)
        }

        val lower = raw.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

        // 3. Incomplete CALL requests -> ask ONE short question, never guess.
        if (lower == "call" || lower == "dial" || lower == "phone" || lower == "make a call") {
            return RefinedRequest.AskUser("Who do you want to call?", MissingField.TARGET, partialApp = "phone", elapsedMs = clockMs() - startMs)
        }
        Regex("""^(?:call|dial)\s+(him|her|them|someone|somebody|anyone)$""").matchEntire(lower)?.let {
            val hint = contextHint.lastRecipient
            val q = if (!hint.isNullOrBlank()) "Do you want me to call $hint?" else "Who do you want to call?"
            return RefinedRequest.AskUser(q, if (hint != null) MissingField.CONFIRM_RECIPIENT else MissingField.TARGET, partialApp = "phone", partialRecipient = hint, elapsedMs = clockMs() - startMs)
        }

        // 4. Incomplete MESSAGING requests (WhatsApp / Instagram / SMS / generic message)
        if (Regex("""^(?:send\s+(?:a\s+)?)?(?:message|msg|text|whatsapp|dm|sms)(?:\s+(?:someone|somebody|him|her|them))?$""").matches(lower)) {
            val app = detectApp(lower) ?: contextHint.lastApp
            val hint = contextHint.lastRecipient
            val q = if (!hint.isNullOrBlank() && Regex("""\b(him|her|them)\b""").containsMatchIn(lower)) {
                "Do you want to message $hint${app?.let { " on $it" }.orEmpty()}? If yes, what should I say?"
            } else {
                "Who do you want to message${app?.let { " on $it" }.orEmpty()}?"
            }
            return RefinedRequest.AskUser(q, MissingField.TARGET, partialApp = app, partialRecipient = hint.takeIf { Regex("""\b(him|her|them)\b""").containsMatchIn(lower) }, elapsedMs = clockMs() - startMs)
        }

        // Missing MESSAGE TEXT: e.g. "message Rahul", "whatsapp Rahul", "dm @john on instagram", "text Mom"
        Regex("""^(?:send\s+(?:a\s+)?)?(whatsapp|sms|dm|message|msg|text)\s+(?:to\s+)?(.+?)(?:\s+on\s+(whatsapp|instagram|sms))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw)?.let { m ->
                val verb = m.groupValues[1].lowercase(Locale.ROOT)
                val targetRaw = m.groupValues[2].trim()
                val explicitApp = m.groupValues[3].lowercase(Locale.ROOT).ifEmpty { null }
                val app = when {
                    explicitApp != null -> explicitApp
                    verb == "whatsapp" -> "whatsapp"
                    verb == "dm" -> "instagram"
                    verb == "sms" -> "sms"
                    else -> contextHint.lastApp ?: "whatsapp"
                }
                if (targetRaw.lowercase(Locale.ROOT) in PRONOUN_TARGETS) {
                    val hint = contextHint.lastRecipient
                    val q = if (!hint.isNullOrBlank()) "Do you want to message $hint on $app? What should I say?" else "Who should I message on $app?"
                    return RefinedRequest.AskUser(q, MissingField.TARGET, partialApp = app, elapsedMs = clockMs() - startMs)
                }
                // Guard against treating a full sentence with "saying"/"with" as missing content.
                if (!Regex("""\b(saying|with|about|that)\b""", RegexOption.IGNORE_CASE).containsMatchIn(targetRaw) &&
                    targetRaw.split(Regex("""\s+""")).size <= 3
                ) {
                    return RefinedRequest.AskUser(
                        question = "What message should I send to $targetRaw?",
                        missingField = MissingField.CONTENT,
                        partialApp = app,
                        partialRecipient = targetRaw,
                        elapsedMs = clockMs() - startMs,
                    )
                }
            }

        // Missing RECIPIENT: e.g. "say hello", "send hi", "tell them I am late"
        Regex("""^(?:say|send)\s+["']?(.+?)["']?$""", RegexOption.IGNORE_CASE).matchEntire(raw)?.let { m ->
            val text = m.groupValues[1].trim()
            if (text.isNotEmpty() && !text.equals("it", true) && !text.equals("this", true) && !text.equals("that", true)) {
                val hint = contextHint.lastRecipient
                val q = if (!hint.isNullOrBlank()) {
                    "Send \"$text\" to $hint?"
                } else {
                    "Who should I send \"$text\" to?"
                }
                return RefinedRequest.AskUser(
                    question = q,
                    missingField = if (!hint.isNullOrBlank()) MissingField.CONFIRM_RECIPIENT else MissingField.TARGET,
                    partialApp = contextHint.lastApp ?: "whatsapp",
                    partialRecipient = hint,
                    partialText = text,
                    elapsedMs = clockMs() - startMs,
                )
            }
        }

        // Vague command-like phrasing that local rules can't parse -> ONLY case that uses the light model.
        if (Regex("""^(?:send|message|text|dm|msg|tell|reply|call|set|turn|remind|change|open|do\s+it|do\s+that|fix\s+it)\b""", RegexOption.IGNORE_CASE).containsMatchIn(raw)) {
            return RefinedRequest.NeedsLightModel(
                rawInput = raw,
                reason = "Local rules couldn't unambiguously extract action, target, and content.",
                elapsedMs = clockMs() - startMs,
            )
        }

        return RefinedRequest.NormalChat(raw, elapsedMs = clockMs() - startMs)
    }

    /** Combines a user's follow-up answer to [pending] into a single clear command string. */
    fun combineClarification(pending: RefinedRequest.AskUser, reply: String): String? {
        val clean = reply.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase(Locale.ROOT)
        if (lower in setOf("no", "cancel", "stop", "never mind", "nahi", "mat")) return null

        val app = pending.partialApp ?: "whatsapp"
        return when (pending.missingField) {
            MissingField.CONTENT -> {
                val rec = pending.partialRecipient ?: return null
                when (app) {
                    "sms" -> "send sms to $rec saying $clean"
                    "instagram" -> "dm instagram @${rec.removePrefix("@")} saying $clean"
                    else -> "whatsapp $rec saying $clean"
                }
            }
            MissingField.TARGET -> {
                val text = pending.partialText
                if (!text.isNullOrBlank()) {
                    when (app) {
                        "sms" -> "send sms to $clean saying $text"
                        "instagram" -> "dm instagram @${clean.removePrefix("@")} saying $text"
                        else -> "whatsapp $clean saying $text"
                    }
                } else if (app == "phone") {
                    "call $clean"
                } else {
                    "$app $clean"
                }
            }
            MissingField.CONFIRM_RECIPIENT -> {
                val rec = pending.partialRecipient ?: return null
                val affirmed = lower in setOf("yes", "yeah", "yep", "haan", "ha", "ok", "okay", "sure", "send", "allow")
                if (!affirmed) return null
                val text = pending.partialText ?: return "call $rec"
                when (app) {
                    "sms" -> "send sms to $rec saying $text"
                    "instagram" -> "dm instagram @${rec.removePrefix("@")} saying $text"
                    else -> "whatsapp $rec saying $text"
                }
            }
            MissingField.ACTION -> clean
        }
    }

    private fun detectApp(lower: String): String? = when {
        lower.contains("whatsapp") -> "whatsapp"
        lower.contains("instagram") || lower.contains("dm") -> "instagram"
        lower.contains("sms") -> "sms"
        else -> null
    }
}
