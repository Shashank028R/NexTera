package com.sarthi.app.tts

import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sarthi.app.data.EncryptedApiKeyStore
import com.sarthi.app.gemini.QuotaDashboardState
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.StatusDot
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

private data class ChunkSynthState(
    val index: Int,
    val text: String,
    val pcmBytes: ByteArray? = null,
    val modelUsed: String? = null,
    val error: String? = null,
)

/**
 * Voice Studio under Tools > Create > Voice Studio.
 * Uses Gemini 3.8 prebuilt voices ONLY (no voice cloning), caches previews,
 * splits long scripts at sentence boundaries, supports cancel & retry-failed-only,
 * and saves/shares WAV strictly on user tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceStudioScreen(
    quotaDashboard: QuotaDashboardState,
    initialScript: String = "",
    onPrefillConsumed: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiKey = remember(context) { EncryptedApiKeyStore.create(context).loadKey().orEmpty() }
    val ttsClient = remember { GeminiTtsClient() }

    var script by rememberSaveable { mutableStateOf(initialScript) }
    androidx.compose.runtime.LaunchedEffect(initialScript) {
        if (initialScript.isNotBlank()) {
            script = initialScript
            onPrefillConsumed()
        }
    }
    var selectedVoice by rememberSaveable { mutableStateOf(GeminiTtsVoices.DEFAULT_VOICE) }
    var style by rememberSaveable { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var isPreviewing by remember { mutableStateOf(false) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var progressDone by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var synthJob by remember { mutableStateOf<Job?>(null) }
    var previewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var outputWavFile by remember { mutableStateOf<File?>(null) }
    var outputSummary by remember { mutableStateOf<String?>(null) }
    val chunks = remember { mutableStateListOf<ChunkSynthState>() }

    DisposableEffect(Unit) {
        onDispose {
            synthJob?.cancel()
            runCatching {
                previewPlayer?.stop()
                previewPlayer?.release()
            }
        }
    }

    fun buildCombinedWavIfComplete() {
        if (chunks.isEmpty() || chunks.any { it.pcmBytes == null }) return
        val wavBytes = WavAudioHelper.joinChunksToWav(chunks.mapNotNull { it.pcmBytes })
        val file = WavAudioHelper.saveTempWav(context, wavBytes, prefix = "studio")
        outputWavFile = file
        val modelsUsed = chunks.mapNotNull { it.modelUsed }.distinct().joinToString(", ")
        outputSummary = "$selectedVoice • ${chunks.size} part(s) • $modelsUsed"
        statusNotice = "Audio ready (${chunks.size} part(s))."
        statusIsError = false
    }

    fun runSynthesis(indicesToRun: List<Int>) {
        if (apiKey.isBlank()) {
            statusNotice = "Add your Gemini API key in Settings → AI & keys first."
            statusIsError = true
            return
        }
        isGenerating = true
        statusNotice = null
        statusIsError = false
        progressDone = chunks.count { it.pcmBytes != null }
        progressTotal = chunks.size

        synthJob = scope.launch {
            try {
                for (idx in indicesToRun) {
                    val item = chunks.getOrNull(idx) ?: continue
                    statusNotice = "Generating part ${idx + 1} of ${chunks.size}…"
                    when (
                        val res = ttsClient.synthesizeChunk(
                            apiKey = apiKey,
                            text = item.text,
                            voiceName = selectedVoice,
                            style = style,
                        )
                    ) {
                        is TtsChunkResult.Success -> {
                            chunks[idx] = item.copy(
                                pcmBytes = res.rawAudioBytes,
                                modelUsed = res.modelUsed,
                                error = null,
                            )
                            progressDone = chunks.count { it.pcmBytes != null }
                        }

                        is TtsChunkResult.Failure -> {
                            chunks[idx] = item.copy(error = res.message)
                            statusIsError = true
                        }
                    }
                }
                val failedCount = chunks.count { it.error != null }
                if (failedCount == 0) {
                    buildCombinedWavIfComplete()
                } else {
                    statusNotice = "$failedCount part(s) failed — tap Retry failed parts to finish."
                    statusIsError = true
                }
            } finally {
                isGenerating = false
            }
        }
    }

    val estChunks = remember(script) { TtsScriptChunker.split(script).size }
    val failedCount = chunks.count { it.error != null }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xCC000000),
                    scrolledContainerColor = Color(0xEE000000),
                ),
                title = { Text("Voice Studio") },
                navigationIcon = {
                    TextButton(
                        onClick = onBack,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Back") }
                },
                actions = {
                    TextButton(
                        onClick = {
                            val deleted = WavAudioHelper.clearTempAudio(context)
                            outputWavFile = null
                            outputSummary = null
                            Toast.makeText(context, "Cleared $deleted temp audio file(s)", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Clear temp", color = NexTeraColors.TextSecondary) }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Quota & model info card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = NexTeraColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusDot(active = apiKey.isNotBlank() && quotaDashboard.audio.isHealthy)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${GeminiTtsVoices.PRIMARY_MODEL} → lite fallback",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Audio today: ${quotaDashboard.audio.usedToday} • ${quotaDashboard.audio.statusLabel} • Prebuilt voices only",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                }
            }

            // Large script box + character count
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = NexTeraColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Script", style = MaterialTheme.typography.titleSmall, color = Color.White)
                        Text(
                            "${script.length} chars • ${estChunks.coerceAtLeast(if (script.isBlank()) 0 else 1)} part(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                    OutlinedTextField(
                        value = script,
                        onValueChange = { script = it },
                        placeholder = { Text("Paste or write your script here. Long scripts split cleanly at sentence ends.") },
                        minLines = 6,
                        maxLines = 12,
                        enabled = !isGenerating,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = Color(0xFF3A3A3A),
                            cursorColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = style,
                        onValueChange = { style = it },
                        label = { Text("Style (optional)") },
                        placeholder = { Text("e.g., calm, slow narrator") },
                        singleLine = true,
                        enabled = !isGenerating,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = Color(0xFF3A3A3A),
                            cursorColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Prebuilt voice picker + cached preview
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = NexTeraColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Voice: $selectedVoice",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                        )
                        OutlinedButton(
                            onClick = {
                                if (apiKey.isBlank()) {
                                    statusNotice = "Add your Gemini API key in Settings first."
                                    statusIsError = true
                                    return@OutlinedButton
                                }
                                isPreviewing = true
                                scope.launch {
                                    val res = ttsClient.getOrFetchPreview(context, apiKey, selectedVoice)
                                    isPreviewing = false
                                    res.onSuccess { previewFile ->
                                        runCatching {
                                            previewPlayer?.stop()
                                            previewPlayer?.release()
                                            previewPlayer = MediaPlayer().apply {
                                                setDataSource(previewFile.absolutePath)
                                                prepare()
                                                start()
                                            }
                                        }
                                    }.onFailure { err ->
                                        statusNotice = err.message ?: "Preview failed."
                                        statusIsError = true
                                    }
                                }
                            },
                            enabled = !isPreviewing && !isGenerating,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (isPreviewing) "Loading…" else "Preview")
                        }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (voice in GeminiTtsVoices.prebuilt) {
                            val active = voice.name == selectedVoice
                            OutlinedButton(
                                onClick = { selectedVoice = voice.name },
                                enabled = !isGenerating,
                                border = BorderStroke(
                                    1.dp,
                                    if (active) Color.White else NexTeraColors.BorderSubtle,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    "${voice.name} · ${voice.trait}",
                                    color = if (active) Color.White else NexTeraColors.TextSecondary,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    Text(
                        text = "Previews are cached locally to save quota. Script text is sent to Google Gemini TTS.",
                        style = MaterialTheme.typography.labelSmall,
                        color = NexTeraColors.TextMuted,
                    )
                }
            }

            // Generate / Cancel / Retry Failed controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isGenerating) {
                    Button(
                        onClick = {
                            synthJob?.cancel()
                            synthJob = null
                            isGenerating = false
                            statusNotice = "Cancelled."
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NexTeraColors.IndicatorRed,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                    ) { Text("Cancel") }
                } else {
                    Button(
                        onClick = {
                            val parts = TtsScriptChunker.split(script)
                            if (parts.isEmpty()) return@Button
                            chunks.clear()
                            outputWavFile = null
                            outputSummary = null
                            parts.forEachIndexed { idx, txt ->
                                chunks.add(ChunkSynthState(index = idx, text = txt))
                            }
                            runSynthesis(parts.indices.toList())
                        },
                        enabled = script.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 50.dp),
                    ) { Text("Generate audio") }
                    if (failedCount > 0) {
                        OutlinedButton(
                            onClick = {
                                val retryIndices = chunks.filter { it.error != null }.map { it.index }
                                runSynthesis(retryIndices)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp),
                        ) { Text("Retry failed ($failedCount)") }
                    }
                }
            }

            if (isGenerating && progressTotal > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(
                        progress = { progressDone.toFloat() / progressTotal.toFloat() },
                        color = Color.White,
                        trackColor = Color(0xFF262626),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "$progressDone / $progressTotal parts ready",
                        style = MaterialTheme.typography.labelSmall,
                        color = NexTeraColors.TextSecondary,
                    )
                }
            }

            statusNotice?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsError) NexTeraColors.IndicatorRed else NexTeraColors.IndicatorGreen,
                )
            }

            // Failed part details (shows exact HTTP 429 or error per chunk)
            for (chunk in chunks.filter { it.error != null }) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF1C0C0C),
                    border = BorderStroke(1.dp, NexTeraColors.IndicatorRed),
                ) {
                    Text(
                        text = "Part ${chunk.index + 1}: ${chunk.error}",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.IndicatorRed,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            // Playable WAV player card
            outputWavFile?.let { file ->
                TtsAudioPlayerCard(
                    wavFile = file,
                    title = "Generated narration",
                    subtitle = outputSummary,
                )
            }
        }
    }
}
