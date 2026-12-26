package com.sarthi.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.agent.AndroidInterruptChecker
import com.sarthi.app.agent.FileTaskStateStore
import com.sarthi.app.data.EncryptedApiKeyStore
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.gemini.LiveProtocol
import com.sarthi.app.ui.HistoryScreen
import com.sarthi.app.ui.HomeScreen
import com.sarthi.app.ui.MainViewModel
import com.sarthi.app.ui.ModelSettings
import com.sarthi.app.ui.SarthiScreen
import com.sarthi.app.ui.SarthiTheme
import com.sarthi.app.ui.SettingsScreen
import com.sarthi.app.voice.VoiceForegroundService
import com.sarthi.app.voice.VoiceSessionManager

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val modelPrefs = applicationContext.getSharedPreferences("nextera_model_prefs", MODE_PRIVATE)
        val taskStore = FileTaskStateStore.create(applicationContext)
        val interruptChecker = AndroidInterruptChecker(
            context = applicationContext,
            userTouchedFlag = { SarthiAccessibilityService.consumeUserTouchFlag() },
        )
        MainViewModel.Factory(
            apiKeyStore = EncryptedApiKeyStore.create(applicationContext),
            geminiRestClient = GeminiRestClient(),
            taskStateStore = taskStore,
            interruptChecker = interruptChecker,
            loadModelConfig = {
                ModelSettings(
                    plannerModel = modelPrefs.getString("planner_model", GeminiRestClient.DEFAULT_PLANNER_MODEL)
                        ?: GeminiRestClient.DEFAULT_PLANNER_MODEL,
                    fallbackModel = modelPrefs.getString("fallback_model", GeminiRestClient.FALLBACK_PLANNER_MODEL)
                        ?: GeminiRestClient.FALLBACK_PLANNER_MODEL,
                    liveModel = modelPrefs.getString("live_model", LiveProtocol.DEFAULT_LIVE_MODEL)
                        ?: LiveProtocol.DEFAULT_LIVE_MODEL,
                    liveVoiceName = modelPrefs.getString("live_voice_name", LiveProtocol.DEFAULT_VOICE_NAME)
                        ?: LiveProtocol.DEFAULT_VOICE_NAME,
                )
            },
            saveModelConfig = { settings ->
                modelPrefs.edit()
                    .putString("planner_model", settings.plannerModel)
                    .putString("fallback_model", settings.fallbackModel)
                    .putString("live_model", settings.liveModel)
                    .putString("live_voice_name", settings.liveVoiceName)
                    .apply()
            },
            logEvent = { message -> Log.i(TAG, message) },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Log.i(TAG, "MainActivity started")

        setContent {
            SarthiTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val voiceState by VoiceSessionManager.uiState.collectAsStateWithLifecycle()
                val serviceConnected by SarthiAccessibilityService.isConnected.collectAsStateWithLifecycle()
                var enabledInSettings by remember {
                    mutableStateOf(SarthiAccessibilityService.isEnabledInSettings(this))
                }
                var notificationsGranted by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) == PackageManager.PERMISSION_GRANTED,
                    )
                }
                val notificationLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    notificationsGranted = granted
                    if (granted) {
                        SarthiAccessibilityService.refreshOverlayNotification()
                    }
                }
                val voicePermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { permissions ->
                    val micGranted = permissions[Manifest.permission.RECORD_AUDIO] == true ||
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (permissions[Manifest.permission.POST_NOTIFICATIONS] == true) {
                        notificationsGranted = true
                        SarthiAccessibilityService.refreshOverlayNotification()
                    }
                    if (micGranted) {
                        VoiceForegroundService.start(this)
                    } else {
                        Log.w(TAG, "RECORD_AUDIO permission denied")
                    }
                }
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            enabledInSettings = SarthiAccessibilityService.isEnabledInSettings(this@MainActivity)
                            notificationsGranted = ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) == PackageManager.PERMISSION_GRANTED
                            viewModel.refreshPersistedState()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                BackHandler(enabled = uiState.currentScreen != SarthiScreen.HOME) {
                    viewModel.navigateHome()
                }

                when (uiState.currentScreen) {
                    SarthiScreen.HOME -> HomeScreen(
                        hasSavedKey = uiState.hasSavedKey,
                        isAccessibilityEnabled = serviceConnected || enabledInSettings,
                        notificationsGranted = notificationsGranted,
                        voiceState = voiceState,
                        taskInput = uiState.taskInput,
                        userReplyInput = uiState.userReplyInput,
                        taskState = uiState.taskState,
                        pausedTask = uiState.persistedActiveTask,
                        onStartVoice = {
                            val micGranted = ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            val notifGranted = ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (micGranted && notifGranted) {
                                VoiceForegroundService.start(this)
                            } else {
                                val perms = buildList {
                                    if (!micGranted) add(Manifest.permission.RECORD_AUDIO)
                                    if (!notifGranted) add(Manifest.permission.POST_NOTIFICATIONS)
                                }.toTypedArray()
                                voicePermissionLauncher.launch(perms)
                            }
                        },
                        onStopVoice = { VoiceForegroundService.stop(this) },
                        onTaskInputChanged = viewModel::onTaskInputChanged,
                        onUserReplyInputChanged = viewModel::onUserReplyInputChanged,
                        onRunTask = viewModel::runTask,
                        onStopTask = viewModel::stopTask,
                        onResumeTask = viewModel::resumeTask,
                        onDiscardPausedTask = viewModel::discardPausedTask,
                        onSubmitReply = viewModel::submitUserReply,
                        onClearLog = viewModel::clearTaskLog,
                        onOpenSettings = viewModel::openSettings,
                        onOpenHistory = viewModel::openHistory,
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onRequestNotifications = {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                    )

                    SarthiScreen.SETTINGS -> SettingsScreen(
                        uiState = uiState,
                        onApiKeyChanged = viewModel::onApiKeyInputChanged,
                        onSaveKey = viewModel::saveApiKey,
                        onTestKey = viewModel::testApiKey,
                        onClearKey = viewModel::clearApiKey,
                        onPlannerModelChanged = viewModel::onPlannerModelChanged,
                        onFallbackModelChanged = viewModel::onFallbackModelChanged,
                        onLiveModelChanged = viewModel::onLiveModelChanged,
                        onLiveVoiceNameChanged = viewModel::onLiveVoiceNameChanged,
                        onSaveModels = viewModel::saveModels,
                        onBack = viewModel::navigateHome,
                    )

                    SarthiScreen.HISTORY -> HistoryScreen(
                        entries = uiState.history,
                        onClearHistory = viewModel::clearHistory,
                        onBack = viewModel::navigateHome,
                    )
                }
            }
        }
    }

    companion object {
        const val TAG = "Sarthi"
    }
}
