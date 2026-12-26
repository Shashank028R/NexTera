package com.sarthi.app.notifications

import com.sarthi.app.safety.SafetyDefaults
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationReaderTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun filtersOngoingGroupSummaryAndOwnApp() {
        val items = listOf(
            NotificationItem("com.sarthi.app", "NexTera", "Voice active", "Listening", 300L),
            NotificationItem("com.android.systemui", "System", "Charging", "85%", 200L, isOngoing = true),
            NotificationItem("com.whatsapp", "WhatsApp", "3 messages", "Summary", 150L, isGroupSummary = true),
            NotificationItem("com.whatsapp", "WhatsApp", "Rahul", "Are we meeting at 5?", 100L),
        )
        val result = NotificationReader.formatForModel(
            items = items,
            blockedPackages = emptySet(),
            ownPackageName = "com.sarthi.app",
        )
        assertEquals(1, result.visibleCount)
        assertEquals(0, result.hiddenProtectedCount)
        assertTrue(result.json.contains("Rahul"))
        assertFalse(result.json.contains("Voice active"))
        assertFalse(result.json.contains("Charging"))
        assertFalse(result.json.contains("Summary"))
    }

    @Test
    fun hidesBlockedBankingUpiAndPasswordApps() {
        val blocked = SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES
        val items = listOf(
            NotificationItem("com.phonepe.app", "PhonePe", "Paid ₹500", "Sent to Shop", 300L),
            NotificationItem("com.google.android.apps.nbu.paisa.user", "GPay", "Received ₹100", "From Raj", 250L),
            NotificationItem("com.google.android.gm", "Gmail", "Meeting", "Sync at 4 PM", 100L),
        )
        val result = NotificationReader.formatForModel(items = items, blockedPackages = blocked)
        val obj = json.parseToJsonElement(result.json).jsonObject

        assertEquals(1, result.visibleCount)
        assertEquals(2, result.hiddenProtectedCount)
        assertEquals(2, obj["hidden_protected_count"]!!.jsonPrimitive.int)
        assertEquals(1, obj["notifications"]!!.jsonArray.size)
        assertFalse(result.json.contains("PhonePe"))
        assertFalse(result.json.contains("₹500"))
        assertTrue(result.json.contains("Gmail"))
    }

    @Test
    fun redactsEnglishAndHindiOtpNotifications() {
        val items = listOf(
            NotificationItem("com.google.android.apps.messaging", "Messages", "Bank Alert", "Your OTP is 482910 for login.", 300L),
            NotificationItem("com.google.android.apps.messaging", "Messages", "Verification Code 9912", "Use code 9912 now", 200L),
            NotificationItem("com.google.android.apps.messaging", "Messages", "संदेश", "आपका ओटीपी 123456 है", 100L),
        )
        val result = NotificationReader.formatForModel(items = items, blockedPackages = emptySet())
        assertEquals(3, result.visibleCount)
        assertFalse(result.json.contains("482910"))
        assertFalse(result.json.contains("9912"))
        assertFalse(result.json.contains("123456"))
        assertTrue(result.json.contains("[REDACTED: OTP/sensitive code]"))
    }

    @Test
    fun respectsMaxItemsAndMaxCharsCaps() {
        val items = (1..30).map { i ->
            NotificationItem("com.example.app$i", "App $i", "Title $i", "Body text ".repeat(15), i.toLong())
        }
        val result = NotificationReader.formatForModel(
            items = items,
            blockedPackages = emptySet(),
            maxItems = 25,
            maxChars = 1_200,
        )
        assertTrue(result.json.length <= 1_200)
        assertTrue(result.visibleCount in 1..25)
    }
}
