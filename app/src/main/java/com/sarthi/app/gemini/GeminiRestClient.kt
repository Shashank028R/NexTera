package com.sarthi.app.gemini

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class KeyTestResult {
    data class Success(val message: String, val modelCount: Int) : KeyTestResult()
    data class Failure(val message: String, val httpCode: Int? = null) : KeyTestResult()
}

data class GeminiToolCall(
    val id: String? = null,
    val name: String,
    val args: JsonObject = JsonObject(emptyMap()),
)

sealed class GenerateStepResult {
    /**
     * [rawModelContent] preserves the exact model JSON turn returned by Gemini
     * (including any `thoughtSignature`, `thought`, or `functionCall.id` fields).
     */
    data class Success(
        val rawModelContent: JsonObject,
        val functionCalls: List<GeminiToolCall>,
        val text: String?,
    ) : GenerateStepResult()

    data class RateLimited(
        val message: String,
        val retryAfterSeconds: Long? = null,
    ) : GenerateStepResult()

    data class Error(
        val message: String,
        val httpCode: Int? = null,
        val isTimeout: Boolean = false,
        val isTransient: Boolean = false,
    ) : GenerateStepResult()
}

data class GroundedSource(
    val title: String,
    val uri: String,
)

sealed class GroundedSearchResult {
    data class Success(
        val query: String,
        val answer: String,
        val sources: List<GroundedSource>,
    ) : GroundedSearchResult()

    data class Failure(
        val message: String,
        val httpCode: Int? = null,
        val isRetryable: Boolean = false,
    ) : GroundedSearchResult()
}

sealed class StreamChatEvent {
    data class Delta(val text: String) : StreamChatEvent()
    data class ModelSwitched(val model: String, val reason: String) : StreamChatEvent()
    data class Completed(val fullText: String, val modelUsed: String) : StreamChatEvent()
    data class Error(val message: String) : StreamChatEvent()
}

