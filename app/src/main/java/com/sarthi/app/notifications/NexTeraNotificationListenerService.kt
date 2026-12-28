package com.sarthi.app.notifications

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.SharedPreferencesBlockedPackagesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Optional NotificationListenerService enabled by the user in Android Settings > Notification Access.
 * Reads active notifications on demand only; never logs notification text and always hides
 * banking/UPI/password-manager notifications and OTP/PIN codes via [NotificationReader].
 */
class NexTeraNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        _isConnected.value = true
        Log.i(TAG, "NotificationListenerService connected")
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        Log.i(TAG, "NotificationListenerService disconnected")
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        super.onDestroy()
    }

    private fun collectActiveItems(): List<NotificationItem> {
        val active = runCatching { activeNotifications }.getOrNull() ?: return emptyList()
        val pm = packageManager
        val labelCache = mutableMapOf<String, String>()

        return active.map { sbn ->
            val pkg = sbn.packageName.orEmpty()
            val label = labelCache.getOrPut(pkg) {
                runCatching {
                    val info = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(info).toString()
                }.getOrDefault(pkg)
            }
            val n = sbn.notification
            val extras = n.extras
            val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
            val text = bigText.ifBlank {
                extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            }
            val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            val isOngoing = sbn.isOngoing || (n.flags and Notification.FLAG_ONGOING_EVENT) != 0

            NotificationItem(
                packageName = pkg,
                appLabel = label,
                title = title,
                text = text,
                postedAtMs = sbn.postTime,
                isOngoing = isOngoing,
                isGroupSummary = isGroupSummary,
            )
        }
    }

    companion object {
        private const val TAG = "Sarthi"

        @Volatile
        private var instance: NexTeraNotificationListenerService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context, NexTeraNotificationListenerService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ).orEmpty()
            return enabled.split(':').any { entry ->
                ComponentName.unflattenFromString(entry) == expected
            }
        }

        fun readActiveNotificationsJson(context: Context): ActionResult {
            val enabled = isEnabledInSettings(context)
            val service = instance
            if (!enabled) {
                return ActionResult.Error(
                    "Notification Access is not enabled. Ask the user to enable \"NexTera Notification Access\" in Settings > Notification Access (or via the button in NexTera Home/Settings).",
                )
            }
            if (service == null) {
                return ActionResult.Error(
                    "Notification listener is reconnecting. Wait a moment or toggle Notification Access off and back on.",
                )
            }

            val blocked = SharedPreferencesBlockedPackagesStore.create(context).getBlockedPackages()
            val items = service.collectActiveItems()
            val result = NotificationReader.formatForModel(
                items = items,
                blockedPackages = blocked,
                ownPackageName = context.packageName,
            )
            // Log counts only — never notification titles or text.
            Log.i(
                TAG,
                "Read notifications: visible=${result.visibleCount}, hiddenProtected=${result.hiddenProtectedCount}",
            )
            return ActionResult.Success(
                message = "Read ${result.visibleCount} notifications (${result.hiddenProtectedCount} protected hidden)",
                data = result.json,
            )
        }

        data class QuickReplyTarget(
            val key: String,
            val packageName: String,
            val appLabel: String,
            val senderTitle: String,
            val action: Notification.Action,
        )

        /**
         * Finds active notifications with RemoteInput quick-reply actions matching [senderQuery].
         * Strictly excludes blocked banking/UPI/password-manager apps and this app itself.
         */
        fun findQuickReplyTargets(
            context: Context,
            senderQuery: String,
            packageFilter: Set<String>? = null,
        ): List<QuickReplyTarget> {
            val service = instance ?: return emptyList()
            val cleanQuery = senderQuery.trim().lowercase(Locale.ROOT)
            if (cleanQuery.isEmpty()) return emptyList()
            val blocked = SharedPreferencesBlockedPackagesStore.create(context).getBlockedPackages()
            val active = runCatching { service.activeNotifications }.getOrNull() ?: return emptyList()
            val pm = context.packageManager

            val matches = mutableListOf<QuickReplyTarget>()
            for (sbn in active) {
                val pkg = sbn.packageName.orEmpty()
                if (pkg.isEmpty() || pkg == context.packageName || pkg in blocked) continue
                if (packageFilter != null && pkg !in packageFilter) continue
                val n = sbn.notification ?: continue
                if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
                val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                if (title.isEmpty()) continue
                val titleLower = title.lowercase(Locale.ROOT)
                if (!titleLower.contains(cleanQuery)) continue

                val replyAction = n.actions?.firstOrNull { act ->
                    val inputs = act.remoteInputs
                    act.actionIntent != null && !inputs.isNullOrEmpty() && inputs.any { it.resultKey != null }
                } ?: continue

                val appLabel = runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }.getOrDefault(pkg)
                matches.add(
                    QuickReplyTarget(
                        key = sbn.key,
                        packageName = pkg,
                        appLabel = appLabel,
                        senderTitle = title,
                        action = replyAction,
                    ),
                )
            }
            // Prefer exact title matches if present.
            val exact = matches.filter { it.senderTitle.lowercase(Locale.ROOT) == cleanQuery }
            return if (exact.isNotEmpty()) exact else matches
        }

        /**
         * Dispatches a RemoteInput quick reply via the notification's own PendingIntent.
         * Never logs message text.
         */
        fun sendQuickReply(
            context: Context,
            target: QuickReplyTarget,
            replyText: String,
        ): ActionResult {
            val remoteInputs = target.action.remoteInputs ?: return ActionResult.Error("Quick reply has no input field.")
            val intent = Intent()
            val bundle = Bundle()
            for (input in remoteInputs) {
                val key = input.resultKey ?: continue
                bundle.putCharSequence(key, replyText)
            }
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            return runCatching {
                target.action.actionIntent.send(context, 0, intent)
                Log.i(TAG, "Sent notification quick reply via ${target.packageName} (delivery unverified)")
                ActionResult.Success("Sent quick reply to ${target.senderTitle} via ${target.appLabel}.")
            }.getOrElse { err ->
                ActionResult.Error("Quick reply failed: ${err.message ?: err.javaClass.simpleName}")
            }
        }
    }
}
