package com.sarthi.app.debug

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.sarthi.app.access.SarthiAccessibilityService
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.ScrollDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Debug-only BroadcastReceiver exported strictly in the debug manifest
 * and protected by android.permission.DUMP.
 *
 * Supported commands:
 *   dump, tap, long_press, type, enter, scroll, swipe,
 *   back, home, recents, notifications, open, settings, wait, stop
 */
class DebugCommandReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra(EXTRA_CMD)?.trim()?.lowercase()
        if (cmd == "stop") {
            SarthiAccessibilityService.triggerKillSwitch()
            val msg = """{"status":"stopped"}"""
            Log.i(TAG, msg)
            resultCode = Activity.RESULT_OK
            resultData = msg
            return
        }

        val action = parseAction(cmd, intent)
        if (action == null) {
            val msg = """{"error":"Invalid or unknown command. Supported: dump, tap, long_press, type, enter, scroll, swipe, back, home, recents, notifications, open, settings, wait, stop"}"""
            Log.w(TAG, msg)
            resultCode = Activity.RESULT_CANCELED
            resultData = msg
            return
        }

        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                val result = SarthiAccessibilityService.executeAction(action)
                val response = formatResult(cmd, result)
                logChunked(response)
                pendingResult.resultCode = if (result is ActionResult.Success) {
                    Activity.RESULT_OK
                } else {
                    Activity.RESULT_CANCELED
                }
                pendingResult.resultData = response
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun parseAction(cmd: String?, intent: Intent): AgentAction? = when (cmd) {
        "dump" -> AgentAction.ReadScreen
        "tap" -> {
            val id = intent.getIntExtra("id", -1)
            if (id > 0) AgentAction.Tap(id) else null
        }

        "long_press" -> {
            val id = intent.getIntExtra("id", -1)
            if (id > 0) AgentAction.LongPress(id) else null
        }

        "type" -> {
            val id = intent.getIntExtra("id", -1)
            val text = intent.getStringExtra("text")
            if (id > 0 && text != null) AgentAction.TypeText(id, text) else null
        }

        "enter" -> AgentAction.PressEnter
        "scroll" -> {
            val id = intent.getIntExtra("id", -1)
            val dir = ScrollDirection.parse(intent.getStringExtra("dir").orEmpty())
            if (id > 0 && dir != null) AgentAction.Scroll(id, dir) else null
        }

        "swipe" -> {
            val x1 = intent.getIntExtra("x1", -1)
            val y1 = intent.getIntExtra("y1", -1)
            val x2 = intent.getIntExtra("x2", -1)
            val y2 = intent.getIntExtra("y2", -1)
            if (x1 >= 0 && y1 >= 0 && x2 >= 0 && y2 >= 0) AgentAction.Swipe(x1, y1, x2, y2) else null
        }

        "back" -> AgentAction.Back
        "home" -> AgentAction.Home
        "recents" -> AgentAction.Recents
        "notifications" -> AgentAction.Notifications
        "open" -> {
            val name = intent.getStringExtra("name")?.trim().orEmpty()
            if (name.isNotEmpty()) AgentAction.OpenApp(name) else null
        }

        "settings" -> AgentAction.OpenSettings(intent.getStringExtra("page")?.trim().orEmpty().ifEmpty { "home" })
        "wait" -> AgentAction.Wait(intent.getLongExtra("ms", intent.getIntExtra("ms", 1000).toLong()))
        else -> null
    }

    private fun formatResult(cmd: String?, result: ActionResult): String = when (result) {
        is ActionResult.Success -> {
            if (cmd == "dump" && result.data != null) {
                result.data
            } else {
                """{"status":"ok","message":"${escape(result.message)}"}"""
            }
        }

        is ActionResult.Blocked -> """{"status":"blocked","reason":"${escape(result.reason)}"}"""
        is ActionResult.Denied -> """{"status":"denied","reason":"${escape(result.reason)}"}"""
        is ActionResult.Cancelled -> """{"status":"cancelled","reason":"${escape(result.reason)}"}"""
        is ActionResult.Error -> """{"status":"error","message":"${escape(result.message)}"}"""
    }

    private fun escape(text: String): String = text
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", " ")

    private fun logChunked(message: String) {
        val chunks = message.chunked(LOG_CHUNK_SIZE)
        if (chunks.size <= 1) {
            Log.i(TAG, "CMD: $message")
        } else {
            chunks.forEachIndexed { index, chunk ->
                Log.i(TAG, "CMD [${index + 1}/${chunks.size}]: $chunk")
            }
        }
    }

    companion object {
        private const val TAG = "Sarthi"
        private const val EXTRA_CMD = "cmd"
        private const val LOG_CHUNK_SIZE = 3200
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
