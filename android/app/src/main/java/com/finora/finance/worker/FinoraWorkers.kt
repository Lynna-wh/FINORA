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
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.finora.finance.FinoraApp
import com.finora.finance.MainActivity
import com.finora.finance.data.local.BackupMetadataEntity
import com.finora.finance.data.local.FinoraDatabase
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.widget.FinoraWidgetConstants
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

object FinoraWorkScheduler {
    const val WORK_NAME_RECURRING = "finora_recurring_reminder"
    const val WORK_NAME_SCHEDULED_BACKUP = "finora_scheduled_backup"

    fun scheduleRecurringWorker(context: Context) {
        val request = PeriodicWorkRequestBuilder<RecurringAndReminderWorker>(12, TimeUnit.HOURS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME_RECURRING,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun schedulePeriodicBackup(context: Context, treeUri: String) {
        require(treeUri.isNotBlank()) { "URI folder cadangan SAF tidak boleh kosong." }
        val constraints = Constraints.Builder()
            .setRequiresStorageNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<ScheduledBackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME_SCHEDULED_BACKUP,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun cancelPeriodicBackup(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME_SCHEDULED_BACKUP)
    }
}

class RecurringAndReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    internal var databaseOverride: FinoraDatabase? = null

    override suspend fun doWork(): Result {
        ensureNotificationChannel(applicationContext)
        val db = databaseOverride ?: (applicationContext as? FinoraApp)?.database
            ?: return Result.failure()
        return executeWithDatabase(db, runAttemptCount)
    }

    internal suspend fun executeWithDatabase(db: FinoraDatabase, attemptCount: Int): Result {
        return try {
            val repo = FinoraRepository(db)
            val outcome = repo.processDueRecurringTransactions()
            if (outcome.failedIds.isEmpty()) {
                Result.success()
            } else if (attemptCount >= MAX_RETRY_ATTEMPTS) {
                Result.failure()
            } else {
                Result.retry()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (attemptCount >= MAX_RETRY_ATTEMPTS) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val CHANNEL_ID = "finora_reminders"
        internal const val MAX_RETRY_ATTEMPTS = 2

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

        suspend fun showLocalNotification(context: Context, id: Int, title: String, body: String) {
            ensureNotificationChannel(context)
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(maskNotificationBody(body, hideAmounts = shouldMaskAmounts(context)))
                .setAutoCancel(true)
                .build()
            mgr.notify(id, notif)
        }

        /** Masks IDR amounts from notification text when privacy hiding is active. */
        fun maskNotificationBody(body: String, hideAmounts: Boolean): String {
            if (!hideAmounts) return body
            val masked = body.replace(Regex("(-?Rp\\s?[\\d.,]+|\\b\\d[\\d.,]{3,}\\b)"), "Rp••••••")
            return "FINORA · $masked"
        }

        internal suspend fun shouldMaskAmounts(context: Context): Boolean = runCatching {
            val db = (context.applicationContext as? FinoraApp)?.database
            db?.dao()?.getSettings()?.hideAmounts ?: true
        }.getOrDefault(true)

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

internal interface BackupDestinationSink {
    fun hasWritePermission(treeUriString: String): Boolean
    fun writeBackupBytes(treeUriString: String, fileName: String, payloadBytes: ByteArray): Result<Long>
}

internal class SafBackupDestinationSink(private val context: Context) : BackupDestinationSink {
    override fun hasWritePermission(treeUriString: String): Boolean {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return false
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isWritePermission
        }
    }

    override fun writeBackupBytes(treeUriString: String, fileName: String, payloadBytes: ByteArray): Result<Long> {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("URI folder SAF tidak valid."))
        val docTree = DocumentFile.fromTreeUri(context, treeUri)
            ?: return Result.failure(IllegalArgumentException("Folder SAF tidak dapat dibuka."))
        val target = docTree.createFile("application/json", fileName)
            ?: return Result.failure(IOException("Gagal membuat berkas cadangan pada folder SAF."))

        return try {
            val stream = context.contentResolver.openOutputStream(target.uri)
                ?: throw IOException("OutputStream SAF tidak tersedia.")
            stream.use {
                it.write(payloadBytes)
                it.flush()
            }
            val writtenLength = target.length()
            if (!target.exists() || writtenLength <= 0L) {
                throw IOException("Verifikasi berkas cadangan gagal: ukuran berkas nol.")
            }
            Result.success(writtenLength)
        } catch (t: Throwable) {
            runCatching { target.delete() }
            Result.failure(t)
        }
    }
}

/**
 * WorkManager worker writing scheduled backups to a user-chosen Storage Access Framework folder.
 * Uses standard (Context, WorkerParameters) constructor so WorkManager default WorkerFactory
 * always instantiates it cleanly; verifies non-empty output before marking metadata SUCCESS.
 */
class ScheduledBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    internal var databaseOverride: FinoraDatabase? = null
    internal var destinationSinkOverride: BackupDestinationSink? = null

    override suspend fun doWork(): Result {
        val db = databaseOverride ?: (applicationContext as? FinoraApp)?.database
            ?: return Result.failure()
        val sink = destinationSinkOverride ?: SafBackupDestinationSink(applicationContext)
        return executeBackup(db, sink, runAttemptCount)
    }

    internal suspend fun executeBackup(
        db: FinoraDatabase,
        sink: BackupDestinationSink,
        attemptCount: Int
    ): Result {
        return try {
            val settings = db.dao().getSettings() ?: return Result.success()
            val treeUriString = settings.scheduledBackupTreeUri
            if (!settings.scheduledBackupEnabled || treeUriString.isNullOrBlank()) {
                return Result.success()
            }

            if (!sink.hasWritePermission(treeUriString)) {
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

            val repo = FinoraRepository(db)
            val fileName = "finora-auto-${System.currentTimeMillis()}.finora.json"
            val exportResult = repo.buildBackupEnvelope(passphrase = null)
            val writeRes = sink.writeBackupBytes(
                treeUriString = treeUriString,
                fileName = fileName,
                payloadBytes = exportResult.envelopeJson.toByteArray(Charsets.UTF_8)
            )
            val failure = writeRes.exceptionOrNull()
            if (failure == null) {
                repo.recordBackupMetadata(
                    fileName = fileName,
                    status = "SUCCESS",
                    checksumSha256 = exportResult.checksumSha256,
                    recordCount = exportResult.recordCount,
                    encrypted = exportResult.encrypted,
                    notes = "Cadangan terjadwal terverifikasi (${writeRes.getOrDefault(0L)} B)"
                )
                Result.success()
            } else {
                val isPermanent = failure is IllegalArgumentException || failure is SecurityException
                repo.recordBackupMetadata(
                    fileName = fileName,
                    status = "FAILED",
                    checksumSha256 = "",
                    recordCount = 0,
                    encrypted = false,
                    notes = "Cadangan terjadwal gagal: ${failure.javaClass.simpleName}"
                )
                if (isPermanent || attemptCount >= MAX_BACKUP_RETRY_ATTEMPTS) {
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching {
                db.dao().insertBackupMetadata(
                    BackupMetadataEntity(
                        id = "bkp-${UUID.randomUUID().toString().take(8)}",
                        fileName = "scheduled-backup.finora.json",
                        createdAt = System.currentTimeMillis(),
                        encrypted = false,
                        checksumSha256 = "",
                        schemaVersion = 3,
                        recordCount = 0,
                        status = "FAILED",
                        notes = "Cadangan terjadwal error: ${t.javaClass.simpleName}"
                    )
                )
            }
            if (attemptCount >= MAX_BACKUP_RETRY_ATTEMPTS) Result.failure() else Result.retry()
        }
    }

    companion object {
        internal const val MAX_BACKUP_RETRY_ATTEMPTS = 2
    }
}
