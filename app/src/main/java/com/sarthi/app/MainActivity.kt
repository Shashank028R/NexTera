package com.sarthi.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
        MainViewModel.Factory(
            apiKeyStore = EncryptedApiKeyStore.create(applicationContext),
            geminiRestClient = GeminiRestClient(),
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
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            enabledInSettings = SarthiAccessibilityService.isEnabledInSettings(this@MainActivity)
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
                        onOpenSettings = viewModel::openSettings,
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                    )

                    SarthiScreen.SETTINGS -> SettingsScreen(
                        uiState = uiState,
                        onApiKeyChanged = viewModel::onApiKeyInputChanged,
                        onSaveKey = viewModel::saveApiKey,
                        onTestKey = viewModel::testApiKey,
                        onClearKey = viewModel::clearApiKey,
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
