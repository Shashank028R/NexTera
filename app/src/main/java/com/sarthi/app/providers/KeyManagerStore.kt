package com.sarthi.app.providers

import android.content.Context
import com.sarthi.app.data.AndroidKeyStoreAesCipher
import com.sarthi.app.data.EncryptedApiKeyStore
import com.sarthi.app.data.KeyStoreCipher
import com.sarthi.app.data.KeyValueStore
import com.sarthi.app.data.SharedPreferencesKeyValueStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID

/**
 * Multi-key manager backed by Android Keystore AES-256-GCM encryption.
 * - Metadata stores ONLY label, provider, last4 characters, enabled & paid flags.
 * - Plaintext keys are encrypted per entry ID and never logged or exposed in UI.
 * - IMPORTANT: Gemini limits are per project, so this manager does NOT rotate
 *   across extra free Gemini keys/projects to bypass quota limits. It returns
 *   at most ONE enabled key per provider.
 */
class KeyManagerStore(
    private val storage: KeyValueStore,
    private val cipher: KeyStoreCipher,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun listKeys(): List<ManagedKeyEntry> {
        val raw = storage.getString(KEY_METADATA_LIST) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<ManagedKeyEntry>>(raw)
        }.getOrDefault(emptyList())
    }

    fun addKey(
        provider: ProviderType,
        label: String,
        rawApiKey: String,
        isPaid: Boolean = provider.isPaidByDefault,
    ): ManagedKeyEntry {
        val trimmed = rawApiKey.trim()
        require(trimmed.length >= 4) { "API key is too short." }
        val cleanLabel = label.trim().ifEmpty { "${provider.displayName} key" }
        val last4 = trimmed.takeLast(4)
        val id = UUID.randomUUID().toString()
        val payload = cipher.encrypt(trimmed.toByteArray(Charsets.UTF_8))
        val enc = Base64.getEncoder()
        storage.putStrings(
            mapOf(
                ivKey(id) to enc.encodeToString(payload.iv),
                ctKey(id) to enc.encodeToString(payload.ciphertext),
            ),
        )
        val entry = ManagedKeyEntry(
            id = id,
            provider = provider,
            label = cleanLabel,
            last4 = last4,
            isEnabled = true,
            isPaid = isPaid,
            createdAtMs = clockMs(),
        )
        saveMetadata(listKeys() + entry)
        return entry
    }

    fun setKeyEnabled(id: String, enabled: Boolean) {
        saveMetadata(listKeys().map { if (it.id == id) it.copy(isEnabled = enabled) else it })
    }

    fun setKeyPaid(id: String, isPaid: Boolean) {
        saveMetadata(listKeys().map { if (it.id == id) it.copy(isPaid = isPaid) else it })
    }

    fun renameKey(id: String, newLabel: String) {
        val clean = newLabel.trim()
        if (clean.isEmpty()) return
        saveMetadata(listKeys().map { if (it.id == id) it.copy(label = clean) else it })
    }

    fun deleteKey(id: String) {
        storage.remove(listOf(ivKey(id), ctKey(id)))
        saveMetadata(listKeys().filterNot { it.id == id })
    }

    fun loadSecret(id: String): String? {
        val ivB64 = storage.getString(ivKey(id)) ?: return null
        val ctB64 = storage.getString(ctKey(id)) ?: return null
        return runCatching {
            val dec = Base64.getDecoder()
            val payload = com.sarthi.app.data.EncryptedPayload(
                iv = dec.decode(ivB64),
                ciphertext = dec.decode(ctB64),
            )
            String(cipher.decrypt(payload), Charsets.UTF_8)
        }.getOrNull()
    }

    /**
     * Returns strictly the FIRST enabled key for [provider] and its decrypted secret.
     * Deliberately does NOT rotate across multiple free Gemini keys/projects.
     */
    fun activeKeyFor(provider: ProviderType): Pair<ManagedKeyEntry, String>? {
        val entry = listKeys().firstOrNull { it.provider == provider && it.isEnabled } ?: return null
        val secret = loadSecret(entry.id)?.takeIf { it.isNotBlank() } ?: return null
        return entry to secret
    }

    fun migrateLegacyGeminiKeyIfNeeded(legacyStore: EncryptedApiKeyStore) {
        if (listKeys().any { it.provider == ProviderType.GEMINI }) return
        val legacyKey = legacyStore.loadKey()?.takeIf { it.length >= 4 } ?: return
        addKey(
            provider = ProviderType.GEMINI,
            label = "Gemini (primary)",
            rawApiKey = legacyKey,
            isPaid = false,
        )
    }

    fun loadJobModelConfig(): JobModelConfig {
        val raw = storage.getString(KEY_JOB_MODELS) ?: return JobModelConfig()
        return runCatching {
            json.decodeFromString<JobModelConfig>(raw)
        }.getOrDefault(JobModelConfig())
    }

    fun saveJobModelConfig(config: JobModelConfig) {
        storage.putStrings(mapOf(KEY_JOB_MODELS to json.encodeToString(config)))
    }

    private fun saveMetadata(entries: List<ManagedKeyEntry>) {
        storage.putStrings(mapOf(KEY_METADATA_LIST to json.encodeToString(entries)))
    }

    private fun ivKey(id: String) = "km_iv_$id"
    private fun ctKey(id: String) = "km_ct_$id"

    companion object {
        const val PREFS_NAME = "nextera_key_manager_prefs"
        private const val KEY_METADATA_LIST = "managed_keys_meta"
        private const val KEY_JOB_MODELS = "job_model_config"

        fun create(context: Context): KeyManagerStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val store = KeyManagerStore(
                storage = SharedPreferencesKeyValueStore(prefs),
                cipher = AndroidKeyStoreAesCipher(),
            )
            store.migrateLegacyGeminiKeyIfNeeded(EncryptedApiKeyStore.create(context))
            return store
        }
    }
}
