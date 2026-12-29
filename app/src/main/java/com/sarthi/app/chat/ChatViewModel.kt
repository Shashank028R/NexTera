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
import com.sarthi.app.providers.AutoModelRouter
import com.sarthi.app.providers.AutoRouteTier
import com.sarthi.app.providers.ChatModelTag
import com.sarthi.app.providers.KeyManagerStore
import com.sarthi.app.providers.OpenAiProviderClient
import com.sarthi.app.providers.ProviderType
import com.sarthi.app.providers.UnifiedChatMessage
import com.sarthi.app.providers.UnifiedResponse
import com.sarthi.app.safety.ActionResult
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

enum class PaidConfirmKind {
    CHAT,
    TASK,
}

data class PaidModelConfirmRequest(
    val provider: ProviderType,
    val model: String,
    val reason: String,
    val prompt: String,
    val kind: PaidConfirmKind,
)

data class ChatAliasOffer(
    val spokenName: String,
    val appPackage: String,
    val appLabel: String,
    val chatDisplayName: String,
    val username: String = "",
)

data class ChatUiState(
    val activeConversationId: String? = null,
    val selectedModel: String = AutoModelRouter.AUTO_MODEL_ID,
    val fallbackModel: String = GeminiRestClient.FALLBACK_PLANNER_MODEL,
    val availableOpenAi: Boolean = false,
    val lastModelUsed: String? = null,
    val pendingPaidConfirm: PaidModelConfirmRequest? = null,
    val pendingAliasOffer: ChatAliasOffer? = null,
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
    private val routinesStore: com.sarthi.app.extras.FileRoutinesStore? = null,
    private val customInstructionsStore: com.sarthi.app.data.FileCustomInstructionsStore? = null,
    private val appContext: Context? = null,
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
    private var pendingClarification: com.sarthi.app.refine.RefinedRequest.AskUser? = null
    private var pendingFormState: PendingFormInteraction? = null
    private var contextHint = com.sarthi.app.refine.ConversationContextHint()
    private val keyManager: KeyManagerStore? by lazy {
        appContext?.let { runCatching { KeyManagerStore.create(it) }.getOrNull() }
    }

    fun approveRememberAlias() {
        val offer = _uiState.value.pendingAliasOffer ?: return
        val ctx = appContext ?: return
        com.sarthi.app.refine.ChatAliasStore.create(ctx).saveApprovedAlias(
            spokenName = offer.spokenName,
            appPackage = offer.appPackage,
            appLabel = offer.appLabel,
            chatDisplayName = offer.chatDisplayName,
            username = offer.username,
        )
        _uiState.update {
            it.copy(
                pendingAliasOffer = null,
                statusNotice = "Saved shortcut: \"${offer.spokenName}\" → ${offer.chatDisplayName} (${offer.appLabel}). You can delete it in Settings.",
            )
        }
    }

    fun dismissAliasOffer() {
        _uiState.update { it.copy(pendingAliasOffer = null) }
    }

    init {
        refreshProviderAvailability()
        viewModelScope.launch {
            val latest = dao.getLatestConversation()
            if (latest != null) {
                selectConversation(latest.id)
            } else {
                createNewConversation()
            }
        }
    }

    fun refreshProviderAvailability() {
        val hasOpenAi = keyManager?.activeKeyFor(ProviderType.OPENAI) != null
        _uiState.update { it.copy(availableOpenAi = hasOpenAi) }
    }

    fun confirmPaidRequest() {
        val pending = _uiState.value.pendingPaidConfirm ?: return
        _uiState.update { it.copy(pendingPaidConfirm = null) }
        when (pending.kind) {
            PaidConfirmKind.CHAT -> sendMessage(paidConfirmed = true)
            PaidConfirmKind.TASK -> runTaskFromChat(paidConfirmed = true)
        }
    }

    fun dismissPaidRequest() {
        _uiState.update {
            it.copy(
                pendingPaidConfirm = null,
                statusNotice = "Cancelled paid provider call.",
            )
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

    private data class PendingFormInteraction(
        val field: com.sarthi.app.formfill.FormField,
        val attachmentLimits: com.sarthi.app.formfill.AttachmentLimits = com.sarthi.app.formfill.AttachmentLimits(),
        val matchingFiles: List<com.sarthi.app.files.FileIndexEntry> = emptyList(),
        val awaitingFileConfirm: com.sarthi.app.files.FileIndexEntry? = null,
        val pendingSaveLabel: String? = null,
        val pendingSaveValue: String? = null,
    )

    private suspend fun recordLocalExchange(userText: String, badge: String, replyText: String) {
        val convId = ensureActiveConversationId(userText)
        val now = System.currentTimeMillis()
        dao.upsertMessage(
            ChatMessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = convId,
                role = "user",
                text = userText,
                source = "text",
                createdAtMs = now,
            ),
        )
        dao.upsertMessage(
            ChatMessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = convId,
                role = "model",
                text = ChatModelTag.attach(badge, replyText),
                source = "text",
                createdAtMs = now + 1,
            ),
        )
        dao.touchConversation(convId, now + 1)
    }

    private fun handlePendingFormReply(
        ctx: Context,
        state: PendingFormInteraction,
        rawReply: String,
    ) {
        val low = rawReply.trim().lowercase(java.util.Locale.ROOT)
        val badge = "Form Filler (local, 0 AI calls)"
        _uiState.update { it.copy(inputText = "", isGenerating = true) }
        generateJob = viewModelScope.launch {
            try {
                if (low in setOf("cancel", "stop", "skip", "abort")) {
                    pendingFormState = null
                    recordLocalExchange(rawReply, badge, "Skipped \"${state.field.label}\". Please review the form before submitting yourself.")
                    _uiState.update { it.copy(lastModelUsed = badge, statusNotice = "Form prompt skipped.") }
                    return@launch
                }

                // 1. Opt-in save confirmation (never allowed for gov IDs or secrets).
                if (state.pendingSaveLabel != null && state.pendingSaveValue != null) {
                    pendingFormState = null
                    val approved = low in setOf("yes", "y", "save", "remember", "ok", "haan", "हाँ")
                    val reply = if (approved) {
                        val saved = com.sarthi.app.formfill.FormAnswerStore.create(ctx)
                            .saveIfAllowed(state.pendingSaveLabel, state.pendingSaveValue)
                        if (saved) "Saved \"${state.pendingSaveLabel}\" locally for future forms (manage in Settings → Data)."
                        else "Refused to store \"${state.pendingSaveLabel}\" because it is sensitive."
                    } else {
                        "Okay, I did not save \"${state.pendingSaveLabel}\"."
                    }
                    recordLocalExchange(rawReply, badge, reply)
                    _uiState.update { it.copy(lastModelUsed = badge, statusNotice = reply) }
                    return@launch
                }

                // 2. Confirm attaching a specific validated file before opening the system file picker.
                val fileToConfirm = state.awaitingFileConfirm
                if (fileToConfirm != null) {
                    pendingFormState = null
                    val approved = low in setOf("yes", "y", "attach", "confirm", "ok", "haan", "हाँ")
                    val reply = if (approved) {
                        val tapRes = com.sarthi.app.access.SarthiAccessibilityService.executeAction(
                            com.sarthi.app.safety.AgentAction.Tap(state.field.nodeId),
                        )
                        if (tapRes is com.sarthi.app.safety.ActionResult.Success) {
                            "Opened the file picker for \"${state.field.label}\". Please select \"${fileToConfirm.displayName}\". Never auto-submitted."
                        } else {
                            "Confirmed \"${fileToConfirm.displayName}\", but could not open the file picker automatically. Tap \"${state.field.label}\" and select it."
                        }
                    } else {
                        "Cancelled attaching \"${fileToConfirm.displayName}\"."
                    }
                    recordLocalExchange(rawReply, badge, reply)
                    _uiState.update { it.copy(lastModelUsed = badge, statusNotice = reply) }
                    return@launch
                }

                // 3. Disambiguate multiple matching files.
                if (state.matchingFiles.size > 1) {
                    val idx = rawReply.trim().toIntOrNull()?.minus(1)
                    val chosen = when {
                        idx != null && idx in state.matchingFiles.indices -> state.matchingFiles[idx]
                        else -> state.matchingFiles.firstOrNull { it.displayName.lowercase(java.util.Locale.ROOT).contains(low) }
                    }
                    if (chosen == null) {
                        val reply = "Please reply with a number (1–${state.matchingFiles.size}), part of the filename, or \"skip\"."
                        recordLocalExchange(rawReply, badge, reply)
                        _uiState.update { it.copy(lastModelUsed = badge, statusNotice = reply) }
                        return@launch
                    }
                    val check = com.sarthi.app.formfill.FormFieldAnalyzer.validateAttachment(
                        chosen.displayName,
                        chosen.sizeBytes,
                        state.attachmentLimits,
                    )
                    if (check is com.sarthi.app.formfill.AttachmentCheckResult.Invalid) {
                        pendingFormState = state.copy(matchingFiles = emptyList())
                        recordLocalExchange(rawReply, badge, check.reason)
                        _uiState.update { it.copy(lastModelUsed = badge, statusNotice = check.reason) }
                        return@launch
                    }
                    pendingFormState = state.copy(matchingFiles = emptyList(), awaitingFileConfirm = chosen)
                    val mb = String.format(java.util.Locale.US, "%.2f", chosen.sizeBytes / (1024f * 1024f))
                    val reply = "Found \"${chosen.displayName}\" ($mb MB) — meets form limits. Attach it for \"${state.field.label}\"? (Yes / No)"
                    recordLocalExchange(rawReply, badge, reply)
                    _uiState.update { it.copy(lastModelUsed = badge, statusNotice = reply) }
                    return@launch
                }

                // 4. Search phone files when user names a document for a FILE field.
                if (state.field.type == com.sarthi.app.formfill.FormFieldType.FILE) {
                    val matches = com.sarthi.app.files.PhoneFileHelper.findFiles(ctx, rawReply, limit = 6)
                    if (matches.isEmpty()) {
                        val reply = "No file matched \"$rawReply\". Try another filename or say \"skip\"."
                        recordLocalExchange(rawReply, badge, reply)
                        _uiState.update { it.copy(lastModelUsed = badge, statusNotice = reply) }
                        return@launch
                    }
                    if (matches.size == 1) {
                        val single = matches.first()
                        val check = com.sarthi.app.formfill.FormFieldAnalyzer.validateAttachment(
                            single.displayName,
                            single.sizeBytes,
                            state.attachmentLimits,
                        )
                        if (check is com.sarthi.app.formfill.AttachmentCheckResult.Invalid) {
                            recordLocalExchange(rawReply, badge, check.reason)
                            _uiState.update { it.copy(lastModelUsed = badge, statusNotice = check.reason) }
                            return@launch
                        }
                        pendingFormState = state.copy(awaitingFileConfirm = single)
                        val mb = String.format(java.util.Locale.US, "%.2f", single.sizeBytes / (1024f * 1024f))
                        val reply = "Found \"${single.displayName}\" ($mb MB) — meets form limits. Attach it for \"${state.field.label}\"? (Yes / No)"
                        recordLocalExchange(rawReply, badge, reply)
                        _uiState.update { it.copy(lastModelUsed = badge, statusNotice = reply) }
                        return@launch
                    }
                    pendingFormState = state.copy(matchingFiles = matches)
                    val listText = matches.mapIndexed { i, f ->
                        val mb = String.format(java.util.Locale.US, "%.2f", f.sizeBytes / (1024f * 1024f))
                        "${i + 1}. ${f.displayName} ($mb MB)"
                    }.joinToString("\n")
                    val reply = "Multiple files match \"$rawReply\". Which one should I attach?\n$listText"
                    recordLocalExchange(rawReply, badge, reply)
                    _uiState.update { it.copy(lastModelUsed = badge, statusNotice = "Multiple files match — pick one.") }
                    return@launch
                }

                // 5. Enter missing or gov-ID answer directly on-device (NEVER offer to save gov IDs!).
                val (ok, msg) = com.sarthi.app.formfill.FormFillRunner.fillSingleField(
                    nodeId = state.field.nodeId,
                    label = state.field.label,
                    type = state.field.type,
                    value = rawReply,
                )
                val canOfferSave = ok && state.field.safetyClass == com.sarthi.app.formfill.FieldSafetyClass.NORMAL
                pendingFormState = if (canOfferSave) {
                    PendingFormInteraction(
                        field = state.field,
                        pendingSaveLabel = state.field.label,
                        pendingSaveValue = rawReply,
                    )
                } else {
                    null
                }
                val reply = if (canOfferSave) "$msg Save \"${state.field.label}\" for future forms? (Yes / No)" else msg
                recordLocalExchange(rawReply, badge, reply)
                _uiState.update { it.copy(lastModelUsed = badge, statusNotice = reply) }
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    fun sendMessage(paidConfirmed: Boolean = false) {
        val prompt = _uiState.value.inputText.trim()
        if (prompt.isEmpty() || _uiState.value.isGenerating) return

        // Check exact whole-command routine trigger BEFORE normal chat handling.
        val matchedRoutine = routinesStore?.findByTrigger(prompt)
        if (matchedRoutine != null) {
            if (_uiState.value.isTaskRunning) {
                _uiState.update { it.copy(statusNotice = "A task is already running. Stop it first.") }
                return
            }
            _uiState.update {
                it.copy(
                    inputText = matchedRoutine.goal,
                    statusNotice = "Running routine \"${matchedRoutine.name}\" (risky steps still require approval).",
                )
            }
            runTaskFromChat()
            return
        }

        // Voice Studio / script audio intent: short script generates inline; long or explicit opens Voice Studio prefilled!
        val (wantsVoiceStudio, studioScript) = com.sarthi.app.capabilities.NexTeraCapabilities.parseOpenVoiceStudioScript(prompt)
        if (wantsVoiceStudio) {
            val apiKey = apiKeyStore.loadKey().orEmpty()
            if (studioScript.isNotEmpty() && studioScript.length <= 240 && appContext != null && apiKey.isNotBlank()) {
                generateAudioInChat(appContext, apiKey, prompt, studioScript)
                return
            }
            val opened = com.sarthi.app.capabilities.AppPageNavigator.requestOpen("VOICE_STUDIO", studioScript)
            _uiState.update {
                it.copy(
                    inputText = "",
                    statusNotice = if (opened) {
                        if (studioScript.isNotBlank()) "Opened Voice Studio with your script filled in." else "Opened Voice Studio."
                    } else {
                        "Open Tools → Create → Voice Studio."
                    },
                )
            }
            return
        }

        // Intercept "read this aloud" / "make audio of this" requests and use shared GeminiTtsClient.
        val (wantsAudio, explicitText) = com.sarthi.app.tts.ChatAudioIntentParser.parseRequest(prompt)
        val legacyGeminiKey = apiKeyStore.loadKey().orEmpty()
        if (wantsAudio && appContext != null) {
            if (legacyGeminiKey.isBlank()) {
                _uiState.update { it.copy(statusNotice = "Add your Gemini API key in Settings first.") }
                return
            }
            generateAudioInChat(appContext, legacyGeminiKey, prompt, explicitText)
            return
        }

        // Handle follow-up reply to an active Form Filling prompt FIRST (never stores gov IDs or secrets).
        val activeForm = pendingFormState
        if (activeForm != null && appContext != null) {
            handlePendingFormReply(appContext, activeForm, prompt)
            return
        }

        // Start Form Filling ONLY on explicit "fill this form" / "fill the form" command.
        if (appContext != null && com.sarthi.app.formfill.FormFillTrigger.isStartCommand(prompt)) {
            _uiState.update { it.copy(inputText = "", isGenerating = true, statusNotice = "Scanning form fields locally…") }
            generateJob = viewModelScope.launch {
                try {
                    val summary = com.sarthi.app.formfill.FormFillRunner.run(appContext)
                    val pf = summary.pendingField
                    pendingFormState = if (pf != null) {
                        PendingFormInteraction(
                            field = pf,
                            attachmentLimits = summary.pendingAttachmentLimits,
                        )
                    } else {
                        null
                    }
                    val badge = "Form Filler (local, 0 AI calls)"
                    recordLocalExchange(prompt, badge, summary.formatForUser())
                    _uiState.update {
                        it.copy(
                            lastModelUsed = badge,
                            statusNotice = summary.pendingQuestion ?: "Form fill finished — please review before submitting.",
                        )
                    }
                } finally {
                    _uiState.update { it.copy(isGenerating = false) }
                }
            }
            return
        }

        // Handle follow-up reply to a pending clarification question FIRST (never guesses recipient/text).
        val activeClarify = pendingClarification
        val effectivePrompt = if (activeClarify != null) {
            pendingClarification = null
            val combined = com.sarthi.app.refine.RequestRefiner.combineClarification(activeClarify, prompt)
            if (combined == null) {
                _uiState.update { it.copy(inputText = "", statusNotice = "Cancelled.") }
                return
            }
            combined
        } else {
            prompt
        }

        // Rule-based request refiner: clear commands run immediately (0 model calls);
        // incomplete commands ask ONE short question without calling any model.
        val refined = com.sarthi.app.refine.RequestRefiner.refine(effectivePrompt, contextHint)
        Log.i("Sarthi", "TIMING refine kind=${refined.javaClass.simpleName} elapsed=${when (refined) {
            is com.sarthi.app.refine.RefinedRequest.ClearFastAction -> refined.elapsedMs
            is com.sarthi.app.refine.RefinedRequest.ClearLocalCommand -> refined.elapsedMs
            is com.sarthi.app.refine.RefinedRequest.AskUser -> refined.elapsedMs
            is com.sarthi.app.refine.RefinedRequest.NeedsLightModel -> refined.elapsedMs
            is com.sarthi.app.refine.RefinedRequest.NormalChat -> refined.elapsedMs
        }}ms")
        if (refined is com.sarthi.app.refine.RefinedRequest.AskUser) {
            pendingClarification = refined
            if (!refined.partialRecipient.isNullOrBlank() || !refined.partialApp.isNullOrBlank()) {
                contextHint = contextHint.copy(
                    lastApp = refined.partialApp ?: contextHint.lastApp,
                    lastRecipient = refined.partialRecipient ?: contextHint.lastRecipient,
                )
            }
            _uiState.update { it.copy(inputText = "", statusNotice = refined.question) }
            viewModelScope.launch {
                val convId = ensureActiveConversationId(prompt)
                val now = System.currentTimeMillis()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = convId,
                        role = "user",
                        text = prompt,
                        source = "text",
                        createdAtMs = now,
                    ),
                )
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = convId,
                        role = "model",
                        text = ChatModelTag.attach("Local refiner (no model)", refined.question),
                        source = "text",
                        createdAtMs = now + 1,
                    ),
                )
                dao.touchConversation(convId, now + 1)
            }
            return
        }

        // Intercept deterministic Fast Actions (Layer 1 Direct API -> Layer 2 Quick Reply -> Layer 3 Deep Link)
        // BEFORE any LLM/planner call (zero quota used; safety gate still enforced for calls & messages).
        if (appContext != null && com.sarthi.app.fastactions.FastActionParser.parse(effectivePrompt) != null) {
            val parsedCmd = com.sarthi.app.fastactions.FastActionParser.parse(effectivePrompt)
            when (parsedCmd) {
                is com.sarthi.app.fastactions.FastActionCommand.SendWhatsApp ->
                    contextHint = contextHint.copy(lastApp = "whatsapp", lastRecipient = parsedCmd.target, lastAction = "message")
                is com.sarthi.app.fastactions.FastActionCommand.OpenInstagramChat ->
                    contextHint = contextHint.copy(lastApp = "instagram", lastRecipient = parsedCmd.username, lastAction = "message")
                is com.sarthi.app.fastactions.FastActionCommand.SendSms ->
                    contextHint = contextHint.copy(lastApp = "sms", lastRecipient = parsedCmd.target, lastAction = "message")
                is com.sarthi.app.fastactions.FastActionCommand.Call ->
                    contextHint = contextHint.copy(lastApp = "phone", lastRecipient = parsedCmd.target, lastAction = "call")
                else -> Unit
            }
            _uiState.update { it.copy(inputText = "", isGenerating = true, statusNotice = "Running fast action…") }
            generateJob = viewModelScope.launch {
                try {
                    val outcome = com.sarthi.app.fastactions.FastActionExecutor.tryExecute(appContext, effectivePrompt)
                    if (outcome.isHandled()) {
                        val convId = ensureActiveConversationId(effectivePrompt)
                        val now = System.currentTimeMillis()
                        val badge = when (outcome) {
                            is com.sarthi.app.fastactions.FastActionOutcome.Executed -> "Fast • ${outcome.layer.label} (no model)"
                            else -> "Fast action (no model)"
                        }
                        dao.upsertMessage(
                            ChatMessageEntity(
                                id = UUID.randomUUID().toString(),
                                conversationId = convId,
                                role = "user",
                                text = prompt,
                                source = "text",
                                createdAtMs = now,
                            ),
                        )
                        dao.upsertMessage(
                            ChatMessageEntity(
                                id = UUID.randomUUID().toString(),
                                conversationId = convId,
                                role = "model",
                                text = ChatModelTag.attach(badge, outcome.displaySummary()),
                                source = "text",
                                createdAtMs = now + 1,
                            ),
                        )
                        dao.touchConversation(convId, now + 1)
                        _uiState.update {
                            it.copy(
                                lastModelUsed = badge,
                                statusNotice = outcome.displaySummary(),
                            )
                        }
                        return@launch
                    }
                } finally {
                    _uiState.update { it.copy(isGenerating = false) }
                }
            }
            return
        }

        refreshProviderAvailability()
        val attachedB64 = _uiState.value.attachedImageBase64
        val configured = AutoModelRouter.configuredProvidersFrom(
            keyManager = keyManager,
            hasLegacyGeminiKey = legacyGeminiKey.isNotBlank(),
        )
        val effectiveSelectedModel = if (refined is com.sarthi.app.refine.RefinedRequest.NeedsLightModel &&
            AutoModelRouter.isAuto(_uiState.value.selectedModel)
        ) {
            GeminiRestClient.DEFAULT_PLANNER_MODEL // Use light model ONLY when rules can't parse the request.
        } else {
            _uiState.value.selectedModel
        }
        val decision = AutoModelRouter.route(
            selectedModel = effectiveSelectedModel,
            input = effectivePrompt,
            isPlanningOrResearchOrTask = false,
            hasImage = attachedB64 != null,
            isVoice = false,
            configuredProviders = configured,
        )

        if (decision.isUnavailable) {
            _uiState.update { it.copy(statusNotice = decision.reason) }
            return
        }

        if (decision.requiresPaidConfirm && !paidConfirmed && decision.provider != null) {
            _uiState.update {
                it.copy(
                    pendingPaidConfirm = PaidModelConfirmRequest(
                        provider = decision.provider,
                        model = decision.model,
                        reason = decision.reason,
                        prompt = prompt,
                        kind = PaidConfirmKind.CHAT,
                    ),
                )
            }
            return
        }

        // Simple local command: execute directly with ZERO model call and ZERO quota usage.
        val localMatch = decision.localCommand
        if (decision.tier == AutoRouteTier.LOCAL_COMMAND && localMatch != null) {
            _uiState.update {
                it.copy(
                    inputText = "",
                    attachedImageBase64 = null,
                    attachedImageName = null,
                    isGenerating = true,
                    lastModelUsed = AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL,
                    statusNotice = "Running local command (no model): ${localMatch.label}",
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
                            source = "text",
                            createdAtMs = now,
                        ),
                    )
                    val actionRes = SarthiAccessibilityService.executeAction(localMatch.action)
                    val replyBody = when (actionRes) {
                        is ActionResult.Success -> "Done: ${localMatch.label}."
                        is ActionResult.Blocked -> "Blocked by safety gate: ${actionRes.reason}"
                        is ActionResult.Denied -> "Denied: ${actionRes.reason}"
                        is ActionResult.Cancelled -> "Cancelled: ${actionRes.reason}"
                        is ActionResult.Error -> "Could not run locally: ${actionRes.message}"
                    }
                    dao.upsertMessage(
                        ChatMessageEntity(
                            id = UUID.randomUUID().toString(),
                            conversationId = convId,
                            role = "model",
                            text = ChatModelTag.attach(AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL, replyBody),
                            source = "text",
                            createdAtMs = now + 1,
                        ),
                    )
                    dao.touchConversation(convId, now + 1)
                    _uiState.update {
                        it.copy(
                            lastModelUsed = AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL,
                            statusNotice = "Used ${AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL} — ${localMatch.label}",
                        )
                    }
                } finally {
                    _uiState.update { it.copy(isGenerating = false) }
                }
            }
            return
        }

        val activeProvider = decision.provider ?: ProviderType.GEMINI
        val providerSecret = when (activeProvider) {
            ProviderType.GEMINI -> keyManager?.activeKeyFor(ProviderType.GEMINI)?.second ?: legacyGeminiKey
            ProviderType.OPENAI -> keyManager?.activeKeyFor(ProviderType.OPENAI)?.second.orEmpty()
        }
        if (providerSecret.isBlank()) {
            _uiState.update {
                it.copy(statusNotice = "Add your ${activeProvider.displayName} API key in Settings first.")
            }
            return
        }

        _uiState.update {
            it.copy(
                inputText = "",
                attachedImageBase64 = null,
                attachedImageName = null,
                isGenerating = true,
                statusNotice = "Using ${activeProvider.displayName} (${decision.model}) — ${decision.reason}",
            )
        }

        generateJob = viewModelScope.launch {
            try {
                val convId = ensureActiveConversationId(prompt)
                val now = System.currentTimeMillis()
                val storedUserText = if (com.sarthi.app.history.SensitiveTextFilter.containsSensitiveValue(prompt)) {
                    "[Sensitive input not stored]"
                } else {
                    prompt
                }
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = convId,
                        role = "user",
                        text = storedUserText,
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

                val attribution = com.sarthi.app.about.AppInfoConstants.formatForSystemPrompt()
                val capabilitiesPrompt = appContext?.let {
                    com.sarthi.app.capabilities.NexTeraCapabilities.formatForSystemPrompt(
                        com.sarthi.app.capabilities.NexTeraCapabilities.evaluateStatuses(it),
                    )
                }.orEmpty()
                val customInstructions = com.sarthi.app.data.CustomInstructionPolicy.formatForSystemPrompt(
                    customInstructionsStore?.loadAll().orEmpty(),
                )
                val knowledge = KnowledgeFormatter.formatForPrompt(knowledgeStore.loadEntries())
                val sysPrompt = buildString {
                    append("You are NexTera, a concise, helpful personal Android assistant. Reply in the user's language (English/Hindi/Hinglish). Format lists, code, and comparisons cleanly in Markdown.")
                    append("\n\n")
                    append(attribution)
                    if (capabilitiesPrompt.isNotBlank()) append("\n\n$capabilitiesPrompt")
                    if (customInstructions.isNotBlank()) append("\n\n$customInstructions")
                    if (knowledge.isNotBlank()) append("\n\n$knowledge")
                }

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

                if (activeProvider == ProviderType.OPENAI) {
                    val unifiedMsgs = buildList {
                        if (summary.isNotBlank()) {
                            add(UnifiedChatMessage("user", "Earlier summary:\n$summary"))
                        }
                        val lastUserIdx = slice.recentMessages.indexOfLast { it.role == "user" }
                        slice.recentMessages.forEachIndexed { idx, m ->
                            add(
                                UnifiedChatMessage(
                                    role = if (m.role == "model") "assistant" else "user",
                                    text = ChatModelTag.bodyOnly(m.text),
                                    imageBase64 = if (idx == lastUserIdx) attachedB64 else null,
                                ),
                            )
                        }
                    }
                    when (
                        val resp = OpenAiProviderClient().generate(
                            apiKey = providerSecret,
                            model = decision.model,
                            systemPrompt = sysPrompt,
                            messages = unifiedMsgs,
                        )
                    ) {
                        is UnifiedResponse.Success -> {
                            dao.updateMessageText(modelMsgId, ChatModelTag.attach(resp.model, resp.text))
                            dao.touchConversation(convId, System.currentTimeMillis())
                            _uiState.update {
                                it.copy(
                                    lastModelUsed = resp.model,
                                    statusNotice = "Used OpenAI (${resp.model}) — ${decision.reason}",
                                )
                            }
                        }
                        is UnifiedResponse.RateLimited -> {
                            dao.updateMessageText(modelMsgId, ChatModelTag.attach(decision.model, "Rate limited (429): ${resp.message}"))
                            _uiState.update { it.copy(statusNotice = resp.message) }
                        }
                        is UnifiedResponse.InvalidKey -> {
                            dao.updateMessageText(modelMsgId, ChatModelTag.attach(decision.model, "Invalid OpenAI key: ${resp.message}"))
                            _uiState.update { it.copy(statusNotice = resp.message) }
                        }
                        is UnifiedResponse.Error -> {
                            dao.updateMessageText(modelMsgId, ChatModelTag.attach(decision.model, "Error: ${resp.message}"))
                            _uiState.update { it.copy(statusNotice = resp.message) }
                        }
                    }
                    return@launch
                }

                val client = GeminiRestClient(thinkingLevelOverride = "low")
                // Summarize older turns cleanly to preserve context while saving quota.
                if (slice.messagesToSummarize.isNotEmpty() && slice.messagesToSummarize.size >= 4) {
                    val oldText = slice.messagesToSummarize.joinToString("\n") {
                        "${it.role}: ${ChatModelTag.bodyOnly(it.text).take(240)}"
                    }
                    client.summarizeChatHistory(
                        apiKey = providerSecret,
                        existingSummary = summary,
                        oldTurnsText = oldText,
                        model = GeminiRestClient.DEFAULT_PLANNER_MODEL,
                    )?.let { updatedSummary ->
                        summary = updatedSummary
                        dao.updateSummary(convId, summary, System.currentTimeMillis())
                    }
                }

                val contents = ChatContextBuilder.buildContentsJson(
                    summaryText = summary,
                    recentMessages = slice.recentMessages,
                    latestImageBase64Jpeg = attachedB64,
                )

                val effectiveFallback = when {
                    AutoModelRouter.isAuto(_uiState.value.selectedModel) && decision.tier == AutoRouteTier.LITE ->
                        GeminiRestClient.FALLBACK_PLANNER_MODEL // Retry on Flash before any action has run.
                    decision.model == GeminiRestClient.FALLBACK_PLANNER_MODEL ->
                        GeminiRestClient.DEFAULT_PLANNER_MODEL
                    else -> _uiState.value.fallbackModel
                }

                var actualModel = decision.model
                val acc = StringBuilder()
                client.streamChatReply(
                    apiKey = providerSecret,
                    model = decision.model,
                    fallbackModel = effectiveFallback,
                    systemInstruction = sysPrompt,
                    contents = contents,
                ).collect { event ->
                    when (event) {
                        is StreamChatEvent.Delta -> {
                            acc.append(event.text)
                            dao.updateMessageText(modelMsgId, ChatModelTag.attach(actualModel, acc.toString()))
                        }

                        is StreamChatEvent.ModelSwitched -> {
                            actualModel = event.model
                            _uiState.update {
                                it.copy(
                                    lastModelUsed = actualModel,
                                    statusNotice = "Switched to ${event.model} (${event.reason})",
                                )
                            }
                        }

                        is StreamChatEvent.Completed -> {
                            actualModel = event.modelUsed.ifBlank { actualModel }
                            val finalText = event.fullText.ifBlank { acc.toString() }.ifBlank { "(Empty reply)" }
                            dao.updateMessageText(modelMsgId, ChatModelTag.attach(actualModel, finalText))
                            dao.touchConversation(convId, System.currentTimeMillis())
                            _uiState.update {
                                it.copy(
                                    lastModelUsed = actualModel,
                                    statusNotice = "Used $actualModel — ${decision.reason}",
                                )
                            }
                        }

                        is StreamChatEvent.Error -> {
                            val msg = if (acc.isNotEmpty()) "${acc}\n\n[Error: ${event.message}]" else "Error: ${event.message}"
                            dao.updateMessageText(modelMsgId, ChatModelTag.attach(actualModel, msg))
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
        if (!com.sarthi.app.gemini.ImageGenerationHelper.isConfigured(context, apiKey)) {
            _uiState.update { it.copy(statusNotice = "Add Cloudflare Image AI or Gemini API key in Settings first.") }
            return
        }

        // Intercept "read this aloud" / "make audio of this" requests and use shared GeminiTtsClient.
        val (wantsAudio, explicitText) = com.sarthi.app.tts.ChatAudioIntentParser.parseRequest(prompt)
        if (wantsAudio && appContext != null) {
            generateAudioInChat(appContext, apiKey, prompt, explicitText)
            return
        }

        val attachedB64 = _uiState.value.attachedImageBase64
        val appCtx = context.applicationContext
        val providerLabel = com.sarthi.app.gemini.ImageGenerationHelper.activeProviderSummary(appCtx, apiKey)
        _uiState.update {
            it.copy(
                inputText = "",
                attachedImageBase64 = null,
                attachedImageName = null,
                isGenerating = true,
                statusNotice = "Generating image ($providerLabel)…",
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
                        text = "Generating image…",
                        source = "text",
                        createdAtMs = now + 1,
                    ),
                )
                when (
                    val res = com.sarthi.app.gemini.ImageGenerationHelper.generateAndSave(
                        context = appCtx,
                        geminiApiKey = apiKey,
                        prompt = prompt,
                        referenceImageBase64 = attachedB64,
                    )
                ) {
                    is com.sarthi.app.gemini.SharedImageGenOutcome.Success -> {
                        dao.updateMessageText(
                            placeholderId,
                            NanoBananaImageClient.formatChatMessageWithImage(res.file.absolutePath, res.caption),
                        )
                        dao.touchConversation(convId, System.currentTimeMillis())
                        _uiState.update { it.copy(statusNotice = "Image ready (${res.modelUsed}).") }
                    }
                    is com.sarthi.app.gemini.SharedImageGenOutcome.Failure -> {
                        dao.updateMessageText(placeholderId, "Image generation error: ${res.message}")
                        _uiState.update { it.copy(statusNotice = res.message) }
                    }
                }
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    private fun generateAudioInChat(
        context: Context,
        apiKey: String,
        userPrompt: String,
        explicitText: String?,
    ) {
        _uiState.update { it.copy(inputText = "", isGenerating = true, statusNotice = "Generating audio…") }
        generateJob = viewModelScope.launch {
            try {
                val convId = ensureActiveConversationId("Audio: $userPrompt")
                val targetText = explicitText ?: dao.getMessages(convId)
                    .lastOrNull {
                        val body = ChatModelTag.bodyOnly(it.text)
                        it.role == "model" &&
                            com.sarthi.app.tts.ChatAudioIntentParser.parseChatMessage(body) == null &&
                            NanoBananaImageClient.parseChatMessageImage(body) == null &&
                            body.isNotBlank() &&
                            body != "…"
                    }?.text
                    ?.let { ChatModelTag.bodyOnly(it) }
                    ?.trim()
                    .orEmpty()
                if (targetText.isEmpty()) {
                    _uiState.update { it.copy(statusNotice = "No text found to read aloud. Reply with text first or type 'read aloud: your text'.") }
                    return@launch
                }
                val now = System.currentTimeMillis()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = convId,
                        role = "user",
                        text = userPrompt,
                        source = "text",
                        createdAtMs = now,
                    ),
                )
                val placeholderId = UUID.randomUUID().toString()
                dao.upsertMessage(
                    ChatMessageEntity(
                        id = placeholderId,
                        conversationId = convId,
                        role = "model",
                        text = "Generating audio…",
                        source = "text",
                        createdAtMs = now + 1,
                    ),
                )
                val parts = com.sarthi.app.tts.TtsScriptChunker.split(targetText)
                val ttsClient = com.sarthi.app.tts.GeminiTtsClient()
                val pcmChunks = mutableListOf<ByteArray>()
                for ((idx, part) in parts.withIndex()) {
                    _uiState.update { it.copy(statusNotice = "Generating audio (${idx + 1}/${parts.size})…") }
                    when (val res = ttsClient.synthesizeChunk(apiKey, part)) {
                        is com.sarthi.app.tts.TtsChunkResult.Success -> pcmChunks.add(res.rawAudioBytes)
                        is com.sarthi.app.tts.TtsChunkResult.Failure -> {
                            dao.updateMessageText(placeholderId, "Audio error: ${res.message}")
                            _uiState.update { it.copy(statusNotice = res.message) }
                            return@launch
                        }
                    }
                }
                val wavBytes = com.sarthi.app.tts.WavAudioHelper.joinChunksToWav(pcmChunks)
                val wavFile = withContext(Dispatchers.IO) {
                    com.sarthi.app.tts.WavAudioHelper.saveTempWav(context, wavBytes, prefix = "chat_tts")
                }
                dao.updateMessageText(
                    placeholderId,
                    com.sarthi.app.tts.ChatAudioIntentParser.formatChatMessage(
                        wavFile.absolutePath,
                        "Read aloud (${parts.size} part${if (parts.size == 1) "" else "s"})",
                    ),
                )
                dao.touchConversation(convId, System.currentTimeMillis())
                _uiState.update { it.copy(statusNotice = "Audio ready.") }
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    /**
     * Runs a phone automation task ("Do this") directly from the chat thread
     * with live progress updates persisted as a message in the conversation.
     */
    fun runTaskFromChat(paidConfirmed: Boolean = false) {
        val rawGoal = _uiState.value.inputText.trim()
        if (rawGoal.isEmpty() || _uiState.value.isTaskRunning) return

        val matchedRoutine = routinesStore?.findByTrigger(rawGoal)
        val goal = matchedRoutine?.goal ?: rawGoal
        if (matchedRoutine != null) {
            _uiState.update {
                it.copy(
                    inputText = goal,
                    statusNotice = "Running routine \"${matchedRoutine.name}\" (risky steps still require approval).",
                )
            }
        }

        if (appContext != null && com.sarthi.app.fastactions.FastActionParser.parse(goal) != null) {
            _uiState.update { it.copy(inputText = "", isTaskRunning = true, statusNotice = "Running fast action…") }
            taskJob = viewModelScope.launch {
                try {
                    val outcome = com.sarthi.app.fastactions.FastActionExecutor.tryExecute(appContext, goal)
                    if (outcome.isHandled()) {
                        val convId = ensureActiveConversationId(goal)
                        val now = System.currentTimeMillis()
                        val badge = when (outcome) {
                            is com.sarthi.app.fastactions.FastActionOutcome.Executed -> "Fast • ${outcome.layer.label} (no model)"
                            else -> "Fast action (no model)"
                        }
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
                        dao.upsertMessage(
                            ChatMessageEntity(
                                id = UUID.randomUUID().toString(),
                                conversationId = convId,
                                role = "task",
                                text = ChatModelTag.attach(badge, outcome.displaySummary()),
                                source = "text",
                                createdAtMs = now + 1,
                            ),
                        )
                        dao.touchConversation(convId, now + 1)
                        _uiState.update {
                            it.copy(
                                lastModelUsed = badge,
                                statusNotice = outcome.displaySummary(),
                            )
                        }
                        return@launch
                    }
                } finally {
                    _uiState.update { it.copy(isTaskRunning = false) }
                }
            }
            return
        }

        refreshProviderAvailability()
        val legacyGeminiKey = apiKeyStore.loadKey().orEmpty()
        val configured = AutoModelRouter.configuredProvidersFrom(
            keyManager = keyManager,
            hasLegacyGeminiKey = legacyGeminiKey.isNotBlank(),
        )
        val decision = AutoModelRouter.route(
            selectedModel = _uiState.value.selectedModel,
            input = goal,
            isPlanningOrResearchOrTask = true,
            hasImage = false,
            isVoice = false,
            configuredProviders = configured,
        )

        val localMatch = decision.localCommand
        if (decision.tier == AutoRouteTier.LOCAL_COMMAND && localMatch != null) {
            _uiState.update {
                it.copy(
                    inputText = "",
                    isTaskRunning = true,
                    lastModelUsed = AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL,
                    statusNotice = "Running local command (no model): ${localMatch.label}",
                )
            }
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
                    val actionRes = SarthiAccessibilityService.executeAction(localMatch.action)
                    val summary = when (actionRes) {
                        is ActionResult.Success -> "Done: ${localMatch.label}."
                        is ActionResult.Blocked -> "Blocked by safety gate: ${actionRes.reason}"
                        is ActionResult.Denied -> "Denied: ${actionRes.reason}"
                        is ActionResult.Cancelled -> "Cancelled: ${actionRes.reason}"
                        is ActionResult.Error -> "Could not run locally: ${actionRes.message}"
                    }
                    dao.upsertMessage(
                        ChatMessageEntity(
                            id = UUID.randomUUID().toString(),
                            conversationId = convId,
                            role = "task",
                            text = ChatModelTag.attach(AutoModelRouter.LOCAL_COMMAND_MODEL_LABEL, summary),
                            source = "text",
                            createdAtMs = now + 1,
                        ),
                    )
                    dao.touchConversation(convId, now + 1)
                } finally {
                    _uiState.update { it.copy(isTaskRunning = false) }
                }
            }
            return
        }

        if (decision.isUnavailable) {
            _uiState.update { it.copy(statusNotice = decision.reason) }
            return
        }
        if (decision.provider == ProviderType.OPENAI) {
            _uiState.update {
                it.copy(statusNotice = "Phone automation tasks currently require a Gemini API key. Select Auto or a Gemini model.")
            }
            return
        }
        if (decision.requiresPaidConfirm && !paidConfirmed && decision.provider != null) {
            _uiState.update {
                it.copy(
                    pendingPaidConfirm = PaidModelConfirmRequest(
                        provider = decision.provider,
                        model = decision.model,
                        reason = decision.reason,
                        prompt = goal,
                        kind = PaidConfirmKind.TASK,
                    ),
                )
            }
            return
        }

        val apiKey = keyManager?.activeKeyFor(ProviderType.GEMINI)?.second ?: legacyGeminiKey
        if (apiKey.isBlank()) {
            _uiState.update { it.copy(statusNotice = "Add your Gemini API key in Settings first.") }
            return
        }
        val primaryModel = decision.model
        val taskFallback = if (primaryModel == GeminiRestClient.FALLBACK_PLANNER_MODEL) {
            GeminiRestClient.DEFAULT_PLANNER_MODEL
        } else {
            _uiState.value.fallbackModel
        }

        _uiState.update {
            it.copy(
                inputText = "",
                isTaskRunning = true,
                lastModelUsed = primaryModel,
                statusNotice = "Running task with $primaryModel (${decision.reason})",
            )
        }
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
                        text = ChatModelTag.attach(primaryModel, "Starting task: $goal…"),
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
                    primaryModel = primaryModel,
                    fallbackModel = taskFallback,
                    taskStateStore = taskStateStore,
                    interruptChecker = interruptChecker,
                    subtaskPlanner = SubtaskPlanner(stepClient, primaryModel, taskFallback),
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
                        _uiState.update { it.copy(lastModelUsed = st.activeModel) }
                        viewModelScope.launch { dao.updateMessageText(progressMsgId, ChatModelTag.attach(st.activeModel, lines)) }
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
        private val routinesStore: com.sarthi.app.extras.FileRoutinesStore? = null,
        private val customInstructionsStore: com.sarthi.app.data.FileCustomInstructionsStore? = null,
        private val appContext: Context? = null,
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
            routinesStore = routinesStore,
            customInstructionsStore = customInstructionsStore,
            appContext = appContext,
        ) as T
    }
}
