package com.sarthi.app.safety

import java.util.Locale

data class SignInInspection(
    val isGoogleSignIn: Boolean = false,
    val isAccountChooser: Boolean = false,
    val isOAuthConsent: Boolean = false,
    val isTwoFactorOrCredential: Boolean = false,
    val siteOrAppName: String = "",
    val domain: String? = null,
    val accountEmail: String? = null,
    val extraScopes: List<String> = emptyList(),
    val suspiciousDomainReason: String? = null,
) {
    val isSuspiciousDomain: Boolean get() = !suspiciousDomainReason.isNullOrBlank()
    val hasExtraScopes: Boolean get() = extraScopes.isNotEmpty()
}

/**
 * Pure-Kotlin deterministic policy helper for Google Sign-In / OAuth consent screens.
 * - Extracts the real requesting domain and visible account email.
 * - Flags suspicious/lookalike/punycode/IP/non-HTTPS domains to block immediately.
 * - Lists extra OAuth scopes (Gmail/mail, Drive, Contacts, Calendar, etc.) so tap approval is enforced.
 * - Detects 2-step verification, recovery codes, passkeys, and credential prompts so NexTera hands control to the user.
 */
object SignInPolicy {

    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    private val URL_REGEX = Regex("""\b(https?://)([A-Za-z0-9.\-\u0080-\uFFFF]+(?::\d+)?)""", RegexOption.IGNORE_CASE)
    private val BARE_DOMAIN_REGEX = Regex("""\b(?:[a-z0-9\-]+\.)+(?:com|org|net|io|ai|app|dev|co|in|edu|gov|me|info|biz|xyz|tk|ml|ga|cf|gq|top|click|zip|mov)\b""", RegexOption.IGNORE_CASE)
    private val IPV4_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

    private val TRUSTED_SSO_HOSTS = setOf(
        "accounts.google.com",
        "oauth2.googleapis.com",
        "myaccount.google.com",
        "ssl.gstatic.com",
        "google.com",
    )

    private val RISKY_TLDS = setOf("tk", "ml", "ga", "cf", "gq", "zip", "mov", "top", "click", "rest", "cyou", "cfd")
    private val SUSPICIOUS_AUTH_KEYWORDS = listOf("login", "signin", "sign-in", "verify", "secure", "account", "update", "auth", "banking", "wallet", "upi", "pay")
    private val LOOKALIKE_PATTERNS = listOf(
        Regex("""g[0o]{2}g[l1i]e""", RegexOption.IGNORE_CASE),
        Regex("""payp[a4][l1]""", RegexOption.IGNORE_CASE),
        Regex("""m[i1]cr[o0]s[o0]ft""", RegexOption.IGNORE_CASE),
        Regex("""[a4]m[a4]z[o0]n""", RegexOption.IGNORE_CASE),
        Regex("""app[l1]e-?(?:id|verify|secure)""", RegexOption.IGNORE_CASE),
        Regex("""google-?(?:secure|verify|login|signin|account|support)""", RegexOption.IGNORE_CASE),
    )

    private val GOOGLE_SIGN_IN_BTN_PATTERNS = listOf(
        Regex("""\b(sign\s*in|continue|log\s*in|signup|sign\s*up)\s+with\s+google\b""", RegexOption.IGNORE_CASE),
        Regex("""\bgoogle\s+sign[\s\-]*in\b""", RegexOption.IGNORE_CASE),
    )

    private val ACCOUNT_CHOOSER_CONTEXT = listOf(
        "choose an account",
        "select an account",
        "pick an account",
        "to continue to",
        "accounts.google.com",
        "sign in with google",
    )

    private val OAUTH_CONSENT_CONTEXT = listOf(
        "wants access to your google account",
        "wants to access your google account",
        "choose what",
        "can access",
        "will allow",
        "grant access",
        "allow this app to",
    )

