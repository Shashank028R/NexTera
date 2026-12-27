package com.sarthi.app.gemini

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

sealed class ImageGenResult {
    data class Success(
        val bytes: ByteArray,
        val mimeType: String,
        val modelUsed: String,
        val caption: String? = null,
    ) : ImageGenResult()

    data class Failure(
        val message: String,
        val httpCode: Int? = null,
    ) : ImageGenResult()
}

/**
 * Current Gemini Interactions API client for Nano Banana image generation.
 * Verified against official Gemini API docs (`POST /v1beta/interactions`):
 * - Primary model: `gemini-nano-banana-2.1`
 * - Fallbacks on HTTP 404/429: `gemini-3.1-flash-image`, `gemini-2.5-flash-image`
 * - Supports text-to-image and optional reference image editing.
 */
class NanoBananaImageClient(
    private val httpClient: OkHttpClient = DEFAULT_CLIENT,
    private val endpointUrl: String = INTERACTIONS_ENDPOINT,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun generateImage(
        apiKey: String,
        prompt: String,
        referenceImageBase64: String? = null,
        referenceMimeType: String = "image/jpeg",
    ): ImageGenResult = withContext(Dispatchers.IO) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            return@withContext ImageGenResult.Failure("Image prompt cannot be empty.")
        }
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext ImageGenResult.Failure("Gemini API key is missing. Add it in Settings.")
        }

        val errors = mutableListOf<String>()
        for (model in MODEL_CHAIN) {
            val bodyJson = buildRequestJson(
                model = model,
                prompt = cleanPrompt,
                referenceImageBase64 = referenceImageBase64,
                referenceMimeType = referenceMimeType,
            )
            // Up to 2 attempts per model for transient 429/500/502/503/504 responses.
            var lastAttempt: ImageGenResult.Failure? = null
            for (attemptIdx in 0..1) {
                val req = Request.Builder()
                    .url(endpointUrl)
                    .header("x-goog-api-key", cleanKey)
                    .header("Api-Revision", API_REVISION)
                    .header("Content-Type", "application/json")
                    .post(bodyJson.toRequestBody(JSON_MEDIA))
                    .build()

                var retryDelayMs = 0L
                val attempt = runCatching {
                    httpClient.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        val serverDetail = extractErrorDetail(raw)
                        if (!resp.isSuccessful) {
                            runCatching { Log.w(TAG, "NanoBanana model=$model attempt=${attemptIdx + 1} http=${resp.code} detail=${serverDetail.take(140)}") }
                        } else {
                            runCatching { Log.i(TAG, "NanoBanana model=$model http=200") }
                        }
                        when {
                            resp.isSuccessful -> parseResponse(raw, model)
                            resp.code == 401 || resp.code == 403 ->
                                ImageGenResult.Failure(
                                    "API key rejected or billing/image access disabled (HTTP ${resp.code}): $serverDetail".trimEnd(':', ' '),
                                    resp.code,
                                )
                            resp.code == 429 -> {
                                retryDelayMs = parseRetryAfterMs(resp.header("Retry-After"))
                                val lowerDetail = serverDetail.lowercase()
                                val hint = if (lowerDetail.contains("limit: 0") || lowerDetail.contains("billing") || lowerDetail.contains("free")) {
                                    "Image generation is not enabled on Free Tier for $model (enable billing in AI Studio)."
                                } else if (serverDetail.isNotBlank()) {
                                    "HTTP 429 on $model: $serverDetail"
                                } else {
                                    "Rate limit / quota reached on $model (HTTP 429). Free tier typically has 0 image quota."
                                }
                                ImageGenResult.Failure(hint, resp.code)
                            }
                            resp.code == 404 ->
                                ImageGenResult.Failure("Model $model not available (HTTP 404).", resp.code)
                            resp.code in setOf(500, 502, 503, 504) -> {
                                retryDelayMs = 1_200L
                                ImageGenResult.Failure("Temporary server error on $model (HTTP ${resp.code}).", resp.code)
                            }
                            else ->
                                ImageGenResult.Failure(
                                    "Image generation failed on $model (HTTP ${resp.code})${if (serverDetail.isNotBlank()) ": $serverDetail" else "."}",
                                    resp.code,
                                )
                        }
                    }
                }.getOrElse { err ->
                    runCatching { Log.w(TAG, "NanoBanana network error model=$model: ${err.javaClass.simpleName}") }
                    ImageGenResult.Failure("Network error: ${err.javaClass.simpleName}")
                }

                if (attempt is ImageGenResult.Success) {
                    return@withContext attempt
                }
                val fail = attempt as ImageGenResult.Failure
                lastAttempt = fail
                val retryableHere = fail.httpCode in setOf(429, 500, 502, 503, 504)
                if (attemptIdx == 0 && retryableHere) {
                    delay(retryDelayMs.coerceIn(400L, 3_000L))
                    continue
                }
                break
            }

            if (lastAttempt != null) {
                errors.add(lastAttempt.message)
                // Only fall back to the next Nano Banana model on 404/429/5xx.
                if (lastAttempt.httpCode !in setOf(404, 429, 500, 502, 503, 504)) {
                    return@withContext lastAttempt
                }
            }
        }
        ImageGenResult.Failure(errors.joinToString(" | ").ifBlank { "Image generation failed." })
    }

    fun buildRequestJson(
        model: String,
        prompt: String,
        referenceImageBase64: String? = null,
        referenceMimeType: String = "image/jpeg",
    ): String = buildJsonObject {
        put("model", model)
        putJsonArray("input") {
            add(
                buildJsonObject {
                    put("type", "text")
                    put("text", prompt)
                },
            )
            if (!referenceImageBase64.isNullOrBlank()) {
                add(
                    buildJsonObject {
                        put("type", "image")
                        put("mime_type", referenceMimeType)
                        put("data", referenceImageBase64)
                    },
                )
            }
        }
    }.toString()

    fun parseResponse(rawBody: String, modelUsed: String): ImageGenResult {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }
            .getOrNull() ?: return ImageGenResult.Failure("Malformed JSON response from $modelUsed.")

        // 1. Try convenience `output_image` field from Interactions API.
        root["output_image"]?.let { el ->
            if (el is JsonObject) {
                val dataB64 = el["data"]?.jsonPrimitive?.contentOrNull
                if (!dataB64.isNullOrBlank()) {
                    val mime = el["mime_type"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                    val bytes = decodeBase64(dataB64)
                    if (bytes != null && bytes.isNotEmpty()) {
                        return ImageGenResult.Success(bytes, mime, modelUsed)
                    }
                }
            }
        }

        // 2. Scan `steps` / `outputs` / `candidates` recursively for image blocks (`type == "image"` or `inlineData`).
        var lastImage: Pair<ByteArray, String>? = null
        val textSb = StringBuilder()
        scanForImageBlocks(root, onImage = { bytes, mime -> lastImage = bytes to mime }, onText = { t ->
            if (textSb.isNotEmpty()) textSb.append(' ')
            textSb.append(t)
        })

        val found = lastImage
        return if (found != null) {
            ImageGenResult.Success(
                bytes = found.first,
                mimeType = found.second,
                modelUsed = modelUsed,
                caption = textSb.toString().trim().takeIf { it.isNotEmpty() },
            )
        } else {
            val detail = textSb.toString().trim().take(160)
            ImageGenResult.Failure(
                if (detail.isNotEmpty()) "No image returned: $detail" else "No image returned by $modelUsed.",
            )
        }
    }

    private fun scanForImageBlocks(
        element: JsonElement,
        onImage: (ByteArray, String) -> Unit,
        onText: (String) -> Unit,
    ) {
        when (element) {
            is JsonObject -> {
                val type = element["type"]?.jsonPrimitive?.contentOrNull
                if (type == "image") {
                    val data = element["data"]?.jsonPrimitive?.contentOrNull
                    val mime = element["mime_type"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                    if (!data.isNullOrBlank()) {
                        decodeBase64(data)?.takeIf { it.isNotEmpty() }?.let { onImage(it, mime) }
                    }
                } else if (type == "text") {
                    element["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(onText)
                }
                element["inlineData"]?.let { inlineEl ->
                    if (inlineEl is JsonObject) {
                        val data = inlineEl["data"]?.jsonPrimitive?.contentOrNull
                        val mime = inlineEl["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                        if (!data.isNullOrBlank()) {
                            decodeBase64(data)?.takeIf { it.isNotEmpty() }?.let { onImage(it, mime) }
                        }
                    }
                }
                for ((_, value) in element) {
                    if (value is JsonObject || value is JsonArray) {
                        scanForImageBlocks(value, onImage, onText)
                    }
                }
            }
            is JsonArray -> {
                for (item in element) {
                    scanForImageBlocks(item, onImage, onText)
                }
            }
            else -> Unit
        }
    }

    private fun decodeBase64(data: String): ByteArray? = runCatching {
        Base64.getDecoder().decode(data.replace("\n", "").replace("\r", "").trim())
    }.getOrNull()

    private fun parseRetryAfterMs(headerValue: String?): Long {
        val sec = headerValue?.trim()?.toLongOrNull() ?: return 1_200L
        return (sec * 1_000L).coerceIn(500L, 3_000L)
    }

    private fun extractErrorDetail(raw: String): String {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return ""
        val errObj = root["error"] as? JsonObject
        val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
            ?: root["message"]?.jsonPrimitive?.contentOrNull
            ?: ""
        return msg.replace(Regex("""\s+"""), " ").trim().take(180)
    }

    companion object {
        private const val TAG = "Sarthi"
        const val INTERACTIONS_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions"
        const val API_REVISION = "2026-05-20"
        const val PRIMARY_MODEL = "gemini-nano-banana-2.1"
        val MODEL_CHAIN = listOf(
            "gemini-nano-banana-2.1",
            "gemini-3.1-flash-image",
            "gemini-3.1-flash-lite-image",
        )
        const val IMAGE_MARKER_PREFIX = "[[NEXTERA_IMG:"
        const val IMAGE_MARKER_SUFFIX = "]]"
        private const val IMAGES_DIR = "nextera_generated_images"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val DEFAULT_CLIENT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        fun savePrivateImage(context: Context, bytes: ByteArray, mimeType: String): File {
            val dir = File(context.filesDir, IMAGES_DIR).apply { if (!exists()) mkdirs() }
            val ext = when {
                mimeType.contains("jpeg") || mimeType.contains("jpg") -> "jpg"
                mimeType.contains("webp") -> "webp"
                else -> "png"
            }
            val file = File(dir, "img_${System.currentTimeMillis()}.$ext")
            file.writeBytes(bytes)
            return file
        }

        fun formatChatMessageWithImage(imagePath: String, caption: String): String =
            "$IMAGE_MARKER_PREFIX$imagePath$IMAGE_MARKER_SUFFIX\n$caption"

        fun parseChatMessageImage(rawText: String): Pair<String, String>? {
            if (!rawText.startsWith(IMAGE_MARKER_PREFIX)) return null
            val endIdx = rawText.indexOf(IMAGE_MARKER_SUFFIX)
            if (endIdx <= IMAGE_MARKER_PREFIX.length) return null
            val path = rawText.substring(IMAGE_MARKER_PREFIX.length, endIdx).trim()
            val caption = rawText.substring(endIdx + IMAGE_MARKER_SUFFIX.length).trim()
            return path to caption
        }

        /**
         * Saves a generated image to the phone's public Pictures/NexTera folder using MediaStore.
         * Zero storage permissions needed on Android 10+.
         */
        fun saveToGallery(context: Context, file: File): Boolean = runCatching {
            if (!file.exists()) return@runCatching false
            val mime = when (file.extension.lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                else -> "image/png"
            }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "NexTera_${System.currentTimeMillis()}.${file.extension}")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NexTera")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching false
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { inp -> inp.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        }.getOrDefault(false)
    }
}
