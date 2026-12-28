package com.sarthi.app.formfill

import android.content.Context
import android.util.Log
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.profile.LocalProfileStore
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.ScrollDirection
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Executes "fill this form" strictly on-device:
 * - Reads all visible fields at once, matches locally to LocalProfile + opt-in FormAnswerStore.
 * - Never sends profile values to any AI model.
 * - Fills confident empty fields, verifies each entry, scrolls across multi-page forms.
 * - Highlights and asks ONE short question for missing/unsure/overwrite/gov-ID fields.
 * - NEVER presses Submit, Apply, Pay, or Enter!
 */
object FormFillRunner {
    private const val TAG = "Sarthi"
    private const val MAX_PAGES = 6
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun run(context: Context): FormFillSummary {
        val startMs = System.currentTimeMillis()
        val profile = LocalProfileStore.create(context).load()
        val answers = FormAnswerStore.create(context).loadAll()

        val filled = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val attached = mutableListOf<String>()
        var pendingQuestion: String? = null
        var pendingField: FormField? = null
        var pendingLimits = AttachmentLimits()
        var pagesScanned = 0
        var lastScreenHash = 0

        for (page in 0 until MAX_PAGES) {
            val screenJson = SarthiAccessibilityService.readCurrentScreenJson()
                ?: return FormFillSummary(
                    skipped = listOf("Accessibility Service not connected"),
                    elapsedMs = System.currentTimeMillis() - startMs,
                    pagesScanned = pagesScanned.coerceAtLeast(1),
                )
            val hash = screenJson.hashCode()
            if (page > 0 && hash == lastScreenHash) break
            lastScreenHash = hash
            pagesScanned++

            val fields = FormFieldAnalyzer.extractFieldsFromScreenJson(screenJson)
            val matches = FormFieldAnalyzer.matchLocally(fields, profile, answers)
            var scrollableId: Int? = null

            for (m in matches) {
                val f = m.field
                when (f.safetyClass) {
                    FieldSafetyClass.BLOCKED_SECRET -> {
                        skipped.add("${f.label} (secret blocked)")
                        continue
                    }
                    FieldSafetyClass.GOV_ID_ASK_EACH_TIME -> {
                        skipped.add("${f.label} (gov ID — ask each time, never stored)")
                        if (pendingQuestion == null) {
                            SarthiAccessibilityService.executeAction(AgentAction.Highlight(f.nodeId, f.label))
                            pendingQuestion = "What is your ${f.label}? (I will not save it.)"
                            pendingField = f
                        }
                        continue
                    }
                    FieldSafetyClass.CONSENT_LEAVE_TO_USER -> {
                        skipped.add("${f.label} (consent left to you)")
                        continue
                    }
                    FieldSafetyClass.SUBMIT_FORBIDDEN -> {
                        skipped.add("${f.label} (never auto-submitted)")
                        continue
                    }
                    FieldSafetyClass.NORMAL -> Unit
                }

                if (f.type == FormFieldType.BUTTON) continue
                if (f.type == FormFieldType.FILE) {
                    skipped.add("${f.label} (file attachment — name document to confirm & attach)")
                    if (pendingQuestion == null) {
                        SarthiAccessibilityService.executeAction(AgentAction.Highlight(f.nodeId, f.label))
                        pendingQuestion = "Which file should I attach for \"${f.label}\"?"
                        pendingField = f
                        pendingLimits = FormFieldAnalyzer.parseAttachmentLimits(screenJson)
                    }
                    continue
                }

                // Never overwrite an already-filled field without asking first.
                if (f.currentValue.isNotBlank()) {
                    skipped.add("${f.label} (already filled)")
                    continue
                }

                val value = m.matchedValue
                if (value.isNullOrBlank() || m.confidence < 0.85f) {
                    skipped.add("${f.label} (missing)")
                    if (pendingQuestion == null) {
                        SarthiAccessibilityService.executeAction(AgentAction.Highlight(f.nodeId, f.label))
                        pendingQuestion = "What should I enter for \"${f.label}\"?"
                        pendingField = f
                    }
                    continue
                }

                // Enter value strictly through SafetyGate / ActionExecutor (NEVER PressEnter!).
                val enterRes = SarthiAccessibilityService.executeAction(AgentAction.TypeText(f.nodeId, value))
                if (enterRes is ActionResult.Success) {
                    delay(180L)
                    val verifyScreen = SarthiAccessibilityService.readCurrentScreenJson().orEmpty()
                    val verifiedField = FormFieldAnalyzer.extractFieldsFromScreenJson(verifyScreen)
                        .firstOrNull { it.nodeId == f.nodeId || it.label.equals(f.label, ignoreCase = true) }
                    val actual = verifiedField?.currentValue.orEmpty()
                    if (FormFieldAnalyzer.verifyEnteredValue(f.type, value, actual)) {
                        filled.add("${f.label} (verified)")
                    } else {
                        filled.add("${f.label} (entered — please double-check)")
                    }
                } else {
                    skipped.add("${f.label} (entry failed)")
                }
            }

            if (pendingQuestion != null) break
            // Scroll to continue multi-page / long form.
            scrollableId = findFirstScrollableId(screenJson) ?: break
            SarthiAccessibilityService.executeAction(AgentAction.Scroll(scrollableId, ScrollDirection.DOWN))
            delay(350L)
        }

        val elapsed = System.currentTimeMillis() - startMs
        Log.i(
            TAG,
            "TIMING form_fill pages=$pagesScanned filled=${filled.size} skipped=${skipped.size} elapsed=${elapsed}ms ai_calls=0",
        )
        return FormFillSummary(
            filled = filled,
            skipped = skipped,
            attached = attached,
            pendingQuestion = pendingQuestion,
            pendingField = pendingField,
            pendingAttachmentLimits = pendingLimits,
            elapsedMs = elapsed,
            pagesScanned = pagesScanned,
            aiLabelCallsUsed = 0,
        )
    }

