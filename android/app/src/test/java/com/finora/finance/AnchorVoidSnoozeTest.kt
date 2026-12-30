package com.finora.finance

import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.engine.VoidPolicy
import com.finora.finance.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Product decisions 4.1 (anchor day), 4.2 (VOID) and 4.3 (snooze/cycle identity). Pure JVM, no Room. */
class AnchorVoidSnoozeTest {
    private val jkt = ZoneId.of("Asia/Jakarta")
    private fun ms(y: Int, m: Int, d: Int, h: Int = 9) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, jkt).toInstant().toEpochMilli()
    private fun day(x: Long) = Instant.ofEpochMilli(x).atZone(jkt).toLocalDate().toString()
    private val DAY = 86_400_000L

    // ---------- 4.1 anchor ----------
    private fun chain(start: Long, freq: RecurrenceFrequency, anchor: Int, n: Int): List<String> {
        var c = start; val out = mutableListOf<String>()
        repeat(n) { c = PlanningEngine.computeNextRecurringMillis(c, freq, null, anchor); out += day(c) }
        return out
    }

    @Test fun jan31ChainRestoresAnchorEveryMonth() =
        assertEquals(listOf("2027-02-28", "2027-03-31", "2027-04-30", "2027-05-31"), chain(ms(2027, 1, 31), RecurrenceFrequency.MONTHLY, 31, 4))

    @Test fun jan30ChainClampsFebThenMarch30() =
        assertEquals(listOf("2027-02-28", "2027-03-30", "2027-04-30"), chain(ms(2027, 1, 30), RecurrenceFrequency.MONTHLY, 30, 3))

    @Test fun leapFebruaryUses29AndNonLeapUses28() {
        assertEquals("2028-02-29", chain(ms(2028, 1, 31), RecurrenceFrequency.MONTHLY, 31, 1)[0])
        assertEquals("2027-02-28", chain(ms(2027, 1, 31), RecurrenceFrequency.MONTHLY, 31, 1)[0])
    }

    @Test fun decemberToJanuaryYearBoundaryKeepsAnchor() =
        assertEquals(listOf("2028-01-31", "2028-02-29"), chain(ms(2027, 12, 31), RecurrenceFrequency.MONTHLY, 31, 2))

    @Test fun anchorIsNeverInferredFromAClampedLastRunDate() {
        // next run already clamped to Feb 28 but stored anchor says 31 -> March is the 31st.
        val r = RecurringTransactionEntity("r", "r", TransactionType.EXPENSE, 1L, "a", frequency = RecurrenceFrequency.MONTHLY,
            nextRunMillis = ms(2027, 2, 28), createdAt = ms(2027, 1, 31), anchorDay = 31)
        assertEquals(31, PlanningEngine.recurringAnchorDay(r))
        assertEquals("2027-03-31", day(PlanningEngine.computeNextRecurringMillis(r.nextRunMillis, r.frequency, null, PlanningEngine.recurringAnchorDay(r))))
    }

    @Test fun subscriptionsAndRecurringShareOneCalendarCalculation() {
        for (anchor in listOf(29, 30, 31)) for (m in 1..12) {
            val start = ms(2027, m, 1).let { java.time.Instant.ofEpochMilli(it).atZone(jkt).withDayOfMonth(minOf(anchor, java.time.YearMonth.of(2027, m).lengthOfMonth())).toInstant().toEpochMilli() }
            for ((sc, rf) in listOf(SubscriptionCycle.MONTHLY to RecurrenceFrequency.MONTHLY, SubscriptionCycle.QUARTERLY to RecurrenceFrequency.QUARTERLY, SubscriptionCycle.YEARLY to RecurrenceFrequency.YEARLY))
                assertEquals(PlanningEngine.computeNextRecurringMillis(start, rf, null, anchor), PlanningEngine.computeNextDueMillis(start, sc, null, anchor))
        }
    }

    @Test fun legacyFallbackIsDeterministicAndDocumented() {
        // clamped Feb 28 with createdAt on Jan 31 -> 31 ; ordinary mid-month -> day of next run ; non-last-day keeps next day
        assertEquals(31, PlanningEngine.legacyAnchorDay(ms(2027, 2, 28), ms(2027, 1, 31)))
        assertEquals(15, PlanningEngine.legacyAnchorDay(ms(2027, 3, 15), ms(2027, 1, 31)))
        assertEquals(28, PlanningEngine.legacyAnchorDay(ms(2027, 2, 28), ms(2027, 1, 10)))
        assertEquals(20, PlanningEngine.resolveAnchorDay(20, ms(2027, 3, 1), ms(2027, 1, 1)))
        assertEquals(1, PlanningEngine.resolveAnchorDay(0, ms(2027, 3, 1), ms(2027, 1, 5)))
    }

    @Test fun jakartaMidnightBoundaryUsesLocalDay() {
        // 2027-01-31 18:00Z = 2027-02-01 01:00 Jakarta -> local day is 1, not 31
        val utc = ZonedDateTime.of(2027, 1, 31, 18, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(1, PlanningEngine.jakartaDayOfMonth(utc))
    }

    @Test fun multipleRecurringItemsKeepIndependentAnchors() {
        fun r(id: String, a: Int) = RecurringTransactionEntity(id, id, TransactionType.EXPENSE, 1L, "a", frequency = RecurrenceFrequency.MONTHLY,
            nextRunMillis = ms(2027, 1, a), createdAt = ms(2027, 1, 1), anchorDay = a)
        val a = r("a", 31); val b = r("b", 30)
        val da = PlanningEngine.recurringOccurrencesBetween(a, ms(2027, 1, 1), ms(2027, 4, 30, 23)).map(::day)
        val db = PlanningEngine.recurringOccurrencesBetween(b, ms(2027, 1, 1), ms(2027, 4, 30, 23)).map(::day)
        assertEquals(listOf("2027-01-31", "2027-02-28", "2027-03-31", "2027-04-30"), da)
        assertEquals(listOf("2027-01-30", "2027-02-28", "2027-03-30", "2027-04-30"), db)
    }

    @Test fun migrationSqlMirrorsLegacyRuleText() {
        val sql = RecurrenceMigrationSql.anchorBackfillSql("subscriptions", "nextDueMillis")
        assertTrue(sql.contains("25200") && sql.contains("86400") && sql.contains("WHERE `anchorDay` = 0"))
    }

    // ---------- 4.3 snooze / cycle identity ----------
    private fun sub(next: Long, anchor: Int, last: String? = null, snooze: Long? = null) = SubscriptionBillEntity(
        "s", "Internet", SubscriptionKind.UTILITY, 300_000L, SubscriptionCycle.MONTHLY, accountId = "a", nextDueMillis = next,
        lastPaidCycleKey = last, createdAt = ms(2027, 1, 1), updatedAt = ms(2027, 1, 1), anchorDay = anchor, snoozedUntilMillis = snooze)

    @Test fun snoozeNeverChangesCycleIdentityOrAnchorOrNextDue() {
        val s = sub(ms(2027, 1, 31), 31)
        val key = PlanningEngine.subscriptionCycleKey(s)
        val snoozed = PlanningEngine.snoozeSubscription(s, 3 * DAY, ms(2027, 1, 30))   // pushed into February
        assertEquals("2027-01", key); assertEquals(key, PlanningEngine.subscriptionCycleKey(snoozed))
        assertEquals(s.nextDueMillis, snoozed.nextDueMillis); assertEquals(31, snoozed.anchorDay)
        assertEquals("2027-02-03", day(PlanningEngine.effectiveDueMillis(snoozed)))
    }

    @Test fun repeatedSnoozeAccumulatesOnlyTheReminderAndNeverShiftsFutureSchedule() {
        var s = sub(ms(2027, 1, 31), 31)
        repeat(5) { s = PlanningEngine.snoozeSubscription(s, DAY, ms(2027, 1, 31)) }
        assertEquals("2027-02-05", day(PlanningEngine.effectiveDueMillis(s)))
        val paid = PlanningEngine.advanceSubscriptionAfterPayment(s, PlanningEngine.subscriptionCycleKey(s), ms(2027, 2, 5))
        assertEquals("2027-01", paid.lastPaidCycleKey)
        assertEquals("2027-02-28", day(paid.nextDueMillis))            // from original Jan 31, clamped
        assertNull(paid.snoozedUntilMillis)
        val again = PlanningEngine.advanceSubscriptionAfterPayment(paid, "2027-02", ms(2027, 3, 1))
        assertEquals("2027-03-31", day(again.nextDueMillis))            // anchor 31 restored, no drift
    }

    @Test fun januaryBillSnoozedIntoFebruaryIsNotDuplicatedInCalendarOrForecast() {
        val s = PlanningEngine.snoozeSubscription(sub(ms(2027, 1, 31), 31), 5 * DAY, ms(2027, 1, 31))
        val ev = PlanningEngine.buildFinancialCalendarEvents(emptyList(), listOf(s), emptyList(), emptyList(), emptyList(), emptyList(), ms(2027, 1, 1), ms(2027, 3, 31, 23))
        val subEvents = ev.filter { it.source == CalendarEventSource.SUBSCRIPTION }
        assertEquals(1, subEvents.size)                                  // one Jan-cycle bill, shown at the snoozed date
        assertEquals("cal-sub-s-2027-01", subEvents[0].id)
        assertEquals("2027-02-05", subEvents[0].dayKey)

        val now = ms(2027, 1, 30)
        val acc = AccountEntity("a", "A", AccountType.BANK, 0L, 0L, createdAt = now, updatedAt = now)
        val open = TransactionEntity("op", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 5_000_000L, accountId = "a", description = "x", dateMillis = now - 1, postingKey = "op", createdAt = now, updatedAt = now)
        val f = PlanningEngine.computeCashFlowForecast(listOf(acc), listOf(open), FinancialEngine.buildLedgerEntries(open), listOf(s), emptyList(), emptyList(), 75, false, 0L, now)
        assertEquals(3 * 300_000L, f.totalProjectedOutflow)              // Jan(snoozed to Feb 5), Feb 28, Mar 31 -> exactly 3, no duplicate
    }

    @Test fun paidCycleIsNotCountedAgainAfterSnooze() {
        val s = PlanningEngine.snoozeSubscription(sub(ms(2027, 1, 31), 31, last = "2027-01"), DAY, ms(2027, 1, 31))
        val sum = PlanningEngine.computeSubscriptionSummary(listOf(s), ms(2027, 2, 15))
        assertEquals(0, sum.overdueCount)
    }

    // ---------- 4.2 VOID ----------
    private val t0 = ms(2027, 1, 10)
    private fun acc(id: String) = AccountEntity(id, id, AccountType.BANK, 0L, 0L, createdAt = t0, updatedAt = t0)
    private fun tx(id: String, type: TransactionType, amount: Long, account: String = "a", dest: String? = null, cat: String? = "c1", parent: String? = null, debt: String? = null) =
        TransactionEntity(id, type, TransactionStatus.POSTED, amount, accountId = account, destinationAccountId = dest, categoryId = cat, parentTransactionId = parent, debtId = debt,
            description = id, dateMillis = t0, postingKey = "pk-$id", createdAt = t0, updatedAt = t0)

    /** In-memory mirror of FinoraRepository.voidTransaction using the same VoidPolicy rules. */
    private class World(val txs: MutableList<TransactionEntity>, var ledger: List<LedgerEntryEntity>)
    private fun world(vararg t: TransactionEntity) = World(t.toMutableList(), t.flatMap { FinancialEngine.buildLedgerEntries(it) })
    private fun void(w: World, id: String) {
        val tx = w.txs.first { it.id == id }
        assertNull(VoidPolicy.voidBlockReason(tx))
        val cascade = VoidPolicy.cascadeTargets(tx, w.txs.filter { it.parentTransactionId == id })
        for (c in cascade) { w.ledger = VoidPolicy.reverseLedger(w.ledger, c.id, VoidPolicy.cascadeMarker(id)); w.txs[w.txs.indexOfFirst { it.id == c.id }] = VoidPolicy.applyVoid(c, t0) }
        w.ledger = VoidPolicy.reverseLedger(w.ledger, id, VoidPolicy.voidMarker(id)); w.txs[w.txs.indexOfFirst { it.id == id }] = VoidPolicy.applyVoid(tx, t0)
    }
    private fun bal(w: World, a: String) = FinancialEngine.computeAccountBalance(a, w.ledger)
    private fun period(w: World) = FinancialEngine.computePeriodSummary(w.txs, t0 - DAY, t0 + DAY)

    @Test fun voidExpenseRestoresBalanceAndRemovesItFromIncomeExpenseBudgetAnalytics() {
        val w = world(tx("op", TransactionType.OPENING_BALANCE, 1_000_000L, cat = null), tx("e", TransactionType.EXPENSE, 200_000L))
        assertEquals(800_000L, bal(w, "a")); assertEquals(200_000L, period(w).totalExpense)
        void(w, "e")
        assertEquals(1_000_000L, bal(w, "a")); assertEquals(0L, period(w).totalExpense)
        val b = BudgetEntity("b", "b", "c1", BudgetPeriodType.MONTHLY, 500_000L, createdAt = t0, updatedAt = t0)
        assertEquals(0L, FinancialEngine.evaluateBudgets(listOf(b), w.txs, t0).first().spentAmount)
        val cats = listOf(CategoryEntity("c1", "C", CategoryKind.EXPENSE, icon = "i", colorHex = "#000", createdAt = t0))
        assertTrue(FinancialEngine.computeCategoryBreakdown(w.txs, cats, t0 - DAY, t0 + DAY).none { it.amount > 0L })
    }

    @Test fun voidIncomeReducesBalanceAndIncome() {
        val w = world(tx("i", TransactionType.INCOME, 700_000L, cat = null))
        void(w, "i"); assertEquals(0L, bal(w, "a")); assertEquals(0L, period(w).totalIncome)
    }

    @Test fun voidTransferRestoresBothAccountsAndNeverCountedAsIncomeOrExpense() {
        val w = world(tx("op", TransactionType.OPENING_BALANCE, 1_000_000L, cat = null), tx("t", TransactionType.TRANSFER, 300_000L, dest = "b", cat = null))
        assertEquals(700_000L, bal(w, "a")); assertEquals(300_000L, bal(w, "b")); assertEquals(0L, period(w).totalExpense)
        void(w, "t")
        assertEquals(1_000_000L, bal(w, "a")); assertEquals(0L, bal(w, "b")); assertEquals(0L, period(w).outgoingTransfers)
    }

    @Test fun voidingParentCascadesToRefundsAndKeepsRecords() {
        val w = world(tx("op", TransactionType.OPENING_BALANCE, 1_000_000L, cat = null), tx("e", TransactionType.EXPENSE, 200_000L), tx("r", TransactionType.REFUND, 50_000L, parent = "e"))
        assertEquals(850_000L, bal(w, "a"))
        void(w, "e")
        assertEquals(1_000_000L, bal(w, "a"))
        assertEquals(3, w.txs.size)                                      // nothing physically deleted
        assertTrue(w.txs.filter { it.id != "op" }.all { it.status == TransactionStatus.VOIDED })
        assertEquals(0L, period(w).totalRefunds)
        assertTrue(FinancialEngine.runReconciliationAudit(listOf(acc("a").copy(cachedBalance = 1_000_000L)), w.txs, w.ledger).isHealthy)
    }

    @Test fun voidedTransactionCannotBeRefundParentAndRefundIntegrityHolds() {
        val w = world(tx("op", TransactionType.OPENING_BALANCE, 1_000_000L, cat = null), tx("e", TransactionType.EXPENSE, 200_000L))
        void(w, "e")
        val orphan = tx("r2", TransactionType.REFUND, 10_000L, parent = "e")
        val rep = FinancialEngine.runReconciliationAudit(listOf(acc("a")), w.txs + orphan, w.ledger + FinancialEngine.buildLedgerEntries(orphan))
        assertFalse(rep.isHealthy)                                       // refund against voided parent is flagged
        assertNotNull(VoidPolicy.unvoidBlockReason(orphan.copy(status = TransactionStatus.VOIDED), w.txs.first { it.id == "e" }, 0L, false, true))
    }

    @Test fun linkedTransactionsAreReversibleNotBlockedButOriginationAndAlreadyVoidedAre() {
        assertNull(VoidPolicy.voidBlockReason(tx("d", TransactionType.DEBT_REPAY_PRINCIPAL, 1L, debt = "debt1")))
        assertNull(VoidPolicy.voidBlockReason(tx("g", TransactionType.EXPENSE, 1L).copy(savingsGoalId = "g1")))
        assertNull(VoidPolicy.voidBlockReason(tx("s", TransactionType.EXPENSE, 1L).copy(subscriptionBillId = "s1")))
        assertNotNull(VoidPolicy.voidBlockReason(tx("o", TransactionType.DEBT_BORROW, 1L, debt = "debt1")))
        assertNotNull(VoidPolicy.voidBlockReason(tx("v", TransactionType.EXPENSE, 1L).copy(status = TransactionStatus.VOIDED)))
    }

    @Test fun unvoidRestoresExactlyWhatWasVoidedWhenConsistent() {
        val w = world(tx("op", TransactionType.OPENING_BALANCE, 1_000_000L, cat = null), tx("e", TransactionType.EXPENSE, 200_000L), tx("r", TransactionType.REFUND, 50_000L, parent = "e"))
        val before = bal(w, "a")
        void(w, "e")
        val e = w.txs.first { it.id == "e" }
        assertNull(VoidPolicy.unvoidBlockReason(e, null, 0L, false, true))
        w.ledger = VoidPolicy.restoreLedger(VoidPolicy.restoreLedger(w.ledger, VoidPolicy.voidMarker("e")), VoidPolicy.cascadeMarker("e"))
        assertEquals(before, bal(w, "a"))
    }

    @Test fun unvoidBlockedWhenLedgerMissingDuplicateKeyOrRefundExceedsParent() {
        val parent = tx("e", TransactionType.EXPENSE, 100L)
        val ref = tx("r", TransactionType.REFUND, 60L, parent = "e").copy(status = TransactionStatus.VOIDED)
        assertNotNull(VoidPolicy.unvoidBlockReason(ref, parent, 0L, false, false))
        assertNotNull(VoidPolicy.unvoidBlockReason(ref, parent, 0L, true, true))
        assertNotNull(VoidPolicy.unvoidBlockReason(ref, parent, 50L, false, true))                 // 50+60 > 100
        assertNotNull(VoidPolicy.unvoidBlockReason(ref, parent.copy(status = TransactionStatus.VOIDED), 0L, false, true))
        assertNull(VoidPolicy.unvoidBlockReason(ref, parent, 40L, false, true))
    }

    @Test fun voidedTransactionsAreExcludedFromForecastAverageAndNetWorth() {
        val w = world(tx("op", TransactionType.OPENING_BALANCE, 1_000_000L, cat = null), tx("e", TransactionType.EXPENSE, 900_000L))
        void(w, "e")
        val pos = FinancialEngine.computeFinancialPosition(listOf(acc("a")), emptyList(), w.ledger)
        assertEquals(1_000_000L, pos.netWorth)
        val f = PlanningEngine.computeCashFlowForecast(listOf(acc("a")), w.txs, w.ledger, emptyList(), emptyList(), emptyList(), 30, true, 0L, t0 + DAY)
        assertEquals(0L, f.totalProjectedOutflow)
    }
}
