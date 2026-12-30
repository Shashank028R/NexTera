package com.sarthi.app.capabilities

import com.sarthi.app.ui.SarthiScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfKnowledgeTest {

    @Test
    fun everySarthiScreenIsRepresentedInCapabilityList() {
        val allScreens = SarthiScreen.entries.map { it.name }.toSet()
        val missing = allScreens - NexTeraCapabilities.coveredScreenNames
        assertTrue(
            "Every SarthiScreen must appear in NexTeraCapabilities.all, missing: $missing",
            missing.isEmpty(),
        )
    }

    @Test
    fun everyCapabilityHasCompleteTruthfulMetadata() {
        assertTrue(NexTeraCapabilities.all.size >= 18)
        for (entry in NexTeraCapabilities.all) {
            assertTrue("blank id", entry.id.isNotBlank())
            assertTrue("blank name for ${entry.id}", entry.name.isNotBlank())
            assertTrue("blank whatItDoes for ${entry.id}", entry.whatItDoes.isNotBlank())
            assertTrue("blank limits for ${entry.id}", entry.limits.isNotBlank())
            assertTrue("blank howToOpen for ${entry.id}", entry.howToOpen.isNotBlank())
        }
        val ids = NexTeraCapabilities.all.map { it.id }
        assertEquals("duplicate capability ids", ids.size, ids.toSet().size)
    }

    @Test
    fun systemPromptIncludesSetupStateLimitsAndAntiHallucinationRules() {
        val statuses = NexTeraCapabilities.all.map { entry ->
            CapabilityStatus(
                entry = entry,
                isSetUp = entry.id != "images",
                setupNote = if (entry.id == "images") "Add Cloudflare or Gemini key" else "Ready",
            )
        }
        val prompt = NexTeraCapabilities.formatForSystemPrompt(statuses)
        assertTrue(prompt.contains("NEVER deny an existing capability"))
        assertTrue(prompt.contains("NEVER claim a missing capability"))
        assertTrue(prompt.contains("no voice cloning"))
        assertTrue(prompt.contains("PDF Editor"))
        assertTrue(prompt.contains("Voice Studio"))
        assertTrue(prompt.contains("NOT SET UP (Add Cloudflare or Gemini key)"))
    }

    @Test
    fun canonicalScreenNameMapsAllSupportedAliases() {
        assertEquals("VOICE_STUDIO", NexTeraCapabilities.canonicalScreenName("voice studio"))
        assertEquals("PDF_EDITOR", NexTeraCapabilities.canonicalScreenName("pdf"))
        assertEquals("IMAGES", NexTeraCapabilities.canonicalScreenName("image_generator"))
        assertEquals("FILES", NexTeraCapabilities.canonicalScreenName("files"))
        assertEquals("RESEARCH", NexTeraCapabilities.canonicalScreenName("deep_research"))
        assertEquals("CUSTOM_INSTRUCTIONS", NexTeraCapabilities.canonicalScreenName("instructions"))
    }

    @Test
    fun parsesVoiceStudioScriptRequests() {
        val (m1, s1) = NexTeraCapabilities.parseOpenVoiceStudioScript("make audio of this script: Hello welcome to NexTera")
        assertTrue(m1)
        assertEquals("Hello welcome to NexTera", s1)

        val (m2, s2) = NexTeraCapabilities.parseOpenVoiceStudioScript("open voice studio with script: Line one. Line two.")
        assertTrue(m2)
        assertEquals("Line one. Line two.", s2)

        val (m3, s3) = NexTeraCapabilities.parseOpenVoiceStudioScript("open voice studio")
        assertTrue(m3)
        assertEquals("", s3)

        val (m4, _) = NexTeraCapabilities.parseOpenVoiceStudioScript("what is the weather today?")
        assertFalse(m4)
    }

    @Test
    fun openAppPageToolIsDeclaredInLiveProtocol() {
        assertTrue(com.sarthi.app.gemini.LiveProtocol.liveToolNames.contains("open_app_page"))
        assertNotNull(NexTeraCapabilities.canonicalScreenName("pdf_editor"))
        assertEquals("VIDEO_GENERATION", NexTeraCapabilities.canonicalScreenName("video generation"))
    }

    @Test
    fun videoGenerationIsMarkedNotAvailableYet() {
        val video = NexTeraCapabilities.all.firstOrNull { it.id == "video_generation" }
        assertNotNull(video)
        assertTrue(video!!.limits.contains("Not available yet", ignoreCase = true))
        assertTrue(video.whatItDoes.contains("coming soon", ignoreCase = true))
    }
}
