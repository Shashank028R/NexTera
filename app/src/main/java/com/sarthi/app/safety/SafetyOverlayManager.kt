package com.sarthi.app.safety

import android.Manifest
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.widget.ImageView
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sarthi.app.MainActivity
import com.sarthi.app.gemini.GroundedSource
import com.sarthi.app.ui.ResultCard
import com.sarthi.app.ui.ResultCardParser
import com.sarthi.app.ui.ResultSourceLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class OverlayControlCallbacks(
    val onToggleScreenShare: () -> Unit,
    val onToggleMute: () -> Unit,
    val onOpenKeyboard: () -> Unit = {},
    val onStopAll: () -> Unit = {},
)

/**
 * Displays:
 * - Idle: static compact red STOP pill (ZERO animation loop).
 * - Active voice/task: collapsible Gemini-like bottom floating bar with Screen Share,
 *   Mic Mute, current status/step, Collapse/Expand, and STOP.
 * - Highlight ring ("show me where") and 30s touch-only Allow/Deny confirmation card.
 * All overlay windows are TYPE_ACCESSIBILITY_OVERLAY and hidden from ScreenReader.
 */
class SafetyOverlayManager(
    private val context: Context,
    private val killSwitch: KillSwitchController,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val approvalController = VoiceApprovalController()
    private val readoutSpeaker = ApprovalReadoutSpeaker(context)

    private var pillContainer: LinearLayout? = null
    private var pillStatusLabel: TextView? = null
    private var pillBackground: GradientDrawable? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var glowAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null

    private var bottomBarContainer: LinearLayout? = null
    private var bottomBarBackground: GradientDrawable? = null
    private var screenShareBtn: TextView? = null
    private var muteBtn: TextView? = null
    private var barStatusText: TextView? = null
    private var barStatusDot: View? = null
    private var barTopChip: TextView? = null
    private var barCollapseChip: TextView? = null
    private var barCaptionCard: LinearLayout? = null
    private var barCaptionText: TextView? = null
    private var barWaveform: VoiceWaveformView? = null
    private var collapseBtn: TextView? = null
    private var collapsedBubble: LinearLayout? = null
    private var collapsedBubbleBg: GradientDrawable? = null
    private var collapsedBubbleDot: View? = null
    private var collapsedWaveform: VoiceWaveformView? = null
    private var collapsedBubbleParams: WindowManager.LayoutParams? = null
    private var dismissTargetView: TextView? = null
    private var lastBubbleX: Int = -1
    private var lastBubbleY: Int = -1
    private var isBarCollapsed: Boolean = false
    private var isBarVisible: Boolean = false
    private var isCaptionDismissed: Boolean = false
    private var lastScreenSharing: Boolean = false
    private var lastMuted: Boolean = false
    private var lastStatus: String? = null
    private var lastCaption: String? = null
    private var lastAudioLevel: Float = 0f
    private var lastAnimating: Boolean = false
    private var controlCallbacks: OverlayControlCallbacks? = null

    private var activeConfirmBadgeUpdater: ((String, Long) -> Unit)? = null
    private var confirmCardView: View? = null
    private var searchBubbleView: View? = null
    private var generatedImageBubbleView: View? = null
    private var lastGeneratedImageFile: java.io.File? = null
    private var lastGeneratedImagePrompt: String? = null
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
            dismissSearchBubbleInternal()
            dismissGeneratedImageBubbleInternal(clearSaved = true)
            dismissHighlightInternal()
            Toast.makeText(context, "NexTera stopped", Toast.LENGTH_SHORT).show()
        }
    }

    fun setControlCallbacks(callbacks: OverlayControlCallbacks) {
        controlCallbacks = callbacks
    }

    /**
     * Registers kill-switch listener and optional notification.
     * Does NOT show the floating STOP bubble on idle; it only appears while
     * Voice or an active task is running.
     */
    fun showKillSwitch() {
        killSwitch.addStopListener(stopListener)
        mainHandler.post {
            showKillSwitchNotification()
        }
    }

    /**
     * Shows or hides the collapsible bottom bar while Live Voice is running over other apps.
     * When hidden, no idle STOP pill is left on screen.
     */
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
            val cleanCaption = captionText?.trim()?.takeIf { it.isNotEmpty() }?.take(360)
            if (cleanCaption != null && cleanCaption != lastCaption) {
                isCaptionDismissed = false
            }
            lastStatus = statusText
            lastCaption = cleanCaption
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
                    showOrUpdateBottomBarInternal()
                }
            } else {
                isBarCollapsed = false
                hideBottomBarInternal()
            }
        }
    }

    /**
     * Re-clamps & re-snaps the floating bubble after rotation / screen size change.
     */
    fun onScreenConfigChanged() {
        mainHandler.post {
            val bubble = collapsedBubble ?: return@post
            val params = collapsedBubbleParams ?: return@post
            val dm = context.resources.displayMetrics
            val size = dp(BUBBLE_SIZE_DP)
            params.x = FloatingBubbleGeometry.snapToHorizontalEdge(params.x, size, dm.widthPixels, dp(8))
            params.y = params.y.coerceIn(dp(48), (dm.heightPixels - size - dp(80)).coerceAtLeast(dp(48)))
            lastBubbleX = params.x
            lastBubbleY = params.y
            runCatching { windowManager.updateViewLayout(bubble, params) }
        }
    }

    /**
     * Slides the collapsed bubble out of the way before an automated tap/type target executes.
     */
    fun avoidBounds(target: Rect) {
        mainHandler.post {
            val bubble = collapsedBubble ?: return@post
            val params = collapsedBubbleParams ?: return@post
            val dm = context.resources.displayMetrics
            val size = dp(BUBBLE_SIZE_DP)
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
            val active = lastAnimating && !lastMuted
            barWaveform?.updateState(lastAudioLevel, active, lastMuted)
            collapsedWaveform?.updateState(lastAudioLevel, active, lastMuted)
        }
    }

    private fun hideExpandedPanelOnly() {
        stopGlowAnimation()
        removeViewSafely(bottomBarContainer)
        bottomBarContainer = null
        bottomBarBackground = null
        screenShareBtn = null
        muteBtn = null
        barStatusText = null
        barStatusDot = null
        barTopChip = null
        barCollapseChip = null
        barCaptionCard = null
        barCaptionText = null
        barWaveform = null
        collapseBtn = null
    }

    private fun hideCollapsedBubbleInternal() {
        stopGlowAnimation()
        stopPulseAnimation()
        snapAnimator?.cancel()
        snapAnimator = null
        removeViewSafely(collapsedBubble)
        collapsedBubble = null
        collapsedBubbleBg = null
        collapsedBubbleDot = null
        collapsedWaveform = null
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

    fun updatePillState(statusText: String?, isActive: Boolean) {
        mainHandler.post {
            lastStatus = statusText
            if (isBarVisible && bottomBarContainer != null) {
                barStatusText?.text = statusText ?: if (lastScreenSharing) "Sharing" else "Live"
                if (isActive || lastScreenSharing) {
                    bottomBarBackground?.let(::startGlowAnimation)
                } else {
                    stopGlowAnimation()
                }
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
            val pad = dp(6)
            val left = (bounds.left - pad).coerceAtLeast(0)
            val top = (bounds.top - pad).coerceAtLeast(0)
            val width = (bounds.width() + pad * 2).coerceAtLeast(dp(32))
            val height = (bounds.height() + pad * 2).coerceAtLeast(dp(32))

            val ring = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.parseColor("#2600E5FF"))
                    setStroke(dp(3), Color.parseColor("#00E5FF"))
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
        val compact = ResultCardParser.toCompactBubble(card)
        val shareText = ResultCardParser.toPlainShareText(card)
        mainHandler.post {
            dismissSearchBubbleInternal()

            val strokeColor = if (compact.isError) Color.parseColor("#EF5350") else Color.parseColor("#00B4D8")
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(22).toFloat()
                    setColor(Color.parseColor("#F20C1222"))
                    setStroke(dp(2), strokeColor)
                }
                elevation = dp(12).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }

            // Header: title + dismiss button
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleView = TextView(context).apply {
                text = compact.header
                setTextColor(if (compact.isError) Color.parseColor("#FF8A80") else Color.parseColor("#80E5FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                paint.isFakeBoldText = true
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val closeBtn = TextView(context).apply {
                text = "✕"
                setTextColor(Color.parseColor("#DCE8FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(10), dp(4), dp(6), dp(4))
                setOnClickListener { dismissSearchBubbleInternal() }
            }
            header.addView(titleView)
            header.addView(closeBtn)
            container.addView(header)

            // Scrollable compact body
            val answerView = TextView(context).apply {
                text = compact.body
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(8), 0, dp(8))
            }
            val answerScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                addView(answerView)
            }
            container.addView(answerScroll)

            // Clickable multi-site source chips
            if (compact.sources.isNotEmpty()) {
                val sourcesScroll = HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    setPadding(0, dp(4), 0, dp(6))
                }
                val chipRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                for (source in compact.sources) {
                    val chip = TextView(context).apply {
                        text = "↗ ${source.title}"
                        setTextColor(Color.parseColor("#E3ECFF"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(16).toFloat()
                            setColor(Color.parseColor("#1D2944"))
                            setStroke(dp(1), Color.parseColor("#38507A"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            rightMargin = dp(6)
                        }
                        setOnClickListener { onOpenUrl(source.uri) }
                    }
                    chipRow.addView(chip)
                }
                sourcesScroll.addView(chipRow)
                container.addView(sourcesScroll)
            }

            // Footer: Copy, Share, optional Open in Chrome
            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, 0)
            }
            val copyBtn = TextView(context).apply {
                text = "Copy"
                setTextColor(Color.parseColor("#DCE8FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(6), dp(4), dp(12), dp(4))
                setOnClickListener {
                    onCopy(shareText)
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                }
            }
            val shareBtn = TextView(context).apply {
                text = "Share"
                setTextColor(Color.parseColor("#DCE8FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(6), dp(4), dp(12), dp(4))
                setOnClickListener { onShare(shareText) }
            }
            footer.addView(copyBtn)
            footer.addView(shareBtn)
            footer.addView(
                View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                },
            )
            if (onOpenFullSearch != null) {
                val openChromeBtn = TextView(context).apply {
                    text = "Open in Chrome ↗"
                    setTextColor(Color.parseColor("#00E5FF"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    paint.isFakeBoldText = true
                    setPadding(dp(8), dp(4), dp(4), dp(4))
                    setOnClickListener {
                        onOpenFullSearch()
                        dismissSearchBubbleInternal()
                    }
                }
                footer.addView(openChromeBtn)
            }
            container.addView(footer)

            val screenHeight = context.resources.displayMetrics.heightPixels
            val maxHeightPx = (screenHeight * 0.42f).toInt().coerceAtLeast(dp(180))
            val screenWidth = context.resources.displayMetrics.widthPixels

            val params = WindowManager.LayoutParams(
                (screenWidth - dp(24)).coerceAtLeast(dp(260)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(98)
            }

            runCatching {
                container.translationY = dp(18).toFloat()
                container.alpha = 0f
                container.post {
                    if (container.height > maxHeightPx) {
                        answerScroll.layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (maxHeightPx - dp(120)).coerceAtLeast(dp(90)),
                        )
                        container.requestLayout()
                    }
                }
                windowManager.addView(container, params)
                searchBubbleView = container
                container.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(200L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }.onFailure { error ->
                Log.w(TAG, "Could not show result card bubble: ${error.javaClass.simpleName}")
            }
        }
    }

    fun showGeneratedImageBubble(imageFile: java.io.File, prompt: String) {
        mainHandler.post {
            lastGeneratedImageFile = imageFile
            lastGeneratedImagePrompt = prompt
            dismissGeneratedImageBubbleInternal(clearSaved = false)
            val bmp = runCatching {
                if (imageFile.exists()) BitmapFactory.decodeFile(imageFile.absolutePath) else null
            }.getOrNull() ?: return@post
            val dm = context.resources.displayMetrics
            val maxW = (dm.widthPixels - dp(32)).coerceAtLeast(dp(260))

            val header = TextView(context).apply {
                text = "Generated Image"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                paint.isFakeBoldText = true
                setPadding(0, 0, 0, dp(8))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            val imgView = ImageView(context).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (dm.heightPixels * 0.36f).toInt(),
                ).apply {
                    bottomMargin = dp(8)
                }
            }

            val label = TextView(context).apply {
                text = prompt
                setTextColor(Color.parseColor("#A1A1AA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 2
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            lateinit var downloadBtn: TextView
            downloadBtn = makeMiniIconText("Download") {
                val ok = com.sarthi.app.gemini.NanoBananaImageClient.saveToGallery(context, imageFile)
                if (ok) {
                    downloadBtn.text = "✓ Downloaded"
                    downloadBtn.setTextColor(Color.parseColor("#22C55E"))
                }
                Toast.makeText(
                    context,
                    if (ok) "Saved to Pictures/NexTera" else "Could not save image",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            val modifyBtn = makeMiniIconText("Modify") {
                controlCallbacks?.onOpenKeyboard?.invoke()
            }
            val closeBtn = makeMiniIconText("Close") {
                dismissGeneratedImageBubbleInternal(clearSaved = true)
            }
            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(10), 0, 0)
                addView(downloadBtn)
                addView(makeSpacer(dp(6)))
                addView(modifyBtn)
                addView(makeSpacer(dp(6)))
                addView(closeBtn)
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(22).toFloat()
                    setColor(Color.parseColor("#F50A0A0A"))
                    setStroke(dp(1), Color.parseColor("#66FFFFFF"))
                }
                elevation = dp(16).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(header)
                addView(imgView)
                addView(label)
                addView(footer)
            }

            val params = WindowManager.LayoutParams(
                maxW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(156)
            }

            runCatching {
                card.alpha = 0f
                card.translationY = dp(20).toFloat()
                windowManager.addView(card, params)
                generatedImageBubbleView = card
                card.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }.onFailure { error ->
                Log.w(TAG, "Could not show generated image bubble: ${error.javaClass.simpleName}")
            }
        }
    }

    private fun dismissGeneratedImageBubbleInternal(clearSaved: Boolean) {
        removeViewSafely(generatedImageBubbleView)
        generatedImageBubbleView = null
        if (clearSaved) {
            lastGeneratedImageFile = null
            lastGeneratedImagePrompt = null
        }
    }

    fun dismissSearchBubble() {
        mainHandler.post { dismissSearchBubbleInternal() }
    }

    private fun dismissSearchBubbleInternal() {
        removeViewSafely(searchBubbleView)
        searchBubbleView = null
    }

    fun hideAll() {
        killSwitch.removeStopListener(stopListener)
        mainHandler.post {
            stopGlowAnimation()
            dismissHighlightInternal()
            dismissSearchBubbleInternal()
            dismissGeneratedImageBubbleInternal(clearSaved = true)
            readoutSpeaker.shutdown()
            approvalController.cancelActive()
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            removeViewSafely(pillContainer)
            pillContainer = null
            pillStatusLabel = null
            pillBackground = null
            isBarVisible = false
            removeViewSafely(bottomBarContainer)
            bottomBarContainer = null
            bottomBarBackground = null
            screenShareBtn = null
            muteBtn = null
            barStatusText = null
            collapseBtn = null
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

    fun hasActiveVoiceApproval(): Boolean =
        approvalController.isAwaitingVoiceApproval()

    /**
     * Called by VoiceSessionManager when Gemini Live finishes speaking the confirmation readout (TurnComplete).
     * Opens the strict 20-second live-mic approval window.
     */
    fun markActiveReadoutFinished(): Boolean {
        val transitioned = approvalController.markActiveReadoutFinished()
        if (transitioned) {
            Log.i(TAG, "Voice approval readout finished (Live TurnComplete); 20s allow window open")
            activeConfirmBadgeUpdater?.invoke(
                "Say \"Allow\" or tap (20s)",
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
                "Voice approval check: decision=${result.decision} approved=${result.approved} reason=${result.rejectedReason}",
            )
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
        val deferred = CompletableDeferred<ApprovalToken?>()
        val voiceEligible = confirm.voiceApprovalEligible
        val effectiveTimeoutMs = overrideTimeoutMs ?: if (voiceEligible) {
            VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS
        } else {
            CONFIRM_TIMEOUT_MS
        }
        val lockedNow = keyguardManager.isKeyguardLocked
        val allowReadoutAndVoice = voiceEligible && !lockedNow
        val useLiveVoiceReadout = allowReadoutAndVoice && liveVoiceModeActive

        val challenge = approvalController.startChallenge(
            confirm = confirm,
            readoutRequired = allowReadoutAndVoice,
        ) { approved, token ->
            deferred.complete(if (approved) token else null)
        }

        val fallbackReadoutTimeout = Runnable {
            if (approvalController.activeChallenge()?.challengeId == challenge.challengeId &&
                approvalController.activeChallenge()?.phase == ApprovalPhase.READING_OUT
            ) {
                if (useLiveVoiceReadout) {
                    // Fail closed if Live never emitted TurnComplete: keep card tap-only.
                    Log.w(TAG, "Live readout TurnComplete timed out; switching card to tap-only")
                } else {
                    Log.w(TAG, "TTS readout timed out; switching card to tap-only")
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
            val statusBadge = showConfirmCardInternal(
                confirm = confirm,
                challenge = challenge,
                isLocked = lockedNow,
                timeoutMs = effectiveTimeoutMs,
            )
            activeConfirmBadgeUpdater = statusBadge
            if (useLiveVoiceReadout) {
                // Gemini Live's OWN voice reads out the exact question once; no second robotic TTS voice!
                Log.i(TAG, "Voice approval using Gemini Live voice readout (no separate TTS)")
                mainHandler.postDelayed(fallbackReadoutTimeout, 10_000L)
            } else if (allowReadoutAndVoice) {
                mainHandler.postDelayed(fallbackReadoutTimeout, 8_000L)
                readoutSpeaker.speak(
                    utteranceId = challenge.challengeId,
                    text = challenge.readoutText,
                    onDone = {
                        mainHandler.removeCallbacks(fallbackReadoutTimeout)
                        approvalController.markReadoutFinished(challenge.challengeId)
                        statusBadge?.invoke(
                            "Say \"Allow\" or tap (20s)",
                            System.currentTimeMillis() + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS,
                        )
                    },
                    onError = {
                        mainHandler.removeCallbacks(fallbackReadoutTimeout)
                        // Fail closed: if readout fails, require manual tap.
                        approvalController.markReadoutFailedTapOnly(challenge.challengeId)
                        statusBadge?.invoke(
                            "Readout unavailable — tap Allow or Deny",
                            System.currentTimeMillis() + VoiceApprovalController.VOICE_CONFIRM_TIMEOUT_MS,
                        )
                    },
                )
            }
        }

        val waitLimitMs = if (allowReadoutAndVoice) {
            effectiveTimeoutMs + 10_500L
        } else {
            effectiveTimeoutMs
        }
        val result = withTimeoutOrNull(waitLimitMs) {
            deferred.await()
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

    private fun collapseToOrbAnimated() {
        val panel = bottomBarContainer
        isBarCollapsed = true
        dismissGeneratedImageBubbleInternal(clearSaved = false)
        if (panel != null && panel.isAttachedToWindow) {
            panel.animate()
                .alpha(0f)
                .scaleX(0.75f)
                .scaleY(0.75f)
                .translationY(dp(24).toFloat())
                .setDuration(150L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    hideExpandedPanelOnly()
                    if (isBarVisible && isBarCollapsed) {
                        showOrUpdateCollapsedBubbleInternal()
                    }
                }
                .start()
        } else {
            hideExpandedPanelOnly()
            showOrUpdateCollapsedBubbleInternal()
        }
    }

    private fun expandFromOrbAnimated() {
        val bubble = collapsedBubble
        isBarCollapsed = false
        if (bubble != null && bubble.isAttachedToWindow) {
            stopPulseAnimation()
            stopGlowAnimation()
            bubble.animate()
                .alpha(0f)
                .scaleX(0.65f)
                .scaleY(0.65f)
                .setDuration(120L)
                .withEndAction {
                    hideCollapsedBubbleInternal()
                    if (isBarVisible && !isBarCollapsed) {
                        showOrUpdateBottomBarInternal()
                        val savedImg = lastGeneratedImageFile
                        val savedPrompt = lastGeneratedImagePrompt
                        if (savedImg != null && savedPrompt != null && generatedImageBubbleView == null) {
                            showGeneratedImageBubble(savedImg, savedPrompt)
                        }
                    }
                }
                .start()
        } else {
            hideCollapsedBubbleInternal()
            showOrUpdateBottomBarInternal()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOrUpdateCollapsedBubbleInternal() {
        val dm = context.resources.displayMetrics
        val size = dp(BUBBLE_SIZE_DP)
        if (collapsedBubble == null) {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#F0000000"))
                setStroke(dp(1), if (lastMuted) Color.parseColor("#EF4444") else Color.parseColor("#80FFFFFF"))
            }
            collapsedBubbleBg = bg

            val wave = VoiceWaveformView(context, barCount = 3, barColor = Color.WHITE).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(22))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            collapsedWaveform = wave

            val micDot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (lastMuted) Color.parseColor("#EF4444") else Color.parseColor("#22C55E"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                    topMargin = dp(2)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            collapsedBubbleDot = micDot

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = bg
                elevation = dp(12).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(wave)
                addView(micDot)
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
                                setColor(Color.parseColor(if (inZone) "#E53935" else "#CC1C2333"))
                                setStroke(dp(2), Color.parseColor(if (inZone) "#FFFFFF" else "#EF5350"))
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
                                Log.i(TAG, "Floating bubble dragged to dismiss target: stopping voice session")
                                killSwitch.triggerStop()
                                controlCallbacks?.onStopAll?.invoke()
                                isBarVisible = false
                                isBarCollapsed = false
                                dismissSearchBubbleInternal()
                                hideBottomBarInternal()
                                hidePillInternal()
                            } else {
                                val targetX = FloatingBubbleGeometry.snapToHorizontalEdge(params.x, size, curDm.widthPixels, dp(8))
                                lastBubbleX = targetX
                                lastBubbleY = params.y
                                animateBubbleSnapX(container, params, targetX)
                            }
                        } else {
                            // Tap smoothly expands full bottom panel.
                            expandFromOrbAnimated()
                        }
                        true
                    }

                    else -> false
                }
            }

            runCatching {
                container.scaleX = 0.72f
                container.scaleY = 0.72f
                container.alpha = 0f
                windowManager.addView(container, params)
                collapsedBubble = container
                container.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(200L)
                    .setInterpolator(OvershootInterpolator(1.2f))
                    .withEndAction {
                        if (lastAnimating && collapsedBubble === container) {
                            startPulseAnimation()
                        }
                    }
                    .start()
            }.onFailure { error ->
                Log.w(TAG, "Could not add floating bubble: ${error.javaClass.simpleName}")
            }
        }

        collapsedBubbleDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(
                when {
                    lastMuted -> Color.parseColor("#EF4444")
                    else -> Color.parseColor("#22C55E")
                },
            )
        }
        collapsedWaveform?.updateState(lastAudioLevel, lastAnimating && !lastMuted, lastMuted)
        val bg = collapsedBubbleBg
        if (bg != null) {
            if (lastAnimating && !lastMuted) {
                startGlowAnimation(bg)
                if (collapsedBubble?.scaleX == 1f) {
                    startPulseAnimation()
                }
            } else {
                stopGlowAnimation()
                stopPulseAnimation()
                bg.setStroke(dp(1), if (lastMuted) Color.parseColor("#EF4444") else Color.parseColor("#55FFFFFF"))
            }
        }
    }

    private fun showDismissTargetInternal() {
        if (dismissTargetView != null) return
        val size = dp(58)
        val view = TextView(context).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC1C2333"))
                setStroke(dp(2), Color.parseColor("#EF5350"))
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
            view.scaleX = 0.6f
            view.scaleY = 0.6f
            view.alpha = 0f
            windowManager.addView(view, params)
            dismissTargetView = view
            view.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(160L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun hideDismissTargetInternal() {
        removeViewSafely(dismissTargetView)
        dismissTargetView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOrUpdateBottomBarInternal() {
        val dm = context.resources.displayMetrics
        if (bottomBarContainer == null) {
            // Top chip row: "Share screen" on left + always-visible "Minimise" (collapse to orb) on right
            val topChip = TextView(context).apply {
                text = "↑  Share screen"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(dp(15), dp(8), dp(15), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.parseColor("#EB000000"))
                    setStroke(dp(1), Color.parseColor("#38FFFFFF"))
                }
                elevation = dp(10).toFloat()
                setOnClickListener {
                    controlCallbacks?.onToggleScreenShare?.invoke()
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            barTopChip = topChip

            val collapseChip = TextView(context).apply {
                text = "—  Orb"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.parseColor("#EB000000"))
                    setStroke(dp(1), Color.parseColor("#55FFFFFF"))
                }
                elevation = dp(10).toFloat()
                setOnClickListener {
                    collapseToOrbAnimated()
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            barCollapseChip = collapseChip

            val topChipsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    (dm.widthPixels - dp(32)).coerceAtLeast(dp(260)),
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(8)
                }
                addView(topChip)
                addView(
                    View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    },
                )
                addView(collapseChip)
            }

            // Auto-expanding monochrome transcript card above the bar (Screenshot 3 style)
            val handle = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(2).toFloat()
                    setColor(Color.parseColor("#55FFFFFF"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(3)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(10)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            val caption = TextView(context).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setLineSpacing(dp(3).toFloat(), 1f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            barCaptionText = caption

            val captionScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                isVerticalScrollBarEnabled = false
                addView(caption)
            }

            val statusDot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#22C55E"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                    rightMargin = dp(7)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            barStatusDot = statusDot

            val status = TextView(context).apply {
                setTextColor(Color.parseColor("#A1A1AA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            barStatusText = status

            val copyBtn = makeMiniIconText("Copy") {
                val txt = lastCaption ?: return@makeMiniIconText
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("NexTera", txt))
                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
            }

            val hideCardBtn = makeMiniIconText("Hide") {
                isCaptionDismissed = true
                barCaptionCard?.animate()
                    ?.alpha(0f)
                    ?.translationY(dp(12).toFloat())
                    ?.setDuration(180L)
                    ?.withEndAction { barCaptionCard?.visibility = View.GONE }
                    ?.start()
            }

            val cardFooter = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
                addView(statusDot)
                addView(status)
                addView(copyBtn)
                addView(makeSpacer())
                addView(hideCardBtn)
            }

            val captionCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(10), dp(18), dp(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.parseColor("#F00A0A0A"))
                    setStroke(dp(1), Color.parseColor("#38FFFFFF"))
                }
                elevation = dp(12).toFloat()
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    (dm.widthPixels - dp(32)).coerceAtLeast(dp(260)),
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(10)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(handle)
                addView(captionScroll)
                addView(cardFooter)
            }
            barCaptionCard = captionCard

            // Central compact pill/orb row (Screenshot 2 layout — pure B&W circles flanking animated voice pill)
            val keyboardBtn = makeCircleIconButton("+") {
                controlCallbacks?.onOpenKeyboard?.invoke()
            }

            val screenBtn = makeCircleIconButton("↑") {
                controlCallbacks?.onToggleScreenShare?.invoke()
            }
            screenShareBtn = screenBtn

            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#F2000000"))
                setStroke(dp(1), Color.parseColor("#AAFFFFFF"))
            }
            bottomBarBackground = pillBg

            val wave = VoiceWaveformView(context, barCount = 5, barColor = Color.WHITE).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(30))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            barWaveform = wave

            val centerVoiceOrb = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = pillBg
                elevation = dp(12).toFloat()
                layoutParams = LinearLayout.LayoutParams(dp(106), dp(54)).apply {
                    leftMargin = dp(8)
                    rightMargin = dp(8)
                }
                setOnClickListener {
                    // Tap animated center orb to smoothly collapse to the floating edge orb.
                    collapseToOrbAnimated()
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(wave)
            }
            collapseBtn = null

            val micBtn = makeCircleIconButton("M") {
                controlCallbacks?.onToggleMute?.invoke()
            }
            muteBtn = micBtn

            val stopBtn = makeCircleIconButton("×", borderHex = "#EF4444", textColorHex = "#EF4444") {
                Log.i(TAG, "STOP clicked from bottom bar: stopping task and full voice session")
                killSwitch.triggerStop()
                controlCallbacks?.onStopAll?.invoke()
                isBarVisible = false
                isBarCollapsed = false
                dismissSearchBubbleInternal()
                dismissGeneratedImageBubbleInternal(clearSaved = true)
                hideBottomBarInternal()
                hidePillInternal()
            }

            val controlsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                addView(keyboardBtn)
                addView(makeSpacer(dp(8)))
                addView(screenBtn)
                addView(centerVoiceOrb)
                addView(micBtn)
                addView(makeSpacer(dp(8)))
                addView(stopBtn)
            }

            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutTransition = LayoutTransition().apply {
                    setDuration(220L)
                    enableTransitionType(LayoutTransition.APPEARING)
                    enableTransitionType(LayoutTransition.DISAPPEARING)
                    enableTransitionType(LayoutTransition.CHANGE_APPEARING)
                    enableTransitionType(LayoutTransition.CHANGE_DISAPPEARING)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(topChipsRow)
                addView(captionCard)
                addView(controlsRow)
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(32)
            }

            runCatching {
                panel.translationY = dp(28).toFloat()
                panel.alpha = 0f
                windowManager.addView(panel, params)
                bottomBarContainer = panel
                panel.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(260L)
                    .setInterpolator(OvershootInterpolator(0.9f))
                    .start()
            }.onFailure { error ->
                Log.w(TAG, "Could not add voice bottom bar: ${error.javaClass.simpleName}")
            }
        }

        // Update dynamic state cleanly
        screenShareBtn?.apply {
            text = "↑"
            setTextColor(if (lastScreenSharing) Color.parseColor("#22C55E") else Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EE000000"))
                setStroke(dp(1), Color.parseColor(if (lastScreenSharing) "#22C55E" else "#38FFFFFF"))
            }
        }
        muteBtn?.apply {
            text = if (lastMuted) "×" else "🎙"
            setTextColor(if (lastMuted) Color.parseColor("#EF4444") else Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EE000000"))
                setStroke(dp(1), Color.parseColor(if (lastMuted) "#EF4444" else "#38FFFFFF"))
            }
        }
        barStatusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (lastMuted) Color.parseColor("#EF4444") else Color.parseColor("#22C55E"))
        }
        barStatusText?.text = lastStatus ?: if (lastScreenSharing) "Sharing screen" else if (lastMuted) "Muted" else "Listening"

        val cap = lastCaption
        val shouldShowCard = !cap.isNullOrBlank() && !isCaptionDismissed
        barTopChip?.apply {
            text = if (lastScreenSharing) "●  Sharing screen" else "↑  Share screen"
            setTextColor(if (lastScreenSharing) Color.parseColor("#22C55E") else Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#EB000000"))
                setStroke(dp(1), Color.parseColor(if (lastScreenSharing) "#22C55E" else "#38FFFFFF"))
            }
        }
        barCollapseChip?.apply {
            text = if (shouldShowCard) "—  Minimise" else "—  Orb"
        }

        barCaptionCard?.let { card ->
            if (shouldShowCard) {
                barCaptionText?.text = cap
                if (card.visibility != View.VISIBLE) {
                    card.alpha = 0f
                    card.translationY = dp(16).toFloat()
                    card.visibility = View.VISIBLE
                    card.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(240L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            } else if (card.visibility == View.VISIBLE) {
                card.visibility = View.GONE
            }
        }

        barWaveform?.updateState(lastAudioLevel, lastAnimating && !lastMuted, lastMuted)

        val bg = bottomBarBackground
        if (bg != null) {
            if (lastAnimating && !lastMuted) {
                startGlowAnimation(bg)
            } else {
                stopGlowAnimation()
                bg.setStroke(dp(1), Color.parseColor(if (lastMuted) "#EF4444" else "#55FFFFFF"))
            }
        }
    }

    private fun makeCircleIconButton(
        symbol: String,
        borderHex: String = "#38FFFFFF",
        textColorHex: String = "#FFFFFF",
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = symbol
        setTextColor(Color.parseColor(textColorHex))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#EE000000"))
            setStroke(dp(1), Color.parseColor(borderHex))
        }
        elevation = dp(10).toFloat()
        setOnClickListener {
            animate().scaleX(0.9f).scaleY(0.9f).setDuration(70L).withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
            }.start()
            onClick()
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun makeMiniIconText(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(5), dp(10), dp(5))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#18181B"))
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }
        setOnClickListener { onClick() }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun makeSpacer(widthPx: Int = dp(6)): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(widthPx, 1)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showStopPillInternal() {
        if (pillContainer != null || isBarVisible) return

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(Color.parseColor("#E6101624"))
            setStroke(dp(1), Color.parseColor("#8E0000"))
        }
        pillBackground = bg

        val statusLabel = TextView(context).apply {
            visibility = View.GONE
            setTextColor(Color.parseColor("#E3ECFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(10), 0, dp(6), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pillStatusLabel = statusLabel

        val stopBadge = TextView(context).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#D32F2F"))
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
                        killSwitch.triggerStop()
                        controlCallbacks?.onStopAll?.invoke()
                        isBarVisible = false
                        hideBottomBarInternal()
                        hidePillInternal()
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
            bg.setStroke(dp(1), Color.parseColor("#8E0000"))
        }
    }

    private fun startGlowAnimation(bg: GradientDrawable) {
        if (glowAnimator?.isRunning == true) return
        val animator = ValueAnimator.ofArgb(
            Color.parseColor("#55FFFFFF"),
            Color.parseColor("#E6FFFFFF"),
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

    private fun startPulseAnimation() {
        if (pulseAnimator?.isRunning == true) return
        val animator = ValueAnimator.ofFloat(1.0f, 1.07f).apply {
            duration = 950L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                val scale = va.animatedValue as Float
                collapsedBubble?.let { bubble ->
                    bubble.scaleX = scale
                    bubble.scaleY = scale
                }
                collapsedBubbleDot?.alpha = 0.6f + ((scale - 1.0f) / 0.07f) * 0.4f
            }
            start()
        }
        pulseAnimator = animator
    }

    private fun stopPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        collapsedBubble?.let { bubble ->
            bubble.scaleX = 1f
            bubble.scaleY = 1f
        }
        collapsedBubbleDot?.alpha = 1f
    }

    private fun animateBubbleSnapX(
        view: View,
        params: WindowManager.LayoutParams,
        targetX: Int,
    ) {
        snapAnimator?.cancel()
        val startX = params.x
        if (startX == targetX) return
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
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

    private fun showConfirmCardInternal(
        confirm: SafetyDecision.Confirm,
        challenge: ActiveApprovalChallenge,
        isLocked: Boolean,
        timeoutMs: Long,
    ): ((String, Long) -> Unit)? {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#0A0A0A"))
                setStroke(dp(1), Color.parseColor("#66FFFFFF"))
            }
            elevation = dp(12).toFloat()
        }

        val title = TextView(context).apply {
            text = when (confirm.approvalKind) {
                ApprovalKind.CALL -> "Confirm call?"
                ApprovalKind.MESSAGE -> "Confirm message?"
                ApprovalKind.OTHER -> "Confirm action?"
            }
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            paint.isFakeBoldText = true
        }
        val appText = TextView(context).apply {
            text = "App: ${confirm.appLabel}"
            setTextColor(Color.parseColor("#E4E4E7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(10), 0, 0)
        }
        val recipientText = confirm.recipient?.takeIf { it.isNotBlank() }?.let { rec ->
            TextView(context).apply {
                text = "To: $rec"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                paint.isFakeBoldText = true
                setPadding(0, dp(4), 0, 0)
            }
        }
        val numberOrAppText = confirm.appOrNumber?.takeIf { it.isNotBlank() && it != confirm.appLabel }?.let { num ->
            TextView(context).apply {
                text = "Number / App: $num"
                setTextColor(Color.parseColor("#E4E4E7"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(2), 0, 0)
            }
        }
        val messageTextView = confirm.messageText?.takeIf { it.isNotBlank() }?.let { msg ->
            TextView(context).apply {
                text = "Message: \"$msg\""
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(4), 0, 0)
            }
        }
        val actionText = TextView(context).apply {
            text = "Action: ${confirm.actionSummary}"
            setTextColor(Color.parseColor("#E4E4E7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(4), 0, 0)
        }
        val reasonText = TextView(context).apply {
            text = confirm.reason
            setTextColor(Color.parseColor("#A1A1AA"))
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
                if (confirm.voiceApprovalEligible && !isLocked) {
                    Color.parseColor("#22C55E")
                } else {
                    Color.parseColor("#EF4444")
                },
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            setPadding(0, dp(8), 0, 0)
        }
        val countdownText = TextView(context).apply {
            setTextColor(Color.parseColor("#EF4444"))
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
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#18181B"))
                setStroke(dp(1), Color.parseColor("#EF4444"))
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
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.WHITE)
            }
            setOnClickListener {
                Log.i(TAG, "Confirmation allowed by user (tap)")
                readoutSpeaker.stop()
                approvalController.submitTapDecision(challenge.challengeId, approved = true)
            }
        }
        buttonRow.addView(denyButton)
        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12), 1)
        }
        buttonRow.addView(spacer)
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
        private const val BUBBLE_SIZE_DP = 56
        private const val DISMISS_BOTTOM_OFFSET_DP = 84
        private const val DISMISS_RADIUS_DP = 76
        private const val CHANNEL_ID = "nextera_kill_switch"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "Sarthi"
    }
}
