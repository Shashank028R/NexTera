package com.sarthi.app.voice

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.sarthi.app.MainActivity

/**
 * Quick Settings tile to launch NexTera Live voice.
 * Opens MainActivity with EXTRA_START_VOICE so Android 14/15 microphone FGS
 * starts cleanly from a visible activity (no always-on wake word).
 */
class NexTeraTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val running = VoiceSessionManager.uiState.value.isRunning
        if (running) {
            VoiceForegroundService.stop(this)
            updateTile()
            return
        }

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

    private fun updateTile() {
        val tile = qsTile ?: return
        val active = VoiceSessionManager.uiState.value.isRunning
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "NexTera Voice"
        tile.updateTile()
    }
}
