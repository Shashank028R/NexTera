package com.sarthi.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import com.sarthi.app.chat.ChatDatabase
import com.sarthi.app.chat.ChatScreen
import com.sarthi.app.chat.ChatViewModel
import com.sarthi.app.extras.ExtrasScreen
import com.sarthi.app.extras.ExtrasViewModel
import com.sarthi.app.extras.FileRemindersStore
import com.sarthi.app.extras.FileRoutinesStore
import com.sarthi.app.extras.ShareIntentHelper
import com.sarthi.app.files.FileTempStore
import com.sarthi.app.files.FilesScreen
import com.sarthi.app.files.FilesViewModel
import com.sarthi.app.providers.ProviderViewModel
import com.sarthi.app.research.FileResearchStore
import com.sarthi.app.research.ResearchScreen
import com.sarthi.app.research.ResearchViewModel
import com.sarthi.app.data.EncryptedApiKeyStore
import com.sarthi.app.data.FileKnowledgeStore
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.gemini.LiveProtocol
import com.sarthi.app.gemini.RequestCounter
import com.sarthi.app.notifications.NexTeraNotificationListenerService
import com.sarthi.app.ui.HistoryScreen
import com.sarthi.app.ui.HomeScreen
import com.sarthi.app.ui.LiveVoiceScreen
import com.sarthi.app.ui.MainViewModel
import com.sarthi.app.ui.ModelSettings
import com.sarthi.app.ui.NexTeraParticleBackground
import com.sarthi.app.ui.SarthiScreen
import com.sarthi.app.ui.SarthiTheme
import com.sarthi.app.ui.SettingsScreen
import com.sarthi.app.voice.ScreenShareService
import com.sarthi.app.voice.ScreenShareStateHolder
import com.sarthi.app.voice.VoiceForegroundService
import com.sarthi.app.voice.VoiceSessionManager

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val modelPrefs = applicationContext.getSharedPreferences("nextera_model_prefs", MODE_PRIVATE)
        val taskStore = FileTaskStateStore.create(applicationContext)
        val knowledgeStore = FileKnowledgeStore.create(applicationContext)
        val interruptChecker = AndroidInterruptChecker(
            context = applicationContext,
            userTouchedFlag = { SarthiAccessibilityService.consumeUserTouchFlag() },
        )
        MainViewModel.Factory(
            apiKeyStore = EncryptedApiKeyStore.create(applicationContext),
            geminiRestClient = GeminiRestClient(),
            taskStateStore = taskStore,
            knowledgeStore = knowledgeStore,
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
                    thinkingLevel = modelPrefs.getString("thinking_level", GeminiRestClient.DEFAULT_THINKING_LEVEL)
                        ?: GeminiRestClient.DEFAULT_THINKING_LEVEL,
                )
            },
            saveModelConfig = { settings ->
                modelPrefs.edit()
                    .putString("planner_model", settings.plannerModel)
                    .putString("fallback_model", settings.fallbackModel)
                    .putString("live_model", settings.liveModel)
                    .putString("live_voice_name", settings.liveVoiceName)
                    .putString("thinking_level", settings.thinkingLevel)
                    .apply()
            },
            logEvent = { message -> Log.i(TAG, message) },
        )
    }

    private val chatViewModel: ChatViewModel by viewModels {
        val modelPrefs = applicationContext.getSharedPreferences("nextera_model_prefs", MODE_PRIVATE)
        ChatViewModel.Factory(
            dao = ChatDatabase.getInstance(applicationContext).chatDao(),
            apiKeyStore = EncryptedApiKeyStore.create(applicationContext),
            knowledgeStore = FileKnowledgeStore.create(applicationContext),
            taskStateStore = FileTaskStateStore.create(applicationContext),
            interruptChecker = AndroidInterruptChecker(
                context = applicationContext,
                userTouchedFlag = { SarthiAccessibilityService.consumeUserTouchFlag() },
            ),
            defaultModel = modelPrefs.getString("planner_model", GeminiRestClient.DEFAULT_PLANNER_MODEL)
                ?: GeminiRestClient.DEFAULT_PLANNER_MODEL,
            defaultFallbackModel = modelPrefs.getString("fallback_model", GeminiRestClient.FALLBACK_PLANNER_MODEL)
                ?: GeminiRestClient.FALLBACK_PLANNER_MODEL,
        )
    }

    private val researchViewModel: ResearchViewModel by viewModels {
        val modelPrefs = applicationContext.getSharedPreferences("nextera_model_prefs", MODE_PRIVATE)
        ResearchViewModel.Factory(
            appContext = applicationContext,
            apiKeyStore = EncryptedApiKeyStore.create(applicationContext),
            store = FileResearchStore.create(applicationContext),
            primaryModel = modelPrefs.getString("planner_model", GeminiRestClient.DEFAULT_PLANNER_MODEL)
                ?: GeminiRestClient.DEFAULT_PLANNER_MODEL,
            fallbackModel = modelPrefs.getString("fallback_model", GeminiRestClient.FALLBACK_PLANNER_MODEL)
                ?: GeminiRestClient.FALLBACK_PLANNER_MODEL,
        )
    }

    private val extrasViewModel: ExtrasViewModel by viewModels {
        val modelPrefs = applicationContext.getSharedPreferences("nextera_model_prefs", MODE_PRIVATE)
        ExtrasViewModel.Factory(
            appContext = applicationContext,
            apiKeyStore = EncryptedApiKeyStore.create(applicationContext),
            routinesStore = FileRoutinesStore.create(applicationContext),
            remindersStore = FileRemindersStore.create(applicationContext),
            primaryModel = modelPrefs.getString("planner_model", GeminiRestClient.DEFAULT_PLANNER_MODEL)
                ?: GeminiRestClient.DEFAULT_PLANNER_MODEL,
            fallbackModel = modelPrefs.getString("fallback_model", GeminiRestClient.FALLBACK_PLANNER_MODEL)
                ?: GeminiRestClient.FALLBACK_PLANNER_MODEL,
        )
    }

    private val filesViewModel: FilesViewModel by viewModels {
        FilesViewModel.Factory(applicationContext)
    }

    private val providerViewModel: ProviderViewModel by viewModels {
        val modelPrefs = applicationContext.getSharedPreferences("nextera_model_prefs", MODE_PRIVATE)
        ProviderViewModel.Factory(
            appContext = applicationContext,
            syncLegacyModelPrefs = { jobCfg ->
                modelPrefs.edit()
                    .putString("planner_model", jobCfg.plannerModel)
                    .putString("chat_model", jobCfg.chatModel)
                    .putString("research_model", jobCfg.researchModel)
                    .putString("live_model", jobCfg.voiceModel)
                    .apply()
            },
        )
    }

    private var pendingShortcutVoiceStart by mutableStateOf(false)
    private var openKeyboardRequest by mutableStateOf(0)
    private var pendingScreenShareConsent by mutableStateOf(0)
    private var pendingSharedText by mutableStateOf<String?>(null)
    private var pendingSharedImageUri by mutableStateOf<Uri?>(null)

    private fun captureShareIntent(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_SEND) return
        val mime = incoming.type.orEmpty()
        if (mime.startsWith("text/")) {
            val formatted = ShareIntentHelper.formatSharedText(
                incoming.getStringExtra(Intent.EXTRA_SUBJECT),
                incoming.getStringExtra(Intent.EXTRA_TEXT),
            )
            if (formatted.isNotEmpty()) pendingSharedText = formatted
        } else if (mime.startsWith("image/")) {
            @Suppress("DEPRECATION")
            val uri = incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (uri != null) pendingSharedImageUri = uri
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureShareIntent(intent)
        if (isVoiceStartIntent(intent)) {
            pendingShortcutVoiceStart = true
        }
        if (intent.action == ACTION_OPEN_KEYBOARD) {
            openKeyboardRequest++
        }
        if (intent.action == ACTION_REQUEST_SCREEN_SHARE) {
            pendingScreenShareConsent++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        RequestCounter.init(applicationContext)
        // Phase 19: Guarantee no stale extracted temp files survive across app restarts.
        FileTempStore.create(applicationContext.filesDir).clearAll()
        captureShareIntent(intent)
        if (isVoiceStartIntent(intent)) {
            pendingShortcutVoiceStart = true
        }
        if (intent?.action == ACTION_OPEN_KEYBOARD) {
            openKeyboardRequest++
        }
        if (intent?.action == ACTION_REQUEST_SCREEN_SHARE) {
            pendingScreenShareConsent++
        }
        Log.i(TAG, "MainActivity started")

        setContent {
            SarthiTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val voiceState by VoiceSessionManager.uiState.collectAsStateWithLifecycle()
                val shareStats by ScreenShareStateHolder.stats.collectAsStateWithLifecycle()
                val voiceResultCard by VoiceSessionManager.latestResultCard.collectAsStateWithLifecycle()
                val dailyRequestCount by RequestCounter.todayCount.collectAsStateWithLifecycle()
                val dailyRequestBudget by RequestCounter.dailyBudget.collectAsStateWithLifecycle()
                val quotaDashboard by RequestCounter.dashboard.collectAsStateWithLifecycle()
                LaunchedEffect(pendingSharedText, pendingSharedImageUri) {
                    val text = pendingSharedText
                    val img = pendingSharedImageUri
                    if (text != null || img != null) {
                        if (text != null) {
                            chatViewModel.onInputChanged(text)
                            pendingSharedText = null
                        }
                        if (img != null) {
                            chatViewModel.attachImage(this@MainActivity, img)
                            pendingSharedImageUri = null
                        }
                        viewModel.openChat()
                    }
                }
                val mediaProjectionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult(),
                ) { result ->
                    if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                        ScreenShareService.start(this, result.resultCode, result.data!!)
                    } else {
                        Log.i(TAG, "MediaProjection consent denied by user")
                    }
                }
                val requestScreenShare: () -> Unit = {
                    if (voiceState.isScreenSharing) {
                        ScreenShareService.stop(this)
                    } else {
                        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                    }
                }
                LaunchedEffect(pendingScreenShareConsent) {
                    if (pendingScreenShareConsent > 0 && !voiceState.isScreenSharing) {
                        requestScreenShare()
                    }
                }
                val copyResultText: (String) -> Unit = { text ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("NexTera Result", text))
                    Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
                }
                val shareResultText: (String) -> Unit = { text ->
                    runCatching {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        startActivity(Intent.createChooser(sendIntent, "Share NexTera result"))
                    }
                }
                val openSafeUrl: (String) -> Unit = { url ->
                    if (url.startsWith("https://") || url.startsWith("http://")) {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    }
                }
                val serviceConnected by SarthiAccessibilityService.isConnected.collectAsStateWithLifecycle()
                var enabledInSettings by remember {
                    mutableStateOf(SarthiAccessibilityService.isEnabledInSettings(this))
                }
                var notificationAccessEnabled by remember {
                    mutableStateOf(NexTeraNotificationListenerService.isEnabledInSettings(this))
                }
                var callingPermissionsGranted by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
                            ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED,
                    )
                }
                val callingPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) {
                    callingPermissionsGranted =
                        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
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
                            notificationAccessEnabled = NexTeraNotificationListenerService.isEnabledInSettings(this@MainActivity)
                            callingPermissionsGranted =
                                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
                                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                            notificationsGranted = ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) == PackageManager.PERMISSION_GRANTED
                            viewModel.refreshPersistedState()
                            RequestCounter.refresh()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val startVoiceWithPermissions: () -> Unit = {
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
                }

                // Auto-start voice when opened via Quick Settings tile or app shortcut.
                LaunchedEffect(pendingShortcutVoiceStart) {
                    if (pendingShortcutVoiceStart) {
                        pendingShortcutVoiceStart = false
                        startVoiceWithPermissions()
                    }
                }

                // Show collapsible bottom bar while Live Voice is active; static STOP pill when idle.
                LaunchedEffect(
                    voiceState.isRunning,
                    voiceState.isScreenSharing,
                    voiceState.isMuted,
                    voiceState.isSpeaking,
                    voiceState.lastModelTranscript,
                    voiceState.lastUserTranscript,
                    uiState.taskState.status,
                    uiState.taskState.currentStep,
                ) {
                    val taskActive = uiState.taskState.status == com.sarthi.app.agent.TaskStatus.RUNNING
                    val statusText = when {
                        taskActive -> "Step ${uiState.taskState.currentStep}"
                        voiceState.isSpeaking -> "Speaking"
                        voiceState.isScreenSharing -> "Sharing"
                        voiceState.isRunning -> "Live"
                        else -> null
                    }
                    val caption = voiceState.lastModelTranscript.takeIf { it.isNotBlank() }
                        ?: voiceState.lastUserTranscript.takeIf { it.isNotBlank() }
                    val animating = voiceState.isRunning &&
                        (voiceState.isSpeaking || taskActive || voiceState.isScreenSharing || !voiceState.isMuted)
                    if (voiceState.isRunning) {
                        SarthiAccessibilityService.updateVoiceBottomBar(
                            visible = true,
                            isScreenSharing = voiceState.isScreenSharing,
                            isMuted = voiceState.isMuted,
                            statusText = statusText,
                            captionText = caption,
                            isAnimating = animating,
                        )
                    } else {
                        SarthiAccessibilityService.updateVoiceBottomBar(
                            visible = false,
                            isScreenSharing = false,
                            isMuted = false,
                            statusText = null,
                        )
                        SarthiAccessibilityService.updateOverlayPill(statusText, taskActive)
                    }
                }

                BackHandler(enabled = uiState.currentScreen != SarthiScreen.HOME) {
                    viewModel.navigateHome()
                }

                NexTeraParticleBackground(
                    intensity = if (voiceState.isRunning) {
                        0.9f + voiceState.audioLevel.coerceIn(0f, 1f) * 0.45f
                    } else {
                        1f
                    },
                ) {
                AnimatedContent(
                    targetState = uiState.currentScreen to voiceState.isRunning,
                    transitionSpec = {
                        val forward = targetState.first != SarthiScreen.HOME || (initialState.first == SarthiScreen.HOME && targetState.second)
                        val slideOffset: (Int) -> Int = { fullWidth -> if (forward) fullWidth / 12 else -fullWidth / 12 }
                        (fadeIn(animationSpec = tween(260)) + slideInHorizontally(animationSpec = tween(280), initialOffsetX = slideOffset))
                            .togetherWith(
                                fadeOut(animationSpec = tween(200)) + slideOutHorizontally(animationSpec = tween(220), targetOffsetX = { -slideOffset(it) }),
                            )
                    },
                    label = "screenTransition",
                ) { (screen, isVoiceRunning) ->
                when (screen) {
                    SarthiScreen.HOME -> {
                        if (isVoiceRunning) {
                            LiveVoiceScreen(
                                voiceState = voiceState,
                                shareStats = shareStats,
                                taskState = uiState.taskState,
                                pausedTask = uiState.persistedActiveTask,
                                taskInput = uiState.taskInput,
                                onTaskInputChanged = viewModel::onTaskInputChanged,
                                onRunTask = viewModel::runTask,
                                onToggleScreenShare = requestScreenShare,
                                onToggleWatchAndGuide = { VoiceSessionManager.toggleWatchAndGuide() },
                                onResumeTask = viewModel::resumeTask,
                                onDiscardPausedTask = viewModel::discardPausedTask,
                                onToggleMute = { VoiceSessionManager.toggleMute() },
                                onEndVoice = { VoiceForegroundService.stop(this@MainActivity) },
                                onOpenSettings = viewModel::openSettings,
                                onOpenHistory = viewModel::openHistory,
                                initialShowKeyboard = openKeyboardRequest > 0,
                            )
                        } else {
                            HomeScreen(
                                hasSavedKey = uiState.hasSavedKey,
                                isAccessibilityEnabled = serviceConnected || enabledInSettings,
                                isNotificationAccessEnabled = notificationAccessEnabled,
                                callingPermissionsGranted = callingPermissionsGranted,
                                notificationsGranted = notificationsGranted,
                                dailyRequestCount = dailyRequestCount,
                                dailyRequestBudget = dailyRequestBudget,
                                quotaDashboard = quotaDashboard,
                                onOpenAiStudioLimits = {
                                    openSafeUrl(RequestCounter.AI_STUDIO_RATE_LIMITS_URL)
                                },
                                voiceState = voiceState,
                                taskInput = uiState.taskInput,
                                userReplyInput = uiState.userReplyInput,
                                taskState = uiState.taskState,
                                latestResultCard = uiState.latestResultCard ?: voiceResultCard,
                                pausedTask = uiState.persistedActiveTask,
                                onStartVoice = startVoiceWithPermissions,
                                onStopVoice = { VoiceForegroundService.stop(this@MainActivity) },
                                onTaskInputChanged = viewModel::onTaskInputChanged,
                                onUserReplyInputChanged = viewModel::onUserReplyInputChanged,
                                onRunTask = viewModel::runTask,
                                onStopTask = viewModel::stopTask,
                                onResumeTask = viewModel::resumeTask,
                                onDiscardPausedTask = viewModel::discardPausedTask,
                                onSubmitReply = viewModel::submitUserReply,
                                onClearLog = viewModel::clearTaskLog,
                                onOpenChat = viewModel::openChat,
                                onOpenResearch = viewModel::openResearch,
                                onOpenFiles = viewModel::openFiles,
                                onOpenExtras = viewModel::openExtras,
                                onCopyResult = copyResultText,
                                onShareResult = shareResultText,
                                onOpenResultLink = openSafeUrl,
                                onRetryResult = viewModel::retryGoal,
                                onDismissResult = {
                                    viewModel.dismissResultCard()
                                    VoiceSessionManager.dismissResultCard()
                                },
                                onOpenSettings = viewModel::openSettings,
                                onOpenHistory = viewModel::openHistory,
                                onOpenAccessibilitySettings = {
                                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                },
                                onOpenNotificationAccessSettings = {
                                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                },
                                onRequestCallingPermissions = {
                                    callingPermissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.READ_CONTACTS,
                                            Manifest.permission.CALL_PHONE,
                                        ),
                                    )
                                },
                                onRequestNotifications = {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                            )
                        }
                    }

                    SarthiScreen.CHAT -> {
                        val chatState by chatViewModel.uiState.collectAsStateWithLifecycle()
                        val chatConversations by chatViewModel.conversations.collectAsStateWithLifecycle()
                        val chatMessages by chatViewModel.messages.collectAsStateWithLifecycle()
                        ChatScreen(
                            uiState = chatState,
                            conversations = chatConversations,
                            messages = chatMessages,
                            onInputChanged = chatViewModel::onInputChanged,
                            onSearchChanged = chatViewModel::onSearchQueryChanged,
                            onSelectModel = chatViewModel::selectModel,
                            onSelectConversation = chatViewModel::selectConversation,
                            onNewConversation = chatViewModel::createNewConversation,
                            onRenameConversation = chatViewModel::renameConversation,
                            onDeleteConversation = chatViewModel::deleteConversation,
                            onAttachImage = chatViewModel::attachImage,
                            onClearImage = chatViewModel::clearAttachedImage,
                            onSend = chatViewModel::sendMessage,
                            onImagine = { chatViewModel.generateImage(this@MainActivity) },
                            onDoThis = chatViewModel::runTaskFromChat,
                            onStop = chatViewModel::stopGenerating,
                            onStartVoice = startVoiceWithPermissions,
                            onBack = viewModel::navigateHome,
                        )
                    }

                    SarthiScreen.RESEARCH -> {
                        val researchState by researchViewModel.uiState.collectAsStateWithLifecycle()
                        ResearchScreen(
                            uiState = researchState,
                            dailyRequestCount = dailyRequestCount,
                            onTopicChanged = researchViewModel::onTopicChanged,
                            onQuestionCountChanged = researchViewModel::onQuestionCountChanged,
                            onStartResearch = researchViewModel::startResearch,
                            onCancelResearch = researchViewModel::cancelResearch,
                            onSelectReport = researchViewModel::selectReport,
                            onDeleteReport = researchViewModel::deleteReport,
                            onExportMarkdown = researchViewModel::exportMarkdown,
                            onExportPdf = researchViewModel::exportPdf,
                            onOpenUrl = openSafeUrl,
                            onOpenChromeSearch = { q ->
                                openSafeUrl("https://www.google.com/search?q=${Uri.encode(q)}")
                            },
                            onBack = viewModel::navigateHome,
                        )
                    }

                    SarthiScreen.FILES -> {
                        val filesState by filesViewModel.uiState.collectAsStateWithLifecycle()
                        FilesScreen(
                            uiState = filesState,
                            onRefreshAccess = filesViewModel::refreshAccessAndIndex,
                            onIndexAllFiles = filesViewModel::indexAllFilesMetadataOnly,
                            onFolderPicked = filesViewModel::indexFolderTreeUri,
                            onSearchChanged = filesViewModel::onSearchQueryChanged,
                            onTypeFilterChanged = filesViewModel::onTypeFilterChanged,
                            onDateFilterChanged = filesViewModel::onDateFilterChanged,
                            onQuestionChanged = filesViewModel::onQuestionChanged,
                            onRequestReadFile = filesViewModel::requestReadFile,
                            onAllowRead = filesViewModel::allowPendingRead,
                            onDenyRead = filesViewModel::denyPendingRead,
                            onClearTempNow = filesViewModel::clearAllTempNow,
                            onBack = viewModel::navigateHome,
                        )
                    }

                    SarthiScreen.EXTRAS -> {
                        val extrasState by extrasViewModel.uiState.collectAsStateWithLifecycle()
                        ExtrasScreen(
                            uiState = extrasState,
                            dailyRequestCount = dailyRequestCount,
                            dailyBudget = dailyRequestBudget,
                            onBudgetInputChanged = extrasViewModel::onBudgetInputChanged,
                            onSaveBudget = extrasViewModel::saveDailyBudget,
                            onSummarizeNotifications = extrasViewModel::summarizeNotifications,
                            onCopyText = copyResultText,
                            onRoutineNameChanged = extrasViewModel::onRoutineNameChanged,
                            onRoutineTriggerChanged = extrasViewModel::onRoutineTriggerChanged,
                            onRoutineGoalChanged = extrasViewModel::onRoutineGoalChanged,
                            onAddRoutine = extrasViewModel::addRoutine,
                            onRunRoutine = { goal ->
                                viewModel.retryGoal(goal)
                                viewModel.navigateHome()
                            },
                            onDeleteRoutine = extrasViewModel::deleteRoutine,
                            onReminderTitleChanged = extrasViewModel::onReminderTitleChanged,
                            onAddReminder = extrasViewModel::addReminder,
                            onDeleteReminder = extrasViewModel::deleteReminder,
                            onBack = viewModel::navigateHome,
                        )
                    }

                    SarthiScreen.SETTINGS -> {
                        val providerState by providerViewModel.uiState.collectAsStateWithLifecycle()
                        SettingsScreen(
                            uiState = uiState,
                            dailyRequestCount = dailyRequestCount,
                            providerState = providerState,
                            onProviderSelected = providerViewModel::onNewProviderSelected,
                            onProviderLabelChanged = providerViewModel::onNewLabelChanged,
                            onProviderSecretChanged = providerViewModel::onNewSecretChanged,
                            onProviderPaidToggled = providerViewModel::onNewPaidToggled,
                            onProviderAddKey = providerViewModel::addKey,
                            onProviderTestKey = providerViewModel::testKey,
                            onProviderToggleEnabled = providerViewModel::toggleKeyEnabled,
                            onProviderDeleteKey = providerViewModel::deleteKey,
                            onProviderSelectJobModel = providerViewModel::setJobModel,
                            onApiKeyChanged = viewModel::onApiKeyInputChanged,
                            onSaveKey = viewModel::saveApiKey,
                            onTestKey = viewModel::testApiKey,
                            onClearKey = viewModel::clearApiKey,
                            onPlannerModelChanged = viewModel::onPlannerModelChanged,
                            onFallbackModelChanged = viewModel::onFallbackModelChanged,
                            onLiveModelChanged = viewModel::onLiveModelChanged,
                            onLiveVoiceNameChanged = viewModel::onLiveVoiceNameChanged,
                            onThinkingLevelChanged = viewModel::onThinkingLevelChanged,
                            onSaveModels = viewModel::saveModels,
                            onKnowledgeKeyChanged = viewModel::onKnowledgeKeyChanged,
                            onKnowledgeValueChanged = viewModel::onKnowledgeValueChanged,
                            onAddKnowledge = viewModel::addKnowledgeEntry,
                            onDeleteKnowledge = viewModel::deleteKnowledgeEntry,
                            onResetKnowledge = viewModel::resetKnowledgeDefaults,
                            onBack = viewModel::navigateHome,
                        )
                    }

                    SarthiScreen.HISTORY -> HistoryScreen(
                        entries = uiState.history,
                        onClearHistory = viewModel::clearHistory,
                        onCopy = copyResultText,
                        onShare = shareResultText,
                        onOpenLink = openSafeUrl,
                        onBack = viewModel::navigateHome,
                    )
                }
                }
                }
            }
        }
    }

    private fun isVoiceStartIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == ACTION_START_VOICE || action == SHORTCUT_START_VOICE
    }

    companion object {
        const val TAG = "Sarthi"
        const val ACTION_START_VOICE = "com.sarthi.app.START_VOICE_FROM_TILE"
        const val SHORTCUT_START_VOICE = "com.sarthi.app.SHORTCUT_START_VOICE"
        const val ACTION_OPEN_KEYBOARD = "com.sarthi.app.ACTION_OPEN_KEYBOARD"
        const val ACTION_REQUEST_SCREEN_SHARE = "com.sarthi.app.ACTION_REQUEST_SCREEN_SHARE"
    }
}
