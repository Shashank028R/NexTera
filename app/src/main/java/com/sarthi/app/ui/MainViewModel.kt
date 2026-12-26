package com.sarthi.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sarthi.app.data.ApiKeyStore
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.gemini.KeyTestResult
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
)

class MainViewModel(
    private val apiKeyStore: ApiKeyStore,
    private val geminiRestClient: GeminiRestClient,
    private val logEvent: (String) -> Unit = {},
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        MainUiState(hasSavedKey = apiKeyStore.hasKey()),
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    fun openSettings() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.SETTINGS) }
    }

    fun navigateHome() {
        _uiState.update { it.copy(currentScreen = SarthiScreen.HOME) }
    }

    fun onApiKeyInputChanged(value: String) {
        _uiState.update { it.copy(apiKeyInput = value) }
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
        private val logEvent: (String) -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(apiKeyStore, geminiRestClient, logEvent) as T
        }
    }
}
