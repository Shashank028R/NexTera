package com.sarthi.app.fastactions

enum class FastActionLayer(val label: String) {
    DIRECT_API("Direct API/Intent"),
    NOTIFICATION_QUICK_REPLY("Notification Quick Reply"),
    DEEP_LINK_ONE_TAP("Deep Link + One Tap"),
    AGENT_FALLBACK("Multi-step Agent"),
}

enum class VolumeStreamKind(val label: String) {
    MEDIA("media"),
    RING("ring"),
    ALARM("alarm"),
    CALL("call"),
}

enum class MediaCommand {
    PLAY_PAUSE,
    PLAY,
    PAUSE,
    NEXT,
    PREVIOUS,
}

enum class ConnectivityKind(val label: String) {
    WIFI("Wi-Fi"),
    BLUETOOTH("Bluetooth"),
}

sealed class FastActionCommand {
    data class SetAlarm(val hour24: Int, val minute: Int, val label: String = "") : FastActionCommand()
    data class SetTimer(val durationSeconds: Int, val label: String = "") : FastActionCommand()
    data class SetTorch(val enabled: Boolean) : FastActionCommand()
    data class SetVolume(
        val stream: VolumeStreamKind = VolumeStreamKind.MEDIA,
        val levelPercent: Int? = null,
        val delta: Int? = null, // +1 up, -1 down
        val mute: Boolean? = null,
    ) : FastActionCommand()
    data class Media(val command: MediaCommand) : FastActionCommand()
    data class SetBrightness(val levelPercent: Int) : FastActionCommand()
    data class SetDnd(val enabled: Boolean) : FastActionCommand()
    data class Connectivity(val kind: ConnectivityKind, val enabled: Boolean?) : FastActionCommand()
    data class Call(val target: String, val speakerphone: Boolean = false) : FastActionCommand()
    data class SendSms(val target: String, val text: String) : FastActionCommand()
    data class ReplyNotification(val senderQuery: String, val text: String) : FastActionCommand()
    data class SendWhatsApp(val target: String, val text: String) : FastActionCommand()
    data class OpenInstagramChat(val username: String, val text: String? = null) : FastActionCommand()
}

sealed class FastActionOutcome {
    data class Executed(
        val layer: FastActionLayer,
        val message: String,
        val deliveryVerified: Boolean = true,
        val elapsedMs: Long = 0L,
        val plannerCallsUsed: Int = 0,
    ) : FastActionOutcome()

    data class NeedsPermission(
        val layer: FastActionLayer,
        val permissionLabel: String,
        val message: String,
        val elapsedMs: Long = 0L,
    ) : FastActionOutcome()

    data class NeedsClarification(
        val layer: FastActionLayer,
        val message: String,
        val elapsedMs: Long = 0L,
    ) : FastActionOutcome()

    data class Denied(
        val layer: FastActionLayer,
        val reason: String,
        val elapsedMs: Long = 0L,
    ) : FastActionOutcome()

    data class Blocked(
        val layer: FastActionLayer,
        val reason: String,
        val elapsedMs: Long = 0L,
    ) : FastActionOutcome()

    data class FallbackToAgent(
        val reason: String,
    ) : FastActionOutcome()

    fun isHandled(): Boolean = this !is FallbackToAgent

    fun displaySummary(): String = when (this) {
        is Executed -> {
            val verifyNote = if (!deliveryVerified) " (delivery not verified)" else ""
            "$message$verifyNote"
        }
        is NeedsPermission -> message
        is NeedsClarification -> message
        is Denied -> "Denied: $reason"
        is Blocked -> "Blocked: $reason"
        is FallbackToAgent -> reason
    }
}
