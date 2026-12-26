package com.sarthi.app.access

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale

data class ResolvedContact(
    val name: String?,
    val number: String,
)

sealed class ContactLookupResult {
    data class Found(val contact: ResolvedContact) : ContactLookupResult()
    data class Ambiguous(val candidates: List<ResolvedContact>) : ContactLookupResult()
    data class NotFound(val query: String) : ContactLookupResult()
    data class PermissionMissing(val message: String) : ContactLookupResult()
}

object ContactLookup {

    private val PHONE_CHARS_ONLY = Regex("""^[+\d\s\-()]+$""")

    fun isPhoneNumber(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !PHONE_CHARS_ONLY.matches(trimmed)) return false
        val digits = trimmed.count { it.isDigit() }
        return digits >= 3
    }

    fun normalizePhoneNumber(raw: String): String {
        val trimmed = raw.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        return if (hasPlus) "+$digits" else digits
    }

    fun resolve(context: Context, query: String): ContactLookupResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ContactLookupResult.NotFound(query)

        if (isPhoneNumber(trimmed)) {
            val number = normalizePhoneNumber(trimmed)
            return ContactLookupResult.Found(ResolvedContact(name = null, number = number))
        }

        val hasContactsPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContactsPerm) {
            return ContactLookupResult.PermissionMissing(
                "Contacts permission (READ_CONTACTS) is not granted. Tap \"Enable Calling (Contacts & Phone)\" on NexTera Home.",
            )
        }

        val qLower = trimmed.lowercase(Locale.ROOT)
        val exact = mutableListOf<ResolvedContact>()
        val startsWith = mutableListOf<ResolvedContact>()
        val contains = mutableListOf<ResolvedContact>()
        val seenNumbers = mutableSetOf<String>()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$trimmed%"),
                null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val rawNum = cursor.getString(numIdx)?.trim().orEmpty()
                    if (name.isEmpty() || rawNum.isEmpty()) continue
                    val normNum = normalizePhoneNumber(rawNum)
                    if (normNum.isEmpty() || !seenNumbers.add(normNum)) continue

                    val entry = ResolvedContact(name = name, number = normNum)
                    val nameLower = name.lowercase(Locale.ROOT)
                    when {
                        nameLower == qLower -> exact.add(entry)
                        nameLower.startsWith(qLower) -> startsWith.add(entry)
                        nameLower.contains(qLower) -> contains.add(entry)
                    }
                }
            }
        }

        val bestGroup = when {
            exact.isNotEmpty() -> exact
            startsWith.isNotEmpty() -> startsWith
            else -> contains
        }

        return when {
            bestGroup.isEmpty() -> ContactLookupResult.NotFound(trimmed)
            bestGroup.size == 1 -> ContactLookupResult.Found(bestGroup.first())
            else -> {
                // If all entries share the exact same name and only 1 exists after dedup, handled above.
                // Multiple distinct names/numbers -> let user clarify.
                ContactLookupResult.Ambiguous(bestGroup.take(5))
            }
        }
    }
}
