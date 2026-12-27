package com.sarthi.app.gemini

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class NanoBananaTest {

    @Test
    fun parsesOutputImageAndStepsAndFormatsChatMarker() {
        val sampleBytes = byteArrayOf(1, 2, 3, 4, 5, 6)
        val b64 = Base64.getEncoder().encodeToString(sampleBytes)
        val client = NanoBananaImageClient()

        val resp1 = """{"output_image":{"mime_type":"image/png","data":"$b64"}}"""
        val r1 = client.parseResponse(resp1, "gemini-nano-banana-2.1") as ImageGenResult.Success
        assertArrayEquals(sampleBytes, r1.bytes)
        assertEquals("image/png", r1.mimeType)

        val resp2 = """
            {"steps":[{"content":[{"type":"text","text":"Here is your image"},{"type":"image","mime_type":"image/jpeg","data":"$b64"}]}]}
        """.trimIndent()
        val r2 = client.parseResponse(resp2, "gemini-nano-banana-2.1") as ImageGenResult.Success
        assertArrayEquals(sampleBytes, r2.bytes)
        assertEquals("image/jpeg", r2.mimeType)
        assertEquals("Here is your image", r2.caption)

        val encoded = NanoBananaImageClient.formatChatMessageWithImage("/tmp/pic.png", "Sunset")
        val parsed = NanoBananaImageClient.parseChatMessageImage(encoded)
        assertEquals("/tmp/pic.png" to "Sunset", parsed)
    }

    @Test
    fun fallsBackOn404ToNextNanoBananaModelAndSendsRevisionHeader() = runTest {
        val server = MockWebServer()
        val sampleBytes = byteArrayOf(9, 8, 7, 6)
        val b64 = Base64.getEncoder().encodeToString(sampleBytes)
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not found"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output_image":{"mime_type":"image/png","data":"$b64"}}"""))
        server.start()
        try {
            val client = NanoBananaImageClient(endpointUrl = server.url("/v1beta/interactions").toString())
            val res = client.generateImage(apiKey = "test-key", prompt = "Minimalist black watch")
            assertTrue(res is ImageGenResult.Success)
            val ok = res as ImageGenResult.Success
            assertEquals("gemini-3.1-flash-image", ok.modelUsed)
            assertArrayEquals(sampleBytes, ok.bytes)

            val req1 = server.takeRequest()
            assertEquals("test-key", req1.getHeader("x-goog-api-key"))
            assertEquals(NanoBananaImageClient.API_REVISION, req1.getHeader("Api-Revision"))
            assertTrue(req1.body.readUtf8().contains("gemini-nano-banana-2.1"))
        } finally {
            server.shutdown()
        }
    }
}
