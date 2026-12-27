package com.sarthi.app.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.util.concurrent.TimeUnit

private object SharedProviderHttp {
    val json = Json { ignoreUnknownKeys = true }
    val jsonMedia = "application/json; charset=utf-8".toMediaType()
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun parseRetryAfterMs(headerValue: String?, body: String): Long {
        headerValue?.trim()?.toLongOrNull()?.let { sec ->
            if (sec > 0) return sec * 1_000L
        }
        Regex("""retryDelay["']?\s*:\s*["']?(\d+(?:\.\d+)?)s""").find(body)
            ?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { sec ->
                return (sec * 1_000L).toLong().coerceAtLeast(250L)
            }
        return 1_500L
    }
}

class GeminiProviderClient(
    private val httpClient: OkHttpClient = SharedProviderHttp.client,
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
) : LlmProviderClient {

    override val provider: ProviderType = ProviderType.GEMINI

    override suspend fun testKey(apiKey: String, model: String?): KeyValidationResult =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("$baseUrl/models?pageSize=5&key=${apiKey.trim()}")
                .get()
                .build()
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    when {
                        resp.isSuccessful -> KeyValidationResult.Valid("Gemini key verified.")
                        resp.code in setOf(400, 401, 403) ->
                            KeyValidationResult.Invalid("Invalid Gemini API key (HTTP ${resp.code}).")
                        resp.code == 429 ->
                            KeyValidationResult.Valid("Gemini key accepted (currently rate-limited, HTTP 429).")
                        else -> KeyValidationResult.Invalid("Gemini test failed (HTTP ${resp.code}).")
                    }
                }
            }.getOrElse { err ->
                KeyValidationResult.Invalid("Network error: ${err.javaClass.simpleName}")
            }
        }

    override suspend fun generate(
        apiKey: String,
        model: String,
        systemPrompt: String,
        messages: List<UnifiedChatMessage>,
        tools: List<UnifiedToolSpec>,
    ): UnifiedResponse = withContext(Dispatchers.IO) {
        val bodyJson = buildJsonObject {
            if (systemPrompt.isNotBlank()) {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", systemPrompt) })
                    }
                }
            }
            putJsonArray("contents") {
                for (msg in messages) {
                    val role = if (msg.role == "assistant") "model" else "user"
                    add(
                        buildJsonObject {
                            put("role", role)
                            putJsonArray("parts") {
                                if (msg.role == "tool" && !msg.toolName.isNullOrBlank()) {
                                    add(
                                        buildJsonObject {
                                            putJsonObject("functionResponse") {
                                                put("name", msg.toolName)
                                                putJsonObject("response") {
                                                    put("result", msg.text)
                                                }
                                            }
                                        },
                                    )
                                } else {
                                    if (msg.text.isNotBlank()) {
                                        add(buildJsonObject { put("text", msg.text) })
                                    }
                                    if (!msg.imageBase64.isNullOrBlank()) {
                                        add(
                                            buildJsonObject {
                                                putJsonObject("inlineData") {
                                                    put("mimeType", msg.imageMimeType)
                                                    put("data", msg.imageBase64)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
            }
            if (tools.isNotEmpty()) {
                putJsonArray("tools") {
                    add(
                        buildJsonObject {
                            putJsonArray("functionDeclarations") {
                                for (tool in tools) {
                                    add(
                                        buildJsonObject {
                                            put("name", tool.name)
                                            put("description", tool.description)
                                            put("parameters", tool.parametersJson)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }

        val req = Request.Builder()
            .url("$baseUrl/models/$model:generateContent?key=${apiKey.trim()}")
            .post(bodyJson.toString().toRequestBody(SharedProviderHttp.jsonMedia))
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                when {
                    resp.code == 429 -> UnifiedResponse.RateLimited(
                        provider = provider,
                        model = model,
                        retryAfterMs = SharedProviderHttp.parseRetryAfterMs(resp.header("Retry-After"), rawBody),
                        message = "Gemini rate limit (HTTP 429) on $model",
                    )
                    resp.code in setOf(401, 403) -> UnifiedResponse.InvalidKey(
                        provider = provider,
                        message = "Gemini API key rejected (HTTP ${resp.code}).",
                    )
                    !resp.isSuccessful -> UnifiedResponse.Error(
                        provider = provider,
                        model = model,
                        message = "Gemini HTTP ${resp.code}",
                        httpCode = resp.code,
                    )
                    else -> parseGeminiResponse(rawBody, model)
                }
            }
        }.getOrElse { err ->
            UnifiedResponse.Error(provider, model, "Network error: ${err.javaClass.simpleName}")
        }
    }

    private fun parseGeminiResponse(rawBody: String, model: String): UnifiedResponse {
        val root = runCatching { SharedProviderHttp.json.parseToJsonElement(rawBody).jsonObject }
            .getOrNull() ?: return UnifiedResponse.Error(provider, model, "Malformed Gemini JSON response.")
        val parts = root["candidates"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?: JsonArray(emptyList())
        val textSb = StringBuilder()
        val calls = mutableListOf<UnifiedToolCall>()
        for ((idx, el) in parts.withIndex()) {
            val obj = el.jsonObject
            obj["text"]?.jsonPrimitive?.contentOrNull?.let { textSb.append(it) }
            obj["functionCall"]?.jsonObject?.let { fc ->
                val name = fc["name"]?.jsonPrimitive?.contentOrNull ?: return@let
                val args = fc["args"]?.jsonObject ?: JsonObject(emptyMap())
                val id = fc["id"]?.jsonPrimitive?.contentOrNull ?: "gem_$idx"
                calls.add(UnifiedToolCall(id = id, name = name, argsJson = args))
            }
        }
        return UnifiedResponse.Success(
            text = textSb.toString().trim(),
            toolCalls = calls,
            provider = provider,
            model = model,
        )
    }
}

class OpenAiProviderClient(
    private val httpClient: OkHttpClient = SharedProviderHttp.client,
    private val baseUrl: String = "https://api.openai.com/v1",
) : LlmProviderClient {

    override val provider: ProviderType = ProviderType.OPENAI

    override suspend fun testKey(apiKey: String, model: String?): KeyValidationResult =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("$baseUrl/models")
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .get()
                .build()
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    when {
                        resp.isSuccessful -> KeyValidationResult.Valid("OpenAI key verified.")
                        resp.code in setOf(401, 403) ->
                            KeyValidationResult.Invalid("Invalid OpenAI API key (HTTP ${resp.code}).")
                        resp.code == 429 ->
                            KeyValidationResult.Valid("OpenAI key accepted (currently rate-limited, HTTP 429).")
                        else -> KeyValidationResult.Invalid("OpenAI test failed (HTTP ${resp.code}).")
                    }
                }
            }.getOrElse { err ->
                KeyValidationResult.Invalid("Network error: ${err.javaClass.simpleName}")
            }
        }

    override suspend fun generate(
        apiKey: String,
        model: String,
        systemPrompt: String,
        messages: List<UnifiedChatMessage>,
        tools: List<UnifiedToolSpec>,
    ): UnifiedResponse = withContext(Dispatchers.IO) {
        val bodyJson = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                if (systemPrompt.isNotBlank()) {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                }
                for (msg in messages) {
                    when (msg.role) {
                        "tool" -> add(
                            buildJsonObject {
                                put("role", "tool")
                                put("tool_call_id", msg.toolCallId ?: "call_0")
                                put("content", msg.text)
                            },
                        )

                        else -> add(
                            buildJsonObject {
                                put("role", if (msg.role == "assistant") "assistant" else "user")
                                if (!msg.imageBase64.isNullOrBlank()) {
                                    putJsonArray("content") {
                                        if (msg.text.isNotBlank()) {
                                            add(
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", msg.text)
                                                },
                                            )
                                        }
                                        add(
                                            buildJsonObject {
                                                put("type", "image_url")
                                                putJsonObject("image_url") {
                                                    put("url", "data:${msg.imageMimeType};base64,${msg.imageBase64}")
                                                }
                                            },
                                        )
                                    }
                                } else {
                                    put("content", msg.text)
                                }
                            },
                        )
                    }
                }
            }
            if (tools.isNotEmpty()) {
                putJsonArray("tools") {
                    for (tool in tools) {
                        add(
                            buildJsonObject {
                                put("type", "function")
                                putJsonObject("function") {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", tool.parametersJson)
                                }
                            },
                        )
                    }
                }
                put("tool_choice", "auto")
            }
        }

        val req = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .post(bodyJson.toString().toRequestBody(SharedProviderHttp.jsonMedia))
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                when {
                    resp.code == 429 -> UnifiedResponse.RateLimited(
                        provider = provider,
                        model = model,
                        retryAfterMs = SharedProviderHttp.parseRetryAfterMs(resp.header("Retry-After"), rawBody),
                        message = "OpenAI rate limit (HTTP 429) on $model",
                    )
                    resp.code in setOf(401, 403) -> UnifiedResponse.InvalidKey(
                        provider = provider,
                        message = "OpenAI API key rejected (HTTP ${resp.code}).",
                    )
                    !resp.isSuccessful -> UnifiedResponse.Error(
                        provider = provider,
                        model = model,
                        message = "OpenAI HTTP ${resp.code}",
                        httpCode = resp.code,
                    )
                    else -> parseOpenAiResponse(rawBody, model)
                }
            }
        }.getOrElse { err ->
            UnifiedResponse.Error(provider, model, "Network error: ${err.javaClass.simpleName}")
        }
    }

    private fun parseOpenAiResponse(rawBody: String, model: String): UnifiedResponse {
        val root = runCatching { SharedProviderHttp.json.parseToJsonElement(rawBody).jsonObject }
            .getOrNull() ?: return UnifiedResponse.Error(provider, model, "Malformed OpenAI JSON response.")
        val message = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?: return UnifiedResponse.Error(provider, model, "No choices returned by OpenAI.")
        val text = message["content"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val calls = mutableListOf<UnifiedToolCall>()
        message["tool_calls"]?.jsonArray?.forEach { el ->
            val tc = el.jsonObject
            val id = tc["id"]?.jsonPrimitive?.contentOrNull ?: "oai_0"
            val fn = tc["function"]?.jsonObject ?: return@forEach
            val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val argsStr = fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
            val argsObj = runCatching {
                SharedProviderHttp.json.parseToJsonElement(argsStr).jsonObject
            }.getOrDefault(JsonObject(emptyMap()))
            calls.add(UnifiedToolCall(id = id, name = name, argsJson = argsObj))
        }
        return UnifiedResponse.Success(
            text = text,
            toolCalls = calls,
            provider = provider,
            model = model,
        )
    }
}
