package com.finora.finance.domain.engine

import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.DebtEntity
import com.finora.finance.data.local.LedgerEntryEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.model.DebtDirection
import com.finora.finance.domain.model.FinancialPosition
import com.finora.finance.domain.model.LedgerAccountKind
import com.finora.finance.domain.model.LedgerSide
import com.finora.finance.domain.model.PeriodSummary
import com.finora.finance.domain.model.ReconciliationIssue
import com.finora.finance.domain.model.ReconciliationReport
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType

/**
 * Centralized double-entry accounting engine for FINORA.
 * All monetary math uses integer Rupiah (Long). Float/Double are strictly prohibited.
 */
object FinancialEngine {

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
                sum += if (le.side == LedgerSide.DEBIT) le.amount else -le.amount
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
                TransactionType.INCOME, TransactionType.RECEIVABLE_INTEREST_RECEIVED -> income += tx.amount
                TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> grossExpense += tx.amount
                TransactionType.REFUND -> totalRefunds += tx.amount
                TransactionType.TRANSFER, TransactionType.SAVINGS_TRANSFER -> transfers += tx.amount
                else -> Unit
            }
        }
        val netExpense = (grossExpense - totalRefunds).coerceAtLeast(0L)
        val net = income - netExpense
        val savingsRateBps = if (income > 0L) (net * 10_000L) / income else 0L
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
            ownedTotal += bal
            if (acc.isActive && !acc.isArchived) availableCash += bal
        }
        var receivables = 0L
        var liabilities = 0L
        for (d in debts) {
            val outstanding = (d.principalAmount - d.paidPrincipalAmount).coerceAtLeast(0L)
            if (d.direction == DebtDirection.LENT) receivables += outstanding
            else liabilities += outstanding
        }
        val assets = ownedTotal + receivables
        return FinancialPosition(
            totalAvailableCash = availableCash,
            totalOwnedBalances = ownedTotal,
            totalReceivables = receivables,
            totalAssets = assets,
            totalLiabilities = liabilities,
            netWorth = assets - liabilities
        )
    }

    fun computeBudgetRemainingAndUtilizationBps(limit: Long, spent: Long): Pair<Long, Long> {
        val remaining = limit - spent
        val bps = if (limit > 0L) (spent * 10_000L) / limit else 0L
        return remaining to bps
    }

    fun runReconciliationAudit(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        entries: List<LedgerEntryEntity>
    ): ReconciliationReport {
        val issues = mutableListOf<ReconciliationIssue>()
        val accountIds = accounts.map { it.id }.toSet()
        val txIds = transactions.map { it.id }.toSet()
        val seenKeys = mutableSetOf<String>()
        val byTx = entries.groupBy { it.transactionId }

        val txById = transactions.associateBy { it.id }
        val activeRefundSumsByParent = mutableMapOf<String, Long>()

        for (tx in transactions) {
            if (tx.accountId !in accountIds) {
                issues += ReconciliationIssue("HIGH", "INVALID_ACCOUNT_LINK", tx.id, "Akun sumber tidak ditemukan")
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
                            activeRefundSumsByParent[parentId] = (activeRefundSumsByParent[parentId] ?: 0L) + tx.amount
                        }
                    }
                }
            }
            if (isActive(tx)) {
                val activeRows = byTx[tx.id].orEmpty().filter { !it.isReversed }
                val dr = activeRows.filter { it.side == LedgerSide.DEBIT }.sumOf { it.amount }
                val cr = activeRows.filter { it.side == LedgerSide.CREDIT }.sumOf { it.amount }
                if (activeRows.isEmpty()) {
                    issues += ReconciliationIssue("HIGH", "MISSING_LEDGER_ENTRIES", tx.id, "Entri ledger tidak ditemukan")
                } else if (dr != cr) {
                    issues += ReconciliationIssue("HIGH", "UNBALANCED_TRANSACTION_LEDGER", tx.id, "Debit != Kredit", dr, cr)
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
            val derived = computeAccountBalance(acc.id, entries)
            if (acc.cachedBalance != derived) {
                issues += ReconciliationIssue("HIGH", "ACCOUNT_BALANCE_MISMATCH", acc.id, "Saldo ${acc.name} tidak cocok", derived, acc.cachedBalance)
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
