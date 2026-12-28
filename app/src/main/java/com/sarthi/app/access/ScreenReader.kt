package com.sarthi.app.access

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class ScreenBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val isValid: Boolean
        get() = right > left && bottom > top

    fun toList(): List<Int> = listOf(left, top, right, bottom)
}

data class RawScreenNode(
    val className: String,
    val text: String?,
    val contentDescription: String?,
    val bounds: ScreenBounds,
    val isVisible: Boolean,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isPassword: Boolean,
    val children: List<RawScreenNode> = emptyList(),
    val refTag: Int = -1,
    val hintText: String? = null,
    val isChecked: Boolean = false,
)

data class IndexedScreenDump(
    val dump: ScreenDump,
    val refTagById: Map<Int, Int>,
)

data class RawScreenWindow(
    val packageName: String?,
    val isApplication: Boolean,
    val isFocused: Boolean,
    val isActive: Boolean,
    val root: RawScreenNode?,
)

@Serializable
data class ScreenNode(
    val id: Int,
    @SerialName("class")
    val className: String,
    val text: String? = null,
    val desc: String? = null,
    val hint: String? = null,
    val bounds: List<Int>,
    val clickable: Boolean? = null,
    val editable: Boolean? = null,
    val scrollable: Boolean? = null,
    val password: Boolean? = null,
    val checked: Boolean? = null,
)

@Serializable
data class ScreenDump(
    @SerialName("package")
    val foregroundPackage: String = "",
    val nodes: List<ScreenNode> = emptyList(),
    val truncated: Boolean? = null,
)

