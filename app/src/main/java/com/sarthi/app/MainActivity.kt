package com.sarthi.app

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

                BackHandler(enabled = uiState.currentScreen == SarthiScreen.SETTINGS) {
                    viewModel.navigateHome()
                }

                when (uiState.currentScreen) {
                    SarthiScreen.HOME -> HomeScreen(
                        hasSavedKey = uiState.hasSavedKey,
                        onOpenSettings = viewModel::openSettings,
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
