package com.finora.finance

import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finora.finance.data.local.*
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.*
import com.finora.finance.notification.NotificationActionOutcome
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.notification.executeNotificationAction
import com.finora.finance.widget.buildWidgetSnapshotData
import com.finora.finance.worker.RecurringAndReminderWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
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
            assertTrue(info.updatePeriodMillis > 0)
            assertFalse(info.loadDescription(context.packageManager).isNullOrBlank())
        }
    }

    @Test
    fun testWidgetSnapshotDataConsistencyCategoryBudgetRefundAndPrivacyMasking() = runBlocking {
        // 1. Empty state defaults to maskedAmounts = true when settings row is absent
        val emptySnap = buildWidgetSnapshotData(db.dao())
        assertEquals(0L, emptySnap.availableCash)
        assertTrue(emptySnap.maskAmounts)
        assertTrue(emptySnap.upcomingBills.isEmpty())

        // 2. Seed unmasked settings & financial records in current Jakarta calendar month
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
        // Prior month expense must NOT pollute current month totals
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
        assertEquals(750_000L, snap.monthExpense) // 500k + 400k - 150k refund
        assertEquals(1_000_000L, snap.budgetLimit)
        assertEquals(350_000L, snap.budgetSpent) // Scoped strictly to cat-exp-food (500k - 150k)
        assertEquals(3, snap.upcomingBills.size)

        // 3. Privacy lock masks widget amounts automatically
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

        // PIN locked defers payment mutation
        val pinDeferred = executeNotificationAction(
            repo = repo,
            pinEnabled = true,
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = sub.id
        )
        assertEquals(NotificationActionOutcome.DEFERRED_PIN_LOCKED, pinDeferred)
        assertEquals(2_000_000L, db.dao().getAllAccounts().first().cachedBalance)

        // Snooze shifts due date by +24h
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

        // Simulate duplicate click with stale cycle state -> ignored without double charge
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
}
