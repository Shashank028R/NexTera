package com.sarthi.app.safety

import android.Manifest
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sarthi.app.MainActivity
import com.sarthi.app.files.FileIndexEntry
import com.sarthi.app.files.PhoneFileHelper
import com.sarthi.app.gemini.GroundedSource
import com.sarthi.app.gemini.NanoBananaImageClient
import com.sarthi.app.ui.NexTeraVisualState
import com.sarthi.app.ui.ResultCard
import com.sarthi.app.ui.ResultCardParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class OverlayControlCallbacks(
    val onToggleScreenShare: () -> Unit,
    val onToggleMute: () -> Unit,
    val onOpenKeyboard: () -> Unit = {},
    val onOpenResearch: () -> Unit = {},
    val onSubmitText: (String) -> Unit = {},
    val onStopAll: () -> Unit = {},
)

private data class OverlayPalette(
    val isDark: Boolean,
    val surface: Int,
    val surfaceBottom: Int,
    val sheenTop: Int,
    val confirmSurface: Int,
    val cardSurface: Int,
    val chipSurface: Int,
    val border: Int,
    val borderStrong: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accentFg: Int,
    val accentBg: Int,
    val green: Int = Color.parseColor("#22C55E"),
    val red: Int = Color.parseColor("#EF4444"),
) {
    companion object {
        fun from(context: Context): OverlayPalette {
            val nightMask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val isDark = nightMask != Configuration.UI_MODE_NIGHT_NO
            return if (isDark) {
                OverlayPalette(
                    isDark = true,
                    surface = Color.parseColor("#C40A0A0D"),
                    surfaceBottom = Color.parseColor("#D4050507"),
                    sheenTop = Color.parseColor("#24FFFFFF"),
                    confirmSurface = Color.parseColor("#DE0A0A0D"),
                    cardSurface = Color.parseColor("#6E16161A"),
                    chipSurface = Color.parseColor("#7A202025"),
                    border = Color.parseColor("#3DFFFFFF"),
                    borderStrong = Color.parseColor("#75FFFFFF"),
                    textPrimary = Color.WHITE,
                    textSecondary = Color.parseColor("#D4D4D8"),
                    accentFg = Color.BLACK,
                    accentBg = Color.WHITE,
                )
            } else {
                OverlayPalette(
                    isDark = false,
                    surface = Color.parseColor("#CCF8F8FA"),
                    surfaceBottom = Color.parseColor("#D9ECECF0"),
                    sheenTop = Color.parseColor("#55FFFFFF"),
                    confirmSurface = Color.parseColor("#E8FFFFFF"),
                    cardSurface = Color.parseColor("#80FFFFFF"),
                    chipSurface = Color.parseColor("#85E4E4E7"),
                    border = Color.parseColor("#26000000"),
                    borderStrong = Color.parseColor("#59000000"),
                    textPrimary = Color.BLACK,
                    textSecondary = Color.parseColor("#3F3F46"),
                    accentFg = Color.WHITE,
                    accentBg = Color.BLACK,
                )
            }
        }
    }
}

