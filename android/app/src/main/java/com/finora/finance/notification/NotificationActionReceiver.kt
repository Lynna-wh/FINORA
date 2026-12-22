package com.finora.finance.notification

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.finora.finance.APP_PIN_FEATURE_ENABLED
import com.finora.finance.FinoraApp
import com.finora.finance.MainActivity
import com.finora.finance.data.local.AppSettingsEntity
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.data.repository.runCatchingCancellable
import com.finora.finance.widget.FinoraWidgetConstants
import com.finora.finance.widget.FinoraWidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal enum class NotificationActionOutcome {
    EXECUTED_PAID,
    EXECUTED_SNOOZED,
    DEFERRED_PIN_LOCKED,
    IGNORED_DUPLICATE_OR_ERROR,
    LAUNCH_TRANSACTIONS
}

internal data class NotificationSecurityGuardState(
    val mustDeferOrBlockImmediateExecution: Boolean,
    val reason: String? = null
)

internal data class NotificationExecutionResult(
    val outcome: NotificationActionOutcome,
    val isRetryableFailure: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Security guard resolver for notification actions.
 * While [pinFeatureEnabled] is false (in-app PIN deferred), immediate execution requires only
 * readable persisted settings (non-null, no DB read error); legacy `pinEnabled` / Keystore PIN
 * flags are ignored so users are never blocked by deferred PIN state.
 */
internal fun resolveNotificationPinGuardState(
    storedSettings: AppSettingsEntity?,
    settingsReadError: String?,
    hasKeystorePin: Boolean,
    keystoreReadError: String?,
    pinFeatureEnabled: Boolean = APP_PIN_FEATURE_ENABLED
): NotificationSecurityGuardState {
    if (settingsReadError != null) {
        return NotificationSecurityGuardState(
            mustDeferOrBlockImmediateExecution = true,
            reason = settingsReadError
        )
    }
    if (storedSettings == null) {
        return NotificationSecurityGuardState(
            mustDeferOrBlockImmediateExecution = true,
            reason = "Pengaturan database belum tersedia."
        )
    }
    if (!pinFeatureEnabled) {
        return NotificationSecurityGuardState(
            mustDeferOrBlockImmediateExecution = false,
            reason = null
        )
    }
    if (keystoreReadError != null) {
        return NotificationSecurityGuardState(
            mustDeferOrBlockImmediateExecution = true,
            reason = keystoreReadError
        )
    }
    if (storedSettings.pinEnabled || hasKeystorePin) {
        return NotificationSecurityGuardState(
            mustDeferOrBlockImmediateExecution = true,
            reason = "Kunci PIN aktif atau terdeteksi di Keystore."
        )
    }
    return NotificationSecurityGuardState(
        mustDeferOrBlockImmediateExecution = false,
        reason = null
    )
}

internal suspend fun executeNotificationActionWithGuard(
    repo: FinoraRepository,
    guardState: NotificationSecurityGuardState,
    action: String,
    targetKind: String,
    targetId: String,
    idempotencyKey: String? = null
): NotificationExecutionResult = when (action) {
    NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID -> {
        if (guardState.mustDeferOrBlockImmediateExecution) {
            NotificationExecutionResult(NotificationActionOutcome.DEFERRED_PIN_LOCKED)
        } else {
            val result = runCatchingCancellable {
                repo.markSubscriptionPaid(
                    subscriptionId = targetId,
                    fromNotificationAction = true,
                    idempotencyKey = idempotencyKey
                )
            }
            if (result.isSuccess) {
                NotificationExecutionResult(NotificationActionOutcome.EXECUTED_PAID)
            } else {
                NotificationExecutionResult(
                    outcome = NotificationActionOutcome.IGNORED_DUPLICATE_OR_ERROR,
                    isRetryableFailure = true,
                    errorMessage = result.exceptionOrNull()?.message ?: "Gagal menandai tagihan lunas."
                )
            }
        }
    }

    NotificationActionReceiver.ACTION_SNOOZE_REMINDER -> {
        if (guardState.mustDeferOrBlockImmediateExecution) {
            NotificationExecutionResult(NotificationActionOutcome.DEFERRED_PIN_LOCKED)
        } else {
            val result = runCatchingCancellable {
                repo.snoozeSubscriptionOrReminder(
                    targetKind = targetKind,
                    targetId = targetId,
                    hours = 24L,
                    idempotencyKey = idempotencyKey
                )
            }
            if (result.isSuccess) {
                NotificationExecutionResult(NotificationActionOutcome.EXECUTED_SNOOZED)
            } else {
                NotificationExecutionResult(
                    outcome = NotificationActionOutcome.IGNORED_DUPLICATE_OR_ERROR,
                    isRetryableFailure = true,
                    errorMessage = result.exceptionOrNull()?.message ?: "Gagal menunda pengingat."
                )
            }
        }
    }

    NotificationActionReceiver.ACTION_RECORD_PAYMENT ->
        NotificationExecutionResult(NotificationActionOutcome.LAUNCH_TRANSACTIONS)

    else -> NotificationExecutionResult(NotificationActionOutcome.IGNORED_DUPLICATE_OR_ERROR)
}

/**
 * Deterministic notification action executor preserving existing caller signature while routing
 * through fail-closed security guard evaluation.
 */
internal suspend fun executeNotificationAction(
    repo: FinoraRepository,
    pinEnabled: Boolean,
    action: String,
    targetKind: String,
    targetId: String,
    pinFeatureEnabled: Boolean = APP_PIN_FEATURE_ENABLED
): NotificationActionOutcome = executeNotificationActionWithGuard(
    repo = repo,
    guardState = NotificationSecurityGuardState(mustDeferOrBlockImmediateExecution = pinFeatureEnabled && pinEnabled),
    action = action,
    targetKind = targetKind,
    targetId = targetId,
    idempotencyKey = null
).outcome

/**
 * Handles PendingIntent notification actions securely inside the app process (android:exported="false").
 * Enforces fail-closed PIN/Keystore checks, durable pending queuing, and idempotent execution.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                handleBroadcastIntent(context, intent)
            } finally {
                pendingResult.finish()
            }
        }
    }

    internal suspend fun handleBroadcastIntent(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        val targetKind = intent.getStringExtra(EXTRA_TARGET_KIND)?.takeIf { it.isNotBlank() } ?: "SUBSCRIPTION"
        val targetId = intent.getStringExtra(EXTRA_TARGET_ID)?.takeIf { it.isNotBlank() } ?: return
        val token = intent.getStringExtra(EXTRA_ACTION_TOKEN)?.takeIf { it.isNotBlank() }
            ?: NotificationActionIdempotency.buildCanonicalToken(action, targetKind, targetId, notificationId)

        val app = context.applicationContext as FinoraApp
        val store = app.notificationActionStore
        val repo = app.repository
        val notifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (store.isCompleted(token)) {
            if (notificationId >= 0) runCatching { notifMgr.cancel(notificationId) }
            return
        }

        val settingsResult = runCatching { app.settingsReader() }
        val keystoreResult = if (APP_PIN_FEATURE_ENABLED) {
            runCatching { app.pinConfiguredChecker(app) }
        } else {
            Result.success(false)
        }
        val guardState = resolveNotificationPinGuardState(
            storedSettings = settingsResult.getOrNull(),
            settingsReadError = if (settingsResult.isFailure) {
                settingsResult.exceptionOrNull()?.message ?: "Gagal membaca pengaturan database."
            } else {
                null
            },
            hasKeystorePin = keystoreResult.getOrDefault(false),
            keystoreReadError = if (keystoreResult.isFailure) {
                keystoreResult.exceptionOrNull()?.message ?: "Gagal memeriksa Keystore."
            } else {
                null
            }
        )

        val navTarget = when (action) {
            ACTION_RECORD_PAYMENT -> "transactions"
            else -> if (targetKind == "SUBSCRIPTION") "subscriptions" else "home"
        }

        if (guardState.mustDeferOrBlockImmediateExecution || action == ACTION_RECORD_PAYMENT) {
            val enqueueRes = store.enqueuePendingIfAbsent(
                StoredNotificationAction(
                    token = token,
                    action = action,
                    navTarget = navTarget,
                    targetKind = targetKind,
                    targetId = targetId,
                    notificationId = notificationId
                )
            )
            if (enqueueRes.isFailure) {
                return
            }
            if (enqueueRes.getOrNull() == null) {
                if (notificationId >= 0) runCatching { notifMgr.cancel(notificationId) }
                return
            }
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                this.action = if (action == ACTION_RECORD_PAYMENT) {
                    "com.finora.finance.NOTIF_ACTION_${targetKind}_${targetId}_TX"
                } else {
                    val suffix = if (APP_PIN_FEATURE_ENABLED) "PIN" else "PENDING"
                    "com.finora.finance.NOTIF_ACTION_${action}_${targetKind}_${targetId}_$suffix"
                }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, navTarget)
                putExtra(EXTRA_DEFERRED_ACTION, action)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(EXTRA_TARGET_KIND, targetKind)
                putExtra(EXTRA_TARGET_ID, targetId)
                putExtra(EXTRA_ACTION_TOKEN, token)
            }
            app.notificationActivityLauncher(context, launchIntent)
            return
        }

        val enqueueRes = store.enqueuePendingIfAbsent(
            StoredNotificationAction(
                token = token,
                action = action,
                navTarget = navTarget,
                targetKind = targetKind,
                targetId = targetId,
                notificationId = notificationId
            )
        )
        if (enqueueRes.isFailure) {
            return
        }
        if (enqueueRes.getOrNull() == null) {
            if (notificationId >= 0) runCatching { notifMgr.cancel(notificationId) }
            return
        }

        val execution = executeNotificationActionWithGuard(
            repo = repo,
            guardState = guardState,
            action = action,
            targetKind = targetKind,
            targetId = targetId,
            idempotencyKey = token
        )

        when (execution.outcome) {
            NotificationActionOutcome.EXECUTED_PAID,
            NotificationActionOutcome.EXECUTED_SNOOZED -> {
                val markRes = store.markCompleted(token)
                if (markRes.isSuccess) {
                    if (notificationId >= 0) runCatching { notifMgr.cancel(notificationId) }
                    runCatchingCancellable { FinoraWidgetUpdater.updateAllWidgets(context) }
                }
            }

            NotificationActionOutcome.IGNORED_DUPLICATE_OR_ERROR -> {
                if (execution.isRetryableFailure) {
                    store.recordFailure(token, execution.errorMessage ?: "Operasi gagal dan menunggu coba ulang.")
                } else {
                    val markRes = store.markCompleted(token)
                    if (markRes.isSuccess && notificationId >= 0) {
                        runCatching { notifMgr.cancel(notificationId) }
                    }
                }
            }

            NotificationActionOutcome.DEFERRED_PIN_LOCKED,
            NotificationActionOutcome.LAUNCH_TRANSACTIONS -> Unit
        }
    }

    companion object {
        const val ACTION_MARK_SUBSCRIPTION_PAID = "com.finora.finance.ACTION_MARK_SUBSCRIPTION_PAID"
        const val ACTION_SNOOZE_REMINDER = "com.finora.finance.ACTION_SNOOZE_REMINDER"
        const val ACTION_RECORD_PAYMENT = "com.finora.finance.ACTION_RECORD_PAYMENT"

        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_TARGET_KIND = "extra_target_kind"
        const val EXTRA_TARGET_ID = "extra_target_id"
        const val EXTRA_DEFERRED_ACTION = "extra_deferred_action"
        const val EXTRA_ACTION_TOKEN = "extra_action_token"

        internal val SUPPORTED_ACTIONS = setOf(
            ACTION_MARK_SUBSCRIPTION_PAID,
            ACTION_SNOOZE_REMINDER,
            ACTION_RECORD_PAYMENT
        )
    }
}
