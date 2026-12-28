package com.sarthi.app.research

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sarthi.app.data.ApiKeyStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ResearchUiState(
    val topicInput: String = "",
    val questionCount: Int = 3,
    val isRunning: Boolean = false,
    val progressText: String = "",
    val usedRequests: Int = 0,
    val budgetRequests: Int = ResearchBudget.estimateMaxRequests(3),
    val reports: List<ResearchReport> = emptyList(),
    val selectedReport: ResearchReport? = null,
    val notice: String? = null,
)

class ResearchViewModel(
    private val appContext: Context,
    private val apiKeyStore: ApiKeyStore,
    private val store: FileResearchStore,
    private val primaryModel: String,
    private val fallbackModel: String,
) : ViewModel() {

    private val engine = ResearchEngine()
    private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val _uiState = MutableStateFlow(
        ResearchUiState(
            reports = store.loadReports(),
        ),
    )
    val uiState: StateFlow<ResearchUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null

    fun onTopicChanged(value: String) {
        _uiState.update { it.copy(topicInput = value) }
    }

    fun onQuestionCountChanged(count: Int) {
        val clamped = count.coerceIn(2, 5)
        _uiState.update {
            it.copy(
                questionCount = clamped,
                budgetRequests = ResearchBudget.estimateMaxRequests(clamped),
            )
        }
    }

    fun selectReport(report: ResearchReport?) {
        _uiState.update { it.copy(selectedReport = report, notice = null) }
    }

    fun deleteReport(id: String) {
        store.deleteReport(id)
        _uiState.update { st ->
            st.copy(
                reports = store.loadReports(),
                selectedReport = if (st.selectedReport?.id == id) null else st.selectedReport,
            )
        }
    }

    fun startResearch() {
        val topic = _uiState.value.topicInput.trim()
        if (topic.isEmpty() || _uiState.value.isRunning) return
        val apiKey = apiKeyStore.loadKey().orEmpty()
        if (apiKey.isBlank()) {
            _uiState.update { it.copy(notice = "Add your Gemini API key in Settings first.") }
            return
        }

        val qCount = _uiState.value.questionCount
        val budget = ResearchBudget.estimateMaxRequests(qCount)
        _uiState.update {
            it.copy(
                isRunning = true,
                progressText = "Starting research…",
                usedRequests = 0,
                budgetRequests = budget,
                selectedReport = null,
                notice = null,
            )
        }
        postProgressNotification(topic, "Starting…", 0, budget)

        activeJob = viewModelScope.launch {
            try {
                val resolvedPrimary = if (com.sarthi.app.providers.AutoModelRouter.isAuto(primaryModel)) {
                    com.sarthi.app.gemini.GeminiRestClient.FALLBACK_PLANNER_MODEL // Auto routes research to Flash.
                } else {
                    primaryModel
                }
                val resolvedFallback = if (resolvedPrimary == com.sarthi.app.gemini.GeminiRestClient.FALLBACK_PLANNER_MODEL) {
                    com.sarthi.app.gemini.GeminiRestClient.DEFAULT_PLANNER_MODEL
                } else {
                    fallbackModel
                }
                val report = engine.runResearch(
                    apiKey = apiKey,
                    topic = topic,
                    questionCount = qCount,
                    primaryModel = resolvedPrimary,
                    fallbackModel = resolvedFallback,
                    onProgress = { step, used, max ->
                        _uiState.update {
                            it.copy(progressText = step, usedRequests = used, budgetRequests = max)
                        }
                        postProgressNotification(topic, step, used, max)
                    },
                )
                store.saveReport(report)
                _uiState.update {
                    it.copy(
                        isRunning = false,
                        progressText = "",
                        usedRequests = report.requestsUsed,
                        reports = store.loadReports(),
                        selectedReport = report,
                        topicInput = if (report.status == "DONE") "" else it.topicInput,
                        notice = when (report.status) {
                            "PARTIAL_BROWSER" -> "Grounding unavailable for one or more questions. Use Open in Chrome below."
                            "CANCELLED" -> "Research cancelled (partial report saved)."
                            else -> "Research complete (${report.requestsUsed}/${report.requestBudget} requests)."
                        },
                    )
                }
            } finally {
                notificationManager.cancel(NOTIFICATION_ID)
                activeJob = null
            }
        }
    }

    fun cancelResearch() {
        activeJob?.cancel()
        activeJob = null
        notificationManager.cancel(NOTIFICATION_ID)
    }

    fun exportMarkdown(report: ResearchReport, uri: Uri) {
        val ok = runCatching {
            val md = ResearchReportFormatter.toMarkdown(report)
            appContext.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(md.toByteArray(Charsets.UTF_8))
            } ?: return@runCatching false
            true
        }.getOrDefault(false)
        _uiState.update {
            it.copy(notice = if (ok) "Markdown report exported." else "Failed to export Markdown.")
        }
    }

    fun exportPdf(report: ResearchReport, uri: Uri) {
        val ok = ResearchPdfExporter.exportToUri(appContext, report, uri)
        _uiState.update {
            it.copy(notice = if (ok) "PDF report exported." else "Failed to export PDF.")
        }
    }

    private fun postProgressNotification(topic: String, step: String, used: Int, budget: Int) {
        val granted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "NexTera Research",
            NotificationManager.IMPORTANCE_LOW,
        )
        notificationManager.createNotificationChannel(channel)
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Researching: ${topic.take(36)}")
            .setContentText("$step ($used/$budget)")
            .setProgress(budget, used.coerceAtMost(budget), false)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    class Factory(
        private val appContext: Context,
        private val apiKeyStore: ApiKeyStore,
        private val store: FileResearchStore,
        private val primaryModel: String,
        private val fallbackModel: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ResearchViewModel(
            appContext = appContext.applicationContext,
            apiKeyStore = apiKeyStore,
            store = store,
            primaryModel = primaryModel,
            fallbackModel = fallbackModel,
        ) as T
    }

    companion object {
        private const val CHANNEL_ID = "nextera_research"
        private const val NOTIFICATION_ID = 1004
    }
}
