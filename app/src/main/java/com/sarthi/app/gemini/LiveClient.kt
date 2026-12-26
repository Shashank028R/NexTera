package com.sarthi.app.gemini

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class LiveConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

/**
 * Gemini Live API WebSocket client supporting context window compression,
 * session resumption handles, GoAway proactive reconnects, and network-drop backoff.
 * Never logs API keys, WebSocket URLs, or audio data.
 */
class LiveClient(
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val logEvent: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow(LiveConnectionState.DISCONNECTED)
    val connectionState: StateFlow<LiveConnectionState> = _connectionState.asStateFlow()

    private val _hasResumptionHandle = MutableStateFlow(false)
    val hasResumptionHandle: StateFlow<Boolean> = _hasResumptionHandle.asStateFlow()

    private val _events = MutableSharedFlow<LiveServerEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<LiveServerEvent> = _events.asSharedFlow()

    private val running = AtomicBoolean(false)
    private val setupReady = AtomicBoolean(false)
    private val reconnectAttempt = AtomicInteger(0)

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var apiKey: String = ""

    @Volatile
    private var model: String = LiveProtocol.DEFAULT_LIVE_MODEL

    @Volatile
    private var voiceName: String = LiveProtocol.DEFAULT_VOICE_NAME

    @Volatile
    private var systemInstruction: String = LiveProtocol.LIVE_SYSTEM_INSTRUCTION

    @Volatile
    private var latestResumptionHandle: String? = null

    fun start(
        apiKey: String,
        model: String = LiveProtocol.DEFAULT_LIVE_MODEL,
        voiceName: String = LiveProtocol.DEFAULT_VOICE_NAME,
        systemInstruction: String = LiveProtocol.LIVE_SYSTEM_INSTRUCTION,
    ) {
        this.apiKey = apiKey.trim()
        this.model = model.trim().ifEmpty { LiveProtocol.DEFAULT_LIVE_MODEL }
        this.voiceName = voiceName.trim().ifEmpty { LiveProtocol.DEFAULT_VOICE_NAME }
        this.systemInstruction = systemInstruction.ifBlank { LiveProtocol.LIVE_SYSTEM_INSTRUCTION }
        if (this.apiKey.isEmpty()) {
            _connectionState.value = LiveConnectionState.ERROR
            return
        }
        if (running.getAndSet(true)) return

        reconnectAttempt.set(0)
        latestResumptionHandle = null
        _hasResumptionHandle.value = false
        connect(isReconnect = false)
    }

    fun stop() {
        running.set(false)
        setupReady.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        activeSocket?.close(1000, "User stopped voice session")
        activeSocket = null
        _connectionState.value = LiveConnectionState.DISCONNECTED
        logEvent("Live session stopped")
    }

    fun onNetworkAvailable() {
        if (!running.get()) return
        if (_connectionState.value == LiveConnectionState.RECONNECTING ||
            _connectionState.value == LiveConnectionState.ERROR
        ) {
            logEvent("Network available; reconnecting Live session")
            reconnectAttempt.set(0)
            reconnectJob?.cancel()
            connect(isReconnect = true)
        }
    }

    fun sendAudioChunk(base64Pcm16kMono: String) {
        if (!setupReady.get()) return
        activeSocket?.send(LiveProtocol.buildAudioChunkMessage(base64Pcm16kMono))
    }

    fun sendVideoFrame(base64Jpeg: String) {
        if (!setupReady.get()) return
        activeSocket?.send(LiveProtocol.buildVideoFrameMessage(base64Jpeg))
    }

    fun sendTextUpdate(text: String) {
        if (!setupReady.get()) return
        activeSocket?.send(LiveProtocol.buildTextMessage(text))
    }

    fun sendToolResponses(responses: List<LiveToolResponse>) {
        if (!running.get()) return
        activeSocket?.send(LiveProtocol.buildToolResponseMessage(responses))
    }

    private fun connect(isReconnect: Boolean) {
        if (!running.get()) return
        setupReady.set(false)
        _connectionState.value = if (isReconnect) {
            LiveConnectionState.RECONNECTING
        } else {
            LiveConnectionState.CONNECTING
        }

        activeSocket?.cancel()
        val request = Request.Builder()
            .url(LiveProtocol.buildWebSocketUrl(apiKey))
            .build()

        val resuming = !latestResumptionHandle.isNullOrBlank()
        logEvent(
            if (isReconnect) {
                "Live reconnecting (model=$model, resuming=$resuming)"
            } else {
                "Live connecting (model=$model)"
            },
        )

        activeSocket = client.newWebSocket(request, createListener())
    }

    private fun scheduleReconnect(reason: String, immediate: Boolean = false) {
        if (!running.get()) return
        setupReady.set(false)
        _connectionState.value = LiveConnectionState.RECONNECTING
        reconnectJob?.cancel()

        val delayMs = if (immediate) {
            250L
        } else {
            val attempt = reconnectAttempt.getAndIncrement().coerceAtMost(4)
            (1000L shl attempt).coerceAtMost(15_000L)
        }

        logEvent("Live reconnect scheduled in ${delayMs}ms ($reason)")
        reconnectJob = scope.launch {
            delay(delayMs)
            if (running.get()) {
                connect(isReconnect = true)
            }
        }
    }

    private fun createListener(): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (webSocket !== activeSocket) return
            val setupMsg = LiveProtocol.buildSetupMessage(
                model = model,
                voiceName = voiceName,
                systemInstruction = systemInstruction,
                resumptionHandle = latestResumptionHandle,
            )
            webSocket.send(setupMsg)
            logEvent("Live setup sent (voice=$voiceName, resuming=${!latestResumptionHandle.isNullOrBlank()})")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== activeSocket) return
            handleRawMessage(webSocket, text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (webSocket !== activeSocket) return
            handleRawMessage(webSocket, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket !== activeSocket) return
            webSocket.close(1000, null)
            if (running.get()) {
                scheduleReconnect("closing code=$code")
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket !== activeSocket) return
            setupReady.set(false)
            if (running.get()) {
                scheduleReconnect("closed code=$code")
            } else {
                _connectionState.value = LiveConnectionState.DISCONNECTED
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket !== activeSocket) return
            setupReady.set(false)
            val code = response?.code
            logEvent("Live failure (${t.javaClass.simpleName}, http=${code ?: "none"})")
            if (running.get()) {
                scheduleReconnect("failure ${t.javaClass.simpleName}")
            } else {
                _connectionState.value = LiveConnectionState.ERROR
            }
        }
    }

    private fun handleRawMessage(webSocket: WebSocket, rawJson: String) {
        val parsed = LiveProtocol.parseServerMessage(rawJson)
        for (event in parsed) {
            when (event) {
                LiveServerEvent.SetupComplete -> {
                    setupReady.set(true)
                    reconnectAttempt.set(0)
                    _connectionState.value = LiveConnectionState.CONNECTED
                    logEvent("Live session ready")
                }

                is LiveServerEvent.SessionResumptionUpdate -> {
                    if (event.resumable && !event.newHandle.isNullOrBlank()) {
                        latestResumptionHandle = event.newHandle
                        _hasResumptionHandle.value = true
                    }
                }

                is LiveServerEvent.GoAway -> {
                    logEvent("Live GoAway received (timeLeft=${event.timeLeft ?: "unknown"}); reconnecting")
                    // Proactively swap sockets using the saved resumption handle.
                    if (webSocket === activeSocket && running.get()) {
                        scheduleReconnect("GoAway", immediate = true)
                    }
                }

                else -> Unit
            }
            _events.tryEmit(event)
        }
    }

    companion object {
        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS) // Keep WebSocket open indefinitely.
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }

        fun defaultOkHttpClient(): OkHttpClient = sharedClient
    }
}
