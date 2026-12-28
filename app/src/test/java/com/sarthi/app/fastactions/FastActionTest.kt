package com.sarthi.app.fastactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastActionTest {

    @Test
    fun parsesAlarmsAndTimers() {
        assertEquals(
            FastActionCommand.SetAlarm(7, 0, ""),
            FastActionParser.parse("set alarm for 7 am"),
        )
        assertEquals(
            FastActionCommand.SetAlarm(19, 30, "gym"),
            FastActionParser.parse("set alarm at 7:30 pm for gym"),
        )
        assertEquals(
            FastActionCommand.SetTimer(300, ""),
            FastActionParser.parse("set timer for 5 minutes"),
        )
        assertEquals(
            FastActionCommand.SetTimer(3600, ""),
            FastActionParser.parse("set a 1 hour timer"),
        )
        assertEquals(
            FastActionCommand.SetTimer(30, "tea"),
            FastActionParser.parse("timer 30 seconds for tea"),
        )
    }

    @Test
    fun parsesDeviceControlsTorchVolumeMediaBrightnessDnd() {
        assertEquals(FastActionCommand.SetTorch(true), FastActionParser.parse("turn on flashlight"))
        assertEquals(FastActionCommand.SetTorch(false), FastActionParser.parse("torch off"))
        assertEquals(FastActionCommand.SetDnd(true), FastActionParser.parse("turn on do not disturb"))
        assertEquals(FastActionCommand.SetDnd(false), FastActionParser.parse("dnd off"))
        assertEquals(FastActionCommand.SetBrightness(70), FastActionParser.parse("set brightness to 70%"))
        assertEquals(FastActionCommand.SetBrightness(100), FastActionParser.parse("max brightness"))
        assertEquals(FastActionCommand.SetBrightness(15), FastActionParser.parse("dim screen"))
        assertEquals(FastActionCommand.SetVolume(VolumeStreamKind.MEDIA, levelPercent = 50), FastActionParser.parse("set volume to 50%"))
        assertEquals(FastActionCommand.SetVolume(VolumeStreamKind.RING, levelPercent = 30), FastActionParser.parse("ring volume 30%"))
        assertEquals(FastActionCommand.SetVolume(VolumeStreamKind.MEDIA, delta = 1), FastActionParser.parse("volume up"))
        assertEquals(FastActionCommand.SetVolume(VolumeStreamKind.MEDIA, mute = true), FastActionParser.parse("mute"))
        assertEquals(FastActionCommand.Media(MediaCommand.PAUSE), FastActionParser.parse("pause music"))
        assertEquals(FastActionCommand.Media(MediaCommand.NEXT), FastActionParser.parse("next song"))
    }

    @Test
    fun parsesConnectivityCallsSmsQuickReplyWhatsAppAndInstagram() {
        assertEquals(FastActionCommand.Connectivity(ConnectivityKind.WIFI, true), FastActionParser.parse("turn on wifi"))
        assertEquals(FastActionCommand.Connectivity(ConnectivityKind.BLUETOOTH, true), FastActionParser.parse("enable bluetooth"))
        assertEquals(FastActionCommand.Call("Rahul", speakerphone = true), FastActionParser.parse("call Rahul on speaker"))
        assertEquals(FastActionCommand.Call("Mom", speakerphone = false), FastActionParser.parse("call Mom"))
        assertEquals(FastActionCommand.SendSms("Rahul", "I am outside"), FastActionParser.parse("send sms to Rahul saying I am outside"))
        assertEquals(FastActionCommand.ReplyNotification("Mom", "ok coming"), FastActionParser.parse("reply to Mom saying ok coming"))
        assertEquals(FastActionCommand.SendWhatsApp("Rahul", "hello there"), FastActionParser.parse("whatsapp Rahul saying hello there"))
        assertEquals(FastActionCommand.SendWhatsApp("Mom", "reached safely"), FastActionParser.parse("send whatsapp message to Mom saying reached safely"))
        assertEquals(FastActionCommand.OpenInstagramChat("john_doe", null), FastActionParser.parse("open instagram chat with @john_doe"))
        assertEquals(FastActionCommand.OpenInstagramChat("john.doe", "hey"), FastActionParser.parse("dm instagram @john.doe saying hey"))
    }

    @Test
    fun blocksAllPaymentAndMoneyCommandsFromFastLayer() {
        assertNull(FastActionParser.parse("pay Rahul 500 on UPI"))
        assertNull(FastActionParser.parse("send money to Mom using gpay"))
        assertNull(FastActionParser.parse("whatsapp Rahul saying pay ₹500"))
        assertNull(FastActionParser.parse("buy shoes on Amazon"))
        assertNull(FastActionParser.parse("phonepe transfer 100"))
    }

    @Test
    fun buildsValidWhatsAppAndInstagramLinksAndVerifiesChatScreen() {
        assertEquals("919876543210", FastActionLinks.normalizeWhatsAppDigits("98765 43210"))
        assertEquals("15551234567", FastActionLinks.normalizeWhatsAppDigits("+1 (555) 123-4567"))
        assertEquals(
            "https://api.whatsapp.com/send?phone=919876543210&text=Hello%20world",
            FastActionLinks.buildWhatsAppDeepLink("919876543210", "Hello world"),
        )
        assertEquals(
            "https://ig.me/m/shashank_dev",
            FastActionLinks.buildInstagramChatLink("@shashank_dev"),
        )

        val validScreen = """{"package":"com.whatsapp","nodes":[{"id":1,"class":"TextView","text":"Rahul","bounds":[0,0,10,10]},{"id":2,"class":"EditText","text":"Hello world","bounds":[0,0,10,10]},{"id":3,"class":"ImageButton","desc":"Send","clickable":true,"bounds":[0,0,10,10]}]}"""
        assertTrue(FastActionLinks.verifyWhatsAppChatScreen(validScreen, "Rahul", "919876543210", "Hello world"))
        assertFalse(FastActionLinks.verifyWhatsAppChatScreen(validScreen, "Priya", "919111111111", "Hello world"))
        assertFalse(FastActionLinks.verifyWhatsAppChatScreen(validScreen, "Rahul", "919876543210", "Different message"))
        assertEquals(3, FastActionExecutor.findWhatsAppSendButtonId(validScreen))
    }

    @Test
    fun unverifiedOutcomeAlwaysStatesDeliveryNotVerified() {
        val outcome = FastActionOutcome.Executed(
            layer = FastActionLayer.DIRECT_API,
            message = "SMS to Rahul handed to carrier.",
            deliveryVerified = false,
        )
        assertTrue(outcome.displaySummary().contains("delivery not verified"))
    }
}