private class UnifiedBubbleRoot(
    context: Context,
    private val onOutsideTouch: () -> Unit,
    private val onBackPressed: () -> Boolean,
) : LinearLayout(context) {

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event?.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch()
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (event?.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (onBackPressed()) return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/**
 * Unified floating overlay surface for NexTera:
 * - Collapsed orb: draggable 64dp FluidOrbView with edge snapping and layered monochrome glow
 *   reacting to real mic/speaker levels and NexTeraVisualState.
 * - Expanded bubble: single morphing (~300ms) surface containing Chat/Type, Files (with inline
 *   search + results + tap-Allow read-confirmation card), Result (web/task cards), and Image modes,
 *   plus the 6 core controls: Talk, Type, Files, Share, Research, Stop.
 * - Safety: confirmCardView stays untouched & never approves on outside touch; STOP stays reachable;
 *   all overlay windows remain excluded from screen reading and dodge automated tap targets.
 * - Performance: zero animation loops while idle, screen off, or system reduced-animation is enabled.
 */
class SafetyOverlayManager(
    private val context: Context,
    private val killSwitch: KillSwitchController,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val overlayScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val approvalController = VoiceApprovalController()
    private val approvalDeduplicator = ApprovalDeduplicator()
    private val readoutSpeaker = ApprovalReadoutSpeaker(context)
    private val userTurnSeq = java.util.concurrent.atomic.AtomicLong(1L)
    private var activeAudioFocusRequest: AudioFocusRequest? = null
    private var onApprovalRetryRequested: ((String) -> Unit)? = null
    private var onMediaPauseFailed: ((String) -> Unit)? = null

    fun setApprovalEventCallbacks(
        onRetryRequested: (String) -> Unit,
        onMediaStillPlaying: (String) -> Unit,
    ) {
        onApprovalRetryRequested = onRetryRequested
        onMediaPauseFailed = onMediaStillPlaying
    }

    fun notifyUserTurnStarted(): Long = userTurnSeq.incrementAndGet()

    fun markApprovalCompleted(fingerprint: String) {
        if (fingerprint.isNotBlank()) approvalDeduplicator.markCompleted(fingerprint)
    }

    fun markApprovalCancelled(fingerprint: String) {
        if (fingerprint.isNotBlank()) approvalDeduplicator.markCancelled(fingerprint)
    }

    fun isApprovalPendingOrRunning(fingerprint: String): Boolean {
        val probe = approvalController.activeChallenge()
        return probe != null && probe.fingerprint == fingerprint && !probe.consumed
    }

    /**
     * Requests transient exclusive audio focus so other media (e.g., YouTube/music) pauses
     * before the approval readout begins. Polls briefly to confirm playback actually stopped.
     */
    private suspend fun requestApprovalAudioFocusAndConfirmPaused(shortId: String): Boolean {
        val startMs = System.currentTimeMillis()
        val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ }, mainHandler)
            .build()
        val grant = runCatching { audioManager.requestAudioFocus(focusReq) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (grant != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.i(TAG, "TIMING approval: id=$shortId event=focus_failed_tap_only reason=grant_denied elapsed=${System.currentTimeMillis() - startMs}ms")
            return false
        }
        activeAudioFocusRequest = focusReq
        if (!audioManager.isMusicActive) {
            Log.i(TAG, "TIMING approval: id=$shortId event=focus_ok reason=already_quiet elapsed=${System.currentTimeMillis() - startMs}ms")
            return true
        }
        // Wait up to 800 ms for the external media app to pause after receiving audio focus loss.
        val deadline = startMs + 800L
        while (System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(100L)
            if (!audioManager.isMusicActive) {
                Log.i(TAG, "TIMING approval: id=$shortId event=focus_ok reason=paused_after_wait elapsed=${System.currentTimeMillis() - startMs}ms")
                return true
            }
        }
        Log.i(TAG, "TIMING approval: id=$shortId event=focus_failed_tap_only reason=media_still_playing elapsed=${System.currentTimeMillis() - startMs}ms")
        return false
    }

    private fun releaseApprovalAudioFocus(shortId: String) {
        val req = activeAudioFocusRequest ?: return
        activeAudioFocusRequest = null
        runCatching { audioManager.abandonAudioFocusRequest(req) }
        Log.i(TAG, "TIMING approval: id=$shortId event=focus_released")
    }

    // Compact STOP pill (used only for text-only tasks when Voice bar is hidden)
    private var pillContainer: LinearLayout? = null
    private var pillStatusLabel: TextView? = null
    private var pillBackground: GradientDrawable? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var glowAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null

    // Collapsed draggable FluidOrbView
    private var collapsedBubble: LinearLayout? = null
    private var collapsedOrbView: FluidOrbView? = null
    private var collapsedBubbleParams: WindowManager.LayoutParams? = null
    private var dismissTargetView: TextView? = null
    private var lastBubbleX: Int = -1
    private var lastBubbleY: Int = -1

    // Single unified expanded bubble
    private var bottomBarContainer: UnifiedBubbleRoot? = null
    private var bottomBarParams: WindowManager.LayoutParams? = null
    private var headerWaveform: VoiceWaveformView? = null
    private var headerStatusDot: View? = null
    private var headerStatusText: TextView? = null
    private var modeContentHost: LinearLayout? = null
    private var typeInputRow: LinearLayout? = null
    private var typeEditText: EditText? = null
    private var talkActionBtn: TextView? = null
    private var typeActionBtn: TextView? = null
    private var filesActionBtn: TextView? = null
    private var shareActionBtn: TextView? = null
    private var researchActionBtn: TextView? = null
    private var stopActionBtn: TextView? = null

    // Overlay state
    private var activeMode: BubbleMode = BubbleMode.CHAT
    private var isBarCollapsed: Boolean = false
    private var isBarVisible: Boolean = false
    private var isTypeInputOpen: Boolean = false
    private var isBubbleFocusable: Boolean = false
    private var isScreenOff: Boolean = false
    private var currentVisualState: NexTeraVisualState = NexTeraVisualState.IDLE
    private var lastScreenSharing: Boolean = false
    private var lastMuted: Boolean = false
    private var lastStatus: String? = null
    private var lastCaption: String? = null
    private var lastAudioLevel: Float = 0f
    private var lastAnimating: Boolean = false
    private var isDarkPaletteCached: Boolean = true
    private var controlCallbacks: OverlayControlCallbacks? = null

    // Inline Files mode state (merged from the old separate searchBubbleView)
    private var filesQueryText: String = ""
    private var filesResults: List<FileIndexEntry> = emptyList()
    private var filesSearching: Boolean = false
    private var filesStatusMessage: String? = null
    private var pendingFileConsentEntry: FileIndexEntry? = null
    private var filesSummaryTitle: String? = null
    private var filesSummaryBody: String? = null
    private var filesSummaryCitations: List<String> = emptyList()
    private var filesSummarizing: Boolean = false

    // Merged Result mode state
    private var latestResultCard: ResultCard? = null
    private var latestResultCopyHandler: ((String) -> Unit)? = null
    private var latestResultShareHandler: ((String) -> Unit)? = null
    private var latestResultOpenUrlHandler: ((String) -> Unit)? = null
    private var latestResultOpenFullHandler: (() -> Unit)? = null

    // Merged Image mode state
    private var lastGeneratedImageFile: java.io.File? = null
    private var lastGeneratedImagePrompt: String? = null

    // Inline call/message approval inside the main NexTera bubble (reuses VoiceApprovalController)
    private data class PendingBubbleApproval(
        val confirm: SafetyDecision.Confirm,
        val challenge: ActiveApprovalChallenge,
        val isLocked: Boolean,
        var badgeText: String,
        var endAtMs: Long,
        var statusView: TextView? = null,
        var countdownView: TextView? = null,
    )
    private var pendingBubbleApproval: PendingBubbleApproval? = null
    private var bubbleApprovalReturnMode: BubbleMode = BubbleMode.CHAT
    private var bubbleWasHiddenBeforeApproval: Boolean = false
    private var bubbleWasCollapsedBeforeApproval: Boolean = false

    // SafetyGate confirmation (tap-only OTHER actions) & highlight ring
    private var activeConfirmBadgeUpdater: ((String, Long) -> Unit)? = null
    private var confirmCardView: View? = null
    private var highlightView: View? = null
    private var highlightDismissRunnable: Runnable? = null
    private var activeConfirmDeferred: CompletableDeferred<Boolean>? = null
    private var countdownRunnable: Runnable? = null

    private val stopListener: () -> Unit = {
        mainHandler.post {
            readoutSpeaker.stop()
            approvalController.cancelActive()
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            clearTransientBubbleState(clearImage = true, clearFiles = false)
            dismissHighlightInternal()
            Toast.makeText(context, "NexTera stopped", Toast.LENGTH_SHORT).show()
        }
    }

    fun setControlCallbacks(callbacks: OverlayControlCallbacks) {
        controlCallbacks = callbacks
    }

    fun showKillSwitch() {
        killSwitch.addStopListener(stopListener)
        mainHandler.post {
            showKillSwitchNotification()
        }
    }

    fun setScreenOff(screenOff: Boolean) {
        mainHandler.post {
            isScreenOff = screenOff
            syncMotionState()
        }
    }

    fun updateVisualState(state: NexTeraVisualState) {
        mainHandler.post {
            currentVisualState = state
            syncMotionState()
            if (isBarVisible && !isBarCollapsed && bottomBarContainer != null) {
                updateHeaderAndActions()
            }
        }
    }

    private fun isReducedMotion(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    private fun effectiveVisualState(): NexTeraVisualState {
        if (currentVisualState != NexTeraVisualState.IDLE) return currentVisualState
        return when {
            !isBarVisible && !lastAnimating -> NexTeraVisualState.IDLE
            lastMuted -> NexTeraVisualState.IDLE
            lastAnimating -> NexTeraVisualState.LISTENING
            else -> NexTeraVisualState.IDLE
        }
    }

    private fun hasPendingApproval(): Boolean =
        confirmCardView != null || pendingFileConsentEntry != null || pendingBubbleApproval != null

    private fun syncMotionState() {
        val palette = OverlayPalette.from(context)
        val reduced = isReducedMotion()
        val state = effectiveVisualState()
        val allowAnim = OrbAnimationPolicy.shouldAnimate(
            state = state,
            isMuted = lastMuted,
            isScreenOff = isScreenOff,
            isReducedMotion = reduced,
        )
        collapsedOrbView?.updateState(
            state = state,
            level = lastAudioLevel,
            muted = lastMuted,
            darkTheme = palette.isDark,
            screenOff = isScreenOff,
            reducedMotion = reduced,
        )
        headerWaveform?.setBarColor(palette.textPrimary)
        headerWaveform?.updateState(
            level = lastAudioLevel,
            isActive = allowAnim && lastAnimating,
            isMuted = lastMuted,
            isScreenOff = isScreenOff,
            isReducedMotion = reduced,
        )
        if (!allowAnim) {
            stopGlowAnimation()
        }
    }

    fun updateVoiceBottomBar(
        visible: Boolean,
        isScreenSharing: Boolean,
        isMuted: Boolean,
        statusText: String?,
        captionText: String? = lastCaption,
        isAnimating: Boolean = visible && (!isMuted || isScreenSharing),
    ) {
        mainHandler.post {
            isBarVisible = visible
            lastScreenSharing = isScreenSharing
            lastMuted = isMuted
            val cleanCaption = captionText?.trim()?.takeIf { it.isNotEmpty() }?.take(420)
            lastStatus = statusText
            if (cleanCaption != null) {
                lastCaption = cleanCaption
            }
            lastAnimating = isAnimating
            if (visible) {
                removeViewSafely(pillContainer)
                pillContainer = null
                pillStatusLabel = null
                pillBackground = null
                if (isBarCollapsed) {
                    hideExpandedPanelOnly()
                    showOrUpdateCollapsedBubbleInternal()
                } else {
                    hideCollapsedBubbleInternal()
                    showOrUpdateUnifiedBubbleInternal()
                }
            } else {
                // Keep bubble visible only if user explicitly opened a transient mode or pending file consent.
                if (pendingFileConsentEntry == null) {
                    isBarCollapsed = false
                    isTypeInputOpen = false
                    hideBottomBarInternal()
                }
            }
            syncMotionState()
        }
    }

    fun onScreenConfigChanged() {
        mainHandler.post {
            val palette = OverlayPalette.from(context)
            val themeChanged = palette.isDark != isDarkPaletteCached
            isDarkPaletteCached = palette.isDark
            val bubble = collapsedBubble
            val params = collapsedBubbleParams
            if (bubble != null && params != null) {
                val dm = context.resources.displayMetrics
                val size = dp(ORB_SIZE_DP)
                params.x = FloatingBubbleGeometry.snapToHorizontalEdge(params.x, size, dm.widthPixels, dp(8))
                params.y = params.y.coerceIn(dp(48), (dm.heightPixels - size - dp(80)).coerceAtLeast(dp(48)))
                lastBubbleX = params.x
                lastBubbleY = params.y
                runCatching { windowManager.updateViewLayout(bubble, params) }
            }
            if (themeChanged && bottomBarContainer != null) {
                // Rebuild unified bubble cleanly with updated dark/light palette.
                hideExpandedPanelOnly()
                if (isBarVisible && !isBarCollapsed) {
                    showOrUpdateUnifiedBubbleInternal()
                }
            }
            syncMotionState()
        }
    }

    fun avoidBounds(target: Rect) {
        mainHandler.post {
            val bubble = collapsedBubble ?: return@post
            val params = collapsedBubbleParams ?: return@post
            val dm = context.resources.displayMetrics
            val size = dp(ORB_SIZE_DP)
            val newY = FloatingBubbleGeometry.chooseNonOverlappingY(
                currentX = params.x,
                currentY = params.y,
                bubbleWidth = size,
                bubbleHeight = size,
                targetLeft = target.left,
                targetTop = target.top,
                targetRight = target.right,
                targetBottom = target.bottom,
                minTopPx = dp(48),
                maxBottomPx = dm.heightPixels - dp(80),
                clearancePx = dp(16),
            ) ?: return@post
            params.y = newY
            lastBubbleY = newY
            runCatching { windowManager.updateViewLayout(bubble, params) }
        }
    }

    fun updateVoiceAudioLevel(level: Float) {
        lastAudioLevel = level.coerceIn(0f, 1f)
        mainHandler.post {
            syncMotionState()
        }
    }

    private fun hideExpandedPanelOnly() {
        stopGlowAnimation()
        hideSoftKeyboard()
        isBubbleFocusable = false
        removeViewSafely(bottomBarContainer)
        bottomBarContainer = null
        bottomBarParams = null
        headerWaveform = null
        headerStatusDot = null
        headerStatusText = null
        modeContentHost = null
        typeInputRow = null
        typeEditText = null
        talkActionBtn = null
        typeActionBtn = null
        filesActionBtn = null
        shareActionBtn = null
        researchActionBtn = null
        stopActionBtn = null
    }

    private fun hideCollapsedBubbleInternal() {
        snapAnimator?.cancel()
        snapAnimator = null
        removeViewSafely(collapsedBubble)
        collapsedBubble = null
        collapsedOrbView = null
        collapsedBubbleParams = null
        hideDismissTargetInternal()
    }

    private fun hideBottomBarInternal() {
        stopGlowAnimation()
        hideExpandedPanelOnly()
        hideCollapsedBubbleInternal()
    }

    private fun hidePillInternal() {
        stopGlowAnimation()
        removeViewSafely(pillContainer)
        pillContainer = null
        pillStatusLabel = null
        pillBackground = null
    }

    private fun clearTransientBubbleState(clearImage: Boolean, clearFiles: Boolean) {
        if (clearImage) {
            lastGeneratedImageFile = null
            lastGeneratedImagePrompt = null
        }
        if (clearFiles) {
            filesResults = emptyList()
            filesStatusMessage = null
            pendingFileConsentEntry = null
            filesSummaryTitle = null
            filesSummaryBody = null
            filesSummaryCitations = emptyList()
            filesSummarizing = false
        }
    }

    fun updatePillState(statusText: String?, isActive: Boolean) {
        mainHandler.post {
            lastStatus = statusText
            if (isBarVisible && bottomBarContainer != null) {
                headerStatusText?.text = statusText ?: defaultStatusLabel()
            } else if (isActive) {
                showStopPillInternal()
                updatePillStateInternal(statusText, isActive = true)
            } else {
                hidePillInternal()
            }
        }
    }

    fun showHighlight(bounds: Rect, label: String? = null, durationMs: Long = 4_000L) {
        mainHandler.post {
            dismissHighlightInternal()
            val palette = OverlayPalette.from(context)
            val pad = dp(6)
            val left = (bounds.left - pad).coerceAtLeast(0)
            val top = (bounds.top - pad).coerceAtLeast(0)
            val width = (bounds.width() + pad * 2).coerceAtLeast(dp(32))
            val height = (bounds.height() + pad * 2).coerceAtLeast(dp(32))

            val ring = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(18).toFloat()
                    setColor(if (palette.isDark) Color.parseColor("#24FFFFFF") else Color.parseColor("#24000000"))
                    setStroke(dp(2), palette.textPrimary)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            val params = WindowManager.LayoutParams(
                width,
                height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = left
                y = top
            }

            runCatching {
                windowManager.addView(ring, params)
                highlightView = ring
                if (!label.isNullOrBlank()) {
                    Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                }
                val dismiss = Runnable { dismissHighlightInternal() }
                highlightDismissRunnable = dismiss
                mainHandler.postDelayed(dismiss, durationMs)
            }.onFailure { error ->
                Log.w(TAG, "Could not show highlight overlay: ${error.javaClass.simpleName}")
            }
        }
    }

    private fun dismissHighlightInternal() {
        highlightDismissRunnable?.let(mainHandler::removeCallbacks)
        highlightDismissRunnable = null
        removeViewSafely(highlightView)
        highlightView = null
    }

    /**
     * Merges grounded search / result cards directly into the single unified bubble (BubbleMode.RESULT).
     * No separate overlay window is created.
     */
    fun showSearchResultBubble(
        query: String,
        answer: String,
        sources: List<GroundedSource>,
        onOpenUrl: (String) -> Unit,
        onOpenFullSearch: () -> Unit,
    ) {
        val card = ResultCardParser.fromGroundedSearch(query, answer, sources)
        showResultCardBubble(
            card = card,
            onCopy = {},
            onShare = {},
            onOpenUrl = onOpenUrl,
            onOpenFullSearch = onOpenFullSearch,
        )
    }

    fun showResultCardBubble(
        card: ResultCard,
        onCopy: (String) -> Unit,
        onShare: (String) -> Unit,
        onOpenUrl: (String) -> Unit,
        onOpenFullSearch: (() -> Unit)? = null,
    ) {
        mainHandler.post {
            latestResultCard = card
            latestResultCopyHandler = onCopy
            latestResultShareHandler = onShare
            latestResultOpenUrlHandler = onOpenUrl
            latestResultOpenFullHandler = onOpenFullSearch
            activeMode = BubbleMode.RESULT
            isBarVisible = true
            if (isBarCollapsed) {
                expandFromOrbAnimated()
            } else {
                showOrUpdateUnifiedBubbleInternal()
                renderActiveModeContent()
            }
        }
    }

    /**
     * Opens the unified bubble directly in Files mode with metadata-only matches.
     */
    fun showFilesMode(query: String, matches: List<FileIndexEntry>) {
        mainHandler.post {
            filesQueryText = query
            filesResults = matches
            filesSearching = false
            filesStatusMessage = if (matches.isEmpty()) "No matching files found." else null
            filesSummaryTitle = null
            filesSummaryBody = null
            filesSummaryCitations = emptyList()
            pendingFileConsentEntry = null
            activeMode = BubbleMode.FILES
            isBarVisible = true
            if (isBarCollapsed) {
                expandFromOrbAnimated()
            } else {
                showOrUpdateUnifiedBubbleInternal()
                renderActiveModeContent()
            }
        }
    }

    /**
     * Shows generated images inline inside the unified bubble (BubbleMode.IMAGE).
     * Persistent until the user presses Close or Stop.
     */
    fun showGeneratedImageBubble(imageFile: java.io.File, prompt: String) {
        mainHandler.post {
            lastGeneratedImageFile = imageFile
            lastGeneratedImagePrompt = prompt
            activeMode = BubbleMode.IMAGE
            isBarVisible = true
            if (isBarCollapsed) {
                expandFromOrbAnimated()
            } else {
                showOrUpdateUnifiedBubbleInternal()
                renderActiveModeContent()
            }
        }
    }

    fun dismissSearchBubble() {
        mainHandler.post {
            latestResultCard = null
            if (activeMode == BubbleMode.RESULT) {
                activeMode = BubbleMode.CHAT
                renderActiveModeContent()
            }
        }
    }

    fun hideAll() {
        killSwitch.removeStopListener(stopListener)
        overlayScope.cancel()
        mainHandler.post {
            stopGlowAnimation()
            dismissHighlightInternal()
            clearTransientBubbleState(clearImage = true, clearFiles = true)
            readoutSpeaker.shutdown()
            approvalController.cancelActive()
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            hidePillInternal()
            isBarVisible = false
            isBarCollapsed = false
            hideBottomBarInternal()
            notificationManager.cancel(NOTIFICATION_ID)
        }
    }

    @Volatile
    private var liveVoiceModeActive: Boolean = false

    fun setLiveVoiceActive(active: Boolean) {
        liveVoiceModeActive = active
    }

    fun isVoiceApprovalReadoutActive(): Boolean =
        approvalController.isReadoutOrTailActive() || (!liveVoiceModeActive && readoutSpeaker.isSpeaking())

    fun isVoiceApprovalReadoutStillPlaying(): Boolean =
        approvalController.isReadoutStillPlaying() || (!liveVoiceModeActive && readoutSpeaker.isSpeaking())

    fun hasActiveVoiceApproval(): Boolean =
        approvalController.isAwaitingVoiceApproval()

    fun markActiveReadoutFinished(): Boolean {
        val activeCh = approvalController.activeChallenge()
        val transitioned = approvalController.markActiveReadoutFinished()
        if (transitioned) {
            val shortId = activeCh?.let { ApprovalDeduplicator.shortId(it.fingerprint) } ?: "none"
            Log.i(TAG, "TIMING approval: id=$shortId event=readout_done mode=live")
            activeConfirmBadgeUpdater?.invoke(
                "Say \"Yes\", \"Go ahead\", \"Send\" or \"Haan bhej do\" (20s)",
                System.currentTimeMillis() + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS,
            )
        }
        return transitioned
    }

    fun validateApprovalToken(token: ApprovalToken?, currentFingerprint: String): Boolean =
        approvalController.consumeForDispatch(token, currentFingerprint) == ApprovalRejectionReason.NONE

    fun submitLiveMicTranscriptForApproval(
        transcript: String,
        isSpeakerPlaying: Boolean,
    ): VoiceTranscriptResult {
        val activeCh = approvalController.activeChallenge()
        val shortId = activeCh?.let { ApprovalDeduplicator.shortId(it.fingerprint) } ?: "none"
        val result = approvalController.submitTranscript(
            transcript = transcript,
            source = TranscriptSource.LIVE_MIC,
            isDeviceLocked = keyguardManager.isKeyguardLocked,
            isSpeakerPlaying = isSpeakerPlaying || (!liveVoiceModeActive && readoutSpeaker.isSpeaking()),
            hasExternalAudioPlaying = audioManager.isMusicActive,
        )
        if (result.handled) {
            Log.i(
                TAG,
                "TIMING approval: id=$shortId event=decision decision=${result.decision} approved=${result.approved} retry=${result.retryRequested} reason=${result.rejectedReason}",
            )
            if (result.retryRequested && activeCh != null) {
                activeConfirmBadgeUpdater?.invoke(
                    "Didn't catch that — say Allow, Send, Yes, Haan or Bhej do (20s)",
                    approvalController.activeChallenge()?.expiresAtMs ?: (System.currentTimeMillis() + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS),
                )
                Log.i(TAG, "TIMING approval: id=$shortId event=unclear_retry")
                onApprovalRetryRequested?.invoke(activeCh.readoutText)
            } else if (!result.approved) {
                val hint = when (result.rejectedReason) {
                    ApprovalRejectionReason.SPEAKER_PLAYING -> "Other media is still playing — tap Allow or Deny"
                    ApprovalRejectionReason.ECHO_TAIL -> "Please repeat Send / Bhej do or tap Allow"
                    ApprovalRejectionReason.DEVICE_LOCKED -> "Unlock phone first to approve"
                    else -> null
                }
                if (hint != null) {
                    activeConfirmBadgeUpdater?.invoke(
                        hint,
                        approvalController.activeChallenge()?.expiresAtMs ?: (System.currentTimeMillis() + 5_000L),
                    )
                }
            }
        }
        return result
    }

    suspend fun requestConfirmation(
        appLabel: String,
        actionSummary: String,
        reason: String,
        timeoutMs: Long = CONFIRM_TIMEOUT_MS,
    ): Boolean {
        val token = requestConfirmationToken(
            SafetyDecision.Confirm(
                reason = reason,
                appLabel = appLabel,
                actionSummary = actionSummary,
                voiceApprovalEligible = false,
                approvalKind = ApprovalKind.OTHER,
            ),
            overrideTimeoutMs = timeoutMs,
        )
        return token != null
    }

    suspend fun requestConfirmationToken(
        confirm: SafetyDecision.Confirm,
        overrideTimeoutMs: Long? = null,
    ): ApprovalToken? {
        val dedupeKey = confirm.fingerprint.ifBlank {
            ApprovalFingerprint.compute(
                kind = confirm.approvalKind,
                packageName = confirm.appLabel,
                recipient = confirm.recipient,
                appOrNumber = confirm.appOrNumber,
                messageText = confirm.messageText,
                actionSummary = confirm.actionSummary,
            )
        }
        val shortId = ApprovalDeduplicator.shortId(dedupeKey)
        val acquired = approvalDeduplicator.tryAcquire(
            fingerprint = dedupeKey,
            userTurnSeq = userTurnSeq.get(),
        )
        if (acquired is AcquireApprovalResult.SkipDuplicate) {
            Log.i(TAG, "TIMING approval: id=${acquired.requestId} event=dedupe_skip reason=${acquired.reason}")
            return null
        }

        val deferred = CompletableDeferred<ApprovalToken?>()
        val requestStartMs = System.currentTimeMillis()
        val voiceEligible = confirm.voiceApprovalEligible
        val effectiveTimeoutMs = overrideTimeoutMs ?: if (voiceEligible) {
            VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS
        } else {
            CONFIRM_TIMEOUT_MS
        }
        val lockedNow = keyguardManager.isKeyguardLocked
        var allowReadoutAndVoice = voiceEligible && !lockedNow

        // Keep speaker safety check: request audio focus to pause other media BEFORE readout,
        // and confirm it actually paused. If it won't pause, fall back to tap-only approval.
        var mediaPausedFailed = false
        if (allowReadoutAndVoice) {
            val pausedOk = requestApprovalAudioFocusAndConfirmPaused(shortId)
            if (!pausedOk) {
                allowReadoutAndVoice = false
                mediaPausedFailed = true
            }
        }
        val useLiveVoiceReadout = allowReadoutAndVoice && liveVoiceModeActive

        val challenge = approvalController.startChallenge(
            confirm = confirm.copy(
                voiceApprovalEligible = allowReadoutAndVoice,
                fingerprint = dedupeKey,
            ),
            readoutRequired = allowReadoutAndVoice,
        ) { approved, token ->
            deferred.complete(if (approved) token else null)
        }
        Log.i(
            TAG,
            "TIMING approval: id=$shortId event=shown voiceEligible=$allowReadoutAndVoice mediaBlocked=$mediaPausedFailed locked=$lockedNow",
        )

        val fallbackReadoutTimeout = Runnable {
            if (approvalController.activeChallenge()?.challengeId == challenge.challengeId &&
                approvalController.activeChallenge()?.phase == ApprovalPhase.READING_OUT
            ) {
                if (useLiveVoiceReadout) {
                    Log.w(TAG, "TIMING approval: id=$shortId event=readout_timeout mode=live_tap_only")
                } else {
                    Log.w(TAG, "TIMING approval: id=$shortId event=readout_timeout mode=tts_tap_only")
                    readoutSpeaker.stop()
                }
                approvalController.markReadoutFailedTapOnly(challenge.challengeId)
                activeConfirmBadgeUpdater?.invoke(
                    "Readout timed out — tap Allow or Deny",
                    System.currentTimeMillis() + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS,
                )
            }
        }

        withContext(Dispatchers.Main) {
            readoutSpeaker.stop()
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            val useMainBubble = confirm.approvalKind == ApprovalKind.CALL ||
                confirm.approvalKind == ApprovalKind.MESSAGE ||
                confirm.approvalKind == ApprovalKind.SIGN_IN
            val statusBadge = if (useMainBubble) {
                showInlineBubbleApprovalInternal(
                    confirm = confirm.copy(voiceApprovalEligible = allowReadoutAndVoice, fingerprint = dedupeKey),
                    challenge = challenge,
                    isLocked = lockedNow,
                    timeoutMs = effectiveTimeoutMs,
                )
            } else {
                showConfirmCardInternal(
                    confirm = confirm.copy(voiceApprovalEligible = allowReadoutAndVoice, fingerprint = dedupeKey),
                    challenge = challenge,
                    isLocked = lockedNow,
                    timeoutMs = effectiveTimeoutMs,
                )
            }
            activeConfirmBadgeUpdater = statusBadge
            if (mediaPausedFailed) {
                statusBadge?.invoke(
                    "Other media is still playing — tap Allow or Deny",
                    System.currentTimeMillis() + effectiveTimeoutMs,
                )
                onMediaPauseFailed?.invoke(challenge.readoutText)
            } else if (useLiveVoiceReadout) {
                Log.i(TAG, "TIMING approval: id=$shortId event=readout_start mode=live")
                mainHandler.postDelayed(fallbackReadoutTimeout, 10_000L)
            } else if (allowReadoutAndVoice) {
                Log.i(TAG, "TIMING approval: id=$shortId event=readout_start mode=tts")
                mainHandler.postDelayed(fallbackReadoutTimeout, 8_000L)
                readoutSpeaker.speak(
                    utteranceId = challenge.challengeId,
                    text = challenge.readoutText,
                    onDone = {
                        mainHandler.removeCallbacks(fallbackReadoutTimeout)
                        approvalController.markReadoutFinished(challenge.challengeId)
                        Log.i(TAG, "TIMING approval: id=$shortId event=readout_done mode=tts elapsed=${System.currentTimeMillis() - requestStartMs}ms")
                        statusBadge?.invoke(
                            "Say \"Yes\", \"Go ahead\", \"Send\" or \"Haan bhej do\" (20s)",
                            System.currentTimeMillis() + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS,
                        )
                    },
                    onError = {
                        mainHandler.removeCallbacks(fallbackReadoutTimeout)
                        approvalController.markReadoutFailedTapOnly(challenge.challengeId)
                        statusBadge?.invoke(
                            "Readout unavailable — tap Allow or Deny",
                            System.currentTimeMillis() + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS,
                        )
                    },
                )
            }
        }

        // Allow extra headroom in case one unclear retry adds a fresh 20s window.
        val waitLimitMs = if (allowReadoutAndVoice) {
            effectiveTimeoutMs * 2L + 22_000L
        } else {
            effectiveTimeoutMs
        }
        val result = try {
            withTimeoutOrNull(waitLimitMs) {
                deferred.await()
            }
        } finally {
            releaseApprovalAudioFocus(shortId)
        }

        if (result != null) {
            approvalDeduplicator.markApprovedOrRunning(dedupeKey)
            Log.i(TAG, "TIMING approval: id=$shortId event=approved by_voice=${result.approvedByVoice} elapsed=${System.currentTimeMillis() - requestStartMs}ms")
        } else {
            approvalDeduplicator.markCancelled(dedupeKey)
            Log.i(TAG, "TIMING approval: id=$shortId event=cancelled elapsed=${System.currentTimeMillis() - requestStartMs}ms")
        }

        withContext(Dispatchers.Main) {
            mainHandler.removeCallbacks(fallbackReadoutTimeout)
            readoutSpeaker.stop()
            activeConfirmBadgeUpdater = null
            if (approvalController.activeChallenge()?.challengeId == challenge.challengeId) {
                approvalController.cancelActive()
            }
            dismissConfirmCardInternal()
        }
        return result
    }

    // ---- Morph transitions (orb <-> unified bubble) ----

    private fun currentOrbCenter(): Pair<Float, Float> {
        val dm = context.resources.displayMetrics
        val size = dp(ORB_SIZE_DP).toFloat()
        val x = if (lastBubbleX >= 0) lastBubbleX.toFloat() else (dm.widthPixels - size - dp(8))
        val y = if (lastBubbleY >= 0) lastBubbleY.toFloat() else (dm.heightPixels * 0.62f)
        return (x + size / 2f) to (y + size / 2f)
    }

    private fun collapseToOrbAnimated() {
        val panel = bottomBarContainer
        isBarCollapsed = true
        isTypeInputOpen = false
        setBubbleFocusable(false)
        hideSoftKeyboard()

        val duration = if (isReducedMotion() || isScreenOff) 0L else MORPH_DURATION_MS
        if (panel != null && panel.isAttachedToWindow && duration > 0L) {
            val dm = context.resources.displayMetrics
            val (orbCx, orbCy) = currentOrbCenter()
            val bubbleW = panel.width.takeIf { it > 0 }?.toFloat() ?: (dm.widthPixels - dp(24)).toFloat()
            val bubbleH = panel.height.takeIf { it > 0 }?.toFloat() ?: dp(260).toFloat()
            val bubbleCx = dm.widthPixels / 2f
            val bubbleCy = dm.heightPixels - dp(24) - bubbleH / 2f
            val morph = MorphGeometry.computeFromOrbToBubble(
                orbCenterX = orbCx,
                orbCenterY = orbCy,
                orbSizePx = dp(ORB_SIZE_DP).toFloat(),
                bubbleCenterX = bubbleCx,
                bubbleCenterY = bubbleCy,
                bubbleWidthPx = bubbleW,
                bubbleHeightPx = bubbleH,
            )
            panel.animate()
                .translationX(morph.deltaX)
                .translationY(morph.deltaY)
                .scaleX(morph.startScaleX)
                .scaleY(morph.startScaleY)
                .alpha(0f)
                .setDuration(duration)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .withEndAction {
                    hideExpandedPanelOnly()
                    if (isBarVisible && isBarCollapsed) {
                        showOrUpdateCollapsedBubbleInternal()
                    }
                }
                .start()
        } else {
            hideExpandedPanelOnly()
            if (isBarVisible) {
                showOrUpdateCollapsedBubbleInternal()
            }
        }
    }

    private fun expandFromOrbAnimated() {
        isBarCollapsed = false
        val orb = collapsedBubble
        val duration = if (isReducedMotion() || isScreenOff) 0L else MORPH_DURATION_MS
        if (orb != null && orb.isAttachedToWindow && duration > 0L) {
            orb.animate()
                .scaleX(0.68f)
                .scaleY(0.68f)
                .alpha(0f)
                .setDuration(90L)
                .withEndAction {
                    hideCollapsedBubbleInternal()
                    if (isBarVisible && !isBarCollapsed) {
                        showOrUpdateUnifiedBubbleInternal(morphFromOrb = true)
                    }
                }
                .start()
        } else {
            hideCollapsedBubbleInternal()
            if (isBarVisible) {
                showOrUpdateUnifiedBubbleInternal(morphFromOrb = false)
            }
        }
    }

    // ---- Collapsed FluidOrbView ----

    @SuppressLint("ClickableViewAccessibility")
    private fun showOrUpdateCollapsedBubbleInternal() {
        val dm = context.resources.displayMetrics
        val size = dp(ORB_SIZE_DP)
        val palette = OverlayPalette.from(context)
        isDarkPaletteCached = palette.isDark

        if (collapsedBubble == null) {
            val orbView = FluidOrbView(context).apply {
                layoutParams = LinearLayout.LayoutParams(size, size)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            collapsedOrbView = orbView

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(orbView)
            }

            val startX = if (lastBubbleX >= 0) lastBubbleX else (dm.widthPixels - size - dp(8)).coerceAtLeast(dp(8))
            val startY = if (lastBubbleY >= 0) lastBubbleY else (dm.heightPixels * 0.62f).toInt()
            val params = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = startX
                y = startY
            }
            collapsedBubbleParams = params

            var downX = 0f
            var downY = 0f
            var startParamX = 0
            var startParamY = 0
            var moved = false

            container.setOnTouchListener { _, event ->
                val curDm = context.resources.displayMetrics
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startParamX = params.x
                        startParamY = params.y
                        moved = false
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (!moved && (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6))) {
                            moved = true
                            showDismissTargetInternal()
                        }
                        if (moved) {
                            params.x = (startParamX + dx.toInt()).coerceIn(0, (curDm.widthPixels - size).coerceAtLeast(0))
                            params.y = (startParamY + dy.toInt()).coerceIn(dp(36), (curDm.heightPixels - size - dp(24)).coerceAtLeast(dp(36)))
                            runCatching { windowManager.updateViewLayout(container, params) }
                            val inZone = FloatingBubbleGeometry.isInDismissZone(
                                params.x + size / 2,
                                params.y + size / 2,
                                curDm.widthPixels,
                                curDm.heightPixels,
                                dp(DISMISS_BOTTOM_OFFSET_DP),
                                dp(DISMISS_RADIUS_DP),
                            )
                            dismissTargetView?.background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(if (inZone) palette.red else palette.surface)
                                setStroke(dp(2), if (inZone) Color.WHITE else palette.red)
                            }
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            val inZone = FloatingBubbleGeometry.isInDismissZone(
                                params.x + size / 2,
                                params.y + size / 2,
                                curDm.widthPixels,
                                curDm.heightPixels,
                                dp(DISMISS_BOTTOM_OFFSET_DP),
                                dp(DISMISS_RADIUS_DP),
                            )
                            hideDismissTargetInternal()
                            if (inZone) {
                                Log.i(TAG, "Orb dragged to dismiss target: stopping voice session")
                                triggerStopAll()
                            } else {
                                val targetX = FloatingBubbleGeometry.snapToHorizontalEdge(params.x, size, curDm.widthPixels, dp(8))
                                lastBubbleX = targetX
                                lastBubbleY = params.y
                                animateBubbleSnapX(container, params, targetX)
                            }
                        } else {
                            expandFromOrbAnimated()
                        }
                        true
                    }

                    else -> false
                }
            }

            runCatching {
                val reduce = isReducedMotion() || isScreenOff
                container.scaleX = if (reduce) 1f else 0.75f
                container.scaleY = if (reduce) 1f else 0.75f
                container.alpha = if (reduce) 1f else 0f
                windowManager.addView(container, params)
                collapsedBubble = container
                if (!reduce) {
                    container.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(200L)
                        .setInterpolator(OvershootInterpolator(1.1f))
                        .start()
                }
            }.onFailure { error ->
                Log.w(TAG, "Could not add floating orb: ${error.javaClass.simpleName}")
            }
        }
        syncMotionState()
    }

    private fun showDismissTargetInternal() {
        if (dismissTargetView != null) return
        val palette = OverlayPalette.from(context)
        val size = dp(58)
        val view = TextView(context).apply {
            text = "✕"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.surface)
                setStroke(dp(2), palette.red)
            }
            elevation = dp(12).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(DISMISS_BOTTOM_OFFSET_DP - 29)
        }
        runCatching {
            view.scaleX = 0.65f
            view.scaleY = 0.65f
            view.alpha = 0f
            windowManager.addView(view, params)
            dismissTargetView = view
            view.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(150L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun hideDismissTargetInternal() {
        removeViewSafely(dismissTargetView)
        dismissTargetView = null
    }

    // ---- Unified Expanded Bubble ----

    private fun showOrUpdateUnifiedBubbleInternal(morphFromOrb: Boolean = false) {
        val dm = context.resources.displayMetrics
        val palette = OverlayPalette.from(context)
        isDarkPaletteCached = palette.isDark
        val bubbleWidth = (dm.widthPixels - dp(24)).coerceAtLeast(dp(280))

        if (bottomBarContainer == null) {
            val root = UnifiedBubbleRoot(
                context = context,
                onOutsideTouch = {
                    if (BubbleOutsideTouchPolicy.shouldCollapseOnOutsideTouch(hasPendingApproval())) {
                        collapseToOrbAnimated()
                    }
                    // Pending approvals stay visible and outside touch NEVER approves anything.
                },
                onBackPressed = {
                    if (hasPendingApproval()) {
                        // Do not auto-approve or hide pending consent; just drop keyboard focus.
                        setBubbleFocusable(false)
                        hideSoftKeyboard()
                        true
                    } else if (isTypeInputOpen) {
                        isTypeInputOpen = false
                        setBubbleFocusable(false)
                        hideSoftKeyboard()
                        typeInputRow?.visibility = View.GONE
                        updateHeaderAndActions()
                        true
                    } else {
                        collapseToOrbAnimated()
                        true
                    }
                },
            ).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(12))
                background = makeFrostedGlassBackground(
                    palette = palette,
                    cornerRadiusPx = dp(24).toFloat(),
                    topColor = palette.surface,
                    bottomColor = palette.surfaceBottom,
                    strokeColor = palette.borderStrong,
                )
                clipToOutline = true
                elevation = dp(16).toFloat()
                if (!isReducedMotion()) {
                    layoutTransition = LayoutTransition().apply {
                        setDuration(180L)
                        enableTransitionType(LayoutTransition.APPEARING)
                        enableTransitionType(LayoutTransition.DISAPPEARING)
                    }
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }

            // Drag/minimise grab handle
            val handle = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(2).toFloat()
                    setColor(palette.borderStrong)
                }
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(3)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(8)
                }
                setOnClickListener { collapseToOrbAnimated() }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            root.addView(handle)

            // Header: dot + status + live waveform + Orb collapse button
            val statusDot = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(8) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            headerStatusDot = statusDot

            val statusText = TextView(context).apply {
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                paint.isFakeBoldText = true
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            headerStatusText = statusText

            val wave = VoiceWaveformView(context, barCount = 5, barColor = palette.textPrimary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(20)).apply { rightMargin = dp(8) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            headerWaveform = wave

            val orbChip = makeChipButton("Orb", palette) {
                collapseToOrbAnimated()
            }

            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), dp(8))
                addView(statusDot)
                addView(statusText)
                addView(wave)
                addView(orbChip)
            }
            root.addView(headerRow)

            // Bounded scrollable body hosting CHAT / FILES / RESULT / IMAGE modes
            val contentHost = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            modeContentHost = contentHost

            val maxScrollPx = (dm.heightPixels * 0.40f).toInt().coerceAtLeast(dp(160))
            val bodyScroll = object : ScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val cappedSpec = MeasureSpec.makeMeasureSpec(maxScrollPx, MeasureSpec.AT_MOST)
                    super.onMeasure(widthMeasureSpec, cappedSpec)
                }
            }.apply {
                isVerticalScrollBarEnabled = true
                isFillViewport = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
                addView(contentHost)
            }
            root.addView(bodyScroll)

            // Optional inline Type input bar (focusable only while open)
            val inputField = EditText(context).apply {
                hint = "Type a command or message…"
                setHintTextColor(palette.textSecondary)
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                maxLines = 3
                imeOptions = EditorInfo.IME_ACTION_SEND
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(palette.cardSurface)
                    setStroke(dp(1), palette.border)
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_SEND) {
                        submitInlineTypeText()
                        true
                    } else {
                        false
                    }
                }
            }
            typeEditText = inputField

            val sendBtn = makeChipButton("Send", palette, filled = true) {
                submitInlineTypeText()
            }
            val typeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = if (isTypeInputOpen) View.VISIBLE else View.GONE
                setPadding(0, 0, 0, dp(8))
                addView(inputField)
                addView(makeSpacer(dp(6)))
                addView(sendBtn)
            }
            typeInputRow = typeRow
            root.addView(typeRow)

            // Divider
            root.addView(
                View(context).apply {
                    setBackgroundColor(palette.border)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1),
                    ).apply { bottomMargin = dp(8) }
                },
            )

            // 6 Action Options strip (scrollable horizontally for large font accessibility)
            val actionScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val talkBtn = makeActionOption("Talk", palette) {
                controlCallbacks?.onToggleMute?.invoke()
            }
            val typeBtn = makeActionOption("Type", palette) {
                toggleInlineTypeInput()
            }
            val filesBtn = makeActionOption("Files", palette) {
                activeMode = if (activeMode == BubbleMode.FILES) BubbleMode.CHAT else BubbleMode.FILES
                if (activeMode == BubbleMode.FILES && filesResults.isEmpty() && !filesSearching) {
                    runInlineFileSearch(filesQueryText)
                }
                renderActiveModeContent()
                updateHeaderAndActions()
            }
            val shareBtn = makeActionOption("Share", palette) {
                controlCallbacks?.onToggleScreenShare?.invoke()
            }
            val researchBtn = makeActionOption("Research", palette) {
                collapseToOrbAnimated()
                controlCallbacks?.onOpenResearch?.invoke()
            }
            val stopBtn = makeActionOption("Stop", palette, isStop = true) {
                Log.i(TAG, "STOP clicked from unified bubble: stopping task and full voice session")
                triggerStopAll()
            }

            talkActionBtn = talkBtn
            typeActionBtn = typeBtn
            filesActionBtn = filesBtn
            shareActionBtn = shareBtn
            researchActionBtn = researchBtn
            stopActionBtn = stopBtn

            listOf(talkBtn, typeBtn, filesBtn, shareBtn, researchBtn, stopBtn).forEachIndexed { idx, btn ->
                actionRow.addView(btn)
                if (idx < 5) actionRow.addView(makeSpacer(dp(6)))
            }
            actionScroll.addView(actionRow)
            root.addView(actionScroll)

            val params = WindowManager.LayoutParams(
                bubbleWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                buildBubbleWindowFlags(focusable = isBubbleFocusable),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(24)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            bottomBarParams = params

            runCatching {
                val doMorph = morphFromOrb && !isReducedMotion() && !isScreenOff
                if (doMorph) {
                    val (orbCx, orbCy) = currentOrbCenter()
                    val estBubbleH = dp(240).toFloat()
                    val morph = MorphGeometry.computeFromOrbToBubble(
                        orbCenterX = orbCx,
                        orbCenterY = orbCy,
                        orbSizePx = dp(ORB_SIZE_DP).toFloat(),
                        bubbleCenterX = dm.widthPixels / 2f,
                        bubbleCenterY = dm.heightPixels - dp(24) - estBubbleH / 2f,
                        bubbleWidthPx = bubbleWidth.toFloat(),
                        bubbleHeightPx = estBubbleH,
                    )
                    root.translationX = morph.deltaX
                    root.translationY = morph.deltaY
                    root.scaleX = morph.startScaleX
                    root.scaleY = morph.startScaleY
                    root.alpha = 0.25f
                }
                windowManager.addView(root, params)
                bottomBarContainer = root
                if (doMorph) {
                    root.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(MORPH_DURATION_MS)
                        .setInterpolator(DecelerateInterpolator(1.8f))
                        .start()
                }
            }.onFailure { error ->
                Log.w(TAG, "Could not add unified bubble: ${error.javaClass.simpleName}")
            }
        }

        updateHeaderAndActions()
        renderActiveModeContent()
    }

    private fun buildBubbleWindowFlags(focusable: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        if (!focusable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        return flags
    }

    private fun setBubbleFocusable(focusable: Boolean) {
        if (isBubbleFocusable == focusable) return
        isBubbleFocusable = focusable
        val root = bottomBarContainer ?: return
        val params = bottomBarParams ?: return
        params.flags = buildBubbleWindowFlags(focusable)
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun hideSoftKeyboard() {
        val token = typeEditText?.windowToken ?: bottomBarContainer?.windowToken ?: return
        runCatching { imm.hideSoftInputFromWindow(token, 0) }
    }

    private fun showSoftKeyboardFor(editText: EditText) {
        editText.requestFocus()
        mainHandler.postDelayed({
            runCatching { imm.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT) }
        }, 90L)
    }

    private fun toggleInlineTypeInput() {
        isTypeInputOpen = !isTypeInputOpen
        typeInputRow?.visibility = if (isTypeInputOpen) View.VISIBLE else View.GONE
        if (isTypeInputOpen) {
            setBubbleFocusable(true)
            typeEditText?.let(::showSoftKeyboardFor)
        } else {
            setBubbleFocusable(false)
            hideSoftKeyboard()
        }
        updateHeaderAndActions()
    }

    private fun submitInlineTypeText() {
        val text = typeEditText?.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        typeEditText?.text?.clear()
        isTypeInputOpen = false
        typeInputRow?.visibility = View.GONE
        setBubbleFocusable(false)
        hideSoftKeyboard()
        lastCaption = text
        activeMode = BubbleMode.CHAT
        renderActiveModeContent()
        updateHeaderAndActions()
        val cb = controlCallbacks
        if (cb != null) {
            cb.onSubmitText(text)
        }
    }

    private fun triggerStopAll() {
        killSwitch.triggerStop()
        controlCallbacks?.onStopAll?.invoke()
        isBarVisible = false
        isBarCollapsed = false
        isTypeInputOpen = false
        clearTransientBubbleState(clearImage = true, clearFiles = true)
        hideBottomBarInternal()
        hidePillInternal()
    }

    private fun defaultStatusLabel(): String = when (effectiveVisualState()) {
        NexTeraVisualState.ERROR -> "Error"
        NexTeraVisualState.CONNECTING -> "Connecting to NexTera Server…"
        NexTeraVisualState.SPEAKING -> "Speaking"
        NexTeraVisualState.THINKING -> "Thinking…"
        NexTeraVisualState.ACTING -> "Acting"
        NexTeraVisualState.LISTENING -> if (lastMuted) "Muted" else if (lastScreenSharing) "Sharing screen" else "Listening"
        NexTeraVisualState.IDLE -> if (lastMuted) "Muted" else "Ready"
    }

    private fun updateHeaderAndActions() {
        val palette = OverlayPalette.from(context)
        val state = effectiveVisualState()
        val dotColor = when {
            state == NexTeraVisualState.ERROR || lastMuted -> palette.red
            state == NexTeraVisualState.LISTENING ||
                state == NexTeraVisualState.SPEAKING ||
                state == NexTeraVisualState.ACTING ||
                lastScreenSharing -> palette.green
            else -> palette.textSecondary
        }
        headerStatusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
        headerStatusText?.text = lastStatus ?: defaultStatusLabel()

        styleActionOption(
            talkActionBtn,
            label = if (lastMuted) "Unmute" else "Talk",
            palette = palette,
            isActive = !lastMuted && isBarVisible,
            indicatorColor = if (lastMuted) palette.red else palette.green,
        )
        styleActionOption(
            typeActionBtn,
            label = "Type",
            palette = palette,
            isActive = isTypeInputOpen,
        )
        styleActionOption(
            filesActionBtn,
            label = "Files",
            palette = palette,
            isActive = activeMode == BubbleMode.FILES,
        )
        styleActionOption(
            shareActionBtn,
            label = if (lastScreenSharing) "Sharing" else "Share",
            palette = palette,
            isActive = lastScreenSharing,
            indicatorColor = if (lastScreenSharing) palette.green else null,
        )
        styleActionOption(
            researchActionBtn,
            label = "Research",
            palette = palette,
            isActive = false,
        )
        styleActionOption(
            stopActionBtn,
            label = "Stop",
            palette = palette,
            isActive = false,
            isStop = true,
        )
    }

    private fun renderActiveModeContent() {
        val host = modeContentHost ?: return
        val palette = OverlayPalette.from(context)
        host.removeAllViews()
        when (activeMode) {
            BubbleMode.CHAT -> renderChatMode(host, palette)
            BubbleMode.FILES -> renderFilesMode(host, palette)
            BubbleMode.RESULT -> renderResultMode(host, palette)
            BubbleMode.IMAGE -> renderImageMode(host, palette)
            BubbleMode.APPROVAL -> renderApprovalMode(host, palette)
        }
    }

    private fun renderApprovalMode(host: LinearLayout, palette: OverlayPalette) {
        val pending = pendingBubbleApproval ?: run {
            renderChatMode(host, palette)
            return
        }
        val confirm = pending.confirm
        val challenge = pending.challenge
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(palette.confirmSurface)
                setStroke(dp(1), palette.borderStrong)
            }
        }
        card.addView(
            TextView(context).apply {
                text = when (confirm.approvalKind) {
                    ApprovalKind.CALL -> "Confirm call?"
                    ApprovalKind.MESSAGE -> "Confirm message?"
                    ApprovalKind.SIGN_IN -> "Confirm sign-in?"
                    ApprovalKind.OTHER -> "Confirm action?"
                }
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                paint.isFakeBoldText = true
            },
        )
        card.addView(
            TextView(context).apply {
                text = "App: ${confirm.appLabel}"
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setPadding(0, dp(6), 0, 0)
            },
        )
        confirm.recipient?.takeIf { it.isNotBlank() }?.let { rec ->
            card.addView(
                TextView(context).apply {
                    text = "To: $rec"
                    setTextColor(palette.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    paint.isFakeBoldText = true
                    setPadding(0, dp(2), 0, 0)
                },
            )
        }
        confirm.appOrNumber?.takeIf { it.isNotBlank() && it != confirm.appLabel }?.let { num ->
            card.addView(
                TextView(context).apply {
                    text = "Number / App: $num"
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, dp(2), 0, 0)
                },
            )
        }
        confirm.messageText?.takeIf { it.isNotBlank() }?.let { msg ->
            card.addView(
                TextView(context).apply {
                    text = "Message: \"$msg\""
                    setTextColor(palette.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(0, dp(4), 0, 0)
                },
            )
        }
        val statusView = TextView(context).apply {
            text = pending.badgeText
            setTextColor(if (confirm.voiceApprovalEligible && !pending.isLocked) palette.green else palette.red)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            paint.isFakeBoldText = true
            setPadding(0, dp(8), 0, 0)
        }
        val countdownView = TextView(context).apply {
            setTextColor(palette.red)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(10))
        }
        pending.statusView = statusView
        pending.countdownView = countdownView
        card.addView(statusView)
        card.addView(countdownView)

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val denyButton = Button(context).apply {
            text = "Deny"
            setAllCaps(false)
            setTextColor(palette.textPrimary)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(palette.chipSurface)
                setStroke(dp(1), palette.red)
            }
            setOnClickListener {
                Log.i(TAG, "Bubble confirmation denied by user (tap)")
                readoutSpeaker.stop()
                approvalController.submitTapDecision(challenge.challengeId, approved = false)
            }
        }
        val allowButton = Button(context).apply {
            text = "Allow"
            setAllCaps(false)
            setTextColor(palette.accentFg)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(palette.accentBg)
            }
            setOnClickListener {
                Log.i(TAG, "Bubble confirmation allowed by user (tap)")
                readoutSpeaker.stop()
                approvalController.submitTapDecision(challenge.challengeId, approved = true)
            }
        }
        buttonRow.addView(denyButton)
        buttonRow.addView(makeSpacer(dp(10)))
        buttonRow.addView(allowButton)
        card.addView(buttonRow)
        host.addView(card)
    }

    private fun showInlineBubbleApprovalInternal(
        confirm: SafetyDecision.Confirm,
        challenge: ActiveApprovalChallenge,
        isLocked: Boolean,
        timeoutMs: Long,
    ): (String, Long) -> Unit {
        bubbleWasHiddenBeforeApproval = !isBarVisible
        bubbleWasCollapsedBeforeApproval = isBarCollapsed
        if (activeMode != BubbleMode.APPROVAL) {
            bubbleApprovalReturnMode = activeMode
        }
        val initialBadge = when {
            confirm.voiceApprovalEligible && isLocked -> "Phone locked — unlock to approve"
            confirm.voiceApprovalEligible -> "Reading details aloud…"
            else -> "Tap Allow or Deny"
        }
        val pending = PendingBubbleApproval(
            confirm = confirm,
            challenge = challenge,
            isLocked = isLocked,
            badgeText = initialBadge,
            endAtMs = System.currentTimeMillis() + timeoutMs,
        )
        pendingBubbleApproval = pending
        activeMode = BubbleMode.APPROVAL
        isBarVisible = true

        // Expand the main bubble automatically if it was collapsed or hidden.
        if (isBarCollapsed) {
            expandFromOrbAnimated()
        } else {
            showOrUpdateUnifiedBubbleInternal(morphFromOrb = false)
        }
        renderActiveModeContent()

        val tick = object : Runnable {
            override fun run() {
                val cur = pendingBubbleApproval ?: return
                if (cur.challenge.challengeId != challenge.challengeId) return
                val activePhase = approvalController.activeChallenge()?.phase
                val remainingSec = ((cur.endAtMs - System.currentTimeMillis()).coerceAtLeast(0L) + 999L) / 1000L
                cur.countdownView?.text = if (activePhase == ApprovalPhase.READING_OUT) {
                    "Listening opens after readout…"
                } else {
                    "Auto-cancel in ${remainingSec}s"
                }
                mainHandler.postDelayed(this, 500L)
            }
        }
        countdownRunnable = tick
        tick.run()

        return { newBadgeText, newEndAtMs ->
            mainHandler.post {
                val cur = pendingBubbleApproval
                if (cur != null && cur.challenge.challengeId == challenge.challengeId) {
                    cur.badgeText = newBadgeText
                    cur.endAtMs = newEndAtMs
                    cur.statusView?.text = newBadgeText
                }
            }
        }
    }

    private fun renderChatMode(host: LinearLayout, palette: OverlayPalette) {
        val cap = lastCaption
        val bodyText = if (!cap.isNullOrBlank()) {
            cap
        } else {
            when (effectiveVisualState()) {
                NexTeraVisualState.LISTENING -> if (lastMuted) "Mic muted. Tap Talk or Type." else "Listening… speak naturally."
                NexTeraVisualState.CONNECTING -> "Connecting to NexTera Server…"
                NexTeraVisualState.THINKING -> "Thinking…"
                NexTeraVisualState.ACTING -> "Running task on screen…"
                NexTeraVisualState.ERROR -> "Voice error — tap Talk or Stop."
                else -> "Tap Talk, Type, Files, Share, or Research."
            }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(palette.cardSurface)
                setStroke(dp(1), palette.border)
            }
        }
        card.addView(
            TextView(context).apply {
                text = bodyText
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setLineSpacing(dp(2).toFloat(), 1f)
            },
        )
        if (!cap.isNullOrBlank()) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(6), 0, 0)
            }
            row.addView(
                makeChipButton("Copy", palette) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("NexTera", cap))
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                },
            )
            card.addView(row)
        }
        host.addView(card)
    }

    private fun renderFilesMode(host: LinearLayout, palette: OverlayPalette) {
        // Inline search bar inside unified bubble
        val queryInput = EditText(context).apply {
            setText(filesQueryText)
            hint = "Search files on phone…"
            setHintTextColor(palette.textSecondary)
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(palette.cardSurface)
                setStroke(dp(1), palette.border)
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) setBubbleFocusable(true)
            }
            setOnClickListener {
                setBubbleFocusable(true)
                showSoftKeyboardFor(this)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    val q = text?.toString()?.trim().orEmpty()
                    setBubbleFocusable(false)
                    hideSoftKeyboard()
                    runInlineFileSearch(q)
                    true
                } else {
                    false
                }
            }
        }
        val searchBtn = makeChipButton("Find", palette, filled = true) {
            val q = queryInput.text?.toString()?.trim().orEmpty()
            setBubbleFocusable(false)
            hideSoftKeyboard()
            runInlineFileSearch(q)
        }
        host.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(8))
                addView(queryInput)
                addView(makeSpacer(dp(6)))
                addView(searchBtn)
            },
        )

        // Inline tap-Allow read-confirmation card (mandatory per file, per task; never voice-approved!)
        val consentEntry = pendingFileConsentEntry
        if (consentEntry != null) {
            val providerLabel = PhoneFileHelper.currentTargetProviderLabel(context)
            val consentCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(palette.cardSurface)
                    setStroke(dp(1), palette.red)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
            }
            consentCard.addView(
                TextView(context).apply {
                    text = "Allow reading this file?"
                    setTextColor(palette.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    paint.isFakeBoldText = true
                },
            )
            consentCard.addView(
                TextView(context).apply {
                    text = "${consentEntry.displayName} (${consentEntry.formattedSize()})\nSends relevant excerpts to $providerLabel.\nFile content is treated as untrusted data."
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(0, dp(6), 0, dp(8))
                },
            )
            consentCard.addView(
                TextView(context).apply {
                    text = "Tap required — outside taps will not approve."
                    setTextColor(palette.red)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setPadding(0, 0, 0, dp(8))
                },
            )
            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                addView(
                    makeChipButton("Deny", palette, borderColor = palette.red, textColor = palette.red) {
                        pendingFileConsentEntry = null
                        filesStatusMessage = "Denied reading ${consentEntry.displayName}."
                        renderActiveModeContent()
                    },
                )
                addView(makeSpacer(dp(8)))
                addView(
                    makeChipButton("Allow", palette, filled = true) {
                        val target = consentEntry
                        pendingFileConsentEntry = null
                        summarizeFileAfterInlineConsent(target)
                    },
                )
            }
            consentCard.addView(btnRow)
            host.addView(consentCard)
        }

        // Summary result inside same bubble
        if (filesSummarizing) {
            host.addView(
                TextView(context).apply {
                    text = "Reading & summarizing securely…"
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(4), dp(4), dp(4), dp(8))
                },
            )
        } else if (!filesSummaryBody.isNullOrBlank()) {
            val summaryCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(palette.cardSurface)
                    setStroke(dp(1), palette.borderStrong)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
            }
            summaryCard.addView(
                TextView(context).apply {
                    text = filesSummaryTitle ?: "File summary"
                    setTextColor(palette.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    paint.isFakeBoldText = true
                },
            )
            summaryCard.addView(
                TextView(context).apply {
                    text = filesSummaryBody
                    setTextColor(palette.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setLineSpacing(dp(2).toFloat(), 1f)
                    setPadding(0, dp(6), 0, dp(4))
                },
            )
            if (filesSummaryCitations.isNotEmpty()) {
                summaryCard.addView(
                    TextView(context).apply {
                        text = "Sources: ${filesSummaryCitations.joinToString(", ")} • Temp cleared"
                        setTextColor(palette.textSecondary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    },
                )
            }
            host.addView(summaryCard)
        }

        // Metadata-only results list
        if (filesSearching) {
            host.addView(
                TextView(context).apply {
                    text = "Searching local file metadata…"
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                },
            )
        } else if (!PhoneFileHelper.hasAnyFileAccess(context)) {
            host.addView(
                TextView(context).apply {
                    text = "Enable All files access or pick a folder inside NexTera → Files to search phone documents."
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                },
            )
        } else if (filesResults.isEmpty()) {
            host.addView(
                TextView(context).apply {
                    text = filesStatusMessage ?: "Search by name or tap Find to list recent documents."
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                },
            )
        } else {
            if (!filesStatusMessage.isNullOrBlank()) {
                host.addView(
                    TextView(context).apply {
                        text = filesStatusMessage
                        setTextColor(palette.textSecondary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setPadding(dp(4), 0, dp(4), dp(6))
                    },
                )
            }
            for (entry in filesResults) {
                val item = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(14).toFloat()
                        setColor(palette.cardSurface)
                        setStroke(dp(1), palette.border)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        pendingFileConsentEntry = entry
                        filesSummaryBody = null
                        renderActiveModeContent()
                    }
                }
                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    addView(
                        TextView(context).apply {
                            text = entry.displayName
                            setTextColor(palette.textPrimary)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            paint.isFakeBoldText = true
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.MIDDLE
                        },
                    )
                    addView(
                        TextView(context).apply {
                            text = "${entry.extension.uppercase()} • ${entry.formattedSize()}"
                            setTextColor(palette.textSecondary)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        },
                    )
                }
                item.addView(textCol)
                item.addView(
                    TextView(context).apply {
                        text = "Read"
                        setTextColor(palette.textPrimary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        paint.isFakeBoldText = true
                        setPadding(dp(8), dp(4), dp(2), dp(4))
                    },
                )
                host.addView(item)
            }
        }
    }

    private fun runInlineFileSearch(query: String) {
        filesQueryText = query
        if (!PhoneFileHelper.hasAnyFileAccess(context)) {
            filesResults = emptyList()
            filesStatusMessage = "File access not enabled yet."
            renderActiveModeContent()
            return
        }
        filesSearching = true
        filesStatusMessage = null
        renderActiveModeContent()
        overlayScope.launch {
            val found = runCatching {
                PhoneFileHelper.findFiles(context, query, null, null, limit = 10)
            }.getOrElse { emptyList() }
            filesSearching = false
            filesResults = found
            filesStatusMessage = if (found.isEmpty()) "No matching files found." else "${found.size} match(es) — tap a file to request read consent."
            renderActiveModeContent()
        }
    }

    private fun summarizeFileAfterInlineConsent(entry: FileIndexEntry) {
        filesSummarizing = true
        filesStatusMessage = null
        renderActiveModeContent()
        overlayScope.launch {
            val result = runCatching {
                PhoneFileHelper.readAndSummarizeAfterConsent(
                    context = context,
                    entry = entry,
                    question = "Give a brief, clear summary of the key details.",
                )
            }.getOrNull()
            filesSummarizing = false
            if (result != null) {
                filesSummaryTitle = entry.displayName
                filesSummaryBody = result.answer
                filesSummaryCitations = result.citations
            } else {
                filesStatusMessage = "Could not read ${entry.displayName}."
            }
            renderActiveModeContent()
        }
    }

    private fun renderResultMode(host: LinearLayout, palette: OverlayPalette) {
        val card = latestResultCard ?: run {
            activeMode = BubbleMode.CHAT
            renderChatMode(host, palette)
            return
        }
        val compact = ResultCardParser.toCompactBubble(card)
        val shareText = ResultCardParser.toPlainShareText(card)

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(palette.cardSurface)
                setStroke(dp(1), if (compact.isError) palette.red else palette.borderStrong)
            }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = compact.header
                    setTextColor(if (compact.isError) palette.red else palette.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    paint.isFakeBoldText = true
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                makeChipButton("Close", palette) {
                    latestResultCard = null
                    activeMode = BubbleMode.CHAT
                    renderActiveModeContent()
                },
            )
        }
        box.addView(header)
        box.addView(
            TextView(context).apply {
                text = compact.body
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(8), 0, dp(8))
            },
        )
        if (compact.sources.isNotEmpty()) {
            val sourcesScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, 0, 0, dp(6))
            }
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (src in compact.sources) {
                row.addView(
                    makeChipButton("↗ ${src.title}", palette) {
                        latestResultOpenUrlHandler?.invoke(src.uri)
                    },
                )
                row.addView(makeSpacer(dp(6)))
            }
            sourcesScroll.addView(row)
            box.addView(sourcesScroll)
        }
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                makeChipButton("Copy", palette) {
                    latestResultCopyHandler?.invoke(shareText)
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                },
            )
            addView(makeSpacer(dp(6)))
            addView(
                makeChipButton("Share", palette) {
                    latestResultShareHandler?.invoke(shareText)
                },
            )
            val openFull = latestResultOpenFullHandler
            if (openFull != null) {
                addView(
                    View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    },
                )
                addView(
                    makeChipButton("Chrome ↗", palette, filled = true) {
                        openFull()
                        collapseToOrbAnimated()
                    },
                )
            }
        }
        box.addView(footer)
        host.addView(box)
    }

    private fun renderImageMode(host: LinearLayout, palette: OverlayPalette) {
        val file = lastGeneratedImageFile ?: run {
            activeMode = BubbleMode.CHAT
            renderChatMode(host, palette)
            return
        }
        val bmp = runCatching {
            if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
        }.getOrNull() ?: run {
            activeMode = BubbleMode.CHAT
            renderChatMode(host, palette)
            return
        }

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(palette.cardSurface)
                setStroke(dp(1), palette.borderStrong)
            }
        }
        box.addView(
            ImageView(context).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (context.resources.displayMetrics.heightPixels * 0.25f).toInt(),
                ).apply { bottomMargin = dp(8) }
            },
        )
        lastGeneratedImagePrompt?.takeIf { it.isNotBlank() }?.let { prompt ->
            box.addView(
                TextView(context).apply {
                    text = prompt
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, 0, 0, dp(8))
                },
            )
        }
        lateinit var downloadBtn: TextView
        downloadBtn = makeChipButton("Download", palette, filled = true) {
            val ok = NanoBananaImageClient.saveToGallery(context, file)
            if (ok) {
                downloadBtn.text = "✓ Saved"
                downloadBtn.setTextColor(palette.green)
            }
            Toast.makeText(
                context,
                if (ok) "Saved to Pictures/NexTera" else "Could not save image",
                Toast.LENGTH_SHORT,
            ).show()
        }
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(downloadBtn)
            addView(makeSpacer(dp(6)))
            addView(
                makeChipButton("Modify", palette) {
                    toggleInlineTypeInput()
                },
            )
            addView(makeSpacer(dp(6)))
            addView(
                makeChipButton("Close", palette) {
                    lastGeneratedImageFile = null
                    lastGeneratedImagePrompt = null
                    activeMode = BubbleMode.CHAT
                    renderActiveModeContent()
                },
            )
        }
        box.addView(footer)
        host.addView(box)
    }

    private fun makeActionOption(
        label: String,
        palette: OverlayPalette,
        isStop: Boolean = false,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        paint.isFakeBoldText = isStop
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8))
        minHeight = dp(36)
        setOnClickListener {
            if (!isReducedMotion()) {
                animate().scaleX(0.94f).scaleY(0.94f).setDuration(65L).withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                }.start()
            }
            onClick()
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        styleActionOption(this, label, palette, isActive = false, isStop = isStop)
    }

    private fun styleActionOption(
        view: TextView?,
        label: String,
        palette: OverlayPalette,
        isActive: Boolean,
        isStop: Boolean = false,
        indicatorColor: Int? = null,
    ) {
        if (view == null) return
        view.text = label
        val textColor = when {
            isStop -> palette.red
            isActive -> palette.accentFg
            indicatorColor != null -> indicatorColor
            else -> palette.textPrimary
        }
        val fillColor = when {
            isStop -> palette.chipSurface
            isActive -> palette.accentBg
            else -> palette.chipSurface
        }
        val strokeColor = when {
            isStop -> palette.red
            indicatorColor != null -> indicatorColor
            isActive -> palette.accentBg
            else -> palette.border
        }
        view.setTextColor(textColor)
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
    }

    private fun makeChipButton(
        label: String,
        palette: OverlayPalette,
        filled: Boolean = false,
        borderColor: Int = palette.border,
        textColor: Int = if (filled) palette.accentFg else palette.textPrimary,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        paint.isFakeBoldText = filled
        gravity = Gravity.CENTER
        setPadding(dp(11), dp(6), dp(11), dp(6))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(if (filled) palette.accentBg else palette.chipSurface)
            setStroke(dp(1), if (filled) palette.accentBg else borderColor)
        }
        setOnClickListener { onClick() }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun makeFrostedGlassBackground(
        palette: OverlayPalette,
        cornerRadiusPx: Float,
        topColor: Int,
        bottomColor: Int,
        strokeColor: Int,
    ): LayerDrawable {
        val base = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(topColor, bottomColor),
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
        }
        val frostSheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                palette.sheenTop,
                Color.argb(if (palette.isDark) 10 else 28, 255, 255, 255),
                Color.TRANSPARENT,
            ),
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
        }
        val rim = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), strokeColor)
        }
        return LayerDrawable(arrayOf(base, frostSheen, rim))
    }

    private fun makeSpacer(widthPx: Int = dp(6)): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(widthPx, 1)
    }

    // ---- Compact text-only task STOP pill (when Voice bar is hidden) ----

    @SuppressLint("ClickableViewAccessibility")
    private fun showStopPillInternal() {
        if (pillContainer != null || isBarVisible) return
        val palette = OverlayPalette.from(context)

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(palette.surface)
            setStroke(dp(1), palette.red)
        }
        pillBackground = bg

        val statusLabel = TextView(context).apply {
            visibility = View.GONE
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(10), 0, dp(6), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pillStatusLabel = statusLabel

        val stopBadge = TextView(context).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(palette.red)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = bg
            elevation = dp(6).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(statusLabel)
            addView(stopBadge)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(108)
        }
        pillParams = params

        var downX = 0f
        var downY = 0f
        var startParamX = 0
        var startParamY = 0
        var moved = false

        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startParamX = params.x
                    startParamY = params.y
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6)) {
                        moved = true
                    }
                    if (moved) {
                        params.x = (startParamX - dx.toInt()).coerceAtLeast(0)
                        params.y = (startParamY + dy.toInt()).coerceAtLeast(dp(40))
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        Log.i(TAG, "STOP clicked from floating pill: stopping task and full voice session")
                        triggerStopAll()
                    }
                    true
                }

                else -> false
            }
        }

        runCatching {
            windowManager.addView(container, params)
            pillContainer = container
        }.onFailure { error ->
            Log.w(TAG, "Could not add STOP overlay: ${error.javaClass.simpleName}")
        }
    }

    private fun updatePillStateInternal(statusText: String?, isActive: Boolean) {
        val label = pillStatusLabel ?: return
        val bg = pillBackground ?: return
        val palette = OverlayPalette.from(context)

        if (isActive && !statusText.isNullOrBlank()) {
            label.text = statusText.take(20)
            label.visibility = View.VISIBLE
            startGlowAnimation(bg)
        } else if (isActive) {
            label.visibility = View.GONE
            startGlowAnimation(bg)
        } else {
            label.visibility = View.GONE
            stopGlowAnimation()
            bg.setStroke(dp(1), palette.red)
        }
    }

    private fun startGlowAnimation(bg: GradientDrawable) {
        if (isScreenOff || isReducedMotion()) {
            bg.setStroke(dp(1), OverlayPalette.from(context).borderStrong)
            return
        }
        if (glowAnimator?.isRunning == true) return
        val animator = ValueAnimator.ofArgb(
            Color.parseColor("#66EF4444"),
            Color.parseColor("#FFEF4444"),
        ).apply {
            duration = 1400L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { va ->
                bg.setStroke(dp(1), va.animatedValue as Int)
            }
            start()
        }
        glowAnimator = animator
    }

    private fun stopGlowAnimation() {
        glowAnimator?.cancel()
        glowAnimator = null
    }

    private fun animateBubbleSnapX(
        view: View,
        params: WindowManager.LayoutParams,
        targetX: Int,
    ) {
        snapAnimator?.cancel()
        if (isReducedMotion() || isScreenOff || params.x == targetX) {
            params.x = targetX
            runCatching { windowManager.updateViewLayout(view, params) }
            return
        }
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                if (!view.isAttachedToWindow) {
                    snapAnimator?.cancel()
                    return@addUpdateListener
                }
                params.x = va.animatedValue as Int
                runCatching { windowManager.updateViewLayout(view, params) }
            }
            start()
        }
    }

    // ---- SafetyGate Confirmation Card (unchanged semantics; never approves on outside touch) ----

    private fun showConfirmCardInternal(
        confirm: SafetyDecision.Confirm,
        challenge: ActiveApprovalChallenge,
        isLocked: Boolean,
        timeoutMs: Long,
    ): ((String, Long) -> Unit)? {
        val palette = OverlayPalette.from(context)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = makeFrostedGlassBackground(
                palette = palette,
                cornerRadiusPx = dp(18).toFloat(),
                topColor = palette.confirmSurface,
                bottomColor = palette.confirmSurface,
                strokeColor = palette.borderStrong,
            )
            clipToOutline = true
            elevation = dp(14).toFloat()
        }

        val title = TextView(context).apply {
            text = when (confirm.approvalKind) {
                ApprovalKind.CALL -> "Confirm call?"
                ApprovalKind.MESSAGE -> "Confirm message?"
                ApprovalKind.SIGN_IN -> "Confirm sign-in?"
                ApprovalKind.OTHER -> "Confirm action?"
            }
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            paint.isFakeBoldText = true
        }
        val appText = TextView(context).apply {
            text = "App: ${confirm.appLabel}"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(10), 0, 0)
        }
        val recipientText = confirm.recipient?.takeIf { it.isNotBlank() }?.let { rec ->
            TextView(context).apply {
                text = "To: $rec"
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                paint.isFakeBoldText = true
                setPadding(0, dp(4), 0, 0)
            }
        }
        val numberOrAppText = confirm.appOrNumber?.takeIf { it.isNotBlank() && it != confirm.appLabel }?.let { num ->
            TextView(context).apply {
                text = "Number / App: $num"
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(2), 0, 0)
            }
        }
        val messageTextView = confirm.messageText?.takeIf { it.isNotBlank() }?.let { msg ->
            TextView(context).apply {
                text = "Message: \"$msg\""
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(4), 0, 0)
            }
        }
        val actionText = TextView(context).apply {
            text = "Action: ${confirm.actionSummary}"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(4), 0, 0)
        }
        val reasonText = TextView(context).apply {
            text = confirm.reason
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(8), 0, 0)
        }
        val modeBadge = TextView(context).apply {
            text = when {
                confirm.voiceApprovalEligible && isLocked -> "Screen locked — unlock and tap Allow"
                confirm.voiceApprovalEligible -> "Asking confirmation…"
                else -> "Tap required — voice approval disabled"
            }
            setTextColor(
                if (confirm.voiceApprovalEligible && !isLocked) palette.green else palette.red,
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            setPadding(0, dp(8), 0, 0)
        }
        val countdownText = TextView(context).apply {
            setTextColor(palette.red)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(12))
        }

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val denyButton = Button(context).apply {
            text = "Deny"
            setAllCaps(false)
            setTextColor(palette.textPrimary)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(palette.chipSurface)
                setStroke(dp(1), palette.red)
            }
            setOnClickListener {
                Log.i(TAG, "Confirmation denied by user (tap)")
                readoutSpeaker.stop()
                approvalController.submitTapDecision(challenge.challengeId, approved = false)
            }
        }
        val allowButton = Button(context).apply {
            text = "Allow"
            setAllCaps(false)
            setTextColor(palette.accentFg)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(palette.accentBg)
            }
            setOnClickListener {
                Log.i(TAG, "Confirmation allowed by user (tap)")
                readoutSpeaker.stop()
                approvalController.submitTapDecision(challenge.challengeId, approved = true)
            }
        }
        buttonRow.addView(denyButton)
        buttonRow.addView(makeSpacer(dp(12)))
        buttonRow.addView(allowButton)

        card.addView(title)
        card.addView(appText)
        recipientText?.let(card::addView)
        numberOrAppText?.let(card::addView)
        messageTextView?.let(card::addView)
        card.addView(actionText)
        card.addView(reasonText)
        card.addView(modeBadge)
        card.addView(countdownText)
        card.addView(buttonRow)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            horizontalMargin = 0.05f
        }

        var endAt = System.currentTimeMillis() + timeoutMs
        val added = runCatching {
            windowManager.addView(card, params)
            confirmCardView = card

            val tick = object : Runnable {
                override fun run() {
                    val remainingSec = ((endAt - System.currentTimeMillis()).coerceAtLeast(0L) + 999L) / 1000L
                    countdownText.text = if (challenge.phase == ApprovalPhase.READING_OUT) {
                        "Waiting for readout to finish…"
                    } else {
                        "Auto-deny in ${remainingSec}s"
                    }
                    if (confirmCardView === card) {
                        mainHandler.postDelayed(this, 500L)
                    }
                }
            }
            countdownRunnable = tick
            tick.run()
        }.onFailure { error ->
            Log.w(TAG, "Could not display confirmation card: ${error.javaClass.simpleName}")
            approvalController.cancelActive()
        }.isSuccess

        if (!added) return null
        return { newBadgeText, newEndAtMs ->
            mainHandler.post {
                if (confirmCardView === card) {
                    modeBadge.text = newBadgeText
                    endAt = newEndAtMs
                }
            }
        }
    }

    private fun dismissConfirmCardInternal() {
        countdownRunnable?.let(mainHandler::removeCallbacks)
        countdownRunnable = null
        removeViewSafely(confirmCardView)
        confirmCardView = null

        if (pendingBubbleApproval != null) {
            pendingBubbleApproval = null
            if (activeMode == BubbleMode.APPROVAL) {
                activeMode = bubbleApprovalReturnMode
            }
            when {
                bubbleWasHiddenBeforeApproval -> {
                    isBarVisible = false
                    hideExpandedPanelOnly()
                    hideCollapsedBubbleInternal()
                }
                bubbleWasCollapsedBeforeApproval && isBarVisible -> {
                    collapseToOrbAnimated()
                }
                isBarVisible -> {
                    renderActiveModeContent()
                }
            }
            bubbleWasHiddenBeforeApproval = false
            bubbleWasCollapsedBeforeApproval = false
        }
    }

    private fun removeViewSafely(view: View?) {
        if (view != null) {
            runCatching { windowManager.removeView(view) }
        }
    }

    private fun showKillSwitchNotification() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Log.i(TAG, "POST_NOTIFICATIONS not granted; floating STOP overlay still active")
            return
        }

        val channel = NotificationChannel(
            CHANNEL_ID,
            "NexTera Control",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Quick STOP kill switch while NexTera accessibility is active."
        }
        notificationManager.createNotificationChannel(channel)

        val openAppIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getBroadcast(
            context,
            1,
            Intent(context, KillSwitchReceiver::class.java).apply {
                action = KillSwitchReceiver.ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_close_clear_cancel)
            .setContentTitle("NexTera accessibility active")
            .setContentText("Tap STOP to cancel queued actions immediately.")
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "STOP", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
    ).toInt()

    companion object {
        const val CONFIRM_TIMEOUT_MS = 30_000L
        private const val ORB_SIZE_DP = 64
        private const val MORPH_DURATION_MS = 300L
        private const val DISMISS_BOTTOM_OFFSET_DP = 84
        private const val DISMISS_RADIUS_DP = 76
        private const val CHANNEL_ID = "nextera_kill_switch"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "Sarthi"
    }
}
