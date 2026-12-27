package com.sarthi.app.gemini

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface SharedImageGenOutcome {
    data class Success(
        val file: File,
        val modelUsed: String,
        val caption: String,
    ) : SharedImageGenOutcome

    data class Failure(
        val message: String,
        val httpCode: Int? = null,
    ) : SharedImageGenOutcome
}

/**
 * Single shared entry point for image generation across Chat, Tools -> Images, and Voice.
 * Reuses UnifiedImageGenerator, CloudflareImageStore / Gemini key, and RequestCounter(IMAGE).
 * Never saves to the public Gallery automatically — callers save only on explicit user tap.
 */
object ImageGenerationHelper {

    fun isConfigured(context: Context, geminiApiKey: String): Boolean {
        val cfConfigured = CloudflareImageStore.create(context).loadConfig().isConfigured
        return cfConfigured || geminiApiKey.isNotBlank()
    }

    fun activeProviderSummary(context: Context, geminiApiKey: String): String {
        val cf = CloudflareImageStore.create(context).loadConfig()
        return when {
            cf.isConfigured && cf.preferredProvider == ImageProviderChoice.CLOUDFLARE ->
                "Cloudflare • ${cf.model.substringAfterLast('/')}"
            geminiApiKey.isNotBlank() ->
                "Gemini Nano Banana"
            cf.isConfigured ->
                "Cloudflare • ${cf.model.substringAfterLast('/')}"
            else ->
                "Not configured"
        }
    }

    suspend fun generateAndSave(
        context: Context,
        geminiApiKey: String,
        prompt: String,
        referenceImageBase64: String? = null,
        referenceMimeType: String = "image/jpeg",
    ): SharedImageGenOutcome {
        val appCtx = context.applicationContext
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            return SharedImageGenOutcome.Failure("Enter an image prompt first.")
        }
        if (!isConfigured(appCtx, geminiApiKey)) {
            return SharedImageGenOutcome.Failure("Add Cloudflare Image AI or Gemini API key in Settings → AI & keys.")
        }

        RequestCounter.recordRequest(QuotaCategory.IMAGE)
        return when (
            val res = UnifiedImageGenerator.generate(
                context = appCtx,
                geminiApiKey = geminiApiKey,
                prompt = cleanPrompt,
                referenceImageBase64 = referenceImageBase64,
                referenceMimeType = referenceMimeType,
            )
        ) {
            is ImageGenResult.Success -> {
                RequestCounter.recordCategoryStatus(QuotaCategory.IMAGE, 200)
                val savedFile = withContext(Dispatchers.IO) {
                    NanoBananaImageClient.savePrivateImage(appCtx, res.bytes, res.mimeType)
                }
                val caption = res.caption?.takeIf { it.isNotBlank() } ?: "$cleanPrompt (${res.modelUsed})"
                SharedImageGenOutcome.Success(
                    file = savedFile,
                    modelUsed = res.modelUsed,
                    caption = caption,
                )
            }

            is ImageGenResult.Failure -> {
                RequestCounter.recordCategoryStatus(
                    QuotaCategory.IMAGE,
                    res.httpCode ?: 500,
                    res.message,
                )
                SharedImageGenOutcome.Failure(
                    message = res.message,
                    httpCode = res.httpCode,
                )
            }
        }
    }
}
