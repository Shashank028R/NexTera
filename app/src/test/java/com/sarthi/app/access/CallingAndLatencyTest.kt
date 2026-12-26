package com.sarthi.app.access

import com.sarthi.app.agent.TaskRunner
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.InMemoryBlockedPackagesStore
import com.sarthi.app.safety.SafetyContext
import com.sarthi.app.safety.SafetyDecision
import com.sarthi.app.safety.SafetyDefaults
import com.sarthi.app.safety.SafetyGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallingAndLatencyTest {

    @Test
    fun detectsAndNormalizesPhoneNumbers() {
        assertTrue(ContactLookup.isPhoneNumber("+91 98765-43210"))
        assertTrue(ContactLookup.isPhoneNumber("(022) 2345 6789"))
        assertTrue(ContactLookup.isPhoneNumber("112"))
        assertFalse(ContactLookup.isPhoneNumber("Mom"))
        assertFalse(ContactLookup.isPhoneNumber("Rahul 2"))
        assertFalse(ContactLookup.isPhoneNumber(""))

        assertEquals("+919876543210", ContactLookup.normalizePhoneNumber("+91 98765-43210"))
        assertEquals("02223456789", ContactLookup.normalizePhoneNumber("(022) 2345 6789"))
    }

    @Test
    fun callContactAlwaysRequiresConfirmationOrBlocksInProtectedApp() {
        val gate = SafetyGate(
            InMemoryBlockedPackagesStore(SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES),
        )
        val normalDecision = gate.evaluate(
            AgentAction.CallContact("Rahul"),
            SafetyContext(
                foregroundPackage = "com.android.launcher3",
                foregroundAppLabel = "Home",
                resolvedCallLabel = "Rahul (+919876543210)",
            ),
        )
        assertTrue(normalDecision is SafetyDecision.Confirm)
        assertTrue((normalDecision as SafetyDecision.Confirm).actionSummary.contains("Rahul"))

        val blockedDecision = gate.evaluate(
            AgentAction.CallContact("Rahul"),
            SafetyContext(
                foregroundPackage = "com.phonepe.app",
                foregroundAppLabel = "PhonePe",
                resolvedCallLabel = "Rahul (+919876543210)",
            ),
        )
        assertTrue(blockedDecision is SafetyDecision.Block)
    }

    @Test
    fun verboseSingleActionSkipsSubtaskPlanner() {
        assertFalse(TaskRunner.isMultiStepGoal("tap the Search button at the top right corner"))
        assertFalse(TaskRunner.isMultiStepGoal("clear all the text written inside the search box"))
        assertTrue(TaskRunner.isMultiStepGoal("open Play Store and install VLC"))
        assertTrue(TaskRunner.isMultiStepGoal("search YouTube then play the first video"))
    }
}
