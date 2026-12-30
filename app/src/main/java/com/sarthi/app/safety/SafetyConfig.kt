package com.sarthi.app.safety

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface BlockedPackagesStore {
    fun getBlockedPackages(): Set<String>
    fun setBlockedPackages(packages: Set<String>)
    fun addPackage(packageName: String)
    fun removePackage(packageName: String)
    fun resetToDefaults()
}

object SafetyDefaults {
    const val OWN_PACKAGE = "com.sarthi.app"

    val BANKING_UPI_PASSWORD_MANAGER_PACKAGES: Set<String> = setOf(
        // UPI & payment apps
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.dreamplug.androidapp", // CRED
        "com.mobikwik_new",
        "com.freecharge.android",
        "com.paypal.android.p2pmobile",
        // Banking & brokerage apps
        "com.sbi.lotusintouch", // YONO SBI
        "com.sbi.SBIFreedomPlus",
        "com.snapwork.hdfc", // HDFC Bank
        "com.csam.icici.bank.imobile", // ICICI iMobile
        "com.axis.mobile", // Axis Mobile
        "com.msf.kbank.mobile", // Kotak
        "com.bankofbaroda.mconnect",
        "com.Version1", // PNB One
        "com.canarabank.mobility",
        "money.jupiter",
        "com.epifi.paisa", // Fi Money
        "indwin.c3.shareapp", // Slice
        "com.nextbillion.groww",
        "com.zerodha.kite3",
        // Password managers & authenticators
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.lastpass.lpandroid",
        "com.dashlane",
        "keepass2android.keepass2android",
        "com.kunzisoft.keepass.free",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "proton.android.pass",
        "com.enpass.app",
    )

    val MESSAGING_AND_EMAIL_PACKAGES: Set<String> = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms", // Signal
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.samsung.android.messaging",
        "com.instagram.android",
        "com.snapchat.android",
        "com.facebook.orca", // Messenger
        "com.discord",
        "com.slack",
        "com.microsoft.teams",
        "com.google.android.gm", // Gmail
        "com.microsoft.office.outlook",
        "com.yahoo.mobile.client.android.mail",
        "ch.protonmail.android",
        "com.fsck.k9",
        // AI chat apps (strictly enables inline voice approval for Send + marks them sensitive)
        "com.openai.chatgpt",
        "com.anthropic.claude",
        "com.google.android.apps.bard",
        "ai.perplexity.app.android",
    )

    val SENSITIVE_APP_PACKAGES: Set<String> = MESSAGING_AND_EMAIL_PACKAGES + setOf(
        "com.android.vending", // Play Store
        "com.android.settings",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.google.android.contacts",
        "com.android.contacts",
        "com.google.android.apps.photos",
        "com.coloros.gallery3d",
        "com.oneplus.gallery",
        "com.google.android.documentsui",
        "com.coloros.filemanager",
        "com.google.android.apps.docs", // Drive
        "com.microsoft.skydrive", // OneDrive
        "com.dropbox.android",
        "com.linkedin.android",
        "com.twitter.android",
        "com.facebook.katana",
        "com.reddit.frontpage",
    )

    val PERMISSION_CONTROLLER_PACKAGES: Set<String> = setOf(
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
    )
}

class InMemoryBlockedPackagesStore(
    initialPackages: Set<String> = SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES,
) : BlockedPackagesStore {
    private val packages = initialPackages.toMutableSet()

    override fun getBlockedPackages(): Set<String> = packages.toSet()

    override fun setBlockedPackages(packages: Set<String>) {
        this.packages.clear()
        this.packages.addAll(packages.map(String::trim).filter(String::isNotEmpty))
    }

    override fun addPackage(packageName: String) {
        val trimmed = packageName.trim()
        if (trimmed.isNotEmpty()) packages.add(trimmed)
    }

    override fun removePackage(packageName: String) {
        packages.remove(packageName.trim())
    }

    override fun resetToDefaults() {
        setBlockedPackages(SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES)
    }
}

class SharedPreferencesBlockedPackagesStore(
    private val prefs: SharedPreferences,
) : BlockedPackagesStore {
    private val json = Json { ignoreUnknownKeys = true }

    override fun getBlockedPackages(): Set<String> {
        val raw = prefs.getString(KEY_BLOCKED_PACKAGES, null)
            ?: return SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES
        return runCatching {
            json.decodeFromString<List<String>>(raw).toSet()
        }.getOrDefault(SafetyDefaults.BANKING_UPI_PASSWORD_MANAGER_PACKAGES)
    }

    override fun setBlockedPackages(packages: Set<String>) {
        val normalized = packages.map(String::trim).filter(String::isNotEmpty).sorted()
        prefs.edit().putString(KEY_BLOCKED_PACKAGES, json.encodeToString(normalized)).apply()
    }

    override fun addPackage(packageName: String) {
        val trimmed = packageName.trim()
        if (trimmed.isNotEmpty()) {
            setBlockedPackages(getBlockedPackages() + trimmed)
        }
    }

    override fun removePackage(packageName: String) {
        setBlockedPackages(getBlockedPackages() - packageName.trim())
    }

    override fun resetToDefaults() {
        prefs.edit().remove(KEY_BLOCKED_PACKAGES).apply()
    }

    companion object {
        const val PREFS_NAME = "sarthi_safety_prefs"
        private const val KEY_BLOCKED_PACKAGES = "blocked_packages"

        fun create(context: Context): SharedPreferencesBlockedPackagesStore {
            return SharedPreferencesBlockedPackagesStore(
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            )
        }
    }
}
