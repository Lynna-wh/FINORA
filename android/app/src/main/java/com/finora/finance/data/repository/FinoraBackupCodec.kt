package com.finora.finance.data.repository

import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.DebtCancelPolicy
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BackupAccountDto(
    val id: String,
    val name: String,
    val type: AccountType,
    val openingBalance: Long,
    val cachedBalance: Long,
    val currency: String = "IDR",
    val description: String = "",
    val icon: String = "Wallet",
    val colorHex: String = "#284139",
    val isActive: Boolean = true,
    val isArchived: Boolean = false,
    val allowOverdraft: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Serializable
data class BackupCategoryDto(
    val id: String,
    val name: String,
    val kind: CategoryKind,
    val parentId: String? = null,
    val icon: String,
    val colorHex: String,
    val isDefault: Boolean = false,
    val isArchived: Boolean = false,
    val createdAt: Long
)

@Serializable
data class BackupTransactionDto(
    val id: String,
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

@Serializable
data class BackupLedgerEntryDto(
    val id: String,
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

@Serializable
data class BackupBudgetDto(
    val id: String,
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

@Serializable
data class BackupBudgetPeriodDto(
    val id: String,
    val budgetId: String,
    val periodKey: String,
    val limitAmount: Long,
    val spentAmount: Long,
    val updatedAt: Long
)

@Serializable
data class BackupSavingsGoalDto(
    val id: String,
    val name: String,
    val category: String,
    val targetAmount: Long,
    val currentAmount: Long,
    val linkedAccountId: String? = null,
    val targetDateMillis: Long? = null,
    val isVirtualAllocation: Boolean = true,
    val notes: String = "",
    val colorHex: String = "#284139",
    val isCompleted: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Serializable
data class BackupSavingsContributionDto(
    val id: String,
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

@Serializable
data class BackupDebtDto(
    val id: String,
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

@Serializable
data class BackupDebtPaymentDto(
    val id: String,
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

@Serializable
data class BackupRecurringDto(
    val id: String,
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
    /** Backup schema v4. Absent in legacy (v1-v3) backups -> 0 -> deterministic fallback on restore. */
    val anchorDay: Int = 0
)

@Serializable
data class BackupReminderDto(
    val id: String,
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

@Serializable
data class BackupSubscriptionDto(
    val id: String,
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
    /** Backup schema v4. Absent in legacy (v1-v3) backups -> defaults -> deterministic fallback on restore. */
    val anchorDay: Int = 0,
    val snoozedUntilMillis: Long? = null
)

@Serializable
data class BackupSubscriptionPriceHistoryDto(
    val id: String,
    val subscriptionId: String,
    val oldAmount: Long,
    val newAmount: Long,
    val effectiveAt: Long,
    val reason: String
)

@Serializable
data class BackupSubscriptionPaymentDto(
    val id: String,
    val subscriptionId: String,
    val cycleKey: String,
    val amount: Long,
    val transactionId: String,
    val accountId: String,
    val paidAt: Long
)

@Serializable
data class BackupCalendarEventDto(
    val id: String,
    val title: String,
    val dateMillis: Long,
    val amount: Long? = null,
    val kind: String,
    val notes: String = "",
    val isCompleted: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long
)

@Serializable
data class BackupEmergencyFundConfigDto(
    val id: String = "singleton",
    val targetMonths: Int = 6,
    val linkedGoalId: String? = null,
    val essentialCategoryIdsCsv: String = "cat-exp-food,cat-exp-transport,cat-exp-bills,cat-exp-health",
    val monthlyTargetContribution: Long? = null,
    val updatedAt: Long
)

@Serializable
data class BackupNetWorthSnapshotDto(
    val id: String,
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

@Serializable
data class BackupAttachmentDto(
    val id: String,
    val transactionId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val localUri: String,
    val createdAt: Long
)

@Serializable
data class BackupAuditLogDto(
    val id: String,
    val action: String,
    val entityId: String,
    val summary: String,
    val timestamp: Long
)

@Serializable
data class BackupSettingsDto(
    val hasCompletedOnboarding: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dateFormat: String = "DD MMM YYYY",
    val firstDayOfWeek: Int = 1,
    val defaultAccountId: String? = null,
    val hideAmounts: Boolean = false,
    val screenshotPrivacyEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val scheduledBackupEnabled: Boolean = false,
    val scheduledBackupTreeUri: String? = null
)

@Serializable
data class FinoraBackupPayload(
    val schemaVersion: Int = 4,
    val exportedAt: Long,
    val accounts: List<BackupAccountDto> = emptyList(),
    val categories: List<BackupCategoryDto> = emptyList(),
    val transactions: List<BackupTransactionDto> = emptyList(),
    val ledgerEntries: List<BackupLedgerEntryDto> = emptyList(),
    val budgets: List<BackupBudgetDto> = emptyList(),
    val budgetPeriods: List<BackupBudgetPeriodDto> = emptyList(),
    val savingsGoals: List<BackupSavingsGoalDto> = emptyList(),
    val savingsContributions: List<BackupSavingsContributionDto> = emptyList(),
    val debts: List<BackupDebtDto> = emptyList(),
    val debtPayments: List<BackupDebtPaymentDto> = emptyList(),
    val recurringTransactions: List<BackupRecurringDto> = emptyList(),
    val reminders: List<BackupReminderDto> = emptyList(),
    val subscriptions: List<BackupSubscriptionDto> = emptyList(),
    val subscriptionPriceHistory: List<BackupSubscriptionPriceHistoryDto> = emptyList(),
    val subscriptionPayments: List<BackupSubscriptionPaymentDto> = emptyList(),
    val calendarCustomEvents: List<BackupCalendarEventDto> = emptyList(),
    val emergencyFundConfig: BackupEmergencyFundConfigDto? = null,
    val netWorthSnapshots: List<BackupNetWorthSnapshotDto> = emptyList(),
    val attachments: List<BackupAttachmentDto> = emptyList(),
    val auditLogs: List<BackupAuditLogDto> = emptyList(),
    val settings: BackupSettingsDto? = null
)

data class DecodedBackupEntities(
    val schemaVersion: Int,
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val transactions: List<TransactionEntity>,
    val ledgerEntries: List<LedgerEntryEntity>,
    val budgets: List<BudgetEntity>,
    val budgetPeriods: List<BudgetPeriodEntity>,
    val savingsGoals: List<SavingsGoalEntity>,
    val savingsContributions: List<SavingsContributionEntity>,
    val debts: List<DebtEntity>,
    val debtPayments: List<DebtPaymentEntity>,
    val recurringTransactions: List<RecurringTransactionEntity>,
    val reminders: List<ReminderEntity>,
    val subscriptions: List<SubscriptionBillEntity>,
    val subscriptionPriceHistory: List<SubscriptionPriceHistoryEntity>,
    val subscriptionPayments: List<SubscriptionPaymentEntity>,
    val calendarCustomEvents: List<CalendarCustomEventEntity>,
    val emergencyFundConfig: EmergencyFundConfigEntity?,
    val netWorthSnapshots: List<NetWorthSnapshotEntity>,
    val attachments: List<AttachmentEntity>,
    val auditLogs: List<AuditLogEntity>,
    val settings: BackupSettingsDto?
)

object FinoraBackupCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodePayload(payload: FinoraBackupPayload): String = json.encodeToString(payload)

    fun decodeAndValidate(rawPayloadJson: String): Result<DecodedBackupEntities> = runCatching {
        val p = json.decodeFromString<FinoraBackupPayload>(rawPayloadJson)
        require(p.schemaVersion in 1..4) { "Versi skema cadangan ${p.schemaVersion} tidak didukung." }

        val accounts = p.accounts.map {
            AccountEntity(
                id = it.id,
                name = it.name,
                type = it.type,
                openingBalance = it.openingBalance,
                cachedBalance = it.cachedBalance,
                currency = it.currency,
                description = it.description,
                icon = it.icon,
                colorHex = it.colorHex,
                isActive = it.isActive,
                isArchived = it.isArchived,
                allowOverdraft = it.allowOverdraft,
                isDemo = it.isDemo,
                createdAt = it.createdAt,
                updatedAt = it.updatedAt
            )
        }
        val categories = p.categories.map {
            CategoryEntity(
                id = it.id,
                name = it.name,
                kind = it.kind,
                parentId = it.parentId,
                icon = it.icon,
                colorHex = it.colorHex,
                isDefault = it.isDefault,
                isArchived = it.isArchived,
                createdAt = it.createdAt
            )
        }
        val transactions = p.transactions.map {
            TransactionEntity(
                id = it.id,
                type = it.type,
                status = it.status,
                amount = it.amount,
                adjustmentSign = it.adjustmentSign,
                accountId = it.accountId,
                destinationAccountId = it.destinationAccountId,
                categoryId = it.categoryId,
                subcategoryId = it.subcategoryId,
                debtId = it.debtId,
                savingsGoalId = it.savingsGoalId,
                parentTransactionId = it.parentTransactionId,
                subscriptionBillId = it.subscriptionBillId,
                sourceName = it.sourceName,
                description = it.description,
                notes = it.notes,
                dateMillis = it.dateMillis,
                attachmentId = it.attachmentId,
                recurringId = it.recurringId,
                postingKey = it.postingKey,
                reconciledAt = it.reconciledAt,
                isDemo = it.isDemo,
                createdAt = it.createdAt,
                updatedAt = it.updatedAt
            )
        }
        val ledgerEntries = p.ledgerEntries.map {
            LedgerEntryEntity(
                id = it.id,
                transactionId = it.transactionId,
                postingKey = it.postingKey,
                side = it.side,
                kind = it.kind,
                accountId = it.accountId,
                debtId = it.debtId,
                savingsGoalId = it.savingsGoalId,
                categoryId = it.categoryId,
                amount = it.amount,
                dateMillis = it.dateMillis,
                isReversed = it.isReversed,
                reversedByTxId = it.reversedByTxId,
                createdAt = it.createdAt
            )
        }

        val debts = p.debts.map {
            DebtEntity(it.id, it.direction, it.counterpartyName, it.counterpartyContact, it.principalAmount, it.paidPrincipalAmount, it.interestPaidOrReceived, it.annualInterestRateBps, it.minimumMonthlyPayment, it.payoffPriorityOrder, it.accountId, it.dueDateMillis, it.installmentCount, it.notes, it.isSettled, it.isDemo, it.createdAt, it.updatedAt)
        }

        val audit = FinancialEngine.runReconciliationAudit(accounts, transactions, ledgerEntries, debts)
        require(audit.isHealthy) {
            val top = audit.issues.firstOrNull()?.description ?: "Inkonsistensi buku besar"
            "Validasi integritas cadangan gagal: $top (${audit.issues.size} masalah)"
        }

        val accountIds = accounts.mapTo(HashSet()) { it.id }
        val txIds = transactions.mapTo(HashSet()) { it.id }
        val budgetIds = p.budgets.mapTo(HashSet()) { it.id }
        val goalIds = p.savingsGoals.mapTo(HashSet()) { it.id }
        val debtIds = debts.mapTo(HashSet()) { it.id }
        val subIds = p.subscriptions.mapTo(HashSet()) { it.id }

        require(p.budgetPeriods.all { it.budgetId in budgetIds && it.limitAmount >= 0L && it.spentAmount >= 0L }) {
            "Periode anggaran merujuk anggaran yang hilang atau bernilai negatif."
        }
        require(p.savingsContributions.all { it.goalId in goalIds && it.amount > 0L }) {
            "Kontribusi tabungan merujuk target yang hilang atau bernilai tidak valid."
        }
        require(p.debtPayments.all { it.debtId in debtIds && it.accountId in accountIds && it.principalAmount >= 0L && it.interestAmount >= 0L }) {
            "Pembayaran utang merujuk ID/akun yang hilang atau bernilai negatif."
        }
        val paymentCountByDebt = p.debtPayments.groupingBy { it.debtId }.eachCount()
        for (d in debts) {
            DebtCancelPolicy.restoreMarkerViolation(d, paymentCountByDebt[d.id] ?: 0)?.let { throw IllegalArgumentException(it) }
        }
        require(p.attachments.all { it.transactionId in txIds && it.sizeBytes >= 0L }) {
            "Lampiran merujuk transaksi yang hilang."
        }
        require(p.recurringTransactions.all {
            it.accountId in accountIds &&
                (it.destinationAccountId == null || (it.destinationAccountId in accountIds && it.destinationAccountId != it.accountId)) &&
                it.amount > 0L
        }) {
            "Jadwal transaksi berulang merujuk akun tidak valid atau nominal <= 0."
        }
        require(p.subscriptions.all { it.accountId in accountIds && it.amount > 0L }) {
            "Langganan merujuk akun yang hilang atau nominal <= 0."
        }
        require(p.subscriptionPriceHistory.all { it.subscriptionId in subIds }) {
            "Riwayat tarif langganan merujuk ID yang hilang."
        }
        require(p.subscriptionPayments.all { it.subscriptionId in subIds && it.accountId in accountIds }) {
            "Riwayat pembayaran langganan merujuk ID/akun yang hilang."
        }

        DecodedBackupEntities(
            schemaVersion = p.schemaVersion,
            accounts = accounts,
            categories = categories,
            transactions = transactions,
            ledgerEntries = ledgerEntries,
            budgets = p.budgets.map {
                BudgetEntity(it.id, it.name, it.categoryId, it.periodType, it.limitAmount, it.startDateMillis, it.endDateMillis, it.warningThresholdsCsv, it.isActive, it.isDemo, it.createdAt, it.updatedAt)
            },
            budgetPeriods = p.budgetPeriods.map {
                BudgetPeriodEntity(it.id, it.budgetId, it.periodKey, it.limitAmount, it.spentAmount, it.updatedAt)
            },
            savingsGoals = p.savingsGoals.map {
                SavingsGoalEntity(it.id, it.name, it.category, it.targetAmount, it.currentAmount, it.linkedAccountId, it.targetDateMillis, it.isVirtualAllocation, it.notes, it.colorHex, it.isCompleted, it.isDemo, it.createdAt, it.updatedAt)
            },
            savingsContributions = p.savingsContributions.map {
                SavingsContributionEntity(it.id, it.goalId, it.transactionId, it.kind, it.mode, it.amount, it.sourceAccountId, it.destinationAccountId, it.notes, it.dateMillis, it.isDemo, it.createdAt)
            },
            debts = debts,
            debtPayments = p.debtPayments.map {
                DebtPaymentEntity(it.id, it.debtId, it.principalAmount, it.interestAmount, it.accountId, it.principalTransactionId, it.interestTransactionId, it.notes, it.dateMillis, it.isDemo, it.createdAt)
            },
            recurringTransactions = p.recurringTransactions.map {
                RecurringTransactionEntity(it.id, it.title, it.type, it.amount, it.accountId, it.destinationAccountId, it.categoryId, it.frequency, it.customIntervalDays, it.nextRunMillis, it.lastRunPeriodKey, it.isActive, it.notes, it.isDemo, it.createdAt, PlanningEngine.resolveAnchorDay(it.anchorDay, it.nextRunMillis, it.createdAt))
            },
            reminders = p.reminders.map {
                ReminderEntity(it.id, it.title, it.kind, it.dueDateMillis, it.amount, it.relatedId, it.isCompleted, it.isEnabled, it.isDemo, it.createdAt)
            },
            subscriptions = p.subscriptions.map {
                SubscriptionBillEntity(it.id, it.name, it.kind, it.amount, it.cycle, it.customIntervalDays, it.accountId, it.categoryId, it.nextDueMillis, it.reminderDaysBefore, it.lastPaidCycleKey, it.isAutoReminderEnabled, it.isActive, it.notes, it.isDemo, it.createdAt, it.updatedAt, PlanningEngine.resolveAnchorDay(it.anchorDay, it.nextDueMillis, it.createdAt), it.snoozedUntilMillis)
            },
            subscriptionPriceHistory = p.subscriptionPriceHistory.map {
                SubscriptionPriceHistoryEntity(it.id, it.subscriptionId, it.oldAmount, it.newAmount, it.effectiveAt, it.reason)
            },
            subscriptionPayments = p.subscriptionPayments.map {
                SubscriptionPaymentEntity(it.id, it.subscriptionId, it.cycleKey, it.amount, it.transactionId, it.accountId, it.paidAt)
            },
            calendarCustomEvents = p.calendarCustomEvents.map {
                CalendarCustomEventEntity(it.id, it.title, it.dateMillis, it.amount, it.kind, it.notes, it.isCompleted, it.isDemo, it.createdAt)
            },
            emergencyFundConfig = p.emergencyFundConfig?.let {
                EmergencyFundConfigEntity(it.id, it.targetMonths, it.linkedGoalId, it.essentialCategoryIdsCsv, it.monthlyTargetContribution, it.updatedAt)
            },
            netWorthSnapshots = p.netWorthSnapshots.map {
                NetWorthSnapshotEntity(it.id, it.periodKey, it.timestamp, it.totalCash, it.totalReceivables, it.totalAssets, it.totalLiabilities, it.netWorth, it.kind, it.isStale, it.isDemo)
            },
            attachments = p.attachments.map {
                AttachmentEntity(it.id, it.transactionId, it.fileName, it.mimeType, it.sizeBytes, it.localUri, it.createdAt)
            },
            auditLogs = p.auditLogs.map {
                AuditLogEntity(it.id, it.action, it.entityId, it.summary, it.timestamp)
            },
            settings = p.settings
        )
    }
}
