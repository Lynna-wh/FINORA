package com.finora.finance.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.finora.finance.MainActivity
import com.finora.finance.data.local.BackupMetadataEntity
import com.finora.finance.data.local.FinoraDatabase
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.security.BackupCryptoManager
import com.finora.finance.widget.FinoraWidgetConstants
import java.util.UUID

class RecurringAndReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        ensureNotificationChannel(applicationContext)
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "finora_reminders"

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Pengingat Keuangan FINORA",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                mgr.createNotificationChannel(channel)
            }
        }

        fun showLocalNotification(context: Context, id: Int, title: String, body: String) {
            ensureNotificationChannel(context)
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .build()
            mgr.notify(id, notif)
        }

        fun showBillNotificationWithActions(
            context: Context,
            notificationId: Int,
            subscriptionId: String,
            title: String,
            body: String,
            maskAmounts: Boolean
        ) {
            ensureNotificationChannel(context)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

            val openIntent = Intent(context, MainActivity::class.java).apply {
                this.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
            }
            val openPi = PendingIntent.getActivity(context, notificationId * 10 + 1, openIntent, flags)

            val markPaidIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, subscriptionId)
            }
            val markPaidPi = PendingIntent.getBroadcast(context, notificationId * 10 + 2, markPaidIntent, flags)

            val snoozeIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, subscriptionId)
            }
            val snoozePi = PendingIntent.getBroadcast(context, notificationId * 10 + 3, snoozeIntent, flags)

            val displayBody = if (maskAmounts) "Ada tagihan jatuh tempo di FINORA." else body
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(displayBody)
                .setContentIntent(openPi)
                .addAction(0, "Tandai Lunas", markPaidPi)
                .addAction(0, "Tunda 24 Jam", snoozePi)
                .addAction(0, "Lihat Detail", openPi)
                .setAutoCancel(true)
                .build()
            mgr.notify(notificationId, notif)
        }
    }
}

/**
 * WorkManager worker writing scheduled backups to a user-chosen Storage Access Framework folder.
 * Gracefully detects and reports revoked SAF permissions instead of failing silently.
 */
class ScheduledBackupWorker(
    appContext: Context,
    params: WorkerParameters,
    private val db: FinoraDatabase
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = db.dao().getSettings() ?: return Result.success()
        if (!settings.scheduledBackupEnabled || settings.scheduledBackupTreeUri.isNullOrBlank()) {
            return Result.success()
        }

        val treeUri = Uri.parse(settings.scheduledBackupTreeUri)
        val hasPersistedPermission = applicationContext.contentResolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isWritePermission
        }
        if (!hasPersistedPermission) {
            db.dao().insertBackupMetadata(
                BackupMetadataEntity(
                    id = "bkp-${UUID.randomUUID().toString().take(8)}",
                    fileName = "scheduled-backup.finora.json",
                    createdAt = System.currentTimeMillis(),
                    encrypted = false,
                    checksumSha256 = "",
                    schemaVersion = 3,
                    recordCount = 0,
                    status = "PERMISSION_REVOKED",
                    notes = "Izin folder SAF dicabut pengguna. Pilih ulang folder cadangan."
                )
            )
            return Result.failure()
        }

        val docTree = DocumentFile.fromTreeUri(applicationContext, treeUri) ?: return Result.retry()
        val fileName = "finora-auto-${System.currentTimeMillis()}.finora.json"
        val target = docTree.createFile("application/json", fileName) ?: return Result.retry()
        val accounts = db.dao().getAllAccounts()
        val txs = db.dao().getAllTransactions()
        val envelope = BackupCryptoManager.createEnvelope(
            """{"accounts":${accounts.size},"transactions":${txs.size}}""",
            null
        )
        applicationContext.contentResolver.openOutputStream(target.uri)?.use {
            it.write(envelope.toByteArray(Charsets.UTF_8))
        }
        return Result.success()
    }
}
