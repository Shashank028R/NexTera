package com.sarthi.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.agent.InterruptChecker
import com.sarthi.app.agent.PersistedTask
import com.sarthi.app.agent.SubtaskPlanner
import com.sarthi.app.agent.TaskHistoryEntry
import com.sarthi.app.agent.TaskRunner
import com.sarthi.app.agent.TaskStateStore
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.data.ApiKeyStore
import com.sarthi.app.data.KnowledgeEntry
import com.sarthi.app.data.KnowledgeFormatter
import com.sarthi.app.data.KnowledgeStore
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.gemini.KeyTestResult
import com.sarthi.app.gemini.LiveProtocol
import com.sarthi.app.safety.KillSwitchController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SarthiScreen {
    HOME,
    CHAT,
    TOOLS,
    RESEARCH,
    FILES,
    IMAGES,
    VOICE_STUDIO,
    PDF_EDITOR,
    VIDEO_GENERATION,
    ROUTINES,
    REMINDERS,
    EXTRAS,
    SETTINGS,
    HISTORY,
    ABOUT,
    PROFILE,
    SETUP_GUIDE,
    PRIVACY,
    CUSTOM_INSTRUCTIONS,
}

sealed interface KeyStatusBanner {
    data class Success(val message: String) : KeyStatusBanner
    data class Error(val message: String) : KeyStatusBanner
    data class Info(val message: String) : KeyStatusBanner
}

data class MainUiState(
    val currentScreen: SarthiScreen = SarthiScreen.HOME,
    val hasSavedKey: Boolean = false,
    val apiKeyInput: String = "",
    val isTesting: Boolean = false,
    val statusBanner: KeyStatusBanner? = null,
    val taskInput: String = "",
    val userReplyInput: String = "",
    val plannerModel: String = GeminiRestClient.DEFAULT_PLANNER_MODEL,
    val fallbackModel: String = GeminiRestClient.FALLBACK_PLANNER_MODEL,
    val liveModel: String = LiveProtocol.DEFAULT_LIVE_MODEL,
    val liveVoiceName: String = LiveProtocol.DEFAULT_VOICE_NAME,
    val thinkingLevel: String = GeminiRestClient.DEFAULT_THINKING_LEVEL,
    val taskState: TaskUiState = TaskUiState(),
    val persistedActiveTask: PersistedTask? = null,
    val history: List<TaskHistoryEntry> = emptyList(),
    val knowledgeEntries: List<KnowledgeEntry> = emptyList(),
    val knowledgeKeyInput: String = "",
    val knowledgeValueInput: String = "",
    val latestResultCard: ResultCard? = null,
    val voiceStudioPrefillScript: String = "",
)

data class ModelSettings(
    val plannerModel: String = GeminiRestClient.DEFAULT_PLANNER_MODEL,
    val fallbackModel: String = GeminiRestClient.FALLBACK_PLANNER_MODEL,
    val liveModel: String = LiveProtocol.DEFAULT_LIVE_MODEL,
    val liveVoiceName: String = LiveProtocol.DEFAULT_VOICE_NAME,
    val thinkingLevel: String = GeminiRestClient.DEFAULT_THINKING_LEVEL,
)

