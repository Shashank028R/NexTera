package com.sarthi.app.ui

import android.os.Build
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sarthi.app.R
import com.sarthi.app.agent.TaskStatus
import com.sarthi.app.agent.TaskUiState

enum class NexTeraTab(
    val screen: SarthiScreen,
    val label: String,
    @DrawableRes val iconRes: Int,
) {
    HOME(SarthiScreen.HOME, "Home", R.drawable.ic_line_home),
    CHAT(SarthiScreen.CHAT, "Chat", R.drawable.ic_line_chat),
    TOOLS(SarthiScreen.TOOLS, "Tools", R.drawable.ic_line_tools),
    SETTINGS(SarthiScreen.SETTINGS, "Settings", R.drawable.ic_line_settings),
}

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

fun supportsBackdropBlur(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * Monochrome frosted-glass top header bar for secondary screens (Research, Routines, Reminders, PDF).
 * Blurs ONLY the backdrop layer on API 31+ (keeps text/buttons razor sharp), with a solid dark fallback.
 */
@Composable
fun NexTeraFrostedTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    val reducedMotion = rememberReducedMotion()
    val useBlurLayer = supportsBackdropBlur() && !reducedMotion
    val bgColor = if (useBlurLayer) Color(0xC80C0C0F) else Color(0xF50A0A0A)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(bgColor)
                .then(if (useBlurLayer) Modifier.blur(12.dp) else Modifier),
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color.Transparent,
            border = BorderStroke(0.5.dp, Color(0x2EFFFFFF)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    TextButton(
                        onClick = onBack,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            "Back",
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                trailing?.invoke()
            }
        }
    }
}

@Composable
fun NexTeraLineIcon(
    @DrawableRes iconRes: Int,
    contentDescription: String? = null,
    tint: Color = Color.White,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier,
) {
    Icon(
        painter = painterResource(id = iconRes),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    )
}

@Composable
fun StatusDot(
    active: Boolean,
    size: Dp = 8.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (active) NexTeraColors.IndicatorGreen else NexTeraColors.IndicatorRed),
    )
}

/**
 * Monochrome frosted-glass 4-tab bottom navigation bar.
 * Uses a light blur backdrop layer on API 31+ (never blurring text/icons),
 * with a clean high-contrast solid fallback on older Android or reduced motion.
 */
@Composable
fun NexTeraBottomNavBar(
    currentScreen: SarthiScreen,
    onSelectTab: (NexTeraTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    val useBlurLayer = supportsBackdropBlur() && !reducedMotion
    val bgBrush = if (useBlurLayer) {
        Brush.verticalGradient(
            listOf(
                Color(0xC20C0C0F),
                Color(0xD8060608),
            ),
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color(0xF20A0A0A),
                Color(0xFA050505),
            ),
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        // Light frosted backdrop layer behind the bar (keeps icons/labels razor-sharp)
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(24.dp))
                .background(bgBrush)
                .then(if (useBlurLayer) Modifier.blur(12.dp) else Modifier),
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color.Transparent,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, Color(0x47FFFFFF)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (tab in NexTeraTab.entries) {
                    val selected = tab.screen == currentScreen
                    val contentColor = if (selected) Color.White else NexTeraColors.TextMuted
                    val pillColor = if (selected) Color(0x28FFFFFF) else Color.Transparent
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(pillColor)
                            .clickable { onSelectTab(tab) }
                            .semantics { contentDescription = tab.label }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        NexTeraLineIcon(
                            iconRes = tab.iconRes,
                            tint = contentColor,
                            size = 21.dp,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ToolRowCard(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = NexTeraColors.SurfaceCard,
        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF141416),
                border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    NexTeraLineIcon(iconRes = iconRes, tint = Color.White, size = 20.dp)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = NexTeraColors.TextPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = NexTeraColors.TextSecondary,
                )
            }
            NexTeraLineIcon(
                iconRes = R.drawable.ic_line_chevron_right,
                tint = NexTeraColors.TextMuted,
                size = 18.dp,
            )
        }
    }
}

@Composable
fun CollapsibleSection(
    title: String,
    subtitle: String? = null,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(if (reducedMotion) 0 else 160),
        label = "chevronRot",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = NexTeraColors.SurfaceCard,
        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = NexTeraColors.TextPrimary,
                    )
                    subtitle?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = NexTeraColors.TextSecondary,
                        )
                    }
                }
                NexTeraLineIcon(
                    iconRes = R.drawable.ic_line_chevron_down,
                    tint = NexTeraColors.TextSecondary,
                    size = 20.dp,
                    modifier = Modifier.rotate(rotation),
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = if (reducedMotion) fadeIn(tween(0)) else fadeIn(tween(160)) + expandVertically(tween(180)),
                exit = if (reducedMotion) fadeOut(tween(0)) else fadeOut(tween(120)) + shrinkVertically(tween(140)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
fun SectionHeaderText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = NexTeraColors.TextMuted,
        modifier = modifier.padding(top = 8.dp, bottom = 2.dp, start = 4.dp),
    )
}

@Composable
fun QuickActionTile(
    @DrawableRes iconRes: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 68.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = NexTeraColors.SurfaceCard,
        border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NexTeraLineIcon(iconRes = iconRes, tint = Color.White, size = 20.dp)
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = NexTeraColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Light frosted ModalBottomSheet for Quick Command & Ask-user replies so Home stays uncluttered.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickCommandSheet(
    taskInput: String,
    userReplyInput: String,
    taskState: TaskUiState,
    hasSavedKey: Boolean,
    isAccessibilityEnabled: Boolean,
    onTaskInputChanged: (String) -> Unit,
    onUserReplyInputChanged: (String) -> Unit,
    onRunTask: () -> Unit,
    onStopTask: () -> Unit,
    onSubmitReply: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isActive = taskState.status == TaskStatus.RUNNING || taskState.status == TaskStatus.ASKING_USER
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xEC0C0C0F),
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Run a phone task",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Step ${taskState.currentStep}/30 • ${taskState.status.name}",
                    style = MaterialTheme.typography.labelSmall,
                    color = NexTeraColors.TextSecondary,
                )
            }

            if (taskState.status == TaskStatus.ASKING_USER && taskState.pendingQuestion != null) {
                Text(
                    text = taskState.pendingQuestion.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
                OutlinedTextField(
                    value = userReplyInput,
                    onValueChange = onUserReplyInputChanged,
                    placeholder = { Text("Type your answer…", color = NexTeraColors.TextMuted) },
                    singleLine = true,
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
                    onClick = onSubmitReply,
                    enabled = userReplyInput.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) { Text("Reply") }
            } else {
                OutlinedTextField(
                    value = taskInput,
                    onValueChange = onTaskInputChanged,
                    placeholder = { Text("e.g., open YouTube, search weather…", color = NexTeraColors.TextMuted) },
                    enabled = !isActive,
                    maxLines = 3,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.White,
                        unfocusedBorderColor = Color(0xFF3A3A3A),
                        cursorColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!hasSavedKey || !isAccessibilityEnabled) {
                    Text(
                        text = "Finish API key & Accessibility setup in Settings to run phone tasks.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexTeraColors.IndicatorRed,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            onRunTask()
                            onDismiss()
                        },
                        enabled = !isActive && hasSavedKey && isAccessibilityEnabled && taskInput.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Run task") }
                    if (isActive) {
                        Button(
                            onClick = onStopTask,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NexTeraColors.IndicatorRed,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) { Text("STOP") }
                    }
                }
            }
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) { Text("Close") }
        }
    }
}
