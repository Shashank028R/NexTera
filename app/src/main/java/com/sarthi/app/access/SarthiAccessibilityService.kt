package com.sarthi.app.access

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import com.sarthi.app.files.FileIndexEntry
import com.sarthi.app.gemini.GroundedSource
import com.sarthi.app.notifications.NexTeraNotificationListenerService
import com.sarthi.app.ui.NexTeraVisualState
import com.sarthi.app.ui.ResultCard
import com.sarthi.app.ui.ResultCardParser
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.KillSwitchController
import com.sarthi.app.safety.NodeTargetInfo
import com.sarthi.app.safety.OverlayControlCallbacks
import com.sarthi.app.safety.SafetyContext
import com.sarthi.app.safety.SafetyDefaults
import com.sarthi.app.safety.SafetyDecision
import com.sarthi.app.safety.SafetyGate
import com.sarthi.app.safety.SafetyOverlayManager
import com.sarthi.app.safety.ScrollDirection
import com.sarthi.app.safety.SharedPreferencesBlockedPackagesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

private data class IndexedNodeRef(
    val node: AccessibilityNodeInfo,
    val expectedPackage: String,
    val expectedClassName: String,
    val expectedBounds: Rect,
)

class SarthiAccessibilityService : AccessibilityService(), ActionBackend {

    private val screenReader = ScreenReader()
    private val killSwitch = KillSwitchController()

    private lateinit var blockedPackagesStore: SharedPreferencesBlockedPackagesStore
    private lateinit var safetyGate: SafetyGate
    private lateinit var overlayManager: SafetyOverlayManager
    private lateinit var actionExecutor: ActionExecutor

    @Volatile
    private var indexedNodes: Map<Int, IndexedNodeRef> = emptyMap()

    @Volatile
    private var lastTypedNodeId: Int? = null

    @Volatile
    private var lastForegroundPackage: String = ""

    @Volatile
    private var lastScreenshotAtMs: Long = 0L

    @Volatile
    private var ignoreUserTouchUntilMs: Long = 0L

    @Volatile
    private var userTouchedSinceLastCheck: Boolean = false

    @Volatile
    private var screenOffFlag: Boolean = false

