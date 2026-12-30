package com.sarthi.app.access

import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.ApprovalFingerprint
import com.sarthi.app.safety.ApprovalKind
import com.sarthi.app.safety.ApprovalToken
import com.sarthi.app.safety.KillSwitchController
import com.sarthi.app.safety.NodeTargetInfo
import com.sarthi.app.safety.SafetyContext
import com.sarthi.app.safety.SafetyDecision
import com.sarthi.app.safety.SafetyGate
import com.sarthi.app.safety.ScrollDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Result of resolving a target node before acting (freshness re-checked).
 */
sealed class TargetLookupResult {
    data class Found(val info: NodeTargetInfo) : TargetLookupResult()
    data class Missing(val error: String) : TargetLookupResult()
}

data class ResolvedAppInfo(
    val packageName: String,
    val label: String,
)

/**
 * Platform-independent backend implemented by SarthiAccessibilityService
 * (and faked in JVM unit tests).
 */
interface ActionBackend {
    fun currentForegroundPackage(): String
    fun appLabelForPackage(packageName: String): String
    fun currentScreenSummaryText(): String
    fun currentMessageRecipient(): String? = null
    fun currentMessageDraftText(): String? = null
    fun readScreenJson(): String
    fun readNotificationsJson(): ActionResult = ActionResult.Error("Notification reading not supported.")
    suspend fun findFilesJson(query: String, fileType: String? = null): ActionResult =
        ActionResult.Error("File search not supported.")
    suspend fun performShareFileToApp(
        fileName: String,
        targetPackage: String,
        targetLabel: String,
        fileId: String? = null,
        text: String? = null,
    ): ActionResult = ActionResult.Error("File sharing not supported.")
    fun lookupFreshTarget(id: Int): TargetLookupResult
    fun resolveLauncherApp(name: String): ResolvedAppInfo?
    fun resolveContact(query: String): ContactLookupResult =
        ContactLookupResult.PermissionMissing("Contact lookup not supported.")

    suspend fun performScreenshot(): ActionResult = ActionResult.Error("Screenshot not supported.")
    suspend fun performHighlight(id: Int, label: String?): ActionResult = ActionResult.Error("Highlight not supported.")
    fun performCall(number: String, displayName: String?, speakerphone: Boolean = false): ActionResult =
        ActionResult.Error("Calling not supported.")
    fun performWebSearch(query: String): ActionResult =
        ActionResult.Error("Web search not supported.")
    suspend fun performTap(id: Int): ActionResult
    suspend fun performLongPress(id: Int): ActionResult
    suspend fun performTypeText(id: Int, text: String): ActionResult
    suspend fun performPressEnter(): ActionResult
    suspend fun performScroll(id: Int, direction: ScrollDirection): ActionResult
    suspend fun performSwipe(x1: Int, y1: Int, x2: Int, y2: Int): ActionResult
    fun performGlobalBack(): Boolean
    fun performGlobalHome(): Boolean
    fun performGlobalRecents(): Boolean
    fun performGlobalNotifications(): Boolean
    fun launchApp(packageName: String, label: String): ActionResult
    fun launchSettings(page: String): ActionResult
}

/**
 * Executes every tool from architecture.md (except screenshot).
 * Every action strictly passes through SafetyGate and respects KillSwitchController.
 */
