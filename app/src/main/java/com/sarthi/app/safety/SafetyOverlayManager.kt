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
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sarthi.app.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Displays:
 * - Compact floating STOP / active-step overlay pill (TYPE_ACCESSIBILITY_OVERLAY),
 *   hidden from ScreenReader and with ZERO animation loop when idle.
 * - Ongoing STOP notification.
 * - 30-second Allow/Deny confirmation card (touch only).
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
    private var glowAnimator: ValueAnimator? = null

    private var confirmCardView: View? = null
    private var activeConfirmDeferred: CompletableDeferred<Boolean>? = null
    private var countdownRunnable: Runnable? = null

    private val stopListener: () -> Unit = {
        mainHandler.post {
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            updatePillStateInternal(statusText = null, isActive = false)
            Toast.makeText(context, "NexTera stopped", Toast.LENGTH_SHORT).show()
        }
    }

    fun showKillSwitch() {
        killSwitch.addStopListener(stopListener)
        mainHandler.post {
            showStopPillInternal()
            showKillSwitchNotification()
        }
    }

    /**
     * Updates the overlay pill text and glow state.
     * When [isActive] is false, stops all animation loops completely (zero idle battery drain).
     */
    fun updatePillState(statusText: String?, isActive: Boolean) {
        mainHandler.post {
            updatePillStateInternal(statusText, isActive)
        }
    }

    fun hideAll() {
        killSwitch.removeStopListener(stopListener)
        mainHandler.post {
            stopGlowAnimation()
            activeConfirmDeferred?.complete(false)
            dismissConfirmCardInternal()
            removeViewSafely(pillContainer)
            pillContainer = null
            pillStatusLabel = null
            pillBackground = null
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
    private fun showStopPillInternal() {
        if (pillContainer != null) return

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
            // Keep overlay hidden from accessibility tree / screen readers.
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
            // Kept near top-right below status bar to stay clear of buttons/nav bars.
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(108)
        }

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
                        Log.i(TAG, "Kill switch triggered from STOP overlay")
                        killSwitch.triggerStop()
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
