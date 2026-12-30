package com.sarthi.app.safety

enum class ScrollDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT;

    companion object {
        fun parse(raw: String): ScrollDirection? = when (raw.trim().lowercase()) {
            "up" -> UP
            "down" -> DOWN
            "left" -> LEFT
            "right" -> RIGHT
            else -> null
        }
    }
}

sealed class AgentAction {
    data object ReadScreen : AgentAction()
    data object ReadNotifications : AgentAction()
    data object Screenshot : AgentAction()
    data class Highlight(val id: Int, val label: String? = null) : AgentAction()
    data class Tap(val id: Int) : AgentAction()
    data class LongPress(val id: Int) : AgentAction()
    data class TypeText(val id: Int, val text: String) : AgentAction()
    data object PressEnter : AgentAction()
    data class Scroll(val id: Int, val direction: ScrollDirection) : AgentAction()
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : AgentAction()
    data object Back : AgentAction()
    data object Home : AgentAction()
    data object Recents : AgentAction()
    data object Notifications : AgentAction()
    data class OpenApp(val name: String) : AgentAction()
    data class OpenSettings(val page: String) : AgentAction()
    data class WebSearch(val query: String) : AgentAction()
    data class CallContact(val target: String, val speakerphone: Boolean = false) : AgentAction()
    data class FindFiles(val query: String, val fileType: String? = null) : AgentAction()
    data class ShareFileToApp(
        val fileName: String,
        val appName: String,
        val fileId: String? = null,
        val text: String? = null,
    ) : AgentAction()
    data class Wait(val ms: Long) : AgentAction()
    data class AskUser(val question: String) : AgentAction()
    data class Done(val summary: String) : AgentAction()

    fun describeForUser(): String = when (this) {
        ReadScreen -> "Read screen"
        ReadNotifications -> "Read active notifications"
        Screenshot -> "Capture screen image"
        is Highlight -> "Highlight item #$id${label?.let { " ($it)" }.orEmpty()}"
        is Tap -> "Tap item #$id"
        is LongPress -> "Long-press item #$id"
        is TypeText -> "Type text into item #$id (${text.length} chars)"
        PressEnter -> "Press Enter"
        is Scroll -> "Scroll item #$id ${direction.name.lowercase()}"
        is Swipe -> "Swipe from ($x1,$y1) to ($x2,$y2)"
        Back -> "Navigate Back"
        Home -> "Go Home"
        Recents -> "Open Recents"
        Notifications -> "Open Notifications"
        is OpenApp -> "Open app \"$name\""
        is OpenSettings -> "Open Settings ($page)"
        is WebSearch -> "Search web for \"$query\""
        is CallContact -> if (speakerphone) "Call \"$target\" on speaker" else "Call \"$target\""
        is FindFiles -> "Search files for \"$query\""
        is ShareFileToApp -> "Share \"$fileName\" to $appName"
        is Wait -> "Wait ${ms}ms"
        is AskUser -> "Ask user"
        is Done -> "Finish task"
    }
}

data class NodeTargetInfo(
    val id: Int,
    val packageName: String,
    val className: String,
    val text: String?,
    val contentDescription: String?,
    val hintText: String? = null,
    val viewIdResourceName: String? = null,
    val combinedChildLabels: String = "",
    val isPassword: Boolean = false,
    val isEditable: Boolean = false,
    val isClickable: Boolean = false,
) {
    val hasVisibleLabel: Boolean
        get() = !text.isNullOrBlank() ||
            !contentDescription.isNullOrBlank() ||
            !hintText.isNullOrBlank() ||
            combinedChildLabels.isNotBlank()

    /**
     * All non-password labels associated with this node (used for safety keyword matching).
     */
    fun safetyLabelText(): String = buildList {
        if (!isPassword) {
            text?.takeIf { it.isNotBlank() }?.let(::add)
        }
        contentDescription?.takeIf { it.isNotBlank() }?.let(::add)
        hintText?.takeIf { it.isNotBlank() }?.let(::add)
        if (combinedChildLabels.isNotBlank()) add(combinedChildLabels)
    }.joinToString(" ")

    /**
     * Display label for the confirmation card (never includes raw password values).
     */
    fun displayLabel(): String {
        if (isPassword) return "[password field]"
        return text?.trim()?.takeIf { it.isNotEmpty() }
            ?: contentDescription?.trim()?.takeIf { it.isNotEmpty() }
            ?: combinedChildLabels.trim().takeIf { it.isNotEmpty() }
            ?: hintText?.trim()?.takeIf { it.isNotEmpty() }
            ?: className.substringAfterLast('.').ifBlank { "button" }
    }
}

enum class ApprovalKind {
    CALL,
    MESSAGE,
    SIGN_IN,
    OTHER,
}

data class SafetyContext(
    val foregroundPackage: String,
    val foregroundAppLabel: String,
    val targetNode: NodeTargetInfo? = null,
    val resolvedAppPackage: String? = null,
    val resolvedAppLabel: String? = null,
    val resolvedCallLabel: String? = null,
    val resolvedCallNumber: String? = null,
    val messageRecipient: String? = null,
    val messageDraftText: String? = null,
    val screenSummaryText: String = "",
)

sealed class SafetyDecision {
    data object Allow : SafetyDecision()
    data class Confirm(
        val reason: String,
        val appLabel: String,
        val actionSummary: String,
        val voiceApprovalEligible: Boolean = false,
        val approvalKind: ApprovalKind = ApprovalKind.OTHER,
        val recipient: String? = null,
        val appOrNumber: String? = null,
        val messageText: String? = null,
        val fingerprint: String = "",
    ) : SafetyDecision()

    data class Block(val reason: String) : SafetyDecision()
}

sealed class ActionResult {
    data class Success(val message: String, val data: String? = null) : ActionResult()
    data class Blocked(val reason: String) : ActionResult()
    data class Denied(val reason: String) : ActionResult()
    data class Cancelled(val reason: String) : ActionResult()
    data class Error(val message: String) : ActionResult()
}
