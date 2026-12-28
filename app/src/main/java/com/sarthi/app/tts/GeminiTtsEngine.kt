package com.sarthi.app.tts

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.FileProvider
import com.sarthi.app.gemini.QuotaCategory
import com.sarthi.app.gemini.RequestCounter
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit

data class TtsVoiceOption(
    val name: String,
    val trait: String,
)

/**
 * Curated Gemini 3.8 prebuilt studio voices ONLY (no voice cloning / replication).
 * Verified from ai.google.dev/gemini-api/docs/speech-generation#prebuilt-voices.
 */
object GeminiTtsVoices {
    const val PRIMARY_MODEL = "gemini-3.8-flash-tts"
    const val FALLBACK_MODEL = "gemini-3.8-flash-lite-tts"
    const val DEFAULT_VOICE = "Kore"
    const val SAMPLE_RATE_HZ = 24_000
    const val PREVIEW_SAMPLE_TEXT = "Hello! This is a quick preview of my voice in NexTera."

    val prebuilt: List<TtsVoiceOption> = listOf(
        TtsVoiceOption("Kore", "Firm"),
        TtsVoiceOption("Charon", "Informative"),
        TtsVoiceOption("Aoede", "Breezy"),
        TtsVoiceOption("Puck", "Upbeat"),
        TtsVoiceOption("Zephyr", "Bright"),
        TtsVoiceOption("Fenrir", "Excitable"),
        TtsVoiceOption("Leda", "Youthful"),
        TtsVoiceOption("Orus", "Firm"),
        TtsVoiceOption("Callirrhoe", "Easy-going"),
        TtsVoiceOption("Autonoe", "Bright"),
        TtsVoiceOption("Enceladus", "Breathy"),
        TtsVoiceOption("Iapetus", "Clear"),
        TtsVoiceOption("Umbriel", "Easy-going"),
        TtsVoiceOption("Algieba", "Smooth"),
        TtsVoiceOption("Despina", "Smooth"),
        TtsVoiceOption("Erinome", "Clear"),
        TtsVoiceOption("Algenib", "Gravelly"),
        TtsVoiceOption("Rasalgethi", "Informative"),
        TtsVoiceOption("Laomedeia", "Upbeat"),
        TtsVoiceOption("Achernar", "Soft"),
        TtsVoiceOption("Alnilam", "Firm"),
        TtsVoiceOption("Schedar", "Even"),
        TtsVoiceOption("Gacrux", "Mature"),
        TtsVoiceOption("Pulcherrima", "Forward"),
        TtsVoiceOption("Achird", "Friendly"),
        TtsVoiceOption("Zubenelgenubi", "Casual"),
        TtsVoiceOption("Vindemiatrix", "Gentle"),
        TtsVoiceOption("Sadachbia", "Lively"),
        TtsVoiceOption("Sadaltager", "Knowledgeable"),
        TtsVoiceOption("Sulafat", "Warm"),
    )
}

object TtsScriptChunker {
    const val DEFAULT_MAX_CHARS = 1_200

