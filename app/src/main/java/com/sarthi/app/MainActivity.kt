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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sarthi.app.extras.ExtrasSection
import com.sarthi.app.about.AboutScreen
import com.sarthi.app.data.CustomInstructionPolicy
import com.sarthi.app.data.FileCustomInstructionsStore
import com.sarthi.app.history.HistoryRecallHelper
import com.sarthi.app.history.HistoryRecallPreferences
import com.sarthi.app.ui.CustomInstructionsScreen
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import com.sarthi.app.onboarding.OnboardingIntroScreen
import com.sarthi.app.onboarding.OnboardingStore
import com.sarthi.app.onboarding.PrivacyPolicyScreen
import com.sarthi.app.onboarding.SetupGuideScreen
import com.sarthi.app.profile.ProfileScreen
import com.sarthi.app.tts.VoiceStudioScreen
import com.sarthi.app.tts.WavAudioHelper
import com.sarthi.app.ui.ImagesScreen
import com.sarthi.app.ui.NexTeraBottomNavBar
import com.sarthi.app.ui.QuickCommandSheet
import com.sarthi.app.ui.ToolsScreen
import com.sarthi.app.ui.rememberReducedMotion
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
import com.sarthi.app.voice.VoicePreferences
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
            loadCustomInstructions = {
                CustomInstructionPolicy.formatForSystemPrompt(
                    FileCustomInstructionsStore.create(applicationContext).loadAll(),
                )
            },
            fastActionHandler = { input ->
                com.sarthi.app.fastactions.FastActionExecutor.tryExecute(applicationContext, input)
            },
            routineTriggerResolver = { input ->
                FileRoutinesStore.create(applicationContext).findByTrigger(input)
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
            routinesStore = FileRoutinesStore.create(applicationContext),
            customInstructionsStore = FileCustomInstructionsStore.create(applicationContext),
            appContext = applicationContext,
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

    private val pdfEditorViewModel: com.sarthi.app.pdfeditor.PdfEditorViewModel by viewModels()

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
    private var pendingUnlockForAssist by mutableStateOf(false)
    private var openKeyboardRequest by mutableStateOf(0)
    private var pendingScreenShareConsent by mutableStateOf(0)
    private var pendingOpenResearch by mutableStateOf(0)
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

    private fun handleIncomingAction(incoming: Intent?) {
        val action = incoming?.action ?: return
        when (action) {
            ACTION_START_VOICE, SHORTCUT_START_VOICE -> {
                pendingShortcutVoiceStart = true
            }

            Intent.ACTION_ASSIST, ACTION_ASSIST_START_VOICE, ACTION_ASSIST_UNLOCK_PROMPT -> {
                // Privacy: never inspect Intent.EXTRA_ASSIST_* screen extras on invocation.
                val keyguard = getSystemService(android.app.KeyguardManager::class.java)
                val locked = keyguard?.isKeyguardLocked == true
                if (locked || action == ACTION_ASSIST_UNLOCK_PROMPT) {
                    Log.i(TAG, "Assist invoked while locked; asking to unlock before starting voice")
                    pendingUnlockForAssist = true
                } else {
                    pendingShortcutVoiceStart = true
                }
            }

            ACTION_OPEN_KEYBOARD -> openKeyboardRequest++
            ACTION_REQUEST_SCREEN_SHARE -> pendingScreenShareConsent++
            ACTION_OPEN_RESEARCH -> pendingOpenResearch++
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureShareIntent(intent)
        handleIncomingAction(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        RequestCounter.init(applicationContext)
        // Phase 19: Guarantee no stale extracted temp files or temp TTS audio survive across app restarts.
        FileTempStore.create(applicationContext.filesDir).clearAll()
        WavAudioHelper.clearTempAudio(applicationContext)
        captureShareIntent(intent)
        handleIncomingAction(intent)
        Log.i(TAG, "MainActivity started")

        setContent {
            SarthiTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) {
                    com.sarthi.app.capabilities.AppPageNavigator.requests.collect { req ->
                        viewModel.openScreenByName(req.screenName, req.prefillScript)
                    }
                }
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
                LaunchedEffect(pendingOpenResearch) {
                    if (pendingOpenResearch > 0) {
                        viewModel.openResearch()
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
                        val hasKey = EncryptedApiKeyStore.create(this).hasKey()
                        if (!hasKey) {
                            viewModel.openSettings()
                            Toast.makeText(this, "Add your Gemini API key to start Live Voice.", Toast.LENGTH_LONG).show()
                        } else {
                            VoiceForegroundService.start(this)
                        }
                    } else {
                        Log.w(TAG, "RECORD_AUDIO permission denied")
                        Toast.makeText(
                            this,
                            "Microphone permission is required for Live Voice. Enable it in App Info > Permissions.",
                            Toast.LENGTH_LONG,
                        ).show()
                        if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                            runCatching {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:$packageName"),
                                    ),
                                )
                            }
                        }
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
                    val hasKey = EncryptedApiKeyStore.create(this).hasKey()
                    if (!hasKey) {
                        viewModel.openSettings()
                        Toast.makeText(
                            this,
                            "Add your Gemini API key to start Live Voice.",
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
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
                }

                // Auto-start voice when opened via Quick Settings tile, app shortcut, or unlocked assistant trigger.
                LaunchedEffect(pendingShortcutVoiceStart) {
                    if (pendingShortcutVoiceStart) {
                        pendingShortcutVoiceStart = false
                        startVoiceWithPermissions()
                    }
                }

                // Lock screen assistant invocation: require unlock before starting the microphone.
                LaunchedEffect(pendingUnlockForAssist) {
                    if (pendingUnlockForAssist) {
                        pendingUnlockForAssist = false
                        val km = getSystemService(android.app.KeyguardManager::class.java)
                        if (km?.isKeyguardLocked == true) {
                            Toast.makeText(
                                this@MainActivity,
                                "Unlock your phone to use NexTera Voice.",
                                Toast.LENGTH_LONG,
                            ).show()
                            km.requestDismissKeyguard(
                                this@MainActivity,
                                object : android.app.KeyguardManager.KeyguardDismissCallback() {
                                    override fun onDismissSucceeded() {
                                        startVoiceWithPermissions()
                                    }

                                    override fun onDismissCancelled() {
                                        Log.i(TAG, "Unlock dismissed; keeping mic off")
                                    }
                                },
                            )
                        } else {
                            startVoiceWithPermissions()
                        }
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
                    SarthiAccessibilityService.updateVoiceVisualState(
                        com.sarthi.app.ui.resolveVisualState(voiceState, uiState.taskState),
                    )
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

                val pendingConfirmNotice by SarthiAccessibilityService.pendingConfirmNotice.collectAsStateWithLifecycle()
                val filesStateForSettings by filesViewModel.uiState.collectAsStateWithLifecycle()
                var showQuickCommandSheet by remember { mutableStateOf(false) }
                var autoStartVoiceOnOpen by remember {
                    mutableStateOf(VoicePreferences.isAutoStartOnOpen(this@MainActivity))
                }
                var autoStartConsumedForLaunch by rememberSaveable { mutableStateOf(false) }
                var onboardingState by remember { mutableStateOf(OnboardingStore.load(this@MainActivity)) }
                var showFirstRunSetupGuide by remember { mutableStateOf(false) }
                val reducedMotion = rememberReducedMotion()

                // First-launch gate: Animated orb intro -> mandatory Privacy Policy acceptance -> Setup Guide
                if (!onboardingState.introSeen) {
                    OnboardingIntroScreen(
                        onFinished = {
                            OnboardingStore.markIntroSeen(this@MainActivity)
                            onboardingState = OnboardingStore.load(this@MainActivity)
                        },
                    )
                    return@SarthiTheme
                }

                if (onboardingState.needsPrivacyAcceptance()) {
                    PrivacyPolicyScreen(
                        requireAcceptance = true,
                        onAccept = {
                            OnboardingStore.acceptPrivacy(this@MainActivity)
                            onboardingState = OnboardingStore.load(this@MainActivity)
                            if (!OnboardingStore.isSetupGuideSeen(this@MainActivity)) {
                                showFirstRunSetupGuide = true
                            }
                        },
                        onDeclineOrBack = { finish() },
                    )
                    return@SarthiTheme
                }

                if (showFirstRunSetupGuide) {
                    SetupGuideScreen(
                        hasGeminiKey = uiState.hasSavedKey,
                        isTestingGemini = uiState.isTesting,
                        geminiTestMessage = when (val b = uiState.statusBanner) {
                            is com.sarthi.app.ui.KeyStatusBanner.Success -> b.message
                            is com.sarthi.app.ui.KeyStatusBanner.Error -> b.message
                            is com.sarthi.app.ui.KeyStatusBanner.Info -> b.message
                            null -> null
                        },
                        isAccessibilityEnabled = serviceConnected || enabledInSettings,
                        isNotificationAccessEnabled = notificationAccessEnabled,
                        notificationsGranted = notificationsGranted,
                        callingPermissionsGranted = callingPermissionsGranted,
                        onOpenUrl = openSafeUrl,
                        onTestGeminiKey = viewModel::testApiKey,
                        onOpenSettingsKeys = {
                            OnboardingStore.markSetupGuideSeen(this@MainActivity)
                            showFirstRunSetupGuide = false
                            viewModel.openSettings()
                        },
                        onOpenAppInfo = {
                            runCatching {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:$packageName"),
                                    ),
                                )
                            }
                        },
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onOpenNotificationAccessSettings = {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        onRequestNotifications = {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                        onRequestCallingPermissions = {
                            callingPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_CONTACTS,
                                    Manifest.permission.CALL_PHONE,
                                ),
                            )
                        },
                        onDone = {
                            OnboardingStore.markSetupGuideSeen(this@MainActivity)
                            showFirstRunSetupGuide = false
                        },
                    )
                    return@SarthiTheme
                }

                // Optional auto-start Live Voice on app open (after onboarding, privacy, key, mic permission & unlocked).
                LaunchedEffect(autoStartVoiceOnOpen, autoStartConsumedForLaunch) {
                    if (autoStartConsumedForLaunch) return@LaunchedEffect
                    autoStartConsumedForLaunch = true
                    if (!autoStartVoiceOnOpen || voiceState.isRunning) return@LaunchedEffect
                    val km = getSystemService(android.app.KeyguardManager::class.java)
                    if (km?.isKeyguardLocked == true) return@LaunchedEffect
                    val hasKey = EncryptedApiKeyStore.create(this@MainActivity).hasKey()
                    val micGranted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasKey && micGranted) {
                        Log.i(TAG, "Auto-starting Live Voice on app open")
                        VoiceForegroundService.start(this@MainActivity)
                    }
                }

                LaunchedEffect(uiState.taskState.status) {
                    if (uiState.taskState.status == com.sarthi.app.agent.TaskStatus.ASKING_USER) {
                        showQuickCommandSheet = true
                    }
                }

                BackHandler(enabled = uiState.currentScreen != SarthiScreen.HOME) {
                    when (uiState.currentScreen) {
                        SarthiScreen.FILES,
                        SarthiScreen.RESEARCH,
                        SarthiScreen.IMAGES,
                        SarthiScreen.VOICE_STUDIO,
                        SarthiScreen.PDF_EDITOR,
                        SarthiScreen.VIDEO_GENERATION,
                        SarthiScreen.ROUTINES,
                        SarthiScreen.REMINDERS,
                        SarthiScreen.EXTRAS,
                        SarthiScreen.HISTORY,
                        -> viewModel.openTools()
                        SarthiScreen.ABOUT,
                        SarthiScreen.PROFILE,
                        SarthiScreen.SETUP_GUIDE,
                        SarthiScreen.PRIVACY,
                        SarthiScreen.CUSTOM_INSTRUCTIONS,
                        -> viewModel.openSettings()
                        else -> viewModel.navigateHome()
                    }
                }

                val showBottomNav = !voiceState.isRunning && uiState.currentScreen in setOf(
                    SarthiScreen.HOME,
                    SarthiScreen.CHAT,
                    SarthiScreen.TOOLS,
                    SarthiScreen.SETTINGS,
                )
                val navBottomPadding = if (showBottomNav) PaddingValues(bottom = 86.dp) else PaddingValues()

                if (showQuickCommandSheet) {
                    QuickCommandSheet(
                        taskInput = uiState.taskInput,
                        userReplyInput = uiState.userReplyInput,
                        taskState = uiState.taskState,
                        hasSavedKey = uiState.hasSavedKey,
                        isAccessibilityEnabled = serviceConnected || enabledInSettings,
                        onTaskInputChanged = viewModel::onTaskInputChanged,
                        onUserReplyInputChanged = viewModel::onUserReplyInputChanged,
                        onRunTask = viewModel::runTask,
                        onStopTask = viewModel::stopTask,
                        onSubmitReply = viewModel::submitUserReply,
                        onDismiss = { showQuickCommandSheet = false },
                    )
                }

                NexTeraParticleBackground(
                    intensity = if (voiceState.isRunning) {
                        0.9f + voiceState.audioLevel.coerceIn(0f, 1f) * 0.45f
                    } else {
                        1f
                    },
                ) {
                Box(modifier = Modifier.fillMaxSize()) {
                AnimatedContent(
                    targetState = uiState.currentScreen to voiceState.isRunning,
                    transitionSpec = {
                        if (reducedMotion) {
                            fadeIn(tween(0)).togetherWith(fadeOut(tween(0)))
                        } else {
                            val forward = targetState.first != SarthiScreen.HOME || (initialState.first == SarthiScreen.HOME && targetState.second)
                            val slideOffset: (Int) -> Int = { fullWidth -> if (forward) fullWidth / 16 else -fullWidth / 16 }
                            (fadeIn(animationSpec = tween(180)) + slideInHorizontally(animationSpec = tween(200), initialOffsetX = slideOffset))
                                .togetherWith(
                                    fadeOut(animationSpec = tween(140)) + slideOutHorizontally(animationSpec = tween(160), targetOffsetX = { -slideOffset(it) }),
                                )
                        }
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
                                pendingConfirmNotice = pendingConfirmNotice,
                                taskInput = uiState.taskInput,
                                onTaskInputChanged = viewModel::onTaskInputChanged,
                                onRunTask = viewModel::runTask,
                                onToggleScreenShare = requestScreenShare,
                                onToggleWatchAndGuide = { VoiceSessionManager.toggleWatchAndGuide() },
                                onResumeTask = viewModel::resumeTask,
                                onDiscardPausedTask = viewModel::discardPausedTask,
                                onToggleMute = { VoiceSessionManager.toggleMute() },
                                onEndVoice = {
                                    viewModel.stopTask()
                                    chatViewModel.stopGenerating()
                                    SarthiAccessibilityService.triggerKillSwitch()
                                    VoiceForegroundService.stop(this@MainActivity)
                                },
                                onOpenSettings = viewModel::openSettings,
                                onOpenHistory = viewModel::openHistory,
                                initialShowKeyboard = openKeyboardRequest > 0,
                            )
                        } else {
                            HomeScreen(
                                hasSavedKey = uiState.hasSavedKey,
                                isAccessibilityEnabled = serviceConnected || enabledInSettings,
                                voiceState = voiceState,
                                taskState = uiState.taskState,
                                latestResultCard = uiState.latestResultCard ?: voiceResultCard,
                                pausedTask = uiState.persistedActiveTask,
                                contentPadding = navBottomPadding,
                                onStartVoice = startVoiceWithPermissions,
                                onStopVoice = { VoiceForegroundService.stop(this@MainActivity) },
                                onOpenQuickCommand = { showQuickCommandSheet = true },
                                onOpenChat = viewModel::openChat,
                                onOpenFiles = viewModel::openFiles,
                                onOpenHistory = viewModel::openHistory,
                                onOpenSettings = viewModel::openSettings,
                                onResumeTask = viewModel::resumeTask,
                                onDiscardPausedTask = viewModel::discardPausedTask,
                                onStopTask = viewModel::stopTask,
                                onClearLog = viewModel::clearTaskLog,
                                onCopyResult = copyResultText,
                                onShareResult = shareResultText,
                                onOpenResultLink = openSafeUrl,
                                onRetryResult = viewModel::retryGoal,
                                onDismissResult = {
                                    viewModel.dismissResultCard()
                                    VoiceSessionManager.dismissResultCard()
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
                            contentPadding = navBottomPadding,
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
                            onOpenPdfEditor = viewModel::openPdfEditor,
                            onStop = chatViewModel::stopGenerating,
                            onStartVoice = startVoiceWithPermissions,
                            onConfirmPaidModel = chatViewModel::confirmPaidRequest,
                            onDismissPaidModel = chatViewModel::dismissPaidRequest,
                            onApproveAlias = chatViewModel::approveRememberAlias,
                            onDismissAlias = chatViewModel::dismissAliasOffer,
                            onBack = viewModel::navigateHome,
                        )
                    }

                    SarthiScreen.TOOLS -> {
                        ToolsScreen(
                            contentPadding = navBottomPadding,
                            onOpenFiles = viewModel::openFiles,
                            onOpenResearch = viewModel::openResearch,
                            onOpenImages = viewModel::openImages,
                            onOpenVoiceStudio = viewModel::openVoiceStudio,
                            onOpenPdfEditor = viewModel::openPdfEditor,
                            onOpenVideoGeneration = viewModel::openVideoGeneration,
                            onOpenRoutines = viewModel::openRoutines,
                            onOpenReminders = viewModel::openReminders,
                            onOpenHistory = viewModel::openHistory,
                        )
                    }

                    SarthiScreen.IMAGES -> {
                        ImagesScreen(
                            quotaDashboard = quotaDashboard,
                            onOpenImageSettings = viewModel::openSettings,
                            onBack = viewModel::openTools,
                        )
                    }

                    SarthiScreen.VOICE_STUDIO -> {
                        VoiceStudioScreen(
                            quotaDashboard = quotaDashboard,
                            initialScript = uiState.voiceStudioPrefillScript,
                            onPrefillConsumed = viewModel::consumeVoiceStudioPrefill,
                            onBack = viewModel::openTools,
                        )
                    }

                    SarthiScreen.PDF_EDITOR -> {
                        com.sarthi.app.pdfeditor.PdfEditorScreen(
                            viewModel = pdfEditorViewModel,
                            contentPadding = navBottomPadding,
                            onBack = viewModel::openTools,
                        )
                    }

                    SarthiScreen.VIDEO_GENERATION -> {
                        com.sarthi.app.ui.VideoGenerationScreen(
                            contentPadding = navBottomPadding,
                            onBack = viewModel::openTools,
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
                            onBack = viewModel::openTools,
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
                            onBack = viewModel::openTools,
                        )
                    }

                    SarthiScreen.ROUTINES,
                    SarthiScreen.REMINDERS,
                    SarthiScreen.EXTRAS,
                    -> {
                        val extrasState by extrasViewModel.uiState.collectAsStateWithLifecycle()
                        val section = when (screen) {
                            SarthiScreen.ROUTINES -> ExtrasSection.ROUTINES
                            SarthiScreen.REMINDERS -> ExtrasSection.REMINDERS
                            else -> ExtrasSection.ALL
                        }
                        ExtrasScreen(
                            uiState = extrasState,
                            dailyRequestCount = dailyRequestCount,
                            dailyBudget = dailyRequestBudget,
                            section = section,
                            onBudgetInputChanged = extrasViewModel::onBudgetInputChanged,
                            onSaveBudget = extrasViewModel::saveDailyBudget,
                            onSummarizeNotifications = extrasViewModel::summarizeNotifications,
                            onCopyText = copyResultText,
                            onRoutineNameChanged = extrasViewModel::onRoutineNameChanged,
                            onRoutineTriggerChanged = extrasViewModel::onRoutineTriggerChanged,
                            onRoutineGoalChanged = extrasViewModel::onRoutineGoalChanged,
                            onAddRoutine = extrasViewModel::addRoutine,
                            onEditRoutine = extrasViewModel::startEditRoutine,
                            onCancelEditRoutine = extrasViewModel::cancelEditRoutine,
                            activeTaskNotice = if (uiState.taskState.status == com.sarthi.app.agent.TaskStatus.RUNNING) {
                                "Running step ${uiState.taskState.currentStep}: ${uiState.taskState.logs.lastOrNull()?.message.orEmpty()}"
                            } else if (uiState.taskState.status == com.sarthi.app.agent.TaskStatus.ERROR) {
                                "Error: ${uiState.taskState.summary ?: "Task failed."}"
                            } else {
                                null
                            },
                            onRunRoutine = { goal ->
                                when {
                                    !uiState.hasSavedKey -> extrasViewModel.setNotice("Error: Add your Gemini API key in Settings first.")
                                    !(serviceConnected || enabledInSettings) -> extrasViewModel.setNotice("Error: Enable Accessibility Service in Settings first.")
                                    else -> {
                                        extrasViewModel.setNotice("Starting routine: $goal")
                                        viewModel.retryGoal(goal)
                                        viewModel.navigateHome()
                                    }
                                }
                            },
                            onDeleteRoutine = extrasViewModel::deleteRoutine,
                            onReminderTitleChanged = extrasViewModel::onReminderTitleChanged,
                            onAddReminder = extrasViewModel::addReminder,
                            onDeleteReminder = extrasViewModel::deleteReminder,
                            onBack = viewModel::openTools,
                        )
                    }

                    SarthiScreen.SETTINGS -> {
                        val providerState by providerViewModel.uiState.collectAsStateWithLifecycle()
                        val settingsScope = rememberCoroutineScope()
                        var historyRecallOn by remember { mutableStateOf(HistoryRecallPreferences.isEnabled(this@MainActivity)) }
                        SettingsScreen(
                            uiState = uiState,
                            dailyRequestCount = dailyRequestCount,
                            dailyRequestBudget = dailyRequestBudget,
                            quotaDashboard = quotaDashboard,
                            isAccessibilityEnabled = serviceConnected || enabledInSettings,
                            notificationsGranted = notificationsGranted,
                            isNotificationAccessEnabled = notificationAccessEnabled,
                            callingPermissionsGranted = callingPermissionsGranted,
                            hasFileAccess = filesStateForSettings.hasAllFilesAccess || filesStateForSettings.selectedFolderLabel != null,
                            tempFileCount = filesStateForSettings.tempFileCount,
                            tempBytes = filesStateForSettings.tempBytes,
                            contentPadding = navBottomPadding,
                            providerState = providerState,
                            onProviderSelected = providerViewModel::onNewProviderSelected,
                            onProviderLabelChanged = providerViewModel::onNewLabelChanged,
                            onProviderSecretChanged = providerViewModel::onNewSecretChanged,
                            onProviderPaidToggled = providerViewModel::onNewPaidToggled,
                            onProviderAddKey = {
                                providerViewModel.addKey()
                                chatViewModel.refreshProviderAvailability()
                            },
                            onProviderTestKey = providerViewModel::testKey,
                            onProviderToggleEnabled = { id, enabled ->
                                providerViewModel.toggleKeyEnabled(id, enabled)
                                chatViewModel.refreshProviderAvailability()
                            },
                            onProviderDeleteKey = { id ->
                                providerViewModel.deleteKey(id)
                                chatViewModel.refreshProviderAvailability()
                            },
                            onProviderSelectJobModel = providerViewModel::setJobModel,
                            onApiKeyChanged = viewModel::onApiKeyInputChanged,
                            onSaveKey = viewModel::saveApiKey,
                            onTestKey = viewModel::testApiKey,
                            onClearKey = viewModel::clearApiKey,
                            onSaveDailyBudget = { budget -> RequestCounter.setDailyBudget(budget) },
                            onOpenAiStudioLimits = {
                                openSafeUrl(RequestCounter.AI_STUDIO_RATE_LIMITS_URL)
                            },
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
                            onOpenAccessibilitySettings = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            onRequestNotifications = {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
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
                            onOpenFiles = viewModel::openFiles,
                            onClearTempFiles = filesViewModel::clearAllTempNow,
                            onOpenHistory = viewModel::openHistory,
                            onClearHistory = viewModel::clearHistory,
                            onOpenProfile = viewModel::openProfile,
                            onOpenCustomInstructions = viewModel::openCustomInstructions,
                            onOpenSetupGuide = viewModel::openSetupGuide,
                            onOpenPrivacy = viewModel::openPrivacy,
                            onOpenAbout = viewModel::openAbout,
                            autoStartVoiceOnOpen = autoStartVoiceOnOpen,
                            onToggleAutoStartVoiceOnOpen = { enabled ->
                                autoStartVoiceOnOpen = enabled
                                VoicePreferences.setAutoStartOnOpen(this@MainActivity, enabled)
                            },
                            historyRecallEnabled = historyRecallOn,
                            onToggleHistoryRecall = { enabled ->
                                historyRecallOn = enabled
                                HistoryRecallPreferences.setEnabled(this@MainActivity, enabled)
                            },
                            onClearAllHistory = {
                                settingsScope.launch {
                                    HistoryRecallHelper.clearAllHistory(this@MainActivity)
                                    Toast.makeText(this@MainActivity, "All history cleared", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onBack = viewModel::navigateHome,
                        )
                    }

                    SarthiScreen.CUSTOM_INSTRUCTIONS -> CustomInstructionsScreen(
                        onBack = viewModel::openSettings,
                    )

                    SarthiScreen.ABOUT -> AboutScreen(
                        onOpenUrl = openSafeUrl,
                        onCopyText = copyResultText,
                        onBack = viewModel::openSettings,
                    )

                    SarthiScreen.PROFILE -> ProfileScreen(
                        onBack = viewModel::openSettings,
                    )

                    SarthiScreen.SETUP_GUIDE -> SetupGuideScreen(
                        hasGeminiKey = uiState.hasSavedKey,
                        isTestingGemini = uiState.isTesting,
                        geminiTestMessage = when (val b = uiState.statusBanner) {
                            is com.sarthi.app.ui.KeyStatusBanner.Success -> b.message
                            is com.sarthi.app.ui.KeyStatusBanner.Error -> b.message
                            is com.sarthi.app.ui.KeyStatusBanner.Info -> b.message
                            null -> null
                        },
                        isAccessibilityEnabled = serviceConnected || enabledInSettings,
                        isNotificationAccessEnabled = notificationAccessEnabled,
                        notificationsGranted = notificationsGranted,
                        callingPermissionsGranted = callingPermissionsGranted,
                        onOpenUrl = openSafeUrl,
                        onTestGeminiKey = viewModel::testApiKey,
                        onOpenSettingsKeys = viewModel::openSettings,
                        onOpenAppInfo = {
                            runCatching {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:$packageName"),
                                    ),
                                )
                            }
                        },
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onOpenNotificationAccessSettings = {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        onRequestNotifications = {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                        onRequestCallingPermissions = {
                            callingPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_CONTACTS,
                                    Manifest.permission.CALL_PHONE,
                                ),
                            )
                        },
                        onDone = viewModel::openSettings,
                    )

                    SarthiScreen.PRIVACY -> PrivacyPolicyScreen(
                        requireAcceptance = false,
                        onAccept = viewModel::openSettings,
                        onDeclineOrBack = viewModel::openSettings,
                    )

                    SarthiScreen.HISTORY -> HistoryScreen(
                        entries = uiState.history,
                        onClearHistory = viewModel::clearHistory,
                        onCopy = copyResultText,
                        onShare = shareResultText,
                        onOpenLink = openSafeUrl,
                        onBack = viewModel::openTools,
                    )
                }
                }
                if (showBottomNav) {
                    NexTeraBottomNavBar(
                        currentScreen = uiState.currentScreen,
                        onSelectTab = { tab ->
                            when (tab) {
                                com.sarthi.app.ui.NexTeraTab.HOME -> viewModel.navigateHome()
                                com.sarthi.app.ui.NexTeraTab.CHAT -> viewModel.openChat()
                                com.sarthi.app.ui.NexTeraTab.TOOLS -> viewModel.openTools()
                                com.sarthi.app.ui.NexTeraTab.SETTINGS -> viewModel.openSettings()
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomCenter),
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
        const val ACTION_ASSIST_START_VOICE = "com.sarthi.app.ACTION_ASSIST_START_VOICE"
        const val ACTION_ASSIST_UNLOCK_PROMPT = "com.sarthi.app.ACTION_ASSIST_UNLOCK_PROMPT"
        const val ACTION_OPEN_KEYBOARD = "com.sarthi.app.ACTION_OPEN_KEYBOARD"
        const val ACTION_OPEN_RESEARCH = "com.sarthi.app.ACTION_OPEN_RESEARCH"
        const val ACTION_REQUEST_SCREEN_SHARE = "com.sarthi.app.ACTION_REQUEST_SCREEN_SHARE"
    }
}
