package com.sarthi.app.providers

import com.sarthi.app.agent.StepLogKind
import com.sarthi.app.agent.TaskRunner
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.gemini.GeminiPlannerClient
import com.sarthi.app.gemini.GeminiToolCall
import com.sarthi.app.gemini.GenerateStepResult
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.KillSwitchController
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoModelRouterTest {

    private val freeGeminiOnly = listOf(ConfiguredProviderInfo(ProviderType.GEMINI, isPaid = false))
    private val paidOpenAiOnly = listOf(ConfiguredProviderInfo(ProviderType.OPENAI, isPaid = true))
    private val bothConfigured = listOf(
        ConfiguredProviderInfo(ProviderType.GEMINI, isPaid = false),
        ConfiguredProviderInfo(ProviderType.OPENAI, isPaid = true),
    )

    @Test
    fun matchesSimpleLocalCommandsWithoutModel() {
        val back = AutoModelRouter.matchLocalCommand("go back")
        assertNotNull(back)
        assertTrue(back!!.action is AgentAction.Back)

        val home = AutoModelRouter.matchLocalCommand("home screen")
        assertNotNull(home)
        assertTrue(home!!.action is AgentAction.Home)

        val recents = AutoModelRouter.matchLocalCommand("recent apps")
        assertNotNull(recents)
        assertTrue(recents!!.action is AgentAction.Recents)

        val wifi = AutoModelRouter.matchLocalCommand("open wifi settings")
        assertNotNull(wifi)
        assertEquals(AgentAction.OpenSettings("wifi"), wifi!!.action)

        val yt = AutoModelRouter.matchLocalCommand("open YouTube")
        assertNotNull(yt)
        assertEquals(AgentAction.OpenApp("YouTube"), yt!!.action)
    }

    @Test
    fun rejectsComplexOrMultiStepCommandsFromLocalShortcut() {
        assertNull(AutoModelRouter.matchLocalCommand("open YouTube and search cats"))
        assertNull(AutoModelRouter.matchLocalCommand("how does wifi work?"))
        assertNull(AutoModelRouter.matchLocalCommand("open my resume pdf"))
        assertNull(AutoModelRouter.matchLocalCommand("open whatsapp and message Rahul"))
    }

    @Test
    fun autoRoutesEasyQuestionToLiteAndComplexToFlash() {
        val easy = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "What is the capital of Japan?",
            configuredProviders = freeGeminiOnly,
        )
        assertEquals(AutoRouteTier.LITE, easy.tier)
        assertEquals("gemini-3.5-flash-lite", easy.model)
        assertEquals(ProviderType.GEMINI, easy.provider)
        assertFalse(easy.requiresPaidConfirm)

        val complex = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "Compare Kotlin coroutines and RxJava step by step with pros and cons",
            configuredProviders = freeGeminiOnly,
        )
        assertEquals(AutoRouteTier.FLASH, complex.tier)
        assertEquals("gemini-3.8-flash", complex.model)

        val planning = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "Find cheapest train",
            isPlanningOrResearchOrTask = true,
            configuredProviders = freeGeminiOnly,
        )
        assertEquals(AutoRouteTier.FLASH, planning.tier)
        assertEquals("gemini-3.8-flash", planning.model)

        val withImage = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "What is this?",
            hasImage = true,
            configuredProviders = freeGeminiOnly,
        )
        assertEquals(AutoRouteTier.FLASH, withImage.tier)
        assertEquals("gemini-3.8-flash", withImage.model)
    }

    @Test
    fun autoRoutesSimpleCommandToLocalEvenWhenTaskFlagSet() {
        val decision = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "open bluetooth settings",
            isPlanningOrResearchOrTask = true,
            configuredProviders = freeGeminiOnly,
        )
        assertEquals(AutoRouteTier.LOCAL_COMMAND, decision.tier)
        assertNull(decision.provider)
        assertEquals(AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL, decision.model)
        assertEquals(AgentAction.OpenSettings("bluetooth"), decision.localCommand?.action)
    }

    @Test
    fun voiceAlwaysStaysOnGeminiLive() {
        val decision = AutoModelRouter.route(
            selectedModel = "gemini-3.5-flash-lite",
            input = "hello",
            isVoice = true,
            configuredProviders = bothConfigured,
        )
        assertEquals(AutoRouteTier.LIVE_VOICE, decision.tier)
        assertEquals(ProviderType.GEMINI, decision.provider)
        assertEquals("gemini-3.8-live", decision.model)
    }

    @Test
    fun respectsConfiguredProvidersAndAsksBeforePaidProvider() {
        val openAiEasy = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "hi",
            configuredProviders = paidOpenAiOnly,
        )
        assertEquals(ProviderType.OPENAI, openAiEasy.provider)
        assertEquals("gpt-4o-mini", openAiEasy.model)
        assertTrue(openAiEasy.requiresPaidConfirm)

        val openAiComplex = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "Research best budget laptops in detail",
            configuredProviders = paidOpenAiOnly,
        )
        assertEquals("gpt-4o", openAiComplex.model)
        assertTrue(openAiComplex.requiresPaidConfirm)

        val prefersFreeGemini = AutoModelRouter.route(
            selectedModel = AutoModelRouter.AUTO_MODEL_ID,
            input = "hello",
            configuredProviders = bothConfigured,
        )
        assertEquals(ProviderType.GEMINI, prefersFreeGemini.provider)
        assertFalse(prefersFreeGemini.requiresPaidConfirm)
    }

    @Test
    fun manualSelectionBypassesAutoAndRespectsConfiguredProviders() {
        val manual = AutoModelRouter.route(
            selectedModel = "gemini-3.8-flash",
            input = "open YouTube",
            configuredProviders = freeGeminiOnly,
        )
        assertEquals("gemini-3.8-flash", manual.model)
        assertNull(manual.localCommand)
        assertFalse(manual.isUnavailable)

        val unavailable = AutoModelRouter.route(
            selectedModel = "gpt-4o",
            input = "hello",
            configuredProviders = freeGeminiOnly,
        )
        assertTrue(unavailable.isUnavailable)
        assertEquals(ProviderType.OPENAI, unavailable.provider)
    }

    @Test
    fun strongerModelEscalationRuleBlockedAfterActionRuns() {
        assertTrue(AutoModelRouter.shouldEscalateToStrongerModel(hasExecutedAnyAction = false, isFailureOrLowConfidence = true))
        assertFalse(AutoModelRouter.shouldEscalateToStrongerModel(hasExecutedAnyAction = true, isFailureOrLowConfidence = true))
        assertTrue(AutoModelRouter.isStrongerModel("gemini-3.8-flash", "gemini-3.5-flash-lite"))
        assertFalse(AutoModelRouter.isStrongerModel("gemini-3.5-flash-lite", "gemini-3.8-flash"))
        assertTrue(AutoModelRouter.isStrongerModel("gpt-4o", "gpt-4o-mini"))
        assertFalse(AutoModelRouter.isStrongerModel("gpt-4o-mini", "gpt-4o"))
    }

    @Test
    fun taskRunnerAllowsEscalationBeforeActionButBlocksEscalationAfterAction() = runTest {
        // Case A: 429 BEFORE any action ran -> may escalate from Flash-Lite to Flash immediately.
        val beforeActionClient = ScriptedLiteToFlashClient(
            mutableListOf(
                GenerateStepResult.RateLimited("429", retryAfterSeconds = 5),
                doneStep("Done on Flash before action"),
            ),
        )
        val runnerBefore = TaskRunner(
            geminiClient = beforeActionClient,
            executeAction = { ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""") },
            killSwitch = KillSwitchController(),
            primaryModel = "gemini-3.5-flash-lite",
            fallbackModel = "gemini-3.8-flash",
            settleDelayMs = 0L,
            baseBackoffMs = 5_000L,
            askUserHandler = { null },
            onStateUpdate = {},
        )
        val stateBefore = runnerBefore.runTask("key", "test escalate before action")
        assertEquals(TaskStatus.DONE, stateBefore.status)
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.8-flash"), beforeActionClient.models)

        // Case B: 429 AFTER a UI action already executed -> MUST NOT escalate to stronger Flash model.
        val afterActionClient = ScriptedLiteToFlashClient(
            mutableListOf(
                toolStep("tap", id = "t1"),
                GenerateStepResult.RateLimited("429", retryAfterSeconds = 1),
                doneStep("Recovered on same Lite model"),
            ),
        )
        val runnerAfter = TaskRunner(
            geminiClient = afterActionClient,
            executeAction = { action ->
                if (action is AgentAction.ReadScreen) {
                    ActionResult.Success("ok", data = """{"package":"com.example","nodes":[]}""")
                } else {
                    ActionResult.Success("tapped")
                }
            },
            killSwitch = KillSwitchController(),
            primaryModel = "gemini-3.5-flash-lite",
            fallbackModel = "gemini-3.8-flash",
            settleDelayMs = 0L,
            baseBackoffMs = 1_000L,
            askUserHandler = { null },
            onStateUpdate = {},
        )
        val stateAfter = runnerAfter.runTask("key", "test no escalate after action")
        assertEquals(TaskStatus.DONE, stateAfter.status)
        assertFalse(afterActionClient.models.contains("gemini-3.8-flash"))
        assertTrue(stateAfter.logs.any { it.kind == StepLogKind.RATE_LIMIT })
    }

    @Test
    fun chatModelTagStripsAndPreservesBodyCleanly() {
        val tagged = ChatModelTag.attach("gemini-3.5-flash-lite", "Hello **world**")
        val (model, body) = ChatModelTag.strip(tagged)
        assertEquals("gemini-3.5-flash-lite", model)
        assertEquals("Hello **world**", body)
        assertEquals("Plain text", ChatModelTag.bodyOnly("Plain text"))
    }

    @Test
    fun resolveGeminiRestModelsNeverPassesAutoOrOpenAiToGemini() {
        assertEquals(
            "gemini-3.8-flash" to "gemini-3.5-flash-lite",
            AutoModelRouter.resolveGeminiRestModels("auto", "auto", preferFlashForTasks = true),
        )
        assertEquals(
            "gemini-3.5-flash-lite" to "gemini-3.8-flash",
            AutoModelRouter.resolveGeminiRestModels("auto", "auto", preferFlashForTasks = false),
        )
        assertEquals(
            "gemini-3.8-flash" to "gemini-3.5-flash-lite",
            AutoModelRouter.resolveGeminiRestModels("gpt-4o", "gpt-4o-mini", preferFlashForTasks = true),
        )
        assertEquals(
            "gemini-3.5-flash-lite" to "gemini-3.5-flash-lite",
            AutoModelRouter.resolveGeminiRestModels("gemini-3.5-flash-lite", "gemini-3.5-flash-lite"),
        )
    }

    @Test
    fun toolDeclarationsParsesCallContactSpeakerphoneFlag() {
        val onSpeaker = com.sarthi.app.gemini.ToolDeclarations.parseAction(
            "call_contact",
            buildJsonObject {
                put("target", "Mom")
                put("speakerphone", true)
            },
        )
        assertEquals(AgentAction.CallContact("Mom", speakerphone = true), onSpeaker)

        val normal = com.sarthi.app.gemini.ToolDeclarations.parseAction(
            "call_contact",
            buildJsonObject { put("target", "Mom") },
        )
        assertEquals(AgentAction.CallContact("Mom", speakerphone = false), normal)
    }

    private fun toolStep(name: String, id: String): GenerateStepResult.Success {
        val args = buildJsonObject { put("id", 1) }
        val raw = buildJsonObject {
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
        }
        return GenerateStepResult.Success(
            text = null,
            functionCalls = listOf(GeminiToolCall(name = name, args = args, id = id)),
            rawModelContent = raw,
        )
    }

    private fun doneStep(summary: String): GenerateStepResult.Success {
        val args = buildJsonObject { put("summary", summary) }
        val raw = buildJsonObject {
            put("role", "model")
            putJsonArray("parts") {
                add(
                    buildJsonObject {
                        putJsonObject("functionCall") {
                            put("id", "done1")
                            put("name", "done")
                            put("args", args)
                        }
                    },
                )
            }
        }
        return GenerateStepResult.Success(
            text = null,
            functionCalls = listOf(GeminiToolCall(name = "done", args = args, id = "done1")),
            rawModelContent = raw,
        )
    }

    private class ScriptedLiteToFlashClient(
        private val responses: MutableList<GenerateStepResult>,
    ) : GeminiPlannerClient {
        val models = mutableListOf<String>()
        override suspend fun generateNextStep(
            apiKey: String,
            model: String,
            systemInstruction: String,
            contents: JsonArray,
            tools: JsonArray,
        ): GenerateStepResult {
            models.add(model)
            return responses.removeAt(0)
        }
    }
}
