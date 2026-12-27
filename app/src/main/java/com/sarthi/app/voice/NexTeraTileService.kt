package com.sarthi.app.voice

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.sarthi.app.MainActivity
import com.sarthi.app.R
import com.sarthi.app.gemini.LiveConnectionState

enum class TileVoiceMode(val subtitle: String, val isActiveTile: Boolean) {
    OFF("Off", isActiveTile = false),
    CONNECTING("Connecting", isActiveTile = true),
    ON("On", isActiveTile = true),
}

object TileStateHelper {
    fun resolve(isRunning: Boolean, connectionState: LiveConnectionState): TileVoiceMode = when {
        !isRunning -> TileVoiceMode.OFF
        connectionState == LiveConnectionState.CONNECTING ||
            connectionState == LiveConnectionState.RECONNECTING -> TileVoiceMode.CONNECTING
        connectionState == LiveConnectionState.CONNECTED -> TileVoiceMode.ON
        connectionState == LiveConnectionState.ERROR -> TileVoiceMode.OFF
        else -> TileVoiceMode.CONNECTING
    }
}

/**
 * Ignores rapid double taps so only one Live voice session starts/stops per tap gesture.
 */
class TileTapDebouncer(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    private var lastAcceptedAtMs: Long = -windowMs - 1L

    @Synchronized
    fun shouldAccept(nowMs: Long): Boolean {
        if (nowMs - lastAcceptedAtMs < windowMs) return false
        lastAcceptedAtMs = nowMs
        return true
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 1_200L
    }
}

/**
 * Quick Settings tile to toggle NexTera Live voice.
 * - Opens MainActivity with ACTION_START_VOICE so Android 14/15 microphone FGS
 *   starts cleanly from a visible activity (no always-on wake word).
 * - Requires device unlock first when locked (`unlockAndRun`).
 * - Shows accurate Off / Connecting / On state synced via `requestListeningState`.
 * - Ignores rapid double taps.
 */
class NexTeraTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            Log.i(TAG, "Tile tapped while locked; requesting unlock first")
            unlockAndRun { handleUnlockedTap() }
            return
        }
        handleUnlockedTap()
    }

    private fun handleUnlockedTap() {
        val now = System.currentTimeMillis()
        if (!tapDebouncer.shouldAccept(now)) {
            Log.i(TAG, "Ignored rapid double tap on Quick Settings tile")
            return
        }

        val state = VoiceSessionManager.uiState.value
        val mode = TileStateHelper.resolve(state.isRunning, state.connectionState)
        if (mode == TileVoiceMode.ON || mode == TileVoiceMode.CONNECTING) {
            Log.i(TAG, "Tile tap stopping active voice session (mode=$mode)")
            VoiceForegroundService.stop(this)
            updateTile(forcedMode = TileVoiceMode.OFF)
            return
        }

        // Optimistically show Connecting while MainActivity opens and starts the mic FGS.
        updateTile(forcedMode = TileVoiceMode.CONNECTING)
        val intent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_START_VOICE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            20,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        startActivityAndCollapse(pendingIntent)
    }

    private fun updateTile(forcedMode: TileVoiceMode? = null) {
        val tile = qsTile ?: return
        val voice = VoiceSessionManager.uiState.value
        val mode = forcedMode ?: TileStateHelper.resolve(voice.isRunning, voice.connectionState)
        tile.state = if (mode.isActiveTile) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "NexTera Voice"
        tile.subtitle = mode.subtitle
        tile.icon = Icon.createWithResource(this, R.drawable.ic_nextera_tile)
        tile.updateTile()
    }

    companion object {
        private const val TAG = "Sarthi"
        private val tapDebouncer = TileTapDebouncer()

        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, NexTeraTileService::class.java),
                )
            }
        }
    }
}
