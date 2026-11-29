package com.finora.finance.domain.engine

import com.finora.finance.data.local.*
import com.finora.finance.domain.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Pure deterministic planning calculators for FINORA v1.1 (M16-M21) using integer Long Rupiah.
 */
object PlanningEngine {
    private val JAKARTA = ZoneId.of("Asia/Jakarta")
    private val DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(JAKARTA)
    private val MONTH_FMT = DateTimeFormatter.ofPattern("yyyy-MM").withZone(JAKARTA)
    private const val DAY_MS = 24L * 3600L * 1000L

    fun jakartaDayKey(millis: Long): String = DAY_FMT.format(Instant.ofEpochMilli(millis))
    fun jakartaMonthKey(millis: Long): String = MONTH_FMT.format(Instant.ofEpochMilli(millis))

    fun computeSubscriptionCycleKey(dueMillis: Long, cycle: SubscriptionCycle): String = when (cycle) {
        SubscriptionCycle.MONTHLY, SubscriptionCycle.QUARTERLY -> jakartaMonthKey(dueMillis)
        SubscriptionCycle.YEARLY -> jakartaDayKey(dueMillis).take(4)
        SubscriptionCycle.WEEKLY, SubscriptionCycle.CUSTOM -> jakartaDayKey(dueMillis)
    }

    fun computeNextDueMillis(currentDueMillis: Long, cycle: SubscriptionCycle, customDays: Int? = null): Long {
        val zdt = Instant.ofEpochMilli(currentDueMillis).atZone(JAKARTA)
        return when (cycle) {
            SubscriptionCycle.WEEKLY -> zdt.plusWeeks(1).toInstant().toEpochMilli()
            SubscriptionCycle.MONTHLY -> zdt.plusMonths(1).toInstant().toEpochMilli()
            SubscriptionCycle.QUARTERLY -> zdt.plusMonths(3).toInstant().toEpochMilli()
            SubscriptionCycle.YEARLY -> zdt.plusYears(1).toInstant().toEpochMilli()
            SubscriptionCycle.CUSTOM -> currentDueMillis + (customDays ?: 30).coerceAtLeast(1) * DAY_MS
        }
    }

    fun normalizeMonthlyCostIdr(sub: SubscriptionBillEntity): Long {
        if (!sub.isActive) return 0L
        return when (sub.cycle) {
            SubscriptionCycle.WEEKLY -> (sub.amount * 52L) / 12L
            SubscriptionCycle.MONTHLY -> sub.amount
            SubscriptionCycle.QUARTERLY -> sub.amount / 3L
            SubscriptionCycle.YEARLY -> sub.amount / 12L
            SubscriptionCycle.CUSTOM -> (sub.amount * 30L) / (sub.customIntervalDays ?: 30).coerceAtLeast(1)
        }
    }

    fun computeSubscriptionSummary(
        subscriptions: List<SubscriptionBillEntity>,
        nowMillis: Long = System.currentTimeMillis()
    ): SubscriptionSummary {
        var active = 0
        var monthly = 0L
        var dueSoon = 0
        var overdue = 0
        var unpaid = 0L
        for (s in subscriptions) {
            if (!s.isActive) continue
            active++
            monthly += normalizeMonthlyCostIdr(s)
            val ck = computeSubscriptionCycleKey(s.nextDueMillis, s.cycle)
            if (s.lastPaidCycleKey != ck) {
                unpaid += s.amount
                if (s.nextDueMillis < nowMillis) overdue++
                else if (s.nextDueMillis <= nowMillis + s.reminderDaysBefore.coerceAtLeast(1) * DAY_MS) dueSoon++
            }
        }
        return SubscriptionSummary(
            activeCount = active,
            monthlyNormalizedTotal = monthly,
            annualNormalizedTotal = monthly * 12L,
            dueSoonCount = dueSoon,
            overdueCount = overdue,
            unpaidCycleTotal = unpaid
        )
    }