class ActionExecutor(
    private val backend: ActionBackend,
    private val safetyGate: SafetyGate,
    private val killSwitch: KillSwitchController,
    private val confirmationHandler: suspend (SafetyDecision.Confirm) -> Boolean,
    private val confirmTokenHandler: (suspend (SafetyDecision.Confirm) -> ApprovalToken?)? = null,
    private val tokenValidator: ((ApprovalToken?, String) -> Boolean)? = null,
    private val onApprovalCompleted: (String) -> Unit = {},
    private val onApprovalCancelled: (String) -> Unit = {},
    private val logEvent: (String) -> Unit = {},
) {
    suspend fun execute(action: AgentAction): ActionResult {
        val startGeneration = killSwitch.currentGeneration()

        // Wait respects cancellation cleanly.
        if (action is AgentAction.Wait) {
            val clamped = action.ms.coerceIn(0L, MAX_WAIT_MS)
            return try {
                delay(clamped)
                if (killSwitch.isCancelledSince(startGeneration)) {
                    ActionResult.Cancelled("Stopped by kill switch.")
                } else {
                    ActionResult.Success("Waited ${clamped}ms")
                }
            } catch (_: CancellationException) {
                ActionResult.Cancelled("Stopped by kill switch.")
            }
        }

        if (action is AgentAction.ReadScreen) {
            val data = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                backend.readScreenJson()
            }
            return ActionResult.Success("Screen read", data = data)
        }
        if (action is AgentAction.AskUser) {
            return ActionResult.Success(action.question)
        }
        if (action is AgentAction.Done) {
            return ActionResult.Success(action.summary)
        }

        val fgPkg = backend.currentForegroundPackage()
        val fgLabel = backend.appLabelForPackage(fgPkg)

        // Re-check node target freshness BEFORE SafetyGate and BEFORE acting.
        val targetInfo = when (action) {
            is AgentAction.Highlight -> lookupOrError(action.id)
            is AgentAction.Tap -> lookupOrError(action.id)
            is AgentAction.LongPress -> lookupOrError(action.id)
            is AgentAction.TypeText -> lookupOrError(action.id)
            is AgentAction.Scroll -> lookupOrError(action.id)
            else -> null
        }
        if (targetInfo is Pair<*, *>) {
            @Suppress("UNCHECKED_CAST")
            val err = (targetInfo as Pair<NodeTargetInfo?, ActionResult.Error?>).second
            if (err != null) return err
        }
        @Suppress("UNCHECKED_CAST")
        val resolvedTarget = (targetInfo as? Pair<NodeTargetInfo?, ActionResult.Error?>)?.first

        val resolvedApp = when (action) {
            is AgentAction.OpenApp -> backend.resolveLauncherApp(action.name)
                ?: return ActionResult.Error("App \"${action.name}\" not found.")
            is AgentAction.ShareFileToApp -> backend.resolveLauncherApp(action.appName)
                ?: return ActionResult.Error("App \"${action.appName}\" not found.")
            else -> null
        }

        val resolvedCall = if (action is AgentAction.CallContact) {
            when (val lookup = backend.resolveContact(action.target)) {
                is ContactLookupResult.Found -> lookup.contact
                is ContactLookupResult.PermissionMissing -> return ActionResult.Error(lookup.message)
                is ContactLookupResult.NotFound ->
                    return ActionResult.Error("No contact found matching \"${lookup.query}\".")
                is ContactLookupResult.Ambiguous -> {
                    val options = lookup.candidates.joinToString(", ") {
                        if (!it.name.isNullOrBlank()) "${it.name} (${it.number})" else it.number
                    }
                    return ActionResult.Error(
                        "Multiple contacts match \"${action.target}\": $options. Ask the user which one to call.",
                    )
                }
            }
        } else {
            null
        }

        val callLabel = resolvedCall?.let {
            if (!it.name.isNullOrBlank()) "${it.name} (${it.number})" else it.number
        }
        val initialMessageRecipient = backend.currentMessageRecipient()
        val initialMessageDraft = backend.currentMessageDraftText()

        val safetyContext = SafetyContext(
            foregroundPackage = fgPkg,
            foregroundAppLabel = fgLabel,
            targetNode = resolvedTarget,
            resolvedAppPackage = resolvedApp?.packageName,
            resolvedAppLabel = resolvedApp?.label,
            resolvedCallLabel = callLabel,
            resolvedCallNumber = resolvedCall?.number,
            messageRecipient = initialMessageRecipient,
            messageDraftText = initialMessageDraft,
            screenSummaryText = backend.currentScreenSummaryText(),
        )

        var approvedFingerprintToFinalize: String? = null
        when (val decision = safetyGate.evaluate(action, safetyContext)) {
            is SafetyDecision.Block -> {
                logEvent("Action BLOCKED: ${action.javaClass.simpleName}")
                return ActionResult.Blocked(decision.reason)
            }

            is SafetyDecision.Confirm -> {
                logEvent("Action CONFIRM requested: ${action.javaClass.simpleName} voiceEligible=${decision.voiceApprovalEligible}")
                val approvedToken: ApprovalToken?
                val approved: Boolean
                if (confirmTokenHandler != null) {
                    approvedToken = try {
                        confirmTokenHandler.invoke(decision)
                    } catch (_: CancellationException) {
                        return ActionResult.Cancelled("Stopped by kill switch.")
                    }
                    approved = approvedToken != null
                } else {
                    approvedToken = null
                    approved = try {
                        confirmationHandler(decision)
                    } catch (_: CancellationException) {
                        return ActionResult.Cancelled("Stopped by kill switch.")
                    }
                }
                if (killSwitch.isCancelledSince(startGeneration)) {
                    return ActionResult.Cancelled("Stopped by kill switch.")
                }
                if (!approved) {
                    logEvent("Action DENIED: ${action.javaClass.simpleName}")
                    return ActionResult.Denied("User denied or timed out: ${decision.actionSummary}")
                }
                // Re-verify target still exists after user confirmed (UI may have changed during readout/wait).
                if (resolvedTarget != null) {
                    val recheck = backend.lookupFreshTarget(resolvedTarget.id)
                    if (recheck is TargetLookupResult.Missing) {
                        return ActionResult.Error(recheck.error)
                    }
                }
                // Phase 17: Verify single-use approval token & exact fingerprint (recipient/number/text unchanged).
                if (decision.approvalKind == ApprovalKind.MESSAGE || decision.approvalKind == ApprovalKind.CALL || decision.approvalKind == ApprovalKind.SIGN_IN) {
                    val freshFingerprint = if (decision.approvalKind == ApprovalKind.SIGN_IN) {
                        val targetNode = resolvedTarget
                        val freshSignIn = com.sarthi.app.safety.SignInPolicy.inspect(
                            targetLabel = targetNode?.safetyLabelText().orEmpty(),
                            appLabel = backend.appLabelForPackage(backend.currentForegroundPackage()),
                            screenText = backend.currentScreenSummaryText(),
                        )
                        val freshSite = buildString {
                            append(freshSignIn.siteOrAppName.ifBlank { backend.appLabelForPackage(backend.currentForegroundPackage()) })
                            if (!freshSignIn.domain.isNullOrBlank() && !freshSignIn.siteOrAppName.contains(freshSignIn.domain, ignoreCase = true)) {
                                append(" (").append(freshSignIn.domain).append(")")
                            }
                        }
                        ApprovalFingerprint.compute(
                            kind = ApprovalKind.SIGN_IN,
                            packageName = backend.currentForegroundPackage(),
                            recipient = freshSignIn.accountEmail,
                            appOrNumber = freshSite,
                            messageText = if (freshSignIn.hasExtraScopes) freshSignIn.extraScopes.joinToString(", ") else "basic_profile",
                        )
                    } else if (action is AgentAction.ShareFileToApp) {
                        val freshTargetPkg = resolvedApp?.packageName?.trim()
                        val freshTargetLabel = resolvedApp?.label?.takeIf { it.isNotBlank() } ?: action.appName
                        val captionNote = action.text?.trim()?.takeIf { it.isNotEmpty() }?.let { "\nPrompt: $it" }.orEmpty()
                        val msgSummary = "File: ${action.fileName}$captionNote"
                        ApprovalFingerprint.compute(
                            kind = ApprovalKind.MESSAGE,
                            packageName = freshTargetPkg ?: freshTargetLabel.lowercase(Locale.ROOT),
                            recipient = freshTargetLabel,
                            appOrNumber = freshTargetLabel,
                            messageText = msgSummary,
                            actionSummary = decision.actionSummary,
                        )
                    } else {
                        val freshRecipient = if (decision.approvalKind == ApprovalKind.CALL) {
                            callLabel ?: backend.currentMessageRecipient()
                        } else {
                            backend.currentMessageRecipient()
                        }
                        val freshAppOrNumber = if (decision.approvalKind == ApprovalKind.CALL) {
                            resolvedCall?.number ?: decision.appOrNumber
                        } else {
                            backend.appLabelForPackage(backend.currentForegroundPackage())
                        }
                        val freshDraft = if (decision.approvalKind == ApprovalKind.MESSAGE) {
                            backend.currentMessageDraftText()
                        } else {
                            null
                        }
                        ApprovalFingerprint.compute(
                            kind = decision.approvalKind,
                            packageName = if (decision.approvalKind == ApprovalKind.CALL && action is AgentAction.CallContact) {
                                "phone"
                            } else {
                                backend.currentForegroundPackage()
                            },
                            recipient = freshRecipient,
                            appOrNumber = freshAppOrNumber,
                            messageText = freshDraft,
                            actionSummary = decision.actionSummary,
                        )
                    }
                    if (decision.fingerprint.isNotBlank() && freshFingerprint != decision.fingerprint) {
                        logEvent("Action DENIED: fingerprint mismatch after approval")
                        return ActionResult.Denied("Recipient, number, or message text changed after approval — please re-approve.")
                    }
                    if (tokenValidator != null && !tokenValidator.invoke(approvedToken, freshFingerprint)) {
                        onApprovalCancelled(decision.fingerprint)
                        logEvent("Action DENIED: approval token invalid, expired, or already used")
                        return ActionResult.Denied("Approval token expired, already used, or details changed — please re-approve.")
                    }
                    approvedFingerprintToFinalize = decision.fingerprint
                }
            }

            SafetyDecision.Allow -> Unit
        }

        if (killSwitch.isCancelledSince(startGeneration)) {
            approvedFingerprintToFinalize?.let(onApprovalCancelled)
            return ActionResult.Cancelled("Stopped by kill switch.")
        }

        val dispatched = dispatch(action, resolvedApp, resolvedCall)
        if (approvedFingerprintToFinalize != null) {
            if (dispatched is ActionResult.Success) {
                onApprovalCompleted(approvedFingerprintToFinalize)
            } else {
                onApprovalCancelled(approvedFingerprintToFinalize)
            }
        }
        return dispatched
    }

    private fun lookupOrError(id: Int): Pair<NodeTargetInfo?, ActionResult.Error?> {
        return when (val lookup = backend.lookupFreshTarget(id)) {
            is TargetLookupResult.Found -> lookup.info to null
            is TargetLookupResult.Missing -> null to ActionResult.Error(lookup.error)
        }
    }

    private suspend fun dispatch(
        action: AgentAction,
        resolvedApp: ResolvedAppInfo?,
        resolvedCall: ResolvedContact?,
    ): ActionResult {
        return when (action) {
            AgentAction.ReadNotifications -> backend.readNotificationsJson()
            is AgentAction.FindFiles -> backend.findFilesJson(action.query, action.fileType)
            is AgentAction.ShareFileToApp -> {
                val app = resolvedApp ?: return ActionResult.Error("App \"${action.appName}\" not found.")
                backend.performShareFileToApp(
                    fileName = action.fileName,
                    targetPackage = app.packageName,
                    targetLabel = app.label,
                    fileId = action.fileId,
                    text = action.text,
                )
            }
            AgentAction.Screenshot -> backend.performScreenshot()
            is AgentAction.Highlight -> backend.performHighlight(action.id, action.label)
            is AgentAction.Tap -> backend.performTap(action.id)
            is AgentAction.LongPress -> backend.performLongPress(action.id)
            is AgentAction.TypeText -> backend.performTypeText(action.id, action.text)
            AgentAction.PressEnter -> backend.performPressEnter()
            is AgentAction.Scroll -> backend.performScroll(action.id, action.direction)
            is AgentAction.Swipe -> backend.performSwipe(action.x1, action.y1, action.x2, action.y2)
            AgentAction.Back -> if (backend.performGlobalBack()) {
                ActionResult.Success("Navigated back")
            } else {
                ActionResult.Error("Global back failed")
            }

            AgentAction.Home -> if (backend.performGlobalHome()) {
                ActionResult.Success("Went home")
            } else {
                ActionResult.Error("Global home failed")
            }

            AgentAction.Recents -> if (backend.performGlobalRecents()) {
                ActionResult.Success("Opened recents")
            } else {
                ActionResult.Error("Global recents failed")
            }

            AgentAction.Notifications -> if (backend.performGlobalNotifications()) {
                ActionResult.Success("Opened notifications")
            } else {
                ActionResult.Error("Global notifications failed")
            }

            is AgentAction.OpenApp -> {
                val app = resolvedApp ?: return ActionResult.Error("App \"${action.name}\" not found.")
                backend.launchApp(app.packageName, app.label)
            }

            is AgentAction.OpenSettings -> backend.launchSettings(action.page)
            is AgentAction.WebSearch -> backend.performWebSearch(action.query)
            is AgentAction.CallContact -> {
                val contact = resolvedCall
                    ?: return ActionResult.Error("Could not resolve contact \"${action.target}\".")
                backend.performCall(contact.number, contact.name, action.speakerphone)
            }
            AgentAction.ReadScreen, is AgentAction.Wait, is AgentAction.AskUser, is AgentAction.Done ->
                ActionResult.Error("Unsupported dispatch path")
        }
    }

    companion object {
        const val MAX_WAIT_MS = 10_000L
    }
}