    private val lastScreenEventAtMs = MutableStateFlow(0L)

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOffFlag = true
                    if (::overlayManager.isInitialized) {
                        overlayManager.setScreenOff(true)
                    }
                    Log.i(TAG, "ACTION_SCREEN_OFF detected; pausing orb animations and flagging task pause")
                }

                Intent.ACTION_SCREEN_ON -> {
                    if (::overlayManager.isInitialized) {
                        overlayManager.setScreenOff(false)
                    }
                    Log.i(TAG, "ACTION_SCREEN_ON detected; resuming orb state")
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        blockedPackagesStore = SharedPreferencesBlockedPackagesStore.create(this)
        safetyGate = SafetyGate(blockedPackagesStore)
        overlayManager = SafetyOverlayManager(this, killSwitch)
        overlayManager.setApprovalEventCallbacks(
            onRetryRequested = { readout ->
                _pendingConfirmNotice.value = "RETRY_READOUT|$readout"
            },
            onMediaStillPlaying = { readout ->
                _pendingConfirmNotice.value = "TAP_ONLY_MEDIA|$readout"
            },
        )
        pendingOverlayCallbacks?.let { overlayManager.setControlCallbacks(it) }
        actionExecutor = ActionExecutor(
            backend = this,
            safetyGate = safetyGate,
            killSwitch = killSwitch,
            confirmationHandler = { confirm ->
                _pendingConfirmNotice.value = buildConfirmNotice(confirm)
                try {
                    overlayManager.requestConfirmationToken(confirm) != null
                } finally {
                    _pendingConfirmNotice.value = null
                }
            },
            confirmTokenHandler = { confirm ->
                _pendingConfirmNotice.value = buildConfirmNotice(confirm)
                try {
                    overlayManager.requestConfirmationToken(confirm)
                } finally {
                    _pendingConfirmNotice.value = null
                }
            },
            tokenValidator = { token, freshFingerprint ->
                overlayManager.validateApprovalToken(token, freshFingerprint)
            },
            onApprovalCompleted = { fp -> overlayManager.markApprovalCompleted(fp) },
            onApprovalCancelled = { fp -> overlayManager.markApprovalCancelled(fp) },
            logEvent = { message -> Log.i(TAG, message) },
        )

        overlayManager.showKillSwitch()
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            registerReceiver(screenOffReceiver, filter)
        }
        instance = this
        _isConnected.value = true
        Log.i(TAG, "AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand reads only; never log screen content or typed text.
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            val eventPkg = event.packageName?.toString().orEmpty()
            if (eventPkg != packageName) {
                lastScreenEventAtMs.value = System.currentTimeMillis()
            }
        }
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
        ) {
            val eventPkg = event.packageName?.toString().orEmpty()
            val isOwnUi = eventPkg == packageName
            if (!isOwnUi && System.currentTimeMillis() > ignoreUserTouchUntilMs) {
                userTouchedSinceLastCheck = true
            }
        }
    }

    override fun onInterrupt() {
        Log.i(TAG, "AccessibilityService interrupted")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::overlayManager.isInitialized) {
            overlayManager.onScreenConfigChanged()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        if (::overlayManager.isInitialized) {
            overlayManager.hideAll()
        }
        indexedNodes = emptyMap()
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        Log.i(TAG, "AccessibilityService destroyed")
        super.onDestroy()
    }

    fun captureScreenJson(): String = readScreenJson()

    suspend fun runAction(action: AgentAction): ActionResult {
        val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        if (job != null) killSwitch.registerJob(job)
        // Suppress self-touch detection while NexTera executes its own action.
        if (action !is AgentAction.ReadScreen && action !is AgentAction.Wait) {
            ignoreUserTouchUntilMs = System.currentTimeMillis() + 1_200L
        }
        return try {
            actionExecutor.execute(action)
        } finally {
            if (action !is AgentAction.ReadScreen && action !is AgentAction.Wait) {
                ignoreUserTouchUntilMs = System.currentTimeMillis() + 400L
            }
        }
    }

    // ---- ActionBackend implementation ----

    override fun currentForegroundPackage(): String {
        val ordered = windows.orEmpty()
            .filter { it.root != null }
            .sortedByDescending { windowPriority(it) }
        val appWindow = ordered.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.root?.packageName.isNullOrBlank()
        }
        val pkg = appWindow?.root?.packageName?.toString()
            ?: rootInActiveWindow?.packageName?.toString()
            ?: ordered.firstOrNull()?.root?.packageName?.toString()
            ?: lastForegroundPackage
        if (pkg.isNotBlank()) lastForegroundPackage = pkg
        return pkg
    }

    override fun appLabelForPackage(packageName: String): String {
        if (packageName.isBlank()) return "Unknown app"
        return runCatching {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
    }

    override fun currentScreenSummaryText(): String {
        val root = rootInActiveWindow ?: return ""
        return collectDescendantLabels(root, maxDepth = 8, maxChars = 600)
    }

    override fun currentMessageRecipient(): String? {
        val pkg = currentForegroundPackage()
        if (pkg !in SafetyDefaults.MESSAGING_AND_EMAIL_PACKAGES) return null
        val root = rootInActiveWindow ?: return null
        return findFirstHeaderRecipient(root)
    }

    override fun currentMessageDraftText(): String? {
        val pkg = currentForegroundPackage()
        if (pkg !in SafetyDefaults.MESSAGING_AND_EMAIL_PACKAGES) return null
        val root = rootInActiveWindow ?: return null
        return findFirstEditableDraft(root)
    }

    private fun findFirstHeaderRecipient(root: AccessibilityNodeInfo): String? {
        val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val topBand = screenHeight / 4
        val rect = Rect()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.add(root to 0)
        while (stack.isNotEmpty()) {
            val (node, depth) = stack.removeFirst()
            if (depth > 8) continue
            val txt = node.text?.toString()?.trim().orEmpty()
            if (txt.isNotEmpty() && !node.isEditable && !node.isPassword) {
                node.getBoundsInScreen(rect)
                val id = node.viewIdResourceName.orEmpty().lowercase(Locale.ROOT)
                val looksLikeContactTitle = id.contains("contact") ||
                    id.contains("title") ||
                    id.contains("recipient") ||
                    id.contains("conversation_name") ||
                    (rect.top in 0..topBand && txt.length in 2..60 && !txt.equals("search", ignoreCase = true))
                if (looksLikeContactTitle) {
                    return txt
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.add(it to depth + 1) }
            }
        }
        return null
    }

    private fun findFirstEditableDraft(root: AccessibilityNodeInfo): String? {
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.add(root to 0)
        while (stack.isNotEmpty()) {
            val (node, depth) = stack.removeFirst()
            if (depth > 12) continue
            if (node.isEditable && !node.isPassword) {
                val txt = node.text?.toString()?.trim().orEmpty()
                val hint = node.hintText?.toString()?.trim().orEmpty()
                if (txt.isNotEmpty() && txt != hint) {
                    return txt.take(300)
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.add(it to depth + 1) }
            }
        }
        return null
    }

    private fun buildConfirmNotice(confirm: SafetyDecision.Confirm): String {
        return if (confirm.voiceApprovalEligible) {
            val readout = com.sarthi.app.safety.ApprovalFingerprint.buildReadoutText(confirm)
            "VOICE_ELIGIBLE|$readout"
        } else {
            "TAP_ONLY|${confirm.appLabel}: ${confirm.actionSummary}"
        }
    }

    override fun readScreenJson(): String {
        val orderedWindows = windows.orEmpty()
            .filter {
                it.root != null && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            }
            .sortedByDescending { windowPriority(it) }

        val rawWindows = mutableListOf<RawScreenWindow>()
        val rawRefsByTag = mutableMapOf<Int, IndexedNodeRef>()
        var nextTag = 0

        if (orderedWindows.isNotEmpty()) {
            for (window in orderedWindows) {
                val root = window.root ?: continue
                val converted = convertNodeWithRefs(root, depth = 0, rawRefsByTag = rawRefsByTag, nextTag = { nextTag++ })
                rawWindows.add(
                    RawScreenWindow(
                        packageName = root.packageName?.toString(),
                        isApplication = window.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                        isFocused = window.isFocused,
                        isActive = window.isActive,
                        root = converted,
                    ),
                )
            }
        } else {
            val fallbackRoot = rootInActiveWindow
            if (fallbackRoot != null) {
                val converted = convertNodeWithRefs(fallbackRoot, depth = 0, rawRefsByTag = rawRefsByTag, nextTag = { nextTag++ })
                rawWindows.add(
                    RawScreenWindow(
                        packageName = fallbackRoot.packageName?.toString(),
                        isApplication = true,
                        isFocused = true,
                        isActive = true,
                        root = converted,
                    ),
                )
            }
        }

        val indexed = screenReader.readIndexed(rawWindows)
        indexedNodes = indexed.refTagById.mapNotNull { (id, tag) ->
            rawRefsByTag[tag]?.let { id to it }
        }.toMap()
        if (indexed.dump.foregroundPackage.isNotBlank()) {
            lastForegroundPackage = indexed.dump.foregroundPackage
        }
        return screenReader.encode(indexed.dump)
    }

    override fun readNotificationsJson(): ActionResult =
        NexTeraNotificationListenerService.readActiveNotificationsJson(this)

    override suspend fun findFilesJson(query: String, fileType: String?): ActionResult {
        if (!com.sarthi.app.files.PhoneFileHelper.hasAnyFileAccess(this)) {
            return ActionResult.Error("File access needed: open NexTera > Tools > Files to grant All files access or pick a folder.")
        }
        val matches = com.sarthi.app.files.PhoneFileHelper.findFiles(this, query, fileType, maxAgeDays = null, limit = 8)
        val payload = kotlinx.serialization.json.buildJsonArray {
            for (m in matches) {
                add(
                    kotlinx.serialization.json.buildJsonObject {
                        put("id", kotlinx.serialization.json.JsonPrimitive(m.id))
                        put("name", kotlinx.serialization.json.JsonPrimitive(m.displayName))
                        put("type", kotlinx.serialization.json.JsonPrimitive(m.extension.uppercase(Locale.ROOT)))
                        put("size", kotlinx.serialization.json.JsonPrimitive(m.formattedSize()))
                    },
                )
            }
        }.toString()
        return ActionResult.Success(
            message = "Found ${matches.size} file(s) matching \"$query\".",
            data = payload,
        )
    }

    override suspend fun performShareFileToApp(
        fileName: String,
        targetPackage: String,
        targetLabel: String,
        fileId: String?,
        text: String?,
    ): ActionResult {
        if (!com.sarthi.app.files.PhoneFileHelper.hasAnyFileAccess(this)) {
            return ActionResult.Error("File access needed: open NexTera > Tools > Files to grant All files access or pick a folder.")
        }
        val entry = com.sarthi.app.files.PhoneFileHelper.findCachedByIdOrName(fileId, fileName)
            ?: com.sarthi.app.files.PhoneFileHelper.findFiles(this, fileName, null, null, limit = 1).firstOrNull()
            ?: return ActionResult.Error("File \"$fileName\" not found.")
        val (ok, msg) = com.sarthi.app.files.PhoneFileHelper.shareFileToApp(
            context = this,
            entry = entry,
            targetPackage = targetPackage,
            targetAppLabel = targetLabel,
            text = text,
        )
        return if (ok) ActionResult.Success(msg) else ActionResult.Error(msg)
    }

    override fun lookupFreshTarget(id: Int): TargetLookupResult {
        val ref = indexedNodes[id]
            ?: return TargetLookupResult.Missing("Target id $id not found. Run read_screen/dump first.")
        val refreshed = ref.node.refresh()
        if (!refreshed) {
            return TargetLookupResult.Missing("Target id $id no longer exists on screen. Read screen again.")
        }
        if (!ref.node.isVisibleToUser) {
            return TargetLookupResult.Missing("Target id $id is no longer visible. Read screen again.")
        }

        val currentPkg = ref.node.packageName?.toString().orEmpty()
        if (ref.expectedPackage.isNotBlank() && currentPkg.isNotBlank() && currentPkg != ref.expectedPackage) {
            return TargetLookupResult.Missing("Target id $id changed apps. Read screen again.")
        }

        val childLabels = if (ref.node.isPassword) "" else collectDescendantLabels(ref.node, maxDepth = 4, maxChars = 300)
        val info = NodeTargetInfo(
            id = id,
            packageName = currentPkg.ifBlank { ref.expectedPackage },
            className = ref.node.className?.toString().orEmpty(),
            text = ref.node.text?.toString(),
            contentDescription = ref.node.contentDescription?.toString(),
            hintText = ref.node.hintText?.toString(),
            viewIdResourceName = ref.node.viewIdResourceName,
            combinedChildLabels = childLabels,
            isPassword = ref.node.isPassword,
            isEditable = ref.node.isEditable,
            isClickable = ref.node.isClickable,
        )
        return TargetLookupResult.Found(info)
    }

    override fun resolveLauncherApp(name: String): ResolvedAppInfo? {
        val query = name.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return null

        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .map { info ->
                ResolvedAppInfo(
                    packageName = info.activityInfo.packageName,
                    label = info.loadLabel(packageManager).toString().trim(),
                )
            }
            .distinctBy { it.packageName }

        // Exact match first, then startsWith, then contains.
        return matches.firstOrNull { it.label.lowercase(Locale.ROOT) == query }
            ?: matches.firstOrNull { it.label.lowercase(Locale.ROOT).startsWith(query) }
            ?: matches.firstOrNull { it.label.lowercase(Locale.ROOT).contains(query) }
    }

    override fun resolveContact(query: String): ContactLookupResult =
        ContactLookup.resolve(this, query)

    override fun performWebSearch(query: String): ActionResult {
        val clean = query.trim()
        if (clean.isEmpty()) return ActionResult.Error("Search query is empty.")
        val url = Uri.parse("https://www.google.com/search?q=${Uri.encode(clean)}")
        val chromeIntent = Intent(Intent.ACTION_VIEW, url).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            startActivity(chromeIntent)
            Log.i(TAG, "Opened Google search in Chrome")
            ActionResult.Success("Opened Google search results in Chrome for \"$clean\"")
        }.getOrElse {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Log.i(TAG, "Opened Google search in default browser")
                ActionResult.Success("Opened Google search results in browser for \"$clean\"")
            }.getOrElse { error ->
                ActionResult.Error("Could not open browser for search: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    override fun performCall(number: String, displayName: String?, speakerphone: Boolean): ActionResult {
        val label = displayName?.takeIf { it.isNotBlank() } ?: number
        val canCallDirectly = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED
        val telUri = Uri.parse("tel:${Uri.encode(number)}")
        val speakerSuffix = if (speakerphone) " on speaker" else ""
        return if (canCallDirectly) {
            runCatching {
                val callIntent = Intent(Intent.ACTION_CALL, telUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .apply {
                        if (speakerphone) {
                            putExtra(android.telecom.TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true)
                        }
                    }
                startActivity(callIntent)
                Log.i(TAG, "Placed call via ACTION_CALL speakerphone=$speakerphone")
                ActionResult.Success("Calling $label$speakerSuffix")
            }.getOrElse { error ->
                ActionResult.Error("Failed to place call: ${error.message ?: error.javaClass.simpleName}")
            }
        } else {
            runCatching {
                val dialIntent = Intent(Intent.ACTION_DIAL, telUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .apply {
                        if (speakerphone) {
                            putExtra(android.telecom.TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true)
                        }
                    }
                startActivity(dialIntent)
                Log.i(TAG, "Opened dialer via ACTION_DIAL (CALL_PHONE not granted) speakerphone=$speakerphone")
                ActionResult.Success("Opened dialer for $label$speakerSuffix. Grant Phone permission in NexTera for direct calling.")
            }.getOrElse { error ->
                ActionResult.Error("Failed to open dialer: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    override suspend fun performScreenshot(): ActionResult {
        val now = System.currentTimeMillis()
        val elapsed = now - lastScreenshotAtMs
        if (elapsed in 0 until SCREENSHOT_MIN_INTERVAL_MS) {
            val waitSec = ((SCREENSHOT_MIN_INTERVAL_MS - elapsed) + 999L) / 1000L
            return ActionResult.Error("Screenshot rate-limited; wait ${waitSec}s and try again.")
        }

        if (::overlayManager.isInitialized) {
            overlayManager.updatePillState("📷 Screenshot", isActive = true)
        }

        return try {
            val base64Jpeg = captureDownscaledJpegInMemory()
            lastScreenshotAtMs = System.currentTimeMillis()
            base64Jpeg
        } finally {
            if (::overlayManager.isInitialized) {
                overlayManager.updatePillState(null, isActive = false)
            }
        }
    }

    /**
     * Captures a single in-memory downscaled JPEG frame for Live screen sharing
     * or the Live `screenshot` tool without flickering the floating bottom bar.
     * Still enforces SafetyGate (blocks banking/UPI/password-manager apps) and rate limiting.
     */
    suspend fun captureScreenFrameForLive(): ActionResult {
        if (!::safetyGate.isInitialized) {
            return ActionResult.Error("AccessibilityService is not initialized.")
        }
        val fgPkg = currentForegroundPackage()
        val fgLabel = appLabelForPackage(fgPkg)
        val decision = safetyGate.evaluate(
            AgentAction.Screenshot,
            SafetyContext(
                foregroundPackage = fgPkg,
                foregroundAppLabel = fgLabel,
                screenSummaryText = "",
            ),
        )
        if (decision is SafetyDecision.Block) {
            return ActionResult.Blocked(decision.reason)
        }
        if (decision is SafetyDecision.Confirm) {
            return ActionResult.Blocked(decision.reason)
        }
        if (hasVisiblePasswordField(rootInActiveWindow)) {
            return ActionResult.Blocked("Screen capture paused: password field visible on screen.")
        }

        val now = System.currentTimeMillis()
        val elapsed = now - lastScreenshotAtMs
        if (elapsed in 0 until SCREENSHOT_MIN_INTERVAL_MS) {
            val waitSec = ((SCREENSHOT_MIN_INTERVAL_MS - elapsed) + 999L) / 1000L
            return ActionResult.Error("Screenshot rate-limited; wait ${waitSec}s and try again.")
        }

        val result = captureDownscaledJpegInMemory()
        lastScreenshotAtMs = System.currentTimeMillis()
        return result
    }

    private suspend fun captureDownscaledJpegInMemory(): ActionResult = suspendCancellableCoroutine { cont ->
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshotResult: ScreenshotResult) {
                    val hardwareBuffer = screenshotResult.hardwareBuffer
                    var rawBitmap: Bitmap? = null
                    var scaledBitmap: Bitmap? = null
                    try {
                        rawBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, screenshotResult.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                        if (rawBitmap == null) {
                            if (cont.isActive) cont.resume(ActionResult.Error("Failed to decode screenshot bitmap."))
                            return
                        }
                        val maxSide = maxOf(rawBitmap.width, rawBitmap.height)
                        scaledBitmap = if (maxSide > MAX_SCREENSHOT_DIMENSION) {
                            val ratio = MAX_SCREENSHOT_DIMENSION.toFloat() / maxSide.toFloat()
                            Bitmap.createScaledBitmap(
                                rawBitmap,
                                (rawBitmap.width * ratio).toInt().coerceAtLeast(1),
                                (rawBitmap.height * ratio).toInt().coerceAtLeast(1),
                                true,
                            )
                        } else {
                            rawBitmap
                        }
                        val out = ByteArrayOutputStream()
                        scaledBitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out)
                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        Log.i(TAG, "Screenshot captured in-memory (${b64.length} b64 chars)")
                        if (cont.isActive) {
                            cont.resume(ActionResult.Success("Screenshot captured", data = b64))
                        }
                    } catch (e: Exception) {
                        if (cont.isActive) {
                            cont.resume(ActionResult.Error("Screenshot processing error: ${e.javaClass.simpleName}"))
                        }
                    } finally {
                        if (scaledBitmap !== rawBitmap) scaledBitmap?.recycle()
                        rawBitmap?.recycle()
                        hardwareBuffer.close()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val message = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                            "Cannot take screenshot: this screen is protected (FLAG_SECURE)."
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                            "Screenshot rate-limited by Android. Wait a moment and try again."
                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                            "Screenshot unavailable: Accessibility permission required."
                        else -> "Screenshot failed (error code $errorCode)."
                    }
                    Log.w(TAG, "takeScreenshot failed: code=$errorCode")
                    if (cont.isActive) cont.resume(ActionResult.Error(message))
                }
            },
        )
    }

    override suspend fun performHighlight(id: Int, label: String?): ActionResult {
        val ref = indexedNodes[id] ?: return ActionResult.Error("Target id $id not found.")
        if (!ref.node.refresh()) {
            return ActionResult.Error("Target id $id no longer exists on screen.")
        }
        val rect = Rect()
        ref.node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            return ActionResult.Error("Target #$id has invalid bounds.")
        }
        if (::overlayManager.isInitialized) {
            overlayManager.showHighlight(rect, label)
        }
        return ActionResult.Success("Highlighted #$id${label?.let { " ($it)" }.orEmpty()}")
    }

    override suspend fun performTap(id: Int): ActionResult {
        val ref = indexedNodes[id]
            ?: return ActionResult.Error("Target id $id not found.")
        if (!ref.node.refresh()) {
            return ActionResult.Error("Target id $id no longer exists on screen.")
        }

        val targetBounds = Rect()
        ref.node.getBoundsInScreen(targetBounds)
        if (::overlayManager.isInitialized && targetBounds.width() > 0 && targetBounds.height() > 0) {
            overlayManager.avoidBounds(targetBounds)
        }

        // Try ACTION_CLICK on target or clickable parent first.
        var cursor: AccessibilityNodeInfo? = ref.node
        var hops = 0
        while (cursor != null && hops < 5) {
            if (cursor.isClickable && cursor.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return ActionResult.Success("Tapped #$id")
            }
            cursor = cursor.parent
            hops++
        }

        // Fallback: dispatch tap gesture at center of bounds.
        val rect = Rect()
        ref.node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            return ActionResult.Error("Target #$id has invalid bounds for gesture tap.")
        }
        val ok = dispatchStroke(
            rect.exactCenterX(),
            rect.exactCenterY(),
            rect.exactCenterX(),
            rect.exactCenterY(),
            durationMs = 60L,
        )
        return if (ok) {
            ActionResult.Success("Tapped #$id via gesture")
        } else {
            ActionResult.Error("Gesture tap failed on #$id")
        }
    }

    override suspend fun performLongPress(id: Int): ActionResult {
        val ref = indexedNodes[id]
            ?: return ActionResult.Error("Target id $id not found.")
        if (!ref.node.refresh()) {
            return ActionResult.Error("Target id $id no longer exists on screen.")
        }

        var cursor: AccessibilityNodeInfo? = ref.node
        var hops = 0
        while (cursor != null && hops < 5) {
            if (cursor.isLongClickable && cursor.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                return ActionResult.Success("Long-pressed #$id")
            }
            cursor = cursor.parent
            hops++
        }

        val rect = Rect()
        ref.node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            return ActionResult.Error("Target #$id has invalid bounds for long-press.")
        }
        val ok = dispatchStroke(
            rect.exactCenterX(),
            rect.exactCenterY(),
            rect.exactCenterX(),
            rect.exactCenterY(),
            durationMs = 650L,
        )
        return if (ok) {
            ActionResult.Success("Long-pressed #$id via gesture")
        } else {
            ActionResult.Error("Gesture long-press failed on #$id")
        }
    }

    override suspend fun performTypeText(id: Int, text: String): ActionResult {
        val ref = indexedNodes[id]
            ?: return ActionResult.Error("Target id $id not found.")
        if (!ref.node.refresh()) {
            return ActionResult.Error("Target id $id no longer exists on screen.")
        }

        var target: AccessibilityNodeInfo? = ref.node
        if (target != null && !target.isEditable) {
            // Some search bars wrap an EditText inside a clickable container.
            target = findEditableDescendant(target) ?: target
        }
        if (target == null) {
            return ActionResult.Error("Target id $id is not editable.")
        }

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            lastTypedNodeId = id
            val msg = if (text.isEmpty()) {
                "Cleared text in #$id"
            } else {
                "Typed text into #$id (${text.length} chars)"
            }
            return ActionResult.Success(msg)
        }
        return ActionResult.Error("ACTION_SET_TEXT failed on #$id")
    }

    override suspend fun performPressEnter(): ActionResult {
        val root = rootInActiveWindow
        val focused = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = focused?.takeIf { it.isEditable }
            ?: lastTypedNodeId?.let { indexedNodes[it]?.node }?.takeIf { it.refresh() }?.let { node ->
                if (node.isEditable) node else findEditableDescendant(node)
            }
            ?: root?.let(::findEditableDescendant)
            ?: return ActionResult.Error("No editable input field found to press Enter.")

        val ok = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return if (ok) {
            ActionResult.Success("Pressed Enter")
        } else {
            ActionResult.Error("ACTION_IME_ENTER failed on focused input.")
        }
    }

    override suspend fun performScroll(id: Int, direction: ScrollDirection): ActionResult {
        val ref = indexedNodes[id]
            ?: return ActionResult.Error("Target id $id not found.")
        if (!ref.node.refresh()) {
            return ActionResult.Error("Target id $id no longer exists on screen.")
        }

        val actionId = when (direction) {
            ScrollDirection.DOWN, ScrollDirection.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            ScrollDirection.UP, ScrollDirection.LEFT -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }

        var cursor: AccessibilityNodeInfo? = ref.node
        var hops = 0
        while (cursor != null && hops < 5) {
            if (cursor.isScrollable && cursor.performAction(actionId)) {
                return ActionResult.Success("Scrolled #$id ${direction.name.lowercase()}")
            }
            cursor = cursor.parent
            hops++
        }

        val rect = Rect()
        ref.node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            return ActionResult.Error("Target #$id has invalid bounds for scroll gesture.")
        }

        val cx = rect.exactCenterX()
        val cy = rect.exactCenterY()
        val dx = rect.width() * 0.35f
        val dy = rect.height() * 0.35f
        val (x1, y1, x2, y2) = when (direction) {
            ScrollDirection.DOWN -> listOf(cx, cy + dy, cx, cy - dy)
            ScrollDirection.UP -> listOf(cx, cy - dy, cx, cy + dy)
            ScrollDirection.RIGHT -> listOf(cx + dx, cy, cx - dx, cy)
            ScrollDirection.LEFT -> listOf(cx - dx, cy, cx + dx, cy)
        }
        val ok = dispatchStroke(x1, y1, x2, y2, durationMs = 300L)
        return if (ok) {
            ActionResult.Success("Scrolled #$id ${direction.name.lowercase()} via gesture")
        } else {
            ActionResult.Error("Scroll failed on #$id")
        }
    }

    override suspend fun performSwipe(x1: Int, y1: Int, x2: Int, y2: Int): ActionResult {
        val ok = dispatchStroke(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), durationMs = 300L)
        return if (ok) {
            ActionResult.Success("Swiped ($x1,$y1) -> ($x2,$y2)")
        } else {
            ActionResult.Error("Swipe gesture failed")
        }
    }

    override fun performGlobalBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    override fun performGlobalHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    override fun performGlobalRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    override fun performGlobalNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    override fun launchApp(packageName: String, label: String): ActionResult {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return ActionResult.Error("No launch intent for $label ($packageName).")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            startActivity(launchIntent)
            ActionResult.Success("Opened $label")
        }.getOrElse { error ->
            ActionResult.Error("Failed to open $label: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    override fun launchSettings(page: String): ActionResult {
        val action = when (page.trim().lowercase(Locale.ROOT)) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "dark", "night", "dark_theme", "dark_mode" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "sounds", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "power" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "apps", "applications" -> Settings.ACTION_APPLICATION_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "security" -> Settings.ACTION_SECURITY_SETTINGS
            "privacy" -> Settings.ACTION_PRIVACY_SETTINGS
            "notifications" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "network", "wireless", "internet" -> Settings.ACTION_WIRELESS_SETTINGS
            "mobile", "data", "cellular" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "airplane", "aeroplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot", "tether", "tethering" -> Settings.ACTION_WIRELESS_SETTINGS
            "date", "time" -> Settings.ACTION_DATE_SETTINGS
            "language", "locale" -> Settings.ACTION_LOCALE_SETTINGS
            "keyboard", "input" -> Settings.ACTION_INPUT_METHOD_SETTINGS
            "about", "device" -> Settings.ACTION_DEVICE_INFO_SETTINGS
            "developer", "dev" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "cast" -> Settings.ACTION_CAST_SETTINGS
            "accounts", "sync" -> Settings.ACTION_SYNC_SETTINGS
            "vpn" -> Settings.ACTION_VPN_SETTINGS
            "dnd", "do_not_disturb" -> Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            startActivity(intent)
            ActionResult.Success("Opened Settings ($page)")
        }.getOrElse {
            // Fallback to main Settings if a device lacks a specific page (e.g. NFC).
            runCatching {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ActionResult.Success("Specific \"$page\" page unavailable on this device; opened Settings home.")
            }.getOrElse { error ->
                ActionResult.Error("Failed to open Settings ($page): ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    // ---- Helpers ----

    private suspend fun dispatchStroke(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
    ): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
                .build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    private fun convertNodeWithRefs(
        node: AccessibilityNodeInfo,
        depth: Int,
        rawRefsByTag: MutableMap<Int, IndexedNodeRef>,
        nextTag: () -> Int,
    ): RawScreenNode {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val bounds = ScreenBounds(rect.left, rect.top, rect.right, rect.bottom)

        val tag = nextTag()
        rawRefsByTag[tag] = IndexedNodeRef(
            node = node,
            expectedPackage = node.packageName?.toString().orEmpty(),
            expectedClassName = node.className?.toString().orEmpty(),
            expectedBounds = Rect(rect),
        )

        val children = if (depth < MAX_TREE_DEPTH) {
            buildList {
                for (i in 0 until node.childCount) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    add(convertNodeWithRefs(child, depth + 1, rawRefsByTag, nextTag))
                }
            }
        } else {
            emptyList()
        }

        return RawScreenNode(
            className = node.className?.toString().orEmpty(),
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            bounds = bounds,
            isVisible = node.isVisibleToUser,
            isClickable = node.isClickable,
            isEditable = node.isEditable,
            isScrollable = node.isScrollable,
            isPassword = node.isPassword,
            children = children,
            refTag = tag,
            hintText = runCatching { node.hintText?.toString() }.getOrNull(),
            isChecked = runCatching { node.isChecked }.getOrDefault(false),
        )
    }

    private fun hasVisiblePasswordField(root: AccessibilityNodeInfo?, maxDepth: Int = 10): Boolean {
        if (root == null) return false
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to 0)
        while (stack.isNotEmpty()) {
            val (current, depth) = stack.removeLast()
            val visible = runCatching { current.isVisibleToUser }.getOrDefault(false)
            if (visible && runCatching { current.isPassword }.getOrDefault(false)) {
                return true
            }
            if (depth < maxDepth) {
                val count = runCatching { current.childCount }.getOrDefault(0)
                for (i in count - 1 downTo 0) {
                    val child = runCatching { current.getChild(i) }.getOrNull() ?: continue
                    stack.addLast(child to depth + 1)
                }
            }
        }
        return false
    }

    private fun collectDescendantLabels(node: AccessibilityNodeInfo, maxDepth: Int, maxChars: Int): String {
        val builder = StringBuilder()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(node to 0)
        while (stack.isNotEmpty() && builder.length < maxChars) {
            val (current, depth) = stack.removeLast()
            if (current.isPassword) continue
            val text = current.text?.toString()?.trim().orEmpty()
            val desc = current.contentDescription?.toString()?.trim().orEmpty()
            if (text.isNotEmpty() && builder.length < maxChars) {
                if (builder.isNotEmpty()) builder.append(' ')
                builder.append(text)
            }
            if (desc.isNotEmpty() && desc != text && builder.length < maxChars) {
                if (builder.isNotEmpty()) builder.append(' ')
                builder.append(desc)
            }
            if (depth < maxDepth) {
                for (i in current.childCount - 1 downTo 0) {
                    val child = current.getChild(i) ?: continue
                    stack.addLast(child to depth + 1)
                }
            }
        }
        return builder.toString().take(maxChars)
    }

    private fun findEditableDescendant(root: AccessibilityNodeInfo, maxDepth: Int = 6): AccessibilityNodeInfo? {
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to 0)
        while (stack.isNotEmpty()) {
            val (current, depth) = stack.removeLast()
            if (current.isEditable && current.isVisibleToUser) return current
            if (depth < maxDepth) {
                for (i in current.childCount - 1 downTo 0) {
                    val child = current.getChild(i) ?: continue
                    stack.addLast(child to depth + 1)
                }
            }
        }
        return null
    }

    private fun windowPriority(window: AccessibilityWindowInfo): Int {
        var score = 0
        if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) score += 4
        if (window.isActive) score += 2
        if (window.isFocused) score += 1
        return score
    }

    companion object {
        private const val TAG = "Sarthi"
        private const val MAX_TREE_DEPTH = 40
        private const val SCREENSHOT_MIN_INTERVAL_MS = 1_100L
        private const val MAX_SCREENSHOT_DIMENSION = 1024
        private const val SCREENSHOT_JPEG_QUALITY = 70

        @Volatile
        private var instance: SarthiAccessibilityService? = null

        @Volatile
        private var pendingOverlayCallbacks: OverlayControlCallbacks? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _pendingConfirmNotice = MutableStateFlow<String?>(null)
        val pendingConfirmNotice: StateFlow<String?> = _pendingConfirmNotice.asStateFlow()

        fun dumpScreenJson(): String? = instance?.captureScreenJson()

        fun triggerKillSwitch() {
            instance?.killSwitch?.triggerStop()
        }

        fun setLiveVoiceActive(active: Boolean) {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.setLiveVoiceActive(active)
                }
            }
        }

        fun markVoiceApprovalReadoutFinished(): Boolean =
            instance?.let { it::overlayManager.isInitialized && it.overlayManager.markActiveReadoutFinished() } ?: false

        fun isVoiceApprovalReadoutActive(): Boolean =
            instance?.let { it::overlayManager.isInitialized && it.overlayManager.isVoiceApprovalReadoutActive() } ?: false

        fun isVoiceApprovalReadoutStillPlaying(): Boolean =
            instance?.let { it::overlayManager.isInitialized && it.overlayManager.isVoiceApprovalReadoutStillPlaying() } ?: false

        fun hasActiveVoiceApproval(): Boolean =
            instance?.let { it::overlayManager.isInitialized && it.overlayManager.hasActiveVoiceApproval() } ?: false

        fun submitVoiceApprovalTranscript(
            transcript: String,
            isSpeakerPlaying: Boolean,
        ) {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.submitLiveMicTranscriptForApproval(transcript, isSpeakerPlaying)
                }
            }
        }

        fun setOverlayControlCallbacks(callbacks: OverlayControlCallbacks) {
            pendingOverlayCallbacks = callbacks
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.setControlCallbacks(callbacks)
                }
            }
        }

        fun updateVoiceAudioLevel(level: Float) {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.updateVoiceAudioLevel(level)
                }
            }
        }

        fun updateVoiceVisualState(state: NexTeraVisualState) {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.updateVisualState(state)
                }
            }
        }

        fun showFilesModeInBubble(query: String, matches: List<FileIndexEntry>) {
            val service = instance ?: return
            if (!service::overlayManager.isInitialized) return
            service.overlayManager.showFilesMode(query, matches)
        }

        fun updateVoiceBottomBar(
            visible: Boolean,
            isScreenSharing: Boolean,
            isMuted: Boolean,
            statusText: String?,
            captionText: String? = null,
            isAnimating: Boolean = visible && (!isMuted || isScreenSharing),
        ) {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.updateVoiceBottomBar(
                        visible = visible,
                        isScreenSharing = isScreenSharing,
                        isMuted = isMuted,
                        statusText = statusText,
                        captionText = captionText,
                        isAnimating = isAnimating,
                    )
                }
            }
        }

        suspend fun captureScreenFrameForLive(): ActionResult {
            val service = instance
                ?: return ActionResult.Error("AccessibilityService is not connected. Enable NexTera in Accessibility settings.")
            return service.captureScreenFrameForLive()
        }

        fun showGeneratedImageBubble(imageFile: java.io.File, prompt: String) {
            val service = instance ?: return
            if (!service::overlayManager.isInitialized) return
            service.overlayManager.showGeneratedImageBubble(imageFile, prompt)
        }

        fun showSearchResultBubble(
            query: String,
            answer: String,
            sources: List<GroundedSource>,
        ) {
            showResultCardBubble(
                card = ResultCardParser.fromGroundedSearch(query, answer, sources),
                fullSearchQuery = query,
            )
        }

        fun showResultCardBubble(
            card: ResultCard,
            fullSearchQuery: String? = null,
        ) {
            val service = instance ?: return
            if (!service::overlayManager.isInitialized) return
            service.overlayManager.showResultCardBubble(
                card = card,
                onCopy = { text ->
                    val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("NexTera Result", text))
                },
                onShare = { text ->
                    runCatching {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        val chooser = Intent.createChooser(sendIntent, "Share NexTera result")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        service.startActivity(chooser)
                    }
                },
                onOpenUrl = { url ->
                    if (url.startsWith("https://") || url.startsWith("http://")) {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            service.startActivity(intent)
                        }
                    }
                },
                onOpenFullSearch = fullSearchQuery?.takeIf { it.isNotBlank() }?.let { q ->
                    { service.performWebSearch(q) }
                },
            )
        }

        /**
         * Waits for an accessibility window/content event after an action instead of a fixed blind sleep.
         */
        suspend fun awaitScreenSettle(
            maxWaitMs: Long = 450L,
            minQuietMs: Long = 80L,
        ) {
            val service = instance ?: run {
                delay(minQuietMs)
                return
            }
            val startMark = service.lastScreenEventAtMs.value
            val sawEvent = withTimeoutOrNull(maxWaitMs) {
                service.lastScreenEventAtMs.first { it > startMark }
                true
            } ?: false
            if (sawEvent) {
                delay(minQuietMs)
            }
        }

        fun updateOverlayPill(statusText: String?, isActive: Boolean) {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.updatePillState(statusText, isActive)
                }
            }
        }

        fun getKillSwitchController(): KillSwitchController? = instance?.killSwitch

        fun clearUserTouchFlag() {
            instance?.userTouchedSinceLastCheck = false
            instance?.screenOffFlag = false
        }

        fun consumeUserTouchFlag(): Boolean {
            val svc = instance ?: return false
            val touched = svc.userTouchedSinceLastCheck || svc.screenOffFlag
            svc.userTouchedSinceLastCheck = false
            svc.screenOffFlag = false
            return touched
        }

        fun currentForegroundPackageName(): String = instance?.currentForegroundPackage().orEmpty()

        fun hasVisiblePasswordFieldNow(): Boolean {
            val svc = instance ?: return false
            return svc.hasVisiblePasswordField(svc.rootInActiveWindow)
        }

        fun refreshOverlayNotification() {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.showKillSwitch()
                }
            }
        }

        suspend fun requestTapOnlyConfirmation(confirm: SafetyDecision.Confirm): Boolean {
            val service = instance ?: return false
            if (!service::overlayManager.isInitialized) return false
            return service.overlayManager.requestConfirmationToken(
                confirm.copy(voiceApprovalEligible = false),
            ) != null
        }

        fun resolveContactForLive(query: String): com.sarthi.app.access.ContactLookupResult =
            instance?.resolveContact(query)
                ?: com.sarthi.app.access.ContactLookupResult.PermissionMissing("AccessibilityService is not connected.")

        /**
         * Requests explicit user approval for a message (SMS / Notification Quick Reply)
         * using the exact same SafetyOverlayManager card and single-use token validation.
         */
        fun notifyUserTurnStarted() {
            instance?.let {
                if (it::overlayManager.isInitialized) it.overlayManager.notifyUserTurnStarted()
            }
        }

        fun markApprovalCompleted(fingerprint: String) {
            instance?.let {
                if (it::overlayManager.isInitialized) it.overlayManager.markApprovalCompleted(fingerprint)
            }
        }

        fun markApprovalCancelled(fingerprint: String) {
            instance?.let {
                if (it::overlayManager.isInitialized) it.overlayManager.markApprovalCancelled(fingerprint)
            }
        }

        suspend fun requestMessageApproval(
            confirm: SafetyDecision.Confirm,
        ): Boolean {
            val service = instance ?: return false
            if (!service::overlayManager.isInitialized) return false
            _pendingConfirmNotice.value = service.buildConfirmNotice(confirm)
            return try {
                val token = service.overlayManager.requestConfirmationToken(confirm)
                val ok = token != null && service.overlayManager.validateApprovalToken(token, confirm.fingerprint)
                if (!ok) {
                    service.overlayManager.markApprovalCancelled(confirm.fingerprint)
                }
                ok
            } finally {
                _pendingConfirmNotice.value = null
            }
        }

        fun readCurrentScreenJson(): String? = instance?.readScreenJson()

        suspend fun executeAction(action: AgentAction): ActionResult {
            val service = instance
                ?: return ActionResult.Error("AccessibilityService is not connected. Enable NexTera in Accessibility settings.")
            return service.runAction(action)
        }

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context, SarthiAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabled.split(':').any { entry ->
                val component = ComponentName.unflattenFromString(entry)
                component == expected
            }
        }
    }
}
