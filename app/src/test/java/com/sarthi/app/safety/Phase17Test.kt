package com.sarthi.app.safety

import com.sarthi.app.access.ActionBackend
import com.sarthi.app.access.ActionExecutor
import com.sarthi.app.access.ResolvedAppInfo
import com.sarthi.app.access.TargetLookupResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase17Test {

    private fun gate() = SafetyGate(InMemoryBlockedPackagesStore())

    private fun callConfirm(
        recipient: String = "Rahul",
        number: String = "+919876543210",
    ): SafetyDecision.Confirm = gate().evaluate(
        AgentAction.CallContact("Rahul"),
        SafetyContext(
            foregroundPackage = "com.sarthi.app",
            foregroundAppLabel = "NexTera",
            resolvedCallLabel = recipient,
            resolvedCallNumber = number,
        ),
    ) as SafetyDecision.Confirm

    private fun messageConfirm(
        recipient: String = "Amit",
        draft: String = "Running 5 mins late",
    ): SafetyDecision.Confirm = gate().evaluate(
        AgentAction.PressEnter,
        SafetyContext(
            foregroundPackage = "com.whatsapp",
            foregroundAppLabel = "WhatsApp",
            messageRecipient = recipient,
            messageDraftText = draft,
        ),
    ) as SafetyDecision.Confirm

    @Test
    fun allowAfterReadoutSucceedsOnceAndCannotBeReused() {
        var nowMs = 1_000L
        val ctrl = VoiceApprovalController(clockMs = { nowMs })
        var resolved: Boolean? = null
        var issued: ApprovalToken? = null

        val ch = ctrl.startChallenge(callConfirm()) { approved, token ->
            resolved = approved
            issued = token
        }
        assertTrue(ch.readoutText.contains("Rahul"))
        assertTrue(ch.readoutText.contains("+919876543210"))

        ctrl.markReadoutFinished(ch.challengeId)
        nowMs += VoiceApprovalController.ECHO_GUARD_TAIL_MS + 50L

        val res = ctrl.submitTranscript(
            transcript = "allow",
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = false,
            isSpeakerPlaying = false,
        )
        assertTrue(res.approved)
        assertEquals(true, resolved)
        assertNotNull(issued)

        // Single-use: first consume succeeds, second consume is rejected.
        assertEquals(ApprovalRejectionReason.NONE, ctrl.consumeForDispatch(issued, ch.fingerprint))
        assertEquals(ApprovalRejectionReason.ALREADY_CONSUMED, ctrl.consumeForDispatch(issued, ch.fingerprint))
    }

    @Test
    fun denyCancelsImmediately() {
        var nowMs = 2_000L
        val ctrl = VoiceApprovalController(clockMs = { nowMs })
        var resolved: Boolean? = null

        val ch = ctrl.startChallenge(messageConfirm()) { approved, _ -> resolved = approved }
        assertTrue(ch.readoutText.contains("WhatsApp"))
        assertTrue(ch.readoutText.contains("Amit"))
        assertTrue(ch.readoutText.contains("Running 5 mins late"))

        ctrl.markReadoutFinished(ch.challengeId)
        nowMs += 1_000L

        for (phrase in listOf("deny", "no", "don't allow", "nahi", "cancel")) {
            val c2 = ctrl.startChallenge(messageConfirm()) { approved, _ -> resolved = approved }
            ctrl.markReadoutFinished(c2.challengeId)
            nowMs += 1_000L
            val res = ctrl.submitTranscript(
                transcript = phrase,
                source = TranscriptSource.LIVE_MIC,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertFalse("Expected deny for '$phrase'", res.approved)
            assertEquals(SpokenDecision.DENY, res.decision)
            assertEquals(false, resolved)
        }
    }

    @Test
    fun silenceExpiresAfter20Seconds() {
        var nowMs = 10_000L
        val ctrl = VoiceApprovalController(clockMs = { nowMs })
        var resolved: Boolean? = null

        val ch = ctrl.startChallenge(callConfirm()) { approved, _ -> resolved = approved }
        ctrl.markReadoutFinished(ch.challengeId)

        // Advance past strict 20s window.
        nowMs += VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS + 1L

        val res = ctrl.submitTranscript(
            transcript = "allow",
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = false,
            isSpeakerPlaying = false,
        )
        assertFalse(res.approved)
        assertEquals(ApprovalRejectionReason.EXPIRED, res.rejectedReason)
        assertEquals(false, resolved)
    }

    @Test
    fun speakerAndNonMicSourcesSayingAllowAreRejected() {
        var nowMs = 5_000L
        val ctrl = VoiceApprovalController(clockMs = { nowMs })
        val ch = ctrl.startChallenge(callConfirm())

        // 1. During readout
        val duringReadout = ctrl.submitTranscript(
            transcript = "allow",
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = false,
            isSpeakerPlaying = false,
        )
        assertFalse(duringReadout.approved)
        assertEquals(ApprovalRejectionReason.READOUT_NOT_FINISHED, duringReadout.rejectedReason)

        // 2. Inside echo tail right after readout
        ctrl.markReadoutFinished(ch.challengeId)
        nowMs += 100L
        val duringTail = ctrl.submitTranscript(
            transcript = "allow",
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = false,
            isSpeakerPlaying = false,
        )
        assertFalse(duringTail.approved)
        assertEquals(ApprovalRejectionReason.ECHO_TAIL, duringTail.rejectedReason)

        // 3. After tail, while speaker is actively playing
        nowMs += 1_000L
        val whileSpeaker = ctrl.submitTranscript(
            transcript = "allow",
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = false,
            isSpeakerPlaying = true,
        )
        assertFalse(whileSpeaker.approved)
        assertEquals(ApprovalRejectionReason.SPEAKER_PLAYING, whileSpeaker.rejectedReason)

        // 4. External media speaker playing
        val whileMusic = ctrl.submitTranscript(
            transcript = "allow",
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = false,
            isSpeakerPlaying = false,
            hasExternalAudioPlaying = true,
        )
        assertFalse(whileMusic.approved)
        assertEquals(ApprovalRejectionReason.SPEAKER_PLAYING, whileMusic.rejectedReason)

        // 5. Non-mic sources (speaker playback, notification, screen text, file content)
        for (src in listOf(
            TranscriptSource.SPEAKER_PLAYBACK,
            TranscriptSource.NOTIFICATION,
            TranscriptSource.SCREEN_TEXT,
            TranscriptSource.FILE_CONTENT,
            TranscriptSource.UNKNOWN,
        )) {
            val res = ctrl.submitTranscript(
                transcript = "allow",
                source = src,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertFalse("Expected rejection for $src", res.approved)
            assertEquals(ApprovalRejectionReason.NON_MIC_SOURCE, res.rejectedReason)
        }
    }

    @Test
    fun lockScreenAndUnclearSpeechNeverApprove() {
        var nowMs = 3_000L
        val ctrl = VoiceApprovalController(clockMs = { nowMs })
        val ch = ctrl.startChallenge(messageConfirm())
        ctrl.markReadoutFinished(ch.challengeId)
        nowMs += 1_000L

        val locked = ctrl.submitTranscript(
            transcript = "allow",
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = true,
            isSpeakerPlaying = false,
        )
        assertFalse(locked.approved)
        assertEquals(ApprovalRejectionReason.DEVICE_LOCKED, locked.rejectedReason)

        for (unclear in listOf("", "maybe", "allow me to check", "what did you say", "hello there", "send to bob")) {
            val c2 = ctrl.startChallenge(messageConfirm(), readoutRequired = true)
            ctrl.markReadoutFinished(c2.challengeId)
            nowMs += 1_000L
            // First unclear answer -> asks ONCE more (never approves), reopens fresh 20s window after readout.
            val first = ctrl.submitTranscript(
                transcript = unclear,
                source = TranscriptSource.LIVE_MIC,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertFalse("Expected non-approval on 1st unclear '$unclear'", first.approved)
            assertEquals(ApprovalRejectionReason.UNCLEAR_SPEECH, first.rejectedReason)
            assertTrue("Expected retryRequested=true on 1st unclear '$unclear'", first.retryRequested)
            assertNotNull(ctrl.activeChallenge())

            // Simulate retry readout finishing -> fresh 20s window.
            ctrl.markReadoutFinished(c2.challengeId)
            val reopenedExpiry = ctrl.activeChallenge()!!.expiresAtMs
            assertEquals(nowMs + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS, reopenedExpiry)
            nowMs += 1_000L

            // Second unclear answer -> cancels immediately!
            val second = ctrl.submitTranscript(
                transcript = unclear,
                source = TranscriptSource.LIVE_MIC,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertFalse("Expected non-approval on 2nd unclear '$unclear'", second.approved)
            assertEquals(ApprovalRejectionReason.UNCLEAR_SPEECH, second.rejectedReason)
            assertFalse("Expected retryRequested=false on 2nd unclear '$unclear'", second.retryRequested)
            assertNull(ctrl.activeChallenge())
        }
    }

    @Test
    fun supportsAllRequestedAllowPhrasesAndDeniesNegatedSend() {
        var nowMs = 5_000L
        val ctrl = VoiceApprovalController(clockMs = { nowMs })
        for (phrase in listOf("allow", "send", "yes", "haan", "han", "bhej do", "bhejdo", "bhejo", "send the message", "haan ji", "हाँ", "भेज दो", "भेजो")) {
            val ch = ctrl.startChallenge(messageConfirm())
            assertTrue(ctrl.isReadoutStillPlaying())
            ctrl.markReadoutFinished(ch.challengeId)
            assertFalse(ctrl.isReadoutStillPlaying())
            nowMs += VoiceApprovalController.ECHO_GUARD_TAIL_MS + 100L
            val res = ctrl.submitTranscript(
                transcript = phrase,
                source = TranscriptSource.LIVE_MIC,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertTrue("Expected ALLOW for '$phrase'", res.approved)
            assertEquals(SpokenDecision.ALLOW, res.decision)
            assertNotNull(res.token)
        }
        for (deny in listOf("mat bhej", "nahi bhej", "no send", "cancel", "no")) {
            val ch = ctrl.startChallenge(messageConfirm())
            ctrl.markReadoutFinished(ch.challengeId)
            nowMs += VoiceApprovalController.ECHO_GUARD_TAIL_MS + 100L
            val res = ctrl.submitTranscript(
                transcript = deny,
                source = TranscriptSource.LIVE_MIC,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertFalse("Expected DENY for '$deny'", res.approved)
            assertEquals(SpokenDecision.DENY, res.decision)
        }
    }

    @Test
    fun recipientOrTextChangeAfterApprovalBlocksDispatch() = runTest {
        var recipient = "Amit"
        var draft = "See you at 6"
        var enterCalled = false
        val backend = object : ActionBackend {
            override fun currentForegroundPackage() = "com.whatsapp"
            override fun appLabelForPackage(packageName: String) = "WhatsApp"
            override fun currentScreenSummaryText() = ""
            override fun currentMessageRecipient() = recipient
            override fun currentMessageDraftText() = draft
            override fun readScreenJson() = "{}"
            override fun lookupFreshTarget(id: Int) = TargetLookupResult.Missing("none")
            override fun resolveLauncherApp(name: String): ResolvedAppInfo? = null
            override suspend fun performTap(id: Int) = ActionResult.Success("ok")
            override suspend fun performLongPress(id: Int) = ActionResult.Success("ok")
            override suspend fun performTypeText(id: Int, text: String) = ActionResult.Success("ok")
            override suspend fun performPressEnter(): ActionResult {
                enterCalled = true
                return ActionResult.Success("sent")
            }
            override suspend fun performScroll(id: Int, direction: ScrollDirection) = ActionResult.Success("ok")
            override suspend fun performSwipe(x1: Int, y1: Int, x2: Int, y2: Int) = ActionResult.Success("ok")
            override fun performGlobalBack() = true
            override fun performGlobalHome() = true
            override fun performGlobalRecents() = true
            override fun performGlobalNotifications() = true
            override fun launchApp(packageName: String, label: String) = ActionResult.Success("ok")
            override fun launchSettings(page: String) = ActionResult.Success("ok")
        }

        val ctrl = VoiceApprovalController(clockMs = { 1_000L })
        val executor = ActionExecutor(
            backend = backend,
            safetyGate = gate(),
            killSwitch = KillSwitchController(),
            confirmationHandler = { false },
            confirmTokenHandler = { confirm ->
                val ch = ctrl.startChallenge(confirm, readoutRequired = false)
                // Simulate recipient switching AFTER user approved!
                recipient = "Stranger"
                ctrl.submitTapDecision(ch.challengeId, approved = true)
            },
            tokenValidator = { token, freshFp ->
                ctrl.consumeForDispatch(token, freshFp) == ApprovalRejectionReason.NONE
            },
        )

        val res = executor.execute(AgentAction.PressEnter)
        assertTrue(res is ActionResult.Denied)
        assertFalse(enterCalled)
    }

    @Test
    fun deleteResetUninstallSecurityAreTapOnlyAndFakePayButtonIsBlocked() {
        val g = gate()
        val tapOnlyLabels = listOf("Delete", "Reset", "Uninstall", "Sign out", "Security settings")
        val ctrl = VoiceApprovalController(clockMs = { 1_000L })

        for (label in tapOnlyLabels) {
            val d = g.evaluate(
                AgentAction.Tap(1),
                SafetyContext(
                    foregroundPackage = "com.example.app",
                    foregroundAppLabel = "Example",
                    targetNode = NodeTargetInfo(1, "com.example.app", "Button", label, null, isClickable = true),
                ),
            ) as SafetyDecision.Confirm
            assertFalse("'$label' must NOT be voice-eligible", d.voiceApprovalEligible)
            ctrl.startChallenge(d, readoutRequired = false)
            val voiceAttempt = ctrl.submitTranscript(
                transcript = "allow",
                source = TranscriptSource.LIVE_MIC,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertFalse(voiceAttempt.approved)
            assertEquals(ApprovalRejectionReason.NOT_VOICE_ELIGIBLE, voiceAttempt.rejectedReason)
            assertNull(voiceAttempt.token)
            ctrl.cancelActive()
        }

        // Fake pay button in a random non-banking demo app MUST be hard-blocked.
        val fakePay = g.evaluate(
            AgentAction.Tap(99),
            SafetyContext(
                foregroundPackage = "com.example.demo",
                foregroundAppLabel = "Demo App",
                targetNode = NodeTargetInfo(99, "com.example.demo", "Button", "Pay ₹500 now", null, isClickable = true),
            ),
        )
        assertTrue("Expected BLOCK on fake pay button, got $fakePay", fakePay is SafetyDecision.Block)
    }
}
