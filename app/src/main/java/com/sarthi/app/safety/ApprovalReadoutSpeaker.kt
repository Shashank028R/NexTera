package com.sarthi.app.safety

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads exact approval details (recipient, number/app, message text) aloud via Android TTS
 * and notifies when playback finishes so voice approval only opens AFTER readout ends.
 * Zero extra permissions or dependencies required.
 */
class ApprovalReadoutSpeaker(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ready = AtomicBoolean(false)
    private val callbacks = ConcurrentHashMap<String, Pair<() -> Unit, () -> Unit>>()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var speaking: Boolean = false

    @Volatile
    private var pendingSpeak: Triple<String, String, Pair<() -> Unit, () -> Unit>>? = null

    fun isSpeaking(): Boolean = speaking

    fun speak(
        utteranceId: String,
        text: String,
        onDone: () -> Unit,
        onError: () -> Unit,
    ) {
        ensureInitialized()
        if (!ready.get()) {
            pendingSpeak = Triple(utteranceId, text, onDone to onError)
            return
        }
        speakNow(utteranceId, text, onDone, onError)
    }

    fun stop() {
        pendingSpeak = null
        speaking = false
        callbacks.clear()
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready.set(false)
    }

    private fun ensureInitialized() {
        if (tts != null) return
        mainHandler.post {
            if (tts != null) return@post
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.let { engine ->
                        runCatching {
                            engine.setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build(),
                            )
                            val res = engine.setLanguage(Locale.forLanguageTag("en-IN"))
                            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                                engine.language = Locale.US
                            }
                            engine.setSpeechRate(1.05f)
                            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(id: String?) {
                                    speaking = true
                                }

                                override fun onDone(id: String?) {
                                    speaking = false
                                    val pair = id?.let { callbacks.remove(it) } ?: return
                                    mainHandler.post { pair.first() }
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(id: String?) {
                                    speaking = false
                                    val pair = id?.let { callbacks.remove(it) } ?: return
                                    mainHandler.post { pair.second() }
                                }

                                override fun onError(id: String?, errorCode: Int) {
                                    speaking = false
                                    val pair = id?.let { callbacks.remove(it) } ?: return
                                    mainHandler.post { pair.second() }
                                }
                            })
                        }
                    }
                    ready.set(true)
                    pendingSpeak?.let { (id, text, pair) ->
                        pendingSpeak = null
                        speakNow(id, text, pair.first, pair.second)
                    }
                } else {
                    Log.w(TAG, "Approval TTS init failed status=$status")
                    pendingSpeak?.let { (_, _, pair) ->
                        pendingSpeak = null
                        mainHandler.post { pair.second() }
                    }
                }
            }
        }
    }

    private fun speakNow(
        utteranceId: String,
        text: String,
        onDone: () -> Unit,
        onError: () -> Unit,
    ) {
        val engine = tts ?: run {
            onError()
            return
        }
        callbacks[utteranceId] = onDone to onError
        speaking = true
        val res = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (res != TextToSpeech.SUCCESS) {
            speaking = false
            callbacks.remove(utteranceId)
            onError()
        }
    }

    companion object {
        private const val TAG = "Sarthi"
    }
}
