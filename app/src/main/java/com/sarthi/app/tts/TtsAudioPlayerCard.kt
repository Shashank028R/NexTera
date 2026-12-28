package com.sarthi.app.tts

import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sarthi.app.R
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.NexTeraLineIcon
import kotlinx.coroutines.delay
import java.io.File

/**
 * Reusable monochrome playable WAV card for both Voice Studio and Chat.
 * Save & Share execute ONLY when the user explicitly taps them.
 */
@Composable
fun TtsAudioPlayerCard(
    wavFile: File,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var isPlaying by remember(wavFile.absolutePath) { mutableStateOf(false) }
    var positionMs by remember(wavFile.absolutePath) { mutableIntStateOf(0) }
    var durationMs by remember(wavFile.absolutePath) { mutableIntStateOf(0) }
    var savedOnce by remember(wavFile.absolutePath) { mutableStateOf(false) }
    var playerError by remember(wavFile.absolutePath) { mutableStateOf<String?>(null) }

    val mediaPlayer = remember(wavFile.absolutePath) {
        if (!wavFile.exists()) {
            playerError = "Audio file missing or cleared."
            null
        } else {
            runCatching {
                MediaPlayer().apply {
                    setDataSource(wavFile.absolutePath)
                    prepare()
                    setOnCompletionListener {
                        isPlaying = false
                        positionMs = 0
                        runCatching { seekTo(0) }
                    }
                }
            }.onFailure {
                playerError = "Could not load audio."
            }.getOrNull()
        }
    }

    LaunchedEffect(mediaPlayer) {
        durationMs = mediaPlayer?.duration?.coerceAtLeast(0) ?: 0
    }

    LaunchedEffect(isPlaying, mediaPlayer) {
        while (isPlaying && mediaPlayer != null) {
            positionMs = runCatching { mediaPlayer.currentPosition }.getOrDefault(positionMs)
            delay(180L)
        }
    }

    DisposableEffect(mediaPlayer) {
        onDispose {
            runCatching {
                mediaPlayer?.stop()
                mediaPlayer?.release()
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = NexTeraColors.SurfaceCard,
        border = BorderStroke(1.dp, NexTeraColors.BorderStrong),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FilledIconButton(
                    onClick = {
                        val mp = mediaPlayer ?: return@FilledIconButton
                        runCatching {
                            if (mp.isPlaying) {
                                mp.pause()
                                isPlaying = false
                            } else {
                                mp.start()
                                isPlaying = true
                            }
                        }
                    },
                    enabled = mediaPlayer != null,
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                    ),
                    modifier = Modifier.size(48.dp),
                ) {
                    NexTeraLineIcon(
                        iconRes = if (isPlaying) R.drawable.ic_line_pause else R.drawable.ic_line_play,
                        contentDescription = if (isPlaying) "Pause audio" else "Play audio",
                        tint = Color.Black,
                        size = 20.dp,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    subtitle?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                }
            }

            if (playerError != null) {
                Text(playerError!!, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.IndicatorRed)
            } else {
                val maxDur = durationMs.coerceAtLeast(1).toFloat()
                Slider(
                    value = positionMs.toFloat().coerceIn(0f, maxDur),
                    onValueChange = { next ->
                        positionMs = next.toInt()
                        runCatching { mediaPlayer?.seekTo(positionMs) }
                    },
                    valueRange = 0f..maxDur,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color(0xFF3A3A3A),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(formatMs(positionMs), style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                    Text(formatMs(durationMs), style = MaterialTheme.typography.labelSmall, color = NexTeraColors.TextSecondary)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val uri = WavAudioHelper.saveWavToDownloads(context, wavFile)
                            savedOnce = uri != null
                            Toast.makeText(
                                context,
                                if (uri != null) "Saved WAV to Downloads/NexTera" else "Could not save WAV",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(if (savedOnce) "Saved" else "Save")
                    }
                    OutlinedButton(
                        onClick = {
                            val ok = WavAudioHelper.shareWavFile(context, wavFile)
                            if (!ok) {
                                Toast.makeText(context, "Could not share WAV", Toast.LENGTH_SHORT).show()
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Share")
                    }
                }
            }
        }
    }
}

private fun formatMs(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val mins = totalSec / 60
    val secs = totalSec % 60
    return "%02d:%02d".format(mins, secs)
}
