package com.sarthi.app.gemini

import android.content.Context
import android.util.Log
import com.sarthi.app.data.AndroidKeyStoreAesCipher
import com.sarthi.app.data.EncryptedPayload
import com.sarthi.app.data.KeyStoreCipher
import com.sarthi.app.data.KeyValueStore
import com.sarthi.app.data.SharedPreferencesKeyValueStore
import com.sarthi.app.providers.KeyValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.concurrent.TimeUnit

enum class ImageProviderChoice(val label: String) {
    CLOUDFLARE("Cloudflare"),
    NANO_BANANA("Nano Banana"),
}

data class CloudflareImageConfig(
    val accountId: String = "",
    val apiToken: String = "",
    val model: String = CloudflareImageClient.DEFAULT_MODEL,
    val preferredProvider: ImageProviderChoice = ImageProviderChoice.CLOUDFLARE,
) {
    val isConfigured: Boolean get() = accountId.isNotBlank() && apiToken.isNotBlank()
    val maskedToken: String get() = if (apiToken.length >= 4) "••••${apiToken.takeLast(4)}" else if (apiToken.isNotBlank()) "••••" else ""
    val maskedAccountId: String get() = if (accountId.length >= 6) "••••${accountId.takeLast(6)}" else accountId
}

/**
 * Stores Cloudflare Account ID + API Token encrypted with Android Keystore AES-256-GCM.
 * Never logs or exposes plaintext tokens in UI.
 */
