package com.finora.finance

import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finora.finance.data.local.*
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.*
import com.finora.finance.notification.NotificationActionIdempotency
import com.finora.finance.notification.NotificationActionOutcome
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.notification.NotificationSnapshotStorage
import com.finora.finance.notification.SharedPreferencesNotificationStorage
import com.finora.finance.notification.StoredNotificationStatus
import com.finora.finance.notification.executeNotificationAction
import com.finora.finance.security.PinSecurityManager
import com.finora.finance.widget.buildWidgetSnapshotData
import com.finora.finance.worker.RecurringAndReminderWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.GeneralSecurityException
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class FinoraWidgetAndNotificationTest {
    private lateinit var context: Context
    private lateinit var db: FinoraDatabase
    private lateinit var repo: FinoraRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, FinoraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = FinoraRepository(db)
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun testAllFiveGlanceWidgetProvidersRegisteredInManifest() {
        val manager = AppWidgetManager.getInstance(context)
        val providers = manager.installedProviders.filter { it.provider.packageName == context.packageName }
        val receiverClasses = providers.map { it.provider.className }.toSet()

        val expected = setOf(
            "com.finora.finance.widget.BalanceOverviewWidgetReceiver",
            "com.finora.finance.widget.MonthlyBudgetWidgetReceiver",
            "com.finora.finance.widget.QuickActionsWidgetReceiver",
            "com.finora.finance.widget.UpcomingBillsWidgetReceiver",
            "com.finora.finance.widget.FinancialSnapshotWidgetReceiver"
        )
        assertTrue("Missing widget receivers: ${expected - receiverClasses}", receiverClasses.containsAll(expected))
        providers.filter { it.provider.className in expected }.forEach { info ->
            if (info.provider.className == "com.finora.finance.widget.QuickActionsWidgetReceiver") {
                assertEquals(
                    "QuickActionsWidgetReceiver should use manual updates (updatePeriodMillis=0)",
                    0,
                    info.updatePeriodMillis
                )
            } else {
                assertTrue(
                    "Snapshot widget ${info.provider.className} must configure periodic updates",
                    info.updatePeriodMillis > 0
                )
            }
            assertFalse(info.loadDescription(context.packageManager).isNullOrBlank())
        }
    }

    @Test
    fun testWidgetSnapshotDataConsistencyCategoryBudgetRefundAndPrivacyMasking() = runBlocking {
        val emptySnap = buildWidgetSnapshotData(db.dao())
        assertEquals(0L, emptySnap.availableCash)
        assertTrue(emptySnap.maskAmounts)
        assertTrue(emptySnap.upcomingBills.isEmpty())

        val nowZdt = ZonedDateTime.of(2026, 11, 20, 12, 0, 0, 0, Formatters.JAKARTA_ZONE)
        val now = nowZdt.toInstant().toEpochMilli()
        val prevMonth = nowZdt.minusMonths(1).toInstant().toEpochMilli()

        db.dao().saveSettings(AppSettingsEntity(hideAmounts = false, pinEnabled = false))
        val acc = repo.createAccount("BCA", AccountType.BANK, 10_000_000L)
        repo.recordTransaction(
            TransactionEntity("inc-1", TransactionType.INCOME, TransactionStatus.POSTED, 2_000_000L, accountId = acc.id, description = "Bonus", dateMillis = now - 10_000L, postingKey = "w-inc-1", createdAt = now, updatedAt = now)
        )
        val foodTx = TransactionEntity("exp-food", TransactionType.EXPENSE, TransactionStatus.POSTED, 500_000L, accountId = acc.id, categoryId = "cat-exp-food", description = "Makan", dateMillis = now - 5_000L, postingKey = "w-exp-1", createdAt = now, updatedAt = now)
        repo.recordTransaction(foodTx)
        repo.recordRefund(parentTransactionId = foodTx.id, amount = 150_000L, accountId = acc.id, dateMillis = now - 3_000L)
        repo.recordTransaction(
            TransactionEntity("exp-other", TransactionType.EXPENSE, TransactionStatus.POSTED, 400_000L, accountId = acc.id, categoryId = "cat-exp-bills", description = "Tagihan", dateMillis = now - 2_000L, postingKey = "w-exp-2", createdAt = now, updatedAt = now)
        )
        repo.recordTransaction(
            TransactionEntity("exp-prev", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = acc.id, categoryId = "cat-exp-food", description = "Bulan Lalu", dateMillis = prevMonth, postingKey = "w-exp-prev", createdAt = prevMonth, updatedAt = prevMonth)
        )
        db.dao().upsertBudget(
            BudgetEntity("b-food", "Makan", categoryId = "cat-exp-food", periodType = BudgetPeriodType.MONTHLY, limitAmount = 1_000_000L, createdAt = now, updatedAt = now)
        )
        db.dao().upsertDebt(
            DebtEntity("d-1", DebtDirection.BORROWED, "Koperasi", "", 1_500_000L, 500_000L, 0L, accountId = acc.id, createdAt = now, updatedAt = now)
        )
        for (i in 1..4) {
            repo.createSubscriptionBill(
                SubscriptionBillEntity("sub-$i", "Tagihan #$i", SubscriptionKind.UTILITY, 100_000L * i, SubscriptionCycle.MONTHLY, accountId = acc.id, nextDueMillis = now + i * 86_400_000L, createdAt = now, updatedAt = now)
            )
        }

        val snap = buildWidgetSnapshotData(db.dao(), nowMillis = now)
        assertFalse(snap.maskAmounts)
        assertEquals(10_950_000L, snap.availableCash)
        assertEquals(1_000_000L, snap.liabilities)
        assertEquals(9_950_000L, snap.netWorth)
        assertEquals(2_000_000L, snap.monthIncome)
        assertEquals(750_000L, snap.monthExpense)
        assertEquals(1_000_000L, snap.budgetLimit)
        assertEquals(350_000L, snap.budgetSpent)
        assertEquals(3, snap.upcomingBills.size)

        db.dao().saveSettings(AppSettingsEntity(hideAmounts = false, pinEnabled = true))
        val maskedSnap = buildWidgetSnapshotData(db.dao(), nowMillis = now)
        assertTrue(maskedSnap.maskAmounts)
        assertTrue(maskedSnap.upcomingBills.first().second.contains("Rp••••••"))
    }

    @Test
    fun testNotificationChannelActionExecutionIdempotencyPinGuardAndSnooze() = runBlocking {
        RecurringAndReminderWorker.ensureNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertNotNull(mgr.getNotificationChannel(RecurringAndReminderWorker.CHANNEL_ID))
        }

        val acc = repo.createAccount("BCA", AccountType.BANK, 2_000_000L)
        val now = 1_732_800_000_000L
        val sub = repo.createSubscriptionBill(
            SubscriptionBillEntity("sub-n1", "Wifi", SubscriptionKind.UTILITY, 350_000L, SubscriptionCycle.MONTHLY, accountId = acc.id, nextDueMillis = now, createdAt = now, updatedAt = now)
        )

        // PIN locked defers BOTH payment and snooze mutations cleanly
        val pinDeferredPay = executeNotificationAction(
            repo = repo,
            pinEnabled = true,
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = sub.id
        )
        assertEquals(NotificationActionOutcome.DEFERRED_PIN_LOCKED, pinDeferredPay)

        val pinDeferredSnooze = executeNotificationAction(
            repo = repo,
            pinEnabled = true,
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = sub.id
        )
        assertEquals(NotificationActionOutcome.DEFERRED_PIN_LOCKED, pinDeferredSnooze)
        assertEquals(now, db.dao().getSubscriptionById(sub.id)!!.nextDueMillis)
        assertEquals(2_000_000L, db.dao().getAllAccounts().first().cachedBalance)

        // Snooze when unlocked shifts due date by +24h
        val snoozed = executeNotificationAction(
            repo = repo,
            pinEnabled = false,
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = sub.id
        )
        assertEquals(NotificationActionOutcome.EXECUTED_SNOOZED, snoozed)
        assertEquals(now + 24L * 3600L * 1000L, db.dao().getSubscriptionById(sub.id)!!.nextDueMillis)

        // Unlocked mark-paid executes once and blocks duplicate cycle posting
        val paid = executeNotificationAction(
            repo = repo,
            pinEnabled = false,
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = sub.id
        )
        assertEquals(NotificationActionOutcome.EXECUTED_PAID, paid)
        assertEquals(1_650_000L, db.dao().getAllAccounts().first().cachedBalance)

        db.dao().upsertSubscription(db.dao().getSubscriptionById(sub.id)!!.copy(nextDueMillis = now + 24L * 3600L * 1000L, lastPaidCycleKey = null))
        val dup = executeNotificationAction(
            repo = repo,
            pinEnabled = false,
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = sub.id
        )
        assertEquals(NotificationActionOutcome.IGNORED_DUPLICATE_OR_ERROR, dup)
        assertEquals(1_650_000L, db.dao().getAllAccounts().first().cachedBalance)

        val recordPayment = executeNotificationAction(
            repo = repo,
            pinEnabled = false,
            action = NotificationActionReceiver.ACTION_RECORD_PAYMENT,
            targetKind = "DEBT",
            targetId = "d-1"
        )
        assertEquals(NotificationActionOutcome.LAUNCH_TRANSACTIONS, recordPayment)
    }

    @Test
    fun testReceiverFailClosedPinGuardMismatchNullSettingsKeystoreErrorAndRecordPayment() = runBlocking {
        val app = context.applicationContext as FinoraApp
        val receiver = NotificationActionReceiver()
        val capturedIntents = mutableListOf<Intent>()
        val now = 1_732_800_000_000L

        try {
            PinSecurityManager(app).clearPin()
            app.notificationActionStore.clearAll()
            app.database.clearAllTables()
            app.repository.ensureInitialSeed()
            app.notificationActivityLauncher = { _, launch -> capturedIntents += launch }

            val acc = app.repository.createAccount("BCA", AccountType.BANK, 2_000_000L)
            val sub = app.repository.createSubscriptionBill(
                SubscriptionBillEntity(
                    id = "sub-rx-guard",
                    name = "Cloud",
                    kind = SubscriptionKind.SUBSCRIPTION,
                    amount = 250_000L,
                    cycle = SubscriptionCycle.MONTHLY,
                    accountId = acc.id,
                    nextDueMillis = now,
                    createdAt = now,
                    updatedAt = now
                )
            )

            // 1. DB pinEnabled = true -> defers MARK_SUBSCRIPTION_PAID & SNOOZE_REMINDER
            PinSecurityManager(app).setPin("2580")
            app.repository.updateSettings { it.copy(pinEnabled = true) }
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 501)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
                }
            )
            assertEquals(1, capturedIntents.size)
            assertEquals(2_000_000L, app.database.dao().getAccountById(acc.id)!!.cachedBalance)
            assertNull(app.database.dao().getSubscriptionById(sub.id)!!.lastPaidCycleKey)

            // 2. DB pinEnabled = false BUT Keystore still has PIN (mismatch) -> MUST defer SNOOZE_REMINDER
            app.repository.updateSettings { it.copy(pinEnabled = false) }
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 502)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
                }
            )
            assertEquals(2, capturedIntents.size)
            assertEquals(now, app.database.dao().getSubscriptionById(sub.id)!!.nextDueMillis)

            // 3. Settings null in DB -> fail-closed, MUST NOT execute even without Keystore PIN
            PinSecurityManager(app).clearPin()
            app.settingsReader = { null }
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 503)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
                }
            )
            assertEquals(3, capturedIntents.size)
            assertEquals(2_000_000L, app.database.dao().getAccountById(acc.id)!!.cachedBalance)

            // 4. Keystore check throws exception -> fail-closed, MUST NOT execute
            app.settingsReader = { app.database.dao().getSettings() }
            app.pinConfiguredChecker = { throw GeneralSecurityException("Keystore locked") }
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 504)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
                }
            )
            assertEquals(4, capturedIntents.size)
            assertEquals(now, app.database.dao().getSubscriptionById(sub.id)!!.nextDueMillis)

            // 5. ACTION_RECORD_PAYMENT launches MainActivity with context extras and never mutates balance
            app.pinConfiguredChecker = { ctx -> PinSecurityManager(ctx).hasPinConfigured() }
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_RECORD_PAYMENT
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 505)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "DEBT")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "debt-rx")
                }
            )
            assertEquals(5, capturedIntents.size)
            assertEquals("DEBT", capturedIntents.last().getStringExtra(NotificationActionReceiver.EXTRA_TARGET_KIND))
            assertEquals("debt-rx", capturedIntents.last().getStringExtra(NotificationActionReceiver.EXTRA_TARGET_ID))
            assertEquals(2_000_000L, app.database.dao().getAccountById(acc.id)!!.cachedBalance)
        } finally {
            app.settingsReader = { app.database.dao().getSettings() }
            app.pinConfiguredChecker = { ctx -> PinSecurityManager(ctx).hasPinConfigured() }
            app.notificationActivityLauncher = { ctx, launch -> ctx.startActivity(launch) }
            PinSecurityManager(app).clearPin()
            app.notificationActionStore.clearAll()
            app.database.clearAllTables()
        }
    }

    @Test
    fun testReceiverIdempotentSnoozeAndRetryableFailurePersistence() = runBlocking {
        val app = context.applicationContext as FinoraApp
        val receiver = NotificationActionReceiver()
        val now = 1_732_800_000_000L

        try {
            PinSecurityManager(app).clearPin()
            app.notificationActionStore.clearAll()
            app.database.clearAllTables()
            app.repository.ensureInitialSeed()
            app.pinConfiguredChecker = { false }
            app.settingsReader = { AppSettingsEntity(pinEnabled = false) }

            val acc = app.repository.createAccount("Dompet Tipis", AccountType.CASH, 50_000L, allowOverdraft = false)
            val sub = app.repository.createSubscriptionBill(
                SubscriptionBillEntity(
                    id = "sub-rx-idemp",
                    name = "Musik",
                    kind = SubscriptionKind.SUBSCRIPTION,
                    amount = 200_000L,
                    cycle = SubscriptionCycle.MONTHLY,
                    accountId = acc.id,
                    nextDueMillis = now,
                    createdAt = now,
                    updatedAt = now
                )
            )

            // Dispatching identical snooze intent twice must shift nextDueMillis ONLY ONCE (+24h)
            val snoozeIntent = Intent(app, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 601)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
            }
            receiver.handleBroadcastIntent(app, snoozeIntent)
            receiver.handleBroadcastIntent(app, snoozeIntent)
            val expectedDue = now + 24L * 3600L * 1000L
            assertEquals(expectedDue, app.database.dao().getSubscriptionById(sub.id)!!.nextDueMillis)

            // Mark paid fails because balance is 50k < 200k -> MUST remain PENDING (not COMPLETED) for retry
            val payIntent = Intent(app, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 602)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
            }
            receiver.handleBroadcastIntent(app, payIntent)
            val payToken = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = sub.id,
                notificationId = 602
            )
            val storedFailed = app.notificationActionStore.getAction(payToken)!!
            assertEquals(StoredNotificationStatus.PENDING, storedFailed.status)
            assertEquals(1, storedFailed.attemptCount)
            assertNotNull(storedFailed.lastError)
            assertFalse(app.notificationActionStore.isCompleted(payToken))

            // Fund account and retry same intent -> succeeds ONCE and marks COMPLETED
            app.repository.recordTransaction(
                TransactionEntity("tx-topup-rx", TransactionType.INCOME, TransactionStatus.POSTED, 300_000L, accountId = acc.id, description = "Topup", dateMillis = now, postingKey = "pk-rx-tu", createdAt = now, updatedAt = now)
            )
            receiver.handleBroadcastIntent(app, payIntent)
            assertTrue(app.notificationActionStore.isCompleted(payToken))
            assertEquals(150_000L, app.database.dao().getAccountById(acc.id)!!.cachedBalance)

            // Dispatching same completed pay intent again is a safe no-op
            receiver.handleBroadcastIntent(app, payIntent)
            assertEquals(150_000L, app.database.dao().getAccountById(acc.id)!!.cachedBalance)
        } finally {
            app.settingsReader = { app.database.dao().getSettings() }
            app.pinConfiguredChecker = { ctx -> PinSecurityManager(ctx).hasPinConfigured() }
            app.notificationActivityLauncher = { ctx, launch -> ctx.startActivity(launch) }
            PinSecurityManager(app).clearPin()
            app.notificationActionStore.setStorageForTest(SharedPreferencesNotificationStorage(app))
            app.notificationActionStore.clearAll()
            app.database.clearAllTables()
        }
    }

    @Test
    fun testReceiverDoesNotLaunchOrMutateWhenStoreCommitFails() = runBlocking {
        val app = context.applicationContext as FinoraApp
        val receiver = NotificationActionReceiver()
        val capturedIntents = mutableListOf<Intent>()
        val now = 1_732_800_000_000L

        val failingStorage = object : NotificationSnapshotStorage {
            var raw: String? = null
            var corrupted: String? = null
            override fun readSnapshotRaw(): String? = raw
            override fun writeSnapshotRaw(raw: String): Boolean = false
            override fun readCorruptedRaw(): String? = corrupted
            override fun writeCorruptedRaw(raw: String?): Boolean = false
            override fun clearAll(): Boolean {
                raw = null
                corrupted = null
                return true
            }
        }

        try {
            PinSecurityManager(app).clearPin()
            app.database.clearAllTables()
            app.repository.ensureInitialSeed()
            app.notificationActionStore.setStorageForTest(failingStorage)
            app.notificationActivityLauncher = { _, launch -> capturedIntents += launch }

            val acc = app.repository.createAccount("BCA", AccountType.BANK, 2_000_000L)
            val sub = app.repository.createSubscriptionBill(
                SubscriptionBillEntity(
                    id = "sub-commit-fail",
                    name = "Cloud",
                    kind = SubscriptionKind.SUBSCRIPTION,
                    amount = 250_000L,
                    cycle = SubscriptionCycle.MONTHLY,
                    accountId = acc.id,
                    nextDueMillis = now,
                    createdAt = now,
                    updatedAt = now
                )
            )

            // 1. Locked path: commit() failure MUST NOT launch MainActivity or lose previous snapshot
            PinSecurityManager(app).setPin("2580")
            app.repository.updateSettings { it.copy(pinEnabled = true) }
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 611)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
                }
            )
            assertTrue(capturedIntents.isEmpty())
            assertEquals("COMMIT_FAILED", app.notificationActionStore.lastPersistenceError.value?.code)

            // 2. Unlocked path: commit() failure MUST NOT mutate Room financial state
            PinSecurityManager(app).clearPin()
            app.repository.updateSettings { it.copy(pinEnabled = false) }
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 612)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
                }
            )
            assertEquals(2_000_000L, app.database.dao().getAccountById(acc.id)!!.cachedBalance)
            assertNull(app.database.dao().getSubscriptionById(sub.id)!!.lastPaidCycleKey)
            assertEquals("COMMIT_FAILED", app.notificationActionStore.lastPersistenceError.value?.code)
        } finally {
            app.settingsReader = { app.database.dao().getSettings() }
            app.pinConfiguredChecker = { ctx -> PinSecurityManager(ctx).hasPinConfigured() }
            app.notificationActivityLauncher = { ctx, launch -> ctx.startActivity(launch) }
            app.notificationActionStore.setStorageForTest(SharedPreferencesNotificationStorage(app))
            app.notificationActionStore.clearAll()
            PinSecurityManager(app).clearPin()
            app.database.clearAllTables()
        }
    }

    @Test
    fun testReceiverCorruptedJsonRecoveryPreservesCompletedTokensAndDoesNotTouchRoom() = runBlocking {
        val app = context.applicationContext as FinoraApp
        val receiver = NotificationActionReceiver()
        val now = 1_732_800_000_000L

        val doneToken = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-corrupt-rec",
            notificationId = 621
        )
        val corruptedPayload = """
            {
              "actions": [
                {
                  "token": "$doneToken",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-corrupt-rec",
                  "notificationId": 621,
                  "status": "COMPLETED",
                  "attemptCount": 0,
                  "lastError": null,
                  "createdAtMillis": 1000,
                  "updatedAtMillis": 1000
                },
                {"token": "broken-entry", "notificationId": "NAN"}
              ]
            }
        """.trimIndent()

        val testStorage = object : NotificationSnapshotStorage {
            var raw: String? = corruptedPayload
            var corrupted: String? = null
            override fun readSnapshotRaw(): String? = raw
            override fun writeSnapshotRaw(raw: String): Boolean {
                this.raw = raw
                return true
            }
            override fun readCorruptedRaw(): String? = corrupted
            override fun writeCorruptedRaw(raw: String?): Boolean {
                corrupted = raw
                return true
            }
            override fun clearAll(): Boolean {
                raw = null
                corrupted = null
                return true
            }
        }

        try {
            PinSecurityManager(app).clearPin()
            app.database.clearAllTables()
            app.repository.ensureInitialSeed()
            app.notificationActionStore.setStorageForTest(testStorage)

            val acc = app.repository.createAccount("BCA", AccountType.BANK, 2_000_000L)
            val sub = app.repository.createSubscriptionBill(
                SubscriptionBillEntity(
                    id = "sub-corrupt-rec",
                    name = "Listrik",
                    kind = SubscriptionKind.UTILITY,
                    amount = 250_000L,
                    cycle = SubscriptionCycle.MONTHLY,
                    accountId = acc.id,
                    nextDueMillis = now,
                    createdAt = now,
                    updatedAt = now
                )
            )
            val txCountBefore = app.database.dao().getAllTransactions().size

            // Replaying completed action from corrupted payload recovers COMPLETED token & prevents duplicate payment
            receiver.handleBroadcastIntent(
                app,
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 621)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, sub.id)
                    putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, doneToken)
                }
            )

            assertEquals(corruptedPayload, app.notificationActionStore.getCorruptedSnapshotBackup())
            assertEquals("CORRUPTED_JSON_RECOVERED", app.notificationActionStore.lastPersistenceError.value?.code)
            assertTrue(app.notificationActionStore.isCompleted(doneToken))
            assertEquals(2_000_000L, app.database.dao().getAccountById(acc.id)!!.cachedBalance)
            assertEquals(txCountBefore, app.database.dao().getAllTransactions().size)
        } finally {
            app.notificationActionStore.setStorageForTest(SharedPreferencesNotificationStorage(app))
            app.notificationActionStore.clearAll()
            PinSecurityManager(app).clearPin()
            app.database.clearAllTables()
        }
    }
}
