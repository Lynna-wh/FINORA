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
