package com.sarthi.app.safety

import com.sarthi.app.agent.TaskRunner
import com.sarthi.app.capabilities.NexTeraCapabilities
import com.sarthi.app.gemini.LiveProtocol
import com.sarthi.app.onboarding.PrivacyPolicyText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInAndApprovalTest {

    @Test
    fun acceptsNaturalClearApprovalsAndRejectsObjectionsConditionsAndQuestions() {
        val allowPhrases = listOf(
            "allow",
            "yes",
            "send",
            "haan",
            "bhej do",
            "yes send it",
            "haan bhej do na",
            "go ahead",
            "ok go ahead",
            "sure send it",
            "yes please send it",
            "haan ji bhej do",
            "yes sign in",
        )
        for (phrase in allowPhrases) {
            assertEquals(
                "Expected ALLOW for '$phrase'",
                SpokenDecision.ALLOW,
                VoiceApprovalController.classifySpokenDecision(phrase),
            )
        }

        val mustNotAllow = listOf(
            "no",
            "no wait",
            "yes but wait",
            "haan par ruko",
            "haan lekin baad mein",
            "yes if he replied",
            "send it unless busy",
            "change the text",
            "what did you say",
            "yes send it?",
            "should I send?",
            "kya bhejun",
            "wait let me check",
            "go away",
            "sign out",
            "maybe",
        )
        for (phrase in mustNotAllow) {
            val d = VoiceApprovalController.classifySpokenDecision(phrase)
            assertNotEquals("Must NEVER approve '$phrase'", SpokenDecision.ALLOW, d)
        }
    }

    @Test
    fun retryDeduplicationIgnoresWordingChangesButRequiresFreshApprovalOnChangedTargetOrText() {
        var now = 1_000L
        val dedupe = ApprovalDeduplicator(clockMs = { now }, retrySuppressionWindowMs = 15_000L)

        // Same message action, different model wording in actionSummary -> IDENTICAL canonical key!
        val fp1 = ApprovalFingerprint.compute(
            kind = ApprovalKind.MESSAGE,
            packageName = "com.whatsapp",
            recipient = "Rahul",
            appOrNumber = "WhatsApp",
            messageText = "Hello there",
            actionSummary = "Tap \"Send\"",
        )
        val fpRetryDifferentWording = ApprovalFingerprint.compute(
            kind = ApprovalKind.MESSAGE,
            packageName = "com.whatsapp",
            recipient = "Rahul",
            appOrNumber = "WhatsApp",
            messageText = "Hello there",
            actionSummary = "Send WhatsApp message to Rahul saying Hello there",
        )
        assertEquals(fp1, fpRetryDifferentWording)

        val first = dedupe.tryAcquire(fp1, userTurnSeq = 1L)
        assertTrue(first is AcquireApprovalResult.Acquired)
        dedupe.markApprovedOrRunning(fp1)
        assertTrue(
            "Retry with different wording must be skipped while running",
            dedupe.tryAcquire(fpRetryDifferentWording, userTurnSeq = 1L) is AcquireApprovalResult.SkipDuplicate,
        )

        // Changed recipient OR changed message text -> DIFFERENT key -> MUST require fresh approval!
        val fpChangedRecipient = ApprovalFingerprint.compute(
            kind = ApprovalKind.MESSAGE,
            packageName = "com.whatsapp",
            recipient = "Mom",
            appOrNumber = "WhatsApp",
            messageText = "Hello there",
            actionSummary = "Tap \"Send\"",
        )
        val fpChangedText = ApprovalFingerprint.compute(
            kind = ApprovalKind.MESSAGE,
            packageName = "com.whatsapp",
            recipient = "Rahul",
            appOrNumber = "WhatsApp",
            messageText = "Hello tomorrow",
            actionSummary = "Tap \"Send\"",
        )
        assertNotEquals(fp1, fpChangedRecipient)
        assertNotEquals(fp1, fpChangedText)
        assertTrue(dedupe.tryAcquire(fpChangedRecipient, userTurnSeq = 1L) is AcquireApprovalResult.Acquired)
        assertTrue(dedupe.tryAcquire(fpChangedText, userTurnSeq = 1L) is AcquireApprovalResult.Acquired)
    }

    @Test
    fun unclearAsksOnceMoreThenCancels() {
        var now = 5_000L
        val ctrl = VoiceApprovalController(clockMs = { now })
        val ch = ctrl.startChallenge(
            SafetyDecision.Confirm(
                reason = "Send message",
                appLabel = "WhatsApp",
                actionSummary = "Tap Send",
                voiceApprovalEligible = true,
                approvalKind = ApprovalKind.MESSAGE,
                recipient = "Rahul",
                appOrNumber = "WhatsApp",
                messageText = "Hi",
                fingerprint = "fp-1",
            ),
            readoutRequired = true,
        )
        ctrl.markReadoutFinished(ch.challengeId)
        now += 600L

        val first = ctrl.submitTranscript("yes if he is free", TranscriptSource.LIVE_MIC, false, false)
        assertFalse(first.approved)
        assertTrue(first.retryRequested)
        assertNotNull(ctrl.activeChallenge())

        ctrl.markReadoutFinished(ch.challengeId)
        now += 600L

        val second = ctrl.submitTranscript("what message?", TranscriptSource.LIVE_MIC, false, false)
        assertFalse(second.approved)
        assertFalse(second.retryRequested)
        assertNull(ctrl.activeChallenge())
    }

    @Test
    fun safetyGateHandlesGoogleSignInScopesSuspiciousDomains2FaAndBlockedApps() {
        val gate = SafetyGate(InMemoryBlockedPackagesStore())

        // 1. Normal Google Sign-In -> voice-or-tap CONFIRM showing site, domain, account
        val normal = gate.evaluate(
            AgentAction.Tap(1),
            SafetyContext(
                foregroundPackage = "com.android.chrome",
                foregroundAppLabel = "Chrome",
                targetNode = NodeTargetInfo(1, "com.android.chrome", "Button", "Continue with Google", null, isClickable = true),
                screenSummaryText = "Sign in to continue to Notion https://notion.so user@gmail.com",
            ),
        )
        assertTrue("Expected Confirm, got $normal", normal is SafetyDecision.Confirm)
        val nc = normal as SafetyDecision.Confirm
        assertEquals(ApprovalKind.SIGN_IN, nc.approvalKind)
        assertTrue(nc.voiceApprovalEligible)
        assertTrue(nc.appLabel.contains("notion.so"))
        assertEquals("user@gmail.com", nc.recipient)

        // 2. Extra OAuth scopes (Gmail + Drive + Contacts) -> TAP-ONLY CONFIRM listing scopes
        val extraScopes = gate.evaluate(
            AgentAction.Tap(2),
            SafetyContext(
                foregroundPackage = "com.google.android.gms",
                foregroundAppLabel = "Google Play Services",
                targetNode = NodeTargetInfo(2, "com.google.android.gms", "Button", "Allow", null, isClickable = true),
                screenSummaryText = "ExampleApp https://example.com wants access to your Google account: read, compose, send Gmail, Google Drive files, and Google Contacts user@gmail.com",
            ),
        )
        assertTrue("Expected Confirm, got $extraScopes", extraScopes is SafetyDecision.Confirm)
        val sc = extraScopes as SafetyDecision.Confirm
        assertEquals(ApprovalKind.SIGN_IN, sc.approvalKind)
        assertFalse("Extra scopes MUST require tap approval", sc.voiceApprovalEligible)
        assertTrue(sc.reason.contains("Gmail"))
        assertTrue(sc.reason.contains("Drive"))
        assertTrue(sc.reason.contains("Contacts"))

        // 3. Suspicious domain (punycode / lookalike / HTTP / IP / deceptive subdomain) -> BLOCK
        for (badScreen in listOf(
            "Sign in to http://example.com user@gmail.com",
            "Sign in to https://xn--ggle-6qaa.com user@gmail.com",
            "Sign in to https://google.com.evil.xyz user@gmail.com",
            "Sign in to https://192.168.1.50 user@gmail.com",
            "Sign in to https://g00gle-login.xyz user@gmail.com",
        )) {
            val blocked = gate.evaluate(
                AgentAction.Tap(3),
                SafetyContext(
                    foregroundPackage = "com.android.chrome",
                    foregroundAppLabel = "Chrome",
                    targetNode = NodeTargetInfo(3, "com.android.chrome", "Button", "Continue with Google", null, isClickable = true),
                    screenSummaryText = badScreen,
                ),
            )
            assertTrue("Expected Block for '$badScreen', got $blocked", blocked is SafetyDecision.Block)
        }

        // 4. 2-step verification / recovery code -> BLOCK
        for (twoFaScreen in listOf(
            "2-Step Verification: Tap Yes on your phone to approve this sign-in",
            "Enter your recovery code to verify it's you",
            "Verify with passkey or security key",
        )) {
            val blocked = gate.evaluate(
                AgentAction.Tap(4),
                SafetyContext(
                    foregroundPackage = "com.google.android.gms",
                    foregroundAppLabel = "Google",
                    targetNode = NodeTargetInfo(4, "com.google.android.gms", "Button", "Yes", null, isClickable = true),
                    screenSummaryText = twoFaScreen,
                ),
            )
            assertTrue("Expected Block for 2FA '$twoFaScreen', got $blocked", blocked is SafetyDecision.Block)
        }

        // 5. Banking/payment app stays strictly BLOCKED even on Sign in with Google
        val bankBlocked = gate.evaluate(
            AgentAction.Tap(5),
            SafetyContext(
                foregroundPackage = "com.phonepe.app",
                foregroundAppLabel = "PhonePe",
                targetNode = NodeTargetInfo(5, "com.phonepe.app", "Button", "Continue with Google", null, isClickable = true),
                screenSummaryText = "PhonePe sign in",
            ),
        )
        assertTrue(bankBlocked is SafetyDecision.Block)
    }

    @Test
    fun docsAndPromptsMatchSignInAndOneQuestionRules() {
        assertTrue(TaskRunner.SYSTEM_PROMPT.contains("ONE ACTION = ONE QUESTION"))
        assertTrue(TaskRunner.SYSTEM_PROMPT.contains("GOOGLE SIGN-IN"))
        assertTrue(LiveProtocol.LIVE_SYSTEM_INSTRUCTION.contains("one action = one question"))
        assertTrue(LiveProtocol.LIVE_SYSTEM_INSTRUCTION.contains("Google Sign-In rule"))
        assertTrue(NexTeraCapabilities.all.any { it.id == "google_sign_in" })
        assertTrue(PrivacyPolicyText.sections.any { it.body.contains("Google Sign-In") && it.body.contains("2-step verification") })
    }
}
