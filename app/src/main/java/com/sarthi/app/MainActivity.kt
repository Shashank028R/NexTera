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
import com.sarthi.app.data.EncryptedApiKeyStore
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.ui.HomeScreen
import com.sarthi.app.ui.MainViewModel
import com.sarthi.app.ui.SarthiScreen
import com.sarthi.app.ui.SarthiTheme
import com.sarthi.app.ui.SettingsScreen

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val modelPrefs = applicationContext.getSharedPreferences("nextera_model_prefs", MODE_PRIVATE)
        MainViewModel.Factory(
            apiKeyStore = EncryptedApiKeyStore.create(applicationContext),
            geminiRestClient = GeminiRestClient(),
            loadModelConfig = {
                val primary = modelPrefs.getString("planner_model", GeminiRestClient.DEFAULT_PLANNER_MODEL)
                    ?: GeminiRestClient.DEFAULT_PLANNER_MODEL
                val fallback = modelPrefs.getString("fallback_model", GeminiRestClient.FALLBACK_PLANNER_MODEL)
                    ?: GeminiRestClient.FALLBACK_PLANNER_MODEL
                primary to fallback
            },
            saveModelConfig = { primary, fallback ->
                modelPrefs.edit()
                    .putString("planner_model", primary)
                    .putString("fallback_model", fallback)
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
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            enabledInSettings = SarthiAccessibilityService.isEnabledInSettings(this@MainActivity)
                            notificationsGranted = ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) == PackageManager.PERMISSION_GRANTED
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                BackHandler(enabled = uiState.currentScreen == SarthiScreen.SETTINGS) {
                    viewModel.navigateHome()
                }

                when (uiState.currentScreen) {
                    SarthiScreen.HOME -> HomeScreen(
                        hasSavedKey = uiState.hasSavedKey,
                        isAccessibilityEnabled = serviceConnected || enabledInSettings,
                        notificationsGranted = notificationsGranted,
                        taskInput = uiState.taskInput,
                        userReplyInput = uiState.userReplyInput,
                        taskState = uiState.taskState,
                        onTaskInputChanged = viewModel::onTaskInputChanged,
                        onUserReplyInputChanged = viewModel::onUserReplyInputChanged,
                        onRunTask = viewModel::runTask,
                        onStopTask = viewModel::stopTask,
                        onSubmitReply = viewModel::submitUserReply,
                        onClearLog = viewModel::clearTaskLog,
                        onOpenSettings = viewModel::openSettings,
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
                        onSaveModels = viewModel::saveModels,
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
