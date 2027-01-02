package com.finora.finance.domain.model

import kotlinx.serialization.Serializable

enum class AccountType { CASH, BANK, EWALLET, SAVINGS, CUSTOM }

enum class TransactionType {
    OPENING_BALANCE,
    INCOME,
    EXPENSE,
    REFUND,
    TRANSFER,
    DEBT_BORROW,
    DEBT_REPAY_PRINCIPAL,
    DEBT_INTEREST_PAID,
    DEBT_LEND,
    RECEIVABLE_REPAY_PRINCIPAL,
    RECEIVABLE_INTEREST_RECEIVED,
    SAVINGS_ALLOCATION,
    SAVINGS_TRANSFER,
    RECONCILIATION_ADJUSTMENT
}

enum class TransactionStatus { POSTED, EDITED, REVERSED, VOIDED, RECONCILED }

enum class LedgerSide { DEBIT, CREDIT }

enum class LedgerAccountKind {
    ASSET_CASH,
    ASSET_RECEIVABLE,
    LIABILITY_DEBT,
    EQUITY_OPENING,
    EQUITY_RECONCILIATION,
    REVENUE_INCOME,
    EXPENSE_OUTFLOW,
    VIRTUAL_SAVINGS_MEMO
}

enum class CategoryKind { INCOME, EXPENSE }

enum class BudgetPeriodType { WEEKLY, MONTHLY, CUSTOM }

enum class DebtDirection { BORROWED, LENT }

enum class RecurrenceFrequency { DAILY, WEEKLY, MONTHLY, QUARTERLY, YEARLY, CUSTOM }

enum class SubscriptionCycle { WEEKLY, MONTHLY, QUARTERLY, YEARLY, CUSTOM }

enum class SubscriptionKind { SUBSCRIPTION, UTILITY, INSTALLMENT, INSURANCE, OTHER }

enum class DebtPayoffStrategy { SNOWBALL, AVALANCHE, CUSTOM }

enum class ThemeMode { DARK, LIGHT, SYSTEM }

@Serializable
data class PeriodSummary(
    val totalIncome: Long,
    val totalExpense: Long,
    val netCashFlow: Long,
    val incomingTransfers: Long,
    val outgoingTransfers: Long,
    val savingsRateBps: Long,
    val transactionCount: Int,
    val grossExpense: Long = totalExpense,
    val totalRefunds: Long = 0L
)

@Serializable
data class FinancialPosition(
    val totalAvailableCash: Long,
    val totalOwnedBalances: Long,
    val totalReceivables: Long,
    val totalAssets: Long,
    val totalLiabilities: Long,
    val netWorth: Long
)

@Serializable
data class CategoryBreakdownItem(
    val categoryId: String,
    val categoryName: String,
    val colorHex: String,
    val amount: Long,
    val percentageBps: Long,
    val transactionCount: Int
)

@Serializable
data class ReconciliationIssue(
    val severity: String,
    val code: String,
    val entityId: String,
    val description: String,
    val expectedValue: Long? = null,
    val actualValue: Long? = null
)

@Serializable
data class ReconciliationReport(
    val checkedAtMillis: Long,
    val isHealthy: Boolean,
    val accountsChecked: Int,
    val transactionsChecked: Int,
    val ledgerEntriesChecked: Int,
    val issues: List<ReconciliationIssue>
)

@Serializable
data class SubscriptionSummary(
    val activeCount: Int,
    val monthlyNormalizedTotal: Long,
    val annualNormalizedTotal: Long,
    val dueSoonCount: Int,
    val overdueCount: Int,
    val unpaidCycleTotal: Long
)

@Serializable
data class EmergencyFundStatus(
    val targetMonths: Int,
    val monthlyEssentialExpense: Long,
    val targetFundAmount: Long,
    val currentFundAmount: Long,
    val deficitAmount: Long,
    val progressBps: Long,
    val suggestedMonthlyContribution: Long,
    val estimatedMonthsToTarget: Int?,
    val hasSufficientExpenseData: Boolean
)

@Serializable
data class CashFlowForecastPoint(
    val dayIndex: Int,
    val dayKey: String,
    val projectedBalance: Long,
    val scheduledInflow: Long,
    val scheduledOutflow: Long,
    val estimatedVariableOutflow: Long,
    val hasDeficitWarning: Boolean
)

@Serializable
data class CashFlowForecastResult(
    val startingCashBalance: Long,
    val endingProjectedBalance: Long,
    val minimumProjectedBalance: Long,
    val totalProjectedInflow: Long,
    val totalProjectedOutflow: Long,
    val deficitDayCount: Int,
    val points: List<CashFlowForecastPoint>
)

