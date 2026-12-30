package com.sarthi.app.voice

import com.sarthi.app.safety.AcquireApprovalResult
import com.sarthi.app.safety.ApprovalDeduplicator
import com.sarthi.app.safety.ApprovalKind
import com.sarthi.app.safety.ApprovalRejectionReason
import com.sarthi.app.safety.SafetyDecision
import com.sarthi.app.safety.SpokenDecision
import com.sarthi.app.safety.TranscriptSource
import com.sarthi.app.safety.VoiceApprovalController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInterruptionAndDedupeTest {

    @Test
    fun approvalDeduplicatorBlocksRetriesAndAllowsDeliberateResendLater() {
        var now = 1_000L
        val dedupe = ApprovalDeduplicator(clockMs = { now }, retrySuppressionWindowMs = 15_000L)
        val fpMsg1 = "MESSAGE|com.whatsapp|Rahul|WhatsApp|Hello|Send"
        val fpMsg2 = "MESSAGE|com.whatsapp|Mom|WhatsApp|Hello|Send"

        // First request acquires cleanly.
        val first = dedupe.tryAcquire(fpMsg1, userTurnSeq = 1L)
        assertTrue(first is AcquireApprovalResult.Acquired)
        val id1 = (first as AcquireApprovalResult.Acquired).requestId
        assertEquals(8, id1.length)

        // Duplicate while pending -> skipped.
        assertTrue(dedupe.tryAcquire(fpMsg1, userTurnSeq = 1L) is AcquireApprovalResult.SkipDuplicate)

        // Different recipient -> acquires cleanly with different short ID.
        val other = dedupe.tryAcquire(fpMsg2, userTurnSeq = 1L)
        assertTrue(other is AcquireApprovalResult.Acquired)
        assertNotEquals(id1, (other as AcquireApprovalResult.Acquired).requestId)

        // Once approved & running -> skipped even if user turn increments!
        dedupe.markApprovedOrRunning(fpMsg1)
        assertTrue(dedupe.tryAcquire(fpMsg1, userTurnSeq = 2L) is AcquireApprovalResult.SkipDuplicate)

        // Completed in same turn -> skipped (prevents model retry duplicate).
        dedupe.markCompleted(fpMsg1)
        assertTrue(dedupe.tryAcquire(fpMsg1, userTurnSeq = 1L) is AcquireApprovalResult.SkipDuplicate)

        // Deliberate resend in a later user turn AFTER cooldown expires -> allowed!
        now += 16_000L
        val resend = dedupe.tryAcquire(fpMsg1, userTurnSeq = 2L)
        assertTrue("Expected deliberate resend to be allowed, got $resend", resend is AcquireApprovalResult.Acquired)
    }

    @Test
    fun approvalWordsApproveOnceAndUnclearAsksOnceMoreThenCancels() {
        for (word in listOf("allow", "yes", "send", "haan", "bhej do")) {
            var now = 5_000L
            val ctrl = VoiceApprovalController(clockMs = { now })
            val confirm = SafetyDecision.Confirm(
                reason = "Send message",
                appLabel = "WhatsApp",
                actionSummary = "Tap Send",
                voiceApprovalEligible = true,
                approvalKind = ApprovalKind.MESSAGE,
                recipient = "Rahul",
                appOrNumber = "WhatsApp",
                messageText = "Hi",
                fingerprint = "MESSAGE|com.whatsapp|Rahul|WhatsApp|Hi|Tap Send",
            )
            val ch = ctrl.startChallenge(confirm, readoutRequired = true)
            ctrl.markReadoutFinished(ch.challengeId)
            now += 600L

            val res = ctrl.submitTranscript(
                transcript = word,
                source = TranscriptSource.LIVE_MIC,
                isDeviceLocked = false,
                isSpeakerPlaying = false,
            )
            assertTrue("Expected '$word' to approve", res.approved)
            assertEquals(SpokenDecision.ALLOW, res.decision)
            assertNotNull(res.token)
            assertNull("Challenge must close after single approval", ctrl.activeChallenge())

            // Single-use token works once, then rejected on replay.
            assertEquals(ApprovalRejectionReason.NONE, ctrl.consumeForDispatch(res.token, confirm.fingerprint))
            assertEquals(ApprovalRejectionReason.ALREADY_CONSUMED, ctrl.consumeForDispatch(res.token, confirm.fingerprint))
        }

        // First unclear retries with fresh 20s window, then approve works on retry.
        var now = 10_000L
        val ctrl = VoiceApprovalController(clockMs = { now })
        val confirm = SafetyDecision.Confirm(
            reason = "Send",
            appLabel = "ChatGPT",
            actionSummary = "Share file",
            voiceApprovalEligible = true,
            approvalKind = ApprovalKind.MESSAGE,
            recipient = "ChatGPT",
            appOrNumber = "ChatGPT",
            messageText = "File: dummy.txt",
            fingerprint = "MESSAGE|com.openai.chatgpt|ChatGPT|ChatGPT|File: dummy.txt|Share file",
        )
        val ch = ctrl.startChallenge(confirm, readoutRequired = true)
        ctrl.markReadoutFinished(ch.challengeId)
        now += 1_000L

        val unclear1 = ctrl.submitTranscript("umm maybe", TranscriptSource.LIVE_MIC, false, false)
        assertFalse(unclear1.approved)
        assertTrue(unclear1.retryRequested)
        assertNotNull(ctrl.activeChallenge())

        // Retry readout completes -> fresh 20s window.
        ctrl.markReadoutFinished(ch.challengeId)
        assertEquals(now + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS, ctrl.activeChallenge()!!.expiresAtMs)
        now += 1_000L

        val ok = ctrl.submitTranscript("yes", TranscriptSource.LIVE_MIC, false, false)
        assertTrue(ok.approved)
        assertNull(ctrl.activeChallenge())
    }

    @Test
    fun playbackQueuePreservesExactByteOffsetAndDropsLateChunks() {
        val queue = PlaybackQueueBuffer()
        val gen1 = queue.currentGeneration()
        val chunk1 = byteArrayOf(1, 2, 3, 4, 5, 6)
        val chunk2 = byteArrayOf(7, 8, 9, 10)
        assertTrue(queue.enqueue(gen1, chunk1))
        assertTrue(queue.enqueue(gen1, chunk2))

        // Consume first 2 bytes of chunk1.
        val (head, epoch) = queue.awaitHead(0L)!!
        assertArrayEquals(chunk1, head.bytes)
        queue.markConsumed(epoch, 2)

        // Pause for barge-in -> exact unplayed 8 bytes kept (3,4,5,6,7,8,9,10).
        val snap = queue.pauseForBargeIn()
        assertEquals(gen1, snap.generation)
        assertEquals(8, snap.bufferedBytes)

        // Late chunk arriving for paused gen1 stays buffered for seamless resume.
        val chunk3 = byteArrayOf(11, 12)
        assertTrue(queue.enqueue(gen1, chunk3))
        assertEquals(10, queue.bufferedBytes())

        // Resume restores exact remaining bytes from offset=2.
        assertEquals(10, queue.resumePaused())
        val restored = mutableListOf<Byte>()
        while (queue.hasPlayableAudio()) {
            val (c, e) = queue.awaitHead(0L)!!
            for (i in c.offset until c.bytes.size) restored.add(c.bytes[i])
            queue.markConsumed(e, c.remaining)
        }
        assertEquals(listOf<Byte>(3, 4, 5, 6, 7, 8, 9, 10, 11, 12), restored)

        // Hard flush advances generation and discards all late chunks from gen1.
        queue.enqueue(gen1, byteArrayOf(99, 100))
        val (gen2, dropped) = queue.discardAndAdvanceGeneration()
        assertTrue(gen2 > gen1)
        assertEquals(2, dropped)
        assertFalse("Late chunk from old generation must be discarded", queue.enqueue(gen1, byteArrayOf(42)))
        assertTrue("Chunk from new generation must be accepted", queue.enqueue(gen2, byteArrayOf(42)))
    }

    @Test
    fun interruptionControllerEchoGuardsAndDecisionWindowWorkCorrectly() {
        val ic = InterruptionController()
        ic.onOutputStarted(nowMs = 1_000L)
        ic.onOutputLevel(level = 0.25f, nowMs = 1_100L)

        // Inside speaker-stabilization grace (180 ms) -> never triggers.
        assertFalse(ic.shouldTriggerLocalBargeIn(micRms = 0.50f, isSpeaking = true, nowMs = 1_100L))

        // Echo-level mic energy (0.20f < 0.25f * 1.45f) -> never self-triggers!
        assertFalse(ic.shouldTriggerLocalBargeIn(micRms = 0.20f, isSpeaking = true, nowMs = 1_300L))
        assertFalse(ic.shouldTriggerLocalBargeIn(micRms = 0.20f, isSpeaking = true, nowMs = 1_330L))
        assertFalse(ic.shouldTriggerLocalBargeIn(micRms = 0.20f, isSpeaking = true, nowMs = 1_360L))

        // Sustained real user speech clearly above echo floor (3 consecutive frames) -> triggers!
        assertFalse(ic.shouldTriggerLocalBargeIn(micRms = 0.45f, isSpeaking = true, nowMs = 1_400L))
        assertFalse(ic.shouldTriggerLocalBargeIn(micRms = 0.45f, isSpeaking = true, nowMs = 1_430L))
        assertTrue(ic.shouldTriggerLocalBargeIn(micRms = 0.45f, isSpeaking = true, nowMs = 1_460L))

        // Empty/noise with buffered audio -> resume audio.
        assertEquals(
            InterruptionDecision.RESUME_AUDIO,
            ic.decideAfterWindow("", hadTurnComplete = false, hasBufferedAudio = true),
        )
        assertEquals(
            InterruptionDecision.RESUME_AUDIO,
            ic.decideAfterWindow("[noise]", hadTurnComplete = false, hasBufferedAudio = true),
        )

        // Empty/noise with NO buffered audio and cut off -> continue model.
        assertEquals(
            InterruptionDecision.RESUME_AND_CONTINUE_MODEL,
            ic.decideAfterWindow("um", hadTurnComplete = false, hasBufferedAudio = false),
        )

        // Directed speech / unsure -> hold quiet so user can say "continue".
        assertEquals(
            InterruptionDecision.HOLD_QUIET,
            ic.decideAfterWindow("what time is it", hadTurnComplete = false, hasBufferedAudio = true),
        )
        assertTrue(InterruptionController.isContinueCommand("continue"))
        assertTrue(InterruptionController.isContinueCommand("aage bolo"))

        // Hard stop -> NEVER resumes afterwards.
        assertEquals(
            InterruptionDecision.HARD_STOP,
            ic.decideAfterWindow("stop", hadTurnComplete = false, hasBufferedAudio = true),
        )
        assertTrue(ic.isHardStopped())
        assertEquals(
            InterruptionDecision.HARD_STOP,
            ic.decideAfterWindow("", hadTurnComplete = false, hasBufferedAudio = true),
        )
    }
}
