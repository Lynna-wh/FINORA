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

    fun jakartaZone(): ZoneId = JAKARTA
    fun jakartaDayKey(millis: Long): String = DAY_FMT.format(Instant.ofEpochMilli(millis))
    fun jakartaMonthKey(millis: Long): String = MONTH_FMT.format(Instant.ofEpochMilli(millis))

    fun computeSubscriptionCycleKey(dueMillis: Long, cycle: SubscriptionCycle): String = when (cycle) {
        SubscriptionCycle.MONTHLY, SubscriptionCycle.QUARTERLY -> jakartaMonthKey(dueMillis)
        SubscriptionCycle.YEARLY -> jakartaDayKey(dueMillis).take(4)
        SubscriptionCycle.WEEKLY, SubscriptionCycle.CUSTOM -> jakartaDayKey(dueMillis)
    }

    /**
     * Next billing-cycle due date. Delegates to the single canonical calendar calculation
     * [computeNextRecurringMillis] so subscriptions and recurring transactions can never disagree.
     * [anchorDay] is the persisted intended day-of-month (Jan 31 -> Feb 28/29 -> Mar 31 ...).
     */
    fun computeNextDueMillis(
        currentDueMillis: Long,
        cycle: SubscriptionCycle,
        customDays: Int? = null,
        anchorDay: Int? = null
    ): Long {
        val freq = when (cycle) {
            SubscriptionCycle.WEEKLY -> RecurrenceFrequency.WEEKLY
            SubscriptionCycle.MONTHLY -> RecurrenceFrequency.MONTHLY
            SubscriptionCycle.QUARTERLY -> RecurrenceFrequency.QUARTERLY
            SubscriptionCycle.YEARLY -> RecurrenceFrequency.YEARLY
            SubscriptionCycle.CUSTOM -> RecurrenceFrequency.CUSTOM
        }
        return computeNextRecurringMillis(currentDueMillis, freq, customDays, anchorDay?.takeIf { it in 1..31 })
    }

    // ---- Persistent anchor day (Room v4) --------------------------------------------------------

    /** Asia/Jakarta day-of-month of [millis]. */
    fun jakartaDayOfMonth(millis: Long): Int = Instant.ofEpochMilli(millis).atZone(JAKARTA).dayOfMonth

    private fun isLastDayOfJakartaMonth(millis: Long): Boolean {
        val d = Instant.ofEpochMilli(millis).atZone(JAKARTA).toLocalDate()
        return d.dayOfMonth == d.lengthOfMonth()
    }

    /**
     * Deterministic fallback for legacy rows (identical to RecurrenceMigrationSql):
     * day of [nextMillis]; if [nextMillis] is the last day of its month (it may have been clamped) and the
     * createdAt day is larger, the createdAt day. The original intent cannot be recovered with certainty.
     */
    fun legacyAnchorDay(nextMillis: Long, createdAtMillis: Long): Int {
        val nextDay = jakartaDayOfMonth(nextMillis)
        val createdDay = jakartaDayOfMonth(createdAtMillis)
        return if (isLastDayOfJakartaMonth(nextMillis) && createdDay > nextDay) createdDay else nextDay
    }

    /** Stored anchor when valid (1..31), otherwise [legacyAnchorDay]. */
    fun resolveAnchorDay(stored: Int, nextMillis: Long, createdAtMillis: Long): Int =
        if (stored in 1..31) stored else legacyAnchorDay(nextMillis, createdAtMillis)

    fun subscriptionAnchorDay(sub: SubscriptionBillEntity): Int =
        resolveAnchorDay(sub.anchorDay, sub.nextDueMillis, sub.createdAt)

    // ---- Snooze / cycle identity ----------------------------------------------------------------

    /**
     * Cycle identity of a subscription = key of [SubscriptionBillEntity.nextDueMillis] (the ORIGINAL due date).
     * Snoozing never alters it.
     */
    fun subscriptionCycleKey(sub: SubscriptionBillEntity): String =
        computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle)

    /** When the user should be reminded / is expected to pay: the snooze target if later than the due date. */
    fun effectiveDueMillis(sub: SubscriptionBillEntity): Long =
        sub.snoozedUntilMillis?.takeIf { it > sub.nextDueMillis } ?: sub.nextDueMillis

    /** Pure snooze: moves only [SubscriptionBillEntity.snoozedUntilMillis]; nextDueMillis/anchor/cycle stay put. */
    fun snoozeSubscription(sub: SubscriptionBillEntity, deltaMillis: Long, nowMillis: Long): SubscriptionBillEntity =
        sub.copy(snoozedUntilMillis = FinancialEngine.safeAdd(effectiveDueMillis(sub), deltaMillis), updatedAt = nowMillis)

    /**
     * Inverse of [computeNextDueMillis] for payment reversal: the due date that [computeNextDueMillis] maps to
     * [currentDueMillis]. Returns null when no exact preimage exists (never guesses).
     */
    fun previousDueMillis(currentDueMillis: Long, cycle: SubscriptionCycle, customDays: Int?, anchorDay: Int?): Long? {
        val zdt = Instant.ofEpochMilli(currentDueMillis).atZone(JAKARTA)
        val anchor = anchorDay?.takeIf { it in 1..31 }
        fun clamp(t: java.time.ZonedDateTime): Long {
            if (anchor == null) return t.toInstant().toEpochMilli()
            return t.withDayOfMonth(anchor.coerceIn(1, t.toLocalDate().lengthOfMonth())).toInstant().toEpochMilli()
        }
        val prev = when (cycle) {
            SubscriptionCycle.WEEKLY -> zdt.minusWeeks(1).toInstant().toEpochMilli()
            SubscriptionCycle.MONTHLY -> clamp(zdt.minusMonths(1))
            SubscriptionCycle.QUARTERLY -> clamp(zdt.minusMonths(3))
            SubscriptionCycle.YEARLY -> clamp(zdt.minusYears(1))
            SubscriptionCycle.CUSTOM -> currentDueMillis - (customDays ?: 30).coerceAtLeast(1) * DAY_MS
        }
        return prev.takeIf { computeNextDueMillis(it, cycle, customDays, anchorDay) == currentDueMillis }
    }

    /** Pure payment advance: next cycle from the ORIGINAL due date + anchor; clears any snooze. */
    fun advanceSubscriptionAfterPayment(sub: SubscriptionBillEntity, cycleKey: String, nowMillis: Long): SubscriptionBillEntity =
        sub.copy(
            lastPaidCycleKey = cycleKey,
            nextDueMillis = computeNextDueMillis(sub.nextDueMillis, sub.cycle, sub.customIntervalDays, subscriptionAnchorDay(sub)),
            anchorDay = subscriptionAnchorDay(sub),
            snoozedUntilMillis = null,
            updatedAt = nowMillis
        )

    /**
     * Month-end recurrence policy (Asia/Jakarta):
     * Monthly/Quarterly/Yearly schedules advance calendar units via ZonedDateTime and clamp to the
     * target month's last day when the anchor day exceeds that month's length (e.g. Jan 31 -> Feb 28/29).
     * When [anchorDayOfMonth] is preserved across cycles, subsequent months with enough days restore it.
     */
    fun computeNextRecurringMillis(
        currentMillis: Long,
        frequency: RecurrenceFrequency,
        customDays: Int? = null,
        anchorDayOfMonth: Int? = null
    ): Long {
        val zdt = Instant.ofEpochMilli(currentMillis).atZone(JAKARTA)
        fun clampAnchor(target: java.time.ZonedDateTime): Long {
            if (anchorDayOfMonth == null) return target.toInstant().toEpochMilli()
            val maxDay = target.toLocalDate().lengthOfMonth()
            return target.withDayOfMonth(anchorDayOfMonth.coerceIn(1, maxDay)).toInstant().toEpochMilli()
        }
        return when (frequency) {
            RecurrenceFrequency.DAILY -> zdt.plusDays(1).toInstant().toEpochMilli()
            RecurrenceFrequency.WEEKLY -> zdt.plusWeeks(1).toInstant().toEpochMilli()
            RecurrenceFrequency.MONTHLY -> clampAnchor(zdt.plusMonths(1))
            RecurrenceFrequency.QUARTERLY -> clampAnchor(zdt.plusMonths(3))
            RecurrenceFrequency.YEARLY -> clampAnchor(zdt.plusYears(1))
            RecurrenceFrequency.CUSTOM -> currentMillis + (customDays ?: 30).coerceAtLeast(1) * DAY_MS
        }
    }

    /**
     * Anchor day-of-month used by the recurring executor, forecast and calendar so they never disagree.
     * Uses the persisted [RecurringTransactionEntity.anchorDay]; legacy rows fall back deterministically.
     * It is NEVER inferred from the last execution date.
     */
    fun recurringAnchorDay(rec: RecurringTransactionEntity): Int =
        resolveAnchorDay(rec.anchorDay, rec.nextRunMillis, rec.createdAt)

    /**
     * Every not-yet-executed run of [rec] inside [fromMillis]..[toMillis]. Runs whose period key was
     * already executed (lastRunPeriodKey) are skipped so a forecast never double-counts a posted run.
     */
    fun recurringOccurrencesBetween(
        rec: RecurringTransactionEntity,
        fromMillis: Long,
        toMillis: Long,
        maxOccurrences: Int = 400
    ): List<Long> {
        val anchor = recurringAnchorDay(rec)
        val out = mutableListOf<Long>()
        var cursor = rec.nextRunMillis
        var guard = 0
        while (cursor <= toMillis && guard < maxOccurrences) {
            guard++
            if (cursor >= fromMillis &&
                computeRecurringPeriodKey(cursor, rec.frequency) != rec.lastRunPeriodKey
            ) out += cursor
            val next = computeNextRecurringMillis(cursor, rec.frequency, rec.customIntervalDays, anchor)
            if (next <= cursor) break
            cursor = next
        }
        return out
    }

    fun computeRecurringPeriodKey(millis: Long, frequency: RecurrenceFrequency): String = when (frequency) {
        RecurrenceFrequency.DAILY, RecurrenceFrequency.WEEKLY, RecurrenceFrequency.CUSTOM -> jakartaDayKey(millis)
        RecurrenceFrequency.MONTHLY, RecurrenceFrequency.QUARTERLY -> jakartaMonthKey(millis)
        RecurrenceFrequency.YEARLY -> jakartaDayKey(millis).take(4)
    }

    fun normalizeMonthlyCostIdr(sub: SubscriptionBillEntity): Long {
        if (!sub.isActive) return 0L
        return when (sub.cycle) {
            SubscriptionCycle.WEEKLY -> FinancialEngine.safeScaledDivide(sub.amount, 52L, 12L)
            SubscriptionCycle.MONTHLY -> sub.amount
            SubscriptionCycle.QUARTERLY -> sub.amount / 3L
            SubscriptionCycle.YEARLY -> sub.amount / 12L
            SubscriptionCycle.CUSTOM -> FinancialEngine.safeScaledDivide(
                sub.amount,
                30L,
                (sub.customIntervalDays ?: 30).coerceAtLeast(1).toLong()
            )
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
            monthly = FinancialEngine.safeAdd(monthly, normalizeMonthlyCostIdr(s))
            val ck = computeSubscriptionCycleKey(s.nextDueMillis, s.cycle)
            if (s.lastPaidCycleKey != ck) {
                unpaid = FinancialEngine.safeAdd(unpaid, s.amount)
                val due = effectiveDueMillis(s)
                if (due < nowMillis) overdue++
                else if (due <= nowMillis + s.reminderDaysBefore.coerceAtLeast(1) * DAY_MS) dueSoon++
            }
        }
        return SubscriptionSummary(
            activeCount = active,
            monthlyNormalizedTotal = monthly,
            annualNormalizedTotal = FinancialEngine.safeMul(monthly, 12L),
            dueSoonCount = dueSoon,
            overdueCount = overdue,
            unpaidCycleTotal = unpaid
        )
    }

    /**
     * Transaction types a recurring schedule may generate. Types that require a linked debt,
     * savings goal, parent transaction or reconciliation context cannot be produced by a bare
     * schedule without creating an orphaned cash movement.
     */
    val RECURRING_SUPPORTED_TYPES: Set<TransactionType> = setOf(
        TransactionType.INCOME,
        TransactionType.EXPENSE,
        TransactionType.TRANSFER,
        TransactionType.SAVINGS_TRANSFER
    )

    /** Parses the stored CSV of essential category IDs (exact tokens, trimmed, empty tokens dropped). */
    fun parseEssentialCategoryIds(csv: String): Set<String> =
        csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /**
     * Single rule shared by the engine and the UI: an empty list means "all expense categories are
     * essential"; otherwise the category ID must match a token exactly (no substring matching).
     */
    fun isCategoryEssential(csv: String, categoryId: String): Boolean {
        val ids = parseEssentialCategoryIds(csv)
        return ids.isEmpty() || categoryId in ids
    }

    /** Canonical CSV: trimmed tokens, no empties, no duplicates, original order preserved. */
    fun normalizeEssentialCategoryCsv(csv: String): String =
        csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

    fun computeEmergencyFundStatus(
        config: EmergencyFundConfigEntity,
        transactions: List<TransactionEntity>,
        savingsGoals: List<SavingsGoalEntity>,
        nowMillis: Long = System.currentTimeMillis()
    ): EmergencyFundStatus {
        val essentialSet = parseEssentialCategoryIds(config.essentialCategoryIdsCsv)

        val ninetyDaysAgo = nowMillis - 90L * DAY_MS
        val monthTotals = mutableMapOf<String, Long>()
        for (tx in transactions) {
            if (!FinancialEngine.isActive(tx)) continue
            if (tx.dateMillis < ninetyDaysAgo || tx.dateMillis > nowMillis) continue
            if (tx.type != TransactionType.EXPENSE && tx.type != TransactionType.REFUND) continue
            if (essentialSet.isNotEmpty() && tx.categoryId !in essentialSet) continue
            val mk = jakartaMonthKey(tx.dateMillis)
            val prev = monthTotals[mk] ?: 0L
            monthTotals[mk] = if (tx.type == TransactionType.REFUND) {
                FinancialEngine.safeSub(prev, tx.amount)
            } else {
                FinancialEngine.safeAdd(prev, tx.amount)
            }
        }

        val activeTotals = monthTotals.values.filter { it > 0L }
        val sumActive = activeTotals.fold(0L) { acc, v -> FinancialEngine.safeAdd(acc, v) }
        val monthlyEssential = if (activeTotals.isNotEmpty()) sumActive / activeTotals.size else 0L
        val targetMonths = config.targetMonths.coerceIn(1, 36)
        val targetFund = FinancialEngine.safeMul(monthlyEssential, targetMonths.toLong())

        val currentFund = if (config.linkedGoalId != null) {
            savingsGoals.firstOrNull { it.id == config.linkedGoalId }?.currentAmount?.coerceAtLeast(0L) ?: 0L
        } else {
            savingsGoals.filter { it.category == "EMERGENCY" }
                .fold(0L) { acc, g -> FinancialEngine.safeAdd(acc, g.currentAmount.coerceAtLeast(0L)) }
        }

        val deficit = FinancialEngine.safeSub(targetFund, currentFund).coerceAtLeast(0L)
        val progressBps = if (targetFund > 0L) FinancialEngine.safeBpsRatio(currentFund, targetFund).coerceAtMost(10_000L) else 0L
        val suggested = config.monthlyTargetContribution?.takeIf { it > 0L }
            ?: if (deficit > 0L) (FinancialEngine.safeAdd(deficit, 11L) / 12L) else 0L
        val etaMonths = when {
            deficit == 0L -> 0
            suggested > 0L -> ((FinancialEngine.safeAdd(deficit, suggested - 1L)) / suggested).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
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
                    TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> total = FinancialEngine.safeAdd(total, tx.amount)
                    TransactionType.REFUND -> total = FinancialEngine.safeSub(total, tx.amount)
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
            val anchor = subscriptionAnchorDay(sub)
            var cursor = sub.nextDueMillis
            var guard = 0
            var first = true
            while (cursor <= endMillis && guard < 60) {
                guard++
                // Cycle identity always comes from the ORIGINAL due date; only the first (current) cycle can be snoozed.
                val expected = if (first) effectiveDueMillis(sub) else cursor
                first = false
                if (expected in nowMillis..endMillis) {
                    val ck = computeSubscriptionCycleKey(cursor, sub.cycle)
                    if (sub.lastPaidCycleKey != ck) {
                        val dk = jakartaDayKey(expected)
                        outByDay[dk] = FinancialEngine.safeAdd(outByDay[dk] ?: 0L, sub.amount)
                    }
                }
                val next = computeNextDueMillis(cursor, sub.cycle, sub.customIntervalDays, anchor)
                if (next <= cursor) break
                cursor = next
            }
        }

        // Exclude internal transfers from cash flow inflow/outflow
        for (rec in recurring) {
            if (!rec.isActive || rec.type == TransactionType.TRANSFER || rec.type == TransactionType.SAVINGS_TRANSFER) continue
            for (run in recurringOccurrencesBetween(rec, nowMillis, endMillis)) {
                val dk = jakartaDayKey(run)
                if (rec.type == TransactionType.INCOME) inByDay[dk] = FinancialEngine.safeAdd(inByDay[dk] ?: 0L, rec.amount)
                else if (rec.type == TransactionType.EXPENSE) outByDay[dk] = FinancialEngine.safeAdd(outByDay[dk] ?: 0L, rec.amount)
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
            running = FinancialEngine.safeSub(
                FinancialEngine.safeSub(FinancialEngine.safeAdd(running, schedIn), schedOut),
                estDailyExp
            )
            totalIn = FinancialEngine.safeAdd(totalIn, schedIn)
            totalOut = FinancialEngine.safeAdd(totalOut, FinancialEngine.safeAdd(schedOut, estDailyExp))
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
                        rolled = FinancialEngine.safeAdd(rolled, minPay)
                        continue
                    }
                    val mInt = if (d.annualInterestRateBps > 0L) {
                        FinancialEngine.safeScaledDivide(rem[i], d.annualInterestRateBps, 12L * 10_000L)
                    } else 0L
                    interestAcc[i] = FinancialEngine.safeAdd(interestAcc[i], mInt)
                    totalInt = FinancialEngine.safeAdd(totalInt, mInt)
                    val due = FinancialEngine.safeAdd(rem[i], mInt)
                    val pay = minPay.coerceAtMost(due)
                    rem[i] = FinancialEngine.safeSub(due, pay)
                    if (rem[i] == 0L && paidMonth[i] == 0) {
                        paidMonth[i] = month
                        rolled = FinancialEngine.safeAdd(rolled, FinancialEngine.safeSub(minPay, pay).coerceAtLeast(0L))
                    }
                }
                for (i in ordered.indices) {
                    if (rolled <= 0L) break
                    if (rem[i] <= 0L) continue
                    val ex = rolled.coerceAtMost(rem[i])
                    rem[i] = FinancialEngine.safeSub(rem[i], ex)
                    rolled = FinancialEngine.safeSub(rolled, ex)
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
        val totalPrincipal = active.fold(0L) { acc, t -> FinancialEngine.safeAdd(acc, t.second) }
        val minBudget = FinancialEngine.safeAdd(
            active.fold(0L) { acc, t -> FinancialEngine.safeAdd(acc, t.third) },
            extraMonthlyPayment.coerceAtLeast(0L)
        )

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

    /**
     * M17 Financial Calendar: aggregates 6 event sources strictly read-only without ledger writes.
     */
    fun buildFinancialCalendarEvents(
        transactions: List<TransactionEntity>,
        subscriptions: List<SubscriptionBillEntity>,
        recurring: List<RecurringTransactionEntity>,
        debts: List<DebtEntity>,
        reminders: List<ReminderEntity>,
        customEvents: List<CalendarCustomEventEntity>,
        startMillis: Long,
        endMillis: Long
    ): List<CalendarEventItem> {
        val items = mutableListOf<CalendarEventItem>()

        for (tx in transactions) {
            if (!FinancialEngine.isActive(tx) || tx.dateMillis < startMillis || tx.dateMillis > endMillis) continue
            val isInflow = tx.type == TransactionType.INCOME ||
                tx.type == TransactionType.REFUND ||
                tx.type == TransactionType.RECEIVABLE_INTEREST_RECEIVED ||
                tx.type == TransactionType.RECEIVABLE_REPAY_PRINCIPAL ||
                tx.type == TransactionType.DEBT_BORROW
            items += CalendarEventItem(
                id = "cal-tx-${tx.id}",
                source = CalendarEventSource.TRANSACTION,
                title = tx.description,
                dateMillis = tx.dateMillis,
                dayKey = jakartaDayKey(tx.dateMillis),
                amount = tx.amount,
                isInflow = isInflow,
                isCompleted = true,
                relatedEntityId = tx.id
            )
        }

        for (sub in subscriptions) {
            val shownAt = effectiveDueMillis(sub)
            if (!sub.isActive || shownAt < startMillis || shownAt > endMillis) continue
            val ck = subscriptionCycleKey(sub)
            items += CalendarEventItem(
                id = "cal-sub-${sub.id}-$ck",
                source = CalendarEventSource.SUBSCRIPTION,
                title = sub.name,
                dateMillis = shownAt,
                dayKey = jakartaDayKey(shownAt),
                amount = sub.amount,
                isInflow = false,
                isCompleted = sub.lastPaidCycleKey == ck,
                relatedEntityId = sub.id
            )
        }

        for (rec in recurring) {
            if (!rec.isActive) continue
            val isInflow = rec.type == TransactionType.INCOME
            for (run in recurringOccurrencesBetween(rec, startMillis, endMillis)) {
                items += CalendarEventItem(
                    id = "cal-rec-${rec.id}-${jakartaDayKey(run)}",
                    source = CalendarEventSource.RECURRING,
                    title = rec.title,
                    dateMillis = run,
                    dayKey = jakartaDayKey(run),
                    amount = rec.amount,
                    isInflow = isInflow,
                    isCompleted = false,
                    relatedEntityId = rec.id
                )
            }
        }

        for (d in debts) {
            val due = d.dueDateMillis ?: continue
            if (d.isSettled || due < startMillis || due > endMillis) continue
            val rem = (d.principalAmount - d.paidPrincipalAmount).coerceAtLeast(0L)
            items += CalendarEventItem(
                id = "cal-debt-${d.id}",
                source = CalendarEventSource.DEBT_DUE,
                title = if (d.direction == DebtDirection.BORROWED) "Jatuh tempo utang: ${d.counterpartyName}"
                else "Jatuh tempo piutang: ${d.counterpartyName}",
                dateMillis = due,
                dayKey = jakartaDayKey(due),
                amount = rem,
                isInflow = d.direction == DebtDirection.LENT,
                isCompleted = false,
                relatedEntityId = d.id
            )
        }

        for (rem in reminders) {
            if (!rem.isEnabled || rem.dueDateMillis < startMillis || rem.dueDateMillis > endMillis) continue
            items += CalendarEventItem(
                id = "cal-rem-${rem.id}",
                source = CalendarEventSource.REMINDER,
                title = rem.title,
                dateMillis = rem.dueDateMillis,
                dayKey = jakartaDayKey(rem.dueDateMillis),
                amount = rem.amount,
                isInflow = false,
                isCompleted = rem.isCompleted,
                relatedEntityId = rem.id
            )
        }

        for (ev in customEvents) {
            if (ev.dateMillis < startMillis || ev.dateMillis > endMillis) continue
            items += CalendarEventItem(
                id = "cal-custom-${ev.id}",
                source = CalendarEventSource.CUSTOM,
                title = ev.title,
                dateMillis = ev.dateMillis,
                dayKey = jakartaDayKey(ev.dateMillis),
                amount = ev.amount,
                isInflow = ev.kind == "INCOME_EXPECTED",
                isCompleted = ev.isCompleted,
                relatedEntityId = ev.id
            )
        }

        return items.sortedBy { it.dateMillis }
    }

    /**
     * M20 Net Worth History: combines persisted ACTUAL snapshots with live CURRENT financial position.
     */
    fun buildNetWorthHistorySeries(
        snapshots: List<NetWorthSnapshotEntity>,
        currentPosition: FinancialPosition,
        nowMillis: Long = System.currentTimeMillis()
    ): List<NetWorthHistoryPoint> {
        val currentPeriodKey = jakartaMonthKey(nowMillis)
        val storedPoints = snapshots
            .sortedBy { it.timestamp }
            .map {
                NetWorthHistoryPoint(
                    periodKey = it.periodKey,
                    timestamp = it.timestamp,
                    totalAssets = it.totalAssets,
                    totalLiabilities = it.totalLiabilities,
                    netWorth = it.netWorth,
                    kind = it.kind,
                    isStale = it.isStale
                )
            }
        val livePoint = NetWorthHistoryPoint(
            periodKey = currentPeriodKey,
            timestamp = nowMillis,
            totalAssets = currentPosition.totalAssets,
            totalLiabilities = currentPosition.totalLiabilities,
            netWorth = currentPosition.netWorth,
            kind = "CURRENT",
            isStale = false
        )
        return storedPoints.filterNot { it.periodKey == currentPeriodKey && !it.isStale } + livePoint
    }

    /**
     * M14 Global Search across all core financial modules.
     */
    fun globalSearchAllModules(
        query: String,
        transactions: List<TransactionEntity>,
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        budgets: List<BudgetEntity>,
        savingsGoals: List<SavingsGoalEntity>,
        debts: List<DebtEntity>,
        subscriptions: List<SubscriptionBillEntity>
    ): GlobalSearchResults {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            return GlobalSearchResults("", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        }
        return GlobalSearchResults(
            query = query.trim(),
            transactionIds = transactions.filter {
                it.description.lowercase().contains(q) ||
                    it.notes.lowercase().contains(q) ||
                    it.sourceName.lowercase().contains(q) ||
                    it.amount.toString().contains(q)
            }.map { it.id },
            accountIds = accounts.filter {
                it.name.lowercase().contains(q) || it.description.lowercase().contains(q) || it.type.name.lowercase().contains(q)
            }.map { it.id },
            categoryIds = categories.filter { it.name.lowercase().contains(q) }.map { it.id },
            budgetIds = budgets.filter { it.name.lowercase().contains(q) }.map { it.id },
            savingsGoalIds = savingsGoals.filter {
                it.name.lowercase().contains(q) || it.notes.lowercase().contains(q)
            }.map { it.id },
            debtIds = debts.filter {
                it.counterpartyName.lowercase().contains(q) || it.notes.lowercase().contains(q)
            }.map { it.id },
            subscriptionIds = subscriptions.filter {
                it.name.lowercase().contains(q) || it.notes.lowercase().contains(q)
            }.map { it.id }
        )
    }
}
