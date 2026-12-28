package com.sarthi.app.formfill

import com.sarthi.app.profile.LocalProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Pure, unit-testable form analyzer:
 * - Reads all visible fields at once with label, type, current value, and safety class.
 * - Matches locally to `LocalProfile` + opt-in `FormAnswerStore` FIRST.
 * - `buildLabelOnlyAiPrompt` NEVER includes profile values, saved answers, or typed values.
 * - Verifies values after entry (text, dropdowns, dates, radio buttons).
 * - Blocks secrets, asks each time for gov IDs, leaves consent checkboxes alone, never submits.
 */
object FormFieldAnalyzer {

    private val json = Json { ignoreUnknownKeys = true }

    private val SECRET_REGEX = Regex(
        """\b(password|passcode|passwd|pwd|otp|one[\s-]?time[\s-]?(?:password|code|pin)|mpin|pin|cvv|cvc|card[\s-]?number|credit[\s-]?card|debit[\s-]?card|expiry|routing|bank[\s-]?account|iban|swift)\b|पासवर्ड|ओटीपी|पिन""",
        RegexOption.IGNORE_CASE,
    )

    private val GOV_ID_REGEX = Regex(
        """\b(aadhaar|aadhar|pan\s*(?:card|no|number)?|passport|ssn|social\s+security|driving\s+licen[cs]e|voter\s*id|national\s+id|tax\s+id|ein|tin)\b|आधार|पैन""",
        RegexOption.IGNORE_CASE,
    )

