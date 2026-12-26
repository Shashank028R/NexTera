package com.sarthi.app.gemini

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class KeyTestResult {
    data class Success(val message: String, val modelCount: Int) : KeyTestResult()
    data class Failure(val message: String, val httpCode: Int? = null) : KeyTestResult()
}

@Serializable
private data class ListModelsResponse(
    val models: List<ModelSummary> = emptyList(),
)

@Serializable
private data class ModelSummary(
    val name: String = "",
)

@Serializable
private data class GeminiErrorEnvelope(
    val error: GeminiErrorBody? = null,
)

@Serializable
private data class GeminiErrorBody(
    val code: Int? = null,
    val message: String? = null,
    val status: String? = null,
)

class GeminiRestClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val client: OkHttpClient = defaultOkHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Makes a lightweight authenticated REST call to GET /v1beta/models?pageSize=1
     * using the x-goog-api-key header (never in the URL query string).
     * Consumes zero generation tokens.
     */
    suspend fun testApiKey(apiKey: String): KeyTestResult = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext KeyTestResult.Failure("Enter an API key first.")
        }

        val url = "${baseUrl.trimEnd('/')}/v1beta/models?pageSize=1"
        val request = Request.Builder()
            .url(url)
            .get()
            .header(API_KEY_HEADER, trimmedKey)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val parsed = runCatching {
                        json.decodeFromString<ListModelsResponse>(bodyString)
                    }.getOrNull()
                    val count = parsed?.models?.size ?: 0
                    KeyTestResult.Success(
                        message = "API key is valid. Connected to the Gemini API.",
                        modelCount = count,
                    )
                } else {
                    KeyTestResult.Failure(
                        message = formatHttpError(response.code, bodyString),
                        httpCode = response.code,
                    )
                }
            }
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "Unable to reach server."
            KeyTestResult.Failure("Network error: $detail Check your internet connection.")
        }
    }

    private fun formatHttpError(code: Int, bodyString: String): String {
        val apiError = runCatching {
            json.decodeFromString<GeminiErrorEnvelope>(bodyString).error
        }.getOrNull()
        val detail = apiError?.message?.trim().orEmpty()
        val status = apiError?.status?.trim().orEmpty()

        return when (code) {
            400 -> {
                if (status.equals("INVALID_ARGUMENT", ignoreCase = true) ||
                    detail.contains("API key", ignoreCase = true)
                ) {
                    "Invalid API key (HTTP 400). ${detail.ifEmpty { "Check the key copied from Google AI Studio." }}"
                } else {
                    "Bad request (HTTP 400). ${detail.ifEmpty { "Check your API key and try again." }}"
                }
            }

            401, 403 -> {
                "API key rejected (HTTP $code). ${
                    detail.ifEmpty {
                        "Verify the key is active, restricted properly (auth keys are default in AI Studio), and enabled for the Gemini API."
                    }
                }"
            }

            429 -> "Rate limit or quota exceeded (HTTP 429). Wait a moment and try again."
            else -> "Gemini API returned HTTP $code.${if (detail.isNotEmpty()) " $detail" else ""}"
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val API_KEY_HEADER = "x-goog-api-key"

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
