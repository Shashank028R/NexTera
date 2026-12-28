package com.sarthi.app.fastactions

import java.net.URLEncoder
import java.util.Locale

/**
 * Deterministic, zero-LLM parser for fast Android actions.
 * Always rejects payment/purchase/UPI requests so they stay manual/blocked.
 */
object FastActionParser {

    private val PAYMENT_BLOCK_REGEX = Regex(
        """\b(pay|payment|upi|gpay|google\s*pay|phonepe|paytm|bhim|transfer\s+money|send\s+money|rupees|rs\.?|buy|checkout|purchase)\b|₹""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(rawInput: String): FastActionCommand? {
        val raw = rawInput.trim().trimEnd('.', '!', '?', '।')
        if (raw.isEmpty() || raw.length > 220) return null
        if (PAYMENT_BLOCK_REGEX.containsMatchIn(raw)) return null
        val cleaned = raw
            .replace(Regex("""^(?:please\s+|can you\s+|could you\s+)""", RegexOption.IGNORE_CASE), "")
            .trim()
        val lower = cleaned.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

        parseAlarm(cleaned, lower)?.let { return it }
        parseTimer(cleaned, lower)?.let { return it }
        parseTorch(lower)?.let { return it }
        parseDnd(lower)?.let { return it }
        parseBrightness(lower)?.let { return it }
        parseVolume(lower)?.let { return it }
        parseMedia(lower)?.let { return it }
        parseConnectivity(lower)?.let { return it }
        parseReplyNotification(cleaned)?.let { return it }
        parseWhatsApp(cleaned)?.let { return it }
        parseInstagram(cleaned)?.let { return it }
        parseSms(cleaned)?.let { return it }
        parseCall(cleaned)?.let { return it }
        return null
    }

    private fun parseAlarm(cleaned: String, lower: String): FastActionCommand.SetAlarm? {
        val m = Regex(
            """^(?:set\s+(?:an?\s+)?)?alarm\s+(?:for|at)?\s*(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?(?:\s+(?:called|labeled|named|for)\s+(.+))?$""",
            RegexOption.IGNORE_CASE,
        ).matchEntire(cleaned) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val mer = m.groupValues[3].replace(".", "").lowercase(Locale.ROOT)
        if (minute !in 0..59) return null
        when (mer) {
            "am" -> {
                if (hour !in 1..12) return null
                if (hour == 12) hour = 0
            }
            "pm" -> {
                if (hour !in 1..12) return null
                if (hour < 12) hour += 12
            }
            else -> if (hour !in 0..23) return null
        }
        val label = m.groupValues[4].trim()
        return FastActionCommand.SetAlarm(hour24 = hour, minute = minute, label = label)
    }

    private fun parseTimer(cleaned: String, lower: String): FastActionCommand.SetTimer? {
        val m = Regex(
            """^(?:set\s+(?:a\s+)?)?(?:(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\s+timer|timer\s+(?:for\s+)?(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)(?:\s+(?:for|called|named)\s+(.+))?)$""",
            RegexOption.IGNORE_CASE,
        ).matchEntire(cleaned) ?: return null
        val count = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull() ?: return null
        val unit = (m.groupValues[2].ifEmpty { m.groupValues[4] }).lowercase(Locale.ROOT)
        val label = m.groupValues[5].trim()
        if (count <= 0) return null
        val seconds = when {
            unit.startsWith("h") -> count * 3600
            unit.startsWith("m") -> count * 60
            else -> count
        }.coerceIn(1, 86_400)
        return FastActionCommand.SetTimer(durationSeconds = seconds, label = label)
    }

    private fun parseTorch(lower: String): FastActionCommand.SetTorch? = when {
        Regex("""^(?:turn\s+on\s+|enable\s+|switch\s+on\s+)?(?:torch|flashlight)(?:\s+on)?$""").matches(lower) &&
            !lower.contains("off") -> FastActionCommand.SetTorch(true)
        Regex("""^(?:turn\s+off\s+|disable\s+|switch\s+off\s+)?(?:torch|flashlight)(?:\s+off)?$""").matches(lower) &&
            lower.contains("off") -> FastActionCommand.SetTorch(false)
        else -> null
    }

    private fun parseDnd(lower: String): FastActionCommand.SetDnd? = when {
        Regex("""^(?:turn\s+on|enable|switch\s+on)\s+(?:dnd|do not disturb)$""").matches(lower) ||
            lower == "dnd on" || lower == "do not disturb on" -> FastActionCommand.SetDnd(true)
        Regex("""^(?:turn\s+off|disable|switch\s+off)\s+(?:dnd|do not disturb)$""").matches(lower) ||
            lower == "dnd off" || lower == "do not disturb off" -> FastActionCommand.SetDnd(false)
        else -> null
    }

    private fun parseBrightness(lower: String): FastActionCommand.SetBrightness? {
        if (lower == "max brightness" || lower == "full brightness") {
            return FastActionCommand.SetBrightness(100)
        }
        if (lower == "min brightness" || lower == "dim screen") {
            return FastActionCommand.SetBrightness(15)
        }
        val m = Regex("""^(?:set\s+)?(?:screen\s+)?brightness\s+(?:to\s+)?(\d{1,3})\s*%?$""").matchEntire(lower)
            ?: return null
        val pct = m.groupValues[1].toIntOrNull() ?: return null
        return FastActionCommand.SetBrightness(pct.coerceIn(0, 100))
    }

    private fun parseVolume(lower: String): FastActionCommand.SetVolume? {
        if (lower == "mute" || lower == "mute volume" || lower == "mute sound") {
            return FastActionCommand.SetVolume(VolumeStreamKind.MEDIA, mute = true)
        }
        if (lower == "unmute" || lower == "unmute volume" || lower == "unmute sound") {
            return FastActionCommand.SetVolume(VolumeStreamKind.MEDIA, mute = false)
        }
        if (Regex("""^(?:turn\s+up\s+(?:the\s+)?volume|volume\s+up|increase\s+volume|louder)$""").matches(lower)) {
            return FastActionCommand.SetVolume(VolumeStreamKind.MEDIA, delta = 1)
        }
        if (Regex("""^(?:turn\s+down\s+(?:the\s+)?volume|volume\s+down|decrease\s+volume|quieter|lower\s+volume)$""").matches(lower)) {
            return FastActionCommand.SetVolume(VolumeStreamKind.MEDIA, delta = -1)
        }
        val m = Regex("""^(?:set\s+)?(media|ring|ringtone|alarm|call)?\s*volume\s+(?:to\s+)?(\d{1,3})\s*%?$""").matchEntire(lower)
            ?: return null
        val stream = when (m.groupValues[1]) {
            "ring", "ringtone" -> VolumeStreamKind.RING
            "alarm" -> VolumeStreamKind.ALARM
            "call" -> VolumeStreamKind.CALL
            else -> VolumeStreamKind.MEDIA
        }
        val pct = m.groupValues[2].toIntOrNull() ?: return null
        return FastActionCommand.SetVolume(stream = stream, levelPercent = pct.coerceIn(0, 100))
    }

    private fun parseMedia(lower: String): FastActionCommand.Media? = when (lower) {
        "play music", "resume music", "play media", "resume media" ->
            FastActionCommand.Media(MediaCommand.PLAY)
        "pause music", "stop music", "pause media", "pause song" ->
            FastActionCommand.Media(MediaCommand.PAUSE)
        "play pause", "play/pause", "toggle music" ->
            FastActionCommand.Media(MediaCommand.PLAY_PAUSE)
        "next song", "next track", "skip song", "skip track", "skip" ->
            FastActionCommand.Media(MediaCommand.NEXT)
        "previous song", "previous track", "last song", "prev track" ->
            FastActionCommand.Media(MediaCommand.PREVIOUS)
        else -> null
    }

    private fun parseConnectivity(lower: String): FastActionCommand.Connectivity? {
        val m = Regex("""^(?:(turn\s+on|enable|switch\s+on|turn\s+off|disable|switch\s+off|open|toggle)\s+)?(wi-?fi|bluetooth)(?:\s+(on|off|panel|toggle))?$""")
            .matchEntire(lower) ?: return null
        val verb = m.groupValues[1]
        val kindStr = m.groupValues[2]
        val tail = m.groupValues[3]
        if (verb.isEmpty() && tail.isEmpty()) return null
        val kind = if (kindStr.startsWith("blue")) ConnectivityKind.BLUETOOTH else ConnectivityKind.WIFI
        val enabled = when {
            verb.contains("off") || tail == "off" -> false
            verb.contains("on") || verb == "enable" || tail == "on" -> true
            else -> null
        }
        return FastActionCommand.Connectivity(kind, enabled)
    }

    private fun parseReplyNotification(cleaned: String): FastActionCommand.ReplyNotification? {
        val m = Regex(
            """^reply\s+(?:to\s+)?(.+?)(?:\s+on\s+\w+)?\s+(?:saying|with|:)\s+(.+)$""",
            RegexOption.IGNORE_CASE,
        ).matchEntire(cleaned) ?: return null
        val sender = m.groupValues[1].trim()
        val text = m.groupValues[2].trim()
        if (sender.isEmpty() || text.isEmpty()) return null
        return FastActionCommand.ReplyNotification(senderQuery = sender, text = text)
    }

    private fun parseWhatsApp(cleaned: String): FastActionCommand.SendWhatsApp? {
        val patterns = listOf(
            Regex("""^(?:send\s+(?:a\s+)?)?whatsapp\s+(?:message\s+)?(?:to\s+)?(.+?)\s+(?:saying|with|text|:)\s+(.+)$""", RegexOption.IGNORE_CASE),
            Regex("""^(?:send\s+(?:a\s+)?)?(?:message|msg|text)\s+(.+?)\s+on\s+whatsapp\s+(?:saying|:)\s+(.+)$""", RegexOption.IGNORE_CASE),
            Regex("""^(?:send\s+(?:a\s+)?)?(?:message|msg|text)\s+(.+?)\s+on\s+whatsapp\s+(.+)$""", RegexOption.IGNORE_CASE),
            Regex("""^whatsapp\s+([A-Za-z0-9+\-().\s]{2,28}?)\s*,\s*(.+)$""", RegexOption.IGNORE_CASE),
        )
        for (p in patterns) {
            val m = p.matchEntire(cleaned) ?: continue
            val target = m.groupValues[1].trim()
            val text = m.groupValues[2].trim()
            if (target.isNotEmpty() && text.isNotEmpty()) {
                return FastActionCommand.SendWhatsApp(target = target, text = text)
            }
        }
        return null
    }

    private fun parseInstagram(cleaned: String): FastActionCommand.OpenInstagramChat? {
        val patterns = listOf(
            Regex("""^(?:dm|message|chat\s+with|open\s+instagram\s+chat\s+(?:with)?)\s+@?([A-Za-z0-9._]{2,30})\s+on\s+instagram(?:\s+(?:saying|:)\s+(.+))?$""", RegexOption.IGNORE_CASE),
            Regex("""^(?:instagram\s+(?:dm|chat|message)|dm\s+instagram)\s+@?([A-Za-z0-9._]{2,30})(?:\s+(?:saying|:)\s+(.+))?$""", RegexOption.IGNORE_CASE),
            Regex("""^open\s+instagram\s+chat\s+(?:with\s+)?@?([A-Za-z0-9._]{2,30})$""", RegexOption.IGNORE_CASE),
        )
        for (p in patterns) {
            val m = p.matchEntire(cleaned) ?: continue
            val user = m.groupValues[1].trim().removePrefix("@")
            val text = m.groupValues.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
            if (user.isNotEmpty()) {
                return FastActionCommand.OpenInstagramChat(username = user, text = text)
            }
        }
        return null
    }

    private fun parseSms(cleaned: String): FastActionCommand.SendSms? {
        val m = Regex(
            """^(?:send\s+(?:an?\s+)?)?(?:sms|text\s+message)\s+(?:to\s+)?(.+?)\s+(?:saying|with|:)\s+(.+)$""",
            RegexOption.IGNORE_CASE,
        ).matchEntire(cleaned) ?: return null
        val target = m.groupValues[1].trim()
        val text = m.groupValues[2].trim()
        if (target.isEmpty() || text.isEmpty()) return null
        return FastActionCommand.SendSms(target = target, text = text)
    }

    private fun parseCall(cleaned: String): FastActionCommand.Call? {
        val m = Regex(
            """^(?:call|dial|phone)\s+(.+?)(?:\s+on\s+speaker(?:phone)?)?$""",
            RegexOption.IGNORE_CASE,
        ).matchEntire(cleaned) ?: return null
        val speaker = Regex("""\bon\s+speaker(?:phone)?\b""", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)
        val target = m.groupValues[1]
            .replace(Regex("""\bon\s+speaker(?:phone)?$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (target.isEmpty() || target.length > 40) return null
        if (Regex("""\b(and|then|whatsapp|instagram|message)\b""", RegexOption.IGNORE_CASE).containsMatchIn(target)) {
            return null
        }
        return FastActionCommand.Call(target = target, speakerphone = speaker)
    }
}

object FastActionLinks {
    fun normalizeWhatsAppDigits(rawNumber: String, defaultCountryCode: String = "91"): String {
        val trimmed = rawNumber.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return if (digits.length == 10 && !trimmed.startsWith("+")) {
            "$defaultCountryCode$digits"
        } else {
            digits.trimStart('0')
        }
    }

    fun buildWhatsAppDeepLink(digits: String, text: String): String {
        val cleanDigits = digits.filter { it.isDigit() }
        val encodedText = URLEncoder.encode(text, Charsets.UTF_8.name()).replace("+", "%20")
        return "https://api.whatsapp.com/send?phone=$cleanDigits&text=$encodedText"
    }

    fun buildInstagramChatLink(username: String): String {
        val clean = username.trim().removePrefix("@").replace(Regex("""[^A-Za-z0-9._]"""), "")
        return "https://ig.me/m/$clean"
    }

    /**
     * Checks that BOTH the expected recipient (name or last 10 digits) AND the prefilled text
     * appear on the WhatsApp screen JSON before tapping Send.
     */
    fun verifyWhatsAppChatScreen(
        screenJson: String,
        expectedName: String?,
        expectedDigits: String,
        expectedText: String,
    ): Boolean {
        if (screenJson.isBlank()) return false
        val lowerScreen = screenJson.lowercase(Locale.ROOT)
        val screenDigits = screenJson.filter { it.isDigit() }
        val tail10 = expectedDigits.takeLast(10)

        val recipientOk = (!expectedName.isNullOrBlank() && lowerScreen.contains(expectedName.trim().lowercase(Locale.ROOT))) ||
            (tail10.length >= 7 && screenDigits.contains(tail10))

        val snippet = expectedText.trim().lowercase(Locale.ROOT).take(32)
        val textOk = snippet.isNotEmpty() && lowerScreen.contains(snippet)

        return recipientOk && textOk
    }
}
