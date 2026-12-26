package com.sarthi.app.agent

import com.sarthi.app.gemini.GeminiPlannerClient
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.gemini.GeminiToolCall
import com.sarthi.app.gemini.GenerateStepResult
import com.sarthi.app.gemini.ToolDeclarations
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.InMemoryBlockedPackagesStore
import com.sarthi.app.safety.KillSwitchController
import com.sarthi.app.safety.SafetyContext
import com.sarthi.app.safety.SafetyDecision
import com.sarthi.app.safety.SafetyGate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase7Test {

    @Test
    fun safetyGateBlocksScreenshotAndHighlightInBlockedApps() {
        val gate = SafetyGate(InMemoryBlockedPackagesStore())
        val bankCtx = SafetyContext("com.phonepe.app", "PhonePe")
        val normalCtx = SafetyContext("com.android.settings", "Settings")

        assertTrue(gate.evaluate(AgentAction.Screenshot, bankCtx) is SafetyDecision.Block)
        assertTrue(gate.evaluate(AgentAction.Highlight(1, "NFC"), bankCtx) is SafetyDecision.Block)
        assertEquals(SafetyDecision.Allow, gate.evaluate(AgentAction.Screenshot, normalCtx))
        assertEquals(SafetyDecision.Allow, gate.evaluate(AgentAction.Highlight(1, "NFC"), normalCtx))
    }

    @Test
    fun parsesScreenshotAndHighlightTools() {
        assertEquals(AgentAction.Screenshot, ToolDeclarations.parseAction("screenshot", buildJsonObject {}))
        assertEquals(
            AgentAction.Highlight(7, "NFC setting"),
            ToolDeclarations.parseAction("highlight", buildJsonObject { put("id", 7); put("label", "NFC setting") }),
        )
    }

    @Test
    fun restClientUsesMediumThinkingByDefaultAndClampsMinimalOn38() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val okJson = """{"candidates":[{"content":{"role":"model","parts":[{"text":"ok"}]}}]}"""
            server.enqueue(MockResponse().setResponseCode(200).setBody(okJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(okJson))

            val defaultClient = GeminiRestClient(baseUrl = server.url("/").toString())
            defaultClient.generateNextStep("k", "gemini-3.5-flash-lite", "sys", buildJsonArray {}, buildJsonArray {})
            val defaultBody = server.takeRequest().body.readUtf8()
            assertTrue("Expected medium thinkingLevel by default, got: $defaultBody", defaultBody.contains(""""thinkingLevel":"medium""""))

            val minimalClient = GeminiRestClient(
                baseUrl = server.url("/").toString(),
                thinkingLevelOverride = "minimal",
            )
            minimalClient.generateNextStep("k", "gemini-3.8-flash", "sys", buildJsonArray {}, buildJsonArray {})
            val clampedBody = server.takeRequest().body.readUtf8()
            assertTrue("Expected minimal clamped to low on 3.8, got: $clampedBody", clampedBody.contains(""""thinkingLevel":"low""""))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun taskRunnerAttachesScreenshotInlineAndPrunesOnLaterTurns() = runTest {
        val seenContents = mutableListOf<JsonArray>()
        val script = mutableListOf<GenerateStepResult>(
            toolTurn("screenshot", "s1"),
            toolTurn("home", "s2"),
            toolTurn("back", "s3"),
            toolTurn("done", "s4", buildJsonObject { put("summary", "Saw an image") }),
        )
        val client = object : GeminiPlannerClient {
            override suspend fun generateNextStep(
                apiKey: String,
                model: String,
                systemInstruction: String,
                contents: JsonArray,
                tools: JsonArray,
            ): GenerateStepResult {
                seenContents.add(contents)
                return script.removeAt(0)
            }
        }
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = { action ->
                if (action is AgentAction.Screenshot) {
                    ActionResult.Success("Captured", data = "FAKE_JPEG_BASE64")
                } else {
                    ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""")
                }
            },
            killSwitch = KillSwitchController(),
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("k", "describe screen")
        assertEquals(TaskStatus.DONE, state.status)
        assertTrue("Second turn must include inline JPEG", seenContents[1].toString().contains("FAKE_JPEG_BASE64"))
        assertFalse("Later turn must prune old inline JPEG", seenContents.last().toString().contains("FAKE_JPEG_BASE64"))
    }

    private fun toolTurn(name: String, id: String, args: kotlinx.serialization.json.JsonObject = buildJsonObject {}) =
        GenerateStepResult.Success(
            rawModelContent = buildJsonObject {
                put("role", "model")
                putJsonArray("parts") {
                    add(
                        buildJsonObject {
                            putJsonObject("functionCall") {
                                put("id", id)
                                put("name", name)
                                put("args", args)
                            }
                        },
                    )
                }
            },
            functionCalls = listOf(GeminiToolCall(id = id, name = name, args = args)),
            text = null,
        )
}
