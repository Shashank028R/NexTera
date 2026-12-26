package com.sarthi.app.access

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SarthiAccessibilityService : AccessibilityService() {

    private val screenReader = ScreenReader()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        Log.i(TAG, "AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Phase 1 performs on-demand reads only; no background event logging.
    }

    override fun onInterrupt() {
        Log.i(TAG, "AccessibilityService interrupted")
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        Log.i(TAG, "AccessibilityService destroyed")
        super.onDestroy()
    }

    fun captureScreenJson(): String {
        val rawWindows = collectWindows()
        return screenReader.readJson(rawWindows)
    }

    private fun collectWindows(): List<RawScreenWindow> {
        val result = mutableListOf<RawScreenWindow>()
        val activeWindows = windows.orEmpty()

        for (window in activeWindows) {
            val root = window.root ?: continue
            result.add(
                RawScreenWindow(
                    packageName = root.packageName?.toString(),
                    isApplication = window.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                    isFocused = window.isFocused,
                    isActive = window.isActive,
                    root = convertNode(root, depth = 0),
                ),
            )
        }

        if (result.isEmpty()) {
            val fallbackRoot = rootInActiveWindow
            if (fallbackRoot != null) {
                result.add(
                    RawScreenWindow(
                        packageName = fallbackRoot.packageName?.toString(),
                        isApplication = true,
                        isFocused = true,
                        isActive = true,
                        root = convertNode(fallbackRoot, depth = 0),
                    ),
                )
            }
        }

        return result
    }

    private fun convertNode(node: AccessibilityNodeInfo, depth: Int): RawScreenNode {
        val rect = Rect()
        node.getBoundsInScreen(rect)

        val children = if (depth < MAX_TREE_DEPTH) {
            buildList {
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    add(convertNode(child, depth + 1))
                }
            }
        } else {
            emptyList()
        }

        return RawScreenNode(
            className = node.className?.toString().orEmpty(),
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            bounds = ScreenBounds(rect.left, rect.top, rect.right, rect.bottom),
            isVisible = node.isVisibleToUser,
            isClickable = node.isClickable,
            isEditable = node.isEditable,
            isScrollable = node.isScrollable,
            isPassword = node.isPassword,
            children = children,
        )
    }

    companion object {
        private const val TAG = "Sarthi"
        private const val MAX_TREE_DEPTH = 40

        @Volatile
        private var instance: SarthiAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun dumpScreenJson(): String? = instance?.captureScreenJson()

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