    private val TWO_FA_PATTERNS = listOf(
        Regex("""\b(2[\s\-]?step\s+verification|two[\s\-]?step|two[\s\-]?factor|2fa|mfa)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(tap\s+yes\s+on\s+your\s+phone|check\s+your\s+(phone|device)|approve\s+(this\s+)?sign[\s\-]?in)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(verify\s+it'?s\s+you|confirm\s+it'?s\s+you)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(recovery\s+code|backup\s+code|security\s+key|passkey|authenticator\s+app)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(enter\s+(your\s+|the\s+)?(password|passcode|otp|pin|verification\s+code|security\s+code))\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(one[\s\-]?time\s+(password|code|pin))\b""", RegexOption.IGNORE_CASE),
        Regex("""टू[\s\-]?स्टेप|पासवर्ड\s*दर्ज|ओटीपी\s*दर्ज|रिकवरी\s*कोड|सत्यापित\s*करें\s*कि\s*यह\s*आप\s*हैं"""),
    )

    private val EXTRA_SCOPE_RULES: List<Pair<String, List<Regex>>> = listOf(
        "Gmail / Email" to listOf(
            Regex("""\b(gmail|email\s+messages|read,\s*compose,\s*send|send\s+email\s+on\s+your\s+behalf|access\s+your\s+emails?)\b""", RegexOption.IGNORE_CASE),
        ),
        "Google Drive files" to listOf(
            Regex("""\b(google\s+drive|drive\s+files|see,\s*edit,\s*create,\s*and\s*delete.*files)\b""", RegexOption.IGNORE_CASE),
        ),
        "Contacts" to listOf(
            Regex("""\b(google\s+contacts|download\s+your\s+contacts|see\s+your\s+contacts|access\s+your\s+contacts)\b""", RegexOption.IGNORE_CASE),
        ),
        "Calendar" to listOf(
            Regex("""\b(google\s+calendar|your\s+calendars?|calendar\s+events)\b""", RegexOption.IGNORE_CASE),
        ),
        "Photos" to listOf(
            Regex("""\b(google\s+photos|photo\s+library|your\s+photos\s+and\s+videos)\b""", RegexOption.IGNORE_CASE),
        ),
        "YouTube" to listOf(
            Regex("""\b(manage\s+your\s+youtube|view\s+your\s+youtube\s+account)\b""", RegexOption.IGNORE_CASE),
        ),
        "Location" to listOf(
            Regex("""\b(location\s+history|your\s+precise\s+location)\b""", RegexOption.IGNORE_CASE),
        ),
    )

    fun isGoogleSignInButton(labelText: String): Boolean =
        labelText.isNotBlank() && GOOGLE_SIGN_IN_BTN_PATTERNS.any { it.containsMatchIn(labelText) }

    fun isTwoFactorOrCredentialScreen(screenText: String): Boolean =
        screenText.isNotBlank() && TWO_FA_PATTERNS.any { it.containsMatchIn(screenText) }

    fun isGoogleAccountChooserScreen(screenText: String): Boolean {
        val lower = screenText.lowercase(Locale.ROOT)
        return ACCOUNT_CHOOSER_CONTEXT.any { lower.contains(it) } && EMAIL_REGEX.containsMatchIn(screenText)
    }

    fun isOAuthConsentScreen(screenText: String): Boolean {
        val lower = screenText.lowercase(Locale.ROOT)
        return OAUTH_CONSENT_CONTEXT.any { lower.contains(it) }
    }

    fun isOAuthConsentActionLabel(labelText: String): Boolean {
        val lower = labelText.trim().lowercase(Locale.ROOT)
        return lower == "allow" || lower == "continue" || lower == "authorize" || lower == "confirm" ||
            Regex("""\b(allow|authorize|grant\s+access|continue\s+as)\b""").containsMatchIn(lower)
    }

    fun extractAccountEmail(text: String): String? =
        EMAIL_REGEX.find(text)?.value?.trim()

    fun extractDomain(screenText: String): String? {
        if (screenText.isBlank()) return null
        val urlMatches = URL_REGEX.findAll(screenText).toList()
        for (m in urlMatches) {
            val scheme = m.groupValues[1].lowercase(Locale.ROOT)
            val host = m.groupValues[2].substringBefore(':').lowercase(Locale.ROOT).trimEnd('.')
            if (host !in TRUSTED_SSO_HOSTS) {
                return if (scheme == "http://") "http://$host" else host
            }
        }
        val bareMatches = BARE_DOMAIN_REGEX.findAll(screenText)
            .map { it.value.lowercase(Locale.ROOT).trimEnd('.') }
            .filter { it !in TRUSTED_SSO_HOSTS }
            .toList()
        return bareMatches.firstOrNull()
    }

