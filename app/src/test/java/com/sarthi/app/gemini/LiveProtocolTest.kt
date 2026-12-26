package com.sarthi.app.gemini

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun setupIncludesAudioModalitiesTranscriptionCompressionResumptionAndTools() {
        val raw = LiveProtocol.buildSetupMessage(
            model = "gemini-3.8-live",
            resumptionHandle = "handle_abc",
        )
        val setup = json.parseToJsonElement(raw).jsonObject["setup"]!!.jsonObject

        assertEquals("models/gemini-3.8-live", setup["model"]!!.jsonPrimitive.content)
        val genConfig = setup["generationConfig"]!!.jsonObject
        val modalities = genConfig["responseModalities"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("AUDIO"), modalities)
        val voiceName = genConfig["speechConfig"]!!.jsonObject["voiceConfig"]!!
            .jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        assertEquals("Charon", voiceName)
        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
        assertTrue(setup.containsKey("contextWindowCompression"))
        assertEquals("handle_abc", setup["sessionResumption"]!!.jsonObject["handle"]!!.jsonPrimitive.content)

        val toolNames = setup["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
        assertEquals(LiveProtocol.liveToolNames, toolNames)
        assertTrue(toolNames.contains("read_notifications"))
        assertTrue(toolNames.contains("research_web"))
        assertTrue(toolNames.contains("web_search"))
        assertTrue(toolNames.contains("open_settings"))
        assertTrue(toolNames.contains("recents"))
        assertTrue(toolNames.contains("notifications_shade"))
        assertTrue(toolNames.contains("call_contact"))
        assertTrue(toolNames.contains("screenshot"))
    }

    @Test
    fun setupWithoutHandleOmitsHandleField() {
        val raw = LiveProtocol.buildSetupMessage(resumptionHandle = null)
        val resumption = json.parseToJsonElement(raw).jsonObject["setup"]!!
            .jsonObject["sessionResumption"]!!.jsonObject
        assertFalse(resumption.containsKey("handle"))
    }

    @Test
    fun audioChunkUses16kPcmMimeType() {
        val raw = LiveProtocol.buildAudioChunkMessage("AAAA")
        val audio = json.parseToJsonElement(raw).jsonObject["realtimeInput"]!!
            .jsonObject["audio"]!!.jsonObject
        assertEquals("AAAA", audio["data"]!!.jsonPrimitive.content)
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
    }

    @Test
    fun videoFrameUsesJpegMimeType() {
        val raw = LiveProtocol.buildVideoFrameMessage("BBBB")
        val video = json.parseToJsonElement(raw).jsonObject["realtimeInput"]!!
            .jsonObject["video"]!!.jsonObject
        assertEquals("BBBB", video["data"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", video["mimeType"]!!.jsonPrimitive.content)
    }

    @Test
    fun parsesAllServerEvents() {
        assertEquals(listOf(LiveServerEvent.SetupComplete), LiveProtocol.parseServerMessage("""{"setupComplete":{}}"""))

        val contentEvents = LiveProtocol.parseServerMessage(
            """
            {
              "serverContent": {
                "interrupted": true,
                "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "AQID"}}]},
                "inputTranscription": {"text": "नमस्ते"},
                "outputTranscription": {"text": "Namaste!"},
                "turnComplete": true
              }
            }
            """.trimIndent(),
        )
        assertTrue(contentEvents.contains(LiveServerEvent.Interrupted))
        assertTrue(contentEvents.contains(LiveServerEvent.AudioChunk("AQID")))
        assertTrue(contentEvents.contains(LiveServerEvent.InputTranscript("नमस्ते")))
        assertTrue(contentEvents.contains(LiveServerEvent.OutputTranscript("Namaste!")))
        assertTrue(contentEvents.contains(LiveServerEvent.TurnComplete))

        val toolEvents = LiveProtocol.parseServerMessage(
            """
            {
              "toolCall": {
                "functionCalls": [{"id": "fc1", "name": "start_task", "args": {"goal": "install VLC"}}]
              }
            }
            """.trimIndent(),
        )
        val tc = toolEvents.first() as LiveServerEvent.ToolCall
        assertEquals("fc1", tc.calls[0].id)
        assertEquals("start_task", tc.calls[0].name)
        assertEquals("install VLC", tc.calls[0].args["goal"]!!.jsonPrimitive.content)

        val cancel = LiveProtocol.parseServerMessage("""{"toolCallCancellation":{"ids":["fc1"]}}""")
            .first() as LiveServerEvent.ToolCallCancellation
        assertEquals(listOf("fc1"), cancel.ids)

        val sru = LiveProtocol.parseServerMessage(
            """{"sessionResumptionUpdate":{"resumable":true,"newHandle":"tok_99"}}""",
        ).first() as LiveServerEvent.SessionResumptionUpdate
        assertTrue(sru.resumable)
        assertEquals("tok_99", sru.newHandle)

        val goAway = LiveProtocol.parseServerMessage("""{"goAway":{"timeLeft":"30s"}}""")
            .first() as LiveServerEvent.GoAway
        assertEquals("30s", goAway.timeLeft)
    }

    @Test
    fun buildsMatchedToolResponse() {
        val raw = LiveProtocol.buildToolResponseMessage(
            listOf(
                LiveToolResponse(
                    id = "fc1",
                    name = "start_task",
                    response = buildJsonObject { put("status", "started") },
                ),
            ),
        )
        val fr = json.parseToJsonElement(raw).jsonObject["toolResponse"]!!
            .jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("fc1", fr["id"]!!.jsonPrimitive.content)
        assertEquals("start_task", fr["name"]!!.jsonPrimitive.content)
        assertEquals("started", fr["response"]!!.jsonObject["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun typeTextAllowsEmptyStringForClearingTextbox() {
        val action = ToolDeclarations.parseAction(
            "type_text",
            buildJsonObject {
                put("id", 7)
                put("text", "")
            },
        )
        assertEquals(com.sarthi.app.safety.AgentAction.TypeText(7, ""), action)
    }

    @Test
    fun liveInstructionsAllowOnScreenActionsWhileSharing() {
        assertTrue(LiveProtocol.LIVE_SYSTEM_INSTRUCTION.contains("start_task(goal)"))
        assertTrue(LiveProtocol.LIVE_SYSTEM_INSTRUCTION.contains("clearing/removing/deleting text"))
        assertTrue(LiveProtocol.LIVE_SYSTEM_INSTRUCTION.contains("NEVER refuse safe on-screen requests"))
    }
}
