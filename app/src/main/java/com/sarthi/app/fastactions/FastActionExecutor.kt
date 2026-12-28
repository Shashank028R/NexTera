package com.sarthi.app.fastactions

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.app.NotificationManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.sarthi.app.access.ContactLookup
import com.sarthi.app.access.ContactLookupResult
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.notifications.NexTeraNotificationListenerService
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.ApprovalFingerprint
import com.sarthi.app.safety.ApprovalKind
import com.sarthi.app.safety.SafetyDecision
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Fast Actions Layer — tries deterministic, zero-planner paths strictly in order:
 * 1) Direct Android API or Intent
 * 2) Notification Quick Reply (RemoteInput)
 * 3) Deep link + verified single tap (through SafetyGate)
 * 4) Existing multi-step TaskRunner (caller handles FallbackToAgent)
 *
 * Safety invariants:
 * - Calls & messages ALWAYS require explicit user Allow with recipient & exact text shown.
 * - Ambiguous contact matches ALWAYS ask the user to clarify.
 * - Payments stay blocked/manual (never parsed into a fast action).
 * - Never claims delivery/toggle succeeded if Android cannot verify it.
 */
object FastActionExecutor {
    private const val TAG = "Sarthi"
    private val json = Json { ignoreUnknownKeys = true }
    private val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

    suspend fun tryExecute(context: Context, rawInput: String): FastActionOutcome {
        val cmd = FastActionParser.parse(rawInput)
            ?: return FastActionOutcome.FallbackToAgent("No fast action matched.")
        return executeCommand(context, cmd)
    }

    suspend fun executeCommand(context: Context, cmd: FastActionCommand): FastActionOutcome {
        val startMs = System.currentTimeMillis()
        val outcome = when (cmd) {
            is FastActionCommand.SetAlarm -> executeSetAlarm(context, cmd, startMs)
            is FastActionCommand.SetTimer -> executeSetTimer(context, cmd, startMs)
            is FastActionCommand.SetTorch -> executeSetTorch(context, cmd, startMs)
            is FastActionCommand.SetVolume -> executeSetVolume(context, cmd, startMs)
            is FastActionCommand.Media -> executeMediaControl(context, cmd, startMs)
            is FastActionCommand.SetBrightness -> executeSetBrightness(context, cmd, startMs)
            is FastActionCommand.SetDnd -> executeSetDnd(context, cmd, startMs)
            is FastActionCommand.Connectivity -> executeConnectivity(context, cmd, startMs)
            is FastActionCommand.Call -> executeCall(cmd, startMs)
            is FastActionCommand.SendSms -> executeSms(context, cmd, startMs)
            is FastActionCommand.ReplyNotification -> executeQuickReply(context, cmd, startMs)
            is FastActionCommand.SendWhatsApp -> executeWhatsApp(context, cmd, startMs)
            is FastActionCommand.OpenInstagramChat -> executeInstagram(context, cmd, startMs)
        }
        val elapsed = System.currentTimeMillis() - startMs
        if (outcome.isHandled()) {
            Log.i(
                TAG,
                "TIMING fast_action cmd=${cmd.javaClass.simpleName} outcome=${outcome.javaClass.simpleName} elapsed=${elapsed}ms api_calls=0",
            )
        }
        return outcome
    }

    // ---- Layer 1: Direct Android API or Intent ----

