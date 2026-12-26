package com.sarthi.app.agent

import com.sarthi.app.gemini.LiveProtocol
import com.sarthi.app.voice.LiveAudioEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase10Test {

    @Test
    fun micChunkSizeIsIn20To40MsRange() {
        // 16 kHz mono 16-bit PCM = 32 bytes per millisecond.
        val bytesPerMs = (LiveAudioEngine.INPUT_SAMPLE_RATE_HZ * 2) / 1000
        val chunkMs = LiveAudioEngine.CHUNK_BYTES / bytesPerMs
        assertEquals(30, chunkMs)
        assertTrue(chunkMs in 20..40)
    }

    @Test
    fun screenChangeTrackerSendsCompactPlaceholderWhenUnchanged() {
        val tracker = ScreenChangeTracker()
        val s1 = """{"package":"com.android.settings","nodes":[{"id":1,"class":"TextView","text":"Wi-Fi"}]}"""
        val s2 = """{"package":"com.android.settings","nodes":[{"id":1,"class":"TextView","text":"Bluetooth"}]}"""

        assertEquals(s1, tracker.formatForTurn(s1))
        assertEquals(ScreenChangeTracker.UNCHANGED_MARKER, tracker.formatForTurn(s1))
        assertEquals(s2, tracker.formatForTurn(s2))
        assertEquals(ScreenChangeTracker.UNCHANGED_MARKER, tracker.formatForTurn(s2))
    }

    @Test
    fun liveProtocolIncludesDirectExecutorToolsWithoutPlanner() {
        val names = LiveProtocol.liveToolNames
        assertTrue(names.contains("open_app"))
        assertTrue(names.contains("open_settings"))
        assertTrue(names.contains("recents"))
        assertTrue(names.contains("notifications_shade"))
        assertTrue(names.contains("back"))
        assertTrue(names.contains("home"))
        assertTrue(names.contains("web_search"))
    }
}
