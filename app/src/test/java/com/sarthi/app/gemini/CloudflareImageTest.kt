package com.sarthi.app.gemini

import com.sarthi.app.data.EncryptedPayload
import com.sarthi.app.data.KeyStoreCipher
import com.sarthi.app.data.KeyValueStore
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class CloudflareImageTest {

    @Test
    fun fluxSchnellJsonBase64ResponseAndBearerHeader() = runTest {
        val server = MockWebServer()
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        val b64 = Base64.getEncoder().encodeToString(fakeJpeg)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"result":{"image":"$b64"},"success":true,"errors":[]}"""),
        )
        server.start()
        try {
            val client = CloudflareImageClient(apiBaseUrl = server.url("/client/v4").toString().trimEnd('/'))
            val res = client.generateImage(
                accountId = "acc_123456",
                apiToken = "cf_tok_secret",
                prompt = "minimalist black watch",
            )
            assertTrue(res is ImageGenResult.Success)
            val ok = res as ImageGenResult.Success
            assertArrayEquals(fakeJpeg, ok.bytes)
            assertEquals("image/jpeg", ok.mimeType)

            val req = server.takeRequest()
            assertEquals("Bearer cf_tok_secret", req.getHeader("Authorization"))
            assertTrue(req.path!!.contains("/accounts/acc_123456/ai/run/@cf/black-forest-labs/flux-1-schnell"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sdxlBinaryResponseIsDecodedCleanly() = runTest {
        val server = MockWebServer()
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 10, 20)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePng)),
        )
        server.start()
        try {
            val client = CloudflareImageClient(apiBaseUrl = server.url("/client/v4").toString().trimEnd('/'))
            val res = client.generateImage(
                accountId = "acc_1",
                apiToken = "tok_1",
                prompt = "mountain night",
                model = "@cf/bytedance/stable-diffusion-xl-lightning",
            )
            assertTrue(res is ImageGenResult.Success)
            val ok = res as ImageGenResult.Success
            assertArrayEquals(fakePng, ok.bytes)
            assertEquals("image/png", ok.mimeType)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun storeEncryptsCredentialsAndMasksToken() {
        val kv = object : KeyValueStore {
            val map = mutableMapOf<String, String>()
            override fun getString(key: String): String? = map[key]
            override fun putStrings(entries: Map<String, String>) {
                map.putAll(entries)
            }
            override fun remove(keys: List<String>) {
                keys.forEach(map::remove)
            }
        }
        val cipher = object : KeyStoreCipher {
            override fun encrypt(plaintext: ByteArray) = EncryptedPayload(byteArrayOf(1, 2), plaintext.reversedArray())
            override fun decrypt(payload: EncryptedPayload) = payload.ciphertext.reversedArray()
        }
        val store = CloudflareImageStore(kv, cipher)
        store.saveCredentials("my_account_id_987654", "super_secret_token_4321")
        val cfg = store.loadConfig()
        assertTrue(cfg.isConfigured)
        assertEquals("••••4321", cfg.maskedToken)
        assertEquals("••••987654", cfg.maskedAccountId)
        assertFalse(kv.map.values.joinToString(" ").contains("super_secret_token_4321"))
        store.clearCredentials()
        assertFalse(store.loadConfig().isConfigured)
    }
}
