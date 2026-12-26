package com.sarthi.app.safety

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class OverlayControlCallbacks(
    val onToggleScreenShare: () -> Unit,
    val onToggleMute: () -> Unit,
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
    private val mainHandler = Handler(Looper.getMainLooper())

    private var pillContainer: LinearLayout? = null
    private var pillStatusLabel: TextView? = null
    private var pillBackground: GradientDrawable? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var glowAnimator: ValueAnimator? = null

    private var bottomBarContainer: LinearLayout? = null
    private var bottomBarBackground: GradientDrawable? = null
    private var screenShareBtn: TextView? = null
    private var muteBtn: TextView? = null
    private var barStatusText: TextView? = null
    private var collapseBtn: TextView? = null
    private var isBarCollapsed: Boolean = false
    private var isBarVisible: Boolean = false
    private var lastScreenSharing: Boolean = false
    private var lastMuted: Boolean = false
    private var lastStatus: String? = null
    private var controlCallbacks: OverlayControlCallbacks? = null

    private var confirmCardView: View? = null
    private var searchBubbleView: View? = null
    private var highlightView: View? = null
    private var highlightDismissRunnable: Runnable? = null
    private var activeConfirmDeferred: CompletableDeferred<Boolean>? = null
    private var countdownRunnable: Runnable? = null

    private val stopListener: () -> Unit = {
        mainHandler.post {
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            dismissSearchBubbleInternal()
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
    ) {
        mainHandler.post {
            isBarVisible = visible
            lastScreenSharing = isScreenSharing
            lastMuted = isMuted
            lastStatus = statusText
            if (visible) {
                removeViewSafely(pillContainer)
                pillContainer = null
                pillStatusLabel = null
                pillBackground = null
                showOrUpdateBottomBarInternal()
            } else {
                hideBottomBarInternal()
            }
        }
    }

    private fun hideBottomBarInternal() {
        stopGlowAnimation()
        removeViewSafely(bottomBarContainer)
        bottomBarContainer = null
        bottomBarBackground = null
        screenShareBtn = null
        muteBtn = null
        barStatusText = null
        collapseBtn = null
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
        mainHandler.post {
            dismissSearchBubbleInternal()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(22).toFloat()
                    setColor(Color.parseColor("#F00C1222"))
                    setStroke(dp(2), Color.parseColor("#00B4D8"))
                }
                elevation = dp(12).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }

            // Header: query + dismiss button
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleView = TextView(context).apply {
                text = "✦ ${query.take(44)}"
                setTextColor(Color.parseColor("#80E5FF"))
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
            card.addView(header)

            // Scrollable synthesized answer
            val answerView = TextView(context).apply {
                text = answer
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(8), 0, dp(8))
            }
            val answerScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    height = LinearLayout.LayoutParams.WRAP_CONTENT
                }
                addView(answerView)
            }
            card.addView(answerScroll)

            // Clickable multi-site source chips
            if (sources.isNotEmpty()) {
                val sourcesScroll = HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    setPadding(0, dp(4), 0, dp(6))
                }
                val chipRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                for (source in sources) {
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
                card.addView(sourcesScroll)
            }

            // Footer action: open full results in Chrome
            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(4), 0, 0)
            }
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
            card.addView(footer)

            // Cap bubble height so it sits cleanly above the bottom bar without covering the whole screen.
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
                y = dp(92) // Above collapsible bottom bar
            }

            runCatching {
                card.post {
                    if (card.height > maxHeightPx) {
                        answerScroll.layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (maxHeightPx - dp(120)).coerceAtLeast(dp(90)),
                        )
                        card.requestLayout()
                    }
                }
                windowManager.addView(card, params)
                searchBubbleView = card
            }.onFailure { error ->
                Log.w(TAG, "Could not show search result bubble: ${error.javaClass.simpleName}")
            }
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

    suspend fun requestConfirmation(
        appLabel: String,
        actionSummary: String,
        reason: String,
        timeoutMs: Long = CONFIRM_TIMEOUT_MS,
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            activeConfirmDeferred = deferred
            showConfirmCardInternal(appLabel, actionSummary, reason, timeoutMs, deferred)
        }

        val result = withTimeoutOrNull(timeoutMs) {
            deferred.await()
        } ?: false

        withContext(Dispatchers.Main) {
            if (activeConfirmDeferred === deferred) {
                activeConfirmDeferred = null
                dismissConfirmCardInternal()
            }
        }
        return result
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOrUpdateBottomBarInternal() {
        if (bottomBarContainer == null) {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#E60B1020"))
                setStroke(dp(2), Color.parseColor("#00B4D8"))
            }
            bottomBarBackground = bg

            val screenBtn = makeBarButton("📺 Share") {
                controlCallbacks?.onToggleScreenShare?.invoke()
            }
            screenShareBtn = screenBtn

            val micBtn = makeBarButton("🎙 Mic") {
                controlCallbacks?.onToggleMute?.invoke()
            }
            muteBtn = micBtn

            val status = TextView(context).apply {
                setTextColor(Color.parseColor("#DCE8FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(8), 0, dp(8), 0)
                maxLines = 1
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            barStatusText = status

            val collapse = makeBarButton("▾") {
                isBarCollapsed = !isBarCollapsed
                applyCollapseState()
            }
            collapseBtn = collapse

            val stopBtn = TextView(context).apply {
                text = "STOP"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(22).toFloat()
                    setColor(Color.parseColor("#D32F2F"))
                }
                setOnClickListener {
                    Log.i(TAG, "STOP clicked from bottom bar: stopping task and full voice session")
                    killSwitch.triggerStop()
                    controlCallbacks?.onStopAll?.invoke()
                    isBarVisible = false
                    dismissSearchBubbleInternal()
                    hideBottomBarInternal()
                    hidePillInternal()
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            val bar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = bg
                elevation = dp(10).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(screenBtn)
                addView(makeSpacer())
                addView(micBtn)
                addView(status)
                addView(collapse)
                addView(makeSpacer())
                addView(stopBtn)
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
                y = dp(34) // Above gesture nav bar
            }

            runCatching {
                windowManager.addView(bar, params)
                bottomBarContainer = bar
            }.onFailure { error ->
                Log.w(TAG, "Could not add voice bottom bar: ${error.javaClass.simpleName}")
            }
        }

        screenShareBtn?.apply {
            text = if (lastScreenSharing) "📺 Live" else "📺 Share"
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(
                    if (lastScreenSharing) Color.parseColor("#007A99") else Color.parseColor("#1E2942"),
                )
            }
        }
        muteBtn?.apply {
            text = if (lastMuted) "🔇 Off" else "🎙 Mic"
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(
                    if (lastMuted) Color.parseColor("#6D2C2C") else Color.parseColor("#1E2942"),
                )
            }
        }
        barStatusText?.text = lastStatus ?: if (lastScreenSharing) "Sharing" else "Live"
        applyCollapseState()
        bottomBarBackground?.let(::startGlowAnimation)
    }

    private fun applyCollapseState() {
        val vis = if (isBarCollapsed) View.GONE else View.VISIBLE
        screenShareBtn?.visibility = vis
        muteBtn?.visibility = vis
        barStatusText?.visibility = View.VISIBLE
        collapseBtn?.text = if (isBarCollapsed) "▴" else "▾"
        bottomBarContainer?.let { bar ->
            for (i in 0 until bar.childCount) {
                val child = bar.getChildAt(i)
                if (child !== barStatusText && child !== collapseBtn && child !== bar.getChildAt(bar.childCount - 1)) {
                    child.visibility = vis
                }
            }
            if (isBarCollapsed) {
                barStatusText?.text = if (lastScreenSharing) "●" else "NexTera"
            } else {
                barStatusText?.text = lastStatus ?: if (lastScreenSharing) "Sharing" else "Live"
            }
        }
    }

    private fun makeBarButton(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        gravity = Gravity.CENTER
        setPadding(dp(11), dp(8), dp(11), dp(8))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(Color.parseColor("#1E2942"))
        }
        setOnClickListener { onClick() }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun makeSpacer(): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(dp(6), 1)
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
            Color.parseColor("#00B4D8"),
            Color.parseColor("#7C4DFF"),
            Color.parseColor("#00E5A0"),
        ).apply {
            duration = 1800L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { va ->
                bg.setStroke(dp(2), va.animatedValue as Int)
            }
            start()
        }
        glowAnimator = animator
    }

    private fun stopGlowAnimation() {
        glowAnimator?.cancel()
        glowAnimator = null
    }

    private fun showConfirmCardInternal(
        appLabel: String,
        actionSummary: String,
        reason: String,
        timeoutMs: Long,
        deferred: CompletableDeferred<Boolean>,
    ) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#111726"))
                setStroke(dp(1), Color.parseColor("#394967"))
            }
            elevation = dp(12).toFloat()
        }

        val title = TextView(context).apply {
            text = "Confirm action?"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            paint.isFakeBoldText = true
        }
        val appText = TextView(context).apply {
            text = "App: $appLabel"
            setTextColor(Color.parseColor("#E3ECFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(10), 0, 0)
        }
        val actionText = TextView(context).apply {
            text = "Action: $actionSummary"
            setTextColor(Color.parseColor("#E3ECFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(4), 0, 0)
        }
        val reasonText = TextView(context).apply {
            text = reason
            setTextColor(Color.parseColor("#B8C7E0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(8), 0, 0)
        }
        val countdownText = TextView(context).apply {
            setTextColor(Color.parseColor("#FF8A80"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, dp(12))
        }

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val denyButton = Button(context).apply {
            text = "Deny"
            setAllCaps(false)
            setOnClickListener {
                Log.i(TAG, "Confirmation denied by user")
                deferred.complete(false)
            }
        }
        val allowButton = Button(context).apply {
            text = "Allow"
            setAllCaps(false)
            setOnClickListener {
                Log.i(TAG, "Confirmation allowed by user")
                deferred.complete(true)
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
        card.addView(actionText)
        card.addView(reasonText)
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

        runCatching {
            windowManager.addView(card, params)
            confirmCardView = card

            val endAt = System.currentTimeMillis() + timeoutMs
            val tick = object : Runnable {
                override fun run() {
                    val remainingSec = ((endAt - System.currentTimeMillis()).coerceAtLeast(0L) + 999L) / 1000L
                    countdownText.text = "Auto-deny in ${remainingSec}s"
                    if (remainingSec > 0 && confirmCardView === card) {
                        mainHandler.postDelayed(this, 1000L)
                    }
                }
            }
            countdownRunnable = tick
            tick.run()
        }.onFailure { error ->
            Log.w(TAG, "Could not display confirmation card: ${error.javaClass.simpleName}")
            deferred.complete(false)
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
        private const val CHANNEL_ID = "nextera_kill_switch"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "Sarthi"
    }
}