class ScreenReader(
    private val maxNodes: Int = DEFAULT_MAX_NODES,
    private val maxJsonChars: Int = DEFAULT_MAX_JSON_CHARS,
) {
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        encodeDefaults = false
        explicitNulls = false
    }

    fun read(windows: List<RawScreenWindow>): ScreenDump = readIndexed(windows).dump

    /**
     * Reads all interactive windows, rebuilds sequential node IDs (starting at 1),
     * filters to visible useful nodes, redacts password values, and enforces size caps.
     * Returns both the compact dump and a guaranteed-aligned map of nodeId -> refTag.
     */
    fun readIndexed(windows: List<RawScreenWindow>): IndexedScreenDump {
        val foregroundPkg = resolveForegroundPackage(windows)
        val orderedWindows = windows
            .filter { it.root != null }
            .sortedByDescending { windowPriority(it) }

        val collected = mutableListOf<ScreenNode>()
        val refMap = linkedMapOf<Int, Int>()
        var nextId = 1
        var truncated = false

        for (window in orderedWindows) {
            if (truncated) break
            val root = window.root ?: continue
            val stack = ArrayDeque<RawScreenNode>()
            stack.addLast(root)

            while (stack.isNotEmpty()) {
                val raw = stack.removeLast()
                // Push children in reverse so traversal is natural top-to-bottom order.
                for (i in raw.children.lastIndex downTo 0) {
                    stack.addLast(raw.children[i])
                }

                if (!isUsefulVisibleNode(raw)) continue

                if (collected.size >= maxNodes) {
                    truncated = true
                    break
                }

                val node = toScreenNode(id = nextId, raw = raw)
                val tentativeDump = ScreenDump(
                    foregroundPackage = foregroundPkg,
                    nodes = collected + node,
                    truncated = true,
                )
                if (encode(tentativeDump).length > maxJsonChars) {
                    truncated = true
                    break
                }

                collected.add(node)
                if (raw.refTag >= 0) {
                    refMap[nextId] = raw.refTag
                }
                nextId++
            }
        }

        val finalDump = ScreenDump(
            foregroundPackage = foregroundPkg,
            nodes = collected,
            truncated = if (truncated) true else null,
        )

        // Final safety check in case foreground package alone made a tiny cap overflow.
        if (encode(finalDump).length > maxJsonChars && collected.isNotEmpty()) {
            val trimmed = collected.toMutableList()
            while (trimmed.isNotEmpty()) {
                val removed = trimmed.removeAt(trimmed.lastIndex)
                refMap.remove(removed.id)
                val candidate = ScreenDump(
                    foregroundPackage = foregroundPkg,
                    nodes = trimmed,
                    truncated = true,
                )
                if (encode(candidate).length <= maxJsonChars) {
                    return IndexedScreenDump(candidate, refMap)
                }
            }
            return IndexedScreenDump(
                ScreenDump(foregroundPackage = foregroundPkg, nodes = emptyList(), truncated = true),
                emptyMap(),
            )
        }

        return IndexedScreenDump(finalDump, refMap)
    }

    fun readJson(windows: List<RawScreenWindow>): String = encode(read(windows))

    fun encode(dump: ScreenDump): String = json.encodeToString(dump)

    private fun resolveForegroundPackage(windows: List<RawScreenWindow>): String {
        val focusedApp = windows.firstOrNull { it.isApplication && (it.isFocused || it.isActive) && !it.packageName.isNullOrBlank() }
        if (focusedApp != null) return focusedApp.packageName.orEmpty()

        val anyApp = windows.firstOrNull { it.isApplication && !it.packageName.isNullOrBlank() }
        if (anyApp != null) return anyApp.packageName.orEmpty()

        return windows.firstOrNull { !it.packageName.isNullOrBlank() }?.packageName.orEmpty()
    }

    private fun windowPriority(window: RawScreenWindow): Int {
        var score = 0
        if (window.isApplication) score += 4
        if (window.isActive) score += 2
        if (window.isFocused) score += 1
        return score
    }

    private fun isUsefulVisibleNode(node: RawScreenNode): Boolean {
        if (!node.isVisible || !node.bounds.isValid) return false
        val hasText = !node.text.isNullOrBlank()
        val hasDesc = !node.contentDescription.isNullOrBlank()
        val hasHint = !node.hintText.isNullOrBlank()
        return hasText || hasDesc || hasHint || node.isClickable || node.isEditable || node.isScrollable || node.isPassword || node.isChecked
    }

    private fun toScreenNode(id: Int, raw: RawScreenNode): ScreenNode {
        val shortClass = raw.className.substringAfterLast('.').ifBlank { "View" }
        val sanitizedText: String?
        val sanitizedDesc: String?
        val sanitizedHint: String?
        val passwordFlag: Boolean?
        val checkedFlag: Boolean?

        if (raw.isPassword) {
            // Never output password field values or leak them via contentDescription.
            sanitizedText = REDACTED_PASSWORD
            val rawDesc = raw.contentDescription?.trim()
            val rawText = raw.text?.trim()
            sanitizedDesc = rawDesc?.takeIf { it.isNotEmpty() && it != rawText }?.let(::trimNodeText)
            sanitizedHint = raw.hintText?.trim()?.takeIf { it.isNotEmpty() && it != rawText }?.let(::trimNodeText)
            passwordFlag = true
            checkedFlag = null
        } else {
            val cleanText = raw.text?.trim()?.takeIf { it.isNotEmpty() }?.let(::trimNodeText)
            val cleanDesc = raw.contentDescription?.trim()?.takeIf { it.isNotEmpty() }?.let(::trimNodeText)
                ?.takeIf { it != cleanText }
            val cleanHint = raw.hintText?.trim()?.takeIf { it.isNotEmpty() }?.let(::trimNodeText)
                ?.takeIf { it != cleanText && it != cleanDesc }
            sanitizedText = cleanText
            sanitizedDesc = cleanDesc
            sanitizedHint = cleanHint
            passwordFlag = null
            checkedFlag = if (raw.isChecked) true else null
        }

        return ScreenNode(
            id = id,
            className = shortClass,
            text = sanitizedText,
            desc = sanitizedDesc,
            hint = sanitizedHint,
            bounds = raw.bounds.toList(),
            clickable = if (raw.isClickable) true else null,
            editable = if (raw.isEditable) true else null,
            scrollable = if (raw.isScrollable) true else null,
            password = passwordFlag,
            checked = checkedFlag,
        )
    }

    private fun trimNodeText(value: String): String =
        if (value.length > MAX_NODE_TEXT_CHARS) value.take(MAX_NODE_TEXT_CHARS) + "…" else value

    companion object {
        const val REDACTED_PASSWORD = "[REDACTED]"
        const val DEFAULT_MAX_NODES = 120
        const val DEFAULT_MAX_JSON_CHARS = 6_000
        const val MAX_NODE_TEXT_CHARS = 180
    }
}