    /**
     * Splits scripts at sentence boundaries (`.`, `!`, `?`, `।`, newline) keeping sentences intact.
     * Falls back to whitespace splitting only if a single sentence exceeds maxChars.
     */
    fun split(script: String, maxChars: Int = DEFAULT_MAX_CHARS): List<String> {
        val clean = script.trim()
        if (clean.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(80)
        if (clean.length <= limit) return listOf(clean)

        val sentences = Regex("""[^.!?\n।]+[.!?\n।]*""")
            .findAll(clean)
            .map { it.value.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        val out = mutableListOf<String>()
        val current = StringBuilder()

        fun flushCurrent() {
            if (current.isNotEmpty()) {
                out.add(current.toString().trim())
                current.clear()
            }
        }

        for (sentence in sentences) {
            if (sentence.length > limit) {
                flushCurrent()
                var start = 0
                while (start < sentence.length) {
                    var end = (start + limit).coerceAtMost(sentence.length)
                    if (end < sentence.length) {
                        val lastSpace = sentence.lastIndexOf(' ', end - 1)
                        if (lastSpace > start + 20) end = lastSpace
                    }
                    val piece = sentence.substring(start, end).trim()
                    if (piece.isNotEmpty()) out.add(piece)
                    start = if (end == start) start + limit else end
                }
                continue
            }
            val addedLen = if (current.isEmpty()) sentence.length else current.length + 1 + sentence.length
            if (addedLen > limit) {
                flushCurrent()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
        flushCurrent()
        return out
    }
}

object WavAudioHelper {
    const val WAV_HEADER_SIZE = 44

    /**
     * If bytes start with a RIFF/WAVE container, returns only its raw PCM `data` chunk payload.
     */
    fun stripWavHeaderIfPresent(bytes: ByteArray): ByteArray {
        if (bytes.size < 44) return bytes
        val isRiff = bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        val isWave = bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
        if (!isRiff || !isWave) return bytes

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val dataStart = offset + 8
            if (id == "data" && size >= 0) {
                val safeEnd = (dataStart + size).coerceAtMost(bytes.size)
                return bytes.copyOfRange(dataStart, safeEnd)
            }
            if (size < 0) break
            offset = dataStart + size + (size and 1)
        }
        return bytes.copyOfRange(44, bytes.size)
    }

    /**
     * Wraps headerless 16-bit signed little-endian mono PCM into a standard playable RIFF/WAVE file.
     */
    fun pcm16ToWav(
        pcmBytes: ByteArray,
        sampleRate: Int = GeminiTtsVoices.SAMPLE_RATE_HZ,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val dataSize = pcmBytes.size
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val header = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1.toShort()) // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        return ByteArrayOutputStream(WAV_HEADER_SIZE + dataSize).apply {
            write(header)
            write(pcmBytes)
        }.toByteArray()
    }

    fun joinChunksToWav(
        chunks: List<ByteArray>,
        sampleRate: Int = GeminiTtsVoices.SAMPLE_RATE_HZ,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        for (chunk in chunks) {
            out.write(stripWavHeaderIfPresent(chunk))
        }
        return pcm16ToWav(out.toByteArray(), sampleRate = sampleRate)
    }

    fun tempAudioDir(context: Context): File = File(context.cacheDir, "tts_share").apply { mkdirs() }
    fun previewCacheDir(context: Context): File = File(context.cacheDir, "tts_previews").apply { mkdirs() }

    fun saveTempWav(context: Context, wavBytes: ByteArray, prefix: String = "nextera_audio"): File {
        val dir = tempAudioDir(context)
        val file = File(dir, "${prefix}_${UUID.randomUUID().toString().take(8)}.wav")
        file.writeBytes(wavBytes)
        return file
    }

    fun clearTempAudio(context: Context): Int {
        val dir = File(context.cacheDir, "tts_share")
        if (!dir.exists()) return 0
        var deleted = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.delete()) deleted++
        }
        return deleted
    }

    /**
     * Saves WAV to Downloads/NexTera ONLY when the user explicitly taps Save.
     */
    fun saveWavToDownloads(context: Context, sourceFile: File, displayName: String? = null): Uri? {
        if (!sourceFile.exists()) return null
        val name = (displayName?.takeIf { it.isNotBlank() } ?: "nextera_${System.currentTimeMillis()}.wav")
            .let { if (it.endsWith(".wav", ignoreCase = true)) it else "$it.wav" }
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NexTera")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        }.getOrNull()
    }

    /**
     * Shares WAV via FileProvider ONLY when the user explicitly taps Share.
     */
    fun shareWavFile(context: Context, wavFile: File): Boolean {
        if (!wavFile.exists()) return false
        return runCatching {
            val shareDir = tempAudioDir(context)
            val target = if (wavFile.parentFile?.canonicalPath == shareDir.canonicalPath) {
                wavFile
            } else {
                File(shareDir, wavFile.name).also { wavFile.copyTo(it, overwrite = true) }
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                target,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(intent, "Share NexTera audio")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }
}

sealed interface TtsChunkResult {
    data class Success(val rawAudioBytes: ByteArray, val modelUsed: String) : TtsChunkResult
    data class Failure(val message: String, val httpCode: Int? = null) : TtsChunkResult
}

object ChatAudioIntentParser {
    private val CHAT_PREFIX = "[[NEXTERA_AUDIO|"
    private val TRIGGER_PATTERNS = listOf(
        Regex("""^\s*(read\s+this\s+aloud|read\s+aloud|make\s+audio\s+of\s+this|convert\s+(this\s+)?to\s+audio|generate\s+audio\s+of\s+this)\s*[:\-]?\s*(.*)$""", RegexOption.IGNORE_CASE),
    )

    /**
     * Returns pair(matched, explicitTextOrNull). If matched and explicitTextOrNull is blank,
     * callers read the latest model message aloud.
     */
    fun parseRequest(input: String): Pair<Boolean, String?> {
        val clean = input.trim()
        for (pat in TRIGGER_PATTERNS) {
            val m = pat.matchEntire(clean) ?: continue
            val tail = m.groupValues.getOrNull(3)?.trim()?.takeIf { it.isNotEmpty() }
            return true to tail
        }
        return false to null
    }

    fun formatChatMessage(wavPath: String, label: String): String =
        "$CHAT_PREFIX$wavPath]]\n$label"

    fun parseChatMessage(text: String): Pair<String, String>? {
        if (!text.startsWith(CHAT_PREFIX)) return null
        val endIdx = text.indexOf("]]")
        if (endIdx <= CHAT_PREFIX.length) return null
        val path = text.substring(CHAT_PREFIX.length, endIdx)
        val label = text.substring(endIdx + 2).trim()
        return path to label
    }
}

class GeminiTtsClient(
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun synthesizeChunk(
        apiKey: String,
        text: String,
        voiceName: String = GeminiTtsVoices.DEFAULT_VOICE,
        style: String = "",
        primaryModel: String = GeminiTtsVoices.PRIMARY_MODEL,
        fallbackModel: String = GeminiTtsVoices.FALLBACK_MODEL,
    ): TtsChunkResult = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) {
            return@withContext TtsChunkResult.Failure("Add your Gemini API key in Settings first.")
        }
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return@withContext TtsChunkResult.Failure("Text is empty.")
        }

        val models = listOf(primaryModel, fallbackModel).distinct()
        var lastFailure: TtsChunkResult.Failure? = null

        for (model in models) {
            RequestCounter.recordRequest(QuotaCategory.AUDIO)
            val attempt = callInteractionsTts(key, model, cleanText, voiceName, style)
            when (attempt) {
                is TtsChunkResult.Success -> {
                    RequestCounter.recordCategoryStatus(QuotaCategory.AUDIO, 200)
                    return@withContext attempt
                }

                is TtsChunkResult.Failure -> {
                    RequestCounter.recordCategoryStatus(
                        QuotaCategory.AUDIO,
                        attempt.httpCode ?: 500,
                        attempt.message,
                    )
                    lastFailure = attempt
                    // Retry immediately with fallback model on 429 or server errors.
                    if (attempt.httpCode == 429 || (attempt.httpCode != null && attempt.httpCode >= 500)) {
                        continue
                    }
                    return@withContext attempt
                }
            }
        }
        lastFailure ?: TtsChunkResult.Failure("TTS generation failed.")
    }

    suspend fun getOrFetchPreview(
        context: Context,
        apiKey: String,
        voiceName: String,
    ): Result<File> = withContext(Dispatchers.IO) {
        val safeName = voiceName.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")
        val cacheFile = File(WavAudioHelper.previewCacheDir(context), "$safeName.wav")
        if (cacheFile.exists() && cacheFile.length() > WavAudioHelper.WAV_HEADER_SIZE) {
            return@withContext Result.success(cacheFile)
        }
        when (
            val res = synthesizeChunk(
                apiKey = apiKey,
                text = GeminiTtsVoices.PREVIEW_SAMPLE_TEXT,
                voiceName = voiceName,
                style = "natural and clear",
            )
        ) {
            is TtsChunkResult.Success -> {
                val wav = WavAudioHelper.joinChunksToWav(listOf(res.rawAudioBytes))
                cacheFile.writeBytes(wav)
                Result.success(cacheFile)
            }

            is TtsChunkResult.Failure -> Result.failure(IllegalStateException(res.message))
        }
    }

    internal fun buildRequestJson(
        model: String,
        text: String,
        voiceName: String,
        style: String,
    ): String {
        val cleanStyle = style.trim()
        val payload = buildJsonObject {
            put("model", model)
            putJsonArray("input") {
                add(
                    buildJsonObject {
                        put("type", "user_input")
                        putJsonArray("content") {
                            add(
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", text)
                                    if (cleanStyle.isNotEmpty()) {
                                        putJsonArray("annotations") {
                                            add(
                                                buildJsonObject {
                                                    put("type", "speech_metadata")
                                                    put("style", cleanStyle)
                                                },
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    },
                )
            }
            putJsonObject("response_format") {
                put("type", "audio")
                put("mime_type", "audio/l16")
                put("sample_rate", GeminiTtsVoices.SAMPLE_RATE_HZ)
            }
            putJsonObject("generation_config") {
                putJsonArray("speech_config") {
                    add(buildJsonObject { put("voice", voiceName) })
                }
            }
        }
        return payload.toString()
    }

    private fun callInteractionsTts(
        apiKey: String,
        model: String,
        text: String,
        voiceName: String,
        style: String,
    ): TtsChunkResult {
        val body = buildRequestJson(model, text, voiceName, style).toRequestBody(jsonMediaType)
        val req = Request.Builder()
            .url("$baseUrl/interactions")
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(body)
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val friendly = when (resp.code) {
                        429 -> "Rate limit reached (HTTP 429) on $model. Wait a moment or retry the failed part later."
                        401, 403 -> "API key rejected (HTTP ${resp.code}). Check your Gemini key in Settings."
                        else -> "TTS failed on $model (HTTP ${resp.code})."
                    }
                    return TtsChunkResult.Failure(friendly, httpCode = resp.code)
                }
                val audioB64 = extractAudioBase64(rawBody)
                    ?: return TtsChunkResult.Failure("No audio returned by $model.", httpCode = 502)
                val decoded = Base64.decode(audioB64, Base64.DEFAULT)
                if (decoded.isEmpty()) {
                    return TtsChunkResult.Failure("Empty audio returned by $model.", httpCode = 502)
                }
                TtsChunkResult.Success(decoded, modelUsed = model)
            }
        }.getOrElse { err ->
            TtsChunkResult.Failure("Network error on $model: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    internal fun extractAudioBase64(responseJson: String): String? {
        return runCatching {
            val root = json.parseToJsonElement(responseJson).jsonObject
            // Modern Interactions API response: steps[].content[].data where type == "audio"
            val steps = root["steps"] as? JsonArray
            var latest: String? = null
            if (steps != null) {
                for (stepEl in steps) {
                    val stepObj = stepEl as? JsonObject ?: continue
                    if (stepObj["type"]?.jsonPrimitive?.contentOrNull != "model_output") continue
                    val content = stepObj["content"] as? JsonArray ?: continue
                    for (itemEl in content) {
                        val itemObj = itemEl as? JsonObject ?: continue
                        if (itemObj["type"]?.jsonPrimitive?.contentOrNull == "audio") {
                            itemObj["data"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
                                latest = it
                            }
                        }
                    }
                }
            }
            if (latest != null) return@runCatching latest
            // Fallback check for top-level output_audio.data if present
            (root["output_audio"] as? JsonObject)?.get("data")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
