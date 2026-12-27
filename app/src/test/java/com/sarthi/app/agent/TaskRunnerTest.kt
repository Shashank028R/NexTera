package com.sarthi.app.agent

import com.sarthi.app.gemini.GeminiPlannerClient
import com.sarthi.app.gemini.GeminiToolCall
import com.sarthi.app.gemini.GenerateStepResult
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.KillSwitchController
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class ScriptedGeminiClient(
    private val script: MutableList<GenerateStepResult>,
) : GeminiPlannerClient {
    val receivedModels = mutableListOf<String>()
    val receivedContents = mutableListOf<JsonArray>()

    override suspend fun generateNextStep(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JsonArray,
        tools: JsonArray,
    ): GenerateStepResult {
        receivedModels.add(model)
        receivedContents.add(contents)
        return script.removeAt(0)
    }
}

class TaskRunnerTest {

    private fun toolResponse(
        name: String,
        args: JsonObject,
        id: String? = "call_1",
        thoughtSignature: String? = null,
    ): GenerateStepResult.Success {
        val rawContent = buildJsonObject {
            put("role", "model")
            putJsonArray("parts") {
                add(
                    buildJsonObject {
                        putJsonObject("functionCall") {
                            if (id != null) put("id", id)
                            put("name", name)
                            put("args", args)
                        }
                        if (thoughtSignature != null) {
                            put("thoughtSignature", thoughtSignature)
                        }
                    },
                )
            }
        }
        return GenerateStepResult.Success(
            rawModelContent = rawContent,
            functionCalls = listOf(GeminiToolCall(id = id, name = name, args = args)),
            text = null,
        )
    }

