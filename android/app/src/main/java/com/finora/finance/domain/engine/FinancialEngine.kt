package com.finora.finance.domain.engine

import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.BudgetEntity
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.data.local.DebtEntity
import com.finora.finance.data.local.LedgerEntryEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.model.BudgetEvaluation
import com.finora.finance.domain.model.BudgetPeriodType
import com.finora.finance.domain.model.CategoryBreakdownItem
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.domain.model.DebtDirection
import com.finora.finance.domain.model.FinancialPosition
import com.finora.finance.domain.model.LedgerAccountKind
import com.finora.finance.domain.model.LedgerSide
import com.finora.finance.domain.model.MonthlyTrendPoint
import com.finora.finance.domain.model.PeriodSummary
import com.finora.finance.domain.model.ReconciliationIssue
import com.finora.finance.domain.model.ReconciliationReport
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType
import java.math.BigInteger
import java.time.DayOfWeek
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/**
 * Centralized double-entry accounting engine for FINORA.
 * All monetary math uses integer Rupiah (Long) with checked overflow guards.
 * Float/Double are strictly prohibited.
 */
object FinancialEngine {

    internal fun safeAdd(a: Long, b: Long): Long = Math.addExact(a, b)

    internal fun safeSub(a: Long, b: Long): Long = Math.subtractExact(a, b)

    internal fun safeMul(a: Long, b: Long): Long = Math.multiplyExact(a, b)

    internal fun safeBpsRatio(numerator: Long, denominator: Long): Long {
        if (denominator <= 0L) return 0L
        return BigInteger.valueOf(numerator)
            .multiply(BigInteger.valueOf(10_000L))
            .divide(BigInteger.valueOf(denominator))
            .toLongExactCompat()
    }

    internal fun safeScaledDivide(value: Long, multiplier: Long, divisor: Long): Long {
        require(divisor > 0L) { "Pembagi harus positif." }
        return BigInteger.valueOf(value)
            .multiply(BigInteger.valueOf(multiplier))
            .divide(BigInteger.valueOf(divisor))
            .toLongExactCompat()
    }

