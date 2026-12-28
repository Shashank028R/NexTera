package com.sarthi.app.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TtsStudioTest {

    @Test
    fun chunker_splitsAtSentenceEndsAndPreservesOrder() {
        val script = "First sentence is long enough to test splitting properly. Second sentence follows right after it! Third sentence ends cleanly? Fourth Hindi वाक्य भी यहाँ शामिल है।"
        val parts = TtsScriptChunker.split(script, maxChars = 90)
        assertTrue(parts.size >= 2)
        assertTrue(parts.all { it.length <= 90 })
        assertTrue(parts.first().startsWith("First sentence"))
        assertTrue(parts.last().endsWith("।"))
    }

    @Test
    fun chunker_handlesBlankAndHugeSingleSentence() {
        assertTrue(TtsScriptChunker.split("   ").isEmpty())
        val huge = (1..30).joinToString(" ") { "word$it" }
        val parts = TtsScriptChunker.split(huge, maxChars = 80)
        assertTrue(parts.size >= 2)
        assertTrue(parts.all { it.length <= 80 })
    }

    @Test
    fun wavHelper_writesValidRiffHeaderAndJoinsChunksInOrder() {
        val pcm1 = byteArrayOf(1, 0, 2, 0, 3, 0)
        val pcm2 = byteArrayOf(4, 0, 5, 0)
        // Wrap pcm1 in a WAV header first to verify stripWavHeaderIfPresent works cleanly.
        val wrapped1 = WavAudioHelper.pcm16ToWav(pcm1, sampleRate = 24_000)
        val joined = WavAudioHelper.joinChunksToWav(listOf(wrapped1, pcm2), sampleRate = 24_000)

        assertEquals("RIFF", String(joined, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(joined, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(joined, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(joined, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(joined).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm1.size + pcm2.size, bb.getInt(4))
        assertEquals(24_000, bb.getInt(24))
        assertEquals(1, bb.getShort(22).toInt())
        assertEquals(16, bb.getShort(34).toInt())
        assertEquals(pcm1.size + pcm2.size, bb.getInt(40))

        val payload = joined.copyOfRange(44, joined.size)
        assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0, 5, 0), payload)
    }

    @Test
    fun chatAudioIntent_parsesReadAloudAndFormatRoundTrip() {
        val (m1, t1) = ChatAudioIntentParser.parseRequest("read this aloud")
        assertTrue(m1)
        assertNull(t1)

        val (m2, t2) = ChatAudioIntentParser.parseRequest("make audio of this: Hello NexTera")
        assertTrue(m2)
        assertEquals("Hello NexTera", t2)

        val (m3, _) = ChatAudioIntentParser.parseRequest("what is the weather?")
        assertFalse(m3)

        val formatted = ChatAudioIntentParser.formatChatMessage("/tmp/a.wav", "Audio reply")
        val parsed = ChatAudioIntentParser.parseChatMessage(formatted)
        assertEquals("/tmp/a.wav", parsed?.first)
        assertEquals("Audio reply", parsed?.second)
    }

    @Test
    fun ttsClient_buildsExpectedInteractionsJsonAndExtractsAudio() {
        val client = GeminiTtsClient()
        val req = client.buildRequestJson(
            model = GeminiTtsVoices.PRIMARY_MODEL,
            text = "Hello world",
            voiceName = "Kore",
            style = "calm, slow",
        )
        assertTrue(req.contains("\"model\":\"gemini-3.8-flash-tts\""))
        assertTrue(req.contains("\"type\":\"speech_metadata\""))
        assertTrue(req.contains("\"style\":\"calm, slow\""))
        assertTrue(req.contains("\"mime_type\":\"audio/l16\""))
        assertTrue(req.contains("\"voice\":\"Kore\""))

        val fakeResp = """
            {"steps":[{"type":"model_output","content":[{"type":"audio","data":"AQID"}]}]}
        """.trimIndent()
        assertEquals("AQID", client.extractAudioBase64(fakeResp))
    }
}
