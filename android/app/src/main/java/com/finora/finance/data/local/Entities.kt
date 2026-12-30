package com.finora.finance.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.finora.finance.domain.model.*

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: AccountType,
    val openingBalance: Long,
    val cachedBalance: Long,
    val currency: String = "IDR",
    val description: String = "",
    val icon: String = "Wallet",
    val colorHex: String = "#7C5CFF",
    val isActive: Boolean = true,
    val isArchived: Boolean = false,
    val allowOverdraft: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(tableName = "categories", indices = [Index("parentId"), Index("kind")])
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: CategoryKind,
    val parentId: String? = null,
    val icon: String,
    val colorHex: String,
    val isDefault: Boolean = false,
    val isArchived: Boolean = false,
    val createdAt: Long
)

@Entity(
    tableName = "transactions",
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index("accountId", "dateMillis"),
        Index("categoryId"),
        Index("dateMillis"),
        Index("parentTransactionId"),
        Index(value = ["postingKey"], unique = true)
    ]
)
data class TransactionEntity(
    @PrimaryKey val id: String,
    val type: TransactionType,
    val status: TransactionStatus,
    val amount: Long,
    val adjustmentSign: Int = 1,
    val accountId: String,
    val destinationAccountId: String? = null,
    val categoryId: String? = null,
    val subcategoryId: String? = null,
    val debtId: String? = null,
    val savingsGoalId: String? = null,
    val parentTransactionId: String? = null,
    val subscriptionBillId: String? = null,
    val sourceName: String = "",
    val description: String,
    val notes: String = "",
    val dateMillis: Long,
    val attachmentId: String? = null,
    val recurringId: String? = null,
    val postingKey: String,
    val reconciledAt: Long? = null,
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "ledger_entries",
    foreignKeys = [
        ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("transactionId"), Index("accountId", "dateMillis"), Index("debtId")]
)
data class LedgerEntryEntity(
    @PrimaryKey val id: String,
    val transactionId: String,
    val postingKey: String,
    val side: LedgerSide,
    val kind: LedgerAccountKind,
    val accountId: String? = null,
    val debtId: String? = null,
    val savingsGoalId: String? = null,
    val categoryId: String? = null,
    val amount: Long,
    val dateMillis: Long,
    val isReversed: Boolean = false,
    val reversedByTxId: String? = null,
    val createdAt: Long
)

