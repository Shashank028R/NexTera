package com.sarthi.app.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sarthi.app.data.EncryptedApiKeyStore
import com.sarthi.app.gemini.ImageGenerationHelper
import com.sarthi.app.gemini.NanoBananaImageClient
import com.sarthi.app.gemini.QuotaDashboardState
import com.sarthi.app.gemini.SharedImageGenOutcome
import kotlinx.coroutines.launch
import java.io.File

/**
 * Minimal Images tool screen under Tools > Create > Images.
 * Shares ImageGenerationHelper, CloudflareImageStore / Gemini key, and RequestCounter(IMAGE)
 * with Chat and Voice — zero duplicated generation logic.
 * "Save to Gallery" writes to Pictures/NexTera ONLY on explicit user tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagesScreen(
    quotaDashboard: QuotaDashboardState,
    onOpenImageSettings: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiKey = remember(context) { EncryptedApiKeyStore.create(context).loadKey().orEmpty() }
    val providerSummary = remember(context, apiKey) {
        ImageGenerationHelper.activeProviderSummary(context, apiKey)
    }
    val configured = remember(context, apiKey) {
        ImageGenerationHelper.isConfigured(context, apiKey)
    }

    var prompt by rememberSaveable { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var generatedFile by remember { mutableStateOf<File?>(null) }
    var generatedCaption by remember { mutableStateOf<String?>(null) }
    var generatedModel by remember { mutableStateOf<String?>(null) }
    var savedOnce by remember { mutableStateOf(false) }

    val previewBitmap = remember(generatedFile) {
        generatedFile?.let { file ->
            runCatching { if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null }.getOrNull()
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xCC000000),
                    scrolledContainerColor = Color(0xEE000000),
                ),
                title = { Text("Images") },
                navigationIcon = {
                    TextButton(
                        onClick = onBack,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Back") }
                },
                actions = {
                    TextButton(
                        onClick = onOpenImageSettings,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Provider") }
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Provider & shared quota strip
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
                    StatusDot(active = configured && quotaDashboard.image.isHealthy)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = providerSummary,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                        )
                        Text(
                            text = "Images today: ${quotaDashboard.image.usedToday} • ${quotaDashboard.image.statusLabel} (shared with Chat)",
                            style = MaterialTheme.typography.bodySmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                }
            }

            // Prompt input card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = NexTeraColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text("Describe the image") },
                        placeholder = { Text("e.g., minimalist black and white mountain ridge at dusk") },
                        minLines = 2,
                        maxLines = 4,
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
                    Button(
                        onClick = {
                            val clean = prompt.trim()
                            if (clean.isEmpty()) return@Button
                            isGenerating = true
                            errorText = null
                            savedOnce = false
                            scope.launch {
                                when (
                                    val outcome = ImageGenerationHelper.generateAndSave(
                                        context = context,
                                        geminiApiKey = apiKey,
                                        prompt = clean,
                                    )
                                ) {
                                    is SharedImageGenOutcome.Success -> {
                                        generatedFile = outcome.file
                                        generatedCaption = outcome.caption
                                        generatedModel = outcome.modelUsed
                                    }

                                    is SharedImageGenOutcome.Failure -> {
                                        errorText = outcome.message
                                    }
                                }
                                isGenerating = false
                            }
                        },
                        enabled = !isGenerating && prompt.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        if (isGenerating) {
                            CircularProgressIndicator(
                                color = Color.Black,
                                strokeWidth = 2.dp,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Text("Generating…")
                        } else {
                            Text("Generate image")
                        }
                    }
                    if (!configured) {
                        OutlinedButton(
                            onClick = onOpenImageSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text("Configure API key in Settings")
                        }
                    }
                }
            }

            errorText?.let { err ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF1C0C0C),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, NexTeraColors.IndicatorRed),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.IndicatorRed,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }

            // Preview card (Save to Gallery runs strictly on tap)
            if (previewBitmap != null && generatedFile != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = NexTeraColors.SurfaceCard,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, NexTeraColors.BorderStrong),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Image(
                            bitmap = previewBitmap.asImageBitmap(),
                            contentDescription = generatedCaption ?: "Generated image",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp)),
                        )
                        generatedCaption?.let { cap ->
                            Text(
                                text = cap,
                                style = MaterialTheme.typography.bodySmall,
                                color = NexTeraColors.TextSecondary,
                            )
                        }
                        generatedModel?.let { model ->
                            Text(
                                text = "Model: $model",
                                style = MaterialTheme.typography.labelSmall,
                                color = NexTeraColors.TextMuted,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    val file = generatedFile ?: return@Button
                                    val ok = NanoBananaImageClient.saveToGallery(context, file)
                                    savedOnce = ok
                                    Toast.makeText(
                                        context,
                                        if (ok) "Saved to Pictures/NexTera" else "Could not save image",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Text(if (savedOnce) "Saved" else "Save to Gallery")
                            }
                            OutlinedButton(
                                onClick = {
                                    generatedFile = null
                                    generatedCaption = null
                                    generatedModel = null
                                    savedOnce = false
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Clear")
                            }
                        }
                        Text(
                            text = "Images stay private in app storage until you tap Save to Gallery.",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexTeraColors.TextMuted,
                        )
                    }
                }
            }
        }
    }
}
