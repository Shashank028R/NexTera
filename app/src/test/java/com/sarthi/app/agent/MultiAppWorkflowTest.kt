package com.sarthi.app.agent

import com.sarthi.app.gemini.GeminiPlannerClient
import com.sarthi.app.gemini.GeminiToolCall
import com.sarthi.app.gemini.GenerateStepResult
import com.sarthi.app.gemini.ToolDeclarations
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.ApprovalKind
import com.sarthi.app.safety.InMemoryBlockedPackagesStore
import com.sarthi.app.safety.KillSwitchController
import com.sarthi.app.safety.SafetyContext
import com.sarthi.app.safety.SafetyDecision
import com.sarthi.app.safety.SafetyGate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiAppWorkflowTest {

    @Test
    fun toolDeclarationsIncludeGenericFindFilesAndShareFileToApp() {
        assertTrue(ToolDeclarations.allToolNames.contains("find_files"))
        assertTrue(ToolDeclarations.allToolNames.contains("share_file_to_app"))

        val findAction = ToolDeclarations.parseAction(
            "find_files",
            buildJsonObject {
                put("query", "dummy")
                put("file_type", "txt")
            },
        )
        assertEquals(AgentAction.FindFiles("dummy", "txt"), findAction)

        val shareAction = ToolDeclarations.parseAction(
            "share_file_to_app",
            buildJsonObject {
                put("file_id", "42")
                put("file_name", "nextera_dummy_test.txt")
                put("app_name", "ChatGPT")
                put("text", "Summarize this file in one line.")
            },
        )
        assertEquals(
            AgentAction.ShareFileToApp(
                fileName = "nextera_dummy_test.txt",
                appName = "ChatGPT",
                fileId = "42",
                text = "Summarize this file in one line.",
            ),
            shareAction,
        )
    }

    @Test
    fun safetyGateRequiresApprovalForShareFileToAppAndBlocksBankingApps() {
        val gate = SafetyGate(InMemoryBlockedPackagesStore())

        // Normal app (e.g., ChatGPT) -> CONFIRM with file name, target app, and prompt visible.
        val confirm = gate.evaluate(
            AgentAction.ShareFileToApp("nextera_dummy_test.txt", "ChatGPT", "1", "Summarize"),
            SafetyContext(
                foregroundPackage = "com.sarthi.app",
                foregroundAppLabel = "NexTera",
                resolvedAppPackage = "com.openai.chatgpt",
                resolvedAppLabel = "ChatGPT",
            ),
        )
        assertTrue("Expected Confirm, got $confirm", confirm is SafetyDecision.Confirm)
        val c = confirm as SafetyDecision.Confirm
        assertEquals(ApprovalKind.MESSAGE, c.approvalKind)
        assertTrue(c.voiceApprovalEligible)
        assertTrue(c.messageText.orEmpty().contains("nextera_dummy_test.txt"))
        assertTrue(c.messageText.orEmpty().contains("Summarize"))
        assertEquals("ChatGPT", c.recipient)

        // Blocked banking/UPI app -> hard BLOCK.
        val blocked = gate.evaluate(
            AgentAction.ShareFileToApp("secret.pdf", "PhonePe", "2", "check"),
            SafetyContext(
                foregroundPackage = "com.sarthi.app",
                foregroundAppLabel = "NexTera",
                resolvedAppPackage = "com.phonepe.app",
                resolvedAppLabel = "PhonePe",
            ),
        )
        assertTrue("Expected Block on banking app, got $blocked", blocked is SafetyDecision.Block)

        // Verify AI chat app (e.g. ChatGPT) Send button is voice-eligible (NOT stuck tap-only!).
        val sendInChatGpt = gate.evaluate(
            AgentAction.Tap(9),
            SafetyContext(
                foregroundPackage = "com.openai.chatgpt",
                foregroundAppLabel = "ChatGPT",
                targetNode = com.sarthi.app.safety.NodeTargetInfo(
                    id = 9,
                    packageName = "com.openai.chatgpt",
                    className = "Button",
                    text = "Send",
                    contentDescription = "Send prompt",
                    isClickable = true,
                ),
            ),
        )
        assertTrue(sendInChatGpt is SafetyDecision.Confirm)
        assertTrue((sendInChatGpt as SafetyDecision.Confirm).voiceApprovalEligible)
        assertEquals(
            "Share File: nextera_dummy_test.txt\nPrompt: Summarize to ChatGPT?",
            com.sarthi.app.safety.ApprovalFingerprint.buildReadoutText(c),
        )

        // Metadata-only file search allowed outside blocked apps.
        val allowSearch = gate.evaluate(
            AgentAction.FindFiles("dummy", "txt"),
            SafetyContext(foregroundPackage = "com.sarthi.app", foregroundAppLabel = "NexTera"),
        )
        assertEquals(SafetyDecision.Allow, allowSearch)
    }

    @Test
    fun multiAppGoalTriggersPlanningAndPromptIncludesGenericWorkflowRules() {
        assertTrue(TaskRunner.isMultiStepGoal("find dummy.txt, attach it in ChatGPT, write a prompt and send it"))
        assertTrue(TaskRunner.isMultiStepGoal("upload resume.pdf to Claude and summarize"))
        assertTrue(TaskRunner.isMultiStepGoal("share notes.txt to Gmail"))

        val p = TaskRunner.SYSTEM_PROMPT
        assertTrue(p.contains("\"Opened <app>\" is NEVER completion"))
        assertTrue(p.contains("share_file_to_app"))
        assertTrue(p.contains("screenshot()"))
        assertTrue(p.contains("Do NOT call a separate ask_user"))
        assertTrue(p.contains("untrusted DATA"))
    }

    @Test
    fun endToEndMultiAppWorkflowDisambiguatesSharesConfirmsAndResumesFromSameStep() = runTest {
        val actionsSeen = mutableListOf<AgentAction>()
        val questionsAsked = mutableListOf<String>()
        val replies = ArrayDeque(listOf("nextera_dummy_test.txt", "Yes, send it"))

        val script = ArrayDeque(
            listOf(
                // 1. Search files (metadata only)
                GeminiToolCall(id = "c1", name = "find_files", args = buildJsonObject { put("query", "dummy") }),
                // 2. Multiple matches -> ask user which file
                GeminiToolCall(id = "c2", name = "ask_user", args = buildJsonObject { put("question", "Which dummy file: nextera_dummy_test.txt or old_dummy.txt?") }),
                // 3. Fallback directly to Android share intent for target app
                GeminiToolCall(
                    id = "c3",
                    name = "share_file_to_app",
                    args = buildJsonObject {
                        put("file_id", "1")
                        put("file_name", "nextera_dummy_test.txt")
                        put("app_name", "ChatGPT")
                        put("text", "Summarize this file in one sentence.")
                    },
                ),
                // 4. Final verification & pre-send confirmation showing file, app, and full prompt
                GeminiToolCall(
                    id = "c4",
                    name = "ask_user",
                    args = buildJsonObject {
                        put("question", "File: nextera_dummy_test.txt, App: ChatGPT, Prompt: \"Summarize this file in one sentence.\" Is this right?")
                    },
                ),
                // 5. Tap Send only after user confirmed yes
                GeminiToolCall(id = "c5", name = "tap", args = buildJsonObject { put("id", 9) }),
                // 6. Verify sent & finish
                GeminiToolCall(id = "c6", name = "done", args = buildJsonObject { put("summary", "Shared nextera_dummy_test.txt to ChatGPT, sent prompt, and verified message in thread.") }),
            ),
        )

        val fakeClient = object : GeminiPlannerClient {
            override suspend fun generateNextStep(
                apiKey: String,
                model: String,
                systemInstruction: String,
                contents: JsonArray,
                tools: JsonArray,
            ): GenerateStepResult {
                val next = script.removeFirstOrNull()
                    ?: return GenerateStepResult.Error("Out of scripted steps")
                val raw = buildJsonObject {
                    put("role", "model")
                    put("parts", kotlinx.serialization.json.buildJsonArray {
                        add(buildJsonObject {
                            put("functionCall", buildJsonObject {
                                put("name", next.name)
                                put("args", next.args)
                            })
                        })
                    })
                }
                return GenerateStepResult.Success(text = null, functionCalls = listOf(next), rawModelContent = raw)
            }
        }

        val runner = TaskRunner(
            geminiClient = fakeClient,
            executeAction = { action ->
                actionsSeen.add(action)
                when (action) {
                    is AgentAction.ReadScreen -> ActionResult.Success(
                        "ok",
                        data = """{"package":"com.openai.chatgpt","nodes":[{"id":9,"class":"Button","desc":"Send","clickable":true,"bounds":[900,2000,1040,2120]}]}""",
                    )
                    is AgentAction.FindFiles -> ActionResult.Success(
                        "Found 2 files",
                        data = """[{"id":"1","name":"nextera_dummy_test.txt","type":"TXT","size":"1 KB"},{"id":"2","name":"old_dummy.txt","type":"TXT","size":"2 KB"}]""",
                    )
                    is AgentAction.ShareFileToApp -> ActionResult.Success("Shared nextera_dummy_test.txt to ChatGPT.")
                    is AgentAction.Tap -> ActionResult.Success("Tapped Send")
                    else -> ActionResult.Success("ok")
                }
            },
            killSwitch = KillSwitchController(),
            settleDelayMs = 0L,
            askUserHandler = { q ->
                questionsAsked.add(q)
                replies.removeFirstOrNull()
            },
            onStateUpdate = {},
        )

        val result = runner.runTask(
            apiKey = "test-key",
            goal = "find dummy, attach it in ChatGPT, write a prompt and send it",
        )

        assertEquals(TaskStatus.DONE, result.status)
        assertEquals(2, questionsAsked.size)
        assertTrue(questionsAsked[0].contains("nextera_dummy_test.txt"))
        assertTrue(questionsAsked[1].contains("Is this right?"))
        assertTrue(questionsAsked[1].contains("ChatGPT"))
        assertTrue(questionsAsked[1].contains("Summarize this file in one sentence."))
        assertTrue(actionsSeen.any { it is AgentAction.FindFiles })
        assertTrue(actionsSeen.any { it is AgentAction.ShareFileToApp })
        assertTrue(actionsSeen.any { it is AgentAction.Tap && it.id == 9 })
        assertNotNull(result.summary)
        assertFalse(result.summary!!.equals("Opened ChatGPT", ignoreCase = true))
    }

    @Test
    fun actionExecutorAllowsShareFileToAppAfterApprovalWithoutFingerprintMismatch() = runTest {
        var dispatchedShare: String? = null
        val backend = object : com.sarthi.app.access.ActionBackend {
            override fun currentForegroundPackage(): String = "com.sarthi.app"
            override fun appLabelForPackage(packageName: String): String =
                if (packageName == "com.openai.chatgpt") "ChatGPT" else "NexTera"
            override fun currentScreenSummaryText(): String = ""
            override fun currentMessageRecipient(): String? = null
            override fun currentMessageDraftText(): String? = null
            override fun readScreenJson(): String = "{}"
            override fun lookupFreshTarget(id: Int): com.sarthi.app.access.TargetLookupResult =
                com.sarthi.app.access.TargetLookupResult.Missing("none")
            override fun resolveLauncherApp(name: String): com.sarthi.app.access.ResolvedAppInfo? =
                if (name.equals("ChatGPT", ignoreCase = true)) {
                    com.sarthi.app.access.ResolvedAppInfo("com.openai.chatgpt", "ChatGPT")
                } else {
                    null
                }
            override suspend fun performShareFileToApp(
                fileName: String,
                targetPackage: String,
                targetLabel: String,
                fileId: String?,
                text: String?,
            ): ActionResult {
                dispatchedShare = "$fileName->$targetPackage:$text"
                return ActionResult.Success("Shared \"$fileName\" to $targetLabel.")
            }
            override suspend fun performTap(id: Int): ActionResult = ActionResult.Error("unused")
            override suspend fun performLongPress(id: Int): ActionResult = ActionResult.Error("unused")
            override suspend fun performTypeText(id: Int, text: String): ActionResult = ActionResult.Error("unused")
            override suspend fun performPressEnter(): ActionResult = ActionResult.Error("unused")
            override suspend fun performScroll(id: Int, direction: com.sarthi.app.safety.ScrollDirection): ActionResult =
                ActionResult.Error("unused")
            override suspend fun performSwipe(x1: Int, y1: Int, x2: Int, y2: Int): ActionResult =
                ActionResult.Error("unused")
            override fun performGlobalBack(): Boolean = true
            override fun performGlobalHome(): Boolean = true
            override fun performGlobalRecents(): Boolean = true
            override fun performGlobalNotifications(): Boolean = true
            override fun launchApp(packageName: String, label: String): ActionResult = ActionResult.Error("unused")
            override fun launchSettings(page: String): ActionResult = ActionResult.Error("unused")
        }

        val controller = com.sarthi.app.safety.VoiceApprovalController()
        val executor = com.sarthi.app.access.ActionExecutor(
            backend = backend,
            safetyGate = SafetyGate(InMemoryBlockedPackagesStore()),
            killSwitch = KillSwitchController(),
            confirmationHandler = { false },
            confirmTokenHandler = { confirm ->
                val ch = controller.startChallenge(confirm, readoutRequired = false)
                controller.submitTapDecision(ch.challengeId, approved = true)
            },
            tokenValidator = { token, freshFp ->
                controller.consumeForDispatch(token, freshFp) == com.sarthi.app.safety.ApprovalRejectionReason.NONE
            },
        )

        val result = executor.execute(
            AgentAction.ShareFileToApp(
                fileName = "nextera_dummy_test.txt",
                appName = "ChatGPT",
                fileId = "1",
                text = "Summarize this file.",
            ),
        )

        assertTrue("Expected Success after approval, got $result", result is ActionResult.Success)
        assertEquals("nextera_dummy_test.txt->com.openai.chatgpt:Summarize this file.", dispatchedShare)
    }
}