    @Test
    fun preservesThoughtSignatureAndCallIdAcrossTurnsAndFinishes() = runTest {
        val client = ScriptedGeminiClient(
            mutableListOf(
                toolResponse(
                    name = "open_app",
                    args = buildJsonObject { put("name", "YouTube") },
                    id = "c1",
                    thoughtSignature = "sig_turn_1",
                ),
                toolResponse(
                    name = "done",
                    args = buildJsonObject { put("summary", "YouTube is open") },
                    id = "c2",
                ),
            ),
        )
        val executed = mutableListOf<AgentAction>()
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = { action ->
                executed.add(action)
                if (action is AgentAction.ReadScreen) {
                    ActionResult.Success("ok", data = """{"package":"com.google.android.youtube","nodes":[]}""")
                } else {
                    ActionResult.Success("Opened YouTube")
                }
            },
            killSwitch = KillSwitchController(),
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val finalState = runner.runTask("key", "open YouTube")
        assertEquals(TaskStatus.DONE, finalState.status)
        assertEquals("YouTube is open", finalState.summary)

        // Verify second request replayed thoughtSignature AND echoed functionResponse.id.
        val secondContents = client.receivedContents[1]
        val modelTurn = secondContents[1].jsonObject
        val sig = modelTurn["parts"]!!.jsonArray[0].jsonObject["thoughtSignature"]!!.jsonPrimitive.content
        assertEquals("sig_turn_1", sig)

        val frTurn = secondContents[2].jsonObject
        val fr = frTurn["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("c1", fr["id"]!!.jsonPrimitive.content)
        assertEquals("open_app", fr["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun stopsAfterSameActionRepeatsThreeTimesOnSameScreen() = runTest {
        val repeated = MutableList<GenerateStepResult>(5) {
            toolResponse("tap", buildJsonObject { put("id", 2) }, id = "r$it")
        }
        val runner = TaskRunner(
            geminiClient = ScriptedGeminiClient(repeated),
            executeAction = { action ->
                if (action is AgentAction.ReadScreen) {
                    ActionResult.Success("ok", data = """{"package":"com.example","nodes":[{"id":2}]}""")
                } else {
                    ActionResult.Success("Tapped #2")
                }
            },
            killSwitch = KillSwitchController(),
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("key", "do something")
        assertEquals(TaskStatus.STOPPED, state.status)
        assertTrue(state.summary.orEmpty().contains("repeated"))
        assertEquals(3, state.currentStep)
    }

    @Test
    fun enforcesMaxThirtySteps() = runTest {
        val responses = MutableList<GenerateStepResult>(35) { index ->
            toolResponse("tap", buildJsonObject { put("id", index + 1) }, id = "s$index")
        }
        val runner = TaskRunner(
            geminiClient = ScriptedGeminiClient(responses),
            executeAction = { action ->
                if (action is AgentAction.ReadScreen) {
                    ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""")
                } else {
                    ActionResult.Success("ok")
                }
            },
            killSwitch = KillSwitchController(),
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("key", "loop forever")
        assertEquals(TaskStatus.STOPPED, state.status)
        assertEquals(30, state.currentStep)
        assertTrue(state.summary.orEmpty().contains("30-step"))
    }

    @Test
    fun fallsBackImmediatelyToFlashLiteOn429WithoutDelay() = runTest {
        val client = ScriptedGeminiClient(
            mutableListOf(
                GenerateStepResult.RateLimited("Quota exceeded", retryAfterSeconds = 10),
                toolResponse("done", buildJsonObject { put("summary", "Finished on fallback") }, id = "f1"),
            ),
        )
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = { ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""") },
            killSwitch = KillSwitchController(),
            primaryModel = "gemini-3.8-flash",
            fallbackModel = "gemini-3.5-flash-lite",
            settleDelayMs = 0L,
            baseBackoffMs = 5_000L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val beforeVirtualMs = testScheduler.currentTime
        val state = runner.runTask("key", "test fallback")
        val elapsedVirtualMs = testScheduler.currentTime - beforeVirtualMs
        assertEquals(TaskStatus.DONE, state.status)
        assertEquals(0L, elapsedVirtualMs) // Must switch immediately with ZERO backoff delay.
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"), client.receivedModels)
        assertTrue(state.logs.any { it.kind == StepLogKind.RATE_LIMIT && it.message.contains("429") })
    }

    @Test
    fun backsOffOn429OnlyWhenNoOtherModelAvailable() = runTest {
        val client = ScriptedGeminiClient(
            mutableListOf(
                GenerateStepResult.RateLimited("Quota exceeded", retryAfterSeconds = 2),
                toolResponse("done", buildJsonObject { put("summary", "Recovered after backoff") }, id = "b1"),
            ),
        )
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = { ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""") },
            killSwitch = KillSwitchController(),
            primaryModel = "gemini-3.5-flash-lite",
            fallbackModel = "gemini-3.5-flash-lite",
            settleDelayMs = 0L,
            baseBackoffMs = 1_000L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val beforeVirtualMs = testScheduler.currentTime
        val state = runner.runTask("key", "test single-model backoff")
        val elapsedVirtualMs = testScheduler.currentTime - beforeVirtualMs
        assertEquals(TaskStatus.DONE, state.status)
        assertEquals(2_000L, elapsedVirtualMs) // Must respect backoff when no alternate model exists.
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.5-flash-lite"), client.receivedModels)
    }

    @Test
    fun fallsBackToFlashLiteOnTimeout() = runTest {
        val client = ScriptedGeminiClient(
            mutableListOf(
                GenerateStepResult.Error("Timed out waiting for gemini-3.8-flash.", isTimeout = true, isTransient = true),
                toolResponse("done", buildJsonObject { put("summary", "Finished after timeout fallback") }, id = "t1"),
            ),
        )
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = { ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""") },
            killSwitch = KillSwitchController(),
            primaryModel = "gemini-3.8-flash",
            fallbackModel = "gemini-3.5-flash-lite",
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("key", "test timeout fallback")
        assertEquals(TaskStatus.DONE, state.status)
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"), client.receivedModels)
        assertTrue(state.logs.any { it.message.contains("timed out") })
    }

    @Test
    fun askUserPausesAndSendsReplyBack() = runTest {
        val client = ScriptedGeminiClient(
            mutableListOf(
                toolResponse("ask_user", buildJsonObject { put("question", "Which app?") }, id = "q1"),
                toolResponse("done", buildJsonObject { put("summary", "Got answer") }, id = "d1"),
            ),
        )
        var capturedQuestion: String? = null
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = { ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""") },
            killSwitch = KillSwitchController(),
            settleDelayMs = 0L,
            askUserHandler = { q ->
                capturedQuestion = q
                "YouTube"
            },
            onStateUpdate = {},
        )

        val state = runner.runTask("key", "open video app")
        assertEquals(TaskStatus.DONE, state.status)
        assertEquals("Which app?", capturedQuestion)
        val secondFr = client.receivedContents[1][2].jsonObject["parts"]!!.jsonArray[0]
            .jsonObject["functionResponse"]!!.jsonObject["response"]!!.jsonObject
        assertEquals("YouTube", secondFr["user_reply"]!!.jsonPrimitive.content)
    }

    @Test
    fun killSwitchStopsTaskImmediately() = runTest {
        val killSwitch = KillSwitchController()
        val client = ScriptedGeminiClient(
            mutableListOf(
                toolResponse("open_app", buildJsonObject { put("name", "YouTube") }, id = "k1"),
            ),
        )
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = {
                killSwitch.triggerStop()
                ActionResult.Cancelled("Stopped by kill switch.")
            },
            killSwitch = killSwitch,
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("key", "open YouTube")
        assertEquals(TaskStatus.STOPPED, state.status)
    }
}
