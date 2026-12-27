package com.sarthi.app.providers

import com.sarthi.app.data.EncryptedPayload
import com.sarthi.app.data.KeyStoreCipher
import com.sarthi.app.data.KeyValueStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryKvStore : KeyValueStore {
    val data = mutableMapOf<String, String>()
    override fun getString(key: String): String? = data[key]
    override fun putStrings(entries: Map<String, String>) {
        data.putAll(entries)
    }
    override fun remove(keys: List<String>) {
        keys.forEach(data::remove)
    }
}

private class FakeCipher : KeyStoreCipher {
    override fun encrypt(plaintext: ByteArray): EncryptedPayload =
        EncryptedPayload(iv = byteArrayOf(1, 2, 3, 4), ciphertext = plaintext.reversedArray())
    override fun decrypt(payload: EncryptedPayload): ByteArray =
        payload.ciphertext.reversedArray()
}

private class FakeProviderClient(
    override val provider: ProviderType,
    private val responder: (model: String, apiKey: String) -> UnifiedResponse,
) : LlmProviderClient {
    val calls = mutableListOf<Pair<String, String>>()
    override suspend fun testKey(apiKey: String, model: String?): KeyValidationResult =
        KeyValidationResult.Valid("ok")
    override suspend fun generate(
        apiKey: String,
        model: String,
        systemPrompt: String,
        messages: List<UnifiedChatMessage>,
        tools: List<UnifiedToolSpec>,
    ): UnifiedResponse {
        calls.add(model to apiKey)
        return responder(model, apiKey)
    }
}

class Phase18Test {

    private fun newKeyManager(): KeyManagerStore =
        KeyManagerStore(InMemoryKvStore(), FakeCipher(), clockMs = { 100L })

    @Test
    fun keyManagerStoresEncryptedShowsOnlyLast4AndNeverRotatesFreeGeminiKeys() {
        val kv = InMemoryKvStore()
        val km = KeyManagerStore(kv, FakeCipher(), clockMs = { 100L })

        val k1 = km.addKey(ProviderType.GEMINI, "Project A", "test-gem-key-1111", isPaid = false)
        km.addKey(ProviderType.GEMINI, "Project B", "test-gem-key-2222", isPaid = false)

        // Metadata exposes only last 4 chars, never plaintext.
        assertEquals("1111", k1.last4)
        assertEquals("••••1111", k1.maskedDisplay())
        val rawMeta = kv.data.values.joinToString(" ")
        assertFalse(rawMeta.contains("test-gem-key-1111"))
        assertFalse(rawMeta.contains("test-gem-key-2222"))

        // Active key returns strictly ONE enabled key for Gemini.
        assertEquals("test-gem-key-1111", km.activeKeyFor(ProviderType.GEMINI)?.second)

        // Disable first key -> manager switches to the single remaining enabled key.
        km.setKeyEnabled(k1.id, false)
        assertEquals("test-gem-key-2222", km.activeKeyFor(ProviderType.GEMINI)?.second)

        // Delete remaining key -> null.
        val k2Id = km.listKeys().first { it.id != k1.id }.id
        km.deleteKey(k2Id)
        assertNull(km.activeKeyFor(ProviderType.GEMINI))
    }

    @Test
    fun simulated429RespectsRetryDelayThenSwitchesModelThenProvider() = runTest {
        val km = newKeyManager()
        km.addKey(ProviderType.GEMINI, "Gem", "fake-gem-aaaa", isPaid = false)
        km.addKey(ProviderType.OPENAI, "OAI", "fake-oai-bbbb", isPaid = true)

        val delays = mutableListOf<Long>()
        val gem = FakeProviderClient(ProviderType.GEMINI) { model, _ ->
            if (model == "gemini-3.5-flash-lite") {
                UnifiedResponse.RateLimited(ProviderType.GEMINI, model, retryAfterMs = 1_200L, "429")
            } else {
                UnifiedResponse.RateLimited(ProviderType.GEMINI, model, retryAfterMs = 800L, "429")
            }
        }
        val oai = FakeProviderClient(ProviderType.OPENAI) { model, _ ->
            UnifiedResponse.Success("Hello from OpenAI", provider = ProviderType.OPENAI, model = model)
        }
        val router = ProviderRouter(
            keyManager = km,
            clients = mapOf(ProviderType.GEMINI to gem, ProviderType.OPENAI to oai),
            delayFn = { ms -> delays.add(ms) },
        )

        // 1. User declines paid switch -> stops cleanly without calling OpenAI!
        val declined = router.route(
            job = JobRole.CHAT,
            systemPrompt = "sys",
            messages = listOf(UnifiedChatMessage("user", "hi")),
            confirmPaidSwitch = { _, _, _ -> false },
        )
        assertNull(declined.success)
        assertTrue(declined.paidSwitchDeclined)
        assertTrue(oai.calls.isEmpty())
        assertEquals(listOf(1_200L, 800L), delays)

        // 2. User approves paid switch -> succeeds on OpenAI and announces switch!
        val approved = router.route(
            job = JobRole.CHAT,
            systemPrompt = "sys",
            messages = listOf(UnifiedChatMessage("user", "hi")),
            confirmPaidSwitch = { _, _, _ -> true },
        )
        assertNotNull(approved.success)
        assertEquals(ProviderType.OPENAI, approved.success?.provider)
        assertTrue(approved.activeNotice.contains("Gemini → OpenAI"))
        assertTrue(approved.activeNotice.contains("gpt-4o-mini"))
    }

