package com.sarthi.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import com.sarthi.app.ui.AudioLevelCalculator
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-duplex voice audio engine:
 * - Mic capture: PCM 16 kHz mono, VOICE_COMMUNICATION source with hardware AcousticEchoCanceler.
 * - Playback: PCM 24 kHz mono on a dedicated worker thread reading from [PlaybackQueueBuffer]
 *   with WRITE_NON_BLOCKING small slices so interruption stops audio immediately (never blocked
 *   behind WRITE_BLOCKING) and late chunks from old reply generations are discarded.
 */
class LiveAudioEngine(
    context: Context,
    private val onAudioChunkBase64: (String) -> Unit,
    private val onLevelChanged: (micLevel: Float, isOutput: Boolean) -> Unit = { _, _ -> },
    private val onPlaybackDrained: (generation: Long) -> Unit = {},
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val capturing = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val playbackQueue = PlaybackQueueBuffer()

    @Volatile
    private var lastLevelEmitMs: Long = 0L

    @Volatile
    private var lastWasPlayingData: Boolean = false

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        if (isMuted) {
            onLevelChanged(0f, false)
        }
    }

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var playbackThread: Thread? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private val trackStateLock = Any()
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL

    fun currentReplyGeneration(): Long = playbackQueue.currentGeneration()

    fun startNewReplyGeneration(): Long = playbackQueue.startNewReplyGeneration()

    fun hasBufferedAudio(): Boolean = playbackQueue.bufferedBytes() > 0

    fun isPlaybackPaused(): Boolean = playbackQueue.isPaused()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (capturing.getAndSet(true)) return true

        previousAudioMode = audioManager.mode
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            routeToMainSpeakerUnlessHeadsetConnected()
        }

        if (!startPlayback()) {
            stop()
            return false
        }

        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            Log.w(TAG, "Invalid AudioRecord buffer size: $minBuf")
            stop()
            return false
        }

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                INPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, CHUNK_BYTES * 2),
            )
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord creation failed: ${e.javaClass.simpleName}")
            stop()
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "AudioRecord failed to initialize")
            record.release()
            stop()
            return false
        }

        // Attach hardware echo canceller & noise suppressor to prevent self-interruption.
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
            Log.i(TAG, "AcousticEchoCanceler enabled=${echoCanceler?.enabled == true}")
        } else {
            Log.i(TAG, "AcousticEchoCanceler not available on device")
        }

        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        audioRecord = record
        runCatching { record.startRecording() }.onFailure {
            Log.w(TAG, "startRecording failed: ${it.javaClass.simpleName}")
            stop()
            return false
        }

        playbackThread = Thread(::runPlaybackLoop, "NexTera-AudioPlayback").apply {
            isDaemon = true
            start()
        }

        captureThread = Thread({
            val buffer = ByteArray(CHUNK_BYTES)
            while (capturing.get()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    if (!muted.get()) {
                        emitLevel(AudioLevelCalculator.computePcm16Rms(buffer, read), isOutput = false)
                        val encoded = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                        onAudioChunkBase64(encoded)
                    } else {
                        emitLevel(0f, isOutput = false)
                    }
                }
            }
        }, "NexTera-MicCapture").apply { start() }

        Log.i(TAG, "LiveAudioEngine started (16kHz in / 24kHz out, queued playback)")
        return true
    }

    /**
     * Enqueues decoded PCM onto the playback worker thread without blocking the caller.
     * Chunks from older/discarded generations are dropped immediately.
     */
    fun playPcm24kBase64(
        base64Data: String,
        generation: Long = playbackQueue.currentGeneration(),
    ): Boolean {
        if (!capturing.get()) return false
        val pcmBytes = runCatching { Base64.decode(base64Data, Base64.DEFAULT) }.getOrNull() ?: return false
        if (pcmBytes.isEmpty()) return false
        return playbackQueue.enqueue(generation, pcmBytes)
    }

    /**
     * Pauses and flushes hardware AudioTrack immediately WITHOUT blocking behind writes,
     * preserving unplayed PCM and exact byte offset so a false interruption can resume.
     */
    fun pausePlaybackForInterruption(): PlaybackQueueBuffer.PauseSnapshot {
        val startMs = System.currentTimeMillis()
        val snap = playbackQueue.pauseForBargeIn()
        synchronized(trackStateLock) {
            val track = audioTrack
            if (track != null) {
                runCatching {
                    track.pause()
                    track.flush()
                }
            }
        }
        lastWasPlayingData = false
        val flushMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        Log.i(
            TAG,
            "TIMING interrupt: gen=${snap.generation} flush_ms=${flushMs}ms buffered_bytes=${snap.bufferedBytes} action=pause",
        )
        return snap
    }

    /**
     * Resumes playback from the exact unplayed PCM byte offset saved on pause.
     */
    fun resumePausedPlayback(): Int {
        val restored = playbackQueue.resumePaused()
        if (restored > 0) {
            synchronized(trackStateLock) {
                val track = audioTrack
                if (track != null && track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { track.play() }
                }
            }
        }
        Log.i(TAG, "TIMING interrupt: gen=${playbackQueue.currentGeneration()} action=resume restored_bytes=$restored")
        return restored
    }

    /**
     * Immediately drops all queued, paused, and buffered hardware audio and advances the
     * reply generation ID so late chunks from the interrupted reply are discarded.
     */
    fun flushPlayback(): Pair<Long, Int> {
        val startMs = System.currentTimeMillis()
        val (newGen, dropped) = playbackQueue.discardAndAdvanceGeneration()
        synchronized(trackStateLock) {
            val track = audioTrack
            if (track != null) {
                runCatching {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }
        }
        lastWasPlayingData = false
        val flushMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        Log.i(TAG, "TIMING interrupt: gen=$newGen flush_ms=${flushMs}ms dropped_bytes=$dropped action=discard_flush")
        return newGen to dropped
    }

    private fun runPlaybackLoop() {
        while (capturing.get()) {
            val pair = playbackQueue.awaitHead(timeoutMs = 40L)
            if (pair == null) {
                if (lastWasPlayingData && !playbackQueue.isPaused() && !playbackQueue.hasPlayableAudio()) {
                    lastWasPlayingData = false
                    onPlaybackDrained(playbackQueue.currentGeneration())
                }
                continue
            }
            val (chunk, epoch) = pair
            val remaining = chunk.remaining
            if (remaining <= 0) {
                playbackQueue.markConsumed(epoch, 0)
                continue
            }
            val sliceLen = minOf(remaining, PLAYBACK_SLICE_BYTES)
            val written = synchronized(trackStateLock) {
                if (!capturing.get() || playbackQueue.isPaused() || playbackQueue.currentEpoch() != epoch) {
                    0
                } else {
                    val track = audioTrack ?: return@synchronized -1
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching { track.play() }
                    }
                    track.write(chunk.bytes, chunk.offset, sliceLen, AudioTrack.WRITE_NON_BLOCKING)
                }
            }
            if (written > 0) {
                lastWasPlayingData = true
                playbackQueue.markConsumed(epoch, written)
                emitLevel(AudioLevelCalculator.computePcm16Rms(chunk.bytes, written), isOutput = true)
            } else if (written == 0 && !playbackQueue.isPaused()) {
                // Hardware buffer momentarily full; yield briefly so pause/flush stays instant.
                runCatching { Thread.sleep(10L) }
            }
        }
    }

    fun stop() {
        if (!capturing.getAndSet(false) && audioRecord == null && audioTrack == null) return

        playbackQueue.close()
        playbackThread?.interrupt()
        playbackThread = null

        captureThread?.interrupt()
        captureThread = null

        runCatching { audioRecord?.stop() }
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { audioRecord?.release() }
        audioRecord = null

        synchronized(trackStateLock) {
            runCatching { audioTrack?.pause() }
            runCatching { audioTrack?.flush() }
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            audioTrack = null
        }

        runCatching {
            audioManager.clearCommunicationDevice()
            audioManager.mode = previousAudioMode
        }

        Log.i(TAG, "LiveAudioEngine stopped")
    }

    private fun emitLevel(level: Float, isOutput: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastLevelEmitMs >= 65L) {
            lastLevelEmitMs = now
            onLevelChanged(level, isOutput)
        }
    }

    private fun routeToMainSpeakerUnlessHeadsetConnected() {
        val devices = audioManager.availableCommunicationDevices
        val externalHeadset = devices.firstOrNull { device ->
            device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val preferred = externalHeadset
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        if (preferred != null) {
            val ok = audioManager.setCommunicationDevice(preferred)
            Log.i(TAG, "Communication audio routed to type=${preferred.type} ok=$ok")
        }
    }

    private fun startPlayback(): Boolean {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            Log.w(TAG, "Invalid AudioTrack buffer size: $minBuf")
            return false
        }

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(OUTPUT_SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minBuf * 2, 16_384))
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack creation failed: ${e.javaClass.simpleName}")
            return false
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return false
        }

        track.play()
        audioTrack = track
        return true
    }

    companion object {
        private const val TAG = "Sarthi"
        const val INPUT_SAMPLE_RATE_HZ = 16_000
        const val OUTPUT_SAMPLE_RATE_HZ = 24_000
        // 30 ms of 16 kHz mono 16-bit PCM (960 bytes) — cuts mic buffering latency vs 100 ms chunks.
        const val CHUNK_BYTES = 960
        // 40 ms of 24 kHz mono 16-bit PCM (1920 bytes) — short non-blocking slices keep pause/flush instant.
        const val PLAYBACK_SLICE_BYTES = 1_920
    }
}
