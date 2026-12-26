package com.sarthi.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.agent.TaskRunner
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState
import com.sarthi.app.data.ApiKeyStore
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
    SETTINGS,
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
    val taskState: TaskUiState = TaskUiState(),
)

data class ModelSettings(
    val plannerModel: String = GeminiRestClient.DEFAULT_PLANNER_MODEL,
    val fallbackModel: String = GeminiRestClient.FALLBACK_PLANNER_MODEL,
    val liveModel: String = LiveProtocol.DEFAULT_LIVE_MODEL,
    val liveVoiceName: String = LiveProtocol.DEFAULT_VOICE_NAME,
)

class MainViewModel(
    private val apiKeyStore: ApiKeyStore,
    private val geminiRestClient: GeminiRestClient,
    private val loadModelConfig: () -> ModelSettings = { ModelSettings() },
    private val saveModelConfig: (ModelSettings) -> Unit = { },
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
            taskState = TaskUiState(activeModel = initialModels.plannerModel),
        ),
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val fallbackKillSwitch = KillSwitchController()
    private var activeTaskJob: Job? = null
    private var pendingUserReply: CompletableDeferred<String?>? = null

    fun openSettings() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.SETTINGS) }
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

    fun saveModels() {
        val primary = _uiState.value.plannerModel.trim().ifEmpty { GeminiRestClient.DEFAULT_PLANNER_MODEL }
        val fallback = _uiState.value.fallbackModel.trim().ifEmpty { GeminiRestClient.FALLBACK_PLANNER_MODEL }
        val live = _uiState.value.liveModel.trim().ifEmpty { LiveProtocol.DEFAULT_LIVE_MODEL }
        val voice = _uiState.value.liveVoiceName.trim().ifEmpty { LiveProtocol.DEFAULT_VOICE_NAME }
        saveModelConfig(ModelSettings(primary, fallback, live, voice))
        logEvent("Models updated: primary=$primary fallback=$fallback live=$live voice=$voice")
        _uiState.update {
            it.copy(
                plannerModel = primary,
                fallbackModel = fallback,
                liveModel = live,
                liveVoiceName = voice,
                taskState = if (it.taskState.status == TaskStatus.IDLE) {
                    it.taskState.copy(activeModel = primary)
                } else {
                    it.taskState
                },
                statusBanner = KeyStatusBanner.Info("Model settings saved ($primary / $fallback / $live • voice: $voice)."),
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
        if (_uiState.value.taskState.status == TaskStatus.RUNNING ||
            _uiState.value.taskState.status == TaskStatus.ASKING_USER
        ) {
            return
        }

        val goal = _uiState.value.taskInput.trim()
        if (goal.isEmpty()) {
            _uiState.update {
                it.copy(taskState = TaskUiState(status = TaskStatus.ERROR, summary = "Enter a task first."))
            }
            return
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

        val primary = _uiState.value.plannerModel.trim().ifEmpty { GeminiRestClient.DEFAULT_PLANNER_MODEL }
        val fallback = _uiState.value.fallbackModel.trim().ifEmpty { GeminiRestClient.FALLBACK_PLANNER_MODEL }
        val killSwitch = SarthiAccessibilityService.getKillSwitchController() ?: fallbackKillSwitch
        val runner = TaskRunner(
            geminiClient = geminiRestClient,
            executeAction = { action -> SarthiAccessibilityService.executeAction(action) },
            killSwitch = killSwitch,
            primaryModel = primary,
            fallbackModel = fallback,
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
                _uiState.update { it.copy(taskState = newState) }
            },
        )

        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            killSwitch.registerJob(coroutineContext[Job]!!)
            runner.runTask(apiKey = apiKey, goal = goal)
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
        private val loadModelConfig: () -> ModelSettings,
        private val saveModelConfig: (ModelSettings) -> Unit,
        private val logEvent: (String) -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(
                apiKeyStore = apiKeyStore,
                geminiRestClient = geminiRestClient,
                loadModelConfig = loadModelConfig,
                saveModelConfig = saveModelConfig,
                logEvent = logEvent,
            ) as T
        }
    }
}
