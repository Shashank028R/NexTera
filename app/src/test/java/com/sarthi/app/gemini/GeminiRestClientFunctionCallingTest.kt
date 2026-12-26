package com.sarthi.app.gemini

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GeminiRestClientFunctionCallingTest {

    private lateinit var server: MockWebServer
    private lateinit var client: GeminiRestClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = GeminiRestClient(baseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun sendsValidRequestWithoutDeprecatedSamplingParamsAndPreservesThoughtSignature() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "candidates": [{
                        "content": {
                          "role": "model",
                          "parts": [{
                            "functionCall": {
                              "id": "call_abc123",
                              "name": "open_app",
                              "args": {"name": "YouTube"}
                            },
                            "thoughtSignature": "sig_xyz_999"
                          }]
                        }
                      }]
                    }
                    """.trimIndent(),
                ),
        )

        val contents = buildJsonArray {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", "open YouTube") })
                    }
                },
            )
        }

        val result = client.generateNextStep(
            apiKey = "secret-key",
            model = "gemini-3.8-flash",
            systemInstruction = "One tool per turn.",
            contents = contents,
            tools = ToolDeclarations.buildToolsJson(),
        )

        val request = server.takeRequest()
        assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", request.path)
        assertEquals("secret-key", request.getHeader("x-goog-api-key"))
        val requestBody = request.body.readUtf8()
        assertFalse(requestBody.contains("temperature"))
        assertFalse(requestBody.contains("top_p"))
        assertFalse(requestBody.contains("top_k"))
        assertTrue(requestBody.contains("thinkingLevel"))

        assertTrue(result is GenerateStepResult.Success)
        val success = result as GenerateStepResult.Success
        assertEquals(1, success.functionCalls.size)
        assertEquals("call_abc123", success.functionCalls[0].id)
        assertEquals("open_app", success.functionCalls[0].name)
        val returnedSig = success.rawModelContent["parts"]!!.jsonArray[0]
            .jsonObject["thoughtSignature"]!!.jsonPrimitive.content
        assertEquals("sig_xyz_999", returnedSig)
    }

    @Test
    fun http429ReturnsRateLimitedWithRetryAfter() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "4")
                .setBody("""{"error":{"code":429,"message":"Quota exceeded"}}"""),
        )

        val result = client.generateNextStep(
            apiKey = "key",
            model = "gemini-3.8-flash",
            systemInstruction = "sys",
            contents = buildJsonArray {},
            tools = ToolDeclarations.buildToolsJson(),
        )

        assertTrue(result is GenerateStepResult.RateLimited)
        val limited = result as GenerateStepResult.RateLimited
        assertEquals(4L, limited.retryAfterSeconds)
        assertTrue(limited.message.contains("429"))
    }
}
