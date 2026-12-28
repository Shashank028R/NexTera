package com.sarthi.app.formfill

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * Opt-in local store for reusable non-sensitive form answers.
 * Strictly REFUSES to store passwords, OTPs, PINs, CVV, card numbers, or government ID numbers.
 */
class FormAnswerStore(
    private val readRaw: () -> String?,
    private val writeRaw: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun loadAll(): Map<String, String> {
        val raw = readRaw()?.takeIf { it.isNotBlank() } ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
    }

    fun get(labelKey: String): String? {
        val norm = normalizeKey(labelKey)
        return loadAll()[norm]?.takeIf { it.isNotBlank() }
    }

    /**
     * Saves only when the user explicitly agrees AND the field is safe to store.
     * Returns false (and stores nothing) for secrets or government ID fields.
     */
    fun saveIfAllowed(label: String, value: String): Boolean {
        val safety = FormFieldAnalyzer.classifySafety(label, isPasswordFlag = false)
        if (safety == FieldSafetyClass.BLOCKED_SECRET ||
            safety == FieldSafetyClass.GOV_ID_ASK_EACH_TIME ||
            safety == FieldSafetyClass.CONSENT_LEAVE_TO_USER ||
            safety == FieldSafetyClass.SUBMIT_FORBIDDEN
        ) {
            return false
        }
        val cleanKey = normalizeKey(label)
        val cleanVal = value.trim()
        if (cleanKey.isEmpty() || cleanVal.isEmpty()) return false
        val updated = loadAll().toMutableMap()
        updated[cleanKey] = cleanVal
        writeRaw(json.encodeToString(updated))
        return true
    }

    fun delete(labelKey: String) {
        val updated = loadAll().toMutableMap()
        updated.remove(normalizeKey(labelKey))
        writeRaw(json.encodeToString(updated))
    }

    fun clearAll() {
        writeRaw("{}")
    }

    private fun normalizeKey(label: String): String =
        label.trim().lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "_").trim('_')

    companion object {
        private const val PREFS_NAME = "nextera_form_answers_prefs"
        private const val KEY_MAP = "saved_form_answers_json"

        fun create(context: Context): FormAnswerStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return FormAnswerStore(
                readRaw = { prefs.getString(KEY_MAP, null) },
                writeRaw = { raw -> prefs.edit().putString(KEY_MAP, raw).apply() },
            )
        }
    }
}