    private val CONSENT_REGEX = Regex(
        """\b(agree|consent|declare|declaration|certify|terms\s+(?:and\s+conditions|of\s+service)|privacy\s+policy|i\s+accept|i\s+confirm|acknowledge|undertake)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SUBMIT_REGEX = Regex(
        """\b(submit|apply|pay|pay\s+now|checkout|place\s+order|buy\s+now|register\s+now|confirm\s+and\s+pay|send\s+application|final\s+submit)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun classifySafety(label: String, isPasswordFlag: Boolean, type: FormFieldType = FormFieldType.TEXT): FieldSafetyClass {
        if (isPasswordFlag) return FieldSafetyClass.BLOCKED_SECRET
        val clean = label.trim()
        if (SECRET_REGEX.containsMatchIn(clean)) return FieldSafetyClass.BLOCKED_SECRET
        if (GOV_ID_REGEX.containsMatchIn(clean)) return FieldSafetyClass.GOV_ID_ASK_EACH_TIME
        if (type == FormFieldType.BUTTON && SUBMIT_REGEX.containsMatchIn(clean)) return FieldSafetyClass.SUBMIT_FORBIDDEN
        if ((type == FormFieldType.CHECKBOX || type == FormFieldType.RADIO) && CONSENT_REGEX.containsMatchIn(clean)) {
            return FieldSafetyClass.CONSENT_LEAVE_TO_USER
        }
        if (CONSENT_REGEX.containsMatchIn(clean) && clean.length > 18) return FieldSafetyClass.CONSENT_LEAVE_TO_USER
        if (SUBMIT_REGEX.matches(clean.lowercase(Locale.ROOT))) return FieldSafetyClass.SUBMIT_FORBIDDEN
        return FieldSafetyClass.NORMAL
    }

    fun inferFieldType(className: String, label: String, editable: Boolean, clickable: Boolean): FormFieldType {
        val cls = className.lowercase(Locale.ROOT)
        val lbl = label.lowercase(Locale.ROOT)
        return when {
            cls.contains("checkbox") -> FormFieldType.CHECKBOX
            cls.contains("radiobutton") -> FormFieldType.RADIO
            cls.contains("spinner") || cls.contains("dropdown") || lbl.contains("select ") || lbl.contains("choose ") -> FormFieldType.DROPDOWN
            lbl.contains("upload") || lbl.contains("attach") || lbl.contains("resume") || lbl.contains("browse file") -> FormFieldType.FILE
            cls.contains("button") && !editable -> FormFieldType.BUTTON
            lbl.contains("date") || lbl.contains("dob") || lbl.contains("birth") -> FormFieldType.DATE
            lbl.contains("email") || lbl.contains("e-mail") -> FormFieldType.EMAIL
            lbl.contains("phone") || lbl.contains("mobile") || lbl.contains("contact number") -> FormFieldType.PHONE
            editable -> FormFieldType.TEXT
            clickable && SUBMIT_REGEX.containsMatchIn(lbl) -> FormFieldType.BUTTON
            else -> FormFieldType.TEXT
        }
    }

    fun extractFieldsFromScreenJson(screenJson: String): List<FormField> {
        val nodes = runCatching {
            json.parseToJsonElement(screenJson).jsonObject["nodes"]?.jsonArray
        }.getOrNull() ?: return emptyList()

        data class RawNodeRow(
            val id: Int,
            val cls: String,
            val text: String,
            val desc: String,
            val hint: String,
            val editable: Boolean,
            val clickable: Boolean,
            val isPwd: Boolean,
            val isChecked: Boolean,
        )

        val rawList = nodes.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            RawNodeRow(
                id = id,
                cls = obj["class"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                desc = obj["desc"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                hint = obj["hint"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                editable = obj["editable"]?.jsonPrimitive?.booleanOrNull == true,
                clickable = obj["clickable"]?.jsonPrimitive?.booleanOrNull == true,
                isPwd = obj["password"]?.jsonPrimitive?.booleanOrNull == true,
                isChecked = obj["checked"]?.jsonPrimitive?.booleanOrNull == true ||
                    obj["selected"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }

        val fields = mutableListOf<FormField>()
        for (i in rawList.indices) {
            val row = rawList[i]
            val precedingLabel = if (i > 0 && !rawList[i - 1].editable) {
                val prev = rawList[i - 1]
                prev.text.ifBlank { prev.desc }.ifBlank { prev.hint }
            } else {
                ""
            }
            val labelCandidate = row.desc.ifBlank {
                row.hint.ifBlank {
                    when {
                        row.editable && (row.text.isBlank() || looksLikePlaceholder(row.text)) -> precedingLabel
                        row.cls.contains("spinner", ignoreCase = true) && precedingLabel.isNotBlank() -> precedingLabel
                        else -> row.text.ifBlank { precedingLabel }
                    }
                }
            }.trim()

            val type = inferFieldType(row.cls, labelCandidate, row.editable, row.clickable)
            val isSpinnerClass = row.cls.contains("spinner", ignoreCase = true) ||
                row.cls.contains("dropdown", ignoreCase = true)
            val isActionableField = row.editable ||
                isSpinnerClass ||
                type == FormFieldType.CHECKBOX ||
                type == FormFieldType.RADIO ||
                (row.clickable && (type == FormFieldType.FILE || type == FormFieldType.DROPDOWN || type == FormFieldType.BUTTON))
            if (!isActionableField) continue

            val safety = classifySafety(labelCandidate, row.isPwd, type)
            val currentValue = when {
                row.isPwd && row.text.isNotEmpty() -> "[REDACTED]"
                type == FormFieldType.CHECKBOX || type == FormFieldType.RADIO -> if (row.isChecked) "checked" else ""
                type == FormFieldType.DROPDOWN -> {
                    if (row.text.isNotBlank() && row.text != labelCandidate && !looksLikePlaceholder(row.text)) row.text else ""
                }
                row.editable -> {
                    if (row.text.isNotBlank() && row.text != labelCandidate && !looksLikePlaceholder(row.text)) row.text else ""
                }
                else -> ""
            }
            fields.add(
                FormField(
                    nodeId = row.id,
                    label = labelCandidate.ifBlank { "Field #${row.id}" },
                    type = type,
                    currentValue = currentValue,
                    safetyClass = safety,
                    isPasswordFlag = row.isPwd,
                    className = row.cls,
                ),
            )
        }
        return fields
    }

    private fun looksLikePlaceholder(text: String): Boolean {
        val low = text.trim().lowercase(Locale.ROOT)
        return low.startsWith("select ") ||
            low.startsWith("choose ") ||
            low.startsWith("--") ||
            low == "select" ||
            low == "choose" ||
            low == "enter here" ||
            low == "type here"
    }

    /** Extracts simple allowed file extensions and max size limits from visible form instructions. */
    fun parseAttachmentLimits(screenJson: String): AttachmentLimits {
        val text = runCatching {
            json.parseToJsonElement(screenJson).jsonObject["nodes"]?.jsonArray
                ?.joinToString(" ") { el ->
                    val obj = el.jsonObject
                    listOfNotNull(
                        obj["text"]?.jsonPrimitive?.contentOrNull,
                        obj["desc"]?.jsonPrimitive?.contentOrNull,
                    ).joinToString(" ")
                }.orEmpty()
        }.getOrDefault("")
        if (text.isBlank()) return AttachmentLimits()
        val lower = text.lowercase(Locale.ROOT)
        val knownExts = listOf("pdf", "doc", "docx", "jpg", "jpeg", "png", "txt")
        val foundExts = knownExts.filter { ext ->
            Regex("""\b$ext\b""").containsMatchIn(lower)
        }.toSet()
        val sizeMatch = Regex("""(?:max|maximum|up\s+to|limit(?:\s+of)?)\s*[:\-]?\s*(\d+(?:\.\d+)?)\s*(kb|mb)""", RegexOption.IGNORE_CASE)
            .find(lower)
        val maxBytes = if (sizeMatch != null) {
            val amount = sizeMatch.groupValues[1].toDoubleOrNull() ?: 0.0
            val unit = sizeMatch.groupValues[2].lowercase(Locale.ROOT)
            if (amount > 0.0) {
                if (unit == "kb") (amount * 1024.0).toLong() else (amount * 1024.0 * 1024.0).toLong()
            } else {
                Long.MAX_VALUE
            }
        } else {
            Long.MAX_VALUE
        }
        return AttachmentLimits(allowedExtensions = foundExts, maxBytes = maxBytes)
    }

    /**
     * Matches fields strictly locally against `LocalProfile` + opt-in `FormAnswerStore`.
     * NEVER touches network or AI; NEVER fills secrets/gov IDs/consent/submit.
     */
    fun matchLocally(
        fields: List<FormField>,
        profile: LocalProfile,
        savedAnswers: Map<String, String>,
    ): List<FormMatchResult> {
        return fields.map { field ->
            if (field.safetyClass != FieldSafetyClass.NORMAL) {
                return@map FormMatchResult(field, null, "blocked_or_manual", 0f)
            }
            val normLabel = field.label.trim().lowercase(Locale.ROOT)
            val key = normLabel.replace(Regex("""[^a-z0-9]+"""), "_").trim('_')

            // 1. Check opt-in LocalProfile (only non-empty safe values)
            if (profile.displayName.isNotBlank() &&
                Regex("""\b(full\s*name|your\s*name|name|applicant\s*name|candidate\s*name)\b""").containsMatchIn(normLabel) &&
                !normLabel.contains("last") && !normLabel.contains("father") && !normLabel.contains("company")
            ) {
                return@map FormMatchResult(field, profile.displayName, "local_profile", 0.96f)
            }
            if (profile.preferredLanguage.isNotBlank() &&
                Regex("""\b(preferred\s*language|language)\b""").containsMatchIn(normLabel)
            ) {
                return@map FormMatchResult(field, profile.preferredLanguage, "local_profile", 0.95f)
            }

            // 2. Check user-approved saved form answers (exact key match only -> high confidence!)
            val savedExact = savedAnswers[key]
            if (!savedExact.isNullOrBlank()) {
                return@map FormMatchResult(field, savedExact, "saved_answer", 0.94f)
            }

            FormMatchResult(field, null, "none", 0f)
        }
    }

    /**
     * Builds an AI label-mapping prompt containing ONLY field labels (NEVER profile values,
     * saved answers, or user-entered field values).
     */
    fun buildLabelOnlyAiPrompt(fields: List<FormField>, availableProfileKeyNames: List<String>): String {
        val safeLabels = fields
            .filter { it.safetyClass == FieldSafetyClass.NORMAL }
            .map { "${it.nodeId}: ${it.label} (${it.type.name})" }
        return buildString {
            appendLine("Map these form field LABELS ONLY to one of the available key names (or 'NONE').")
            appendLine("Available key names (no values shared): ${availableProfileKeyNames.joinToString(", ")}")
            appendLine("Form labels:")
            safeLabels.forEach { appendLine("- $it") }
            appendLine("Reply with lines like `nodeId=keyName`.")
        }.trimEnd()
    }

    fun verifyEnteredValue(
        type: FormFieldType,
        expectedValue: String,
        actualValueAfterEntry: String,
    ): Boolean {
        val exp = expectedValue.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
        val act = actualValueAfterEntry.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
        if (exp.isEmpty()) return false
        return when (type) {
            FormFieldType.PHONE -> exp.filter { it.isDigit() }.takeLast(10).let { e ->
                e.isNotEmpty() && act.filter { it.isDigit() }.contains(e)
            }
            FormFieldType.DATE -> act.contains(exp) || act.filter { it.isDigit() } == exp.filter { it.isDigit() }
            FormFieldType.DROPDOWN -> act.isNotEmpty() && (act.contains(exp) || exp.contains(act))
            FormFieldType.RADIO -> act == "checked" || act == "selected" || act == "true" ||
                (act.isNotEmpty() && (act.contains(exp) || exp.contains(act)))
            else -> act == exp || act.contains(exp)
        }
    }

    fun validateAttachment(
        fileName: String,
        fileSizeBytes: Long,
        limits: AttachmentLimits,
    ): AttachmentCheckResult {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (limits.allowedExtensions.isNotEmpty() && ext !in limits.allowedExtensions.map { it.lowercase(Locale.ROOT).removePrefix(".") }) {
            return AttachmentCheckResult.Invalid(
                "File \"$fileName\" (.$ext) does not match allowed type(s): ${limits.allowedExtensions.joinToString(", ")}.",
            )
        }
        if (fileSizeBytes > limits.maxBytes) {
            val maxMb = String.format(Locale.US, "%.1f", limits.maxBytes / (1024f * 1024f))
            val curMb = String.format(Locale.US, "%.1f", fileSizeBytes / (1024f * 1024f))
            return AttachmentCheckResult.Invalid(
                "File \"$fileName\" ($curMb MB) exceeds the form's $maxMb MB limit.",
            )
        }
        return AttachmentCheckResult.Valid
    }
}
