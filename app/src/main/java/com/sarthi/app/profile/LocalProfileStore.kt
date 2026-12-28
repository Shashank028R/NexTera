package com.sarthi.app.profile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Optional local-only user profile.
 * STRICT PRIVACY GUARANTEE:
 * - Stored encrypted with Android Keystore AES-256-GCM in `nextera_profile_secure_prefs`.
 * - Excluded from cloud backup and device transfer.
 * - NEVER imported by prompt builders, AI clients, loggers, or network requests.
 */
@Serializable
data class LocalProfile(
    val displayName: String = "",
    val preferredLanguage: String = "",
    val notes: String = "",
) {
    val isEmpty: Boolean
        get() = displayName.isBlank() && preferredLanguage.isBlank() && notes.isBlank()
}

interface ProfileCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): String
}

interface ProfilePrefsBackend {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

class LocalProfileStore(
    private val backend: ProfilePrefsBackend,
    private val cipher: ProfileCipher,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): LocalProfile {
        val raw = backend.getString(KEY_PROFILE_ENC) ?: return LocalProfile()
        return runCatching {
            val decrypted = cipher.decrypt(raw)
            json.decodeFromString<LocalProfile>(decrypted)
        }.getOrDefault(LocalProfile())
    }

    fun save(profile: LocalProfile) {
        val clean = LocalProfile(
            displayName = profile.displayName.trim(),
            preferredLanguage = profile.preferredLanguage.trim(),
            notes = profile.notes.trim(),
        )
        if (clean.isEmpty) {
            delete()
            return
        }
        val encrypted = cipher.encrypt(json.encodeToString(clean))
        backend.putString(KEY_PROFILE_ENC, encrypted)
    }

    fun delete() {
        backend.remove(KEY_PROFILE_ENC)
    }

    companion object {
        const val PREFS_NAME = "nextera_profile_secure_prefs"
        private const val KEY_PROFILE_ENC = "enc_local_profile_v1"

        fun create(context: Context): LocalProfileStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val backend = object : ProfilePrefsBackend {
                override fun getString(key: String): String? = prefs.getString(key, null)
                override fun putString(key: String, value: String) {
                    prefs.edit().putString(key, value).apply()
                }
                override fun remove(key: String) {
                    prefs.edit().remove(key).apply()
                }
            }
            return LocalProfileStore(backend, KeystoreProfileCipher())
        }
    }
}

private class KeystoreProfileCipher : ProfileCipher {
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun encrypt(plaintext: String): String {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = c.iv
        val ct = c.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return "${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(ct, Base64.NO_WRAP)}"
    }

    override fun decrypt(encoded: String): String {
        val parts = encoded.split(':')
        require(parts.size == 2) { "Invalid encrypted profile format" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(c.doFinal(ct), Charsets.UTF_8)
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "nextera_local_profile_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