interface GeminiPlannerClient {
    suspend fun generateNextStep(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JsonArray,
        tools: JsonArray,
    ): GenerateStepResult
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
    private val thinkingLevelOverride: String? = null,
) : GeminiPlannerClient {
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

    /**
     * Calls POST /v1beta/models/{model}:generateContent with function declarations.
     * Omits deprecated sampling parameters (temperature, top_p, top_k).
     * Preserves the raw model Content object so thoughtSignature metadata round-trips cleanly.
     */
    override suspend fun generateNextStep(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JsonArray,
        tools: JsonArray,
    ): GenerateStepResult = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext GenerateStepResult.Error("API key is not configured.")
        }

        val payload = buildGenerateRequest(
            systemInstruction = systemInstruction,
            contents = contents,
            tools = tools,
            thinkingLevel = preferredThinkingLevel(model),
        )
        val firstAttempt = executeGenerateContent(trimmedKey, model, payload)

        // If a custom/older model rejects thinkingConfig, retry once without it.
        if (firstAttempt is GenerateStepResult.Error &&
            firstAttempt.httpCode == 400 &&
            firstAttempt.message.contains("thinking", ignoreCase = true) &&
            preferredThinkingLevel(model) != null
        ) {
            val retryPayload = buildGenerateRequest(
                systemInstruction = systemInstruction,
                contents = contents,
                tools = tools,
                thinkingLevel = null,
            )
            return@withContext executeGenerateContent(trimmedKey, model, retryPayload)
        }

        firstAttempt
    }

    /**
     * Searches multiple live web sources using Gemini Google Search grounding
     * (`tools: [{"googleSearch": {}}]`) and returns the synthesized answer plus
     * clickable source titles/URLs from `groundingMetadata.groundingChunks`.
     */
    suspend fun searchWebGrounded(
        apiKey: String,
        query: String,
        model: String = DEFAULT_PLANNER_MODEL,
        fallbackModel: String = FALLBACK_PLANNER_MODEL,
    ): GroundedSearchResult = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        val cleanQuery = query.trim()
        if (trimmedKey.isEmpty()) return@withContext GroundedSearchResult.Failure("API key is not configured.")
        if (cleanQuery.isEmpty()) return@withContext GroundedSearchResult.Failure("Search query is empty.")

        val payload = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(
                        buildJsonObject {
                            put(
                                "text",
                                "Search multiple reliable web sources for the user's query and answer clearly and concisely in 3 to 6 short lines. Include key facts, dates, or comparisons. Do not use markdown asterisks.",
                            )
                        },
                    )
                }
            }
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", cleanQuery) })
                        }
                    },
                )
            }
            putJsonArray("tools") {
                add(
                    buildJsonObject {
                        putJsonObject("googleSearch") {}
                    },
                )
            }
            putJsonObject("generationConfig") {
                putJsonObject("thinkingConfig") {
                    put("thinkingLevel", "low")
                }
            }
        }

        val first = executeGroundedSearch(trimmedKey, model, cleanQuery, payload)
        if (first is GroundedSearchResult.Failure &&
            first.isRetryable &&
            fallbackModel.isNotBlank() &&
            fallbackModel != model
        ) {
            return@withContext executeGroundedSearch(trimmedKey, fallbackModel, cleanQuery, payload)
        }
        first
    }

    private fun executeGroundedSearch(
        apiKey: String,
        model: String,
        query: String,
        payload: JsonObject,
    ): GroundedSearchResult {
        RequestCounter.recordRequest()
        val url = "${baseUrl.trimEnd('/')}/v1beta/models/$model:generateContent"
        val body = json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header(API_KEY_HEADER, apiKey)
            .header("Content-Type", "application/json")
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use GroundedSearchResult.Failure(
                        message = formatHttpError(response.code, bodyString),
                        httpCode = response.code,
                        isRetryable = response.code == 429 || response.code in 500..504,
                    )
                }
                parseGroundedSearchResponse(query, bodyString)
            }
        } catch (e: java.net.SocketTimeoutException) {
            GroundedSearchResult.Failure(
                message = "Timed out searching the web with $model.",
                isRetryable = true,
            )
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "Unable to reach server."
            GroundedSearchResult.Failure("Network error: $detail", isRetryable = false)
        }
    }

    /**
     * Streams chat replies using `POST /v1beta/models/{model}:streamGenerateContent?alt=sse`.
     * Automatically falls back to [fallbackModel] on HTTP 429 / 5xx / timeout before emitting deltas.
     */
    fun streamChatReply(
        apiKey: String,
        model: String,
        fallbackModel: String,
        systemInstruction: String,
        contents: JsonArray,
    ): kotlinx.coroutines.flow.Flow<StreamChatEvent> = kotlinx.coroutines.flow.channelFlow {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            send(StreamChatEvent.Error("API key is not configured."))
            return@channelFlow
        }

        val payload = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", systemInstruction) })
                }
            }
            put("contents", contents)
            val think = preferredThinkingLevel(model)
            if (think != null) {
                putJsonObject("generationConfig") {
                    putJsonObject("thinkingConfig") {
                        put("thinkingLevel", think)
                    }
                }
            }
        }

        val first = runSseStream(trimmedKey, model, payload) { chunk -> send(StreamChatEvent.Delta(chunk)) }
        if (first.shouldFallback && fallbackModel.isNotBlank() && fallbackModel != model) {
            send(StreamChatEvent.ModelSwitched(fallbackModel, first.errorMessage ?: "Fallback triggered"))
            val fbPayload = buildJsonObject {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", systemInstruction) })
                    }
                }
                put("contents", contents)
                val fbThink = preferredThinkingLevel(fallbackModel)
                if (fbThink != null) {
                    putJsonObject("generationConfig") {
                        putJsonObject("thinkingConfig") {
                            put("thinkingLevel", fbThink)
                        }
                    }
                }
            }
            val second = runSseStream(trimmedKey, fallbackModel, fbPayload) { chunk -> send(StreamChatEvent.Delta(chunk)) }
            if (second.errorMessage != null) {
                send(StreamChatEvent.Error(second.errorMessage))
            } else {
                send(StreamChatEvent.Completed(second.fullText, fallbackModel))
            }
        } else if (first.errorMessage != null) {
            send(StreamChatEvent.Error(first.errorMessage))
        } else {
            send(StreamChatEvent.Completed(first.fullText, model))
        }
    }

    private data class SseOutcome(
        val fullText: String,
        val errorMessage: String? = null,
        val shouldFallback: Boolean = false,
    )

    private suspend fun runSseStream(
        apiKey: String,
        model: String,
        payload: JsonObject,
        onDelta: suspend (String) -> Unit,
    ): SseOutcome = withContext(Dispatchers.IO) {
        RequestCounter.recordRequest()
        val url = "${baseUrl.trimEnd('/')}/v1beta/models/$model:streamGenerateContent?alt=sse"
        val body = json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header(API_KEY_HEADER, apiKey)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .build()

        val call = client.newCall(request)
        val acc = StringBuilder()
        var emittedAny = false
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    val retryable = response.code == 429 || response.code in 500..504
                    return@withContext SseOutcome(
                        fullText = "",
                        errorMessage = formatHttpError(response.code, errBody),
                        shouldFallback = retryable,
                    )
                }
                val source = response.body?.source()
                    ?: return@withContext SseOutcome("", "Empty streaming response.")
                while (!source.exhausted()) {
                    if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) {
                        call.cancel()
                        break
                    }
                    val line = source.readUtf8Line() ?: break
                    val chunk = parseSseDataLine(line)
                    if (!chunk.isNullOrEmpty()) {
                        emittedAny = true
                        acc.append(chunk)
                        onDelta(chunk)
                    }
                }
                SseOutcome(fullText = acc.toString())
            }
        } catch (e: java.net.SocketTimeoutException) {
            SseOutcome(
                fullText = acc.toString(),
                errorMessage = "Timed out waiting for $model.",
                shouldFallback = !emittedAny,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            call.cancel()
            throw e
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "Unable to reach server."
            SseOutcome(fullText = acc.toString(), errorMessage = "Network error: $detail")
        }
    }

    internal fun parseSseDataLine(line: String): String? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return null
        val jsonPayload = trimmed.removePrefix("data:").trim()
        if (jsonPayload.isEmpty() || jsonPayload == "[DONE]") return null
        return runCatching {
            val root = json.parseToJsonElement(jsonPayload).jsonObject
            val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject?.get("parts")?.jsonArray ?: return null
            parts.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                if (obj["thought"]?.jsonPrimitive?.contentOrNull == "true") return@mapNotNull null
                obj["text"]?.jsonPrimitive?.contentOrNull
            }.joinToString("").takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    suspend fun summarizeChatHistory(
        apiKey: String,
        existingSummary: String,
        oldTurnsText: String,
        model: String = DEFAULT_PLANNER_MODEL,
    ): String? = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || oldTurnsText.isBlank()) return@withContext null
        RequestCounter.recordRequest()
        val prompt = buildString {
            if (existingSummary.isNotBlank()) {
                append("Existing summary:\n$existingSummary\n\n")
            }
            append("Add these older turns into a concise factual summary (max 6 short bullet lines):\n$oldTurnsText")
        }
        val payload = buildJsonObject {
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") { add(buildJsonObject { put("text", prompt) }) }
                    },
                )
            }
            putJsonObject("generationConfig") {
                putJsonObject("thinkingConfig") { put("thinkingLevel", "low") }
            }
        }
        val url = "${baseUrl.trimEnd('/')}/v1beta/models/$model:generateContent"
        val request = Request.Builder()
            .url(url)
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .header(API_KEY_HEADER, apiKey.trim())
            .header("Content-Type", "application/json")
            .build()
        runCatching {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                    ?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                    ?.joinToString("\n")?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    internal fun parseGroundedSearchResponse(query: String, bodyString: String): GroundedSearchResult {
        return runCatching {
            val root = json.parseToJsonElement(bodyString).jsonObject
            val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return GroundedSearchResult.Failure("No search answer returned.")
            val parts = candidate["content"]?.jsonObject?.get("parts")?.jsonArray ?: buildJsonArray {}
            val answer = parts.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                if (obj["thought"]?.jsonPrimitive?.contentOrNull == "true") return@mapNotNull null
                obj["text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }.joinToString("\n").trim()

            if (answer.isEmpty()) {
                return GroundedSearchResult.Failure("Search returned an empty answer.")
            }

            val seenUris = mutableSetOf<String>()
            val sources = mutableListOf<GroundedSource>()
            val chunks = candidate["groundingMetadata"]?.jsonObject?.get("groundingChunks")?.jsonArray
            chunks?.forEach { chunkEl ->
                val web = (chunkEl as? JsonObject)?.get("web")?.jsonObject ?: return@forEach
                val uri = web["uri"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (!uri.startsWith("https://") && !uri.startsWith("http://")) return@forEach
                if (!seenUris.add(uri)) return@forEach
                val title = web["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifEmpty { uri.removePrefix("https://").removePrefix("http://").substringBefore("/") }
                sources.add(GroundedSource(title = title.take(40), uri = uri))
            }

            GroundedSearchResult.Success(
                query = query,
                answer = answer,
                sources = sources.take(6),
            )
        }.getOrElse { error ->
            GroundedSearchResult.Failure("Failed to parse search response: ${error.javaClass.simpleName}")
        }
    }

    private fun buildGenerateRequest(
        systemInstruction: String,
        contents: JsonArray,
        tools: JsonArray,
        thinkingLevel: String?,
    ): JsonObject = buildJsonObject {
        putJsonObject("systemInstruction") {
            putJsonArray("parts") {
                add(buildJsonObject { put("text", systemInstruction) })
            }
        }
        put("contents", contents)
        put("tools", tools)
        if (thinkingLevel != null) {
            putJsonObject("generationConfig") {
                putJsonObject("thinkingConfig") {
                    put("thinkingLevel", thinkingLevel)
                }
            }
        }
    }

    private fun executeGenerateContent(
        apiKey: String,
        model: String,
        payload: JsonObject,
    ): GenerateStepResult {
        RequestCounter.recordRequest()
        val url = "${baseUrl.trimEnd('/')}/v1beta/models/$model:generateContent"
        val body = json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header(API_KEY_HEADER, apiKey)
            .header("Content-Type", "application/json")
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (response.code == 429) {
                    val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                    return@use GenerateStepResult.RateLimited(
                        message = formatHttpError(429, bodyString),
                        retryAfterSeconds = retryAfter,
                    )
                }
                if (!response.isSuccessful) {
                    return@use GenerateStepResult.Error(
                        message = formatHttpError(response.code, bodyString),
                        httpCode = response.code,
                        isTransient = response.code == 500 || response.code == 503 || response.code == 504,
                    )
                }
                parseGenerateResponse(bodyString)
            }
        } catch (e: java.net.SocketTimeoutException) {
            GenerateStepResult.Error(
                message = "Timed out waiting for $model.",
                isTimeout = true,
                isTransient = true,
            )
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "Unable to reach server."
            GenerateStepResult.Error("Network error: $detail Check your internet connection.")
        }
    }

    private fun parseGenerateResponse(bodyString: String): GenerateStepResult {
        return runCatching {
            val root = json.parseToJsonElement(bodyString).jsonObject
            val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return GenerateStepResult.Error("Gemini returned no candidates.")
            val contentObj = candidate["content"]?.jsonObject
                ?: return GenerateStepResult.Error("Gemini returned an empty response.")
            val parts = contentObj["parts"]?.jsonArray ?: buildJsonArray {}

            val calls = mutableListOf<GeminiToolCall>()
            val texts = mutableListOf<String>()

            for (partElement in parts) {
                val partObj = partElement as? JsonObject ?: continue
                val fc = partObj["functionCall"]?.jsonObject
                if (fc != null) {
                    val name = fc["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (name.isNotEmpty()) {
                        val id = fc["id"]?.jsonPrimitive?.contentOrNull
                        val args = fc["args"]?.jsonObject ?: JsonObject(emptyMap())
                        calls.add(GeminiToolCall(id = id, name = name, args = args))
                    }
                } else {
                    val isThought = partObj["thought"]?.jsonPrimitive?.contentOrNull == "true"
                    if (!isThought) {
                        partObj["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(texts::add)
                    }
                }
            }

            // Ensure role is explicitly "model" when replayed in multi-turn contents.
            val normalizedContent = if (contentObj.containsKey("role")) {
                contentObj
            } else {
                buildJsonObject {
                    put("role", "model")
                    contentObj.forEach { (k, v) -> put(k, v) }
                }
            }

            GenerateStepResult.Success(
                rawModelContent = normalizedContent,
                functionCalls = calls,
                text = texts.joinToString("\n").takeIf { it.isNotBlank() },
            )
        }.getOrElse { error ->
            GenerateStepResult.Error("Failed to parse Gemini response: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun preferredThinkingLevel(model: String): String? {
        val requested = thinkingLevelOverride?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val supportsThinking = model.startsWith("gemini-3.5") ||
            model.startsWith("gemini-3.6") ||
            model.startsWith("gemini-3.8") ||
            model.startsWith("gemini-4")
        if (!supportsThinking) return null

        val chosen = requested ?: DEFAULT_THINKING_LEVEL
        // gemini-3.8 and gemini-4 reject "minimal" with HTTP 400; clamp safely to "low".
        if (chosen == "minimal" && (model.startsWith("gemini-3.8") || model.startsWith("gemini-4"))) {
            return "low"
        }
        return chosen.takeIf { it in setOf("minimal", "low", "medium", "high") } ?: DEFAULT_THINKING_LEVEL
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
                    "Invalid API key or request (HTTP 400). ${detail.ifEmpty { "Check the key copied from Google AI Studio." }}"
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

            429 -> "Rate limit or quota exceeded (HTTP 429). ${detail.ifEmpty { "Wait a moment and try again." }}"
            else -> "Gemini API returned HTTP $code.${if (detail.isNotEmpty()) " $detail" else ""}"
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val DEFAULT_PLANNER_MODEL = "gemini-3.5-flash-lite"
        const val FALLBACK_PLANNER_MODEL = "gemini-3.8-flash"
        const val DEFAULT_THINKING_LEVEL = "medium"
        const val API_KEY_HEADER = "x-goog-api-key"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(9, TimeUnit.SECONDS)
                .writeTimeout(6, TimeUnit.SECONDS)
                .build()
        }

        fun defaultOkHttpClient(): OkHttpClient = sharedClient
    }
}
