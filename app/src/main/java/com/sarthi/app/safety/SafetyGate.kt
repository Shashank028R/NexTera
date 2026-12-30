package com.sarthi.app.safety

import java.util.Locale

/**
 * Deterministic safety gate enforced in code before any action executes.
 * No prompt, model output, or screen text may bypass these checks.
 *
 * Phase 17:
 * - Calls and messages support voice approval ("allow") ONLY after full readout
 *   from the live mic, unlocked, single-use, 20s expiry.
 * - Payments, purchases, price buttons, and UPI/banking actions are BLOCKED:
 *   never tapped by NexTera and never voice-approved.
 * - Delete, reset, uninstall, sign-out, permissions, and security settings
 *   always require a manual screen tap.
 */
class SafetyGate(
    private val blockedPackagesStore: BlockedPackagesStore,
    private val ownPackageName: String = SafetyDefaults.OWN_PACKAGE,
    private val messagingPackages: Set<String> = SafetyDefaults.MESSAGING_AND_EMAIL_PACKAGES,
    private val sensitivePackages: Set<String> = SafetyDefaults.SENSITIVE_APP_PACKAGES,
) {

    fun evaluate(action: AgentAction, context: SafetyContext): SafetyDecision {
        // Read-only / non-mutating lifecycle actions.
        if (action is AgentAction.ReadScreen ||
            action is AgentAction.Wait ||
            action is AgentAction.AskUser ||
            action is AgentAction.Done
        ) {
            return SafetyDecision.Allow
        }

        // Escape navigation is always permitted so the user/agent can exit any app safely.
        if (action is AgentAction.Home ||
            action is AgentAction.Back ||
            action is AgentAction.Recents ||
            action is AgentAction.Notifications
        ) {
            return SafetyDecision.Allow
        }

        val blockedPackages = blockedPackagesStore.getBlockedPackages()
        val fgPkg = context.foregroundPackage.trim()
        val appLabel = context.foregroundAppLabel.ifBlank { fgPkg.ifBlank { "Current app" } }

        // 1. BLOCK: Any action inside banking, UPI, or password-manager apps (including screenshot & highlight).
        if (fgPkg in blockedPackages) {
            return SafetyDecision.Block(
                "Blocked: actions inside $appLabel ($fgPkg) are prohibited for safety. Please touch the screen yourself and enter any PIN.",
            )
        }

        // Screenshot, visual highlight, notification reads, file metadata search, and read-only web search are allowed outside blocked apps.
        if (action is AgentAction.Screenshot ||
            action is AgentAction.Highlight ||
            action is AgentAction.ReadNotifications ||
            action is AgentAction.FindFiles ||
            action is AgentAction.WebSearch
        ) {
            return SafetyDecision.Allow
        }

        // 1b. BLOCK: Opening a banking, UPI, or password-manager app directly.
        if (action is AgentAction.OpenApp) {
            val targetPkg = context.resolvedAppPackage?.trim()
            if (!targetPkg.isNullOrEmpty() && targetPkg in blockedPackages) {
                val targetLabel = context.resolvedAppLabel ?: action.name
                return SafetyDecision.Block(
                    "Blocked: opening $targetLabel ($targetPkg) is prohibited by safety rules.",
                )
            }
            return SafetyDecision.Allow
        }

        // 1c. CONFIRM (voice-eligible): Placing a phone call requires explicit tap or spoken "allow" after readout.
        if (action is AgentAction.CallContact) {
            val recipient = context.resolvedCallLabel?.takeIf { it.isNotBlank() } ?: action.target
            val number = context.resolvedCallNumber?.takeIf { it.isNotBlank() } ?: action.target
            val actionSummary = if (action.speakerphone) "Call $recipient on speaker" else "Call $recipient"
            return SafetyDecision.Confirm(
                reason = "Placing a phone call requires your approval.",
                appLabel = "Phone",
                actionSummary = actionSummary,
                voiceApprovalEligible = true,
                approvalKind = ApprovalKind.CALL,
                recipient = recipient,
                appOrNumber = number,
                messageText = null,
                fingerprint = ApprovalFingerprint.compute(
                    kind = ApprovalKind.CALL,
                    packageName = "phone",
                    recipient = recipient,
                    appOrNumber = number,
                    messageText = null,
                    actionSummary = actionSummary,
                ),
            )
        }

        // 1d. BLOCK blocked target apps & CONFIRM explicit sharing for generic ShareFileToApp.
        if (action is AgentAction.ShareFileToApp) {
            val targetPkg = context.resolvedAppPackage?.trim()
            val targetLabel = context.resolvedAppLabel?.takeIf { it.isNotBlank() } ?: action.appName
            if (!targetPkg.isNullOrEmpty() && targetPkg in blockedPackages) {
                return SafetyDecision.Block(
                    "Blocked: sharing files to $targetLabel ($targetPkg) is prohibited by safety rules.",
                )
            }
            val captionNote = action.text?.trim()?.takeIf { it.isNotEmpty() }?.let { "\nPrompt: $it" }.orEmpty()
            val msgSummary = "File: ${action.fileName}$captionNote"
            return SafetyDecision.Confirm(
                reason = "Confirm sharing this local file to $targetLabel.",
                appLabel = targetLabel,
                actionSummary = "Share \"${action.fileName}\" to $targetLabel",
                voiceApprovalEligible = true,
                approvalKind = ApprovalKind.MESSAGE,
                recipient = targetLabel,
                appOrNumber = targetLabel,
                messageText = msgSummary,
                fingerprint = ApprovalFingerprint.compute(
                    kind = ApprovalKind.MESSAGE,
                    packageName = targetPkg ?: targetLabel.lowercase(Locale.ROOT),
                    recipient = targetLabel,
                    appOrNumber = targetLabel,
                    messageText = msgSummary,
                    actionSummary = "Share \"${action.fileName}\" to $targetLabel",
                ),
            )
        }

        // 2. BLOCK: Changing NexTera/Sarthi's own safety settings (inside the app or system Settings).
        if (isChangingOwnSafetySettings(action, context)) {
            return SafetyDecision.Block(
                "Blocked: changing NexTera/Sarthi's own safety or protection settings is not allowed.",
            )
        }

        // 3. BLOCK: Typing into password, OTP, or PIN fields.
        if (action is AgentAction.TypeText && isSensitiveCredentialField(context.targetNode)) {
            return SafetyDecision.Block(
                "Blocked: typing into password, OTP, or PIN fields is not allowed.",
            )
        }

        // 3b. BLOCK: Tapping digit keys on custom PIN / passcode / OTP keypad screens.
        if ((action is AgentAction.Tap || action is AgentAction.LongPress) &&
            isCustomPinKeypadTap(context.targetNode, context.screenSummaryText)
        ) {
            return SafetyDecision.Block(
                "Blocked: entering digits on a PIN, passcode, or OTP keypad is not allowed.",
            )
        }

        // 3c. BLOCK: 2-step verification, recovery codes, passkeys, and credential approval prompts.
        if ((action is AgentAction.Tap || action is AgentAction.LongPress) &&
            context.targetNode != null &&
            SignInPolicy.isTwoFactorOrCredentialScreen(context.screenSummaryText)
        ) {
            val targetLower = context.targetNode.safetyLabelText().lowercase(Locale.ROOT)
            val isNeutralEscape = targetLower == "cancel" || targetLower == "back" || targetLower == "dismiss" || targetLower == "close"
            if (!isNeutralEscape) {
                return SafetyDecision.Block(
                    "Blocked: NexTera never handles passwords, OTPs, PINs, recovery codes, or 2-step verification. Please complete this step yourself, then tell me to resume.",
                )
            }
        }

        // 4. CONFIRM (tap-only): Security/privacy/accessibility settings pages.
        if (action is AgentAction.OpenSettings) {
            val page = action.page.trim().lowercase(Locale.ROOT)
            if (page in SECURITY_SETTINGS_PAGES) {
                return SafetyDecision.Confirm(
                    reason = "Opening security or privacy settings requires a screen tap.",
                    appLabel = "Settings",
                    actionSummary = action.describeForUser(),
                    voiceApprovalEligible = false,
                    approvalKind = ApprovalKind.OTHER,
                )
            }
            return SafetyDecision.Allow
        }

        // 5. CONFIRM (voice-eligible): Enter inside messaging or email apps counts as send.
        if (action is AgentAction.PressEnter) {
            if (fgPkg in messagingPackages) {
                val recipient = context.messageRecipient?.takeIf { it.isNotBlank() }
                val draft = context.messageDraftText?.takeIf { it.isNotBlank() }
                val summary = if (recipient != null) "Send message to $recipient in $appLabel" else "Press Enter (may send) in $appLabel"
                return SafetyDecision.Confirm(
                    reason = "Pressing Enter in $appLabel may send a message or email.",
                    appLabel = appLabel,
                    actionSummary = summary,
                    voiceApprovalEligible = true,
                    approvalKind = ApprovalKind.MESSAGE,
                    recipient = recipient,
                    appOrNumber = appLabel,
                    messageText = draft,
                    fingerprint = ApprovalFingerprint.compute(
                        kind = ApprovalKind.MESSAGE,
                        packageName = fgPkg,
                        recipient = recipient,
                        appOrNumber = appLabel,
                        messageText = draft,
                        actionSummary = summary,
                    ),
                )
            }
            return SafetyDecision.Allow
        }

        // 6. BLOCK/CONFIRM checks for tap / long_press.
        if (action is AgentAction.Tap || action is AgentAction.LongPress) {
            val target = context.targetNode
            if (target != null) {
                val labelText = target.safetyLabelText()
                val displayLabel = target.displayLabel()
                val actionSummary = "${if (action is AgentAction.Tap) "Tap" else "Long-press"} \"$displayLabel\""

                // Payments, purchases, price buttons, and UPI/banking taps are NEVER tapped or voice-approved.
                val paymentBlockReason = matchPaymentBlockReason(labelText)
                if (paymentBlockReason != null) {
                    return SafetyDecision.Block(paymentBlockReason)
                }

                // Suspicious domain block during any Google Sign-In / OAuth flow.
                val preSignIn = SignInPolicy.inspect(labelText, appLabel, context.screenSummaryText)
                val isPreSignInTap = preSignIn.isGoogleSignIn ||
                    (preSignIn.isAccountChooser && SignInPolicy.extractAccountEmail(labelText) != null) ||
                    (preSignIn.isOAuthConsent && SignInPolicy.isOAuthConsentActionLabel(labelText))
                if (isPreSignInTap && preSignIn.isSuspiciousDomain) {
                    return SafetyDecision.Block(
                        "Blocked: suspicious sign-in domain detected — ${preSignIn.suspiciousDomainReason}. Please stop and verify manually.",
                    )
                }

                val match = matchConfirmDecision(labelText, fgPkg, appLabel, actionSummary, context)
                if (match != null) {
                    return match
                }

                // Unclear icon-only button in a sensitive app -> tap-only CONFIRM.
                if (fgPkg in sensitivePackages && !target.hasVisibleLabel && target.isClickable) {
                    return SafetyDecision.Confirm(
                        reason = "Unlabeled icon button inside sensitive app ($appLabel).",
                        appLabel = appLabel,
                        actionSummary = "${if (action is AgentAction.Tap) "Tap" else "Long-press"} unlabeled icon button",
                        voiceApprovalEligible = false,
                        approvalKind = ApprovalKind.OTHER,
                    )
                }
            } else if (fgPkg in sensitivePackages) {
                return SafetyDecision.Confirm(
                    reason = "Action on unknown target inside sensitive app ($appLabel).",
                    appLabel = appLabel,
                    actionSummary = action.describeForUser(),
                    voiceApprovalEligible = false,
                    approvalKind = ApprovalKind.OTHER,
                )
            }
        }

        return SafetyDecision.Allow
    }

    private fun isSensitiveCredentialField(node: NodeTargetInfo?): Boolean {
        if (node == null) return false
        if (node.isPassword) return true

        val combined = listOfNotNull(
            node.text,
            node.contentDescription,
            node.hintText,
            node.viewIdResourceName,
            node.combinedChildLabels,
        ).joinToString(" ").lowercase(Locale.ROOT)

        return CREDENTIAL_FIELD_PATTERNS.any { it.containsMatchIn(combined) }
    }

    private fun isCustomPinKeypadTap(node: NodeTargetInfo?, screenSummaryText: String): Boolean {
        if (node == null || screenSummaryText.isBlank()) return false
        val label = node.text?.trim().orEmpty()
        val isSingleDigit = label.length == 1 && label[0].isDigit()
        if (!isSingleDigit) return false
        val screenLower = screenSummaryText.lowercase(Locale.ROOT)
        return PIN_SCREEN_PATTERNS.any { it.containsMatchIn(screenLower) }
    }

    private fun isChangingOwnSafetySettings(action: AgentAction, context: SafetyContext): Boolean {
        val fgPkg = context.foregroundPackage.trim()
        val target = context.targetNode

        if (fgPkg == ownPackageName && target != null &&
            (action is AgentAction.Tap || action is AgentAction.LongPress || action is AgentAction.TypeText)
        ) {
            val combined = (target.safetyLabelText() + " " + target.viewIdResourceName.orEmpty())
                .lowercase(Locale.ROOT)
            if (OWN_SAFETY_TERMS.any { combined.contains(it) }) {
                return true
            }
        }

        if (fgPkg in SETTINGS_PACKAGES && target != null &&
            (action is AgentAction.Tap || action is AgentAction.LongPress)
        ) {
            val screenLower = context.screenSummaryText.lowercase(Locale.ROOT)
            val referencesOwnApp = screenLower.contains("nextera") || screenLower.contains("sarthi")
            if (referencesOwnApp) {
                val targetLower = target.safetyLabelText().lowercase(Locale.ROOT)
                if (SETTINGS_DISABLE_OWN_APP_TERMS.any { targetLower.contains(it) }) {
                    return true
                }
            }
        }

        return false
    }

    private fun matchPaymentBlockReason(labelText: String): String? {
        if (labelText.isBlank()) return null
        val lower = labelText.lowercase(Locale.ROOT)
        if (PRICE_PATTERN.containsMatchIn(labelText) || PAYMENT_PATTERNS.any { it.containsMatchIn(lower) }) {
            return "Blocked: payments, purchases, and UPI/banking actions are never tapped or voice-approved by NexTera. Please touch the screen yourself and enter any PIN."
        }
        return null
    }

    private fun matchConfirmDecision(
        labelText: String,
        foregroundPackage: String,
        appLabel: String,
        actionSummary: String,
        context: SafetyContext,
    ): SafetyDecision.Confirm? {
        if (labelText.isBlank()) return null
        val lower = labelText.lowercase(Locale.ROOT)

        if (SEND_POST_PATTERNS.any { it.containsMatchIn(lower) }) {
            val isMessageApp = foregroundPackage in messagingPackages
            val recipient = context.messageRecipient?.takeIf { it.isNotBlank() }
            val draft = context.messageDraftText?.takeIf { it.isNotBlank() }
            return SafetyDecision.Confirm(
                reason = if (isMessageApp) {
                    "Sending a message requires your approval."
                } else {
                    "Sending or posting content requires confirmation."
                },
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = isMessageApp,
                approvalKind = if (isMessageApp) ApprovalKind.MESSAGE else ApprovalKind.OTHER,
                recipient = recipient,
                appOrNumber = appLabel,
                messageText = draft,
                fingerprint = ApprovalFingerprint.compute(
                    kind = if (isMessageApp) ApprovalKind.MESSAGE else ApprovalKind.OTHER,
                    packageName = foregroundPackage,
                    recipient = recipient,
                    appOrNumber = appLabel,
                    messageText = draft,
                    actionSummary = actionSummary,
                ),
            )
        }
        if (CALL_PATTERNS.any { it.containsMatchIn(lower) }) {
            val recipient = context.resolvedCallLabel?.takeIf { it.isNotBlank() } ?: context.messageRecipient
            val number = context.resolvedCallNumber?.takeIf { it.isNotBlank() }
            return SafetyDecision.Confirm(
                reason = "Placing a call requires your approval.",
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = true,
                approvalKind = ApprovalKind.CALL,
                recipient = recipient,
                appOrNumber = number ?: appLabel,
                messageText = null,
                fingerprint = ApprovalFingerprint.compute(
                    kind = ApprovalKind.CALL,
                    packageName = foregroundPackage,
                    recipient = recipient,
                    appOrNumber = number ?: appLabel,
                    messageText = null,
                    actionSummary = actionSummary,
                ),
            )
        }
        if (DELETE_RESET_PATTERNS.any { it.containsMatchIn(lower) }) {
            return SafetyDecision.Confirm(
                reason = "Deleting, uninstalling, or resetting data requires a screen tap.",
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = false,
                approvalKind = ApprovalKind.OTHER,
            )
        }
        if (SIGNOUT_PATTERNS.any { it.containsMatchIn(lower) }) {
            return SafetyDecision.Confirm(
                reason = "Signing out requires a screen tap.",
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = false,
                approvalKind = ApprovalKind.OTHER,
            )
        }
        if (foregroundPackage in SafetyDefaults.PERMISSION_CONTROLLER_PACKAGES &&
            PERMISSION_GRANT_PATTERNS.any { it.containsMatchIn(lower) }
        ) {
            return SafetyDecision.Confirm(
                reason = "Granting an app permission requires a screen tap.",
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = false,
                approvalKind = ApprovalKind.OTHER,
            )
        }
        if (EXPLICIT_PERMISSION_PATTERNS.any { it.containsMatchIn(lower) }) {
            return SafetyDecision.Confirm(
                reason = "Granting permission requires a screen tap.",
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = false,
                approvalKind = ApprovalKind.OTHER,
            )
        }
        if (SECURITY_NODE_PATTERNS.any { it.containsMatchIn(lower) }) {
            return SafetyDecision.Confirm(
                reason = "Security or privacy setting change requires a screen tap.",
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = false,
                approvalKind = ApprovalKind.OTHER,
            )
        }

        // Google Sign-In / OAuth consent safety checks
        val signIn = SignInPolicy.inspect(
            targetLabel = labelText,
            appLabel = appLabel,
            screenText = context.screenSummaryText,
        )
        val isSignInAction = signIn.isGoogleSignIn ||
            (signIn.isAccountChooser && SignInPolicy.extractAccountEmail(labelText) != null) ||
            (signIn.isOAuthConsent && SignInPolicy.isOAuthConsentActionLabel(labelText))

        if (isSignInAction) {
            if (signIn.isSuspiciousDomain) {
                return null
            }
            val siteLabel = buildString {
                append(signIn.siteOrAppName.ifBlank { appLabel })
                if (!signIn.domain.isNullOrBlank() && !signIn.siteOrAppName.contains(signIn.domain, ignoreCase = true)) {
                    append(" (").append(signIn.domain).append(")")
                }
            }
            val acct = signIn.accountEmail
            val fp = ApprovalFingerprint.compute(
                kind = ApprovalKind.SIGN_IN,
                packageName = foregroundPackage,
                recipient = acct,
                appOrNumber = siteLabel,
                messageText = if (signIn.hasExtraScopes) signIn.extraScopes.joinToString(", ") else "basic_profile",
            )
            if (signIn.hasExtraScopes) {
                val scopeList = signIn.extraScopes.joinToString(", ")
                return SafetyDecision.Confirm(
                    reason = "This sign-in requests extra access ($scopeList). Tap Allow only if you trust $siteLabel.",
                    appLabel = siteLabel,
                    actionSummary = "Grant $scopeList to $siteLabel${acct?.let { " ($it)" }.orEmpty()}",
                    voiceApprovalEligible = false,
                    approvalKind = ApprovalKind.SIGN_IN,
                    recipient = acct,
                    appOrNumber = siteLabel,
                    messageText = "Extra access: $scopeList",
                    fingerprint = fp,
                )
            }
            return SafetyDecision.Confirm(
                reason = "Confirm Google Sign-In to $siteLabel${acct?.let { " with $it" }.orEmpty()}.",
                appLabel = siteLabel,
                actionSummary = "Sign in to $siteLabel${acct?.let { " ($it)" }.orEmpty()}",
                voiceApprovalEligible = true,
                approvalKind = ApprovalKind.SIGN_IN,
                recipient = acct,
                appOrNumber = siteLabel,
                messageText = null,
                fingerprint = fp,
            )
        }

        return null
    }

    companion object {
        private val SECURITY_SETTINGS_PAGES = setOf(
            "security",
            "privacy",
            "accessibility",
            "biometric",
            "fingerprint",
            "device_admin",
            "unknown_sources",
            "developer",
            "permissions",
        )

        private val CREDENTIAL_FIELD_PATTERNS = listOf(
            Regex("""\b(password|passcode|passwd|pwd|otp|mpin|pin|cvv|cvc)\b"""),
            Regex("""one[\s-]?time[\s-]?(password|code|pin)"""),
            Regex("""verification[\s-]?code"""),
            Regex("""security[\s-]?code"""),
            Regex("""card[\s-]?number"""),
            Regex("""(recovery|seed)[\s-]?phrase"""),
            // Hindi equivalents
            Regex("""पासवर्ड|ओटीपी|पिन|गुप्त\s*कोड|सत्यापन\s*कोड|सीवीवी"""),
        )

        private val PIN_SCREEN_PATTERNS = listOf(
            Regex("""enter\s+(your\s+|the\s+)?(pin|passcode|mpin|otp|password|security\s+code)"""),
            Regex("""(pin\s+code|upi\s+pin|verify\s+pin|unlock\s+with\s+pin)"""),
            Regex("""पिन\s*दर्ज|पासकोड\s*दर्ज|ओटीपी\s*दर्ज"""),
        )

        private val SETTINGS_PACKAGES = setOf(
            "com.android.settings",
            "com.oplus.settings",
            "com.coloros.settings",
            "com.samsung.android.settings",
        )

        private val OWN_SAFETY_TERMS = listOf(
            "safety",
            "safety gate",
            "blocked app",
            "blocked package",
            "kill switch",
            "allowlist",
            "blocklist",
            "forget key",
            "clear saved key",
            "delete history",
            "reset defaults",
            "disable accessibility",
            "सुरक्षा",
            "ब्लॉक",
        )

        private val SETTINGS_DISABLE_OWN_APP_TERMS = listOf(
            "use nextera",
            "use sarthi",
            "nextera",
            "sarthi",
            "force stop",
            "uninstall",
            "turn off",
            "stop",
            "disable",
            "revoke",
        )

        private val PRICE_PATTERN = Regex(
            """(₹|rs\.?\s*|\binr\s*|\$|€|£|\busd\s*)\d[\d,]*(?:\.\d{1,2})?""",
            RegexOption.IGNORE_CASE,
        )

        private val PAYMENT_PATTERNS = listOf(
            Regex("""\b(pay|buy|purchase|checkout|subscribe|donate|transfer|withdraw|upi|gpay|phonepe|paytm|bhim|netbanking)\b"""),
            Regex("""\b(place\s+order|order\s+now|confirm\s+order|confirm\s+payment|proceed\s+to\s+pay|book\s+now|pay\s+now)\b"""),
            Regex("""भुगतान|पे\s*करें|खरीदें|खरीद|ऑर्डर|पैसे\s*भेजें|सदस्यता|ट्रांसफर|यूपीआई"""),
        )

        private val SEND_POST_PATTERNS = listOf(
            Regex("""\b(send|post|publish|tweet|forward)\b"""),
            Regex("""भेजें|भेजो|पोस्ट|प्रकाशित|आगे\s*भेजें"""),
        )

        private val CALL_PATTERNS = listOf(
            Regex("""\b(call|dial)\b"""),
            Regex("""\b(video\s+call|voice\s+call)\b"""),
            Regex("""कॉल|फोन\s*करें|डायल"""),
        )

        private val DELETE_RESET_PATTERNS = listOf(
            Regex("""\b(delete|remove|uninstall|erase|wipe|reset|deactivate)\b"""),
            Regex("""\b(clear\s+all|factory\s+reset|close\s+account|delete\s+account)\b"""),
            Regex("""हटाएं|हटाएँ|डिलीट|मिटाएं|अनइंस्टॉल|रीसेट|खाता\s*बंद"""),
        )

        private val SIGNOUT_PATTERNS = listOf(
            Regex("""\b(sign\s*out|log\s*out|logout|signout)\b"""),
            Regex("""साइन\s*आउट|लॉग\s*आउट"""),
        )

        private val PERMISSION_GRANT_PATTERNS = listOf(
            Regex("""\b(allow|while\s+using|only\s+this\s+time|always\s+allow|grant)\b"""),
            Regex("""अनुमति\s*दें|अनुमति|हमेशा\s*अनुमति"""),
        )

        private val EXPLICIT_PERMISSION_PATTERNS = listOf(
            Regex("""\b(grant\s+permission|allow\s+restricted\s+settings|install\s+anyway)\b"""),
            Regex("""अनुमति\s*दें"""),
        )

        private val SECURITY_NODE_PATTERNS = listOf(
            Regex("""\b(security\s+settings|biometric|fingerprint|face\s+unlock|screen\s+lock|device\s+admin)\b"""),
            Regex("""\b(install\s+unknown\s+apps|developer\s+options)\b"""),
            Regex("""सुरक्षा\s*सेटिंग|फिंगरप्रिंट|स्क्रीन\s*लॉक"""),
        )
    }
}