@Serializable
data class DebtPayoffOrderItem(
    val debtId: String,
    val counterpartyName: String,
    val startingBalance: Long,
    val annualInterestRateBps: Long,
    val minimumMonthlyPayment: Long,
    val payoffMonthIndex: Int,
    val totalInterestPaid: Long
)

@Serializable
data class DebtPayoffPlanResult(
    val strategy: DebtPayoffStrategy,
    val activeDebtCount: Int,
    val totalStartingPrincipal: Long,
    val monthlyBudgetUsed: Long,
    val monthsToDebtFree: Int,
    val totalInterestPaid: Long,
    val baselineMonthsMinimumOnly: Int,
    val baselineInterestMinimumOnly: Long,
    val interestSaved: Long,
    val monthsSaved: Int,
    val payoffOrder: List<DebtPayoffOrderItem>
)

@Serializable
data class BudgetEvaluation(
    val budgetId: String,
    val name: String,
    val categoryId: String?,
    val periodType: BudgetPeriodType,
    val periodKey: String,
    val limitAmount: Long,
    val spentAmount: Long,
    val remainingAmount: Long,
    val utilizationBps: Long,
    val triggeredThresholds: List<Int>,
    val isExceeded: Boolean
)

@Serializable
data class MonthlyTrendPoint(
    val monthKey: String,
    val totalIncome: Long,
    val grossExpense: Long,
    val totalRefunds: Long,
    val netExpense: Long,
    val netCashFlow: Long
)

enum class CalendarEventSource {
    TRANSACTION,
    SUBSCRIPTION,
    RECURRING,
    DEBT_DUE,
    REMINDER,
    CUSTOM
}

@Serializable
data class CalendarEventItem(
    val id: String,
    val source: CalendarEventSource,
    val title: String,
    val dateMillis: Long,
    val dayKey: String,
    val amount: Long?,
    val isInflow: Boolean,
    val isCompleted: Boolean,
    val relatedEntityId: String? = null
)

@Serializable
data class NetWorthHistoryPoint(
    val periodKey: String,
    val timestamp: Long,
    val totalAssets: Long,
    val totalLiabilities: Long,
    val netWorth: Long,
    val kind: String,
    val isStale: Boolean
)

@Serializable
data class GlobalSearchResults(
    val query: String,
    val transactionIds: List<String>,
    val accountIds: List<String>,
    val categoryIds: List<String>,
    val budgetIds: List<String>,
    val savingsGoalIds: List<String>,
    val debtIds: List<String>,
    val subscriptionIds: List<String>
) {
    val totalMatches: Int
        get() = transactionIds.size + accountIds.size + categoryIds.size +
            budgetIds.size + savingsGoalIds.size + debtIds.size + subscriptionIds.size
}

@Serializable
data class ImportColumnMapping(
    val dateColumn: Int,
    val typeColumn: Int,
    val descriptionColumn: Int,
    val amountColumn: Int,
    val categoryColumn: Int? = null,
    val notesColumn: Int? = null,
    val hasHeaderRow: Boolean = true,
    /** Optional "Status" column (e.g. from the app's own CSV export); VOIDED/REVERSED rows are never imported. */
    val statusColumn: Int? = null
)

@Serializable
data class ImportedTransactionDraft(
    val rowNumber: Int,
    val dateMillis: Long,
    val type: TransactionType,
    val description: String,
    val amount: Long,
    val categoryId: String?,
    val notes: String,
    val dedupSignature: String,
    val isDuplicate: Boolean = false
)

@Serializable
data class ImportRowError(
    val rowNumber: Int,
    val reason: String,
    val rawSummary: String
)

@Serializable
data class ImportPreviewResult(
    val validRows: List<ImportedTransactionDraft>,
    val duplicateRows: List<ImportedTransactionDraft>,
    val errorRows: List<ImportRowError>
)

@Serializable
data class RecurringProcessingResult(
    val processedCount: Int,
    val skippedIdempotentCount: Int,
    val failedIds: List<String>
)

@Serializable
data class BackupExportResult(
    val envelopeJson: String,
    val checksumSha256: String,
    val recordCount: Int,
    val encrypted: Boolean
)

@Serializable
data class BackupRestoreResult(
    val schemaVersion: Int,
    val accountsRestored: Int,
    val transactionsRestored: Int,
    val subscriptionsRestored: Int
)
