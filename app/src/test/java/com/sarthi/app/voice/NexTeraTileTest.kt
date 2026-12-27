package com.sarthi.app.voice

import com.sarthi.app.gemini.LiveConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexTeraTileTest {

    @Test
    fun resolvesOffConnectingAndOnStatesAccurately() {
        assertEquals(TileVoiceMode.OFF, TileStateHelper.resolve(false, LiveConnectionState.DISCONNECTED))
        assertEquals(TileVoiceMode.OFF, TileStateHelper.resolve(false, LiveConnectionState.CONNECTED))
        assertEquals(TileVoiceMode.CONNECTING, TileStateHelper.resolve(true, LiveConnectionState.CONNECTING))
        assertEquals(TileVoiceMode.CONNECTING, TileStateHelper.resolve(true, LiveConnectionState.RECONNECTING))
        assertEquals(TileVoiceMode.ON, TileStateHelper.resolve(true, LiveConnectionState.CONNECTED))
        assertEquals(TileVoiceMode.OFF, TileStateHelper.resolve(true, LiveConnectionState.ERROR))
    }

    @Test
    fun debouncerIgnoresRapidDoubleTapsAndAllowsNextTapAfterWindow() {
        val debouncer = TileTapDebouncer(windowMs = 1_200L)
        assertTrue(debouncer.shouldAccept(1_000L))
        assertFalse(debouncer.shouldAccept(1_150L))
        assertFalse(debouncer.shouldAccept(2_199L))
        assertTrue(debouncer.shouldAccept(2_200L))
    }
}