@Entity(tableName = "budgets")
data class BudgetEntity(
    @PrimaryKey val id: String,
    val name: String,
    val categoryId: String? = null,
    val periodType: BudgetPeriodType,
    val limitAmount: Long,
    val startDateMillis: Long? = null,
    val endDateMillis: Long? = null,
    val warningThresholdsCsv: String = "75,90,100",
    val isActive: Boolean = true,
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "budget_periods",
    foreignKeys = [ForeignKey(entity = BudgetEntity::class, parentColumns = ["id"], childColumns = ["budgetId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["budgetId", "periodKey"], unique = true)]
)
data class BudgetPeriodEntity(
    @PrimaryKey val id: String,
    val budgetId: String,
    val periodKey: String,
    val limitAmount: Long,
    val spentAmount: Long,
    val updatedAt: Long
)

@Entity(tableName = "savings_goals")
data class SavingsGoalEntity(
    @PrimaryKey val id: String,
    val name: String,
    val category: String,
    val targetAmount: Long,
    val currentAmount: Long,
    val linkedAccountId: String? = null,
    val targetDateMillis: Long? = null,
    val isVirtualAllocation: Boolean = true,
    val notes: String = "",
    val colorHex: String = "#10B981",
    val isCompleted: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "savings_contributions",
    foreignKeys = [ForeignKey(entity = SavingsGoalEntity::class, parentColumns = ["id"], childColumns = ["goalId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("goalId")]
)
data class SavingsContributionEntity(
    @PrimaryKey val id: String,
    val goalId: String,
    val transactionId: String? = null,
    val kind: String,
    val mode: String,
    val amount: Long,
    val sourceAccountId: String? = null,
    val destinationAccountId: String? = null,
    val notes: String = "",
    val dateMillis: Long,
    val isDemo: Boolean = false,
    val createdAt: Long
)

@Entity(tableName = "debts")
data class DebtEntity(
    @PrimaryKey val id: String,
    val direction: DebtDirection,
    val counterpartyName: String,
    val counterpartyContact: String = "",
    val principalAmount: Long,
    val paidPrincipalAmount: Long,
    val interestPaidOrReceived: Long,
    val annualInterestRateBps: Long = 0L,
    val minimumMonthlyPayment: Long? = null,
    val payoffPriorityOrder: Int = 1,
    val accountId: String,
    val dueDateMillis: Long? = null,
    val installmentCount: Int? = null,
    val notes: String = "",
    val isSettled: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "debt_payments",
    foreignKeys = [ForeignKey(entity = DebtEntity::class, parentColumns = ["id"], childColumns = ["debtId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("debtId")]
)
data class DebtPaymentEntity(
    @PrimaryKey val id: String,
    val debtId: String,
    val principalAmount: Long,
    val interestAmount: Long,
    val accountId: String,
    val principalTransactionId: String? = null,
    val interestTransactionId: String? = null,
    val notes: String = "",
    val dateMillis: Long,
    val isDemo: Boolean = false,
    val createdAt: Long
)

@Entity(tableName = "recurring_transactions")
data class RecurringTransactionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val type: TransactionType,
    val amount: Long,
    val accountId: String,
    val destinationAccountId: String? = null,
    val categoryId: String? = null,
    val frequency: RecurrenceFrequency,
    val customIntervalDays: Int? = null,
    val nextRunMillis: Long,
    val lastRunPeriodKey: String? = null,
    val isActive: Boolean = true,
    val notes: String = "",
    val isDemo: Boolean = false,
    val createdAt: Long,
    /** Room v4: persistent intended day-of-month (1..31) in Asia/Jakarta. 0 = unset -> deterministic legacy fallback. */
    val anchorDay: Int = 0
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey val id: String,
    val title: String,
    val kind: String,
    val dueDateMillis: Long,
    val amount: Long? = null,
    val relatedId: String? = null,
    val isCompleted: Boolean = false,
    val isEnabled: Boolean = true,
    val isDemo: Boolean = false,
    val createdAt: Long
)

@Entity(
    tableName = "attachments",
    foreignKeys = [ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("transactionId")]
)
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val transactionId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val localUri: String,
    val createdAt: Long
)

@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey val id: String = "singleton",
    val hasCompletedOnboarding: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dateFormat: String = "DD MMM YYYY",
    val firstDayOfWeek: Int = 1,
    val defaultAccountId: String? = null,
    val hideAmounts: Boolean = false,
    /** Legacy persisted column retained for Room schema compatibility; ignored by the app (no App PIN). */
    val pinEnabled: Boolean = false,
    /** Legacy persisted column retained for Room schema compatibility; ignored by the app (no App PIN biometrics). */
    val biometricEnabled: Boolean = false,
    /** Legacy persisted column retained for Room schema compatibility; ignored by the app. */
    val autoLockTimeoutSec: Int = 60,
    val screenshotPrivacyEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val scheduledBackupEnabled: Boolean = false,
    val scheduledBackupTreeUri: String? = null,
    val demoDataActive: Boolean = false,
    val schemaVersion: Int = 4
)

@Entity(tableName = "backup_metadata")
data class BackupMetadataEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val createdAt: Long,
    val encrypted: Boolean,
    val checksumSha256: String,
    val schemaVersion: Int,
    val recordCount: Int,
    val status: String,
    val notes: String
)

@Entity(tableName = "audit_logs", indices = [Index("timestamp")])
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val action: String,
    val entityId: String,
    val summary: String,
    val timestamp: Long
)

// v1.1 Entities (Room Schema v3)

@Entity(tableName = "subscriptions", indices = [Index("nextDueMillis"), Index("isActive")])
data class SubscriptionBillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: SubscriptionKind,
    val amount: Long,
    val cycle: SubscriptionCycle,
    val customIntervalDays: Int? = null,
    val accountId: String,
    val categoryId: String? = null,
    val nextDueMillis: Long,
    val reminderDaysBefore: Int = 3,
    val lastPaidCycleKey: String? = null,
    val isAutoReminderEnabled: Boolean = true,
    val isActive: Boolean = true,
    val notes: String = "",
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    /** Room v4: persistent intended day-of-month (1..31) in Asia/Jakarta. 0 = unset -> deterministic legacy fallback. */
    val anchorDay: Int = 0,
    /** Room v4: reminder/payment-expected time after a snooze. NEVER changes [nextDueMillis] (= billing-cycle identity). */
    val snoozedUntilMillis: Long? = null
)

@Entity(
    tableName = "subscription_price_history",
    foreignKeys = [ForeignKey(entity = SubscriptionBillEntity::class, parentColumns = ["id"], childColumns = ["subscriptionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("subscriptionId")]
)
data class SubscriptionPriceHistoryEntity(
    @PrimaryKey val id: String,
    val subscriptionId: String,
    val oldAmount: Long,
    val newAmount: Long,
    val effectiveAt: Long,
    val reason: String
)

@Entity(
    tableName = "subscription_payments",
    foreignKeys = [ForeignKey(entity = SubscriptionBillEntity::class, parentColumns = ["id"], childColumns = ["subscriptionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["subscriptionId", "cycleKey"], unique = true)]
)
data class SubscriptionPaymentEntity(
    @PrimaryKey val id: String,
    val subscriptionId: String,
    val cycleKey: String,
    val amount: Long,
    val transactionId: String,
    val accountId: String,
    val paidAt: Long
)

@Entity(tableName = "calendar_custom_events", indices = [Index("dateMillis")])
data class CalendarCustomEventEntity(
    @PrimaryKey val id: String,
    val title: String,
    val dateMillis: Long,
    val amount: Long? = null,
    val kind: String,
    val notes: String = "",
    val isCompleted: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long
)

@Entity(tableName = "emergency_fund_config")
data class EmergencyFundConfigEntity(
    @PrimaryKey val id: String = "singleton",
    val targetMonths: Int = 6,
    val linkedGoalId: String? = null,
    val essentialCategoryIdsCsv: String = "cat-exp-food,cat-exp-transport,cat-exp-bills,cat-exp-health",
    val monthlyTargetContribution: Long? = null,
    val updatedAt: Long
)

@Entity(tableName = "net_worth_snapshots", indices = [Index(value = ["periodKey"], unique = true)])
data class NetWorthSnapshotEntity(
    @PrimaryKey val id: String,
    val periodKey: String,
    val timestamp: Long,
    val totalCash: Long,
    val totalReceivables: Long,
    val totalAssets: Long,
    val totalLiabilities: Long,
    val netWorth: Long,
    val kind: String = "ACTUAL",
    val isStale: Boolean = false,
    val isDemo: Boolean = false
)
