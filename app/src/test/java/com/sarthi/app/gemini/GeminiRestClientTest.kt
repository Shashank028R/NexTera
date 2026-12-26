package com.sarthi.app.gemini

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GeminiRestClientTest {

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
    fun validKeySendsHeaderNotQueryParamAndSucceeds() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"models":[{"name":"models/gemini-3.8-flash"}]}"""),
        )

        val result = client.testApiKey("test-key-value")

        assertTrue(result is KeyTestResult.Success)
        val success = result as KeyTestResult.Success
        assertEquals(1, success.modelCount)

        val request = server.takeRequest()
        assertEquals("/v1beta/models?pageSize=1", request.path)
        assertEquals("test-key-value", request.getHeader("x-goog-api-key"))
        assertFalse(request.path.orEmpty().contains("test-key-value"))
    }

    @Test
    fun invalidKeyHttp400ReturnsReadableError() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody(
                    """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}""",
                ),
        )

        val result = client.testApiKey("bad-key")

        assertTrue(result is KeyTestResult.Failure)
        val failure = result as KeyTestResult.Failure
        assertEquals(400, failure.httpCode)
        assertTrue(failure.message.contains("Invalid API key"))
        assertTrue(failure.message.contains("API key not valid"))
    }

    @Test
    fun rejectedKeyHttp403ReturnsReadableError() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody(
                    """{"error":{"code":403,"message":"Unrestricted API keys are not allowed.","status":"PERMISSION_DENIED"}}""",
                ),
        )

        val result = client.testApiKey("unrestricted-key")

        assertTrue(result is KeyTestResult.Failure)
        val failure = result as KeyTestResult.Failure
        assertEquals(403, failure.httpCode)
        assertTrue(failure.message.contains("403"))
        assertTrue(failure.message.contains("Unrestricted API keys"))
    }

    @Test
    fun blankKeyFailsWithoutNetworkCall() = runTest {
        val result = client.testApiKey("   ")

        assertTrue(result is KeyTestResult.Failure)
        assertEquals(0, server.requestCount)
    }
}
