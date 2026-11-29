package com.finora.finance.notification

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.finora.finance.FinoraApp
import com.finora.finance.MainActivity
import com.finora.finance.widget.FinoraWidgetConstants
import com.finora.finance.widget.FinoraWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles PendingIntent notification actions securely inside the app process (android:exported="false").
 * Enforces PIN privacy, prevents duplicate bill cycle posting, and cancels stale notifications.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        val targetKind = intent.getStringExtra(EXTRA_TARGET_KIND) ?: "SUBSCRIPTION"
        val targetId = intent.getStringExtra(EXTRA_TARGET_ID) ?: return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as FinoraApp
                val dao = app.database.dao()
                val repo = app.repository
                val settings = dao.getSettings()
                val notifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

                when (action) {
                    ACTION_MARK_SUBSCRIPTION_PAID -> {
                        if (settings?.pinEnabled == true) {
                            // When PIN lock is active, require app unlock instead of silent mutation
                            val launchIntent = Intent(context, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                            }
                            context.startActivity(launchIntent)
                        } else {
                            runCatching {
                                repo.markSubscriptionPaid(targetId, fromNotificationAction = true)
                            }
                            if (notificationId >= 0) notifMgr.cancel(notificationId)
                            FinoraWidgetUpdater.updateAllWidgets(context)
                        }
                    }

                    ACTION_SNOOZE_REMINDER -> {
                        repo.snoozeSubscriptionOrReminder(targetKind, targetId, 24L)
                        if (notificationId >= 0) notifMgr.cancel(notificationId)
                        FinoraWidgetUpdater.updateAllWidgets(context)
                    }

                    ACTION_RECORD_PAYMENT -> {
                        val launchIntent = Intent(context, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "transactions")
                        }
                        context.startActivity(launchIntent)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_SUBSCRIPTION_PAID = "com.finora.finance.ACTION_MARK_SUBSCRIPTION_PAID"
        const val ACTION_SNOOZE_REMINDER = "com.finora.finance.ACTION_SNOOZE_REMINDER"
        const val ACTION_RECORD_PAYMENT = "com.finora.finance.ACTION_RECORD_PAYMENT"

        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_TARGET_KIND = "extra_target_kind"
        const val EXTRA_TARGET_ID = "extra_target_id"
    }
}
