package com.sarthi.app.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class EncryptedPayload(
    val iv: ByteArray,
    val ciphertext: ByteArray,
)

interface KeyStoreCipher {
    fun encrypt(plaintext: ByteArray): EncryptedPayload
    fun decrypt(payload: EncryptedPayload): ByteArray
}

interface KeyValueStore {
    fun getString(key: String): String?
    fun putStrings(entries: Map<String, String>)
    fun remove(keys: List<String>)
}

interface ApiKeyStore {
    fun hasKey(): Boolean
    fun saveKey(apiKey: String)
    fun loadKey(): String?
    fun clearKey()
}

class AndroidKeyStoreAesCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : KeyStoreCipher {

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existingKey = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existingKey != null) return existingKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun encrypt(plaintext: ByteArray): EncryptedPayload {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val ciphertext = cipher.doFinal(plaintext)
        return EncryptedPayload(iv = cipher.iv, ciphertext = ciphertext)
    }

    override fun decrypt(payload: EncryptedPayload): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, payload.iv)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
        return cipher.doFinal(payload.ciphertext)
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "sarthi_gemini_api_key_aes"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_LENGTH_BITS = 128
    }
}

class SharedPreferencesKeyValueStore(
    private val prefs: SharedPreferences,
) : KeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putStrings(entries: Map<String, String>) {
        prefs.edit().apply {
            entries.forEach { (key, value) -> putString(key, value) }
        }.apply()
    }

    override fun remove(keys: List<String>) {
        prefs.edit().apply {
            keys.forEach { key -> remove(key) }
        }.apply()
    }
}

class EncryptedApiKeyStore(
    private val storage: KeyValueStore,
    private val cipher: KeyStoreCipher,
) : ApiKeyStore {

    override fun hasKey(): Boolean {
        return !storage.getString(KEY_IV).isNullOrEmpty() &&
            !storage.getString(KEY_CIPHERTEXT).isNullOrEmpty()
    }

    override fun saveKey(apiKey: String) {
        val trimmed = apiKey.trim()
        require(trimmed.isNotEmpty()) { "API key cannot be blank." }
        val payload = cipher.encrypt(trimmed.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        storage.putStrings(
            mapOf(
                KEY_IV to encoder.encodeToString(payload.iv),
                KEY_CIPHERTEXT to encoder.encodeToString(payload.ciphertext),
            ),
        )
    }

    override fun loadKey(): String? {
        val ivEncoded = storage.getString(KEY_IV) ?: return null
        val ctEncoded = storage.getString(KEY_CIPHERTEXT) ?: return null
        return runCatching {
            val decoder = Base64.getDecoder()
            val payload = EncryptedPayload(
                iv = decoder.decode(ivEncoded),
                ciphertext = decoder.decode(ctEncoded),
            )
            String(cipher.decrypt(payload), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun clearKey() {
        storage.remove(listOf(KEY_IV, KEY_CIPHERTEXT))
    }

    companion object {
        const val PREFS_NAME = "sarthi_secure_prefs"
        private const val KEY_IV = "gemini_api_key_iv"
        private const val KEY_CIPHERTEXT = "gemini_api_key_ct"

        fun create(context: Context): EncryptedApiKeyStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return EncryptedApiKeyStore(
                storage = SharedPreferencesKeyValueStore(prefs),
                cipher = AndroidKeyStoreAesCipher(),
            )
        }
    }
}