    fun computeEmergencyFundStatus(
        config: EmergencyFundConfigEntity,
        transactions: List<TransactionEntity>,
        savingsGoals: List<SavingsGoalEntity>,
        nowMillis: Long = System.currentTimeMillis()
    ): EmergencyFundStatus {
        val essentialSet = config.essentialCategoryIdsCsv
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val ninetyDaysAgo = nowMillis - 90L * DAY_MS
        val monthTotals = mutableMapOf<String, Long>()
        for (tx in transactions) {
            if (!FinancialEngine.isActive(tx)) continue
            if (tx.dateMillis < ninetyDaysAgo || tx.dateMillis > nowMillis) continue
            if (tx.type != TransactionType.EXPENSE && tx.type != TransactionType.REFUND) continue
            if (essentialSet.isNotEmpty() && tx.categoryId !in essentialSet) continue
            val mk = jakartaMonthKey(tx.dateMillis)
            val delta = if (tx.type == TransactionType.REFUND) -tx.amount else tx.amount
            monthTotals[mk] = (monthTotals[mk] ?: 0L) + delta
        }

        val activeTotals = monthTotals.values.filter { it > 0L }
        val monthlyEssential = if (activeTotals.isNotEmpty()) activeTotals.sum() / activeTotals.size else 0L
        val targetMonths = config.targetMonths.coerceIn(1, 36)
        val targetFund = monthlyEssential * targetMonths

        val currentFund = if (config.linkedGoalId != null) {
            savingsGoals.firstOrNull { it.id == config.linkedGoalId }?.currentAmount?.coerceAtLeast(0L) ?: 0L
        } else {
            savingsGoals.filter { it.category == "EMERGENCY" }.sumOf { it.currentAmount.coerceAtLeast(0L) }
        }

        val deficit = (targetFund - currentFund).coerceAtLeast(0L)
        val progressBps = if (targetFund > 0L) ((currentFund * 10_000L) / targetFund).coerceAtMost(10_000L) else 0L
        val suggested = config.monthlyTargetContribution?.takeIf { it > 0L }
            ?: if (deficit > 0L) (deficit + 11L) / 12L else 0L
        val etaMonths = when {
            deficit == 0L -> 0
            suggested > 0L -> ((deficit + suggested - 1L) / suggested).toInt()
            else -> null
        }

        return EmergencyFundStatus(
            targetMonths = targetMonths,
            monthlyEssentialExpense = monthlyEssential,
            targetFundAmount = targetFund,
            currentFundAmount = currentFund,
            deficitAmount = deficit,
            progressBps = progressBps,
            suggestedMonthlyContribution = suggested,
            estimatedMonthsToTarget = etaMonths,
            hasSufficientExpenseData = activeTotals.isNotEmpty() && monthlyEssential > 0L
        )
    }

    fun computeCashFlowForecast(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        ledgerEntries: List<LedgerEntryEntity>,
        subscriptions: List<SubscriptionBillEntity>,
        recurring: List<RecurringTransactionEntity>,
        debts: List<DebtEntity>,
        horizonDays: Int = 30,
        includeEstimatedVariable: Boolean = true,
        lowBalanceThreshold: Long = 500_000L,
        nowMillis: Long = System.currentTimeMillis()
    ): CashFlowForecastResult {
        val days = horizonDays.coerceIn(1, 365)
        val pos = FinancialEngine.computeFinancialPosition(accounts, debts, ledgerEntries)
        var running = pos.totalAvailableCash
        var minBal = running

        val estDailyExp = if (includeEstimatedVariable) {
            val thirtyDaysAgo = nowMillis - 30L * DAY_MS
            var total = 0L
            for (tx in transactions) {
                if (!FinancialEngine.isActive(tx)) continue
                if (tx.dateMillis < thirtyDaysAgo || tx.dateMillis > nowMillis) continue
                if (tx.subscriptionBillId != null || tx.recurringId != null) continue
                when (tx.type) {
                    TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> total += tx.amount
                    TransactionType.REFUND -> total -= tx.amount
                    else -> Unit
                }
            }
            (total / 30L).coerceAtLeast(0L)
        } else 0L

        val endMillis = nowMillis + days * DAY_MS
        val inByDay = mutableMapOf<String, Long>()
        val outByDay = mutableMapOf<String, Long>()

        for (sub in subscriptions) {
            if (!sub.isActive) continue
            var cursor = sub.nextDueMillis
            var guard = 0
            while (cursor <= endMillis && guard < 60) {
                guard++
                if (cursor >= nowMillis) {
                    val ck = computeSubscriptionCycleKey(cursor, sub.cycle)
                    if (sub.lastPaidCycleKey != ck) {
                        val dk = jakartaDayKey(cursor)
                        outByDay[dk] = (outByDay[dk] ?: 0L) + sub.amount
                    }
                }
                cursor = computeNextDueMillis(cursor, sub.cycle, sub.customIntervalDays)
            }
        }

        // Exclude internal transfers from cash flow inflow/outflow
        for (rec in recurring) {
            if (!rec.isActive || rec.type == TransactionType.TRANSFER || rec.type == TransactionType.SAVINGS_TRANSFER) continue
            if (rec.nextRunMillis in nowMillis..endMillis) {
                val dk = jakartaDayKey(rec.nextRunMillis)
                if (rec.type == TransactionType.INCOME) inByDay[dk] = (inByDay[dk] ?: 0L) + rec.amount
                else if (rec.type == TransactionType.EXPENSE) outByDay[dk] = (outByDay[dk] ?: 0L) + rec.amount
            }
        }

        val points = mutableListOf<CashFlowForecastPoint>()
        var totalIn = 0L
        var totalOut = 0L
        var deficitDays = 0

        for (i in 1..days) {
            val dayMillis = nowMillis + i * DAY_MS
            val dk = jakartaDayKey(dayMillis)
            val schedIn = inByDay[dk] ?: 0L
            val schedOut = outByDay[dk] ?: 0L
            running = running + schedIn - schedOut - estDailyExp
            totalIn += schedIn
            totalOut += schedOut + estDailyExp
            if (running < minBal) minBal = running
            val warn = running < 0L || running < lowBalanceThreshold
            if (running < 0L) deficitDays++
            points += CashFlowForecastPoint(i, dk, running, schedIn, schedOut, estDailyExp, warn)
        }

        return CashFlowForecastResult(
            startingCashBalance = pos.totalAvailableCash,
            endingProjectedBalance = running,
            minimumProjectedBalance = minBal,
            totalProjectedInflow = totalIn,
            totalProjectedOutflow = totalOut,
            deficitDayCount = deficitDays,
            points = points
        )
    }