class MainViewModel(
    private val apiKeyStore: ApiKeyStore,
    private val geminiRestClient: GeminiRestClient,
    private val taskStateStore: TaskStateStore? = null,
    private val knowledgeStore: KnowledgeStore? = null,
    private val interruptChecker: InterruptChecker? = null,
    private val loadModelConfig: () -> ModelSettings = { ModelSettings() },
    private val saveModelConfig: (ModelSettings) -> Unit = { },
    private val loadCustomInstructions: () -> String = { "" },
    private val fastActionHandler: (suspend (String) -> com.sarthi.app.fastactions.FastActionOutcome)? = null,
    private val routineTriggerResolver: ((String) -> com.sarthi.app.extras.RoutineItem?)? = null,
    private val logEvent: (String) -> Unit = {},
) : ViewModel() {

    private val initialModels = loadModelConfig()
    private val _uiState = MutableStateFlow(
        MainUiState(
            hasSavedKey = apiKeyStore.hasKey(),
            plannerModel = initialModels.plannerModel,
            fallbackModel = initialModels.fallbackModel,
            liveModel = initialModels.liveModel,
            liveVoiceName = initialModels.liveVoiceName,
            thinkingLevel = initialModels.thinkingLevel,
            taskState = TaskUiState(activeModel = initialModels.plannerModel),
            persistedActiveTask = taskStateStore?.loadActiveTask(),
            history = taskStateStore?.loadHistory().orEmpty(),
            knowledgeEntries = knowledgeStore?.loadEntries().orEmpty(),
        ),
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val fallbackKillSwitch = KillSwitchController()
    private var activeTaskJob: Job? = null
    private var pendingUserReply: CompletableDeferred<String?>? = null

    fun openChat() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.CHAT) }
    }

    fun openTools() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.TOOLS) }
    }

    fun openResearch() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.RESEARCH) }
    }

    fun openImages() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.IMAGES) }
    }

    fun openVoiceStudio(prefillScript: String = "") {
        _uiState.update {
            it.copy(
                currentScreen = SarthiScreen.VOICE_STUDIO,
                voiceStudioPrefillScript = prefillScript,
            )
        }
    }

    fun consumeVoiceStudioPrefill() {
        _uiState.update { it.copy(voiceStudioPrefillScript = "") }
    }

    fun openScreenByName(screenName: String, prefillScript: String? = null) {
        val target = SarthiScreen.entries.firstOrNull { it.name == screenName } ?: return
        if (target == SarthiScreen.VOICE_STUDIO) {
            openVoiceStudio(prefillScript.orEmpty())
        } else {
            _uiState.update { it.copy(currentScreen = target) }
        }
    }

    fun openPdfEditor() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.PDF_EDITOR) }
    }

    fun openVideoGeneration() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.VIDEO_GENERATION) }
    }

    fun openRoutines() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.ROUTINES) }
    }

    fun openReminders() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.REMINDERS) }
    }

    fun openExtras() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.EXTRAS) }
    }

    fun openFiles() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.FILES) }
    }

    fun openAbout() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.ABOUT) }
    }

    fun openProfile() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.PROFILE) }
    }

    fun openSetupGuide() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.SETUP_GUIDE) }
    }

    fun openPrivacy() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.PRIVACY) }
    }

    fun openCustomInstructions() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.CUSTOM_INSTRUCTIONS) }
    }

    fun openSettings() {
        _uiState.update {
            it.copy(
                currentScreen = SarthiScreen.SETTINGS,
                knowledgeEntries = knowledgeStore?.loadEntries().orEmpty(),
            )
        }
    }

    fun onKnowledgeKeyChanged(value: String) {
        _uiState.update { it.copy(knowledgeKeyInput = value) }
    }

    fun onKnowledgeValueChanged(value: String) {
        _uiState.update { it.copy(knowledgeValueInput = value) }
    }

    fun addKnowledgeEntry() {
        val store = knowledgeStore ?: return
        val key = _uiState.value.knowledgeKeyInput.trim()
        val value = _uiState.value.knowledgeValueInput.trim()
        if (key.isEmpty() || value.isEmpty()) return
        store.addEntry(key, value, category = "custom")
        _uiState.update {
            it.copy(
                knowledgeEntries = store.loadEntries(),
                knowledgeKeyInput = "",
                knowledgeValueInput = "",
                statusBanner = KeyStatusBanner.Info("Saved to local knowledge base ($key). Restart Voice to apply to active sessions."),
            )
        }
    }

    fun deleteKnowledgeEntry(id: String) {
        val store = knowledgeStore ?: return
        store.deleteEntry(id)
        _uiState.update { it.copy(knowledgeEntries = store.loadEntries()) }
    }

    fun resetKnowledgeDefaults() {
        val store = knowledgeStore ?: return
        val defaults = store.resetDefaults()
        _uiState.update {
            it.copy(
                knowledgeEntries = defaults,
                statusBanner = KeyStatusBanner.Info("Knowledge base reset to default developer profile."),
            )
        }
    }

    fun openHistory() {
        _uiState.update {
            it.copy(
                currentScreen = SarthiScreen.HISTORY,
                history = taskStateStore?.loadHistory().orEmpty(),
            )
        }
    }

    fun clearHistory() {
        taskStateStore?.clearHistory()
        _uiState.update { it.copy(history = emptyList()) }
    }

    fun discardPausedTask() {
        taskStateStore?.saveActiveTask(null)
        _uiState.update {
            it.copy(
                persistedActiveTask = null,
                taskState = if (it.taskState.status == TaskStatus.PAUSED) TaskUiState(activeModel = it.plannerModel) else it.taskState,
            )
        }
    }

    fun resumeTask() {
        val paused = _uiState.value.persistedActiveTask ?: taskStateStore?.loadActiveTask() ?: return
        launchTask(goal = paused.goal, resumeFrom = paused)
    }

    fun refreshPersistedState() {
        val loaded = taskStateStore?.loadActiveTask()
        val isTaskLiveHere = activeTaskJob?.isActive == true
        val normalized = if (!isTaskLiveHere && loaded != null && loaded.status == "RUNNING") {
            loaded.copy(
                status = "PAUSED",
                pauseReason = loaded.pauseReason ?: "Task was interrupted. Tap Resume to continue.",
            ).also { taskStateStore.saveActiveTask(it) }
        } else {
            loaded
        }
        _uiState.update {
            it.copy(
                persistedActiveTask = normalized,
                history = taskStateStore?.loadHistory().orEmpty(),
            )
        }
    }

    fun navigateHome() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.HOME) }
    }

    fun onApiKeyInputChanged(value: String) {
        _uiState.update { it.copy(apiKeyInput = value) }
    }

    fun onTaskInputChanged(value: String) {
        _uiState.update { it.copy(taskInput = value) }
    }

    fun onPlannerModelChanged(value: String) {
        _uiState.update { it.copy(plannerModel = value) }
    }

    fun onFallbackModelChanged(value: String) {
        _uiState.update { it.copy(fallbackModel = value) }
    }

    fun onLiveModelChanged(value: String) {
        _uiState.update { it.copy(liveModel = value) }
    }

    fun onLiveVoiceNameChanged(value: String) {
        _uiState.update { it.copy(liveVoiceName = value) }
    }

    fun onThinkingLevelChanged(value: String) {
        _uiState.update { it.copy(thinkingLevel = value) }
    }

    fun saveModels() {
        val primary = _uiState.value.plannerModel.trim().ifEmpty { GeminiRestClient.DEFAULT_PLANNER_MODEL }
        val fallback = _uiState.value.fallbackModel.trim().ifEmpty { GeminiRestClient.FALLBACK_PLANNER_MODEL }
        val live = _uiState.value.liveModel.trim().ifEmpty { LiveProtocol.DEFAULT_LIVE_MODEL }
        val voice = _uiState.value.liveVoiceName.trim().ifEmpty { LiveProtocol.DEFAULT_VOICE_NAME }
        val thinking = _uiState.value.thinkingLevel.trim().lowercase().takeIf {
            it in setOf("minimal", "low", "medium", "high")
        } ?: GeminiRestClient.DEFAULT_THINKING_LEVEL
        saveModelConfig(ModelSettings(primary, fallback, live, voice, thinking))
        logEvent("Models updated: primary=$primary fallback=$fallback live=$live voice=$voice thinking=$thinking")
        _uiState.update {
            it.copy(
                plannerModel = primary,
                fallbackModel = fallback,
                liveModel = live,
                liveVoiceName = voice,
                thinkingLevel = thinking,
                taskState = if (it.taskState.status == TaskStatus.IDLE) {
                    it.taskState.copy(activeModel = primary)
                } else {
                    it.taskState
                },
                statusBanner = KeyStatusBanner.Info("Model settings saved ($primary • thinking: $thinking • voice: $voice)."),
            )
        }
    }

    fun onUserReplyInputChanged(value: String) {
        _uiState.update { it.copy(userReplyInput = value) }
    }

    fun clearTaskLog() {
        if (_uiState.value.taskState.status == TaskStatus.RUNNING ||
            _uiState.value.taskState.status == TaskStatus.ASKING_USER
        ) {
            return
        }
        _uiState.update { it.copy(taskState = TaskUiState(), userReplyInput = "") }
    }

    fun runTask() {
        launchTask(goal = _uiState.value.taskInput.trim(), resumeFrom = null)
    }

    fun retryGoal(goal: String) {
        val clean = goal.trim()
        if (clean.isEmpty()) return
        _uiState.update { it.copy(taskInput = clean, latestResultCard = null) }
        launchTask(goal = clean, resumeFrom = null)
    }

    fun dismissResultCard() {
        _uiState.update { it.copy(latestResultCard = null) }
    }

    fun describeCurrentScreen() {
        launchTask(goal = "What is on my screen? Take a screenshot if needed and describe it clearly.", resumeFrom = null)
    }

    private fun launchTask(goal: String, resumeFrom: PersistedTask?) {
        if (_uiState.value.taskState.status == TaskStatus.RUNNING ||
            _uiState.value.taskState.status == TaskStatus.ASKING_USER
        ) {
            return
        }

        if (goal.isEmpty()) {
            _uiState.update {
                it.copy(taskState = TaskUiState(status = TaskStatus.ERROR, summary = "Enter a task first."))
            }
            return
        }

        // Whole-command routine trigger check BEFORE Fast Actions / planner (risky steps still require approval).
        val effectiveGoal = if (resumeFrom == null) {
            val matchedRoutine = routineTriggerResolver?.invoke(goal)
            if (matchedRoutine != null) {
                logEvent("Routine trigger matched: ${matchedRoutine.name}")
                matchedRoutine.goal
            } else {
                goal
            }
        } else {
            goal
        }

        // Fast actions layer FIRST (Direct API -> Notification Quick Reply -> Deep Link) with zero planner call.
        if (resumeFrom == null && fastActionHandler != null && com.sarthi.app.fastactions.FastActionParser.parse(effectiveGoal) != null) {
            activeTaskJob?.cancel()
            activeTaskJob = viewModelScope.launch {
                val outcome = fastActionHandler.invoke(effectiveGoal)
                if (outcome.isHandled()) {
                    val (status, modelLabel) = when (outcome) {
                        is com.sarthi.app.fastactions.FastActionOutcome.Executed ->
                            TaskStatus.DONE to "Fast • ${outcome.layer.label} (no model)"
                        is com.sarthi.app.fastactions.FastActionOutcome.Denied,
                        is com.sarthi.app.fastactions.FastActionOutcome.Blocked,
                        -> TaskStatus.STOPPED to "Fast action (safety)"
                        else -> TaskStatus.IDLE to "Fast action"
                    }
                    val finalState = TaskUiState(
                        status = status,
                        activeModel = modelLabel,
                        summary = outcome.displaySummary(),
                    )
                    _uiState.update {
                        it.copy(
                            taskState = finalState,
                            latestResultCard = ResultCardParser.fromTaskState(effectiveGoal, finalState) ?: it.latestResultCard,
                        )
                    }
                    return@launch
                }
            }
            return
        }

        val configuredPrimary = _uiState.value.plannerModel.trim().ifEmpty { GeminiRestClient.DEFAULT_PLANNER_MODEL }
        val configuredFallback = _uiState.value.fallbackModel.trim().ifEmpty { GeminiRestClient.FALLBACK_PLANNER_MODEL }

        // In Auto mode, run simple whole commands locally with ZERO model call (still goes through SafetyGate).
        if (resumeFrom == null && com.sarthi.app.providers.AutoModelRouter.isAuto(configuredPrimary)) {
            val local = com.sarthi.app.providers.AutoModelRouter.matchLocalCommand(effectiveGoal)
            if (local != null) {
                activeTaskJob?.cancel()
                activeTaskJob = viewModelScope.launch {
                    _uiState.update {
                        it.copy(
                            taskState = TaskUiState(
                                status = TaskStatus.RUNNING,
                                activeModel = com.sarthi.app.providers.AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL,
                                summary = "Running local command: ${local.label}",
                            ),
                        )
                    }
                    val res = SarthiAccessibilityService.executeAction(local.action)
                    val (status, summary) = when (res) {
                        is com.sarthi.app.safety.ActionResult.Success -> TaskStatus.DONE to "Done: ${local.label} (no model call)."
                        is com.sarthi.app.safety.ActionResult.Blocked -> TaskStatus.STOPPED to "Blocked by safety gate: ${res.reason}"
                        is com.sarthi.app.safety.ActionResult.Denied -> TaskStatus.STOPPED to "Denied: ${res.reason}"
                        is com.sarthi.app.safety.ActionResult.Cancelled -> TaskStatus.STOPPED to "Cancelled: ${res.reason}"
                        is com.sarthi.app.safety.ActionResult.Error -> TaskStatus.ERROR to res.message
                    }
                    val finalState = TaskUiState(
                        status = status,
                        activeModel = com.sarthi.app.providers.AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL,
                        summary = summary,
                    )
                    _uiState.update {
                        it.copy(
                            taskState = finalState,
                            latestResultCard = ResultCardParser.fromTaskState(goal, finalState) ?: it.latestResultCard,
                        )
                    }
                }
                return
            }
        }

        val apiKey = apiKeyStore.loadKey().orEmpty()
        if (apiKey.isBlank()) {
            _uiState.update {
                it.copy(
                    taskState = TaskUiState(
                        status = TaskStatus.ERROR,
                        summary = "API key is missing. Add it in API Key Settings.",
                    ),
                )
            }
            return
        }

        val primary = if (com.sarthi.app.providers.AutoModelRouter.isAuto(configuredPrimary)) {
            GeminiRestClient.FALLBACK_PLANNER_MODEL // Auto routes planning/tasks to Flash.
        } else {
            configuredPrimary
        }
        val fallback = if (primary == GeminiRestClient.FALLBACK_PLANNER_MODEL) {
            GeminiRestClient.DEFAULT_PLANNER_MODEL
        } else {
            configuredFallback
        }
        val thinking = _uiState.value.thinkingLevel.trim().ifEmpty { GeminiRestClient.DEFAULT_THINKING_LEVEL }
        // Fast "low" thinking for UI action steps; full configured thinking level for subtask planning.
        val stepClient = GeminiRestClient(thinkingLevelOverride = "low")
        val plannerClient = GeminiRestClient(thinkingLevelOverride = thinking)
        val killSwitch = SarthiAccessibilityService.getKillSwitchController() ?: fallbackKillSwitch
        SarthiAccessibilityService.clearUserTouchFlag()

        val planner = SubtaskPlanner(
            geminiClient = plannerClient,
            primaryModel = primary,
            fallbackModel = fallback,
        )
        val attribution = com.sarthi.app.about.AppInfoConstants.formatForSystemPrompt()
        val customInstructions = loadCustomInstructions().trim()
        val userKnowledge = KnowledgeFormatter.formatForPrompt(
            knowledgeStore?.loadEntries().orEmpty(),
        )
        val knowledgeText = buildString {
            append(attribution)
            if (customInstructions.isNotBlank()) {
                append("\n\n")
                append(customInstructions)
            }
            if (userKnowledge.isNotBlank()) {
                append("\n\n")
                append(userKnowledge)
            }
        }
        val runner = TaskRunner(
            geminiClient = stepClient,
            executeAction = { action -> SarthiAccessibilityService.executeAction(action) },
            killSwitch = killSwitch,
            primaryModel = primary,
            fallbackModel = fallback,
            taskStateStore = taskStateStore,
            interruptChecker = interruptChecker,
            subtaskPlanner = planner,
            waitForSettle = { SarthiAccessibilityService.awaitScreenSettle() },
            knowledgeContext = knowledgeText,
            askUserHandler = {
                val deferred = CompletableDeferred<String?>()
                pendingUserReply = deferred
                try {
                    deferred.await()
                } finally {
                    if (pendingUserReply === deferred) pendingUserReply = null
                }
            },
            logEvent = logEvent,
            onStateUpdate = { newState ->
                val resultCard = ResultCardParser.fromTaskState(effectiveGoal, newState)
                _uiState.update {
                    it.copy(
                        taskState = newState,
                        persistedActiveTask = taskStateStore?.loadActiveTask(),
                        history = taskStateStore?.loadHistory().orEmpty(),
                        latestResultCard = resultCard ?: it.latestResultCard,
                    )
                }
            },
        )

        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            killSwitch.registerJob(coroutineContext[Job]!!)
            runner.runTask(apiKey = apiKey, goal = effectiveGoal, resumeFrom = resumeFrom)
            refreshPersistedState()
        }
    }

    fun stopTask() {
        pendingUserReply?.complete(null)
        pendingUserReply = null
        SarthiAccessibilityService.triggerKillSwitch()
        fallbackKillSwitch.triggerStop()
        activeTaskJob?.cancel()
        activeTaskJob = null
    }

    fun submitUserReply() {
        val reply = _uiState.value.userReplyInput.trim()
        if (reply.isEmpty()) return
        _uiState.update { it.copy(userReplyInput = "") }
        pendingUserReply?.complete(reply)
    }

    fun saveApiKey() {
        val candidate = _uiState.value.apiKeyInput.trim()
        if (candidate.isEmpty()) {
            _uiState.update {
                it.copy(statusBanner = KeyStatusBanner.Error("Enter an API key before saving."))
            }
            return
        }
        runCatching {
            apiKeyStore.saveKey(candidate)
        }.onSuccess {
            logEvent("API key saved (encrypted)")
            _uiState.update {
                it.copy(
                    hasSavedKey = true,
                    apiKeyInput = "",
                    statusBanner = KeyStatusBanner.Info(
                        "API key saved locally (encrypted with Android Keystore AES-256-GCM).",
                    ),
                )
            }
        }.onFailure { error ->
            logEvent("API key save failed: ${error.javaClass.simpleName}")
            _uiState.update {
                it.copy(
                    statusBanner = KeyStatusBanner.Error(
                        "Could not save API key: ${error.message ?: error.javaClass.simpleName}",
                    ),
                )
            }
        }
    }

    fun clearApiKey() {
        apiKeyStore.clearKey()
        logEvent("API key cleared")
        _uiState.update {
            it.copy(
                hasSavedKey = false,
                apiKeyInput = "",
                statusBanner = KeyStatusBanner.Info("Saved API key cleared."),
            )
        }
    }

    fun testApiKey() {
        if (_uiState.value.isTesting) return

        val typedKey = _uiState.value.apiKeyInput.trim()
        val keyToTest = if (typedKey.isNotEmpty()) {
            typedKey
        } else {
            apiKeyStore.loadKey().orEmpty()
        }

        if (keyToTest.isEmpty()) {
            _uiState.update {
                it.copy(
                    statusBanner = KeyStatusBanner.Error(
                        "No API key entered or saved. Paste your Gemini API key above first.",
                    ),
                )
            }
            return
        }

        val sourceLabel = if (typedKey.isNotEmpty()) "entered key" else "saved encrypted key"
        _uiState.update {
            it.copy(
                isTesting = true,
                statusBanner = KeyStatusBanner.Info("Testing $sourceLabel with Gemini API…"),
            )
        }

        viewModelScope.launch {
            when (val result = geminiRestClient.testApiKey(keyToTest)) {
                is KeyTestResult.Success -> {
                    logEvent("Key test passed ($sourceLabel)")
                    _uiState.update {
                        it.copy(
                            isTesting = false,
                            statusBanner = KeyStatusBanner.Success(result.message),
                        )
                    }
                }

                is KeyTestResult.Failure -> {
                    logEvent("Key test failed ($sourceLabel, http=${result.httpCode ?: "network"})")
                    _uiState.update {
                        it.copy(
                            isTesting = false,
                            statusBanner = KeyStatusBanner.Error(result.message),
                        )
                    }
                }
            }
        }
    }

    class Factory(
        private val apiKeyStore: ApiKeyStore,
        private val geminiRestClient: GeminiRestClient,
        private val taskStateStore: TaskStateStore,
        private val knowledgeStore: KnowledgeStore,
        private val interruptChecker: InterruptChecker,
        private val loadModelConfig: () -> ModelSettings,
        private val saveModelConfig: (ModelSettings) -> Unit,
        private val loadCustomInstructions: () -> String = { "" },
        private val fastActionHandler: (suspend (String) -> com.sarthi.app.fastactions.FastActionOutcome)? = null,
        private val routineTriggerResolver: ((String) -> com.sarthi.app.extras.RoutineItem?)? = null,
        private val logEvent: (String) -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(
                apiKeyStore = apiKeyStore,
                geminiRestClient = geminiRestClient,
                taskStateStore = taskStateStore,
                knowledgeStore = knowledgeStore,
                interruptChecker = interruptChecker,
                loadModelConfig = loadModelConfig,
                saveModelConfig = saveModelConfig,
                loadCustomInstructions = loadCustomInstructions,
                fastActionHandler = fastActionHandler,
                routineTriggerResolver = routineTriggerResolver,
                logEvent = logEvent,
            ) as T
        }
    }
}
