package com.finora.finance

import com.finora.finance.notification.NotificationActionIdempotency
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.notification.StoredNotificationAction
import com.finora.finance.worker.RecurringAndReminderWorker
import org.junit.Assert.*
import org.junit.Test

/**
 * M13/M23 notification scheduling, masking and idempotency verification.
 */
class NotificationSchedulingAndPrivacyTest {

    @Test
    fun privacyMaskingHidesAmountInNotificationBody() {
        val body = "Internet Rumah · Rp350.000 jatuh tempo hari ini"
        val masked = RecurringAndReminderWorker.maskNotificationBody(body, hideAmounts = true)
        assertFalse(masked.contains("350.000"))
        assertTrue(masked.contains("Rp••••••"))
        assertTrue(masked.contains("FINORA"))
        assertEquals(body, RecurringAndReminderWorker.maskNotificationBody(body, hideAmounts = false))
    }

    @Test
    fun notificationActionTokenIsStableAndIdempotent() {
        val tokenA = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-1",
            notificationId = 42
        )
        val tokenB = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-1",
            notificationId = 42
        )
        assertEquals(tokenA, tokenB)
        assertNotEquals(
            tokenA,
            NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-1",
                notificationId = 43
            )
        )
        assertEquals(
            tokenA,
            NotificationActionIdempotency.buildCanonicalToken(
                action = "  ${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID} ",
                targetKind = " ",
                targetId = " sub-1 ",
                notificationId = 42
            )
        )
    }

    @Test
    fun notificationActionHashIsDeterministicAndShort() {
        val token = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-2",
            notificationId = 7
        )
        val hash1 = NotificationActionIdempotency.hashKey(token)
        val hash2 = NotificationActionIdempotency.hashKey(token)
        assertEquals(hash1, hash2)
        assertEquals(24, hash1.length)
        assertTrue(hash1.all { it in "0123456789abcdef" })
    }

    @Test
    fun supportedActionsCoverMarkPaidSnoozeAndRecordPayment() {
        val supported = NotificationActionReceiver.SUPPORTED_ACTIONS
        assertTrue(NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID in supported)
        assertTrue(NotificationActionReceiver.ACTION_SNOOZE_REMINDER in supported)
        assertTrue(NotificationActionReceiver.ACTION_RECORD_PAYMENT in supported)
    }

    @Test
    fun storedActionRoundTripsThroughPendingMapping() {
        val stored = StoredNotificationAction(
            token = "tok-1",
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            navTarget = "subscriptions",
            targetKind = "SUBSCRIPTION",
            targetId = "sub-9",
            notificationId = 11
        )
        val pending = stored.toPendingNotificationAction()
        assertEquals(stored.token, pending.token)
        assertEquals(stored.action, pending.action)
        assertEquals(stored.targetKind, pending.targetKind)
        assertEquals(stored.targetId, pending.targetId)
        assertEquals(stored.notificationId, pending.notificationId)
    }
}
