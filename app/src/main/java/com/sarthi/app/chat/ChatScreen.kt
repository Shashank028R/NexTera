package com.sarthi.app.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.sarthi.app.R
import com.sarthi.app.gemini.NanoBananaImageClient
import com.sarthi.app.providers.AutoModelRouter
import com.sarthi.app.providers.ChatModelTag
import com.sarthi.app.tts.ChatAudioIntentParser
import com.sarthi.app.tts.TtsAudioPlayerCard
import com.sarthi.app.ui.NexTeraColors
import com.sarthi.app.ui.NexTeraLineIcon
import java.io.File
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    uiState: ChatUiState,
    conversations: List<ConversationEntity>,
    messages: List<ChatMessageEntity>,
    contentPadding: PaddingValues = PaddingValues(),
    onInputChanged: (String) -> Unit,
    onSearchChanged: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectConversation: (String) -> Unit,
    onNewConversation: () -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onAttachImage: (android.content.Context, android.net.Uri) -> Unit,
    onClearImage: () -> Unit,
    onSend: () -> Unit,
    onImagine: () -> Unit = {},
    onDoThis: () -> Unit,
    onOpenPdfEditor: () -> Unit = {},
    onStop: () -> Unit,
    onStartVoice: () -> Unit,
    onConfirmPaidModel: () -> Unit = {},
    onDismissPaidModel: () -> Unit = {},
    onApproveAlias: () -> Unit = {},
    onDismissAlias: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val localDisplayName = remember(context) {
        runCatching {
            com.sarthi.app.profile.LocalProfileStore.create(context).load().displayName.trim()
        }.getOrDefault("")
    }
    val listState = rememberLazyListState()
    var showConversationsSheet by remember { mutableStateOf(false) }
    var showModelMenu by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var renameDraft by rememberSaveable { mutableStateOf("") }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            onAttachImage(context, uri)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Title") },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        renameTarget?.let { onRenameConversation(it.id, renameDraft) }
                        renameTarget = null
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    if (showConversationsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showConversationsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xEC0C0C0F),
            contentColor = Color.White,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Chats", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TextButton(
                        onClick = {
                            onNewConversation()
                            showConversationsSheet = false
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("+ New") }
                }
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchChanged,
                    placeholder = { Text("Search chats…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(modifier = Modifier.height(280.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(conversations, key = { it.id }) { conv ->
                        val selected = conv.id == uiState.activeConversationId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    onSelectConversation(conv.id)
                                    showConversationsSheet = false
                                }
                                .background(
                                    if (selected) Color(0xFF1F1F24) else Color.Transparent,
                                    RoundedCornerShape(12.dp),
                                )
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = conv.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    renameTarget = conv
                                    renameDraft = conv.title
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Edit") }
                            TextButton(
                                onClick = { onDeleteConversation(conv.id) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Del", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }

    uiState.pendingPaidConfirm?.let { req ->
        AlertDialog(
            onDismissRequest = onDismissPaidModel,
            title = { Text("Use paid provider?") },
            text = {
                Text(
                    "NexTera wants to send this request to ${req.provider.displayName} (${req.model}), which is marked as paid.\n\nReason: ${req.reason}",
                )
            },
            confirmButton = {
                Button(onClick = onConfirmPaidModel) { Text("Allow once") }
            },
            dismissButton = {
                TextButton(onClick = onDismissPaidModel) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xBB000000),
                    scrolledContainerColor = Color(0xEE000000),
                ),
                title = {
                    Text(
                        text = localDisplayName.ifBlank { "NexTera" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {},
                actions = {
                    TextButton(
                        onClick = { showConversationsSheet = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Chats") }
                    TextButton(
                        onClick = { showModelMenu = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(AutoModelRouter.shortLabel(uiState.selectedModel))
                    }
                    DropdownMenu(
                        expanded = showModelMenu,
                        onDismissRequest = { showModelMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Auto (Local → Lite → Flash)") },
                            onClick = {
                                onSelectModel(AutoModelRouter.AUTO_MODEL_ID)
                                showModelMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("gemini-3.5-flash-lite (Fast, Free)") },
                            onClick = {
                                onSelectModel("gemini-3.5-flash-lite")
                                showModelMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("gemini-3.8-flash (Stronger, Free)") },
                            onClick = {
                                onSelectModel("gemini-3.8-flash")
                                showModelMenu = false
                            },
                        )
                        if (uiState.availableOpenAi) {
                            DropdownMenuItem(
                                text = { Text("gpt-4o-mini (OpenAI • Paid)") },
                                onClick = {
                                    onSelectModel("gpt-4o-mini")
                                    showModelMenu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("gpt-4o (OpenAI • Paid)") },
                                onClick = {
                                    onSelectModel("gpt-4o")
                                    showModelMenu = false
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(bottom = contentPadding.calculateBottomPadding())
                .imePadding(),
        ) {
            uiState.pendingAliasOffer?.let { offer ->
                Surface(
                    color = Color(0xFF141418),
                    border = BorderStroke(1.dp, NexTeraColors.BorderStrong),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Remember \"${offer.spokenName}\" = ${offer.chatDisplayName} (${offer.appLabel})?",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismissAlias) { Text("No") }
                        TextButton(onClick = onApproveAlias) { Text("Remember", color = NexTeraColors.IndicatorGreen) }
                    }
                }
            }

            uiState.statusNotice?.let { notice ->
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (messages.isEmpty()) {
                    item {
                        Text(
                            text = "Ask anything, attach an image, start voice, or tap \"Do this\" to run a phone task right here. Voice and text share this history.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                items(messages, key = { it.id }) { msg ->
                    val isUser = msg.role == "user"
                    val isTask = msg.role == "task"
                    val (modelBadge, displayText) = remember(msg.text) { ChatModelTag.strip(msg.text) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
                    ) {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = when {
                                    isUser -> MaterialTheme.colorScheme.primaryContainer
                                    isTask -> MaterialTheme.colorScheme.tertiaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                },
                            ),
                            modifier = Modifier.fillMaxWidth(if (isUser) 0.85f else 0.94f),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                val headerText = buildString {
                                    if (msg.source == "voice") append("Voice ")
                                    if (msg.hasImage) append("Image ")
                                    if (isTask) append("Task ")
                                    if (!modelBadge.isNullOrBlank() && !isUser) {
                                        if (isNotEmpty()) append("• ")
                                        append(modelBadge)
                                    }
                                }.trim()
                                if (headerText.isNotEmpty()) {
                                    Text(
                                        text = headerText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                }
                                if (msg.role == "model") {
                                    val audioPayload = ChatAudioIntentParser.parseChatMessage(displayText)
                                    val imgPayload = NanoBananaImageClient.parseChatMessageImage(displayText)
                                    if (audioPayload != null) {
                                        val (wavPath, audioLabel) = audioPayload
                                        val wavFile = remember(wavPath) { File(wavPath) }
                                        TtsAudioPlayerCard(
                                            wavFile = wavFile,
                                            title = audioLabel.ifBlank { "Audio reply" },
                                            subtitle = "Gemini TTS • WAV",
                                        )
                                    } else if (imgPayload != null) {
                                        val (imgPath, caption) = imgPayload
                                        val imgFile = remember(imgPath) { File(imgPath) }
                                        val bmp = remember(imgPath) {
                                            runCatching {
                                                if (imgFile.exists()) BitmapFactory.decodeFile(imgFile.absolutePath) else null
                                            }.getOrNull()
                                        }
                                        if (bmp != null) {
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = caption,
                                                contentScale = ContentScale.FillWidth,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp)),
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                        }
                                        if (caption.isNotBlank()) {
                                            Text(caption, style = MaterialTheme.typography.bodySmall)
                                        }
                                        if (bmp != null) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End,
                                            ) {
                                                TextButton(
                                                    onClick = {
                                                        val ok = NanoBananaImageClient.saveToGallery(context, imgFile)
                                                        Toast.makeText(
                                                            context,
                                                            if (ok) "Saved to Pictures/NexTera" else "Could not save image",
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    },
                                                ) { Text("Save to Gallery") }
                                            }
                                        }
                                    } else {
                                        MarkdownTextContent(displayText)
                                    }
                                } else {
                                    Text(displayText, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }

            // Attached image indicator
            uiState.attachedImageName?.let { label ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("📷 $label", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClearImage) { Text("Remove") }
                }
            }

            // Monochrome pill-shaped composer (grows up to 5 lines, Attach & Mic inside, crisp Send/Stop circle)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(28.dp),
                        color = Color(0xE6121215),
                        border = BorderStroke(1.dp, NexTeraColors.BorderStrong),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            IconButton(
                                onClick = {
                                    photoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                NexTeraLineIcon(
                                    iconRes = R.drawable.ic_line_paperclip,
                                    contentDescription = "Attach image",
                                    tint = Color.White,
                                    size = 20.dp,
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 13.dp, horizontal = 2.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (uiState.inputText.isEmpty()) {
                                    Text(
                                        text = "Message NexTera…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = NexTeraColors.TextMuted,
                                    )
                                }
                                BasicTextField(
                                    value = uiState.inputText,
                                    onValueChange = onInputChanged,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                                    cursorBrush = SolidColor(Color.White),
                                    minLines = 1,
                                    maxLines = 5,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            IconButton(
                                onClick = onStartVoice,
                                modifier = Modifier.size(48.dp),
                            ) {
                                NexTeraLineIcon(
                                    iconRes = R.drawable.ic_line_mic,
                                    contentDescription = "Start voice",
                                    tint = Color.White,
                                    size = 20.dp,
                                )
                            }
                        }
                    }

                    val busy = uiState.isGenerating || uiState.isTaskRunning
                    FilledIconButton(
                        onClick = { if (busy) onStop() else onSend() },
                        enabled = busy || uiState.inputText.isNotBlank(),
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (busy) NexTeraColors.IndicatorRed else Color.White,
                            contentColor = if (busy) Color.White else Color.Black,
                            disabledContainerColor = Color(0xFF27272A),
                            disabledContentColor = Color(0xFF71717A),
                        ),
                        modifier = Modifier.size(52.dp),
                    ) {
                        NexTeraLineIcon(
                            iconRes = if (busy) R.drawable.ic_line_stop else R.drawable.ic_line_send,
                            contentDescription = if (busy) "Stop" else "Send",
                            tint = if (busy) Color.White else if (uiState.inputText.isNotBlank()) Color.Black else Color(0xFF71717A),
                            size = 20.dp,
                        )
                    }
                }

                // Compact quick-mode pills below the composer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onImagine,
                        enabled = uiState.inputText.isNotBlank() && !uiState.isGenerating,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Imagine", color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                    OutlinedButton(
                        onClick = onDoThis,
                        enabled = uiState.inputText.isNotBlank() && !uiState.isTaskRunning,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Do this", color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                    OutlinedButton(
                        onClick = onOpenPdfEditor,
                        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
                        modifier = Modifier
                            .weight(0.75f)
                            .heightIn(min = 48.dp),
                    ) { Text("PDF", color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}

@Composable
private fun MarkdownTextContent(markdown: String) {
    val blocks = remember(markdown) { ChatMarkdownParser.parse(markdown) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (block in blocks) {
            when (block) {
                is MarkdownBlock.Heading -> Text(
                    text = block.text,
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleMedium
                        2 -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.labelLarge
                    },
                    fontWeight = FontWeight.Bold,
                )

                is MarkdownBlock.CodeBlock -> Surface(
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = block.code,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(8.dp),
                    )
                }

                is MarkdownBlock.Bullet -> Row(modifier = Modifier.fillMaxWidth()) {
                    Text("•", modifier = Modifier.width(14.dp), style = MaterialTheme.typography.bodyMedium)
                    Text(block.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }

                is MarkdownBlock.Paragraph -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