    fun buildLedgerEntries(tx: TransactionEntity): List<LedgerEntryEntity> {
        require(tx.amount >= 0L) { "Nominal transaksi harus non-negatif." }
        val reversed = tx.status == TransactionStatus.REVERSED || tx.status == TransactionStatus.VOIDED

        fun row(
            suffix: String,
            side: LedgerSide,
            kind: LedgerAccountKind,
            accountId: String? = null,
            debtId: String? = null,
            savingsGoalId: String? = null,
            categoryId: String? = null
        ) = LedgerEntryEntity(
            id = "le-${tx.id}-$suffix",
            transactionId = tx.id,
            postingKey = tx.postingKey,
            side = side,
            kind = kind,
            accountId = accountId,
            debtId = debtId,
            savingsGoalId = savingsGoalId,
            categoryId = categoryId,
            amount = tx.amount,
            dateMillis = tx.dateMillis,
            isReversed = reversed,
            reversedByTxId = null,
            createdAt = tx.createdAt
        )

        return when (tx.type) {
            TransactionType.OPENING_BALANCE -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.EQUITY_OPENING, accountId = tx.accountId)
            )
            TransactionType.INCOME, TransactionType.RECEIVABLE_INTEREST_RECEIVED -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId, debtId = tx.debtId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.REVENUE_INCOME, categoryId = tx.categoryId, debtId = tx.debtId)
            )
            TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.EXPENSE_OUTFLOW, categoryId = tx.categoryId, debtId = tx.debtId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId, debtId = tx.debtId)
            )
            TransactionType.REFUND -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.EXPENSE_OUTFLOW, categoryId = tx.categoryId)
            )
            TransactionType.TRANSFER, TransactionType.SAVINGS_TRANSFER -> {
                val dest = requireNotNull(tx.destinationAccountId) { "Akun tujuan wajib diisi." }
                require(dest != tx.accountId) { "Transfer ke akun yang sama dilarang." }
                listOf(
                    row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_CASH, accountId = dest, savingsGoalId = tx.savingsGoalId),
                    row("cr", LedgerSide.CREDIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId, savingsGoalId = tx.savingsGoalId)
                )
            }
            TransactionType.DEBT_BORROW -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId, debtId = tx.debtId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.LIABILITY_DEBT, debtId = tx.debtId)
            )
            TransactionType.DEBT_REPAY_PRINCIPAL -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.LIABILITY_DEBT, debtId = tx.debtId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId, debtId = tx.debtId)
            )
            TransactionType.DEBT_LEND -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_RECEIVABLE, debtId = tx.debtId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId, debtId = tx.debtId)
            )
            TransactionType.RECEIVABLE_REPAY_PRINCIPAL -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId, debtId = tx.debtId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.ASSET_RECEIVABLE, debtId = tx.debtId)
            )
            TransactionType.SAVINGS_ALLOCATION -> listOf(
                row("dr", LedgerSide.DEBIT, LedgerAccountKind.VIRTUAL_SAVINGS_MEMO, savingsGoalId = tx.savingsGoalId),
                row("cr", LedgerSide.CREDIT, LedgerAccountKind.VIRTUAL_SAVINGS_MEMO, accountId = tx.accountId)
            )
            TransactionType.RECONCILIATION_ADJUSTMENT -> {
                if (tx.adjustmentSign >= 0) {
                    listOf(
                        row("dr", LedgerSide.DEBIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId),
                        row("cr", LedgerSide.CREDIT, LedgerAccountKind.EQUITY_RECONCILIATION, accountId = tx.accountId)
                    )
                } else {
                    listOf(
                        row("dr", LedgerSide.DEBIT, LedgerAccountKind.EQUITY_RECONCILIATION, accountId = tx.accountId),
                        row("cr", LedgerSide.CREDIT, LedgerAccountKind.ASSET_CASH, accountId = tx.accountId)
                    )
                }
            }
        }
    }

    fun isActive(tx: TransactionEntity): Boolean =
        tx.status != TransactionStatus.REVERSED && tx.status != TransactionStatus.VOIDED

    fun computeAccountBalance(accountId: String, entries: List<LedgerEntryEntity>): Long {
        var sum = 0L
        for (le in entries) {
            if (!le.isReversed && le.kind == LedgerAccountKind.ASSET_CASH && le.accountId == accountId) {
                sum = if (le.side == LedgerSide.DEBIT) safeAdd(sum, le.amount) else safeSub(sum, le.amount)
            }
        }
        return sum
    }

    fun computePeriodSummary(
        transactions: List<TransactionEntity>,
        startMillis: Long,
        endMillis: Long
    ): PeriodSummary {
        var income = 0L
        var grossExpense = 0L
        var totalRefunds = 0L
        var transfers = 0L
        var count = 0
        for (tx in transactions) {
            if (!isActive(tx) || tx.dateMillis < startMillis || tx.dateMillis > endMillis) continue
            count++
            when (tx.type) {
                TransactionType.INCOME, TransactionType.RECEIVABLE_INTEREST_RECEIVED -> income = safeAdd(income, tx.amount)
                TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> grossExpense = safeAdd(grossExpense, tx.amount)
                TransactionType.REFUND -> totalRefunds = safeAdd(totalRefunds, tx.amount)
                TransactionType.TRANSFER, TransactionType.SAVINGS_TRANSFER -> transfers = safeAdd(transfers, tx.amount)
                else -> Unit
            }
        }
        val netExpense = (safeSub(grossExpense, totalRefunds)).coerceAtLeast(0L)
        val net = safeSub(income, netExpense)
        val savingsRateBps = if (income > 0L) safeBpsRatio(net, income) else 0L
        return PeriodSummary(
            totalIncome = income,
            totalExpense = netExpense,
            netCashFlow = net,
            incomingTransfers = transfers,
            outgoingTransfers = transfers,
            savingsRateBps = savingsRateBps,
            transactionCount = count,
            grossExpense = grossExpense,
            totalRefunds = totalRefunds
        )
    }

    fun computeFinancialPosition(
        accounts: List<AccountEntity>,
        debts: List<DebtEntity>,
        entries: List<LedgerEntryEntity>
    ): FinancialPosition {
        var availableCash = 0L
        var ownedTotal = 0L
        for (acc in accounts) {
            val bal = computeAccountBalance(acc.id, entries)
            ownedTotal = safeAdd(ownedTotal, bal)
            if (acc.isActive && !acc.isArchived) availableCash = safeAdd(availableCash, bal)
        }
        var receivables = 0L
        var liabilities = 0L
        for (d in debts) {
            val outstanding = safeSub(d.principalAmount, d.paidPrincipalAmount).coerceAtLeast(0L)
            if (d.direction == DebtDirection.LENT) receivables = safeAdd(receivables, outstanding)
            else liabilities = safeAdd(liabilities, outstanding)
        }
        val assets = safeAdd(ownedTotal, receivables)
        return FinancialPosition(
            totalAvailableCash = availableCash,
            totalOwnedBalances = ownedTotal,
            totalReceivables = receivables,
            totalAssets = assets,
            totalLiabilities = liabilities,
            netWorth = safeSub(assets, liabilities)
        )
    }

    fun computeBudgetRemainingAndUtilizationBps(limit: Long, spent: Long): Pair<Long, Long> {
        val remaining = safeSub(limit, spent)
        val bps = if (limit > 0L) safeBpsRatio(spent, limit) else 0L
        return remaining to bps
    }

    fun computeCategoryBreakdown(
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        startMillis: Long,
        endMillis: Long,
        kind: CategoryKind = CategoryKind.EXPENSE
    ): List<CategoryBreakdownItem> {
        val catById = categories.associateBy { it.id }
        val amountsByCat = mutableMapOf<String, Long>()
        val countsByCat = mutableMapOf<String, Int>()
        val fallbackCat = if (kind == CategoryKind.EXPENSE) "cat-exp-other" else "cat-inc-other"

        for (tx in transactions) {
            if (!isActive(tx) || tx.dateMillis < startMillis || tx.dateMillis > endMillis) continue
            val catId = tx.categoryId ?: fallbackCat
            when (kind) {
                CategoryKind.EXPENSE -> when (tx.type) {
                    TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> {
                        amountsByCat[catId] = safeAdd(amountsByCat[catId] ?: 0L, tx.amount)
                        countsByCat[catId] = (countsByCat[catId] ?: 0) + 1
                    }
                    TransactionType.REFUND -> {
                        amountsByCat[catId] = safeSub(amountsByCat[catId] ?: 0L, tx.amount)
                        countsByCat[catId] = (countsByCat[catId] ?: 0) + 1
                    }
                    else -> Unit
                }
                CategoryKind.INCOME -> when (tx.type) {
                    TransactionType.INCOME, TransactionType.RECEIVABLE_INTEREST_RECEIVED -> {
                        amountsByCat[catId] = safeAdd(amountsByCat[catId] ?: 0L, tx.amount)
                        countsByCat[catId] = (countsByCat[catId] ?: 0) + 1
                    }
                    else -> Unit
                }
            }
        }

        val positiveEntries = amountsByCat.mapValues { (_, v) -> v.coerceAtLeast(0L) }
            .filterValues { it > 0L }
        var total = 0L
        for (v in positiveEntries.values) {
            total = safeAdd(total, v)
        }
        if (total <= 0L) return emptyList()

        return positiveEntries.entries
            .sortedByDescending { it.value }
            .map { (catId, amount) ->
                val cat = catById[catId]
                CategoryBreakdownItem(
                    categoryId = catId,
                    categoryName = cat?.name ?: "Lainnya",
                    colorHex = cat?.colorHex ?: "#809076",
                    amount = amount,
                    percentageBps = safeBpsRatio(amount, total),
                    transactionCount = countsByCat[catId] ?: 0
                )
            }
    }

    fun computeMonthlyTrend(
        transactions: List<TransactionEntity>,
        monthsCount: Int = 6,
        nowMillis: Long = System.currentTimeMillis()
    ): List<MonthlyTrendPoint> {
        val count = monthsCount.coerceIn(1, 36)
        val monthFmt = DateTimeFormatter.ofPattern("yyyy-MM").withZone(Formatters.JAKARTA_ZONE)
        val nowMonth = Instant.ofEpochMilli(nowMillis)
            .atZone(Formatters.JAKARTA_ZONE)
            .withDayOfMonth(1)
            .withHour(0).withMinute(0).withSecond(0).withNano(0)

        val keys = (count - 1 downTo 0).map { offset ->
            monthFmt.format(nowMonth.minusMonths(offset.toLong()))
        }
        val keySet = keys.toSet()
        val incomeByMonth = mutableMapOf<String, Long>()
        val grossExpByMonth = mutableMapOf<String, Long>()
        val refundByMonth = mutableMapOf<String, Long>()

        for (tx in transactions) {
            if (!isActive(tx)) continue
            val mk = monthFmt.format(Instant.ofEpochMilli(tx.dateMillis))
            if (mk !in keySet) continue
            when (tx.type) {
                TransactionType.INCOME, TransactionType.RECEIVABLE_INTEREST_RECEIVED ->
                    incomeByMonth[mk] = safeAdd(incomeByMonth[mk] ?: 0L, tx.amount)
                TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID ->
                    grossExpByMonth[mk] = safeAdd(grossExpByMonth[mk] ?: 0L, tx.amount)
                TransactionType.REFUND ->
                    refundByMonth[mk] = safeAdd(refundByMonth[mk] ?: 0L, tx.amount)
                else -> Unit
            }
        }

        return keys.map { mk ->
            val inc = incomeByMonth[mk] ?: 0L
            val gross = grossExpByMonth[mk] ?: 0L
            val ref = refundByMonth[mk] ?: 0L
            val netExp = safeSub(gross, ref).coerceAtLeast(0L)
            MonthlyTrendPoint(
                monthKey = mk,
                totalIncome = inc,
                grossExpense = gross,
                totalRefunds = ref,
                netExpense = netExp,
                netCashFlow = safeSub(inc, netExp)
            )
        }
    }

    fun evaluateBudgets(
        budgets: List<BudgetEntity>,
        transactions: List<TransactionEntity>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<BudgetEvaluation> {
        val nowZdt = Instant.ofEpochMilli(nowMillis).atZone(Formatters.JAKARTA_ZONE)
        val monthStart = nowZdt.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).withNano(0)
        val monthEnd = monthStart.plusMonths(1).toInstant().toEpochMilli() - 1L
        val monthKey = DateTimeFormatter.ofPattern("yyyy-MM").format(monthStart)

        val weekStart = nowZdt.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            .withHour(0).withMinute(0).withSecond(0).withNano(0)
        val weekEnd = weekStart.plusWeeks(1).toInstant().toEpochMilli() - 1L
        val weekKey = DateTimeFormatter.ofPattern("yyyy-'W'ww").format(weekStart)

        return budgets.filter { it.isActive }.map { b ->
            val (startMs, endMs, periodKey) = when (b.periodType) {
                BudgetPeriodType.WEEKLY -> Triple(weekStart.toInstant().toEpochMilli(), weekEnd, weekKey)
                BudgetPeriodType.MONTHLY -> Triple(monthStart.toInstant().toEpochMilli(), monthEnd, monthKey)
                BudgetPeriodType.CUSTOM -> Triple(
                    b.startDateMillis ?: monthStart.toInstant().toEpochMilli(),
                    b.endDateMillis ?: monthEnd,
                    "custom:${b.startDateMillis ?: 0L}"
                )
            }
            var gross = 0L
            var refunds = 0L
            for (tx in transactions) {
                if (!isActive(tx) || tx.dateMillis < startMs || tx.dateMillis > endMs) continue
                if (b.categoryId != null && tx.categoryId != b.categoryId) continue
                when (tx.type) {
                    TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> gross = safeAdd(gross, tx.amount)
                    TransactionType.REFUND -> refunds = safeAdd(refunds, tx.amount)
                    else -> Unit
                }
            }
            val spent = safeSub(gross, refunds).coerceAtLeast(0L)
            val (remaining, bps) = computeBudgetRemainingAndUtilizationBps(b.limitAmount, spent)
            val thresholds = b.warningThresholdsCsv.split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it > 0 }
                .sorted()
            val triggered = thresholds.filter { pct -> bps >= pct * 100L }
            BudgetEvaluation(
                budgetId = b.id,
                name = b.name,
                categoryId = b.categoryId,
                periodType = b.periodType,
                periodKey = periodKey,
                limitAmount = b.limitAmount,
                spentAmount = spent,
                remainingAmount = remaining,
                utilizationBps = bps,
                triggeredThresholds = triggered,
                isExceeded = b.limitAmount > 0L && spent > b.limitAmount
            )
        }
    }

    fun runReconciliationAudit(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        entries: List<LedgerEntryEntity>,
        debts: List<DebtEntity> = emptyList()
    ): ReconciliationReport {
        val issues = mutableListOf<ReconciliationIssue>()
        val accountIds = accounts.map { it.id }.toSet()
        val txIds = transactions.map { it.id }.toSet()
        val seenKeys = mutableSetOf<String>()
        val byTx = entries.groupBy { it.transactionId }

        val txById = transactions.associateBy { it.id }
        val activeRefundSumsByParent = mutableMapOf<String, Long>()

        for (tx in transactions) {
            if (tx.amount < 0L) {
                issues += ReconciliationIssue("HIGH", "INVALID_TRANSACTION_AMOUNT", tx.id, "Nominal transaksi negatif tidak diizinkan")
            }
            if (tx.accountId !in accountIds) {
                issues += ReconciliationIssue("HIGH", "INVALID_ACCOUNT_LINK", tx.id, "Akun sumber tidak ditemukan")
            }
            if ((tx.type == TransactionType.TRANSFER || tx.type == TransactionType.SAVINGS_TRANSFER) &&
                (tx.destinationAccountId == null || tx.destinationAccountId !in accountIds || tx.destinationAccountId == tx.accountId)
            ) {
                issues += ReconciliationIssue("HIGH", "INVALID_TRANSFER_DESTINATION", tx.id, "Akun tujuan transfer tidak valid")
            }
            if (isActive(tx) && !seenKeys.add(tx.postingKey)) {
                issues += ReconciliationIssue("HIGH", "DUPLICATE_POSTING_KEY", tx.id, "Kunci posting duplikat: ${tx.postingKey}")
            }
            if (isActive(tx) && tx.type == TransactionType.REFUND) {
                val parentId = tx.parentTransactionId
                if (parentId.isNullOrBlank()) {
                    issues += ReconciliationIssue("HIGH", "ORPHANED_REFUND_PARENT", tx.id, "Refund tidak memiliki transaksi pengeluaran asal")
                } else {
                    val parent = txById[parentId]
                    when {
                        parent == null -> {
                            issues += ReconciliationIssue("HIGH", "ORPHANED_REFUND_PARENT", tx.id, "Transaksi asal refund tidak ditemukan")
                        }
                        !isActive(parent) -> {
                            issues += ReconciliationIssue("HIGH", "INVALID_REFUND_PARENT_STATUS", tx.id, "Transaksi asal refund sudah dibatalkan")
                        }
                        parent.type != TransactionType.EXPENSE && parent.type != TransactionType.DEBT_INTEREST_PAID -> {
                            issues += ReconciliationIssue("HIGH", "INVALID_REFUND_PARENT_TYPE", tx.id, "Refund ditautkan ke tipe transaksi ${parent.type.name} yang tidak valid")
                        }
                        else -> {
                            val sumRes = runCatching { safeAdd(activeRefundSumsByParent[parentId] ?: 0L, tx.amount) }
                            if (sumRes.isFailure) {
                                issues += ReconciliationIssue("HIGH", "OVER_REFUNDED_PARENT", parentId, "Akumulasi refund melampaui batas integer")
                            } else {
                                activeRefundSumsByParent[parentId] = sumRes.getOrThrow()
                            }
                        }
                    }
                }
            }
            if (isActive(tx)) {
                val activeRows = byTx[tx.id].orEmpty().filter { !it.isReversed }
                val drRes = runCatching { activeRows.filter { it.side == LedgerSide.DEBIT }.fold(0L) { acc, r -> safeAdd(acc, r.amount) } }
                val crRes = runCatching { activeRows.filter { it.side == LedgerSide.CREDIT }.fold(0L) { acc, r -> safeAdd(acc, r.amount) } }
                if (activeRows.isEmpty()) {
                    issues += ReconciliationIssue("HIGH", "MISSING_LEDGER_ENTRIES", tx.id, "Entri ledger tidak ditemukan")
                } else if (drRes.isFailure || crRes.isFailure) {
                    issues += ReconciliationIssue("HIGH", "LEDGER_ARITHMETIC_OVERFLOW", tx.id, "Akumulasi entri ledger melebihi batas Long")
                } else if (drRes.getOrThrow() != crRes.getOrThrow()) {
                    issues += ReconciliationIssue("HIGH", "UNBALANCED_TRANSACTION_LEDGER", tx.id, "Debit != Kredit", drRes.getOrThrow(), crRes.getOrThrow())
                }
            }
        }

        for ((parentId, totalRefunded) in activeRefundSumsByParent) {
            val parent = txById[parentId]
            if (parent != null && totalRefunded > parent.amount) {
                issues += ReconciliationIssue(
                    "HIGH",
                    "OVER_REFUNDED_PARENT",
                    parentId,
                    "Total refund ($totalRefunded) melebihi nominal transaksi asal (${parent.amount})",
                    parent.amount,
                    totalRefunded
                )
            }
        }

        for (le in entries) {
            if (le.transactionId !in txIds) {
                issues += ReconciliationIssue("HIGH", "ORPHANED_LEDGER_ENTRY", le.id, "Entri ledger yatim")
            }
        }

        for (acc in accounts) {
            val derivedRes = runCatching { computeAccountBalance(acc.id, entries) }
            if (derivedRes.isFailure) {
                issues += ReconciliationIssue("HIGH", "ACCOUNT_BALANCE_OVERFLOW", acc.id, "Saldo ${acc.name} melebihi batas Long")
            } else {
                val derived = derivedRes.getOrThrow()
                if (acc.cachedBalance != derived) {
                    issues += ReconciliationIssue("HIGH", "ACCOUNT_BALANCE_MISMATCH", acc.id, "Saldo ${acc.name} tidak cocok", derived, acc.cachedBalance)
                }
            }
        }

        for (d in debts) {
            if (d.accountId !in accountIds || d.principalAmount <= 0L || d.paidPrincipalAmount < 0L || d.paidPrincipalAmount > d.principalAmount) {
                issues += ReconciliationIssue("HIGH", "INVALID_DEBT_STATE", d.id, "Data pokok/akun utang ${d.counterpartyName} tidak konsisten")
            }
        }

        return ReconciliationReport(
            checkedAtMillis = System.currentTimeMillis(),
            isHealthy = issues.isEmpty(),
            accountsChecked = accounts.size,
            transactionsChecked = transactions.size,
            ledgerEntriesChecked = entries.size,
            issues = issues
        )
    }
}

/** API-26-safe replacement for BigInteger.longValueExact() (API 31+). */
internal fun BigInteger.toLongExactCompat(): Long {
    if (bitLength() > 63) throw ArithmeticException("BigInteger out of long range")
    return toLong()
}
