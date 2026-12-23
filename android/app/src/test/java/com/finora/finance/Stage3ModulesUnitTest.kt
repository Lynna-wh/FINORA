package com.finora.finance

import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import org.junit.Assert.*
import org.junit.Test

/**
 * Stage 3 module logic tests (M07, M14, M17, M19, M20, M21).
 * Pure domain verification without Android framework dependencies.
 */
class Stage3ModulesUnitTest {

    private val now = 1_732_800_000_000L
    private val day = 86_400_000L

    private fun account(id: String, balance: Long) = AccountEntity(
        id = id,
        name = "Akun $id",
        type = AccountType.BANK,
        openingBalance = balance,
        cachedBalance = balance,
        createdAt = now,
        updatedAt = now
    )

    private fun debt(
        id: String,
        name: String,
        principal: Long,
        paid: Long,
        rateBps: Long,
        minPay: Long?,
        priority: Int = 1
    ) = DebtEntity(
        id = id,
        direction = DebtDirection.BORROWED,
        counterpartyName = name,
        principalAmount = principal,
        paidPrincipalAmount = paid,
        interestPaidOrReceived = 0L,
        annualInterestRateBps = rateBps,
        minimumMonthlyPayment = minPay,
        payoffPriorityOrder = priority,
        accountId = "bca",
        createdAt = now,
        updatedAt = now
    )

    @Test
    fun m21_debtPayoffAvalancheTargetsHighestInterestFirst() {
        val debts = listOf(
            debt("d1", "Kartu Kredit", 2_000_000L, 0L, 3_600L, 200_000L, 1),
            debt("d2", "Pinjaman Kecil", 1_000_000L, 0L, 600L, 100_000L, 2)
        )
        val plan = PlanningEngine.simulateDebtPayoffPlan(debts, DebtPayoffStrategy.AVALANCHE, 1_000_000L)
        assertEquals(2, plan.activeDebtCount)
        assertEquals(3_000_000L, plan.totalStartingPrincipal)
        assertEquals(2, plan.payoffOrder.size)
        // Highest rate debt paid off first under avalanche
        assertEquals("d1", plan.payoffOrder.first().debtId)
        assertTrue(plan.monthsToDebtFree > 0)
        assertTrue(plan.interestSaved >= 0L)
        assertTrue(plan.monthsSaved >= 0)
    }

    @Test
    fun m21_debtPayoffSnowballTargetsSmallestBalanceFirst() {
        val debts = listOf(
            debt("d1", "Kartu Kredit", 2_000_000L, 0L, 3_600L, 200_000L, 1),
            debt("d2", "Pinjaman Kecil", 1_000_000L, 0L, 600L, 100_000L, 2)
        )
        val plan = PlanningEngine.simulateDebtPayoffPlan(debts, DebtPayoffStrategy.SNOWBALL, 1_000_000L)
        assertEquals("d2", plan.payoffOrder.first().debtId)
    }

    @Test
    fun m21_settledDebtsAreExcludedFromPlan() {
        val settled = debt("d3", "Lunas", 500_000L, 500_000L, 0L, null).copy(isSettled = true)
        val plan = PlanningEngine.simulateDebtPayoffPlan(listOf(settled), DebtPayoffStrategy.AVALANCHE, 0L)
        assertEquals(0, plan.activeDebtCount)
        assertTrue(plan.payoffOrder.isEmpty())
    }

    @Test
    fun m19_forecastCoversRequestedHorizonDaysAndTracksPoints() {
        val acc = account("bca", 5_000_000L)
        val ledger = listOf(
            LedgerEntryEntity(
                id = "le1", transactionId = "t0", postingKey = "pk-le1",
                side = LedgerSide.DEBIT, kind = LedgerAccountKind.ASSET_CASH,
                accountId = acc.id, amount = 5_000_000L, dateMillis = now - day,
                createdAt = now
            )
        )
        val subs = listOf(
            SubscriptionBillEntity(
                id = "s1", name = "Internet", kind = SubscriptionKind.UTILITY,
                amount = 300_000L, cycle = SubscriptionCycle.MONTHLY, accountId = acc.id,
                nextDueMillis = now + 5 * day, createdAt = now, updatedAt = now
            )
        )
        val result = PlanningEngine.computeCashFlowForecast(
            accounts = listOf(acc),
            transactions = emptyList(),
            ledgerEntries = ledger,
            subscriptions = subs,
            recurring = emptyList(),
            debts = emptyList(),
            horizonDays = 90,
            nowMillis = now
        )
        assertEquals(90, result.points.size)
        assertEquals(90, result.points.last().dayIndex)
        assertTrue(result.totalProjectedOutflow >= 300_000L)
        assertTrue(result.minimumProjectedBalance <= result.endingProjectedBalance + 3_000_000L)
    }

    @Test
    fun m19_forecastWithZeroAccountsStillReturnsPoints() {
        val result = PlanningEngine.computeCashFlowForecast(
            accounts = emptyList(),
            transactions = emptyList(),
            ledgerEntries = emptyList(),
            subscriptions = emptyList(),
            recurring = emptyList(),
            debts = emptyList(),
            horizonDays = 30,
            nowMillis = now
        )
        assertEquals(30, result.points.size)
        assertEquals(0L, result.startingCashBalance)
    }