    @Test
    fun invalidKeySkipsRemainingModelsAndNeverLeaksSecret() = runTest {
        val km = newKeyManager()
        km.addKey(ProviderType.GEMINI, "BadGem", "secret-invalid-9999", isPaid = false)
        val gem = FakeProviderClient(ProviderType.GEMINI) { _, _ ->
            UnifiedResponse.InvalidKey(ProviderType.GEMINI, "HTTP 401")
        }
        val router = ProviderRouter(
            keyManager = km,
            clients = mapOf(ProviderType.GEMINI to gem),
            delayFn = {},
        )
        val res = router.route(
            job = JobRole.CHAT,
            systemPrompt = "sys",
            messages = listOf(UnifiedChatMessage("user", "hello")),
        )
        assertNull(res.success)
        assertEquals(1, gem.calls.size) // did not waste calls on second model with same bad key
        assertNotNull(res.exhaustedReason)
        assertTrue(res.exhaustedReason!!.contains("invalid API key"))
        assertFalse(res.exhaustedReason!!.contains("secret-invalid-9999"))
    }

    @Test
    fun allExhaustedReturnsClearActionableMessage() = runTest {
        val km = newKeyManager()
        km.addKey(ProviderType.GEMINI, "Gem", "fake-gem-0001", isPaid = false)
        km.addKey(ProviderType.OPENAI, "OAI", "fake-oai-0002", isPaid = false)

        val gem = FakeProviderClient(ProviderType.GEMINI) { m, _ ->
            UnifiedResponse.RateLimited(ProviderType.GEMINI, m, 100L, "429")
        }
        val oai = FakeProviderClient(ProviderType.OPENAI) { m, _ ->
            UnifiedResponse.RateLimited(ProviderType.OPENAI, m, 100L, "429")
        }
        val router = ProviderRouter(
            keyManager = km,
            clients = mapOf(ProviderType.GEMINI to gem, ProviderType.OPENAI to oai),
            delayFn = {},
        )
        val res = router.route(
            job = JobRole.PLANNER,
            systemPrompt = "sys",
            messages = listOf(UnifiedChatMessage("user", "plan")),
        )
        assertNull(res.success)
        assertNotNull(res.exhaustedReason)
        assertTrue(res.exhaustedReason!!.contains("Gemini"))
        assertTrue(res.exhaustedReason!!.contains("OpenAI"))
        assertTrue(res.exhaustedReason!!.contains("429"))
    }

    @Test
    fun providerSwitchMidChatNeverRepeatsAlreadyExecutedAction() = runTest {
        val km = newKeyManager()
        km.addKey(ProviderType.GEMINI, "Gem", "fake-gem-1111", isPaid = false)
        km.addKey(ProviderType.OPENAI, "OAI", "fake-oai-2222", isPaid = false)

        val alreadyRun = UnifiedToolCall(
            id = "c1",
            name = "open_app",
            argsJson = buildJsonObject { put("name", "YouTube") },
        )
        val nextAction = UnifiedToolCall(
            id = "c2",
            name = "scroll",
            argsJson = buildJsonObject { put("direction", "down") },
        )
        val gem = FakeProviderClient(ProviderType.GEMINI) { m, _ ->
            UnifiedResponse.RateLimited(ProviderType.GEMINI, m, 0L, "429")
        }
        val oai = FakeProviderClient(ProviderType.OPENAI) { m, _ ->
            UnifiedResponse.Success(
                text = "Continuing",
                toolCalls = listOf(alreadyRun, nextAction),
                provider = ProviderType.OPENAI,
                model = m,
            )
        }
        val router = ProviderRouter(
            keyManager = km,
            clients = mapOf(ProviderType.GEMINI to gem, ProviderType.OPENAI to oai),
            delayFn = {},
        )
        val res = router.route(
            job = JobRole.PLANNER,
            systemPrompt = "sys",
            messages = listOf(UnifiedChatMessage("user", "continue")),
            alreadyExecutedActionKeys = setOf(alreadyRun.actionKey()),
        )
        assertNotNull(res.success)
        assertEquals(1, res.skippedDuplicateActions)
        assertEquals(listOf(nextAction), res.filteredToolCalls)
    }
}
