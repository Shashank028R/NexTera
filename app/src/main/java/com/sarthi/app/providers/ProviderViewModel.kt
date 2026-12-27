package com.sarthi.app.providers

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProviderManagerUiState(
    val keys: List<ManagedKeyEntry> = emptyList(),
    val jobConfig: JobModelConfig = JobModelConfig(),
    val newKeyProvider: ProviderType = ProviderType.GEMINI,
    val newKeyLabel: String = "",
    val newKeySecret: String = "",
    val newKeyIsPaid: Boolean = false,
    val testingKeyId: String? = null,
    val statusNotice: String? = null,
    val isErrorNotice: Boolean = false,
)

class ProviderViewModel(
    private val keyManager: KeyManagerStore,
    private val clients: Map<ProviderType, LlmProviderClient>,
    private val syncLegacyModelPrefs: (JobModelConfig) -> Unit,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ProviderManagerUiState(
            keys = keyManager.listKeys(),
            jobConfig = keyManager.loadJobModelConfig(),
        ),
    )
    val uiState: StateFlow<ProviderManagerUiState> = _uiState.asStateFlow()

    fun refresh() {
        _uiState.update {
            it.copy(
                keys = keyManager.listKeys(),
                jobConfig = keyManager.loadJobModelConfig(),
            )
        }
    }

    fun onNewProviderSelected(provider: ProviderType) {
        _uiState.update {
            it.copy(
                newKeyProvider = provider,
                newKeyIsPaid = provider.isPaidByDefault,
            )
        }
    }

    fun onNewLabelChanged(value: String) {
        _uiState.update { it.copy(newKeyLabel = value) }
    }

    fun onNewSecretChanged(value: String) {
        _uiState.update { it.copy(newKeySecret = value) }
    }

    fun onNewPaidToggled(isPaid: Boolean) {
        _uiState.update { it.copy(newKeyIsPaid = isPaid) }
    }

    fun addKey() {
        val state = _uiState.value
        val secret = state.newKeySecret.trim()
        if (secret.length < 4) {
            _uiState.update {
                it.copy(statusNotice = "Enter a valid API key (at least 4 characters).", isErrorNotice = true)
            }
            return
        }
        val added = keyManager.addKey(
            provider = state.newKeyProvider,
            label = state.newKeyLabel,
            rawApiKey = secret,
            isPaid = state.newKeyIsPaid,
        )
        _uiState.update {
            it.copy(
                keys = keyManager.listKeys(),
                newKeyLabel = "",
                newKeySecret = "",
                statusNotice = "Saved ${added.provider.displayName} key (${added.maskedDisplay()}).",
                isErrorNotice = false,
            )
        }
    }

    fun toggleKeyEnabled(id: String, enabled: Boolean) {
        keyManager.setKeyEnabled(id, enabled)
        _uiState.update {
            it.copy(
                keys = keyManager.listKeys(),
                statusNotice = if (enabled) "Key enabled." else "Key disabled.",
                isErrorNotice = false,
            )
        }
    }

    fun deleteKey(id: String) {
        keyManager.deleteKey(id)
        _uiState.update {
            it.copy(
                keys = keyManager.listKeys(),
                statusNotice = "Key deleted.",
                isErrorNotice = false,
            )
        }
    }

    fun testKey(id: String) {
        val entry = _uiState.value.keys.firstOrNull { it.id == id } ?: return
        val secret = keyManager.loadSecret(id)
        if (secret.isNullOrBlank()) {
            _uiState.update { it.copy(statusNotice = "Stored secret unavailable.", isErrorNotice = true) }
            return
        }
        val client = clients[entry.provider] ?: return
        _uiState.update { it.copy(testingKeyId = id, statusNotice = "Testing ${entry.label} (${entry.maskedDisplay()})…", isErrorNotice = false) }
        viewModelScope.launch {
            val result = client.testKey(secret)
            _uiState.update {
                when (result) {
                    is KeyValidationResult.Valid -> it.copy(
                        testingKeyId = null,
                        statusNotice = "${entry.label} (${entry.maskedDisplay()}): ${result.message}",
                        isErrorNotice = false,
                    )
                    is KeyValidationResult.Invalid -> it.copy(
                        testingKeyId = null,
                        statusNotice = "${entry.label} (${entry.maskedDisplay()}): ${result.message}",
                        isErrorNotice = true,
                    )
                }
            }
        }
    }

    fun setJobModel(job: JobRole, model: String) {
        val current = _uiState.value.jobConfig
        val updated = when (job) {
            JobRole.VOICE -> current.copy(voiceModel = model)
            JobRole.PLANNER -> current.copy(plannerModel = model)
            JobRole.CHAT -> current.copy(chatModel = model)
            JobRole.RESEARCH -> current.copy(researchModel = model)
        }
        keyManager.saveJobModelConfig(updated)
        syncLegacyModelPrefs(updated)
        _uiState.update {
            it.copy(
                jobConfig = updated,
                statusNotice = "${job.label} set to $model.",
                isErrorNotice = false,
            )
        }
    }

    class Factory(
        private val appContext: Context,
        private val syncLegacyModelPrefs: (JobModelConfig) -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val km = KeyManagerStore.create(appContext)
            val clients = mapOf(
                ProviderType.GEMINI to GeminiProviderClient(),
                ProviderType.OPENAI to OpenAiProviderClient(),
            )
            return ProviderViewModel(km, clients, syncLegacyModelPrefs) as T
        }
    }
}
