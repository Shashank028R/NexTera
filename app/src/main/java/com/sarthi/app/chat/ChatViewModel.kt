package com.sarthi.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.agent.InterruptChecker
import com.sarthi.app.agent.SubtaskPlanner
import com.sarthi.app.agent.TaskRunner
import com.sarthi.app.agent.TaskStateStore
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.data.ApiKeyStore
import com.sarthi.app.data.KnowledgeFormatter
import com.sarthi.app.data.KnowledgeStore
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.gemini.ImageGenResult
import com.sarthi.app.gemini.NanoBananaImageClient
import com.sarthi.app.gemini.RequestCounter
import com.sarthi.app.gemini.StreamChatEvent
import com.sarthi.app.gemini.UnifiedImageGenerator
import com.sarthi.app.safety.KillSwitchController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

data class ChatUiState(
    val activeConversationId: String? = null,
    val selectedModel: String = GeminiRestClient.DEFAULT_PLANNER_MODEL,
    val fallbackModel: String = GeminiRestClient.FALLBACK_PLANNER_MODEL,
    val inputText: String = "",
    val attachedImageName: String? = null,
    val attachedImageBase64: String? = null,
    val searchQuery: String = "",
    val isGenerating: Boolean = false,
    val isTaskRunning: Boolean = false,
    val statusNotice: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val dao: ChatDao,
    private val apiKeyStore: ApiKeyStore,
    private val knowledgeStore: KnowledgeStore,
    private val taskStateStore: TaskStateStore,
    private val interruptChecker: InterruptChecker,
    private val defaultModel: String,
    private val defaultFallbackModel: String,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ChatUiState(
            selectedModel = defaultModel,
            fallbackModel = defaultFallbackModel,
        ),
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val searchFlow = MutableStateFlow("")
    val conversations: StateFlow<List<ConversationEntity>> = searchFlow
        .flatMapLatest { q -> dao.observeConversations(q.trim()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val activeIdFlow = MutableStateFlow<String?>(null)
    val messages: StateFlow<List<ChatMessageEntity>> = activeIdFlow
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList()) else dao.observeMessages(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var generateJob: Job? = null
    private var taskJob: Job? = null
    private val fallbackKillSwitch = KillSwitchController()

    init {
        viewModelScope.launch {
            val latest = dao.getLatestConversation()
            if (latest != null) {
                selectConversation(latest.id)
            } else {
                createNewConversation()
            }
        }
    }

    fun onInputChanged(value: String) {
        _uiState.update { it.copy(inputText = value) }
    }

    fun onSearchQueryChanged(value: String) {
        _uiState.update { it.copy(searchQuery = value) }
        searchFlow.value = value
    }

    fun selectModel(modelId: String) {
        val clean = modelId.trim().ifEmpty { GeminiRestClient.DEFAULT_PLANNER_MODEL }
        _uiState.update { it.copy(selectedModel = clean) }
        val convId = _uiState.value.activeConversationId ?: return
        viewModelScope.launch {
            dao.updateModel(convId, clean, System.currentTimeMillis())
        }
    }

    fun selectConversation(id: String) {
        activeIdFlow.value = id
        _uiState.update { it.copy(activeConversationId = id, statusNotice = null) }
        viewModelScope.launch {
            dao.getConversation(id)?.let { conv ->
                _uiState.update { it.copy(selectedModel = conv.modelId) }
            }
        }
    }

    fun createNewConversation() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val id = UUID.randomUUID().toString()
            val conv = ConversationEntity(
                id = id,
                title = "New chat",
                modelId = _uiState.value.selectedModel,
                createdAtMs = now,
                updatedAtMs = now,
            )
            dao.upsertConversation(conv)
            activeIdFlow.value = id
            _uiState.update {
                it.copy(
                    activeConversationId = id,
                    statusNotice = null,
                    attachedImageBase64 = null,
                    attachedImageName = null,
                )
            }
        }
    }

    fun renameConversation(id: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            dao.renameConversation(id, clean.take(60), System.currentTimeMillis())
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            dao.deleteConversation(id)
            if (_uiState.value.activeConversationId == id) {
                val next = dao.getLatestConversation()
                if (next != null) {
                    selectConversation(next.id)
                } else {
                    createNewConversation()
                }
            }
        }
    }

    fun attachImage(context: Context, uri: Uri) {
        viewModelScope.launch {
            val encoded = withContext(Dispatchers.IO) { encodeImageToBase64Jpeg(context, uri) }
            if (encoded != null) {
                _uiState.update {
                    it.copy(
                        attachedImageBase64 = encoded,
                        attachedImageName = "Image attached",
                        statusNotice = null,
                    )
                }
            } else {
                _uiState.update { it.copy(statusNotice = "Could not load selected image.") }
            }
        }
    }

    fun clearAttachedImage() {
        _uiState.update { it.copy(attachedImageBase64 = null, attachedImageName = null) }
    }

    fun stopGenerating() {
        generateJob?.cancel()
        generateJob = null
        if (_uiState.value.isTaskRunning) {
            SarthiAccessibilityService.triggerKillSwitch()
            fallbackKillSwitch.triggerStop()
            taskJob?.cancel()
            taskJob = null
        }
        _uiState.update { it.copy(isGenerating = false, isTaskRunning = false, statusNotice = "Stopped.") }
    }

    fun sendMessage() {
        val prompt = _uiState.value.inputText.trim()
        if (prompt.isEmpty() || _uiState.value.isGenerating) return
        val apiKey = apiKeyStore.loadKey().orEmpty()
        if (apiKey.isBlank()) {
            _uiState.update { it.copy(statusNotice = "Add your Gemini API key in Settings first.") }
            return
        }

        val attachedB64 = _uiState.value.attachedImageBase64
        _uiState.update {
            it.copy(
                inputText = "",
                attachedImageBase64 = null,
                attachedImageName = null,
                isGenerating = true,
                statusNotice = null,
            )
        }

        generateJob = viewModelScope.launch {
            try {
                val convId = ensureActiveConversationId(prompt)
                val now = System.currentTimeMillis()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = convId,
                        role = "user",
                        text = prompt,
                        hasImage = attachedB64 != null,
                        source = "text",
                        createdAtMs = now,
                    ),
                )
                dao.touchConversation(convId, now)

                val conv = dao.getConversation(convId)
                val allMessages = dao.getMessages(convId)
                val slice = ChatContextBuilder.splitForSummary(allMessages)
                var summary = conv?.summaryText.orEmpty()
                val client = GeminiRestClient(thinkingLevelOverride = "low")

                // Summarize older turns cleanly to preserve context while saving quota.
                if (slice.messagesToSummarize.isNotEmpty() && slice.messagesToSummarize.size >= 4) {
                    val oldText = slice.messagesToSummarize.joinToString("\n") {
                        "${it.role}: ${it.text.take(240)}"
                    }
                    client.summarizeChatHistory(
                        apiKey = apiKey,
                        existingSummary = summary,
                        oldTurnsText = oldText,
                        model = GeminiRestClient.DEFAULT_PLANNER_MODEL,
                    )?.let { updatedSummary ->
                        summary = updatedSummary
                        dao.updateSummary(convId, summary, System.currentTimeMillis())
                    }
                }

                val knowledge = KnowledgeFormatter.formatForPrompt(knowledgeStore.loadEntries())
                val sysPrompt = buildString {
                    append("You are NexTera, a concise, helpful personal Android assistant. Reply in the user's language (English/Hindi/Hinglish). Format lists, code, and comparisons cleanly in Markdown.")
                    if (knowledge.isNotBlank()) append("\n\n$knowledge")
                }
                val contents = ChatContextBuilder.buildContentsJson(
                    summaryText = summary,
                    recentMessages = slice.recentMessages,
                    latestImageBase64Jpeg = attachedB64,
                )

                val modelMsgId = UUID.randomUUID().toString()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = modelMsgId,
                        conversationId = convId,
                        role = "model",
                        text = "…",
                        source = "text",
                        createdAtMs = System.currentTimeMillis(),
                    ),
                )

                val acc = StringBuilder()
                client.streamChatReply(
                    apiKey = apiKey,
                    model = _uiState.value.selectedModel,
                    fallbackModel = _uiState.value.fallbackModel,
                    systemInstruction = sysPrompt,
                    contents = contents,
                ).collect { event ->
                    when (event) {
                        is StreamChatEvent.Delta -> {
                            acc.append(event.text)
                            dao.updateMessageText(modelMsgId, acc.toString())
                        }

                        is StreamChatEvent.ModelSwitched -> {
                            _uiState.update {
                                it.copy(statusNotice = "Switched to ${event.model} (${event.reason})")
                            }
                        }

                        is StreamChatEvent.Completed -> {
                            val finalText = event.fullText.ifBlank { acc.toString() }.ifBlank { "(Empty reply)" }
                            dao.updateMessageText(modelMsgId, finalText)
                            dao.touchConversation(convId, System.currentTimeMillis())
                        }

                        is StreamChatEvent.Error -> {
                            val msg = if (acc.isNotEmpty()) "${acc}\n\n[Error: ${event.message}]" else "Error: ${event.message}"
                            dao.updateMessageText(modelMsgId, msg)
                            _uiState.update { it.copy(statusNotice = event.message) }
                        }
                    }
                }
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    /**
     * Generates (or edits when a photo is attached) an image using Nano Banana (`gemini-nano-banana-2.1`)
     * directly inside the active Chat thread.
     */
    fun generateImage(context: Context) {
        val prompt = _uiState.value.inputText.trim()
        if (prompt.isEmpty() || _uiState.value.isGenerating) return
        val apiKey = apiKeyStore.loadKey().orEmpty()
        val cfConfigured = com.sarthi.app.gemini.CloudflareImageStore.create(context).loadConfig().isConfigured
        if (apiKey.isBlank() && !cfConfigured) {
            _uiState.update { it.copy(statusNotice = "Add Cloudflare Image AI or Gemini API key in Settings first.") }
            return
        }

        val attachedB64 = _uiState.value.attachedImageBase64
        val appCtx = context.applicationContext
        _uiState.update {
            it.copy(
                inputText = "",
                attachedImageBase64 = null,
                attachedImageName = null,
                isGenerating = true,
                statusNotice = if (cfConfigured) "Generating image with Cloudflare…" else "Generating image…",
            )
        }

        generateJob = viewModelScope.launch {
            try {
                val convId = ensureActiveConversationId("Image: $prompt")
                val now = System.currentTimeMillis()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = convId,
                        role = "user",
                        text = "Generate image: $prompt",
                        source = "text",
                        hasImage = attachedB64 != null,
                        createdAtMs = now,
                    ),
                )
                val placeholderId = UUID.randomUUID().toString()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = placeholderId,
                        conversationId = convId,
                        role = "model",
                        text = "Generating image with Nano Banana…",
                        source = "text",
                        createdAtMs = now + 1,
                    ),
                )
                RequestCounter.recordRequest(com.sarthi.app.gemini.QuotaCategory.IMAGE)
                val res = UnifiedImageGenerator.generate(
                    context = appCtx,
                    geminiApiKey = apiKey,
                    prompt = prompt,
                    referenceImageBase64 = attachedB64,
                )
                when (res) {
                    is ImageGenResult.Success -> {
                        RequestCounter.recordCategoryStatus(com.sarthi.app.gemini.QuotaCategory.IMAGE, 200)
                        val savedFile = withContext(Dispatchers.IO) {
                            NanoBananaImageClient.savePrivateImage(appCtx, res.bytes, res.mimeType)
                        }
                        val caption = res.caption?.takeIf { it.isNotBlank() } ?: "$prompt (${res.modelUsed})"
                        dao.updateMessageText(
                            placeholderId,
                            NanoBananaImageClient.formatChatMessageWithImage(savedFile.absolutePath, caption),
                        )
                        dao.touchConversation(convId, System.currentTimeMillis())
                        _uiState.update { it.copy(statusNotice = "Image ready (${res.modelUsed}).") }
                    }
                    is ImageGenResult.Failure -> {
                        RequestCounter.recordCategoryStatus(
                            com.sarthi.app.gemini.QuotaCategory.IMAGE,
                            res.httpCode ?: 500,
                            res.message,
                        )
                        dao.updateMessageText(placeholderId, "Image generation error: ${res.message}")
                        _uiState.update { it.copy(statusNotice = res.message) }
                    }
                }
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    /**
     * Runs a phone automation task ("Do this") directly from the chat thread
     * with live progress updates persisted as a message in the conversation.
     */
    fun runTaskFromChat() {
        val goal = _uiState.value.inputText.trim()
        if (goal.isEmpty() || _uiState.value.isTaskRunning) return
        val apiKey = apiKeyStore.loadKey().orEmpty()
        if (apiKey.isBlank()) {
            _uiState.update { it.copy(statusNotice = "Add your Gemini API key in Settings first.") }
            return
        }

        _uiState.update { it.copy(inputText = "", isTaskRunning = true, statusNotice = null) }
        taskJob = viewModelScope.launch {
            try {
                val convId = ensureActiveConversationId(goal)
                val now = System.currentTimeMillis()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = convId,
                        role = "user",
                        text = "Do this: $goal",
                        source = "text",
                        createdAtMs = now,
                    ),
                )
                val progressMsgId = UUID.randomUUID().toString()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = progressMsgId,
                        conversationId = convId,
                        role = "task",
                        text = "Starting task: $goal…",
                        source = "text",
                        createdAtMs = now + 1,
                    ),
                )

                val stepClient = GeminiRestClient(thinkingLevelOverride = "low")
                val killSwitch = SarthiAccessibilityService.getKillSwitchController() ?: fallbackKillSwitch
                killSwitch.registerJob(coroutineContext[Job]!!)
                val knowledge = KnowledgeFormatter.formatForPrompt(knowledgeStore.loadEntries())
                val runner = TaskRunner(
                    geminiClient = stepClient,
                    executeAction = { action -> SarthiAccessibilityService.executeAction(action) },
                    killSwitch = killSwitch,
                    primaryModel = _uiState.value.selectedModel,
                    fallbackModel = _uiState.value.fallbackModel,
                    taskStateStore = taskStateStore,
                    interruptChecker = interruptChecker,
                    subtaskPlanner = SubtaskPlanner(stepClient, _uiState.value.selectedModel, _uiState.value.fallbackModel),
                    waitForSettle = { SarthiAccessibilityService.awaitScreenSettle() },
                    knowledgeContext = knowledge,
                    askUserHandler = { null },
                    logEvent = { Log.i("Sarthi", it) },
                    onStateUpdate = { st ->
                        val lines = buildString {
                            append("Task (${st.status.name} • step ${st.currentStep})")
                            st.logs.takeLast(4).forEach { log ->
                                append("\n- ${log.message}")
                            }
                            if (st.status == TaskStatus.DONE || st.status == TaskStatus.ERROR || st.status == TaskStatus.STOPPED) {
                                st.summary?.let { append("\n\nResult: $it") }
                            }
                        }
                        viewModelScope.launch { dao.updateMessageText(progressMsgId, lines) }
                    },
                )
                runner.runTask(apiKey = apiKey, goal = goal)
                dao.touchConversation(convId, System.currentTimeMillis())
            } finally {
                _uiState.update { it.copy(isTaskRunning = false) }
            }
        }
    }

    private suspend fun ensureActiveConversationId(firstMessage: String): String {
        val current = _uiState.value.activeConversationId
        if (!current.isNullOrBlank()) {
            val conv = dao.getConversation(current)
            if (conv != null) {
                if (conv.title == "New chat") {
                    dao.renameConversation(current, ChatContextBuilder.deriveConversationTitle(firstMessage), System.currentTimeMillis())
                }
                return current
            }
        }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        dao.upsertConversation(
            ConversationEntity(
                id = id,
                title = ChatContextBuilder.deriveConversationTitle(firstMessage),
                modelId = _uiState.value.selectedModel,
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )
        activeIdFlow.value = id
        _uiState.update { it.copy(activeConversationId = id) }
        return id
    }

    private fun encodeImageToBase64Jpeg(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val raw = BitmapFactory.decodeStream(stream) ?: return null
            val maxSide = maxOf(raw.width, raw.height)
            val scaled = if (maxSide > 1024) {
                val ratio = 1024f / maxSide.toFloat()
                Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * ratio).toInt().coerceAtLeast(1),
                    (raw.height * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                raw
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
            if (scaled !== raw) scaled.recycle()
            raw.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }
    }.getOrNull()

    class Factory(
        private val dao: ChatDao,
        private val apiKeyStore: ApiKeyStore,
        private val knowledgeStore: KnowledgeStore,
        private val taskStateStore: TaskStateStore,
        private val interruptChecker: InterruptChecker,
        private val defaultModel: String,
        private val defaultFallbackModel: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(
            dao = dao,
            apiKeyStore = apiKeyStore,
            knowledgeStore = knowledgeStore,
            taskStateStore = taskStateStore,
            interruptChecker = interruptChecker,
            defaultModel = defaultModel,
            defaultFallbackModel = defaultFallbackModel,
        ) as T
    }
}
