package com.sarthi.app.voice

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Required by Android for listing NexTera in Default Digital Assistant settings.
 * Intentionally does NOT open the microphone in the background or silently capture audio.
 */
class NexTeraRecognitionService : RecognitionService() {

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        Log.i(TAG, "NexTeraRecognitionService invoked; background dictation disabled (mic stays off)")
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(listener: Callback?) {
        // No active background capture to cancel.
    }

    override fun onStopListening(listener: Callback?) {
        // No active background capture to stop.
    }

    companion object {
        private const val TAG = "Sarthi"
    }
}
