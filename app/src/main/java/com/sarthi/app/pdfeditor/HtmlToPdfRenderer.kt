package com.sarthi.app.pdfeditor

import android.content.Context
import android.graphics.pdf.PdfDocument
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Strips executable/remote tags from AI-generated or PDF-derived HTML before local WebView rendering.
 * Prevents XSS/prompt-injection execution or outbound network leaks.
 */
object HtmlSanitizer {
    private val SCRIPT_BLOCK = Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val DANGEROUS_BLOCK = Regex("""<(?:iframe|object|embed|applet|frame|frameset)\b[^>]*>.*?</(?:iframe|object|embed|applet|frame|frameset)>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val DANGEROUS_SELF = Regex("""<(?:iframe|object|embed|applet|frame|base|meta\s+http-equiv)\b[^>]*/?>""", RegexOption.IGNORE_CASE)
    private val EVENT_HANDLER = Regex("""\s+on[a-z]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""", RegexOption.IGNORE_CASE)
    private val JS_HREF = Regex("""(href|src)\s*=\s*(?:"\s*javascript:[^"]*"|'\s*javascript:[^']*')""", RegexOption.IGNORE_CASE)

    fun extractHtmlBlock(rawModelOutput: String): String {
        val trimmed = rawModelOutput.trim()
        val fence = Regex("""```(?:html)?\s*(.*?)```""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(trimmed)
        val body = fence?.groupValues?.getOrNull(1)?.trim() ?: trimmed
        return sanitize(body)
    }

    fun sanitize(html: String): String {
        var out = SCRIPT_BLOCK.replace(html, "")
        out = DANGEROUS_BLOCK.replace(out, "")
        out = DANGEROUS_SELF.replace(out, "")
        out = EVENT_HANDLER.replace(out, "")
        out = JS_HREF.replace(out, "$1=\"#\"")
        return if (out.contains("<html", ignoreCase = true)) {
            out
        } else {
            """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <style>
                body { font-family: sans-serif; color: #111; background: #fff; margin: 28px; line-height: 1.4; }
                table { border-collapse: collapse; width: 100%; }
                th, td { border: 1px solid #ccc; padding: 6px 8px; text-align: left; }
              </style>
            </head>
            <body>$out</body>
            </html>
            """.trimIndent()
        }
    }
}

/**
 * Renders sanitized HTML locally into a crisp vector PDF using Android's built-in
 * WebView + `android.graphics.pdf.PdfDocument` (zero external dependencies, JS & network disabled).
 */
object HtmlToPdfRenderer {

    suspend fun renderHtmlToPdf(
        context: Context,
        rawHtml: String,
        outputFile: File,
        pageWidthPt: Int = 595,  // A4 width
        pageHeightPt: Int = 842, // A4 height
    ): File = withContext(Dispatchers.Main) {
        val safeHtml = HtmlSanitizer.sanitize(rawHtml)
        val renderWidthPx = (pageWidthPt * 2).coerceAtLeast(1000)

        suspendCancellableCoroutine { cont ->
            val webView = WebView(context.applicationContext).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.blockNetworkImage = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                setBackgroundColor(android.graphics.Color.WHITE)
            }

            var finished = false
            fun cleanup() {
                runCatching {
                    webView.stopLoading()
                    webView.destroy()
                }
            }

            cont.invokeOnCancellation {
                if (!finished) {
                    finished = true
                    cleanup()
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse =
                    WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (finished) return
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (finished) return@postDelayed
                        finished = true
                        try {
                            val widthSpec = View.MeasureSpec.makeMeasureSpec(renderWidthPx, View.MeasureSpec.EXACTLY)
                            val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                            webView.measure(widthSpec, heightSpec)
                            val totalMeasuredH = webView.measuredHeight.coerceAtLeast(pageHeightPt)
                            webView.layout(0, 0, renderWidthPx, totalMeasuredH)

                            val scale = pageWidthPt.toFloat() / renderWidthPx.toFloat()
                            val sliceHeightPx = (pageHeightPt.toFloat() / scale).toInt().coerceAtLeast(1)
                            val pageCount = ((totalMeasuredH + sliceHeightPx - 1) / sliceHeightPx).coerceIn(1, 20)

                            val pdfDoc = PdfDocument()
                            try {
                                for (i in 0 until pageCount) {
                                    val info = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, i + 1).create()
                                    val page = pdfDoc.startPage(info)
                                    val canvas = page.canvas
                                    canvas.drawColor(android.graphics.Color.WHITE)
                                    canvas.save()
                                    canvas.scale(scale, scale)
                                    canvas.translate(0f, -(i * sliceHeightPx).toFloat())
                                    webView.draw(canvas)
                                    canvas.restore()
                                    pdfDoc.finishPage(page)
                                }
                                outputFile.outputStream().use { out -> pdfDoc.writeTo(out) }
                            } finally {
                                pdfDoc.close()
                            }
                            cleanup()
                            if (cont.isActive) cont.resume(outputFile)
                        } catch (e: Exception) {
                            cleanup()
                            if (cont.isActive) cont.resumeWithException(e)
                        }
                    }, 220L)
                }
            }

            webView.loadDataWithBaseURL(null, safeHtml, "text/html", "UTF-8", null)
        }
    }
}