    /**
     * Enters a single user-supplied answer after re-checking safety rules.
     * NEVER presses Enter or taps Submit/Apply/Pay.
     * NEVER logs the entered value.
     */
    suspend fun fillSingleField(
        nodeId: Int,
        label: String,
        type: FormFieldType,
        value: String,
    ): Pair<Boolean, String> {
        val safety = FormFieldAnalyzer.classifySafety(label, isPasswordFlag = false, type = type)
        when (safety) {
            FieldSafetyClass.BLOCKED_SECRET -> return false to "Blocked: I never fill passwords, OTPs, PINs, CVV, or card numbers."
            FieldSafetyClass.CONSENT_LEAVE_TO_USER -> return false to "Skipped: consent and declaration checkboxes are left to you."
            FieldSafetyClass.SUBMIT_FORBIDDEN -> return false to "Blocked: NexTera never presses Submit, Apply, Pay, or Enter."
            FieldSafetyClass.GOV_ID_ASK_EACH_TIME, FieldSafetyClass.NORMAL -> Unit
        }
        val enterRes = SarthiAccessibilityService.executeAction(AgentAction.TypeText(nodeId, value))
        if (enterRes !is ActionResult.Success) {
            return false to "Could not enter \"$label\" on the current screen."
        }
        delay(180L)
        val verifyScreen = SarthiAccessibilityService.readCurrentScreenJson().orEmpty()
        val verifiedField = FormFieldAnalyzer.extractFieldsFromScreenJson(verifyScreen)
            .firstOrNull { it.nodeId == nodeId || it.label.equals(label, ignoreCase = true) }
        val actual = verifiedField?.currentValue.orEmpty()
        val verified = FormFieldAnalyzer.verifyEnteredValue(type, value, actual)
        val savedNote = if (safety == FieldSafetyClass.GOV_ID_ASK_EACH_TIME) " (not saved)" else ""
        return true to if (verified) {
            "Entered \"$label\" and verified$savedNote."
        } else {
            "Entered \"$label\"$savedNote — please double-check the field."
        }
    }

    private fun findFirstScrollableId(screenJson: String): Int? = runCatching {
        val nodes = json.parseToJsonElement(screenJson)
            .let { it as JsonObject }["nodes"]
            ?.let { it as JsonArray } ?: return null
        nodes.firstOrNull { el ->
            (el as JsonObject)["scrollable"]
                ?.let { it as JsonPrimitive }
                ?.content == "true"
        }?.let { (it as JsonObject)["id"] }
            ?.let { (it as JsonPrimitive).content.toIntOrNull() }
    }.getOrNull()
}