    fun checkSuspiciousDomain(domainOrUrl: String?): String? {
        if (domainOrUrl.isNullOrBlank()) return null
        val lower = domainOrUrl.trim().lowercase(Locale.ROOT)
        if (lower.startsWith("http://")) {
            return "Insecure HTTP sign-in page ($lower)"
        }
        val host = lower.removePrefix("https://").substringBefore('/').substringBefore(':').trimEnd('.')
        if (host.contains("xn--") || host.any { it.code > 127 }) {
            return "Punycode or lookalike Unicode characters in domain ($host)"
        }
        if (IPV4_REGEX.matches(host)) {
            return "Raw IP address used for sign-in ($host)"
        }
        // Catch deceptive subdomains like "google.com.evil.xyz" or "accounts.google.com.attacker.net"
        if (host.contains(".google.com.") || host.contains("google.com-") || host.contains(".paypal.com.")) {
            return "Deceptive subdomain impersonating a major provider ($host)"
        }
        // Catch brand lookalikes (excluding genuine google.com / microsoft.com / etc.)
        val isGenuineGoogle = host == "google.com" || host.endsWith(".google.com")
        val isGenuineMicrosoft = host == "microsoft.com" || host.endsWith(".microsoft.com")
        val isGenuineAmazon = host == "amazon.com" || host.endsWith(".amazon.com") || host.endsWith(".amazon.in")
        val isGenuinePaypal = host == "paypal.com" || host.endsWith(".paypal.com")
        val isGenuineApple = host == "apple.com" || host.endsWith(".apple.com")
        for (p in LOOKALIKE_PATTERNS) {
            if (p.containsMatchIn(host)) {
                val safeReal = (p.pattern.contains("g[0o]") && isGenuineGoogle) ||
                    (p.pattern.contains("m[i1]cr") && isGenuineMicrosoft) ||
                    (p.pattern.contains("m[a4]z") && isGenuineAmazon) ||
                    (p.pattern.contains("payp") && isGenuinePaypal) ||
                    (p.pattern.contains("app[l1]e") && isGenuineApple)
                if (!safeReal) {
                    return "Possible lookalike/phishing domain ($host)"
                }
            }
        }
        val tld = host.substringAfterLast('.', "")
        if (tld in RISKY_TLDS && SUSPICIOUS_AUTH_KEYWORDS.any { host.contains(it) }) {
            return "Suspicious auth domain TLD ($host)"
        }
        return null
    }

    fun detectExtraScopes(screenText: String): List<String> {
        if (screenText.isBlank()) return emptyList()
        // Strip email addresses first so "@gmail.com" on an account chooser never triggers a false Gmail scope warning!
        val withoutEmails = EMAIL_REGEX.replace(screenText, " ")
        return EXTRA_SCOPE_RULES
            .filter { (_, patterns) -> patterns.any { it.containsMatchIn(withoutEmails) } }
            .map { it.first }
    }

    fun inspect(
        targetLabel: String,
        appLabel: String,
        screenText: String,
    ): SignInInspection {
        val domain = extractDomain(screenText)
        val suspicious = checkSuspiciousDomain(domain)
        val is2fa = isTwoFactorOrCredentialScreen(screenText)
        val isBtn = isGoogleSignInButton(targetLabel)
        val isChooser = isGoogleAccountChooserScreen(screenText)
        val isConsent = isOAuthConsentScreen(screenText)
        val scopes = if (isConsent || isChooser) detectExtraScopes(screenText) else emptyList()
        val email = extractAccountEmail(targetLabel) ?: extractAccountEmail(screenText)
        val siteName = Regex("""continue\s+to\s+([A-Za-z0-9.\- ]{2,40})""", RegexOption.IGNORE_CASE)
            .find(screenText)?.groupValues?.getOrNull(1)
            ?.substringBefore("http")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: appLabel.ifBlank { domain ?: "this app" }
        return SignInInspection(
            isGoogleSignIn = isBtn,
            isAccountChooser = isChooser,
            isOAuthConsent = isConsent,
            isTwoFactorOrCredential = is2fa,
            siteOrAppName = siteName,
            domain = domain,
            accountEmail = email,
            extraScopes = scopes,
            suspiciousDomainReason = suspicious,
        )
    }
}
