package com.sarthi.app.about

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

/**
 * Reads the runtime APK signing certificate SHA-256 fingerprint for user verification.
 * Note: Displaying a certificate fingerprint helps users verify the APK source;
 * it does NOT make the app tamper-proof.
 */
object CertFingerprintHelper {

    fun formatSha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    fun getCurrentSha256Fingerprint(context: Context): String {
        return runCatching {
            val info = context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
            val signingInfo = info.signingInfo ?: return@runCatching "Unavailable"
            val cert = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners.firstOrNull()
            } else {
                signingInfo.signingCertificateHistory.firstOrNull()
            } ?: return@runCatching "Unavailable"
            formatSha256(cert.toByteArray())
        }.getOrDefault("Unavailable")
    }
}
