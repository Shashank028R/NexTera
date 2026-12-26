package com.sarthi.app.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.KillSwitchController
import com.sarthi.app.safety.NodeTargetInfo
import com.sarthi.app.safety.SafetyGate
import com.sarthi.app.safety.SafetyOverlayManager
import com.sarthi.app.safety.ScrollDirection
import com.sarthi.app.safety.SharedPreferencesBlockedPackagesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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
    private var ignoreUserTouchUntilMs: Long = 0L

    @Volatile
    private var userTouchedSinceLastCheck: Boolean = false

    @Volatile
    private var screenOffFlag: Boolean = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                screenOffFlag = true
                Log.i(TAG, "ACTION_SCREEN_OFF detected; flagging task pause")
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        blockedPackagesStore = SharedPreferencesBlockedPackagesStore.create(this)
        safetyGate = SafetyGate(blockedPackagesStore)
        overlayManager = SafetyOverlayManager(this, killSwitch)
        actionExecutor = ActionExecutor(
            backend = this,
            safetyGate = safetyGate,
            killSwitch = killSwitch,
            confirmationHandler = { confirm ->
                _pendingConfirmNotice.value = "${confirm.appLabel}: ${confirm.actionSummary}"
                try {
                    overlayManager.requestConfirmation(
                        appLabel = confirm.appLabel,
                        actionSummary = confirm.actionSummary,
                        reason = confirm.reason,
                    )
                } finally {
                    _pendingConfirmNotice.value = null
                }
            },
            logEvent = { message -> Log.i(TAG, message) },
        )

        overlayManager.showKillSwitch()
        runCatching {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        }
        instance = this
        _isConnected.value = true
        Log.i(TAG, "AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand reads only; never log screen content or typed text.
        val type = event?.eventType ?: return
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

    override suspend fun performTap(id: Int): ActionResult {
        val ref = indexedNodes[id]
            ?: return ActionResult.Error("Target id $id not found.")
        if (!ref.node.refresh()) {
            return ActionResult.Error("Target id $id no longer exists on screen.")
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
            return ActionResult.Success("Typed text into #$id (${text.length} chars)")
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
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "sounds" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "apps", "applications" -> Settings.ACTION_APPLICATION_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "security" -> Settings.ACTION_SECURITY_SETTINGS
            "privacy" -> Settings.ACTION_PRIVACY_SETTINGS
            "notifications" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "network", "wireless" -> Settings.ACTION_WIRELESS_SETTINGS
            "date" -> Settings.ACTION_DATE_SETTINGS
            "language" -> Settings.ACTION_LOCALE_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            startActivity(intent)
            ActionResult.Success("Opened Settings ($page)")
        }.getOrElse { error ->
            ActionResult.Error("Failed to open Settings ($page): ${error.message ?: error.javaClass.simpleName}")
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
                    val child = node.getChild(i) ?: continue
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
        )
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

        @Volatile
        private var instance: SarthiAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _pendingConfirmNotice = MutableStateFlow<String?>(null)
        val pendingConfirmNotice: StateFlow<String?> = _pendingConfirmNotice.asStateFlow()

        fun dumpScreenJson(): String? = instance?.captureScreenJson()

        fun triggerKillSwitch() {
            instance?.killSwitch?.triggerStop()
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

        fun refreshOverlayNotification() {
            instance?.let { service ->
                if (service::overlayManager.isInitialized) {
                    service.overlayManager.showKillSwitch()
                }
            }
        }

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