class CloudflareImageStore(
    private val storage: KeyValueStore,
    private val cipher: KeyStoreCipher,
) {
    fun loadConfig(): CloudflareImageConfig {
        val accountId = decryptField(KEY_ACC_IV, KEY_ACC_CT).orEmpty()
        val apiToken = decryptField(KEY_TOK_IV, KEY_TOK_CT).orEmpty()
        val model = storage.getString(KEY_MODEL)?.takeIf { it.isNotBlank() }
            ?: CloudflareImageClient.DEFAULT_MODEL
        val prefRaw = storage.getString(KEY_PREF_PROVIDER)
        val pref = ImageProviderChoice.entries.firstOrNull { it.name == prefRaw }
            ?: if (accountId.isNotBlank() && apiToken.isNotBlank()) ImageProviderChoice.CLOUDFLARE else ImageProviderChoice.NANO_BANANA
        return CloudflareImageConfig(
            accountId = accountId,
            apiToken = apiToken,
            model = model,
            preferredProvider = pref,
        )
    }

    fun saveCredentials(accountId: String, apiToken: String) {
        val cleanAcc = accountId.trim()
        val cleanTok = apiToken.trim()
        require(cleanAcc.isNotEmpty()) { "Cloudflare Account ID cannot be empty." }
        require(cleanTok.isNotEmpty()) { "Cloudflare API Token cannot be empty." }
        encryptField(KEY_ACC_IV, KEY_ACC_CT, cleanAcc)
        encryptField(KEY_TOK_IV, KEY_TOK_CT, cleanTok)
        storage.putStrings(mapOf(KEY_PREF_PROVIDER to ImageProviderChoice.CLOUDFLARE.name))
    }

    fun saveModel(model: String) {
        storage.putStrings(mapOf(KEY_MODEL to model.trim().ifEmpty { CloudflareImageClient.DEFAULT_MODEL }))
    }

    fun savePreferredProvider(choice: ImageProviderChoice) {
        storage.putStrings(mapOf(KEY_PREF_PROVIDER to choice.name))
    }

    fun clearCredentials() {
        storage.remove(listOf(KEY_ACC_IV, KEY_ACC_CT, KEY_TOK_IV, KEY_TOK_CT))
    }

    private fun encryptField(ivKey: String, ctKey: String, value: String) {
        val payload = cipher.encrypt(value.toByteArray(Charsets.UTF_8))
        val enc = Base64.getEncoder()
        storage.putStrings(
            mapOf(
                ivKey to enc.encodeToString(payload.iv),
                ctKey to enc.encodeToString(payload.ciphertext),
            ),
        )
    }

    private fun decryptField(ivKey: String, ctKey: String): String? {
        val ivB64 = storage.getString(ivKey) ?: return null
        val ctB64 = storage.getString(ctKey) ?: return null
        return runCatching {
            val dec = Base64.getDecoder()
            val payload = EncryptedPayload(dec.decode(ivB64), dec.decode(ctB64))
            String(cipher.decrypt(payload), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        const val PREFS_NAME = "nextera_cloudflare_prefs"
        private const val KEY_ACC_IV = "cf_acc_iv"
        private const val KEY_ACC_CT = "cf_acc_ct"
        private const val KEY_TOK_IV = "cf_tok_iv"
        private const val KEY_TOK_CT = "cf_tok_ct"
        private const val KEY_MODEL = "cf_image_model"
        private const val KEY_PREF_PROVIDER = "pref_image_provider"

        fun create(context: Context): CloudflareImageStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return CloudflareImageStore(
                storage = SharedPreferencesKeyValueStore(prefs),
                cipher = AndroidKeyStoreAesCipher(),
            )
        }
    }
}

/**
 * Cloudflare Workers AI REST client for image generation.
 * Supports:
 * - `@cf/black-forest-labs/flux-1-schnell` (returns JSON `{ "result": { "image": "<base64>" } }`)
 * - `@cf/bytedance/stable-diffusion-xl-lightning` (returns raw image bytes)
 * - `@cf/stabilityai/stable-diffusion-xl-base-1.0` (returns raw image bytes)
 */
class CloudflareImageClient(
    private val httpClient: OkHttpClient = DEFAULT_CLIENT,
    private val apiBaseUrl: String = API_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun generateImage(
        accountId: String,
        apiToken: String,
        prompt: String,
        model: String = DEFAULT_MODEL,
        steps: Int = 4,
    ): ImageGenResult = withContext(Dispatchers.IO) {
        val cleanAcc = accountId.trim()
        val cleanTok = apiToken.trim()
        val cleanPrompt = prompt.trim()
        if (cleanAcc.isEmpty() || cleanTok.isEmpty()) {
            return@withContext ImageGenResult.Failure(
                "Cloudflare Account ID and API Token are missing. Add them in Settings > Cloudflare Image AI.",
            )
        }
        if (cleanPrompt.isEmpty()) {
            return@withContext ImageGenResult.Failure("Image prompt cannot be empty.")
        }

        val url = "$apiBaseUrl/accounts/$cleanAcc/ai/run/$model"
        val bodyJson = buildJsonObject {
            put("prompt", cleanPrompt)
            if (model.contains("flux-1-schnell")) {
                put("steps", steps.coerceIn(1, 8))
            }
        }.toString()

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $cleanTok")
            .header("Content-Type", "application/json")
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    val detail = extractError(errBody)
                    runCatching { Log.w(TAG, "CloudflareImage model=$model http=${resp.code} detail=${detail.take(140)}") }
                    return@use when (resp.code) {
                        401, 403 -> ImageGenResult.Failure(
                            "Cloudflare token/Account ID rejected (HTTP ${resp.code})${if (detail.isNotBlank()) ": $detail" else ". Check Workers AI Read/Edit permission."}",
                            resp.code,
                        )
                        429 -> ImageGenResult.Failure(
                            "Cloudflare daily neuron limit reached (HTTP 429)${if (detail.isNotBlank()) ": $detail" else "."}",
                            resp.code,
                        )
                        else -> ImageGenResult.Failure(
                            "Cloudflare HTTP ${resp.code}${if (detail.isNotBlank()) ": $detail" else "."}",
                            resp.code,
                        )
                    }
                }

                // FLUX.1 Schnell returns JSON containing base64 image in result.image.
                if (contentType.contains("application/json")) {
                    val raw = resp.body?.string().orEmpty()
                    parseJsonImage(raw, model)
                } else {
                    // SDXL models return raw PNG/JPEG binary bytes directly.
                    val bytes = resp.body?.bytes()
                    if (bytes == null || bytes.isEmpty()) {
                        ImageGenResult.Failure("Cloudflare returned empty image bytes.")
                    } else {
                        val mime = if (contentType.startsWith("image/")) contentType.substringBefore(';').trim() else "image/png"
                        runCatching { Log.i(TAG, "CloudflareImage model=$model http=200 bytes=${bytes.size}") }
                        ImageGenResult.Success(bytes = bytes, mimeType = mime, modelUsed = model)
                    }
                }
            }
        }.getOrElse { err ->
            runCatching { Log.w(TAG, "CloudflareImage network error: ${err.javaClass.simpleName}") }
            ImageGenResult.Failure("Cloudflare network error: ${err.javaClass.simpleName}")
        }
    }

    suspend fun testCredentials(accountId: String, apiToken: String): KeyValidationResult =
        withContext(Dispatchers.IO) {
            val cleanAcc = accountId.trim()
            val cleanTok = apiToken.trim()
            if (cleanAcc.isEmpty() || cleanTok.isEmpty()) {
                return@withContext KeyValidationResult.Invalid("Enter both Account ID and API Token.")
            }
            val req = Request.Builder()
                .url("$apiBaseUrl/accounts/$cleanAcc/ai/models/search?per_page=1")
                .header("Authorization", "Bearer $cleanTok")
                .get()
                .build()
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    when {
                        resp.isSuccessful -> KeyValidationResult.Valid("Cloudflare Workers AI verified.")
                        resp.code in setOf(401, 403) ->
                            KeyValidationResult.Invalid("Invalid Account ID or API Token (HTTP ${resp.code}).")
                        else ->
                            KeyValidationResult.Invalid("Cloudflare test failed (HTTP ${resp.code}).")
                    }
                }
            }.getOrElse { err ->
                KeyValidationResult.Invalid("Network error: ${err.javaClass.simpleName}")
            }
        }

    private fun parseJsonImage(raw: String, model: String): ImageGenResult {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return ImageGenResult.Failure("Malformed JSON response from Cloudflare.")
        val b64 = (root["result"] as? JsonObject)?.get("image")?.jsonPrimitive?.contentOrNull
            ?: return ImageGenResult.Failure("No image field returned by Cloudflare.")
        val bytes = runCatching {
            Base64.getDecoder().decode(b64.replace("\n", "").replace("\r", "").trim())
        }.getOrNull()
        return if (bytes != null && bytes.isNotEmpty()) {
            val mime = if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) {
                "image/png"
            } else {
                "image/jpeg"
            }
            runCatching { Log.i(TAG, "CloudflareImage model=$model http=200 bytes=${bytes.size}") }
            ImageGenResult.Success(bytes = bytes, mimeType = mime, modelUsed = model)
        } else {
            ImageGenResult.Failure("Could not decode Cloudflare base64 image.")
        }
    }

    private fun extractError(raw: String): String {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return ""
        val firstErr = root["errors"]?.jsonArray?.firstOrNull() as? JsonObject
        return firstErr?.get("message")?.jsonPrimitive?.contentOrNull
            ?.replace(Regex("""\s+"""), " ")?.trim()?.take(180).orEmpty()
    }

    companion object {
        private const val TAG = "Sarthi"
        const val API_BASE_URL = "https://api.cloudflare.com/client/v4"
        const val DEFAULT_MODEL = "@cf/black-forest-labs/flux-1-schnell"
        val AVAILABLE_MODELS = listOf(
            "@cf/black-forest-labs/flux-1-schnell",
            "@cf/bytedance/stable-diffusion-xl-lightning",
            "@cf/stabilityai/stable-diffusion-xl-base-1.0",
        )
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val DEFAULT_CLIENT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * Unified helper routing Chat & Live Voice image generation to Cloudflare Workers AI
 * when configured & preferred, or Gemini Nano Banana otherwise.
 */
object UnifiedImageGenerator {
    suspend fun generate(
        context: Context,
        geminiApiKey: String,
        prompt: String,
        referenceImageBase64: String? = null,
        referenceMimeType: String = "image/jpeg",
    ): ImageGenResult {
        val cfCfg = CloudflareImageStore.create(context).loadConfig()
        val useCloudflare = cfCfg.isConfigured &&
            (cfCfg.preferredProvider == ImageProviderChoice.CLOUDFLARE || geminiApiKey.isBlank())

        return if (useCloudflare) {
            CloudflareImageClient().generateImage(
                accountId = cfCfg.accountId,
                apiToken = cfCfg.apiToken,
                prompt = prompt,
                model = cfCfg.model,
            )
        } else {
            NanoBananaImageClient().generateImage(
                apiKey = geminiApiKey,
                prompt = prompt,
                referenceImageBase64 = referenceImageBase64,
                referenceMimeType = referenceMimeType,
            )
        }
    }
}
