package com.sarthi.app.debug

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.sarthi.app.access.SarthiAccessibilityService

/**
 * Debug-only BroadcastReceiver exported strictly in the debug manifest
 * and protected by android.permission.DUMP.
 *
 * Example:
 * adb shell am broadcast -a com.sarthi.app.DEBUG_COMMAND -n com.sarthi.app/.debug.DebugCommandReceiver --es cmd dump
 */
class DebugCommandReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra(EXTRA_CMD)?.trim()?.lowercase()
        when (cmd) {
            CMD_DUMP -> handleDump()
            else -> {
                val msg = """{"error":"Unknown command. Supported: dump"}"""
                Log.w(TAG, msg)
                resultCode = Activity.RESULT_CANCELED
                resultData = msg
            }
        }
    }

    private fun handleDump() {
        val json = SarthiAccessibilityService.dumpScreenJson()
        if (json == null) {
            val msg = """{"error":"AccessibilityService is not connected. Enable NexTera in Accessibility settings."}"""
            Log.w(TAG, "DUMP_ERROR: $msg")
            resultCode = Activity.RESULT_CANCELED
            resultData = msg
            return
        }

        // Chunk below logcat's ~4 KB per-line limit so JSON is never cut off.
        val chunks = json.chunked(LOG_CHUNK_SIZE)
        if (chunks.size <= 1) {
            Log.i(TAG, "DUMP: $json")
        } else {
            chunks.forEachIndexed { index, chunk ->
                Log.i(TAG, "DUMP [${index + 1}/${chunks.size}]: $chunk")
            }
        }

        resultCode = Activity.RESULT_OK
        resultData = json
    }

    companion object {
        private const val TAG = "Sarthi"
        private const val EXTRA_CMD = "cmd"
        private const val CMD_DUMP = "dump"
        private const val LOG_CHUNK_SIZE = 3200
    }
}
