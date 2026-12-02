package com.finora.finance.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.finora.finance.domain.model.*
import kotlinx.coroutines.flow.Flow

@Dao
interface FinoraDao {
    @Query("SELECT * FROM accounts ORDER BY createdAt ASC")
    fun observeAccounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts")
    suspend fun getAllAccounts(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id LIMIT 1")
    suspend fun getAccountById(id: String): AccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAccount(account: AccountEntity)

    @Query("UPDATE accounts SET cachedBalance = :balance, updatedAt = :updatedAt WHERE id = :accountId")
    suspend fun updateCachedBalance(accountId: String, balance: Long, updatedAt: Long)

    @Query("SELECT * FROM categories ORDER BY name ASC")
    fun observeCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY name ASC")
    suspend fun getAllCategories(): List<CategoryEntity>

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun getCategoryCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategories(categories: List<CategoryEntity>)

    @Query("SELECT * FROM transactions ORDER BY dateMillis DESC")
    fun observeTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions")
    suspend fun getAllTransactions(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun getTransactionById(id: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE parentTransactionId = :parentId AND type = 'REFUND' AND status != 'REVERSED' AND status != 'VOIDED'")
    suspend fun getActiveRefundsForParent(parentId: String): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE parentTransactionId = :parentId AND type = 'REFUND'")
    suspend fun getAllRefundsForParent(parentId: String): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE postingKey = :postingKey AND status != 'REVERSED' AND status != 'VOIDED' LIMIT 1")
    suspend fun getActiveTransactionByPostingKey(postingKey: String): TransactionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransaction(tx: TransactionEntity)

    @Update
    suspend fun updateTransaction(tx: TransactionEntity)

    @Query("DELETE FROM transactions WHERE id = :txId")
    suspend fun deleteTransactionById(txId: String)

    @Query("SELECT * FROM ledger_entries")
    fun observeLedgerEntries(): Flow<List<LedgerEntryEntity>>

    @Query("SELECT * FROM ledger_entries")
    suspend fun getAllLedgerEntries(): List<LedgerEntryEntity>

    @Query(
        """
        SELECT COALESCE(
            SUM(CASE WHEN side = 'DEBIT' THEN amount ELSE -amount END),
            0
        )
        FROM ledger_entries
        WHERE accountId = :accountId
          AND kind = 'ASSET_CASH'
          AND isReversed = 0
        """
    )
    suspend fun computeAccountBalanceFromLedger(accountId: String): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLedgerEntries(entries: List<LedgerEntryEntity>)

    @Query("UPDATE ledger_entries SET isReversed = 1, reversedByTxId = :reversalId WHERE transactionId = :txId AND isReversed = 0")
    suspend fun markLedgerEntriesReversed(txId: String, reversalId: String)

    @Query("DELETE FROM ledger_entries WHERE transactionId = :txId")
    suspend fun deleteLedgerEntriesForTransaction(txId: String)

    @Query("SELECT * FROM budgets")
    fun observeBudgets(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budgets")
    suspend fun getAllBudgets(): List<BudgetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBudget(budget: BudgetEntity)

    @Query("SELECT * FROM savings_goals")
    fun observeSavingsGoals(): Flow<List<SavingsGoalEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSavingsGoal(goal: SavingsGoalEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavingsContribution(contribution: SavingsContributionEntity)

    @Query("SELECT * FROM debts")
    fun observeDebts(): Flow<List<DebtEntity>>

    @Query("SELECT * FROM debts")
    suspend fun getAllDebts(): List<DebtEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDebt(debt: DebtEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDebtPayment(payment: DebtPaymentEntity)

    @Query("SELECT * FROM recurring_transactions WHERE isActive = 1")
    suspend fun getActiveRecurring(): List<RecurringTransactionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecurring(rec: RecurringTransactionEntity)

    @Query("SELECT * FROM reminders ORDER BY dueDateMillis ASC")
    fun observeReminders(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE id = :id LIMIT 1")
    suspend fun getReminderById(id: String): ReminderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReminder(reminder: ReminderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBackupMetadata(meta: BackupMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditLog(log: AuditLogEntity)

    @Query("SELECT * FROM audit_logs WHERE id = :id LIMIT 1")
    suspend fun getAuditLogById(id: String): AuditLogEntity?

    @Query("SELECT * FROM app_settings WHERE id = 'singleton' LIMIT 1")
    fun observeSettings(): Flow<AppSettingsEntity?>

    @Query("SELECT * FROM app_settings WHERE id = 'singleton' LIMIT 1")
    suspend fun getSettings(): AppSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSettingsIfAbsent(settings: AppSettingsEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: AppSettingsEntity)

    // v1.1 Subscription, Calendar, Emergency Fund & Net Worth DAO methods
    @Query("SELECT * FROM subscriptions ORDER BY nextDueMillis ASC")
    fun observeSubscriptions(): Flow<List<SubscriptionBillEntity>>

    @Query("SELECT * FROM subscriptions")
    suspend fun getAllSubscriptions(): List<SubscriptionBillEntity>

    @Query("SELECT * FROM subscriptions WHERE id = :id LIMIT 1")
    suspend fun getSubscriptionById(id: String): SubscriptionBillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSubscription(sub: SubscriptionBillEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSubscriptionPriceHistory(history: SubscriptionPriceHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSubscriptionPayment(payment: SubscriptionPaymentEntity)

    @Query("SELECT * FROM calendar_custom_events ORDER BY dateMillis ASC")
    fun observeCalendarCustomEvents(): Flow<List<CalendarCustomEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCalendarCustomEvent(event: CalendarCustomEventEntity)

    @Query("SELECT * FROM emergency_fund_config WHERE id = 'singleton' LIMIT 1")
    suspend fun getEmergencyFundConfig(): EmergencyFundConfigEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEmergencyFundConfigIfAbsent(config: EmergencyFundConfigEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveEmergencyFundConfig(config: EmergencyFundConfigEntity)

    @Query("SELECT * FROM net_worth_snapshots ORDER BY timestamp ASC")
    fun observeNetWorthSnapshots(): Flow<List<NetWorthSnapshotEntity>>

    @Query("SELECT * FROM net_worth_snapshots")
    suspend fun getAllNetWorthSnapshots(): List<NetWorthSnapshotEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNetWorthSnapshot(snapshot: NetWorthSnapshotEntity)

    @Query("UPDATE net_worth_snapshots SET isStale = 1 WHERE timestamp >= :sinceMillis")
    suspend fun markNetWorthSnapshotsStaleSince(sinceMillis: Long)

    @Query("DELETE FROM transactions WHERE isDemo = 1")
    suspend fun deleteDemoTransactions()

    @Query("DELETE FROM accounts WHERE isDemo = 1")
    suspend fun deleteDemoAccounts()
}

@Database(
    entities = [
        AccountEntity::class,
        CategoryEntity::class,
        TransactionEntity::class,
        LedgerEntryEntity::class,
        BudgetEntity::class,
        BudgetPeriodEntity::class,
        SavingsGoalEntity::class,
        SavingsContributionEntity::class,
        DebtEntity::class,
        DebtPaymentEntity::class,
        RecurringTransactionEntity::class,
        ReminderEntity::class,
        AttachmentEntity::class,
        AppSettingsEntity::class,
        BackupMetadataEntity::class,
        AuditLogEntity::class,
        SubscriptionBillEntity::class,
        SubscriptionPriceHistoryEntity::class,
        SubscriptionPaymentEntity::class,
        CalendarCustomEventEntity::class,
        EmergencyFundConfigEntity::class,
        NetWorthSnapshotEntity::class
    ],
    version = 3,
    exportSchema = true
)
@TypeConverters(FinoraTypeConverters::class)
abstract class FinoraDatabase : RoomDatabase() {
    abstract fun dao(): FinoraDao

    fun verifyDatabaseIntegrity(): Boolean {
        val cursor = openHelper.readableDatabase.query("PRAGMA integrity_check")
        return cursor.use {
            it.moveToFirst() && it.getString(0).equals("ok", ignoreCase = true)
        }
    }

    companion object {
        fun seedCallback(): Callback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                DefaultSeedData.seedIntoSupportDb(db)
            }
        }

        /**
         * Explicit non-destructive migrations preserving all financial records.
         * fallbackToDestructiveMigration() is strictly prohibited.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audit_logs` (`id` TEXT NOT NULL, `action` TEXT NOT NULL, `entityId` TEXT NOT NULL, `summary` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_timestamp` ON `audit_logs` (`timestamp`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `parentTransactionId` TEXT")
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `subscriptionBillId` TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_parentTransactionId` ON `transactions` (`parentTransactionId`)")

                db.execSQL("ALTER TABLE `debts` ADD COLUMN `annualInterestRateBps` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `debts` ADD COLUMN `minimumMonthlyPayment` INTEGER")
                db.execSQL("ALTER TABLE `debts` ADD COLUMN `payoffPriorityOrder` INTEGER NOT NULL DEFAULT 1")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `subscriptions` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `amount` INTEGER NOT NULL,
                        `cycle` TEXT NOT NULL,
                        `customIntervalDays` INTEGER,
                        `accountId` TEXT NOT NULL,
                        `categoryId` TEXT,
                        `nextDueMillis` INTEGER NOT NULL,
                        `reminderDaysBefore` INTEGER NOT NULL,
                        `lastPaidCycleKey` TEXT,
                        `isAutoReminderEnabled` INTEGER NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `notes` TEXT NOT NULL,
                        `isDemo` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_subscriptions_nextDueMillis` ON `subscriptions` (`nextDueMillis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_subscriptions_isActive` ON `subscriptions` (`isActive`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `subscription_price_history` (
                        `id` TEXT NOT NULL,
                        `subscriptionId` TEXT NOT NULL,
                        `oldAmount` INTEGER NOT NULL,
                        `newAmount` INTEGER NOT NULL,
                        `effectiveAt` INTEGER NOT NULL,
                        `reason` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`subscriptionId`) REFERENCES `subscriptions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_subscription_price_history_subscriptionId` ON `subscription_price_history` (`subscriptionId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `subscription_payments` (
                        `id` TEXT NOT NULL,
                        `subscriptionId` TEXT NOT NULL,
                        `cycleKey` TEXT NOT NULL,
                        `amount` INTEGER NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `accountId` TEXT NOT NULL,
                        `paidAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`subscriptionId`) REFERENCES `subscriptions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_subscription_payments_subscriptionId_cycleKey` ON `subscription_payments` (`subscriptionId`, `cycleKey`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `calendar_custom_events` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `dateMillis` INTEGER NOT NULL,
                        `amount` INTEGER,
                        `kind` TEXT NOT NULL,
                        `notes` TEXT NOT NULL,
                        `isCompleted` INTEGER NOT NULL,
                        `isDemo` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calendar_custom_events_dateMillis` ON `calendar_custom_events` (`dateMillis`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `emergency_fund_config` (
                        `id` TEXT NOT NULL,
                        `targetMonths` INTEGER NOT NULL,
                        `linkedGoalId` TEXT,
                        `essentialCategoryIdsCsv` TEXT NOT NULL,
                        `monthlyTargetContribution` INTEGER,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `net_worth_snapshots` (
                        `id` TEXT NOT NULL,
                        `periodKey` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `totalCash` INTEGER NOT NULL,
                        `totalReceivables` INTEGER NOT NULL,
                        `totalAssets` INTEGER NOT NULL,
                        `totalLiabilities` INTEGER NOT NULL,
                        `netWorth` INTEGER NOT NULL,
                        `kind` TEXT NOT NULL,
                        `isStale` INTEGER NOT NULL,
                        `isDemo` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_net_worth_snapshots_periodKey` ON `net_worth_snapshots` (`periodKey`)")
                db.execSQL("UPDATE `app_settings` SET `schemaVersion` = 3")
            }
        }
    }
}

class FinoraTypeConverters {
    @TypeConverter fun fromAccountType(v: AccountType): String = v.name
    @TypeConverter fun toAccountType(v: String): AccountType = AccountType.valueOf(v)
    @TypeConverter fun fromTransactionType(v: TransactionType): String = v.name
    @TypeConverter fun toTransactionType(v: String): TransactionType = TransactionType.valueOf(v)
    @TypeConverter fun fromTransactionStatus(v: TransactionStatus): String = v.name
    @TypeConverter fun toTransactionStatus(v: String): TransactionStatus = TransactionStatus.valueOf(v)
    @TypeConverter fun fromLedgerSide(v: LedgerSide): String = v.name
    @TypeConverter fun toLedgerSide(v: String): LedgerSide = LedgerSide.valueOf(v)
    @TypeConverter fun fromLedgerKind(v: LedgerAccountKind): String = v.name
    @TypeConverter fun toLedgerKind(v: String): LedgerAccountKind = LedgerAccountKind.valueOf(v)
    @TypeConverter fun fromCategoryKind(v: CategoryKind): String = v.name
    @TypeConverter fun toCategoryKind(v: String): CategoryKind = CategoryKind.valueOf(v)
    @TypeConverter fun fromBudgetPeriod(v: BudgetPeriodType): String = v.name
    @TypeConverter fun toBudgetPeriod(v: String): BudgetPeriodType = BudgetPeriodType.valueOf(v)
    @TypeConverter fun fromDebtDirection(v: DebtDirection): String = v.name
    @TypeConverter fun toDebtDirection(v: String): DebtDirection = DebtDirection.valueOf(v)
    @TypeConverter fun fromRecurrence(v: RecurrenceFrequency): String = v.name
    @TypeConverter fun toRecurrence(v: String): RecurrenceFrequency = RecurrenceFrequency.valueOf(v)
    @TypeConverter fun fromSubscriptionCycle(v: SubscriptionCycle): String = v.name
    @TypeConverter fun toSubscriptionCycle(v: String): SubscriptionCycle = SubscriptionCycle.valueOf(v)
    @TypeConverter fun fromSubscriptionKind(v: SubscriptionKind): String = v.name
    @TypeConverter fun toSubscriptionKind(v: String): SubscriptionKind = SubscriptionKind.valueOf(v)
    @TypeConverter fun fromThemeMode(v: ThemeMode): String = v.name
    @TypeConverter fun toThemeMode(v: String): ThemeMode = ThemeMode.valueOf(v)
}
