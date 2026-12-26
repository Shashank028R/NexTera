package com.sarthi.app.gemini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroundedSearchTest {

    @Test
    fun parsesGroundedAnswerAndDeduplicatesWebSources() {
        val sampleJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {"text": "thinking step", "thought": true},
                      {"text": "Delhi is 21°C and clear today."}
                    ]
                  },
                  "groundingMetadata": {
                    "groundingChunks": [
                      {"web": {"uri": "https://weather.com/delhi", "title": "Weather.com"}},
                      {"web": {"uri": "https://weather.com/delhi", "title": "Weather.com duplicate"}},
                      {"web": {"uri": "https://accuweather.com/delhi", "title": "AccuWeather"}},
                      {"web": {"uri": "javascript:alert(1)", "title": "Bad scheme"}}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = GeminiRestClient().parseGroundedSearchResponse("weather in Delhi", sampleJson)
        assertTrue(result is GroundedSearchResult.Success)
        val ok = result as GroundedSearchResult.Success
        assertEquals("Delhi is 21°C and clear today.", ok.answer)
        assertEquals(2, ok.sources.size)
        assertEquals("Weather.com", ok.sources[0].title)
        assertEquals("https://accuweather.com/delhi", ok.sources[1].uri)
    }

    @Test
    fun handlesResponseWithoutGroundingMetadata() {
        val sampleJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [{"text": "Here is the summary."}]
                  }
                }
              ]
            }
        """.trimIndent()
        val result = GeminiRestClient().parseGroundedSearchResponse("summary", sampleJson)
        assertTrue(result is GroundedSearchResult.Success)
        val ok = result as GroundedSearchResult.Success
        assertEquals("Here is the summary.", ok.answer)
        assertTrue(ok.sources.isEmpty())
    }
}
