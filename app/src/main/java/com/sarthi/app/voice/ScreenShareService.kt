package com.sarthi.app.voice

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.sarthi.app.MainActivity
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.safety.SharedPreferencesBlockedPackagesStore
import java.io.ByteArrayOutputStream

/**
 * Dedicated foreground service (type: mediaProjection) for live screen sharing.
 * - Requires fresh system MediaProjection consent every session.
 * - Uses 1024 px max dimension (2× pixels of 720 px for crisp mobile text) at JPEG Q=70.
 * - Skips heavy bitmap/JPEG processing EARLY when inside the 1 s rate limit and schedules
 *   one delayed flush so a change followed by a still screen still sends the latest frame.
 * - Detects changes with a finer 16×16 (256-cell) grid + localized cell-delta threshold.
 * - Re-checks blocked-app & password protection IMMEDIATELY before sending every frame
 *   (including delayed/pending flushes) and discards pending frames if protected.
 */
class ScreenShareService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private val frameGate = FrameChangeGate()
    private var lastBlockedLogPkg: String? = null
    private var pendingFlushScheduled = false
    private var lastCapturedBitmap: Bitmap? = null
    private var stopped = false

    private val flushPendingRunnable = Runnable {
        pendingFlushScheduled = false
        if (stopped) return@Runnable
        flushPendingFrame()
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system")
            stopProjectionAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "ScreenShareService stop requested")
            stopProjectionAndSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (resultCode != Activity.RESULT_OK || data == null) {
            Log.w(TAG, "ScreenShareService missing MediaProjection consent")
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } catch (e: Exception) {
            Log.w(TAG, "startForeground(mediaProjection) failed: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }

        startProjection(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = runCatching { mpm.getMediaProjection(resultCode, data) }.getOrNull()
        if (mp == null) {
            Log.w(TAG, "Could not obtain MediaProjection")
            stopSelf()
            return
        }

        stopped = false
        activeInstance = this
        frameGate.reset()
        ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = false))

        val thread = HandlerThread("NexTera-ScreenShare").apply { start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler

        projection = mp
        mp.registerCallback(projectionCallback, handler)

        val dm = resources.displayMetrics
        val maxSide = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val scale = if (maxSide > MAX_FRAME_DIMENSION) MAX_FRAME_DIMENSION.toFloat() / maxSide.toFloat() else 1f
        val width = (dm.widthPixels * scale).toInt().coerceAtLeast(160)
        val height = (dm.heightPixels * scale).toInt().coerceAtLeast(160)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r -> processImage(r, forceImmediate = false) }, handler)

        virtualDisplay = mp.createVirtualDisplay(
            "NexTeraScreenShare",
            width,
            height,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )
        VoiceSessionManager.setScreenSharingActive(true)
        Log.i(TAG, "MediaProjection started (${width}x$height, 16x16 grid, max 1fps, pending-flush)")
    }

    private fun checkProtected(): Pair<Boolean, Boolean> {
        val fgPkg = SarthiAccessibilityService.currentForegroundPackageName()
        val blockedPackages = SharedPreferencesBlockedPackagesStore.create(this).getBlockedPackages()
        val isBlocked = fgPkg in blockedPackages
        val isPassword = SarthiAccessibilityService.hasVisiblePasswordFieldNow()
        return isBlocked to isPassword
    }

    private fun discardPendingInternal(reason: String) {
        frameGate.clearPending()
        workerHandler?.removeCallbacks(flushPendingRunnable)
        pendingFlushScheduled = false
        lastCapturedBitmap?.recycle()
        lastCapturedBitmap = null
        ScreenShareStateHolder.clearLatestFrame()
        Log.i(TAG, "MP pending frames discarded ($reason)")
    }

    private fun processImage(reader: ImageReader, forceImmediate: Boolean) {
        if (stopped) return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        var bitmap: Bitmap? = null
        try {
            val nowMs = System.currentTimeMillis()
            val (isBlocked, isPassword) = checkProtected()
            if (isBlocked || isPassword) {
                frameGate.evaluate(nowMs, IntArray(0), isBlocked, isPassword)
                discardPendingInternal(if (isPassword) "password_field" else "blocked_app")
                ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = true))
                val fgPkg = SarthiAccessibilityService.currentForegroundPackageName()
                if (fgPkg != lastBlockedLogPkg) {
                    lastBlockedLogPkg = fgPkg
                    Log.i(TAG, "MediaProjection frame blocked (protected=${if (isPassword) "password_field" else "blocked_app"})")
                }
                return
            }
            lastBlockedLogPkg = null

            // EARLY SKIP when rate-limited: avoid Bitmap allocation, pixel copy, and JPEG compression!
            val waitMs = frameGate.remainingCooldownMs(nowMs)
            if (!forceImmediate && waitMs > 0L) {
                frameGate.markPending(nowMs)
                schedulePendingFlush(waitMs)
                ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = false))
                return
            }

            bitmap = copyImageToBitmap(image)
            // Keep latest raw bitmap solely for pending-flush fallback when screen goes immediately still.
            val prev = lastCapturedBitmap
            lastCapturedBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            prev?.recycle()

            val sig = sampleGridSignature(bitmap)
            val shouldSend = if (forceImmediate) {
                true
            } else {
                frameGate.evaluate(nowMs, sig, isBlockedApp = false, isPasswordScreen = false)
            }
            ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = false))
            if (!shouldSend) return

            encodeAndSendIfStillAllowed(bitmap, isFlush = false, isFresh = forceImmediate)
        } catch (e: Exception) {
            Log.w(TAG, "MediaProjection frame error: ${e.javaClass.simpleName}")
        } finally {
            bitmap?.recycle()
            image.close()
        }
    }

    private fun flushPendingFrame() {
        val reader = imageReader ?: return
        val nowMs = System.currentTimeMillis()
        val (isBlocked, isPassword) = checkProtected()
        if (isBlocked || isPassword) {
            discardPendingInternal(if (isPassword) "password_field_flush" else "blocked_app_flush")
            ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = true))
            return
        }

        // Prefer the newest ImageReader frame if one exists; otherwise use the last captured bitmap.
        val latestImage = runCatching { reader.acquireLatestImage() }.getOrNull()
        var bitmap: Bitmap? = null
        var ownsBitmap = false
        try {
            if (latestImage != null) {
                bitmap = copyImageToBitmap(latestImage)
                ownsBitmap = true
            } else {
                bitmap = lastCapturedBitmap
            }
            if (bitmap == null) {
                frameGate.clearPending()
                return
            }
            val sig = sampleGridSignature(bitmap)
            val shouldSend = frameGate.evaluatePendingFlush(
                nowMs = nowMs,
                signature = sig,
                isBlockedApp = false,
                isPasswordScreen = false,
            )
            ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = false))
            if (!shouldSend) return
            encodeAndSendIfStillAllowed(bitmap, isFlush = true, isFresh = false)
        } finally {
            if (ownsBitmap) bitmap?.recycle()
            latestImage?.close()
        }
    }

    private fun encodeAndSendIfStillAllowed(bitmap: Bitmap, isFlush: Boolean, isFresh: Boolean) {
        val encodeStartMs = System.currentTimeMillis()
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        val encodeMs = (System.currentTimeMillis() - encodeStartMs).coerceAtLeast(0L)

        // FINAL guard immediately before sending (even after JPEG encode delay!).
        val (isBlocked, isPassword) = checkProtected()
        if (isBlocked || isPassword) {
            discardPendingInternal(if (isPassword) "password_field_presend" else "blocked_app_presend")
            ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = true))
            return
        }

        ScreenShareStateHolder.latestFrameBase64 = b64
        VoiceSessionManager.onProjectedFrame(b64)
        val st = frameGate.snapshot(isActive = true, isPausedProtected = false)
        Log.i(
            TAG,
            "MP frame sent=${st.framesSent} flushed=${st.framesFlushedFromPending} unchanged=${st.framesSkippedUnchanged} rl=${st.framesSkippedRateLimit} blocked=${st.framesSkippedBlocked} bytes=${b64.length} enc=${encodeMs}ms isFlush=$isFlush fresh=$isFresh",
        )
    }

    private fun schedulePendingFlush(waitMs: Long) {
        val handler = workerHandler ?: return
        if (pendingFlushScheduled) return
        pendingFlushScheduled = true
        handler.postDelayed(flushPendingRunnable, waitMs.coerceIn(50L, FrameChangeGate.MIN_INTERVAL_MS))
    }

    private fun copyImageToBitmap(image: android.media.Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + (rowPadding / pixelStride)
        val raw = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(buffer)
        return if (paddedWidth != image.width) {
            Bitmap.createBitmap(raw, 0, 0, image.width, image.height).also { raw.recycle() }
        } else {
            raw
        }
    }

    private fun sampleGridSignature(bitmap: Bitmap): IntArray {
        val grid = FrameChangeGate.GRID_SIZE
        val sampled = IntArray(grid * grid)
        val stepY = (bitmap.height / grid).coerceAtLeast(1)
        val stepX = (bitmap.width / grid).coerceAtLeast(1)
        var idx = 0
        var gy = 0
        while (gy < grid) {
            val y = (gy * stepY + stepY / 2).coerceAtMost(bitmap.height - 1)
            var gx = 0
            while (gx < grid) {
                val x = (gx * stepX + stepX / 2).coerceAtMost(bitmap.width - 1)
                sampled[idx++] = bitmap.getPixel(x, y)
                gx++
            }
            gy++
        }
        return FrameChangeGate.computeLuminanceSignature(sampled, idx)
    }

    private fun stopProjectionAndSelf() {
        if (stopped) return
        stopped = true
        activeInstance = null
        val finalStats = frameGate.snapshot(isActive = false, isPausedProtected = false)
        Log.i(
            TAG,
            "ScreenShareService stopped: sent=${finalStats.framesSent} flushed=${finalStats.framesFlushedFromPending} unchanged=${finalStats.framesSkippedUnchanged} rl=${finalStats.framesSkippedRateLimit} blocked=${finalStats.framesSkippedBlocked}",
        )
        workerHandler?.removeCallbacks(flushPendingRunnable)
        pendingFlushScheduled = false
        lastCapturedBitmap?.recycle()
        lastCapturedBitmap = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.unregisterCallback(projectionCallback) }
        runCatching { projection?.stop() }
        projection = null
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
        ScreenShareStateHolder.clear()
        VoiceSessionManager.setScreenSharingActive(false)
        stopSelf()
    }

    override fun onDestroy() {
        stopProjectionAndSelf()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "NexTera Screen Share",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Visible indicator while sharing your screen with NexTera."
        }
        manager.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            20,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            21,
            Intent(this, ScreenShareService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Sharing screen with NexTera")
            .setContentText("Auto-pauses on banking/UPI/password screens. Tap Stop to end.")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop sharing", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val ACTION_START = "com.sarthi.app.SCREEN_SHARE_START"
        const val ACTION_STOP = "com.sarthi.app.SCREEN_SHARE_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "nextera_screen_share"
        private const val NOTIFICATION_ID = 1003
        const val MAX_FRAME_DIMENSION = 1024
        const val JPEG_QUALITY = 70
        private const val TAG = "Sarthi"

        @Volatile
        private var activeInstance: ScreenShareService? = null

        fun discardPendingFrames(reason: String = "presend_block") {
            activeInstance?.let { svc ->
                svc.workerHandler?.post { svc.discardPendingInternal(reason) }
            }
        }

        /** Captures & sends one fresh frame immediately (after blocked/password checks). */
        fun requestFreshFrameNow(): Boolean {
            val svc = activeInstance ?: return false
            val handler = svc.workerHandler ?: return false
            handler.post {
                val (isBlocked, isPassword) = svc.checkProtected()
                if (isBlocked || isPassword) {
                    svc.discardPendingInternal("fresh_req_protected")
                    return@post
                }
                val reader = svc.imageReader
                val img = reader?.let { runCatching { it.acquireLatestImage() }.getOrNull() }
                if (img != null) {
                    var bmp: Bitmap? = null
                    try {
                        bmp = svc.copyImageToBitmap(img)
                        svc.encodeAndSendIfStillAllowed(bmp, isFlush = false, isFresh = true)
                    } finally {
                        bmp?.recycle()
                        img.close()
                    }
                } else {
                    svc.lastCapturedBitmap?.let { cached ->
                        svc.encodeAndSendIfStillAllowed(cached, isFlush = false, isFresh = true)
                    }
                }
            }
            return true
        }

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