    fun simulateDebtPayoffPlan(
        debts: List<DebtEntity>,
        strategy: DebtPayoffStrategy,
        extraMonthlyPayment: Long = 0L
    ): DebtPayoffPlanResult {
        val active = debts
            .filter { it.direction == DebtDirection.BORROWED && !it.isSettled }
            .mapNotNull { d ->
                val rem = (d.principalAmount - d.paidPrincipalAmount).coerceAtLeast(0L)
                if (rem <= 0L) null
                else {
                    val minPay = d.minimumMonthlyPayment?.takeIf { it > 0L }
                        ?: ((rem + 5L) / 6L).coerceAtLeast(50_000L)
                    Triple(d, rem, minPay.coerceAtMost(rem))
                }
            }

        if (active.isEmpty()) {
            return DebtPayoffPlanResult(strategy, 0, 0L, 0L, 0, 0L, 0, 0L, 0L, 0, emptyList())
        }

        fun runSim(extra: Long): Pair<Pair<Int, Long>, List<DebtPayoffOrderItem>> {
            val ordered = when (strategy) {
                DebtPayoffStrategy.SNOWBALL -> active.sortedWith(compareBy({ it.second }, { -it.first.annualInterestRateBps }))
                DebtPayoffStrategy.AVALANCHE -> active.sortedWith(compareBy({ -it.first.annualInterestRateBps }, { it.second }))
                DebtPayoffStrategy.CUSTOM -> active.sortedBy { it.first.payoffPriorityOrder }
            }
            val rem = LongArray(ordered.size) { ordered[it].second }
            val interestAcc = LongArray(ordered.size)
            val paidMonth = IntArray(ordered.size)
            var month = 0
            var totalInt = 0L
            while (rem.any { it > 0L } && month < 360) {
                month++
                var rolled = extra.coerceAtLeast(0L)
                for (i in ordered.indices) {
                    val d = ordered[i].first
                    val minPay = ordered[i].third
                    if (rem[i] <= 0L) {
                        rolled += minPay
                        continue
                    }
                    val mInt = if (d.annualInterestRateBps > 0L) (rem[i] * d.annualInterestRateBps) / (12L * 10_000L) else 0L
                    interestAcc[i] += mInt
                    totalInt += mInt
                    val due = rem[i] + mInt
                    val pay = minPay.coerceAtMost(due)
                    rem[i] = due - pay
                    if (rem[i] == 0L && paidMonth[i] == 0) {
                        paidMonth[i] = month
                        rolled += (minPay - pay).coerceAtLeast(0L)
                    }
                }
                for (i in ordered.indices) {
                    if (rolled <= 0L) break
                    if (rem[i] <= 0L) continue
                    val ex = rolled.coerceAtMost(rem[i])
                    rem[i] -= ex
                    rolled -= ex
                    if (rem[i] == 0L && paidMonth[i] == 0) paidMonth[i] = month
                }
            }
            val items = ordered.mapIndexed { i, t ->
                DebtPayoffOrderItem(
                    debtId = t.first.id,
                    counterpartyName = t.first.counterpartyName,
                    startingBalance = t.second,
                    annualInterestRateBps = t.first.annualInterestRateBps,
                    minimumMonthlyPayment = t.third,
                    payoffMonthIndex = if (paidMonth[i] == 0) month else paidMonth[i],
                    totalInterestPaid = interestAcc[i]
                )
            }
            return (month to totalInt) to items
        }

        val (baseStats, _) = runSim(0L)
        val (simStats, simItems) = runSim(extraMonthlyPayment)
        val totalPrincipal = active.sumOf { it.second }
        val minBudget = active.sumOf { it.third } + extraMonthlyPayment.coerceAtLeast(0L)

        return DebtPayoffPlanResult(
            strategy = strategy,
            activeDebtCount = active.size,
            totalStartingPrincipal = totalPrincipal,
            monthlyBudgetUsed = minBudget,
            monthsToDebtFree = simStats.first,
            totalInterestPaid = simStats.second,
            baselineMonthsMinimumOnly = baseStats.first,
            baselineInterestMinimumOnly = baseStats.second,
            interestSaved = (baseStats.second - simStats.second).coerceAtLeast(0L),
            monthsSaved = (baseStats.first - simStats.first).coerceAtLeast(0),
            payoffOrder = simItems
        )
    }
}