    @Test
    fun m20_netWorthHistorySeriesAlwaysIncludesLiveCurrentPoint() {
        val snapshot = NetWorthSnapshotEntity(
            id = "nw-2026-01", periodKey = "2025-01", timestamp = now - 30 * day,
            totalCash = 1_000_000L, totalReceivables = 0L,
            totalAssets = 1_000_000L, totalLiabilities = 400_000L, netWorth = 600_000L
        )
        val position = FinancialPosition(
            totalAvailableCash = 2_000_000L, totalOwnedBalances = 2_000_000L,
            totalReceivables = 0L, totalAssets = 2_000_000L,
            totalLiabilities = 500_000L, netWorth = 1_500_000L
        )
        val series = PlanningEngine.buildNetWorthHistorySeries(listOf(snapshot), position, now)
        val current = series.firstOrNull { it.kind == "CURRENT" }
        assertNotNull(current)
        assertEquals(1_500_000L, current!!.netWorth)
        assertEquals(1_500_000L, position.totalAssets - position.totalLiabilities)
        assertTrue(series.any { it.periodKey == "2025-01" && it.netWorth == 600_000L })
    }

    @Test
    fun m14_globalSearchFindsAcrossModules() {
        val txs = listOf(
            TransactionEntity(
                id = "t1", type = TransactionType.EXPENSE, status = TransactionStatus.POSTED,
                amount = 50_000L, accountId = "bca", description = "Makan siang warteg",
                dateMillis = now, postingKey = "pk1", createdAt = now, updatedAt = now
            )
        )
        val accounts = listOf(account("bca", 100_000L))
        val categories = listOf(CategoryEntity("c1", "Makanan", CategoryKind.EXPENSE, null, "Restaurant", "#fff", true, false, now))
        val goals = listOf(SavingsGoalEntity("g1", "Dana Makan Darurat", "EMERGENCY", 1_000_000L, 0L, createdAt = now, updatedAt = now))
        val res = PlanningEngine.globalSearchAllModules("makan", txs, accounts, categories, emptyList(), goals, emptyList(), emptyList())
        assertEquals(listOf("t1"), res.transactionIds)
        assertEquals(listOf("c1"), res.categoryIds)
        assertEquals(listOf("g1"), res.savingsGoalIds)
        assertEquals(3, res.totalMatches)
    }

    @Test
    fun m14_globalSearchEmptyQueryReturnsNothing() {
        val res = PlanningEngine.globalSearchAllModules("   ", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals(0, res.totalMatches)
    }

    @Test
    fun m17_calendarAggregatesSourcesWithinRange() {
        val txs = listOf(
            TransactionEntity(
                id = "t1", type = TransactionType.EXPENSE, status = TransactionStatus.POSTED,
                amount = 50_000L, accountId = "bca", description = "Belanja",
                dateMillis = now, postingKey = "pk1", createdAt = now, updatedAt = now
            )
        )
        val subs = listOf(
            SubscriptionBillEntity(
                id = "s1", name = "Internet", kind = SubscriptionKind.UTILITY,
                amount = 300_000L, cycle = SubscriptionCycle.MONTHLY, accountId = "bca",
                nextDueMillis = now, createdAt = now, updatedAt = now
            )
        )
        val reminders = listOf(
            ReminderEntity("r1", "Bayar Listrik", "TAGIHAN", now, 250_000L, createdAt = now)
        )
        val events = PlanningEngine.buildFinancialCalendarEvents(
            transactions = txs,
            subscriptions = subs,
            recurring = emptyList(),
            debts = emptyList(),
            reminders = reminders,
            customEvents = emptyList(),
            startMillis = now - day,
            endMillis = now + day
        )
        assertTrue(events.any { it.source == CalendarEventSource.TRANSACTION })
        assertTrue(events.any { it.source == CalendarEventSource.SUBSCRIPTION })
        assertTrue(events.any { it.source == CalendarEventSource.REMINDER })
        // No duplicate event ids
        assertEquals(events.size, events.map { it.id }.toSet().size)
    }

    @Test
    fun m18_emergencyFundConfigClampsTargetMonths() {
        val cfg = EmergencyFundConfigEntity(targetMonths = 6, updatedAt = now)
        val txs = listOf(
            TransactionEntity(
                id = "e1", type = TransactionType.EXPENSE, status = TransactionStatus.POSTED,
                amount = 3_000_000L, accountId = "bca", categoryId = "cat-exp-food",
                description = "Makan", dateMillis = now - 5 * day, postingKey = "pk-ef1",
                createdAt = now, updatedAt = now
            )
        )
        val status = PlanningEngine.computeEmergencyFundStatus(cfg, txs, emptyList(), now)
        assertEquals(6, status.targetMonths)
        assertEquals(3_000_000L, status.monthlyEssentialExpense)
        assertEquals(18_000_000L, status.targetFundAmount)
        assertEquals(18_000_000L, status.deficitAmount)
        assertEquals(0L, status.currentFundAmount)
    }

    @Test
    fun financialPositionUsesAssetsMinusLiabilities() {
        val pos = FinancialEngine.computeFinancialPosition(
            accounts = listOf(account("bca", 1_500_000L)),
            debts = emptyList(),
            entries = emptyList()
        )
        assertEquals(pos.totalAssets - pos.totalLiabilities, pos.netWorth)
    }
}
