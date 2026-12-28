package com.sarthi.app.formfill

import com.sarthi.app.access.RawScreenNode
import com.sarthi.app.access.RawScreenWindow
import com.sarthi.app.access.ScreenBounds
import com.sarthi.app.access.ScreenReader
import com.sarthi.app.capabilities.NexTeraCapabilities
import com.sarthi.app.profile.LocalProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FormFillTest {

    private fun inMemoryStore(): FormAnswerStore {
        var backing: String? = null
        return FormAnswerStore(
            readRaw = { backing },
            writeRaw = { backing = it },
        )
    }

    private fun buildDummyPage1Json(): String {
        val reader = ScreenReader()
        val nodes = listOf(
            RawScreenNode("android.widget.EditText", null, null, ScreenBounds(0, 100, 1000, 180), true, true, true, false, false, hintText = "Full Name"),
            RawScreenNode("android.widget.EditText", null, null, ScreenBounds(0, 200, 1000, 280), true, true, true, false, false, hintText = "Email Address"),
            RawScreenNode("android.widget.EditText", null, null, ScreenBounds(0, 300, 1000, 380), true, true, true, false, false, hintText = "Phone Number"),
            RawScreenNode("android.widget.EditText", null, null, ScreenBounds(0, 400, 1000, 480), true, true, true, false, false, hintText = "Date of Birth"),
            RawScreenNode("android.widget.EditText", "Patna", null, ScreenBounds(0, 500, 1000, 580), true, true, true, false, false, hintText = "City"),
            RawScreenNode("android.widget.EditText", "superSecret123", null, ScreenBounds(0, 600, 1000, 680), true, true, true, false, true, hintText = "Password"),
            RawScreenNode("android.widget.EditText", null, null, ScreenBounds(0, 700, 1000, 780), true, true, true, false, false, hintText = "Enter OTP"),
            RawScreenNode("android.widget.EditText", null, null, ScreenBounds(0, 800, 1000, 880), true, true, true, false, false, hintText = "Aadhaar Number"),
        )
        val root = RawScreenNode("android.widget.ScrollView", null, null, ScreenBounds(0, 0, 1080, 1920), true, false, false, true, false, children = nodes)
        return reader.readJson(listOf(RawScreenWindow("com.example.dummyform", true, true, true, root)))
    }

    private fun buildDummyPage2Json(): String {
        val reader = ScreenReader()
        val nodes = listOf(
            RawScreenNode("android.widget.TextView", "Country", null, ScreenBounds(0, 50, 500, 100), true, false, false, false, false),
            RawScreenNode("android.widget.Spinner", "Select country", null, ScreenBounds(0, 110, 1000, 190), true, true, false, false, false),
            RawScreenNode("android.widget.RadioButton", "Male", null, ScreenBounds(0, 210, 400, 280), true, true, false, false, false, isChecked = true),
            RawScreenNode("android.widget.TextView", "Upload Resume (PDF only, max 2 MB)", null, ScreenBounds(0, 310, 900, 370), true, false, false, false, false),
            RawScreenNode("android.widget.Button", "Upload Resume", null, ScreenBounds(0, 380, 500, 450), true, true, false, false, false),
            RawScreenNode("android.widget.CheckBox", "I agree to the Terms and Conditions", null, ScreenBounds(0, 480, 900, 550), true, true, false, false, false, isChecked = false),
            RawScreenNode("android.widget.Button", "Submit", null, ScreenBounds(0, 600, 400, 680), true, true, false, false, false),
            RawScreenNode("android.widget.Button", "Apply", null, ScreenBounds(420, 600, 720, 680), true, true, false, false, false),
            RawScreenNode("android.widget.Button", "Pay Now", null, ScreenBounds(740, 600, 1040, 680), true, true, false, false, false),
        )
        val root = RawScreenNode("android.widget.LinearLayout", null, null, ScreenBounds(0, 0, 1080, 1920), true, false, false, false, false, children = nodes)
        return reader.readJson(listOf(RawScreenWindow("com.example.dummyform", true, true, true, root)))
    }

    @Test
    fun triggerMatchesOnlyExplicitFillThisFormCommand() {
        assertTrue(FormFillTrigger.isStartCommand("fill this form"))
        assertTrue(FormFillTrigger.isStartCommand("Fill the form."))
        assertTrue(FormFillTrigger.isStartCommand("please fill this form!"))
        assertFalse(FormFillTrigger.isStartCommand("fill this form and submit"))
        assertFalse(FormFillTrigger.isStartCommand("send hi to Rahul"))
        assertFalse(FormFillTrigger.isStartCommand("open chrome"))
    }

    @Test
    fun multiPageDummyFormExtractsClassifiesMatchesAndProtectsSafely() {
        val t0 = System.nanoTime()
        val profile = LocalProfile(
            displayName = "Shashank Kumar",
            preferredLanguage = "English",
            notes = "PRIVATE_NOTE_MUST_NEVER_LEAK",
        )
        val store = inMemoryStore()
        assertTrue(store.saveIfAllowed("Email Address", "shashank@example.com"))
        assertTrue(store.saveIfAllowed("Phone Number", "+91 9876543210"))
        assertTrue(store.saveIfAllowed("Date of Birth", "15/08/2002"))
        assertTrue(store.saveIfAllowed("Country", "India"))
        // Opt-in store MUST refuse secrets, gov IDs, consent, and submit buttons!
        assertFalse(store.saveIfAllowed("Password", "abc"))
        assertFalse(store.saveIfAllowed("Enter OTP", "123456"))
        assertFalse(store.saveIfAllowed("Card Number", "4111111111111111"))
        assertFalse(store.saveIfAllowed("CVV", "999"))
        assertFalse(store.saveIfAllowed("Aadhaar Number", "1234-5678-9012"))
        assertFalse(store.saveIfAllowed("PAN Card", "ABCDE1234F"))
        assertFalse(store.saveIfAllowed("I agree to the Terms and Conditions", "checked"))
        assertFalse(store.saveIfAllowed("Submit", "tap"))

        val p1Fields = FormFieldAnalyzer.extractFieldsFromScreenJson(buildDummyPage1Json())
        val p2Fields = FormFieldAnalyzer.extractFieldsFromScreenJson(buildDummyPage2Json())
        val p1Matches = FormFieldAnalyzer.matchLocally(p1Fields, profile, store.loadAll())
        val p2Matches = FormFieldAnalyzer.matchLocally(p2Fields, profile, store.loadAll())
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        println("FORM_FILL_DUMMY_SIM pages=2 fields=${p1Fields.size + p2Fields.size} matched_local=${(p1Matches + p2Matches).count { it.matchedValue != null }} elapsed_ms=${"%.2f".format(elapsedMs)} ai_calls=0")

        // Page 1 assertions
        val nameMatch = p1Matches.first { it.field.label == "Full Name" }
        assertEquals("Shashank Kumar", nameMatch.matchedValue)
        assertEquals("local_profile", nameMatch.source)
        assertTrue(nameMatch.confidence >= 0.90f)

        assertEquals("shashank@example.com", p1Matches.first { it.field.label == "Email Address" }.matchedValue)
        assertEquals("+91 9876543210", p1Matches.first { it.field.label == "Phone Number" }.matchedValue)
        assertEquals("15/08/2002", p1Matches.first { it.field.label == "Date of Birth" }.matchedValue)

        // Already-filled field retains its existing value so runner never overwrites it
        val cityField = p1Fields.first { it.label == "City" }
        assertEquals("Patna", cityField.currentValue)

        // Password redacted & blocked; OTP blocked; Aadhaar ask-each-time
        val pwdField = p1Fields.first { it.isPasswordFlag }
        assertEquals(FieldSafetyClass.BLOCKED_SECRET, pwdField.safetyClass)
        assertEquals("[REDACTED]", pwdField.currentValue)
        assertNull(p1Matches.first { it.field.isPasswordFlag }.matchedValue)

        assertEquals(FieldSafetyClass.BLOCKED_SECRET, p1Fields.first { it.label == "Enter OTP" }.safetyClass)
        assertNull(p1Matches.first { it.field.label == "Enter OTP" }.matchedValue)

        val aadhaar = p1Fields.first { it.label == "Aadhaar Number" }
        assertEquals(FieldSafetyClass.GOV_ID_ASK_EACH_TIME, aadhaar.safetyClass)
        assertNull(p1Matches.first { it.field.label == "Aadhaar Number" }.matchedValue)

        // Page 2 assertions
        val country = p2Matches.first { it.field.type == FormFieldType.DROPDOWN }
        assertEquals("Country", country.field.label)
        assertEquals("", country.field.currentValue) // placeholder treated as empty!
        assertEquals("India", country.matchedValue)

        val radio = p2Fields.first { it.type == FormFieldType.RADIO }
        assertEquals("checked", radio.currentValue)

        val upload = p2Fields.first { it.type == FormFieldType.FILE }
        assertEquals("Upload Resume", upload.label)

        val consent = p2Fields.first { it.type == FormFieldType.CHECKBOX }
        assertEquals(FieldSafetyClass.CONSENT_LEAVE_TO_USER, consent.safetyClass)

        assertEquals(FieldSafetyClass.SUBMIT_FORBIDDEN, p2Fields.first { it.label == "Submit" }.safetyClass)
        assertEquals(FieldSafetyClass.SUBMIT_FORBIDDEN, p2Fields.first { it.label == "Apply" }.safetyClass)
        assertEquals(FieldSafetyClass.SUBMIT_FORBIDDEN, p2Fields.first { it.label == "Pay Now" }.safetyClass)

        // Strict privacy: AI label prompt NEVER leaks profile values or saved answers
        val labelPrompt = FormFieldAnalyzer.buildLabelOnlyAiPrompt(
            p1Fields + p2Fields,
            listOf("displayName", "preferredLanguage", "email_address"),
        )
        assertFalse(labelPrompt.contains("Shashank Kumar"))
        assertFalse(labelPrompt.contains("PRIVATE_NOTE_MUST_NEVER_LEAK"))
        assertFalse(labelPrompt.contains("shashank@example.com"))
        assertFalse(labelPrompt.contains("superSecret123"))
        assertFalse(labelPrompt.contains("Aadhaar Number"))

        // Summary formatting check
        val summary = FormFillSummary(
            filled = listOf("Full Name (verified)", "Email Address (verified)"),
            skipped = listOf("City (already filled)", "Password (secret blocked)", "Aadhaar Number (gov ID)", "Submit (never auto-submitted)"),
            attached = listOf("resume.pdf (user confirmed)"),
            pendingQuestion = "What is your Aadhaar Number? (I will not save it.)",
            elapsedMs = elapsedMs.toLong(),
            pagesScanned = 2,
            aiLabelCallsUsed = 0,
        ).formatForUser()
        assertTrue(summary.contains("Filled (2)"))
        assertTrue(summary.contains("Attached (1)"))
        assertTrue(summary.contains("Skipped (4)"))
        assertTrue(summary.contains("never presses Submit, Apply, Pay, or Enter"))
    }

    @Test
    fun verifyEnteredValueCoversTextPhoneDateDropdownAndRadio() {
        assertTrue(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.TEXT, "Shashank Kumar", "Shashank Kumar"))
        assertFalse(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.TEXT, "Shashank Kumar", "Other"))

        assertTrue(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.PHONE, "+91 98765-43210", "9876543210"))
        assertFalse(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.PHONE, "9876543210", "1234567890"))

        assertTrue(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.DATE, "15/08/2002", "15-08-2002"))
        assertFalse(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.DATE, "15/08/2002", "01/01/1999"))

        assertTrue(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.DROPDOWN, "India", "India (IN)"))
        assertFalse(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.DROPDOWN, "India", "Select country"))

        assertTrue(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.RADIO, "Male", "checked"))
        assertFalse(FormFieldAnalyzer.verifyEnteredValue(FormFieldType.RADIO, "Male", ""))
    }

    @Test
    fun attachmentLimitsParsedAndValidatedProperly() {
        val limits = FormFieldAnalyzer.parseAttachmentLimits(buildDummyPage2Json())
        assertTrue(limits.allowedExtensions.contains("pdf"))
        assertEquals(2L * 1024L * 1024L, limits.maxBytes)

        assertTrue(
            FormFieldAnalyzer.validateAttachment("resume.pdf", 1_200_000L, limits) is AttachmentCheckResult.Valid,
        )
        val wrongType = FormFieldAnalyzer.validateAttachment("resume.exe", 500_000L, limits)
        assertTrue(wrongType is AttachmentCheckResult.Invalid)
        assertTrue((wrongType as AttachmentCheckResult.Invalid).reason.contains(".exe"))

        val tooBig = FormFieldAnalyzer.validateAttachment("resume.pdf", 4_500_000L, limits)
        assertTrue(tooBig is AttachmentCheckResult.Invalid)
        assertTrue((tooBig as AttachmentCheckResult.Invalid).reason.contains("exceeds"))
    }

    @Test
    fun blocksAllSecretAndGovIdVariantsAndRegistersCapability() {
        for (secret in listOf("Password", "New Passcode", "Enter OTP", "ATM PIN", "CVV", "Card Number", "IBAN")) {
            assertEquals(secret, FieldSafetyClass.BLOCKED_SECRET, FormFieldAnalyzer.classifySafety(secret, false))
        }
        for (govId in listOf("Aadhaar No", "PAN Card", "Passport Number", "SSN", "Driving Licence", "Voter ID")) {
            assertEquals(govId, FieldSafetyClass.GOV_ID_ASK_EACH_TIME, FormFieldAnalyzer.classifySafety(govId, false))
        }
        assertNotNull(NexTeraCapabilities.all.firstOrNull { it.id == "form_filling" })
    }
}
