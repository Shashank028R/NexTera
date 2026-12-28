package com.sarthi.app.formfill

import java.util.Locale

enum class FormFieldType {
    TEXT,
    EMAIL,
    PHONE,
    DATE,
    DROPDOWN,
    RADIO,
    CHECKBOX,
    FILE,
    BUTTON,
}

enum class FieldSafetyClass {
    NORMAL,
    BLOCKED_SECRET,          // Passwords, OTP, PIN, CVV, card numbers -> NEVER fill
    GOV_ID_ASK_EACH_TIME,    // Aadhaar, PAN, Passport, SSN, DL -> ask each time, NEVER store
    CONSENT_LEAVE_TO_USER,   // Terms, consent, declaration checkboxes -> leave to user
    SUBMIT_FORBIDDEN,        // Submit, Apply, Pay, Register -> NEVER tap (nor Enter)
}

data class FormField(
    val nodeId: Int,
    val label: String,
    val type: FormFieldType,
    val currentValue: String,
    val safetyClass: FieldSafetyClass,
    val isPasswordFlag: Boolean = false,
    val className: String = "",
)

data class FormMatchResult(
    val field: FormField,
    val matchedValue: String?,
    val source: String, // "local_profile", "saved_answer", or "none"
    val confidence: Float, // 0f..1f
)

data class FormFillSummary(
    val filled: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val attached: List<String> = emptyList(),
    val pendingQuestion: String? = null,
    val pendingField: FormField? = null,
    val pendingAttachmentLimits: AttachmentLimits = AttachmentLimits(),
    val elapsedMs: Long = 0L,
    val pagesScanned: Int = 1,
    val aiLabelCallsUsed: Int = 0,
) {
    fun formatForUser(): String = buildString {
        appendLine("Form fill summary (${pagesScanned} page(s), ${elapsedMs}ms):")
        if (filled.isNotEmpty()) appendLine("• Filled (${filled.size}): ${filled.joinToString("; ")}")
        else appendLine("• Filled: none")
        if (attached.isNotEmpty()) appendLine("• Attached (${attached.size}): ${attached.joinToString("; ")}")
        if (skipped.isNotEmpty()) appendLine("• Skipped (${skipped.size}): ${skipped.joinToString("; ")}")
        if (!pendingQuestion.isNullOrBlank()) appendLine("• Needs input: $pendingQuestion")
        append("Please review all fields before tapping Submit/Apply yourself. NexTera never presses Submit, Apply, Pay, or Enter on forms.")
    }.trimEnd()
}

data class AttachmentLimits(
    val allowedExtensions: Set<String> = emptySet(), // empty = any common doc/image
    val maxBytes: Long = Long.MAX_VALUE,
)

sealed class AttachmentCheckResult {
    data object Valid : AttachmentCheckResult()
    data class Invalid(val reason: String) : AttachmentCheckResult()
}

object FormFillTrigger {
    private val START_REGEX = Regex(
        """^(?:please\s+)?fill\s+(?:this|the)\s+form[.!?।]*$""",
        RegexOption.IGNORE_CASE,
    )

    fun isStartCommand(input: String): Boolean {
        val clean = input.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
        return START_REGEX.matches(clean)
    }
}
