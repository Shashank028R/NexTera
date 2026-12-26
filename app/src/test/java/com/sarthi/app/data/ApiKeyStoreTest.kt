package com.sarthi.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private class InMemoryKeyValueStore : KeyValueStore {
    val data = mutableMapOf<String, String>()

    override fun getString(key: String): String? = data[key]

    override fun putStrings(entries: Map<String, String>) {
        data.putAll(entries)
    }

    override fun remove(keys: List<String>) {
        keys.forEach(data::remove)
    }
}

private class SoftwareAesGcmCipher : KeyStoreCipher {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()

    override fun encrypt(plaintext: ByteArray): EncryptedPayload {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return EncryptedPayload(iv = cipher.iv, ciphertext = cipher.doFinal(plaintext))
    }

    override fun decrypt(payload: EncryptedPayload): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, payload.iv))
        return cipher.doFinal(payload.ciphertext)
    }
}

class ApiKeyStoreTest {

    @Test
    fun saveLoadAndPersistEncryptedKey() {
        val storage = InMemoryKeyValueStore()
        val cipher = SoftwareAesGcmCipher()
        val store = EncryptedApiKeyStore(storage, cipher)

        assertFalse(store.hasKey())
        assertNull(store.loadKey())

        store.saveKey("  dummy-test-key-12345  ")
        assertTrue(store.hasKey())

        // Verify plaintext is not stored in preferences.
        assertFalse(storage.data.values.any { it.contains("dummy-test-key-12345") })
        assertNotEquals("dummy-test-key-12345", storage.data["gemini_api_key_ct"])

        // Recreate store backed by same storage and key (simulating app restart).
        val restartedStore = EncryptedApiKeyStore(storage, cipher)
        assertTrue(restartedStore.hasKey())
        assertEquals("dummy-test-key-12345", restartedStore.loadKey())
    }

    @Test
    fun clearRemovesStoredKey() {
        val storage = InMemoryKeyValueStore()
        val store = EncryptedApiKeyStore(storage, SoftwareAesGcmCipher())

        store.saveKey("dummy-key")
        assertTrue(store.hasKey())

        store.clearKey()
        assertFalse(store.hasKey())
        assertNull(store.loadKey())
        assertTrue(storage.data.isEmpty())
    }

    @Test
    fun corruptedCiphertextReturnsNull() {
        val storage = InMemoryKeyValueStore()
        val store = EncryptedApiKeyStore(storage, SoftwareAesGcmCipher())

        storage.putStrings(
            mapOf(
                "gemini_api_key_iv" to "AAECAwQFBgcICQoLDA0ODw==",
                "gemini_api_key_ct" to "bm90LXZhbGlkLWNpcGhlcnRleHQ=",
            ),
        )
        assertTrue(store.hasKey())
        assertNull(store.loadKey())
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankKeyRejected() {
        val store = EncryptedApiKeyStore(InMemoryKeyValueStore(), SoftwareAesGcmCipher())
        store.saveKey("   ")
    }
}