    private fun executeSetAlarm(
        context: Context,
        cmd: FastActionCommand.SetAlarm,
        startMs: Long,
    ): FastActionOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, cmd.hour24)
            putExtra(AlarmClock.EXTRA_MINUTES, cmd.minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (cmd.label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, cmd.label)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return FastActionOutcome.FallbackToAgent("No Clock app handles SET_ALARM on this device.")
        }
        return runCatching {
            context.startActivity(intent)
            val hhmm = String.format(Locale.getDefault(), "%02d:%02d", cmd.hour24, cmd.minute)
            val labelText = if (cmd.label.isNotBlank()) " (${cmd.label})" else ""
            FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = "Requested alarm for $hhmm$labelText via Clock app (skip UI enabled; some clock apps may still show confirmation).",
                deliveryVerified = false,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse { err ->
            FastActionOutcome.FallbackToAgent("Alarm intent failed: ${err.javaClass.simpleName}")
        }
    }

    private fun executeSetTimer(
        context: Context,
        cmd: FastActionCommand.SetTimer,
        startMs: Long,
    ): FastActionOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, cmd.durationSeconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (cmd.label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, cmd.label)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return FastActionOutcome.FallbackToAgent("No Clock app handles SET_TIMER on this device.")
        }
        return runCatching {
            context.startActivity(intent)
            val durLabel = formatDuration(cmd.durationSeconds)
            val labelText = if (cmd.label.isNotBlank()) " (${cmd.label})" else ""
            FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = "Requested $durLabel timer$labelText via Clock app (skip UI enabled; some clock apps may still show confirmation).",
                deliveryVerified = false,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse { err ->
            FastActionOutcome.FallbackToAgent("Timer intent failed: ${err.javaClass.simpleName}")
        }
    }

    private fun executeSetTorch(
        context: Context,
        cmd: FastActionCommand.SetTorch,
        startMs: Long,
    ): FastActionOutcome {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return FastActionOutcome.FallbackToAgent("CameraManager unavailable.")
        val camId = runCatching {
            cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull() ?: return FastActionOutcome.FallbackToAgent("No camera flash found on this device.")

        return runCatching {
            cm.setTorchMode(camId, cmd.enabled)
            FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = if (cmd.enabled) "Flashlight turned ON." else "Flashlight turned OFF.",
                deliveryVerified = true,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse { err ->
            FastActionOutcome.FallbackToAgent("Could not toggle flashlight: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun executeSetVolume(
        context: Context,
        cmd: FastActionCommand.SetVolume,
        startMs: Long,
    ): FastActionOutcome {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return FastActionOutcome.FallbackToAgent("AudioManager unavailable.")
        val streamType = when (cmd.stream) {
            VolumeStreamKind.MEDIA -> AudioManager.STREAM_MUSIC
            VolumeStreamKind.RING -> AudioManager.STREAM_RING
            VolumeStreamKind.ALARM -> AudioManager.STREAM_ALARM
            VolumeStreamKind.CALL -> AudioManager.STREAM_VOICE_CALL
        }
        return runCatching {
            when {
                cmd.mute == true -> {
                    am.adjustStreamVolume(streamType, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    FastActionOutcome.Executed(FastActionLayer.DIRECT_API, "Muted ${cmd.stream.label} volume.", true, System.currentTimeMillis() - startMs)
                }
                cmd.mute == false -> {
                    am.adjustStreamVolume(streamType, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    FastActionOutcome.Executed(FastActionLayer.DIRECT_API, "Unmuted ${cmd.stream.label} volume.", true, System.currentTimeMillis() - startMs)
                }
                cmd.delta != null -> {
                    val dir = if (cmd.delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                    repeat(2) { am.adjustStreamVolume(streamType, dir, AudioManager.FLAG_SHOW_UI) }
                    val word = if (cmd.delta > 0) "Increased" else "Lowered"
                    FastActionOutcome.Executed(FastActionLayer.DIRECT_API, "$word ${cmd.stream.label} volume.", true, System.currentTimeMillis() - startMs)
                }
                cmd.levelPercent != null -> {
                    val max = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
                    val target = ((cmd.levelPercent.coerceIn(0, 100) / 100f) * max).toInt().coerceIn(0, max)
                    am.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI)
                    FastActionOutcome.Executed(
                        FastActionLayer.DIRECT_API,
                        "Set ${cmd.stream.label} volume to ${cmd.levelPercent}% ($target/$max).",
                        true,
                        System.currentTimeMillis() - startMs,
                    )
                }
                else -> FastActionOutcome.FallbackToAgent("No volume change specified.")
            }
        }.getOrElse { err ->
            FastActionOutcome.NeedsPermission(
                FastActionLayer.DIRECT_API,
                "Do Not Disturb / Audio",
                "Could not change ${cmd.stream.label} volume (${err.javaClass.simpleName}). Check Do Not Disturb access if muted.",
                System.currentTimeMillis() - startMs,
            )
        }
    }

    private fun executeMediaControl(
        context: Context,
        cmd: FastActionCommand.Media,
        startMs: Long,
    ): FastActionOutcome {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return FastActionOutcome.FallbackToAgent("AudioManager unavailable.")
        val keyCode = when (cmd.command) {
            MediaCommand.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaCommand.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaCommand.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaCommand.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaCommand.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        return runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            val label = when (cmd.command) {
                MediaCommand.PLAY -> "Sent play media command."
                MediaCommand.PAUSE -> "Sent pause media command."
                MediaCommand.PLAY_PAUSE -> "Sent play/pause media command."
                MediaCommand.NEXT -> "Sent next track command."
                MediaCommand.PREVIOUS -> "Sent previous track command."
            }
            FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = "$label (Playback depends on the active media app.)",
                deliveryVerified = false,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse { err ->
            FastActionOutcome.FallbackToAgent("Media key dispatch failed: ${err.javaClass.simpleName}")
        }
    }

    private fun executeSetBrightness(
        context: Context,
        cmd: FastActionCommand.SetBrightness,
        startMs: Long,
    ): FastActionOutcome {
        if (!Settings.System.canWrite(context)) {
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
            return FastActionOutcome.NeedsPermission(
                layer = FastActionLayer.DIRECT_API,
                permissionLabel = "Modify system settings (WRITE_SETTINGS)",
                message = "Opened \"Modify system settings\". Allow NexTera there to change brightness directly.",
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }
        return runCatching {
            val pct = cmd.levelPercent.coerceIn(0, 100)
            val rawVal = ((pct / 100f) * 255f).toInt().coerceIn(5, 255)
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                rawVal,
            )
            FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = "Set screen brightness to $pct%.",
                deliveryVerified = true,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse { err ->
            FastActionOutcome.FallbackToAgent("Brightness update failed: ${err.javaClass.simpleName}")
        }
    }

    private fun executeSetDnd(
        context: Context,
        cmd: FastActionCommand.SetDnd,
        startMs: Long,
    ): FastActionOutcome {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return FastActionOutcome.FallbackToAgent("NotificationManager unavailable.")
        if (!nm.isNotificationPolicyAccessGranted) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return FastActionOutcome.NeedsPermission(
                layer = FastActionLayer.DIRECT_API,
                permissionLabel = "Do Not Disturb access (ACCESS_NOTIFICATION_POLICY)",
                message = "Opened Do Not Disturb access settings. Allow NexTera there to toggle DND directly.",
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }
        return runCatching {
            val filter = if (cmd.enabled) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
            nm.setInterruptionFilter(filter)
            FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = if (cmd.enabled) "Do Not Disturb turned ON." else "Do Not Disturb turned OFF.",
                deliveryVerified = true,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse { err ->
            FastActionOutcome.FallbackToAgent("DND update failed: ${err.javaClass.simpleName}")
        }
    }

    private fun executeConnectivity(
        context: Context,
        cmd: FastActionCommand.Connectivity,
        startMs: Long,
    ): FastActionOutcome {
        return when (cmd.kind) {
            ConnectivityKind.WIFI -> {
                val panelIntent = Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val opened = runCatching { context.startActivity(panelIntent); true }.getOrDefault(false)
                if (opened) {
                    FastActionOutcome.Executed(
                        layer = FastActionLayer.DIRECT_API,
                        message = "Opened the Android Wi-Fi panel so you can toggle Wi-Fi (Android restricts direct silent toggling).",
                        deliveryVerified = false,
                        elapsedMs = System.currentTimeMillis() - startMs,
                    )
                } else {
                    FastActionOutcome.FallbackToAgent("Wi-Fi panel unavailable; falling back to Settings.")
                }
            }
            ConnectivityKind.BLUETOOTH -> {
                if (cmd.enabled == true) {
                    val hasBtPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    if (hasBtPerm) {
                        val reqIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        val ok = runCatching { context.startActivity(reqIntent); true }.getOrDefault(false)
                        if (ok) {
                            return FastActionOutcome.Executed(
                                layer = FastActionLayer.DIRECT_API,
                                message = "Opened Bluetooth enable dialog for your confirmation.",
                                deliveryVerified = false,
                                elapsedMs = System.currentTimeMillis() - startMs,
                            )
                        }
                    }
                }
                val settingsIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val ok = runCatching { context.startActivity(settingsIntent); true }.getOrDefault(false)
                if (ok) {
                    FastActionOutcome.Executed(
                        layer = FastActionLayer.DIRECT_API,
                        message = "Opened Bluetooth settings (Android requires user confirmation to toggle Bluetooth).",
                        deliveryVerified = false,
                        elapsedMs = System.currentTimeMillis() - startMs,
                    )
                } else {
                    FastActionOutcome.FallbackToAgent("Could not open Bluetooth dialog or settings.")
                }
            }
        }
    }

    private suspend fun executeCall(
        cmd: FastActionCommand.Call,
        startMs: Long,
    ): FastActionOutcome {
        return when (val res = SarthiAccessibilityService.executeAction(AgentAction.CallContact(cmd.target, cmd.speakerphone))) {
            is ActionResult.Success -> FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = res.message,
                deliveryVerified = false, // Carrier/call connect cannot be guaranteed locally.
                elapsedMs = System.currentTimeMillis() - startMs,
            )
            is ActionResult.Denied -> FastActionOutcome.Denied(FastActionLayer.DIRECT_API, res.reason, System.currentTimeMillis() - startMs)
            is ActionResult.Blocked -> FastActionOutcome.Blocked(FastActionLayer.DIRECT_API, res.reason, System.currentTimeMillis() - startMs)
            is ActionResult.Cancelled -> FastActionOutcome.Denied(FastActionLayer.DIRECT_API, res.reason, System.currentTimeMillis() - startMs)
            is ActionResult.Error -> {
                if (res.message.contains("Multiple contacts match", ignoreCase = true) ||
                    res.message.contains("No contact found", ignoreCase = true)
                ) {
                    FastActionOutcome.NeedsClarification(FastActionLayer.DIRECT_API, res.message, System.currentTimeMillis() - startMs)
                } else {
                    FastActionOutcome.NeedsPermission(FastActionLayer.DIRECT_API, "Phone / Contacts", res.message, System.currentTimeMillis() - startMs)
                }
            }
        }
    }

    private suspend fun executeSms(
        context: Context,
        cmd: FastActionCommand.SendSms,
        startMs: Long,
    ): FastActionOutcome {
        val resolved = when (val lookup = ContactLookup.resolve(context, cmd.target)) {
            is ContactLookupResult.Found -> lookup.contact
            is ContactLookupResult.Ambiguous -> {
                val options = lookup.candidates.joinToString(", ") {
                    if (!it.name.isNullOrBlank()) "${it.name} (${it.number})" else it.number
                }
                return FastActionOutcome.NeedsClarification(
                    FastActionLayer.DIRECT_API,
                    "Multiple contacts match \"${cmd.target}\": $options. Which one should I text?",
                    System.currentTimeMillis() - startMs,
                )
            }
            is ContactLookupResult.NotFound ->
                return FastActionOutcome.NeedsClarification(
                    FastActionLayer.DIRECT_API,
                    "No contact found matching \"${cmd.target}\".",
                    System.currentTimeMillis() - startMs,
                )
            is ContactLookupResult.PermissionMissing ->
                return FastActionOutcome.NeedsPermission(
                    FastActionLayer.DIRECT_API,
                    "Contacts (READ_CONTACTS)",
                    lookup.message,
                    System.currentTimeMillis() - startMs,
                )
        }

        val recipient = if (!resolved.name.isNullOrBlank()) "${resolved.name} (${resolved.number})" else resolved.number
        val confirm = SafetyDecision.Confirm(
            reason = "Sending an SMS requires your approval.",
            appLabel = "Messages (SMS)",
            actionSummary = "Send SMS to $recipient: \"${cmd.text}\"",
            voiceApprovalEligible = true,
            approvalKind = ApprovalKind.MESSAGE,
            recipient = recipient,
            appOrNumber = resolved.number,
            messageText = cmd.text,
            fingerprint = ApprovalFingerprint.compute(
                kind = ApprovalKind.MESSAGE,
                packageName = "sms",
                recipient = recipient,
                appOrNumber = resolved.number,
                messageText = cmd.text,
                actionSummary = "Send SMS to $recipient: \"${cmd.text}\"",
            ),
        )
        val approved = SarthiAccessibilityService.requestMessageApproval(confirm)
        if (!approved) {
            return FastActionOutcome.Denied(FastActionLayer.DIRECT_API, "SMS not approved or timed out.", System.currentTimeMillis() - startMs)
        }

        val hasSmsPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        if (!hasSmsPerm) {
            val composerIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(resolved.number)}")).apply {
                putExtra("sms_body", cmd.text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching {
                context.startActivity(composerIntent)
                FastActionOutcome.Executed(
                    layer = FastActionLayer.DIRECT_API,
                    message = "Opened SMS app for $recipient with your message ready. Tap Send yourself (direct SEND_SMS is omitted for Android 15 Play Protect compatibility).",
                    deliveryVerified = false,
                    elapsedMs = System.currentTimeMillis() - startMs,
                )
            }.getOrElse {
                FastActionOutcome.NeedsPermission(FastActionLayer.DIRECT_API, "SMS app", "No SMS app available to open.", System.currentTimeMillis() - startMs)
            }
        }

        return runCatching {
            val smsManager = context.getSystemService(SmsManager::class.java)
                ?: return FastActionOutcome.FallbackToAgent("SmsManager unavailable.")
            val parts = smsManager.divideMessage(cmd.text)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(resolved.number, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(resolved.number, null, cmd.text, null, null)
            }
            FastActionOutcome.Executed(
                layer = FastActionLayer.DIRECT_API,
                message = "SMS to $recipient handed to carrier.",
                deliveryVerified = false, // Carrier delivery report not wired.
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse { err ->
            FastActionOutcome.FallbackToAgent("Direct SMS failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    // ---- Layer 2: Notification Quick Reply ----

    private suspend fun executeQuickReply(
        context: Context,
        cmd: FastActionCommand.ReplyNotification,
        startMs: Long,
        packageFilter: Set<String>? = null,
    ): FastActionOutcome {
        val targets = NexTeraNotificationListenerService.findQuickReplyTargets(
            context = context,
            senderQuery = cmd.senderQuery,
            packageFilter = packageFilter,
        )
        if (targets.isEmpty()) {
            return FastActionOutcome.FallbackToAgent("No active replyable notification from \"${cmd.senderQuery}\".")
        }
        if (targets.size > 1) {
            val options = targets.take(5).joinToString(", ") { "${it.senderTitle} (${it.appLabel})" }
            return FastActionOutcome.NeedsClarification(
                FastActionLayer.NOTIFICATION_QUICK_REPLY,
                "Multiple notifications match \"${cmd.senderQuery}\": $options. Which one should I reply to?",
                System.currentTimeMillis() - startMs,
            )
        }
        val target = targets.first()
        val confirm = SafetyDecision.Confirm(
            reason = "Sending a notification reply requires your approval.",
            appLabel = target.appLabel,
            actionSummary = "Reply to ${target.senderTitle} in ${target.appLabel}: \"${cmd.text}\"",
            voiceApprovalEligible = true,
            approvalKind = ApprovalKind.MESSAGE,
            recipient = target.senderTitle,
            appOrNumber = target.appLabel,
            messageText = cmd.text,
            fingerprint = ApprovalFingerprint.compute(
                kind = ApprovalKind.MESSAGE,
                packageName = target.packageName,
                recipient = target.senderTitle,
                appOrNumber = target.appLabel,
                messageText = cmd.text,
                actionSummary = "Reply to ${target.senderTitle} in ${target.appLabel}: \"${cmd.text}\"",
            ),
        )
        val approved = SarthiAccessibilityService.requestMessageApproval(confirm)
        if (!approved) {
            return FastActionOutcome.Denied(FastActionLayer.NOTIFICATION_QUICK_REPLY, "Reply not approved or timed out.", System.currentTimeMillis() - startMs)
        }
        return when (val res = NexTeraNotificationListenerService.sendQuickReply(context, target, cmd.text)) {
            is ActionResult.Success -> FastActionOutcome.Executed(
                layer = FastActionLayer.NOTIFICATION_QUICK_REPLY,
                message = res.message,
                deliveryVerified = false,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
            else -> FastActionOutcome.FallbackToAgent("Quick reply failed.")
        }
    }

    // ---- Layer 3: Deep Link + Verified One Tap ----

    private suspend fun executeWhatsApp(
        context: Context,
        cmd: FastActionCommand.SendWhatsApp,
        startMs: Long,
    ): FastActionOutcome {
        // Order rule: try Layer 2 (notification quick reply) FIRST if an active WhatsApp notification exists!
        val quickReplyTargets = NexTeraNotificationListenerService.findQuickReplyTargets(
            context = context,
            senderQuery = cmd.target,
            packageFilter = WHATSAPP_PACKAGES.toSet(),
        )
        if (quickReplyTargets.size == 1) {
            val qrOutcome = executeQuickReply(
                context = context,
                cmd = FastActionCommand.ReplyNotification(cmd.target, cmd.text),
                startMs = startMs,
                packageFilter = WHATSAPP_PACKAGES.toSet(),
            )
            if (qrOutcome.isHandled()) return qrOutcome
        }

        // Layer 3: Check user-approved local alias first (still shows recipient before sending!),
        // then resolve contact locally -> WhatsApp deep link -> verify recipient & text -> tap Send (SafetyGate).
        val waPkg = WHATSAPP_PACKAGES.firstOrNull { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        } ?: return FastActionOutcome.FallbackToAgent("WhatsApp is not installed.")

        val alias = com.sarthi.app.refine.ChatAliasStore.create(context).findBySpokenName(cmd.target, waPkg)
        val lookupTarget = alias?.chatDisplayName ?: cmd.target
        val resolved = when (val lookup = ContactLookup.resolve(context, lookupTarget)) {
            is ContactLookupResult.Found -> lookup.contact
            is ContactLookupResult.Ambiguous -> {
                val options = lookup.candidates.joinToString(", ") {
                    if (!it.name.isNullOrBlank()) "${it.name} (${it.number})" else it.number
                }
                return FastActionOutcome.NeedsClarification(
                    FastActionLayer.DEEP_LINK_ONE_TAP,
                    "Multiple contacts match \"${cmd.target}\": $options. Which one should I message on WhatsApp?",
                    System.currentTimeMillis() - startMs,
                )
            }
            is ContactLookupResult.NotFound -> {
                // Before giving up, check existing chats in WhatsApp inbox (fuzzy spelling/username/nickname).
                // Never messages a new person unless explicitly asked.
                val inboxOutcome = searchExistingInboxChat(
                    context = context,
                    appPkg = waPkg,
                    appLabel = "WhatsApp",
                    spokenTarget = cmd.target,
                    allowNewPerson = com.sarthi.app.refine.RequestRefiner.explicitlyAllowsNewPerson(cmd.text),
                    startMs = startMs,
                )
                return inboxOutcome
            }
            is ContactLookupResult.PermissionMissing ->
                return FastActionOutcome.NeedsPermission(
                    FastActionLayer.DEEP_LINK_ONE_TAP,
                    "Contacts (READ_CONTACTS)",
                    lookup.message,
                    System.currentTimeMillis() - startMs,
                )
        }

        val digits = FastActionLinks.normalizeWhatsAppDigits(resolved.number)
        if (digits.length < 7) {
            return FastActionOutcome.NeedsClarification(
                FastActionLayer.DEEP_LINK_ONE_TAP,
                "Contact number for \"${cmd.target}\" looks invalid for WhatsApp.",
                System.currentTimeMillis() - startMs,
            )
        }

        val deepLink = FastActionLinks.buildWhatsAppDeepLink(digits, cmd.text)
        val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
            setPackage(waPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { context.startActivity(waIntent); true }.getOrDefault(false)
        if (!launched) {
            return FastActionOutcome.FallbackToAgent("Could not open WhatsApp deep link.")
        }

        // Wait for WhatsApp chat screen to load and verify recipient + prefilled message BEFORE tapping Send.
        var verifiedScreen: String? = null
        repeat(6) {
            delay(400L)
            val screen = SarthiAccessibilityService.readCurrentScreenJson() ?: return@repeat
            if (FastActionLinks.verifyWhatsAppChatScreen(screen, resolved.name, digits, cmd.text)) {
                verifiedScreen = screen
                return@repeat
            }
        }
        val displayRecipient = resolved.name ?: "+$digits"
        val screenJson = verifiedScreen
            ?: return FastActionOutcome.NeedsClarification(
                FastActionLayer.DEEP_LINK_ONE_TAP,
                "Opened WhatsApp chat for $displayRecipient, but could not verify both recipient and message text on screen. Please review and tap Send yourself.",
                System.currentTimeMillis() - startMs,
            )

        val sendNodeId = findWhatsAppSendButtonId(screenJson)
            ?: return FastActionOutcome.NeedsClarification(
                FastActionLayer.DEEP_LINK_ONE_TAP,
                "Opened WhatsApp chat with verified text for $displayRecipient, but couldn't locate the Send button. Please tap Send yourself.",
                System.currentTimeMillis() - startMs,
            )

        // Tap Send strictly through ActionExecutor/SafetyGate (shows recipient & text approval card!).
        return when (val tapRes = SarthiAccessibilityService.executeAction(AgentAction.Tap(sendNodeId))) {
            is ActionResult.Success -> FastActionOutcome.Executed(
                layer = FastActionLayer.DEEP_LINK_ONE_TAP,
                message = "Verified $displayRecipient and text, then tapped Send in WhatsApp.",
                deliveryVerified = false, // Delivery check/double-tick is not verified.
                elapsedMs = System.currentTimeMillis() - startMs,
            )
            is ActionResult.Denied -> FastActionOutcome.Denied(FastActionLayer.DEEP_LINK_ONE_TAP, tapRes.reason, System.currentTimeMillis() - startMs)
            is ActionResult.Blocked -> FastActionOutcome.Blocked(FastActionLayer.DEEP_LINK_ONE_TAP, tapRes.reason, System.currentTimeMillis() - startMs)
            is ActionResult.Cancelled -> FastActionOutcome.Denied(FastActionLayer.DEEP_LINK_ONE_TAP, tapRes.reason, System.currentTimeMillis() - startMs)
            is ActionResult.Error -> FastActionOutcome.NeedsClarification(FastActionLayer.DEEP_LINK_ONE_TAP, tapRes.message, System.currentTimeMillis() - startMs)
        }
    }

    private fun executeInstagram(
        context: Context,
        cmd: FastActionCommand.OpenInstagramChat,
        startMs: Long,
    ): FastActionOutcome {
        val alias = com.sarthi.app.refine.ChatAliasStore.create(context)
            .findBySpokenName(cmd.username, "com.instagram.android")
        val targetUsername = alias?.username?.ifBlank { alias.chatDisplayName } ?: cmd.username
        val link = FastActionLinks.buildInstagramChatLink(targetUsername)
        val igInstalled = runCatching {
            context.packageManager.getPackageInfo("com.instagram.android", 0)
        }.isSuccess
        if (!igInstalled) {
            return FastActionOutcome.FallbackToAgent("Instagram is not installed.")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).apply {
            setPackage("com.instagram.android")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            val note = if (!cmd.text.isNullOrBlank()) {
                " Note: Instagram deep links cannot prefill message text (\"${cmd.text}\") — review and send or ask me to type it."
            } else {
                ""
            }
            FastActionOutcome.Executed(
                layer = FastActionLayer.DEEP_LINK_ONE_TAP,
                message = "Opened Instagram chat with @${cmd.username}.$note",
                deliveryVerified = false,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }.getOrElse {
            FastActionOutcome.FallbackToAgent("Could not open Instagram deep link.")
        }
    }

    private suspend fun searchExistingInboxChat(
        context: Context,
        appPkg: String,
        appLabel: String,
        spokenTarget: String,
        allowNewPerson: Boolean,
        startMs: Long,
    ): FastActionOutcome {
        val launch = context.packageManager.getLaunchIntentForPackage(appPkg)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return FastActionOutcome.NeedsClarification(
                FastActionLayer.DEEP_LINK_ONE_TAP,
                "No contact or existing chat found matching \"$spokenTarget\" on $appLabel.",
                System.currentTimeMillis() - startMs,
            )
        runCatching { context.startActivity(launch) }
        delay(900L)
        val screenJson = SarthiAccessibilityService.readCurrentScreenJson()
            ?: return FastActionOutcome.NeedsClarification(
                FastActionLayer.DEEP_LINK_ONE_TAP,
                "Opened $appLabel inbox, but couldn't read existing chats. Enable Accessibility Service or pick the chat manually.",
                System.currentTimeMillis() - startMs,
            )
        val candidates = com.sarthi.app.refine.ExistingChatMatcher.parseInboxCandidatesFromScreenJson(screenJson)
        return when (
            val match = com.sarthi.app.refine.ExistingChatMatcher.matchCandidates(
                query = spokenTarget,
                candidates = candidates,
                allowNewPerson = allowNewPerson,
            )
        ) {
            is com.sarthi.app.refine.ChatMatchResult.SingleMatch -> {
                if (match.candidate.nodeId > 0) {
                    SarthiAccessibilityService.executeAction(AgentAction.Tap(match.candidate.nodeId))
                }
                FastActionOutcome.NeedsClarification(
                    FastActionLayer.DEEP_LINK_ONE_TAP,
                    "Opened existing $appLabel chat \"${match.candidate.shortLabel()}\". Review the recipient and send when ready.",
                    System.currentTimeMillis() - startMs,
                )
            }
            is com.sarthi.app.refine.ChatMatchResult.MultipleMatches -> {
                val opts = match.candidates.joinToString(", ") { it.shortLabel() }
                FastActionOutcome.NeedsClarification(
                    FastActionLayer.DEEP_LINK_ONE_TAP,
                    "Several existing $appLabel chats match \"$spokenTarget\": $opts. Which one should I use?",
                    System.currentTimeMillis() - startMs,
                )
            }
            is com.sarthi.app.refine.ChatMatchResult.NoMatch -> {
                FastActionOutcome.NeedsClarification(
                    FastActionLayer.DEEP_LINK_ONE_TAP,
                    match.reason,
                    System.currentTimeMillis() - startMs,
                )
            }
        }
    }

    internal fun findWhatsAppSendButtonId(screenJson: String): Int? = runCatching {
        val nodes = json.parseToJsonElement(screenJson).jsonObject["nodes"]?.jsonArray ?: return null
        nodes.firstOrNull { el ->
            val obj = el.jsonObject
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().lowercase(Locale.ROOT)
            val desc = obj["desc"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().lowercase(Locale.ROOT)
            val clickable = obj["clickable"]?.jsonPrimitive?.contentOrNull == "true"
            clickable && (text == "send" || desc == "send" || desc.startsWith("send "))
        }?.jsonObject?.get("id")?.jsonPrimitive?.intOrNull
            ?: nodes.firstOrNull { el ->
                val obj = el.jsonObject
                val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().lowercase(Locale.ROOT)
                val desc = obj["desc"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().lowercase(Locale.ROOT)
                text == "send" || desc == "send"
            }?.jsonObject?.get("id")?.jsonPrimitive?.intOrNull
    }.getOrNull()

    private fun formatDuration(totalSeconds: Int): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return buildList {
            if (h > 0) add("${h}h")
            if (m > 0) add("${m}m")
            if (s > 0 || isEmpty()) add("${s}s")
        }.joinToString(" ")
    }
}
