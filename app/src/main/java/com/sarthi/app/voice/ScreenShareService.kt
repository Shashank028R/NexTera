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
 * Dedicated foreground service (type: mediaProjection) for Phase 14 live screen sharing.
 * Requires fresh system MediaProjection consent every session.
 * Streams downscaled JPEGs ONLY when screen changes, max 1 fps, and pauses automatically
 * on blocked (banking/UPI/password) apps or visible password screens.
 */
class ScreenShareService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private val frameGate = FrameChangeGate()
    private var lastBlockedLogPkg: String? = null
    private var stopped = false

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
        reader.setOnImageAvailableListener({ r -> processImage(r) }, handler)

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
        Log.i(TAG, "MediaProjection started (${width}x$height, max 1fps, change-gated)")
    }

    private fun processImage(reader: ImageReader) {
        if (stopped) return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        var bitmap: Bitmap? = null
        try {
            val fgPkg = SarthiAccessibilityService.currentForegroundPackageName()
            val blockedPackages = SharedPreferencesBlockedPackagesStore.create(this).getBlockedPackages()
            val isBlocked = fgPkg in blockedPackages
            val isPassword = SarthiAccessibilityService.hasVisiblePasswordFieldNow()

            if (isBlocked || isPassword) {
                frameGate.evaluate(System.currentTimeMillis(), IntArray(0), isBlocked, isPassword)
                ScreenShareStateHolder.latestFrameBase64 = null
                ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = true))
                if (fgPkg != lastBlockedLogPkg) {
                    lastBlockedLogPkg = fgPkg
                    Log.i(TAG, "MediaProjection frame blocked (protected=${if (isPassword) "password_field" else "blocked_app"})")
                }
                return
            }
            lastBlockedLogPkg = null

            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val paddedWidth = image.width + (rowPadding / pixelStride)

            val raw = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(buffer)
            bitmap = if (paddedWidth != image.width) {
                Bitmap.createBitmap(raw, 0, 0, image.width, image.height).also { raw.recycle() }
            } else {
                raw
            }

            // Sample sparse pixels for fast luminance signature.
            val sampleStepY = (bitmap.height / 8).coerceAtLeast(1)
            val sampleStepX = (bitmap.width / 8).coerceAtLeast(1)
            val sampled = IntArray(64)
            var idx = 0
            var y = 0
            while (y < bitmap.height && idx < 64) {
                var x = 0
                while (x < bitmap.width && idx < 64) {
                    sampled[idx++] = bitmap.getPixel(x, y)
                    x += sampleStepX
                }
                y += sampleStepY
            }
            val sig = FrameChangeGate.computeLuminanceSignature(sampled, idx)
            val shouldSend = frameGate.evaluate(
                nowMs = System.currentTimeMillis(),
                signature = sig,
                isBlockedApp = false,
                isPasswordScreen = false,
            )
            ScreenShareStateHolder.update(frameGate.snapshot(isActive = true, isPausedProtected = false))
            if (!shouldSend) return

            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            ScreenShareStateHolder.latestFrameBase64 = b64
            VoiceSessionManager.onProjectedFrame(b64)
            val st = frameGate.snapshot(isActive = true, isPausedProtected = false)
            Log.i(TAG, "MP frame sent=${st.framesSent} unchanged=${st.framesSkippedUnchanged} blocked=${st.framesSkippedBlocked} bytes=${b64.length}")
        } catch (e: Exception) {
            Log.w(TAG, "MediaProjection frame error: ${e.javaClass.simpleName}")
        } finally {
            bitmap?.recycle()
            image.close()
        }
    }

    private fun stopProjectionAndSelf() {
        if (stopped) return
        stopped = true
        val finalStats = frameGate.snapshot(isActive = false, isPausedProtected = false)
        Log.i(
            TAG,
            "ScreenShareService stopped: sent=${finalStats.framesSent} unchanged=${finalStats.framesSkippedUnchanged} blocked=${finalStats.framesSkippedBlocked}",
        )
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
        private const val MAX_FRAME_DIMENSION = 720
        private const val JPEG_QUALITY = 65
        private const val TAG = "Sarthi"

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
