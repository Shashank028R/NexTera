package com.sarthi.app.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sarthi.app.ui.NexTeraColors

/**
 * Optional local-only encrypted Profile editor.
 * Never included in AI prompts, logs, backups, or network calls.
 */
@Composable
fun ProfileScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { LocalProfileStore.create(context) }
    val initial = remember { store.load() }

    var name by rememberSaveable { mutableStateOf(initial.displayName) }
    var language by rememberSaveable { mutableStateOf(initial.preferredLanguage) }
    var notes by rememberSaveable { mutableStateOf(initial.notes) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = Color(0xFF0C0C0F),
            title = { Text("Delete local profile?") },
            text = { Text("This permanently deletes your encrypted local profile from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        store.delete()
                        name = ""
                        language = ""
                        notes = ""
                        statusMessage = "Local profile deleted."
                        showDeleteDialog = false
                    },
                ) { Text("Delete", color = NexTeraColors.IndicatorRed) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Local Profile",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            TextButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Back") }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Text(
                text = "All fields are optional. Stored encrypted on this device with Android Keystore AES-256-GCM and excluded from backup. Never added to prompts, logs, or network calls.",
                style = MaterialTheme.typography.bodySmall,
                color = NexTeraColors.TextSecondary,
                modifier = Modifier.padding(14.dp),
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NexTeraColors.SurfaceCard,
            border = BorderStroke(1.dp, NexTeraColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = language,
                    onValueChange = { language = it },
                    label = { Text("Preferred language (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Personal notes (optional)") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                statusMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = NexTeraColors.IndicatorGreen)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            store.save(LocalProfile(name, language, notes))
                            statusMessage = if (name.isBlank() && language.isBlank() && notes.isBlank()) {
                                "Empty profile cleared."
                            } else {
                                "Profile saved encrypted locally."
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Save") }
                    OutlinedButton(
                        onClick = { showDeleteDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) { Text("Delete", color = NexTeraColors.IndicatorRed) }
                }
            }
        }
    }
}
