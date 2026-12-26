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
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private class QueueGeminiClient(
    private val responses: MutableList<GenerateStepResult>,
) : GeminiPlannerClient {
    val receivedPrompts = mutableListOf<String>()

    override suspend fun generateNextStep(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JsonArray,
        tools: JsonArray,
    ): GenerateStepResult {
        receivedPrompts.add(contents.toString())
        return if (responses.isNotEmpty()) {
            responses.removeAt(0)
        } else {
            GenerateStepResult.Error("No more scripted responses")
        }
    }
}

class LongTaskTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private fun fc(name: String, args: JsonObject, id: String = "c1") = GenerateStepResult.Success(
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

    @Test
    fun fileTaskStateStorePersistsAcrossRecreationAndCapsHistory() {
        val file = tempDir.newFile("state.json")
        val store = FileTaskStateStore(file)

        val task = PersistedTask(
            id = "t1",
            goal = "Install VLC",
            subtasks = listOf(SubtaskItem(1, "Open Play Store", "Play Store visible", SubtaskStatus.DONE, "Opened")),
            currentSubtaskIndex = 0,
            currentStep = 3,
            executedRiskyKeys = setOf("tap:17@com.android.vending"),
            pauseReason = "Screen locked",
        )
        store.saveActiveTask(task)

        val reloaded = FileTaskStateStore(file)
        val loadedTask = reloaded.loadActiveTask()
        assertNotNull(loadedTask)
        assertEquals("Install VLC", loadedTask!!.goal)
        assertEquals(setOf("tap:17@com.android.vending"), loadedTask.executedRiskyKeys)

        reloaded.saveActiveTask(null)
        assertNull(FileTaskStateStore(file).loadActiveTask())

        repeat(25) { i ->
            reloaded.recordHistory(
                TaskHistoryEntry("h$i", "Goal $i", "DONE", "Ok", 2, 1, 1, i.toLong()),
            )
        }
        assertEquals(FileTaskStateStore.MAX_HISTORY_ENTRIES, FileTaskStateStore(file).loadHistory().size)
    }

    @Test
    fun subtaskPlannerParsesPlanAndFallsBackOnError() = runTest {
        val planClient = QueueGeminiClient(
            mutableListOf(
                fc(
                    "submit_plan",
                    buildJsonObject {
                        putJsonArray("subtasks") {
                            add(buildJsonObject { put("title", "Open Play Store"); put("successCheck", "Play Store open") })
                            add(buildJsonObject { put("title", "Install VLC"); put("successCheck", "Open button visible") })
                        }
                    },
                ),
            ),
        )
        val subtasks = SubtaskPlanner(planClient).plan("k", "Install VLC")
        assertEquals(2, subtasks.size)
        assertEquals("Open Play Store", subtasks[0].title)
        assertEquals("Open button visible", subtasks[1].successCheck)

        val failingClient = QueueGeminiClient(mutableListOf(GenerateStepResult.Error("bad")))
        val fallback = SubtaskPlanner(failingClient).plan("k", "Install VLC")
        assertEquals(1, fallback.size)
        assertEquals("Install VLC", fallback[0].title)
    }

    @Test
    fun promptFormatterSummarizesFinishedSubtasksCompactly() {
        val task = PersistedTask(
            id = "t1",
            goal = "Install VLC and open it",
            subtasks = listOf(
                SubtaskItem(1, "Open Play Store", "Play Store visible", SubtaskStatus.DONE, "Opened"),
                SubtaskItem(2, "Search VLC", "VLC visible", SubtaskStatus.IN_PROGRESS),
                SubtaskItem(3, "Go home", "Home screen", SubtaskStatus.PENDING),
            ),
            currentSubtaskIndex = 1,
            executedRiskyKeys = setOf("tap:17@com.android.vending"),
        )
        val summary = SubtaskPromptFormatter.formatPlanSummary(task)
        assertTrue(summary.contains("Completed subtasks: 1. Open Play Store (Opened)"))
        assertTrue(summary.contains("Current subtask [2/3]: Search VLC"))
        assertTrue(summary.contains("DO NOT repeat"))
    }

    @Test
    fun pausesOnInterruptAndResumesWithoutRepeatingRiskyAction() = runTest {
        val store = InMemoryTaskStateStore()
        var interruptReason: String? = "Screen is locked. Unlock your phone and tap Resume."
        val executed = mutableListOf<AgentAction>()

        val interruptChecker = object : InterruptChecker {
            override fun checkInterruptReason(foregroundPackage: String): String? = interruptReason
            override fun isNetworkConnected(): Boolean = true
        }

        // First run pauses immediately on lock screen before calling Gemini.
        val runner1 = TaskRunner(
            geminiClient = QueueGeminiClient(mutableListOf()),
            executeAction = { ActionResult.Success("ok", data = """{"package":"com.android.vending","nodes":[]}""") },
            killSwitch = KillSwitchController(),
            taskStateStore = store,
            interruptChecker = interruptChecker,
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )
        val pausedState = runner1.runTask("k", "Install VLC")
        assertEquals(TaskStatus.PAUSED, pausedState.status)
        assertNotNull(store.loadActiveTask())

        // Resume with a previously executed risky action recorded.
        interruptReason = null
        val saved = store.loadActiveTask()!!.copy(
            executedRiskyKeys = setOf("tap:17@com.android.vending"),
        )
        val resumeClient = QueueGeminiClient(
            mutableListOf(
                fc("tap", buildJsonObject { put("id", 17) }, id = "r1"),
                fc("done", buildJsonObject { put("summary", "Already tapped, finished") }, id = "r2"),
            ),
        )
        val runner2 = TaskRunner(
            geminiClient = resumeClient,
            executeAction = { action ->
                executed.add(action)
                ActionResult.Success("ok", data = """{"package":"com.android.vending","nodes":[]}""")
            },
            killSwitch = KillSwitchController(),
            taskStateStore = store,
            interruptChecker = interruptChecker,
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )
        val resumedState = runner2.runTask("k", "Install VLC", resumeFrom = saved)
        assertEquals(TaskStatus.DONE, resumedState.status)
        assertTrue("Risky tap #17 must NOT be repeated after resume", executed.none { it is AgentAction.Tap && it.id == 17 })
        assertNull(store.loadActiveTask())
        assertEquals(1, store.loadHistory().size)
    }

    @Test
    fun pausesCleanlyWhenInternetDropsMidTask() = runTest {
        val store = InMemoryTaskStateStore()
        val checker = object : InterruptChecker {
            override fun checkInterruptReason(foregroundPackage: String): String? = null
            override fun isNetworkConnected(): Boolean = false
        }
        val runner = TaskRunner(
            geminiClient = QueueGeminiClient(mutableListOf()),
            executeAction = { ActionResult.Success("ok", data = """{"package":"com.android.vending","nodes":[]}""") },
            killSwitch = KillSwitchController(),
            taskStateStore = store,
            interruptChecker = checker,
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("k", "Install VLC")
        assertEquals(TaskStatus.PAUSED, state.status)
        assertTrue(state.pauseReason.orEmpty().contains("No internet", ignoreCase = true))
        assertNotNull(store.loadActiveTask())
    }

    @Test
    fun recoveryLadderRunsScrollThenBackBeforeReplan() = runTest {
        val store = InMemoryTaskStateStore()
        val actions = mutableListOf<AgentAction>()
        val client = QueueGeminiClient(
            mutableListOf(
                fc("tap", buildJsonObject { put("id", 2) }, id = "a1"),
                fc("tap", buildJsonObject { put("id", 2) }, id = "a2"),
                fc("tap", buildJsonObject { put("id", 2) }, id = "a3"), // triggers recovery 1 (scroll)
                fc("done", buildJsonObject { put("summary", "Recovered") }, id = "a4"),
            ),
        )
        val runner = TaskRunner(
            geminiClient = client,
            executeAction = { action ->
                actions.add(action)
                if (action is AgentAction.ReadScreen) {
                    ActionResult.Success(
                        "ok",
                        data = """{"package":"com.android.vending","nodes":[{"id":1,"scrollable":true},{"id":2}]}""",
                    )
                } else {
                    ActionResult.Success("ok")
                }
            },
            killSwitch = KillSwitchController(),
            taskStateStore = store,
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("k", "Find VLC")
        assertEquals(TaskStatus.DONE, state.status)
        assertTrue(actions.any { it is AgentAction.Scroll && it.id == 1 })
    }

    @Test
    fun pausesBeforeExecutingActionIfInterruptedDuringModelCall() = runTest {
        val store = InMemoryTaskStateStore()
        var callCount = 0
        var interrupted = false
        val executed = mutableListOf<AgentAction>()

        val checker = object : InterruptChecker {
            override fun checkInterruptReason(foregroundPackage: String): String? =
                if (interrupted) "Screen was locked during step." else null
            override fun isNetworkConnected(): Boolean = true
        }
        val interruptingClient = object : GeminiPlannerClient {
            override suspend fun generateNextStep(
                apiKey: String,
                model: String,
                systemInstruction: String,
                contents: JsonArray,
                tools: JsonArray,
            ): GenerateStepResult {
                callCount++
                interrupted = true // Simulate screen lock happening mid-API-call.
                return fc("tap", buildJsonObject { put("id", 5) })
            }
        }
        val runner = TaskRunner(
            geminiClient = interruptingClient,
            executeAction = { action ->
                if (action !is AgentAction.ReadScreen) executed.add(action)
                ActionResult.Success("ok", data = """{"package":"com.android.vending","nodes":[{"id":5}]}""")
            },
            killSwitch = KillSwitchController(),
            taskStateStore = store,
            interruptChecker = checker,
            settleDelayMs = 0L,
            askUserHandler = { null },
            onStateUpdate = {},
        )

        val state = runner.runTask("k", "Install VLC")
        assertEquals(TaskStatus.PAUSED, state.status)
        assertEquals(1, callCount)
        assertTrue("Action must NOT execute after interrupt fired during API call", executed.isEmpty())
    }

    @Test
    fun detectsMultiStepGoalsToSkipPlannerLatencyOnSimpleCommands() {
        assertTrue(TaskRunner.isMultiStepGoal("install VLC, open it, and go home"))
        assertTrue(TaskRunner.isMultiStepGoal("Play Store kholo aur VLC install karo"))
        assertTrue(TaskRunner.isMultiStepGoal("search Play Store for VLC then open it"))
        assertTrue(!TaskRunner.isMultiStepGoal("open YouTube"))
        assertTrue(!TaskRunner.isMultiStepGoal("turn on dark theme"))
    }
}
