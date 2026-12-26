package com.sarthi.app.safety

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.sarthi.app.access.SarthiAccessibilityService

class KillSwitchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_STOP) {
            Log.i(TAG, "Kill switch triggered from notification")
            SarthiAccessibilityService.triggerKillSwitch()
        }
    }

    companion object {
        const val ACTION_STOP = "com.sarthi.app.ACTION_STOP"
        private const val TAG = "Sarthi"
    }
}
