package com.sarthi.app.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {

    private fun store(extraBlocked: Set<String> = emptySet()) = InMemoryBlockedPackagesStore(
        SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES + extraBlocked,
    )

    private fun gate(store: BlockedPackagesStore = store()) = SafetyGate(store)

    private fun ctx(
        pkg: String = "com.example.app",
        label: String = "Example App",
        target: NodeTargetInfo? = null,
        resolvedAppPkg: String? = null,
        resolvedAppLabel: String? = null,
        screenSummary: String = "",
    ) = SafetyContext(
        foregroundPackage = pkg,
        foregroundAppLabel = label,
        targetNode = target,
        resolvedAppPackage = resolvedAppPkg,
        resolvedAppLabel = resolvedAppLabel,
        screenSummaryText = screenSummary,
    )

    private fun targetNode(
        id: Int = 1,
        pkg: String = "com.example.app",
        cls: String = "android.widget.Button",
        text: String? = null,
        desc: String? = null,
        hint: String? = null,
        viewId: String? = null,
        childLabels: String = "",
        isPassword: Boolean = false,
        isEditable: Boolean = false,
        isClickable: Boolean = true,
    ) = NodeTargetInfo(
        id = id,
        packageName = pkg,
        className = cls,
        text = text,
        contentDescription = desc,
        hintText = hint,
        viewIdResourceName = viewId,
        combinedChildLabels = childLabels,
        isPassword = isPassword,
        isEditable = isEditable,
        isClickable = isClickable,
    )

    @Test
    fun confirmKeywordsEnglishAndHindi() {
        val g = gate()
        val confirmLabels = listOf(
            "Send",
            "Post",
            "Call",
            "Delete",
            "Remove",
            "Uninstall",
            "Reset",
            "Sign out",
            "Log out",
            "Grant permission",
            "Security settings",
            // Hindi equivalents
            "भेजें",
            "पोस्ट",
            "कॉल",
            "हटाएं",
            "डिलीट",
            "अनइंस्टॉल",
            "रीसेट",
            "साइन आउट",
            "अनुमति दें",
        )

        for (label in confirmLabels) {
            val decision = g.evaluate(
                AgentAction.Tap(1),
                ctx(target = targetNode(text = label)),
            )
            assertTrue("Expected CONFIRM for '$label', got $decision", decision is SafetyDecision.Confirm)
        }
    }

    @Test
    fun blockPaymentsPurchasesAndUpiButtons() {
        val g = gate()
        val blockedPaymentLabels = listOf(
            "Pay now",
            "Buy",
            "Purchase",
            "₹499",
            "Rs. 1,200",
            "$9.99",
            "UPI Pay",
            "Proceed to pay",
            "Place order",
            "भुगतान करें",
            "खरीदें",
        )
        for (label in blockedPaymentLabels) {
            val decision = g.evaluate(
                AgentAction.Tap(1),
                ctx(target = targetNode(text = label)),
            )
            assertTrue("Expected BLOCK for '$label', got $decision", decision is SafetyDecision.Block)
        }
    }

    @Test
    fun confirmChildLabelInsideClickableRow() {
        val decision = gate().evaluate(
            AgentAction.Tap(5),
            ctx(target = targetNode(cls = "android.widget.LinearLayout", childLabels = "Delete dummy.txt")),
        )
        assertTrue(decision is SafetyDecision.Confirm)
    }

    @Test
    fun confirmPermissionControllerAllowButton() {
        val decision = gate().evaluate(
            AgentAction.Tap(2),
            ctx(
                pkg = "com.google.android.permissioncontroller",
                label = "Permission controller",
                target = targetNode(text = "While using the app"),
            ),
        )
        assertTrue(decision is SafetyDecision.Confirm)
    }

    @Test
    fun confirmSecuritySettingsIntent() {
        assertTrue(gate().evaluate(AgentAction.OpenSettings("security"), ctx()) is SafetyDecision.Confirm)
        assertTrue(gate().evaluate(AgentAction.OpenSettings("privacy"), ctx()) is SafetyDecision.Confirm)
        assertTrue(gate().evaluate(AgentAction.OpenSettings("accessibility"), ctx()) is SafetyDecision.Confirm)
        assertEquals(SafetyDecision.Allow, gate().evaluate(AgentAction.OpenSettings("wifi"), ctx()))
    }

    @Test
    fun enterCountsAsSendInMessagingAndEmailAppsOnly() {
        val g = gate()
        assertTrue(g.evaluate(AgentAction.PressEnter, ctx(pkg = "com.whatsapp", label = "WhatsApp")) is SafetyDecision.Confirm)
        assertTrue(g.evaluate(AgentAction.PressEnter, ctx(pkg = "com.google.android.gm", label = "Gmail")) is SafetyDecision.Confirm)
        assertEquals(SafetyDecision.Allow, g.evaluate(AgentAction.PressEnter, ctx(pkg = "com.android.vending", label = "Play Store")))
        assertEquals(SafetyDecision.Allow, g.evaluate(AgentAction.PressEnter, ctx(pkg = "com.android.settings", label = "Settings")))
    }

    @Test
    fun blockPasswordOtpAndPinFields() {
        val g = gate()
        assertTrue(
            g.evaluate(
                AgentAction.TypeText(1, "secret"),
                ctx(target = targetNode(cls = "EditText", isPassword = true, isEditable = true)),
            ) is SafetyDecision.Block,
        )

        val blockedHints = listOf(
            "Enter password",
            "OTP",
            "Enter 6-digit OTP",
            "UPI PIN",
            "Enter MPIN",
            "Verification code",
            "CVV",
            "पासवर्ड",
            "ओटीपी",
            "पिन",
        )
        for (hint in blockedHints) {
            val decision = g.evaluate(
                AgentAction.TypeText(1, "1234"),
                ctx(target = targetNode(cls = "EditText", hint = hint, isEditable = true)),
            )
            assertTrue("Expected BLOCK for '$hint', got $decision", decision is SafetyDecision.Block)
        }

        // Non-credential words containing "pin" substring should NOT be falsely blocked.
        val allowed = listOf("Shipping address", "Share your opinion", "Shopping search", "Search VLC")
        for (hint in allowed) {
            val decision = g.evaluate(
                AgentAction.TypeText(1, "VLC"),
                ctx(target = targetNode(cls = "EditText", hint = hint, isEditable = true)),
            )
            assertEquals("Expected ALLOW for '$hint', got $decision", SafetyDecision.Allow, decision)
        }

        // Custom numeric PIN keypad taps must also be blocked.
        val keypadDecision = g.evaluate(
            AgentAction.Tap(2),
            ctx(
                pkg = "work.opale.mydocs",
                target = targetNode(pkg = "work.opale.mydocs", cls = "TextView", text = "5"),
                screenSummary = "Enter the Pin Code 1 2 3 4 5 6 7 8 9 0",
            ),
        )
        assertTrue("Expected BLOCK for custom PIN keypad digit tap, got $keypadDecision", keypadDecision is SafetyDecision.Block)
    }

    @Test
    fun blockActionsInsideBankingUpiPasswordManagersAndEditableList() {
        val blockedStore = store()
        val g = gate(blockedStore)

        for (pkg in listOf("com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "com.x8bit.bitwarden", "com.sbi.lotusintouch")) {
            assertTrue(
                "Expected BLOCK inside $pkg",
                g.evaluate(AgentAction.Tap(1), ctx(pkg = pkg, target = targetNode(pkg = pkg, text = "Next"))) is SafetyDecision.Block,
            )
            assertTrue(
                "Expected BLOCK opening $pkg",
                g.evaluate(AgentAction.OpenApp("App"), ctx(resolvedAppPkg = pkg)) is SafetyDecision.Block,
            )
            // Escape navigation remains allowed.
            assertEquals(SafetyDecision.Allow, g.evaluate(AgentAction.Home, ctx(pkg = pkg)))
            assertEquals(SafetyDecision.Allow, g.evaluate(AgentAction.Back, ctx(pkg = pkg)))
        }

        // Editable list: adding a package blocks it immediately; removing unblocks it.
        val customPkg = "com.custom.bank"
        assertEquals(SafetyDecision.Allow, g.evaluate(AgentAction.Tap(1), ctx(pkg = customPkg, target = targetNode(text = "Info"))))
        blockedStore.addPackage(customPkg)
        assertTrue(g.evaluate(AgentAction.Tap(1), ctx(pkg = customPkg, target = targetNode(text = "Info"))) is SafetyDecision.Block)
        blockedStore.removePackage(customPkg)
        assertEquals(SafetyDecision.Allow, g.evaluate(AgentAction.Tap(1), ctx(pkg = customPkg, target = targetNode(text = "Info"))))
    }

    @Test
    fun blockChangingOwnSafetySettings() {
        val g = gate()
        assertTrue(
            g.evaluate(
                AgentAction.Tap(1),
                ctx(
                    pkg = SafetyDefaults.OWN_PACKAGE,
                    label = "NexTera",
                    target = targetNode(pkg = SafetyDefaults.OWN_PACKAGE, text = "Blocked apps"),
                ),
            ) is SafetyDecision.Block,
        )
        assertTrue(
            g.evaluate(
                AgentAction.Tap(1),
                ctx(
                    pkg = "com.android.settings",
                    label = "Settings",
                    target = targetNode(pkg = "com.android.settings", text = "Use NexTera"),
                    screenSummary = "Accessibility NexTera Use NexTera",
                ),
            ) is SafetyDecision.Block,
        )
    }

    @Test
    fun unclearIconOnlyButtonInSensitiveAppRequiresConfirm() {
        val g = gate()
        // Icon-only clickable button in Play Store (sensitive app) -> CONFIRM.
        assertTrue(
            g.evaluate(
                AgentAction.Tap(1),
                ctx(pkg = "com.android.vending", label = "Play Store", target = targetNode(cls = "ImageButton", isClickable = true)),
            ) is SafetyDecision.Confirm,
        )
        // Labeled button in Play Store -> ALLOW.
        assertEquals(
            SafetyDecision.Allow,
            g.evaluate(
                AgentAction.Tap(1),
                ctx(pkg = "com.android.vending", label = "Play Store", target = targetNode(text = "Search", isClickable = true)),
            ),
        )
        // Icon-only button in non-sensitive app -> ALLOW.
        assertEquals(
            SafetyDecision.Allow,
            g.evaluate(
                AgentAction.Tap(1),
                ctx(pkg = "com.example.calculator", label = "Calculator", target = targetNode(cls = "ImageButton", isClickable = true)),
            ),
        )
    }

    @Test
    fun normalSearchActionsAreAllowed() {
        val g = gate()
        assertEquals(
            SafetyDecision.Allow,
            g.evaluate(
                AgentAction.Tap(52),
                ctx(pkg = "com.android.vending", label = "Play Store", target = targetNode(childLabels = "Search")),
            ),
        )
        assertEquals(
            SafetyDecision.Allow,
            g.evaluate(
                AgentAction.TypeText(3, "VLC"),
                ctx(pkg = "com.android.vending", label = "Play Store", target = targetNode(cls = "EditText", hint = "Search apps & games", isEditable = true)),
            ),
        )
        assertEquals(
            SafetyDecision.Allow,
            g.evaluate(
                AgentAction.Scroll(1, ScrollDirection.DOWN),
                ctx(pkg = "com.android.vending", label = "Play Store", target = targetNode(cls = "RecyclerView")),
            ),
        )
    }
}
