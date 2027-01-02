package com.finora.finance.data.repository

import androidx.room.withTransaction
import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.engine.TransactionDirection
import com.finora.finance.domain.engine.DebtCancelPolicy
import com.finora.finance.domain.engine.VoidPolicy
import com.finora.finance.domain.model.*
import com.finora.finance.notification.NotificationActionIdempotency
import com.finora.finance.security.BackupCryptoManager
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.util.UUID

internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

class FinoraRepository(
    private val db: FinoraDatabase,
    private val onDataMutated: (suspend () -> Unit)? = null
) {
    private val dao = db.dao()

    fun observeAccounts() = dao.observeAccounts()
    fun observeCategories() = dao.observeCategories()
    fun observeTransactions() = dao.observeTransactions()
    fun observeLedgerEntries() = dao.observeLedgerEntries()
    fun observeBudgets() = dao.observeBudgets()
    fun observeSavingsGoals() = dao.observeSavingsGoals()
    fun observeDebts() = dao.observeDebts()
    fun observeRecurringTransactions() = dao.observeRecurringTransactions()
    fun observeReminders() = dao.observeReminders()
    fun observeSubscriptions() = dao.observeSubscriptions()
    fun observeCalendarCustomEvents() = dao.observeCalendarCustomEvents()
    fun observeEmergencyFundConfig() = dao.observeEmergencyFundConfig()
    fun observeNetWorthSnapshots() = dao.observeNetWorthSnapshots()
    fun observeSavingsContributions() = dao.observeSavingsContributions()
    fun observeDebtPayments() = dao.observeDebtPayments()
    fun observeSubscriptionPriceHistory() = dao.observeSubscriptionPriceHistory()
    fun observeSubscriptionPayments() = dao.observeSubscriptionPayments()
    fun observeBackupMetadata() = dao.observeBackupMetadata()
    fun observeAuditLogs() = dao.observeAuditLogs()
    fun observeSettings() = dao.observeSettings()

    /**
     * Ensures initial AppSettingsEntity, EmergencyFundConfigEntity, and Indonesian default
     * categories exist without overwriting any user-modified settings or categories.
     */
    suspend fun ensureInitialSeed() = db.withTransaction {
        val now = System.currentTimeMillis()
        dao.insertSettingsIfAbsent(DefaultSeedData.defaultSettings())
        dao.insertEmergencyFundConfigIfAbsent(DefaultSeedData.defaultEmergencyFundConfig(now))
        if (dao.getCategoryCount() == 0) {
            dao.insertCategories(DefaultSeedData.defaultCategories(now))
        }
    }

    suspend fun getOrCreateSettings(): AppSettingsEntity {
        ensureInitialSeed()
        return dao.getSettings() ?: DefaultSeedData.defaultSettings()
    }

    suspend fun updateSettings(transform: (AppSettingsEntity) -> AppSettingsEntity): AppSettingsEntity {
        val updated = db.withTransaction {
            val now = System.currentTimeMillis()
            dao.insertSettingsIfAbsent(DefaultSeedData.defaultSettings())
            dao.insertEmergencyFundConfigIfAbsent(DefaultSeedData.defaultEmergencyFundConfig(now))
            val current = dao.getSettings() ?: DefaultSeedData.defaultSettings()
            val next = transform(current)
            dao.saveSettings(next)
            next
        }
        notifyDataMutated()
        return updated
    }

    suspend fun createAccount(
        name: String,
        type: AccountType,
        openingBalance: Long,
        allowOverdraft: Boolean = false
    ): AccountEntity {
        val created = db.withTransaction {
            require(name.isNotBlank()) { "Nama akun tidak boleh kosong." }
            require(allowOverdraft || openingBalance >= 0L) { "Saldo awal tidak boleh negatif." }
            val now = System.currentTimeMillis()
            val id = "acc-${UUID.randomUUID().toString().take(8)}"
            val acc = AccountEntity(
                id = id,
                name = name.trim(),
                type = type,
                openingBalance = openingBalance,
                cachedBalance = openingBalance,
                allowOverdraft = allowOverdraft,
                createdAt = now,
                updatedAt = now
            )
            dao.upsertAccount(acc)
            if (openingBalance != 0L) {
                val tx = TransactionEntity(
                    id = "tx-${UUID.randomUUID().toString().take(8)}",
                    type = if (openingBalance >= 0L) TransactionType.OPENING_BALANCE else TransactionType.RECONCILIATION_ADJUSTMENT,
                    status = TransactionStatus.POSTED,
                    amount = kotlin.math.abs(openingBalance),
                    adjustmentSign = if (openingBalance >= 0L) 1 else -1,
                    accountId = id,
                    description = "Saldo awal ${acc.name}",
                    dateMillis = now,
                    postingKey = "open:$id",
                    createdAt = now,
                    updatedAt = now
                )
                dao.insertTransaction(tx)
                dao.insertLedgerEntries(FinancialEngine.buildLedgerEntries(tx))
            }
            acc
        }
        notifyDataMutated()
        return created
    }

    // M03: Account updates & archive guards
    suspend fun updateAccount(
        accountId: String,
        name: String,
        type: AccountType,
        allowOverdraft: Boolean,
        description: String = ""
    ): AccountEntity {
        val updated = db.withTransaction {
            require(name.isNotBlank()) { "Nama akun tidak boleh kosong." }
            val existing = requireNotNull(dao.getAccountById(accountId)) { "Akun tidak ditemukan." }
            val next = existing.copy(
                name = name.trim(),
                type = type,
                allowOverdraft = allowOverdraft,
                description = description.trim(),
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertAccount(next)
            next
        }
        notifyDataMutated()
        return updated
    }

    suspend fun setAccountArchived(accountId: String, archived: Boolean): AccountEntity {
        val updated = db.withTransaction {
            val existing = requireNotNull(dao.getAccountById(accountId)) { "Akun tidak ditemukan." }
            val next = existing.copy(
                isArchived = archived,
                isActive = if (archived) false else true,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertAccount(next)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = if (archived) "ACCOUNT_ARCHIVE" else "ACCOUNT_UNARCHIVE",
                    entityId = accountId,
                    summary = "${if (archived) "Arsipkan" else "Aktifkan kembali"} akun ${existing.name}",
                    timestamp = System.currentTimeMillis()
                )
            )
            next
        }
        notifyDataMutated()
        return updated
    }

    /**
     * Deletes an account ONLY when no transactions, debts, subscriptions, recurring schedules,
     * or savings contributions reference it. Otherwise rejects with a clear message instructing
     * the user to archive it so historical double-entry ledgers are never orphaned.
     */
    suspend fun deleteAccountIfUnused(accountId: String) {
        db.withTransaction {
            val existing = requireNotNull(dao.getAccountById(accountId)) { "Akun tidak ditemukan." }
            val txCount = dao.countTransactionsForAccount(accountId)
            val debtCount = dao.countDebtsForAccount(accountId)
            val subCount = dao.countSubscriptionsForAccount(accountId)
            val recCount = dao.countRecurringForAccount(accountId)
            val savCount = dao.countSavingsContributionsForAccount(accountId)
            require(txCount == 0 && debtCount == 0 && subCount == 0 && recCount == 0 && savCount == 0) {
                "Akun '${existing.name}' masih tertaut pada riwayat transaksi/utang/tagihan. Arsipkan akun agar histori tetap utuh."
            }
            dao.deleteAccountById(accountId)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "ACCOUNT_DELETE",
                    entityId = accountId,
                    summary = "Hapus akun kosong ${existing.name}",
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        notifyDataMutated()
    }

    // M04: Categories
    suspend fun saveCategory(category: CategoryEntity): CategoryEntity {
        val saved = db.withTransaction {
            require(category.name.isNotBlank()) { "Nama kategori wajib diisi." }
            val clean = category.copy(name = category.name.trim())
            dao.upsertCategory(clean)
            clean
        }
        notifyDataMutated()
        return saved
    }

    suspend fun setCategoryArchived(categoryId: String, archived: Boolean): CategoryEntity {
        val updated = db.withTransaction {
            val existing = requireNotNull(dao.getCategoryById(categoryId)) { "Kategori tidak ditemukan." }
            val next = existing.copy(isArchived = archived)
            dao.upsertCategory(next)
            next
        }
        notifyDataMutated()
        return updated
    }

    suspend fun deleteCategoryIfUnused(categoryId: String) {
        db.withTransaction {
            val existing = requireNotNull(dao.getCategoryById(categoryId)) { "Kategori tidak ditemukan." }
            require(!existing.isDefault) {
                "Kategori bawaan '${existing.name}' tidak dapat dihapus; arsipkan jika tidak digunakan."
            }
            val childCount = dao.countChildCategories(categoryId)
            val txCount = dao.countTransactionsForCategory(categoryId)
            val budgetCount = dao.countBudgetsForCategory(categoryId)
            val subCount = dao.countSubscriptionsForCategory(categoryId)
            val recCount = dao.countRecurringForCategory(categoryId)
            require(childCount == 0 && txCount == 0 && budgetCount == 0 && subCount == 0 && recCount == 0) {
                "Kategori '${existing.name}' masih dipakai oleh transaksi/anggaran/tagihan atau sub-kategori. Arsipkan sebagai gantinya."
            }
            dao.deleteCategoryById(categoryId)
        }
        notifyDataMutated()
    }

    // M05: Budgets
    suspend fun saveBudget(budget: BudgetEntity): BudgetEntity {
        val saved = db.withTransaction {
            require(budget.name.isNotBlank()) { "Nama anggaran wajib diisi." }
            require(budget.limitAmount > 0L) { "Batas anggaran harus lebih dari Rp0." }
            val clean = budget.copy(name = budget.name.trim(), updatedAt = System.currentTimeMillis())
            dao.upsertBudget(clean)
            clean
        }
        notifyDataMutated()
        return saved
    }

    suspend fun deleteBudget(budgetId: String) {
        db.withTransaction {
            dao.deleteBudgetById(budgetId)
        }
        notifyDataMutated()
    }

    // M06: Savings Goals (virtual memo vs real transfer)
    suspend fun saveSavingsGoal(goal: SavingsGoalEntity): SavingsGoalEntity {
        val saved = db.withTransaction {
            require(goal.name.isNotBlank()) { "Nama target tabungan wajib diisi." }
            require(goal.targetAmount > 0L) { "Target nominal tabungan harus lebih dari Rp0." }
            val clean = goal.copy(
                name = goal.name.trim(),
                isCompleted = goal.currentAmount >= goal.targetAmount,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertSavingsGoal(clean)
            clean
        }
        notifyDataMutated()
        return saved
    }

    suspend fun deleteSavingsGoalIfUnused(goalId: String) {
        db.withTransaction {
            val existing = requireNotNull(dao.getSavingsGoalById(goalId)) { "Target tabungan tidak ditemukan." }
            val contribCount = dao.countSavingsContributionsForGoal(goalId)
            val txCount = dao.countTransactionsForSavingsGoal(goalId)
            require(contribCount == 0 && txCount == 0) {
                "Target '${existing.name}' sudah memiliki riwayat kontribusi/transaksi sehingga tidak dapat dihapus."
            }
            dao.deleteSavingsGoalById(goalId)
        }
        notifyDataMutated()
    }

    suspend fun contributeToSavingsGoal(
        goalId: String,
        amount: Long,
        sourceAccountId: String,
        destinationAccountId: String? = null,
        isVirtualAllocation: Boolean = true,
        isWithdrawal: Boolean = false,
        notes: String = "",
        dateMillis: Long = System.currentTimeMillis()
    ): TransactionEntity {
        val savedTx = db.withTransaction {
            require(amount > 0L) { "Nominal kontribusi harus lebih dari Rp0." }
            val goal = requireNotNull(dao.getSavingsGoalById(goalId)) { "Target tabungan tidak ditemukan." }
            val sourceAccount = requireNotNull(dao.getAccountById(sourceAccountId)) { "Akun sumber tidak ditemukan." }
            require(sourceAccount.isActive && !sourceAccount.isArchived) {
                "Akun '${sourceAccount.name}' tidak aktif atau sudah diarsipkan."
            }
            if (isWithdrawal) {
                require(amount <= goal.currentAmount) {
                    "Penarikan ($amount) melebihi saldo tabungan saat ini (${goal.currentAmount})."
                }
            }

            val txType = if (isVirtualAllocation) TransactionType.SAVINGS_ALLOCATION else TransactionType.SAVINGS_TRANSFER
            if (txType == TransactionType.SAVINGS_TRANSFER) {
                val destId = requireNotNull(destinationAccountId) { "Akun tujuan tabungan wajib diisi." }
                require(destId != sourceAccountId) { "Akun tujuan transfer tabungan harus berbeda dari akun sumber." }
                val destAcc = requireNotNull(dao.getAccountById(destId)) { "Akun tujuan tabungan tidak ditemukan." }
                require(destAcc.isActive && !destAcc.isArchived) {
                    "Akun tujuan '${destAcc.name}' tidak aktif atau sudah diarsipkan."
                }
            }

            val now = System.currentTimeMillis()
            val txId = "tx-${UUID.randomUUID().toString().take(8)}"
            val tx = TransactionEntity(
                id = txId,
                type = txType,
                status = TransactionStatus.POSTED,
                amount = amount,
                accountId = sourceAccountId,
                destinationAccountId = if (txType == TransactionType.SAVINGS_TRANSFER) destinationAccountId else null,
                savingsGoalId = goal.id,
                sourceName = goal.name,
                description = "${if (isWithdrawal) "Penarikan" else "Setoran"} Tabungan: ${goal.name}",
                notes = notes.trim(),
                dateMillis = dateMillis,
                postingKey = "sav:$txId",
                createdAt = now,
                updatedAt = now
            )
            dao.insertTransaction(tx)
            val entries = FinancialEngine.buildLedgerEntries(tx)
            dao.insertLedgerEntries(entries)

            if (txType == TransactionType.SAVINGS_TRANSFER) {
                val newSrcBal = syncAccountBalance(sourceAccountId)
                require(sourceAccount.allowOverdraft || newSrcBal >= 0L) {
                    "Saldo akun '${sourceAccount.name}' tidak mencukupi (overdraft dinonaktifkan)."
                }
                destinationAccountId?.let { syncAccountBalance(it) }
            }

            val nextAmount = if (isWithdrawal) goal.currentAmount - amount else goal.currentAmount + amount
            dao.upsertSavingsGoal(
                goal.copy(
                    currentAmount = nextAmount.coerceAtLeast(0L),
                    isCompleted = nextAmount >= goal.targetAmount,
                    updatedAt = now
                )
            )
            dao.insertSavingsContribution(
                SavingsContributionEntity(
                    id = "savc-${UUID.randomUUID().toString().take(8)}",
                    goalId = goal.id,
                    transactionId = txId,
                    kind = if (isWithdrawal) "WITHDRAWAL" else "CONTRIBUTION",
                    mode = if (isVirtualAllocation) "VIRTUAL_ALLOCATION" else "ACCOUNT_TRANSFER",
                    amount = amount,
                    sourceAccountId = sourceAccountId,
                    destinationAccountId = destinationAccountId,
                    notes = notes.trim(),
                    dateMillis = dateMillis,
                    createdAt = now
                )
            )
            dao.markNetWorthSnapshotsStaleSince(dateMillis)
            tx
        }
        notifyDataMutated()
        return savedTx
    }

    // M07: Debts & Receivables (strict principal vs interest separation)
    suspend fun createDebt(
        direction: DebtDirection,
        counterpartyName: String,
        principalAmount: Long,
        accountId: String,
        annualInterestRateBps: Long = 0L,
        minimumMonthlyPayment: Long? = null,
        payoffPriorityOrder: Int = 1,
        dueDateMillis: Long? = null,
        notes: String = "",
        counterpartyContact: String = "",
        recordInitialCashMovement: Boolean = true,
        dateMillis: Long = System.currentTimeMillis()
    ): DebtEntity {
        val created = db.withTransaction {
            require(counterpartyName.isNotBlank()) { "Nama pihak terkait wajib diisi." }
            require(principalAmount > 0L) { "Pokok utang/piutang harus lebih dari Rp0." }
            DebtCancelPolicy.userNotesBlockReason(notes)?.let { error(it) }
            val acc = requireNotNull(dao.getAccountById(accountId)) { "Akun kas terkait tidak ditemukan." }
            require(acc.isActive && !acc.isArchived) {
                "Akun '${acc.name}' tidak aktif atau sudah diarsipkan."
            }
            val now = System.currentTimeMillis()
            val debtId = "debt-${UUID.randomUUID().toString().take(8)}"
            val debt = DebtEntity(
                id = debtId,
                direction = direction,
                counterpartyName = counterpartyName.trim(),
                counterpartyContact = counterpartyContact.trim(),
                principalAmount = principalAmount,
                paidPrincipalAmount = 0L,
                interestPaidOrReceived = 0L,
                annualInterestRateBps = annualInterestRateBps.coerceAtLeast(0L),
                minimumMonthlyPayment = minimumMonthlyPayment?.takeIf { it > 0L },
                payoffPriorityOrder = payoffPriorityOrder.coerceAtLeast(1),
                accountId = accountId,
                dueDateMillis = dueDateMillis,
                notes = notes.trim(),
                isSettled = false,
                createdAt = now,
                updatedAt = now
            )
            dao.upsertDebt(debt)
            if (recordInitialCashMovement) {
                val txId = "tx-${UUID.randomUUID().toString().take(8)}"
                val txType = if (direction == DebtDirection.BORROWED) TransactionType.DEBT_BORROW else TransactionType.DEBT_LEND
                val tx = TransactionEntity(
                    id = txId,
                    type = txType,
                    status = TransactionStatus.POSTED,
                    amount = principalAmount,
                    accountId = accountId,
                    debtId = debtId,
                    sourceName = counterpartyName.trim(),
                    description = if (direction == DebtDirection.BORROWED) "Pinjaman diterima: ${counterpartyName.trim()}"
                    else "Piutang diberikan: ${counterpartyName.trim()}",
                    notes = notes.trim(),
                    dateMillis = dateMillis,
                    postingKey = "debtinit:$debtId",
                    createdAt = now,
                    updatedAt = now
                )
                dao.insertTransaction(tx)
                dao.insertLedgerEntries(FinancialEngine.buildLedgerEntries(tx))
                val newBal = syncAccountBalance(accountId)
                if (direction == DebtDirection.LENT) {
                    require(acc.allowOverdraft || newBal >= 0L) {
                        "Saldo akun '${acc.name}' tidak mencukupi untuk pemberian piutang."
                    }
                }
            }
            dao.markNetWorthSnapshotsStaleSince(dateMillis)
            debt
        }
        notifyDataMutated()
        return created
    }

    suspend fun recordDebtPayment(
        debtId: String,
        principalPayment: Long,
        interestPayment: Long = 0L,
        accountId: String? = null,
        notes: String = "",
        dateMillis: Long = System.currentTimeMillis()
    ): DebtPaymentEntity {
        val payment = db.withTransaction {
            require(principalPayment >= 0L && interestPayment >= 0L) { "Nominal cicilan tidak boleh negatif." }
            require(principalPayment + interestPayment > 0L) { "Total pembayaran pokok/bunga harus lebih dari Rp0." }
            val debt = requireNotNull(dao.getDebtById(debtId)) { "Data utang/piutang tidak ditemukan." }
            val remainingPrincipal = (debt.principalAmount - debt.paidPrincipalAmount).coerceAtLeast(0L)
            require(principalPayment <= remainingPrincipal) {
                "Pembayaran pokok ($principalPayment) melebihi sisa pokok ($remainingPrincipal)."
            }
            val resolvedAccountId = accountId ?: debt.accountId
            val acc = requireNotNull(dao.getAccountById(resolvedAccountId)) { "Akun pembayaran tidak ditemukan." }
            require(acc.isActive && !acc.isArchived) {
                "Akun '${acc.name}' tidak aktif atau sudah diarsipkan."
            }

            val now = System.currentTimeMillis()
            var principalTxId: String? = null
            var interestTxId: String? = null

            if (principalPayment > 0L) {
                val pTxId = "tx-${UUID.randomUUID().toString().take(8)}"
                val pType = if (debt.direction == DebtDirection.BORROWED) {
                    TransactionType.DEBT_REPAY_PRINCIPAL
                } else {
                    TransactionType.RECEIVABLE_REPAY_PRINCIPAL
                }
                val pTx = TransactionEntity(
                    id = pTxId,
                    type = pType,
                    status = TransactionStatus.POSTED,
                    amount = principalPayment,
                    accountId = resolvedAccountId,
                    debtId = debt.id,
                    sourceName = debt.counterpartyName,
                    description = if (debt.direction == DebtDirection.BORROWED) "Cicilan pokok utang: ${debt.counterpartyName}"
                    else "Pelunasan pokok piutang: ${debt.counterpartyName}",
                    notes = notes.trim(),
                    dateMillis = dateMillis,
                    postingKey = "debtp:$pTxId",
                    createdAt = now,
                    updatedAt = now
                )
                dao.insertTransaction(pTx)
                dao.insertLedgerEntries(FinancialEngine.buildLedgerEntries(pTx))
                principalTxId = pTxId
            }

            if (interestPayment > 0L) {
                val iTxId = "tx-${UUID.randomUUID().toString().take(8)}"
                val iType = if (debt.direction == DebtDirection.BORROWED) {
                    TransactionType.DEBT_INTEREST_PAID
                } else {
                    TransactionType.RECEIVABLE_INTEREST_RECEIVED
                }
                val iTx = TransactionEntity(
                    id = iTxId,
                    type = iType,
                    status = TransactionStatus.POSTED,
                    amount = interestPayment,
                    accountId = resolvedAccountId,
                    categoryId = if (debt.direction == DebtDirection.BORROWED) "cat-exp-bills" else "cat-inc-other",
                    debtId = debt.id,
                    sourceName = debt.counterpartyName,
                    description = if (debt.direction == DebtDirection.BORROWED) "Bunga/biaya utang: ${debt.counterpartyName}"
                    else "Bunga piutang diterima: ${debt.counterpartyName}",
                    notes = notes.trim(),
                    dateMillis = dateMillis,
                    postingKey = "debti:$iTxId",
                    createdAt = now,
                    updatedAt = now
                )
                dao.insertTransaction(iTx)
                dao.insertLedgerEntries(FinancialEngine.buildLedgerEntries(iTx))
                interestTxId = iTxId
            }

            val newBal = syncAccountBalance(resolvedAccountId)
            if (debt.direction == DebtDirection.BORROWED) {
                require(acc.allowOverdraft || newBal >= 0L) {
                    "Saldo akun '${acc.name}' tidak mencukupi untuk pembayaran utang."
                }
            }

            val newPaidPrincipal = debt.paidPrincipalAmount + principalPayment
            val newInterestTotal = debt.interestPaidOrReceived + interestPayment
            val settled = newPaidPrincipal >= debt.principalAmount
            dao.upsertDebt(
                debt.copy(
                    paidPrincipalAmount = newPaidPrincipal,
                    interestPaidOrReceived = newInterestTotal,
                    isSettled = settled,
                    updatedAt = now
                )
            )
            val dp = DebtPaymentEntity(
                id = "dp-${UUID.randomUUID().toString().take(8)}",
                debtId = debt.id,
                principalAmount = principalPayment,
                interestAmount = interestPayment,
                accountId = resolvedAccountId,
                principalTransactionId = principalTxId,
                interestTransactionId = interestTxId,
                notes = notes.trim(),
                dateMillis = dateMillis,
                createdAt = now
            )
            dao.insertDebtPayment(dp)
            dao.markNetWorthSnapshotsStaleSince(dateMillis)
            dp
        }
        notifyDataMutated()
        return payment
    }

    suspend fun updateDebtPlanMetadata(
        debtId: String,
        annualInterestRateBps: Long,
        minimumMonthlyPayment: Long?,
        payoffPriorityOrder: Int,
        dueDateMillis: Long?,
        notes: String
    ): DebtEntity {
        val updated = db.withTransaction {
            require(annualInterestRateBps >= 0L) { "Bunga tahunan tidak boleh negatif." }
            if (minimumMonthlyPayment != null) {
                require(minimumMonthlyPayment > 0L) { "Cicilan minimum harus lebih dari Rp0." }
            }
            val existing = requireNotNull(dao.getDebtById(debtId)) { "Data utang/piutang tidak ditemukan." }
            require(!DebtCancelPolicy.isCancelled(existing)) { "Utang yang sudah dibatalkan tidak dapat diubah." }
            DebtCancelPolicy.userNotesBlockReason(notes)?.let { error(it) }
            val next = existing.copy(
                annualInterestRateBps = annualInterestRateBps,
                minimumMonthlyPayment = minimumMonthlyPayment,
                payoffPriorityOrder = payoffPriorityOrder.coerceAtLeast(1),
                dueDateMillis = dueDateMillis,
                notes = notes.trim(),
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertDebt(next)
            next
        }
        notifyDataMutated()
        return updated
    }

    /**
     * Cancel Debt (only when the debt has no payments at all). Atomic: origination tx void + debt row update + audit.
     * Any rejection (including the account overdraft guard of the void) rolls everything back. Repeat calls are rejected.
     */
    suspend fun cancelDebt(debtId: String, reason: String = "") {
        db.withTransaction {
            val debt = requireNotNull(dao.getDebtById(debtId)) { "Data utang/piutang tidak ditemukan." }
            val linked = dao.getTransactionsForDebt(debtId)
            val originationKey = "debtinit:$debtId"
            val others = linked.count { it.postingKey != originationKey && FinancialEngine.isActive(it) }
            DebtCancelPolicy.blockReason(debt, dao.countDebtPaymentsForDebt(debtId), others)?.let { error(it) }
            val origination = linked.firstOrNull { it.postingKey == originationKey && FinancialEngine.isActive(it) }
            if (origination != null) {
                voidTransaction(origination.id, "Batalkan utang: ${debt.counterpartyName}", allowUnlockReconciled = false, allowDebtOrigination = true)
            }
            val now = System.currentTimeMillis()
            dao.upsertDebt(DebtCancelPolicy.cancelled(debt, reason, now))
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "DEBT_CANCEL",
                    entityId = debtId,
                    summary = "Batalkan utang ${debt.counterpartyName} pokok semula ${debt.principalAmount}" + if (reason.isNotBlank()) ": $reason" else "",
                    timestamp = now
                )
            )
        }
        notifyDataMutated()
    }

    suspend fun deleteDebtIfUnused(debtId: String) {
        db.withTransaction {
            val existing = requireNotNull(dao.getDebtById(debtId)) { "Data utang/piutang tidak ditemukan." }
            val paymentCount = dao.countDebtPaymentsForDebt(debtId)
            val txCount = dao.countTransactionsForDebt(debtId)
            require(paymentCount == 0 && txCount == 0) {
                "Catatan utang '${existing.counterpartyName}' memiliki riwayat pembayaran/ledger sehingga tidak dapat dihapus."
            }
            dao.deleteDebtById(debtId)
        }
        notifyDataMutated()
    }

    // M02/M13: Recurring transactions & idempotent scheduler execution
    suspend fun saveRecurringTransaction(rec: RecurringTransactionEntity): RecurringTransactionEntity {
        val saved = db.withTransaction {
            require(rec.title.isNotBlank()) { "Judul transaksi berulang wajib diisi." }
            require(rec.amount > 0L) { "Nominal transaksi berulang harus lebih dari Rp0." }
            require(rec.type in PlanningEngine.RECURRING_SUPPORTED_TYPES) {
                "Tipe '${rec.type.name}' tidak dapat dijadwalkan berulang."
            }
            val acc = requireNotNull(dao.getAccountById(rec.accountId)) { "Akun tidak ditemukan." }
            require(acc.isActive && !acc.isArchived) {
                "Akun '${acc.name}' tidak aktif atau sudah diarsipkan."
            }
            if (rec.type == TransactionType.TRANSFER || rec.type == TransactionType.SAVINGS_TRANSFER) {
                val destId = requireNotNull(rec.destinationAccountId) { "Akun tujuan wajib diisi." }
                require(destId != rec.accountId) { "Akun tujuan transfer harus berbeda dari akun sumber." }
                val dest = requireNotNull(dao.getAccountById(destId)) { "Akun tujuan tidak ditemukan." }
                require(dest.isActive && !dest.isArchived) { "Akun tujuan '${dest.name}' tidak aktif atau diarsipkan." }
            }
            // New record: the anchor is the day the user chose for the first run (never inferred later).
            val withAnchor = rec.copy(
                anchorDay = if (rec.anchorDay in 1..31) rec.anchorDay else PlanningEngine.jakartaDayOfMonth(rec.nextRunMillis)
            )
            dao.upsertRecurring(withAnchor)
            withAnchor
        }
        notifyDataMutated()
        return saved
    }

    suspend fun processDueRecurringTransactions(nowMillis: Long = System.currentTimeMillis()): RecurringProcessingResult {
        var processed = 0
        var skipped = 0
        val failed = mutableListOf<String>()

        val activeList = dao.getActiveRecurring().filter { it.nextRunMillis <= nowMillis }
        for (rec in activeList) {
            val res = runCatchingCancellable {
                db.withTransaction {
                    val current = dao.getRecurringById(rec.id) ?: return@withTransaction false
                    if (!current.isActive || current.nextRunMillis > nowMillis) return@withTransaction false
                    val anchorDay = PlanningEngine.recurringAnchorDay(current)
                    val periodKey = PlanningEngine.computeRecurringPeriodKey(current.nextRunMillis, current.frequency)
                    val postingKey = "rec:${current.id}:$periodKey"
                    val nextMillis = PlanningEngine.computeNextRecurringMillis(
                        currentMillis = current.nextRunMillis,
                        frequency = current.frequency,
                        customDays = current.customIntervalDays,
                        anchorDayOfMonth = anchorDay
                    )

                    if (current.lastRunPeriodKey == periodKey || dao.getActiveTransactionByPostingKey(postingKey) != null) {
                        dao.upsertRecurring(current.copy(nextRunMillis = nextMillis, anchorDay = anchorDay))
                        return@withTransaction false
                    }

                    val acc = requireNotNull(dao.getAccountById(current.accountId)) { "Akun sumber tidak ditemukan." }
                    require(acc.isActive && !acc.isArchived) { "Akun '${acc.name}' tidak aktif." }
                    if (current.type == TransactionType.TRANSFER || current.type == TransactionType.SAVINGS_TRANSFER) {
                        val destId = requireNotNull(current.destinationAccountId)
                        val dest = requireNotNull(dao.getAccountById(destId)) { "Akun tujuan tidak ditemukan." }
                        require(dest.isActive && !dest.isArchived) { "Akun tujuan '${dest.name}' tidak aktif." }
                    }

                    val txId = "tx-${UUID.randomUUID().toString().take(8)}"
                    val tx = TransactionEntity(
                        id = txId,
                        type = current.type,
                        status = TransactionStatus.POSTED,
                        amount = current.amount,
                        accountId = current.accountId,
                        destinationAccountId = current.destinationAccountId,
                        categoryId = current.categoryId,
                        sourceName = "Jadwal Berulang",
                        description = current.title,
                        notes = current.notes,
                        dateMillis = current.nextRunMillis,
                        recurringId = current.id,
                        postingKey = postingKey,
                        createdAt = nowMillis,
                        updatedAt = nowMillis
                    )
                    dao.insertTransaction(tx)
                    val entries = FinancialEngine.buildLedgerEntries(tx)
                    dao.insertLedgerEntries(entries)
                    val newBal = syncAccountBalance(current.accountId)
                    val cashDelta = computeCashDelta(current.accountId, entries)
                    if (cashDelta < 0L) {
                        require(acc.allowOverdraft || newBal >= 0L) {
                            "Saldo akun '${acc.name}' tidak mencukupi untuk jadwal '${current.title}'."
                        }
                    }
                    current.destinationAccountId?.let { syncAccountBalance(it) }
                    dao.upsertRecurring(current.copy(nextRunMillis = nextMillis, lastRunPeriodKey = periodKey, anchorDay = anchorDay))
                    dao.markNetWorthSnapshotsStaleSince(current.nextRunMillis)
                    true
                }
            }
            if (res.isSuccess) {
                if (res.getOrDefault(false)) processed++ else skipped++
            } else {
                failed += rec.id
            }
        }
        if (processed > 0) notifyDataMutated()
        return RecurringProcessingResult(processed, skipped, failed)
    }

    // M17 & M18: Calendar custom events, Reminders & Emergency Fund Config
    suspend fun saveReminder(reminder: ReminderEntity): ReminderEntity {
        val saved = db.withTransaction {
            require(reminder.title.isNotBlank()) { "Judul pengingat wajib diisi." }
            val clean = reminder.copy(title = reminder.title.trim())
            dao.upsertReminder(clean)
            clean
        }
        notifyDataMutated()
        return saved
    }

    suspend fun setReminderCompleted(reminderId: String, completed: Boolean) {
        db.withTransaction {
            val existing = requireNotNull(dao.getReminderById(reminderId)) { "Pengingat tidak ditemukan." }
            dao.upsertReminder(existing.copy(isCompleted = completed))
        }
        notifyDataMutated()
    }

    suspend fun deleteReminder(reminderId: String) {
        db.withTransaction { dao.deleteReminderById(reminderId) }
        notifyDataMutated()
    }

    suspend fun setRecurringActive(recurringId: String, active: Boolean) {
        db.withTransaction {
            val existing = requireNotNull(dao.getRecurringById(recurringId)) { "Jadwal berulang tidak ditemukan." }
            dao.upsertRecurring(existing.copy(isActive = active))
        }
        notifyDataMutated()
    }

    suspend fun deleteRecurringTransaction(recurringId: String) {
        db.withTransaction { dao.deleteRecurringById(recurringId) }
        notifyDataMutated()
    }

    suspend fun saveCalendarCustomEvent(event: CalendarCustomEventEntity): CalendarCustomEventEntity {
        val saved = db.withTransaction {
            require(event.title.isNotBlank()) { "Judul agenda kalender wajib diisi." }
            val clean = event.copy(title = event.title.trim(), notes = event.notes.trim())
            dao.upsertCalendarCustomEvent(clean)
            clean
        }
        notifyDataMutated()
        return saved
    }

    suspend fun setCalendarCustomEventCompleted(eventId: String, completed: Boolean) {
        db.withTransaction {
            val existing = requireNotNull(dao.getCalendarCustomEventById(eventId)) { "Agenda kalender tidak ditemukan." }
            dao.upsertCalendarCustomEvent(existing.copy(isCompleted = completed))
        }
        notifyDataMutated()
    }

    suspend fun deleteCalendarCustomEvent(eventId: String) {
        db.withTransaction { dao.deleteCalendarCustomEventById(eventId) }
        notifyDataMutated()
    }

    suspend fun updateEmergencyFundConfig(
        targetMonths: Int,
        linkedGoalId: String?,
        essentialCategoryIdsCsv: String,
        monthlyTargetContribution: Long?
    ): EmergencyFundConfigEntity {
        val updated = db.withTransaction {
            val cfg = EmergencyFundConfigEntity(
                id = "singleton",
                targetMonths = targetMonths.coerceIn(1, 36),
                linkedGoalId = linkedGoalId?.takeIf { it.isNotBlank() },
                essentialCategoryIdsCsv = PlanningEngine.normalizeEssentialCategoryCsv(essentialCategoryIdsCsv),
                monthlyTargetContribution = monthlyTargetContribution?.takeIf { it > 0L },
                updatedAt = System.currentTimeMillis()
            )
            dao.saveEmergencyFundConfig(cfg)
            cfg
        }
        notifyDataMutated()
        return updated
    }

    // M10: Atomic import commit from validated TabularImportEngine drafts
    suspend fun commitImportedTransactions(
        drafts: List<ImportedTransactionDraft>,
        targetAccountId: String,
        skipDuplicates: Boolean = true
    ): Int {
        val rowsToImport = if (skipDuplicates) drafts.filterNot { it.isDuplicate } else drafts
        if (rowsToImport.isEmpty()) return 0

        val committedCount = db.withTransaction {
            val account = requireNotNull(dao.getAccountById(targetAccountId)) {
                "Akun tujuan impor tidak ditemukan."
            }
            require(account.isActive && !account.isArchived) {
                "Akun '${account.name}' tidak aktif atau sudah diarsipkan."
            }
            var earliestDate = Long.MAX_VALUE
            val now = System.currentTimeMillis()
            for (d in rowsToImport) {
                require(d.type in TransactionDirection.IMPORTABLE_TYPES) {
                    "Tipe '${d.type.name}' pada baris #${d.rowNumber} tidak dapat diimpor (memerlukan catatan tertaut)."
                }
                require(d.amount > 0L) { "Nominal impor baris #${d.rowNumber} harus lebih dari Rp0." }
                require(d.description.isNotBlank()) { "Deskripsi impor baris #${d.rowNumber} wajib diisi." }
                if (d.dateMillis < earliestDate) earliestDate = d.dateMillis
                val txId = "tx-${UUID.randomUUID().toString().take(8)}"
                val tx = TransactionEntity(
                    id = txId,
                    type = d.type,
                    status = TransactionStatus.POSTED,
                    amount = d.amount,
                    accountId = targetAccountId,
                    categoryId = d.categoryId ?: if (d.type == TransactionType.INCOME) "cat-inc-other" else "cat-exp-other",
                    sourceName = "Impor Tabular",
                    description = d.description,
                    notes = d.notes,
                    dateMillis = d.dateMillis,
                    postingKey = "imp:$txId:${d.rowNumber}",
                    createdAt = now,
                    updatedAt = now
                )
                dao.insertTransaction(tx)
                dao.insertLedgerEntries(FinancialEngine.buildLedgerEntries(tx))
            }
            val newBal = syncAccountBalance(targetAccountId)
            require(account.allowOverdraft || newBal >= 0L) {
                "Impor ditolak: saldo akhir akun '${account.name}' akan menjadi negatif (overdraft dinonaktifkan)."
            }
            if (earliestDate != Long.MAX_VALUE) {
                dao.markNetWorthSnapshotsStaleSince(earliestDate)
            }
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_IMPORT",
                    entityId = targetAccountId,
                    summary = "Impor ${rowsToImport.size} transaksi ke ${account.name}",
                    timestamp = now
                )
            )
            rowsToImport.size
        }
        notifyDataMutated()
        return committedCount
    }

    // M11: Full Backup Export (single consistent Room snapshot) & Pre-Validated Atomic Restore
    suspend fun buildBackupEnvelope(passphrase: String? = null): BackupExportResult {
        val now = System.currentTimeMillis()
        val payload = db.withTransaction {
            val allAccounts = dao.getAllAccounts()
            val accounts = allAccounts.filterNot { it.isDemo }
            val demoAccountIds = allAccounts.filter { it.isDemo }.mapTo(HashSet()) { it.id }

            val transactions = dao.getAllTransactions().filterNot { it.isDemo || it.accountId in demoAccountIds }
            val txIds = transactions.mapTo(HashSet()) { it.id }
            val ledgerEntries = dao.getAllLedgerEntries().filter { it.transactionId in txIds }
            val attachments = dao.getAllAttachments().filter { it.transactionId in txIds }

            val budgets = dao.getAllBudgets().filterNot { it.isDemo }
            val budgetIds = budgets.mapTo(HashSet()) { it.id }
            val budgetPeriods = dao.getAllBudgetPeriods().filter { it.budgetId in budgetIds }

            val savingsGoals = dao.getAllSavingsGoals().filterNot { it.isDemo }
            val goalIds = savingsGoals.mapTo(HashSet()) { it.id }
            val savingsContributions = dao.getAllSavingsContributions()
                .filter { !it.isDemo && it.goalId in goalIds }

            val debts = dao.getAllDebts().filterNot { it.isDemo || it.accountId in demoAccountIds }
            val debtIds = debts.mapTo(HashSet()) { it.id }
            val debtPayments = dao.getAllDebtPayments()
                .filter { !it.isDemo && it.debtId in debtIds && it.accountId !in demoAccountIds }

            val subs = dao.getAllSubscriptions().filterNot { it.isDemo || it.accountId in demoAccountIds }
            val subIds = subs.mapTo(HashSet()) { it.id }

            val recurring = dao.getAllRecurringTransactions()
                .filterNot { it.isDemo || it.accountId in demoAccountIds }
            val reminders = dao.getAllReminders().filterNot { it.isDemo }
            val calendarEvents = dao.getAllCalendarCustomEvents().filterNot { it.isDemo }
            val netWorthSnaps = dao.getAllNetWorthSnapshots().filterNot { it.isDemo }
            val auditLogs = dao.getAllAuditLogs()
            val settings = dao.getSettings()
            val efConfig = dao.getEmergencyFundConfig()

            FinoraBackupPayload(
                schemaVersion = 4,
                exportedAt = now,
                accounts = accounts.map {
                    BackupAccountDto(it.id, it.name, it.type, it.openingBalance, it.cachedBalance, it.currency, it.description, it.icon, it.colorHex, it.isActive, it.isArchived, it.allowOverdraft, false, it.createdAt, it.updatedAt)
                },
                categories = dao.getAllCategories().map {
                    BackupCategoryDto(it.id, it.name, it.kind, it.parentId, it.icon, it.colorHex, it.isDefault, it.isArchived, it.createdAt)
                },
                transactions = transactions.map {
                    BackupTransactionDto(it.id, it.type, it.status, it.amount, it.adjustmentSign, it.accountId, it.destinationAccountId, it.categoryId, it.subcategoryId, it.debtId, it.savingsGoalId, it.parentTransactionId, it.subscriptionBillId, it.sourceName, it.description, it.notes, it.dateMillis, it.attachmentId, it.recurringId, it.postingKey, it.reconciledAt, false, it.createdAt, it.updatedAt)
                },
                ledgerEntries = ledgerEntries.map {
                    BackupLedgerEntryDto(it.id, it.transactionId, it.postingKey, it.side, it.kind, it.accountId, it.debtId, it.savingsGoalId, it.categoryId, it.amount, it.dateMillis, it.isReversed, it.reversedByTxId, it.createdAt)
                },
                budgets = budgets.map {
                    BackupBudgetDto(it.id, it.name, it.categoryId, it.periodType, it.limitAmount, it.startDateMillis, it.endDateMillis, it.warningThresholdsCsv, it.isActive, false, it.createdAt, it.updatedAt)
                },
                budgetPeriods = budgetPeriods.map {
                    BackupBudgetPeriodDto(it.id, it.budgetId, it.periodKey, it.limitAmount, it.spentAmount, it.updatedAt)
                },
                savingsGoals = savingsGoals.map {
                    BackupSavingsGoalDto(it.id, it.name, it.category, it.targetAmount, it.currentAmount, it.linkedAccountId, it.targetDateMillis, it.isVirtualAllocation, it.notes, it.colorHex, it.isCompleted, false, it.createdAt, it.updatedAt)
                },
                savingsContributions = savingsContributions.map {
                    BackupSavingsContributionDto(it.id, it.goalId, it.transactionId, it.kind, it.mode, it.amount, it.sourceAccountId, it.destinationAccountId, it.notes, it.dateMillis, false, it.createdAt)
                },
                debts = debts.map {
                    BackupDebtDto(it.id, it.direction, it.counterpartyName, it.counterpartyContact, it.principalAmount, it.paidPrincipalAmount, it.interestPaidOrReceived, it.annualInterestRateBps, it.minimumMonthlyPayment, it.payoffPriorityOrder, it.accountId, it.dueDateMillis, it.installmentCount, it.notes, it.isSettled, false, it.createdAt, it.updatedAt)
                },
                debtPayments = debtPayments.map {
                    BackupDebtPaymentDto(it.id, it.debtId, it.principalAmount, it.interestAmount, it.accountId, it.principalTransactionId, it.interestTransactionId, it.notes, it.dateMillis, false, it.createdAt)
                },
                recurringTransactions = recurring.map {
                    BackupRecurringDto(it.id, it.title, it.type, it.amount, it.accountId, it.destinationAccountId, it.categoryId, it.frequency, it.customIntervalDays, it.nextRunMillis, it.lastRunPeriodKey, it.isActive, it.notes, false, it.createdAt, PlanningEngine.recurringAnchorDay(it))
                },
                reminders = reminders.map {
                    BackupReminderDto(it.id, it.title, it.kind, it.dueDateMillis, it.amount, it.relatedId, it.isCompleted, it.isEnabled, false, it.createdAt)
                },
                subscriptions = subs.map {
                    BackupSubscriptionDto(it.id, it.name, it.kind, it.amount, it.cycle, it.customIntervalDays, it.accountId, it.categoryId, it.nextDueMillis, it.reminderDaysBefore, it.lastPaidCycleKey, it.isAutoReminderEnabled, it.isActive, it.notes, false, it.createdAt, it.updatedAt, PlanningEngine.subscriptionAnchorDay(it), it.snoozedUntilMillis)
                },
                subscriptionPriceHistory = dao.getAllSubscriptionPriceHistory().filter { it.subscriptionId in subIds }.map {
                    BackupSubscriptionPriceHistoryDto(it.id, it.subscriptionId, it.oldAmount, it.newAmount, it.effectiveAt, it.reason)
                },
                subscriptionPayments = dao.getAllSubscriptionPayments().filter { it.subscriptionId in subIds }.map {
                    BackupSubscriptionPaymentDto(it.id, it.subscriptionId, it.cycleKey, it.amount, it.transactionId, it.accountId, it.paidAt)
                },
                calendarCustomEvents = calendarEvents.map {
                    BackupCalendarEventDto(it.id, it.title, it.dateMillis, it.amount, it.kind, it.notes, it.isCompleted, false, it.createdAt)
                },
                emergencyFundConfig = efConfig?.let {
                    BackupEmergencyFundConfigDto(it.id, it.targetMonths, it.linkedGoalId, it.essentialCategoryIdsCsv, it.monthlyTargetContribution, it.updatedAt)
                },
                netWorthSnapshots = netWorthSnaps.map {
                    BackupNetWorthSnapshotDto(it.id, it.periodKey, it.timestamp, it.totalCash, it.totalReceivables, it.totalAssets, it.totalLiabilities, it.netWorth, it.kind, it.isStale, false)
                },
                attachments = attachments.map {
                    BackupAttachmentDto(it.id, it.transactionId, it.fileName, it.mimeType, it.sizeBytes, it.localUri, it.createdAt)
                },
                auditLogs = auditLogs.map {
                    BackupAuditLogDto(it.id, it.action, it.entityId, it.summary, it.timestamp)
                },
                settings = settings?.let {
                    BackupSettingsDto(it.hasCompletedOnboarding, it.themeMode, it.dateFormat, it.firstDayOfWeek, it.defaultAccountId, it.hideAmounts, it.screenshotPrivacyEnabled, it.notificationsEnabled, it.scheduledBackupEnabled, it.scheduledBackupTreeUri)
                }
            )
        }

        val payloadJson = FinoraBackupCodec.encodePayload(payload)
        val checksum = BackupCryptoManager.sha256Hex(payloadJson.toByteArray(Charsets.UTF_8))
        val envelope = BackupCryptoManager.createEnvelope(payloadJson, passphrase)
        val recordCount = payload.accounts.size + payload.transactions.size + payload.subscriptions.size +
            payload.debts.size + payload.savingsGoals.size
        return BackupExportResult(
            envelopeJson = envelope,
            checksumSha256 = checksum,
            recordCount = recordCount,
            encrypted = !passphrase.isNullOrBlank()
        )
    }

    suspend fun recordBackupMetadata(
        fileName: String,
        status: String,
        checksumSha256: String,
        recordCount: Int,
        encrypted: Boolean,
        notes: String
    ) {
        dao.insertBackupMetadata(
            BackupMetadataEntity(
                id = "bkp-${UUID.randomUUID().toString().take(8)}",
                fileName = fileName,
                createdAt = System.currentTimeMillis(),
                encrypted = encrypted,
                checksumSha256 = checksumSha256,
                schemaVersion = 4,
                recordCount = recordCount,
                status = status,
                notes = notes
            )
        )
    }

    suspend fun exportBackupEnvelope(passphrase: String? = null, fileName: String = "manual-backup.finora.json"): BackupExportResult {
        val result = buildBackupEnvelope(passphrase)
        recordBackupMetadata(
            fileName = fileName,
            status = "SUCCESS",
            checksumSha256 = result.checksumSha256,
            recordCount = result.recordCount,
            encrypted = result.encrypted,
            notes = "Cadangan terverifikasi SHA-256"
        )
        return result
    }

    /**
     * Validates decryption, SHA-256 checksum, schema compatibility, and ledger reconciliation
     * BEFORE touching existing Room tables. Any failure aborts cleanly without data loss.
     */
    suspend fun restoreBackupEnvelope(
        rawEnvelopeJson: String,
        passphrase: String? = null,
        confirmReplaceExisting: Boolean
    ): Result<BackupRestoreResult> {
        val result = runCatchingCancellable {
            require(confirmReplaceExisting) {
                "Konfirmasi eksplisit diperlukan sebelum mengganti data yang ada."
            }
            val plainPayload = BackupCryptoManager.validateAndDecrypt(rawEnvelopeJson, passphrase).getOrThrow()
            val decoded = FinoraBackupCodec.decodeAndValidate(plainPayload).getOrThrow()

            db.withTransaction {
                val existingSettings = dao.getSettings()
                dao.deleteAllLedgerEntries()
                dao.deleteAllAttachments()
                dao.deleteAllSubscriptionPayments()
                dao.deleteAllSubscriptionPriceHistory()
                dao.deleteAllSubscriptions()
                dao.deleteAllTransactions()
                dao.deleteAllBudgetPeriods()
                dao.deleteAllBudgets()
                dao.deleteAllSavingsContributions()
                dao.deleteAllSavingsGoals()
                dao.deleteAllDebtPayments()
                dao.deleteAllDebts()
                dao.deleteAllRecurringTransactions()
                dao.deleteAllReminders()
                dao.deleteAllCalendarCustomEvents()
                dao.deleteAllNetWorthSnapshots()
                dao.deleteAllAuditLogs()
                dao.deleteAllAccounts()
                dao.deleteAllCategories()

                val categoriesToInsert = decoded.categories.ifEmpty {
                    DefaultSeedData.defaultCategories(System.currentTimeMillis())
                }
                dao.insertCategories(categoriesToInsert)
                decoded.accounts.forEach { dao.insertAccountStrict(it) }
                decoded.transactions.forEach { dao.insertTransaction(it) }
                if (decoded.ledgerEntries.isNotEmpty()) {
                    dao.insertLedgerEntries(decoded.ledgerEntries)
                }
                if (decoded.attachments.isNotEmpty()) {
                    dao.insertAttachments(decoded.attachments)
                }
                decoded.budgets.forEach { dao.insertBudgetStrict(it) }
                decoded.budgetPeriods.forEach { dao.upsertBudgetPeriod(it) }
                decoded.savingsGoals.forEach { dao.insertSavingsGoalStrict(it) }
                decoded.savingsContributions.forEach { dao.insertSavingsContribution(it) }
                decoded.debts.forEach { dao.insertDebtStrict(it) }
                decoded.debtPayments.forEach { dao.insertDebtPayment(it) }
                decoded.recurringTransactions.forEach { dao.upsertRecurring(it) }
                decoded.reminders.forEach { dao.upsertReminder(it) }
                decoded.subscriptions.forEach { dao.insertSubscriptionStrict(it) }
                decoded.subscriptionPriceHistory.forEach { dao.insertSubscriptionPriceHistory(it) }
                decoded.subscriptionPayments.forEach { dao.insertSubscriptionPayment(it) }
                decoded.calendarCustomEvents.forEach { dao.upsertCalendarCustomEvent(it) }
                dao.saveEmergencyFundConfig(
                    decoded.emergencyFundConfig ?: DefaultSeedData.defaultEmergencyFundConfig(System.currentTimeMillis())
                )
                decoded.netWorthSnapshots.forEach { dao.upsertNetWorthSnapshot(it) }
                if (decoded.auditLogs.isNotEmpty()) {
                    dao.insertAuditLogs(decoded.auditLogs)
                }

                val restoredSettings = (existingSettings ?: DefaultSeedData.defaultSettings()).let { base ->
                    val s = decoded.settings
                    if (s != null) {
                        base.copy(
                            hasCompletedOnboarding = s.hasCompletedOnboarding,
                            themeMode = s.themeMode,
                            dateFormat = s.dateFormat,
                            firstDayOfWeek = s.firstDayOfWeek,
                            defaultAccountId = s.defaultAccountId,
                            hideAmounts = s.hideAmounts,
                            screenshotPrivacyEnabled = s.screenshotPrivacyEnabled,
                            notificationsEnabled = s.notificationsEnabled,
                            scheduledBackupEnabled = s.scheduledBackupEnabled,
                            scheduledBackupTreeUri = s.scheduledBackupTreeUri,
                            demoDataActive = false,
                            schemaVersion = 4
                        )
                    } else {
                        base.copy(demoDataActive = false, schemaVersion = 4)
                    }
                }
                dao.saveSettings(restoredSettings)
                require(db.verifyDatabaseIntegrity()) { "PRAGMA integrity_check gagal setelah restore." }
                dao.insertAuditLog(
                    AuditLogEntity(
                        id = "aud-${UUID.randomUUID().toString().take(8)}",
                        action = "BACKUP_RESTORE",
                        entityId = "singleton",
                        summary = "Restore cadangan v${decoded.schemaVersion}: ${decoded.accounts.size} akun, ${decoded.transactions.size} transaksi",
                        timestamp = System.currentTimeMillis()
                    )
                )
            }

            BackupRestoreResult(
                schemaVersion = decoded.schemaVersion,
                accountsRestored = decoded.accounts.size,
                transactionsRestored = decoded.transactions.size,
                subscriptionsRestored = decoded.subscriptions.size
            )
        }
        if (result.isSuccess) notifyDataMutated()
        return result
    }

    suspend fun clearDemoData() {
        db.withTransaction {
            dao.deleteDemoTransactions()
            dao.deleteDemoSavingsContributions()
            dao.deleteDemoSavingsGoals()
            dao.deleteDemoDebtPayments()
            dao.deleteDemoDebts()
            dao.deleteDemoBudgets()
            dao.deleteDemoRecurring()
            dao.deleteDemoReminders()
            dao.deleteDemoSubscriptions()
            dao.deleteDemoCalendarEvents()
            dao.deleteDemoNetWorthSnapshots()
            dao.deleteDemoAccounts()
            val cur = dao.getSettings() ?: DefaultSeedData.defaultSettings()
            dao.saveSettings(cur.copy(demoDataActive = false))
        }
        notifyDataMutated()
    }

    suspend fun recordTransaction(tx: TransactionEntity): TransactionEntity {
        val saved = db.withTransaction {
            require(tx.amount > 0L) { "Nominal harus lebih dari Rp0." }
            val sourceAccount = requireNotNull(dao.getAccountById(tx.accountId)) {
                "Akun sumber tidak ditemukan."
            }
            require(sourceAccount.isActive && !sourceAccount.isArchived) {
                "Akun '${sourceAccount.name}' tidak aktif atau sudah diarsipkan."
            }
            if (tx.type == TransactionType.TRANSFER || tx.type == TransactionType.SAVINGS_TRANSFER) {
                val destId = tx.destinationAccountId
                require(destId != null && destId != tx.accountId) {
                    "Akun tujuan transfer harus berbeda dari akun sumber."
                }
                val destAccount = requireNotNull(dao.getAccountById(destId)) {
                    "Akun tujuan transfer tidak ditemukan."
                }
                require(destAccount.isActive && !destAccount.isArchived) {
                    "Akun tujuan '${destAccount.name}' tidak aktif atau sudah diarsipkan."
                }
            }
            if (tx.type == TransactionType.REFUND) {
                validateRefundParentInTransaction(
                    refundId = tx.id,
                    parentId = tx.parentTransactionId,
                    refundAmount = tx.amount
                )
            }
            dao.insertTransaction(tx)
            val entries = FinancialEngine.buildLedgerEntries(tx)
            dao.insertLedgerEntries(entries)

            val newSourceBalance = syncAccountBalance(tx.accountId)
            val sourceCashDelta = computeCashDelta(tx.accountId, entries)
            if (sourceCashDelta < 0L) {
                require(sourceAccount.allowOverdraft || newSourceBalance >= 0L) {
                    "Saldo akun '${sourceAccount.name}' tidak mencukupi (overdraft dinonaktifkan)."
                }
            }

            tx.destinationAccountId?.let { syncAccountBalance(it) }
            dao.markNetWorthSnapshotsStaleSince(tx.dateMillis)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_CREATE",
                    entityId = tx.id,
                    summary = "${tx.type}: ${tx.description} (${tx.amount})",
                    timestamp = System.currentTimeMillis()
                )
            )
            tx
        }
        notifyDataMutated()
        return saved
    }

    suspend fun recordRefund(
        parentTransactionId: String?,
        amount: Long,
        accountId: String,
        categoryId: String? = null,
        description: String? = null,
        notes: String = "",
        dateMillis: Long = System.currentTimeMillis()
    ): TransactionEntity {
        val saved = db.withTransaction {
            require(amount > 0L) { "Nominal refund harus lebih besar dari Rp0." }
            val account = requireNotNull(dao.getAccountById(accountId)) {
                "Akun tujuan refund tidak ditemukan."
            }
            require(account.isActive && !account.isArchived) {
                "Akun '${account.name}' tidak aktif atau sudah diarsipkan."
            }

            val parent = validateRefundParentInTransaction(
                refundId = null,
                parentId = parentTransactionId,
                refundAmount = amount
            )
            val resolvedCategory = parent.categoryId ?: (categoryId ?: "cat-exp-other")
            var resolvedDesc = description?.trim().orEmpty()
            if (resolvedDesc.isEmpty()) resolvedDesc = "Refund: ${parent.description}"
            val resolvedParentId = parent.id

            val now = System.currentTimeMillis()
            val txId = "tx-${UUID.randomUUID().toString().take(8)}"
            val tx = TransactionEntity(
                id = txId,
                type = TransactionType.REFUND,
                status = TransactionStatus.POSTED,
                amount = amount,
                accountId = accountId,
                categoryId = resolvedCategory,
                parentTransactionId = resolvedParentId,
                sourceName = "Refund",
                description = resolvedDesc.ifEmpty { "Pengembalian Dana (Refund)" },
                notes = notes.trim(),
                dateMillis = dateMillis,
                postingKey = "ref:$txId",
                createdAt = now,
                updatedAt = now
            )
            dao.insertTransaction(tx)
            dao.insertLedgerEntries(FinancialEngine.buildLedgerEntries(tx))
            syncAccountBalance(accountId)
            dao.markNetWorthSnapshotsStaleSince(dateMillis)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_REFUND",
                    entityId = txId,
                    summary = "Refund $amount untuk ${tx.description}",
                    timestamp = now
                )
            )
            tx
        }
        notifyDataMutated()
        return saved
    }

    /**
     * Reverses prior ledger entries atomically before applying edited values,
     * generating collision-free UUID ledger entry IDs and validating account & refund invariants.
     */
    suspend fun editTransaction(updated: TransactionEntity, allowUnlockReconciled: Boolean = false) {
        db.withTransaction {
            require(updated.amount > 0L) { "Nominal transaksi harus lebih dari Rp0." }
            val existing = requireNotNull(dao.getTransactionById(updated.id)) { "Transaksi tidak ditemukan." }
            require(existing.status != TransactionStatus.REVERSED && existing.status != TransactionStatus.VOIDED) {
                "Transaksi dengan status ${existing.status.name} tidak dapat diedit."
            }
            if (existing.status == TransactionStatus.RECONCILED && !allowUnlockReconciled) {
                error("Transaksi sudah direkonsiliasi.")
            }

            val childRefunds = dao.getActiveRefundsForParent(existing.id)
            if (childRefunds.isNotEmpty()) {
                require(updated.type == TransactionType.EXPENSE || updated.type == TransactionType.DEBT_INTEREST_PAID) {
                    "Tipe transaksi tidak dapat diubah karena sudah memiliki refund tertaut."
                }
                val alreadyRefunded = childRefunds.sumOf { it.amount }
                require(updated.amount >= alreadyRefunded) {
                    "Nominal transaksi tidak boleh lebih kecil dari total refund ($alreadyRefunded)."
                }
            }

            if (existing.type == TransactionType.REFUND || updated.type == TransactionType.REFUND) {
                require(existing.type == TransactionType.REFUND && updated.type == TransactionType.REFUND) {
                    "Tipe REFUND tidak dapat diubah ke atau dari tipe transaksi lain."
                }
                validateRefundParentInTransaction(
                    refundId = existing.id,
                    parentId = updated.parentTransactionId,
                    refundAmount = updated.amount
                )
            }

            val sourceAccount = requireNotNull(dao.getAccountById(updated.accountId)) {
                "Akun sumber tidak ditemukan."
            }
            require(sourceAccount.isActive && !sourceAccount.isArchived) {
                "Akun '${sourceAccount.name}' tidak aktif atau sudah diarsipkan."
            }
            if (updated.type == TransactionType.TRANSFER || updated.type == TransactionType.SAVINGS_TRANSFER) {
                val destId = updated.destinationAccountId
                require(destId != null && destId != updated.accountId) {
                    "Akun tujuan transfer harus berbeda dari akun sumber."
                }
                val destAccount = requireNotNull(dao.getAccountById(destId)) {
                    "Akun tujuan transfer tidak ditemukan."
                }
                require(destAccount.isActive && !destAccount.isArchived) {
                    "Akun tujuan '${destAccount.name}' tidak aktif atau sudah diarsipkan."
                }
            }

            val affectedAccountIds = listOfNotNull(
                existing.accountId,
                existing.destinationAccountId,
                updated.accountId,
                updated.destinationAccountId
            ).distinct()
            val preEditBalances = affectedAccountIds.associateWith { dao.computeAccountBalanceFromLedger(it) }

            val reversalId = "rev-${UUID.randomUUID()}"
            dao.markLedgerEntriesReversed(existing.id, reversalId)
            val saved = updated.copy(
                status = TransactionStatus.EDITED,
                reconciledAt = null,
                updatedAt = System.currentTimeMillis()
            )
            dao.updateTransaction(saved)
            if (saved.type == TransactionType.REFUND) {
                val newParentId = requireNotNull(saved.parentTransactionId)
                val newParent = requireNotNull(dao.getTransactionById(newParentId))
                val newParentRefundTotal = dao.getActiveRefundsForParent(newParentId).sumOf { it.amount }
                require(newParentRefundTotal <= newParent.amount) {
                    "Total refund pada transaksi asal baru melebihi batas nominal."
                }
                val oldParentId = existing.parentTransactionId
                if (!oldParentId.isNullOrBlank() && oldParentId != newParentId) {
                    val oldParent = dao.getTransactionById(oldParentId)
                    if (oldParent != null && FinancialEngine.isActive(oldParent)) {
                        val oldParentRefundTotal = dao.getActiveRefundsForParent(oldParentId).sumOf { it.amount }
                        require(oldParentRefundTotal <= oldParent.amount) {
                            "Total refund pada transaksi asal lama tidak konsisten."
                        }
                    }
                }
            }
            val freshEntries = FinancialEngine.buildLedgerEntries(saved).map {
                it.copy(id = "${it.id}-${UUID.randomUUID()}")
            }
            dao.insertLedgerEntries(freshEntries)

            for (accountId in affectedAccountIds) {
                val newBal = syncAccountBalance(accountId)
                val preBal = preEditBalances[accountId] ?: 0L
                if (newBal < 0L && newBal < preBal) {
                    val acc = requireNotNull(dao.getAccountById(accountId)) { "Akun tidak ditemukan." }
                    require(acc.allowOverdraft) {
                        "Saldo akun '${acc.name}' tidak mencukupi (overdraft dinonaktifkan)."
                    }
                }
            }

            dao.markNetWorthSnapshotsStaleSince(minOf(existing.dateMillis, saved.dateMillis))
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_EDIT_REVERSAL",
                    entityId = saved.id,
                    summary = "Edit ${saved.description}: ${existing.amount} -> ${saved.amount}",
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        notifyDataMutated()
    }

    /**
     * "Delete" entry point. Transactions that have affected accounting (they own ledger rows) are VOIDED, never
     * physically removed (product decision 4.2). Only a row that never produced any ledger entry is physically deleted.
     */
    suspend fun deleteTransaction(txId: String, allowUnlockReconciled: Boolean = false) {
        val hasLedger = db.withTransaction { dao.countLedgerEntriesForTransaction(txId) > 0 }
        if (hasLedger) {
            voidTransaction(txId, "Dihapus pengguna", allowUnlockReconciled)
            return
        }
        db.withTransaction {
            val existing = requireNotNull(dao.getTransactionById(txId)) { "Transaksi tidak ditemukan." }
            require(dao.getAllRefundsForParent(txId).isEmpty()) {
                "Transaksi memiliki refund tertaut dan tidak dapat dihapus fisik."
            }
            dao.deleteTransactionById(txId)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_DELETE",
                    entityId = txId,
                    summary = "Hapus fisik transaksi ${existing.description} (tidak pernah memengaruhi pembukuan)",
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        notifyDataMutated()
    }

    /**
     * Atomically VOIDS a transaction: row, audit trail and refund links are preserved; ledger rows are flagged
     * reversed with [VoidPolicy.voidMarker]; active child refunds are voided with [VoidPolicy.cascadeMarker]
     * so a voided parent never keeps an active refund. Overdraft protection applies to every touched account.
     */
    /**
     * Reverses (void) or restores (unvoid) the debt / savings goal / bill-cycle state linked to [tx], inside the
     * caller's Room transaction. Any rejection throws, rolling back the whole void/unvoid (no partial state).
     */
    private suspend fun applyLinkedChange(tx: TransactionEntity, now: Long, reverse: Boolean) {
        fun <T> unwrap(r: VoidPolicy.Linked<T>): T = when (r) {
            is VoidPolicy.Linked.Ok -> r.value
            is VoidPolicy.Linked.Rejected -> error(r.reason)
        }
        tx.debtId?.let { id ->
            val debt = dao.getDebtById(id) ?: return@let
            val updated = unwrap(if (reverse) VoidPolicy.debtAfterVoid(debt, tx, now) else VoidPolicy.debtAfterUnvoid(debt, tx, now))
            if (updated != debt) dao.upsertDebt(updated)
        }
        tx.savingsGoalId?.let { id ->
            val goal = dao.getSavingsGoalById(id) ?: return@let
            val withdrawal = dao.getSavingsContributionByTransactionId(tx.id)?.kind == "WITHDRAWAL"
            val updated = unwrap(
                if (reverse) VoidPolicy.goalAfterVoid(goal, tx.amount, withdrawal, now)
                else VoidPolicy.goalAfterUnvoid(goal, tx.amount, withdrawal, now)
            )
            dao.upsertSavingsGoal(updated)
        }
        tx.subscriptionBillId?.let { id ->
            val sub = dao.getSubscriptionById(id) ?: return@let
            val updated = unwrap(if (reverse) VoidPolicy.subscriptionAfterVoid(sub, tx, now) else VoidPolicy.subscriptionAfterUnvoid(sub, tx, now))
            dao.upsertSubscription(updated)
            if (reverse) {
                dao.deleteSubscriptionPaymentByTransactionId(tx.id)
            } else {
                dao.insertSubscriptionPayment(
                    SubscriptionPaymentEntity(
                        id = "subp-${UUID.randomUUID().toString().take(8)}",
                        subscriptionId = sub.id,
                        cycleKey = requireNotNull(VoidPolicy.cycleKeyOf(tx)),
                        amount = tx.amount,
                        transactionId = tx.id,
                        accountId = tx.accountId,
                        paidAt = now
                    )
                )
            }
        }
    }

    suspend fun voidTransaction(txId: String, reason: String = "", allowUnlockReconciled: Boolean = false, allowDebtOrigination: Boolean = false) {
        db.withTransaction {
            val existing = requireNotNull(dao.getTransactionById(txId)) { "Transaksi tidak ditemukan." }
            VoidPolicy.voidBlockReason(existing, allowDebtOrigination)?.let { error(it) }
            if (existing.status == TransactionStatus.RECONCILED && !allowUnlockReconciled) {
                error("Transaksi terkonsiliasi harus dibuka kunci terlebih dahulu.")
            }
            val cascade = VoidPolicy.cascadeTargets(existing, dao.getAllRefundsForParent(txId))
            if (cascade.any { it.status == TransactionStatus.RECONCILED } && !allowUnlockReconciled) {
                error("Refund tertaut sudah direkonsiliasi dan harus dibuka kunci terlebih dahulu.")
            }

            val touched = mutableSetOf<String>()
            for (t in listOf(existing) + cascade) {
                touched += t.accountId
                t.destinationAccountId?.let { touched += it }
            }
            val preBalances = touched.associateWith { dao.computeAccountBalanceFromLedger(it) }
            val now = System.currentTimeMillis()
            var earliest = existing.dateMillis

            for (refund in cascade) {
                if (refund.dateMillis < earliest) earliest = refund.dateMillis
                dao.markLedgerEntriesReversed(refund.id, VoidPolicy.cascadeMarker(txId))
                dao.updateTransaction(VoidPolicy.applyVoid(refund, now))
            }
            applyLinkedChange(existing, now, reverse = true)
            dao.markLedgerEntriesReversed(txId, VoidPolicy.voidMarker(txId))
            dao.updateTransaction(VoidPolicy.applyVoid(existing, now))

            for (accountId in touched) {
                val newBal = syncAccountBalance(accountId)
                val preBal = preBalances[accountId] ?: 0L
                if (newBal < 0L && newBal < preBal) {
                    val acc = requireNotNull(dao.getAccountById(accountId)) { "Akun tidak ditemukan." }
                    require(acc.allowOverdraft) {
                        "Pembatalan transaksi ditolak: saldo akun '${acc.name}' akan menjadi negatif (overdraft dinonaktifkan)."
                    }
                }
            }
            dao.markNetWorthSnapshotsStaleSince(earliest)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_VOID",
                    entityId = txId,
                    summary = "Void transaksi ${existing.description} (${existing.amount}) +${cascade.size} refund tertaut" +
                        if (reason.isNotBlank()) ": $reason" else "",
                    timestamp = now
                )
            )
        }
        notifyDataMutated()
    }

    /** Restores a VOIDED transaction only when [VoidPolicy.unvoidBlockReason] guarantees consistency. */
    suspend fun unvoidTransaction(txId: String) {
        db.withTransaction {
            val existing = requireNotNull(dao.getTransactionById(txId)) { "Transaksi tidak ditemukan." }
            val parent = existing.parentTransactionId?.let { dao.getTransactionById(it) }
            val otherRefundTotal = if (existing.type == TransactionType.REFUND && existing.parentTransactionId != null) {
                dao.getActiveRefundsForParent(existing.parentTransactionId!!)
                    .filter { it.id != existing.id }
                    .fold(0L) { acc, r -> FinancialEngine.safeAdd(acc, r.amount) }
            } else 0L
            val marker = VoidPolicy.voidMarker(txId)
            VoidPolicy.unvoidBlockReason(
                tx = existing,
                parent = parent,
                otherActiveRefundTotal = otherRefundTotal,
                activeDuplicatePostingKey = dao.getActiveTransactionByPostingKey(existing.postingKey) != null,
                hasRestorableLedger = dao.countLedgerEntriesByMarker(marker) > 0
            )?.let { error(it) }
            listOfNotNull(existing.accountId, existing.destinationAccountId).forEach { id ->
                val acc = requireNotNull(dao.getAccountById(id)) { "Akun tidak ditemukan." }
                require(acc.isActive && !acc.isArchived) { "Akun '${acc.name}' tidak aktif atau sudah diarsipkan." }
            }

            val cascadeMarker = VoidPolicy.cascadeMarker(txId)
            val cascadeIds = dao.getTransactionIdsByLedgerMarker(cascadeMarker)
            val touched = mutableSetOf<String>()
            touched += existing.accountId
            existing.destinationAccountId?.let { touched += it }
            for (cid in cascadeIds) dao.getTransactionById(cid)?.let { c ->
                touched += c.accountId
                c.destinationAccountId?.let { touched += it }
            }
            val preBalances = touched.associateWith { dao.computeAccountBalanceFromLedger(it) }
            val now = System.currentTimeMillis()

            applyLinkedChange(existing, now, reverse = false)
            dao.restoreLedgerEntriesByMarker(marker)
            dao.updateTransaction(existing.copy(status = TransactionStatus.POSTED, updatedAt = now))
            dao.restoreLedgerEntriesByMarker(cascadeMarker)
            for (cid in cascadeIds) dao.getTransactionById(cid)?.let { c ->
                dao.updateTransaction(c.copy(status = TransactionStatus.POSTED, updatedAt = now))
            }

            for (accountId in touched) {
                val newBal = syncAccountBalance(accountId)
                val preBal = preBalances[accountId] ?: 0L
                if (newBal < 0L && newBal < preBal) {
                    val acc = requireNotNull(dao.getAccountById(accountId)) { "Akun tidak ditemukan." }
                    require(acc.allowOverdraft) {
                        "Pemulihan transaksi ditolak: saldo akun '${acc.name}' akan menjadi negatif (overdraft dinonaktifkan)."
                    }
                }
            }
            dao.markNetWorthSnapshotsStaleSince(existing.dateMillis)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_UNVOID",
                    entityId = txId,
                    summary = "Pulihkan transaksi ${existing.description} (+${cascadeIds.size} refund tertaut)",
                    timestamp = now
                )
            )
        }
        notifyDataMutated()
    }

    // M16: Subscriptions & Bills
    suspend fun createSubscriptionBill(sub: SubscriptionBillEntity): SubscriptionBillEntity {
        val created = db.withTransaction {
            require(sub.name.isNotBlank()) { "Nama tagihan/langganan wajib diisi." }
            require(sub.amount > 0L) { "Nominal tagihan harus lebih dari Rp0." }
            val acc = requireNotNull(dao.getAccountById(sub.accountId)) { "Akun pembayaran tidak ditemukan." }
            require(acc.isActive && !acc.isArchived) {
                "Akun '${acc.name}' tidak aktif atau sudah diarsipkan."
            }
            dao.upsertSubscription(
                sub.copy(
                    name = sub.name.trim(),
                    notes = sub.notes.trim(),
                    anchorDay = if (sub.anchorDay in 1..31) sub.anchorDay else PlanningEngine.jakartaDayOfMonth(sub.nextDueMillis)
                )
            )
            sub
        }
        notifyDataMutated()
        return created
    }

    suspend fun setSubscriptionActive(subscriptionId: String, active: Boolean) {
        db.withTransaction {
            val existing = requireNotNull(dao.getSubscriptionById(subscriptionId)) { "Tagihan tidak ditemukan." }
            dao.upsertSubscription(existing.copy(isActive = active, updatedAt = System.currentTimeMillis()))
        }
        notifyDataMutated()
    }

    suspend fun deleteSubscriptionIfUnused(subscriptionId: String) {
        db.withTransaction {
            val existing = requireNotNull(dao.getSubscriptionById(subscriptionId)) { "Tagihan tidak ditemukan." }
            val payCount = dao.countSubscriptionPaymentsForSubscription(subscriptionId)
            val txCount = dao.countTransactionsForSubscription(subscriptionId)
            require(payCount == 0 && txCount == 0) {
                "Tagihan '${existing.name}' sudah memiliki riwayat pembayaran; nonaktifkan saja agar histori transaksi tetap utuh."
            }
            dao.deleteSubscriptionById(subscriptionId)
        }
        notifyDataMutated()
    }

    suspend fun updateSubscriptionAmount(subscriptionId: String, newAmount: Long, reason: String) {
        db.withTransaction {
            require(newAmount > 0L) { "Nominal baru harus lebih dari Rp0." }
            val existing = requireNotNull(dao.getSubscriptionById(subscriptionId)) { "Tagihan tidak ditemukan." }
            val now = System.currentTimeMillis()
            if (newAmount != existing.amount) {
                dao.insertSubscriptionPriceHistory(
                    SubscriptionPriceHistoryEntity(
                        id = "subh-${UUID.randomUUID().toString().take(8)}",
                        subscriptionId = existing.id,
                        oldAmount = existing.amount,
                        newAmount = newAmount,
                        effectiveAt = now,
                        reason = reason.ifBlank { "Penyesuaian tarif" }
                    )
                )
            }
            dao.upsertSubscription(existing.copy(amount = newAmount, updatedAt = now))
        }
        notifyDataMutated()
    }

    suspend fun markSubscriptionPaid(
        subscriptionId: String,
        overrideAccountId: String? = null,
        fromNotificationAction: Boolean = false,
        idempotencyKey: String? = null
    ): TransactionEntity {
        val paidTx = db.withTransaction {
            val idempAuditId = idempotencyKey?.takeIf { it.isNotBlank() }?.let {
                "aud-notif-${NotificationActionIdempotency.hashKey(it)}"
            }
            if (idempAuditId != null) {
                val priorLog = dao.getAuditLogById(idempAuditId)
                if (priorLog != null) {
                    val existingSub = dao.getSubscriptionById(subscriptionId)
                    val existingCycleKey = existingSub?.lastPaidCycleKey
                    if (existingSub != null && existingCycleKey != null) {
                        val existingTx = dao.getActiveTransactionByPostingKey("sub:${existingSub.id}:$existingCycleKey")
                        if (existingTx != null) return@withTransaction existingTx
                    }
                }
            }

            val sub = requireNotNull(dao.getSubscriptionById(subscriptionId)) { "Tagihan tidak ditemukan." }
            require(sub.isActive) { "Tagihan '${sub.name}' tidak aktif." }
            val cycleKey = PlanningEngine.computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle)
            val basePostingKey = "sub:${sub.id}:$cycleKey"
            // A voided payment keeps its posting key (unique index); a re-payment of the same cycle gets a suffix.
            var postingKey = basePostingKey
            var attempt = 1
            while (dao.countTransactionsByPostingKey(postingKey) > 0 && dao.getActiveTransactionByPostingKey(postingKey) == null) {
                attempt++
                postingKey = "$basePostingKey:r$attempt"
            }
            if (sub.lastPaidCycleKey == cycleKey || dao.getActiveTransactionByPostingKey(basePostingKey) != null) {
                error("Tagihan '${sub.name}' siklus $cycleKey sudah lunas.")
            }

            val accountId = overrideAccountId ?: sub.accountId
            val account = requireNotNull(dao.getAccountById(accountId)) { "Akun pembayaran tidak ditemukan." }
            require(account.isActive && !account.isArchived) {
                "Akun '${account.name}' tidak aktif atau sudah diarsipkan."
            }

            val now = System.currentTimeMillis()
            val txId = "tx-${UUID.randomUUID().toString().take(8)}"
            val tx = TransactionEntity(
                id = txId,
                type = TransactionType.EXPENSE,
                status = TransactionStatus.POSTED,
                amount = sub.amount,
                accountId = accountId,
                categoryId = sub.categoryId ?: "cat-exp-bills",
                subscriptionBillId = sub.id,
                sourceName = sub.name,
                description = "Pembayaran ${sub.name} ($cycleKey)",
                notes = sub.notes,
                dateMillis = now,
                postingKey = postingKey,
                createdAt = now,
                updatedAt = now
            )
            dao.insertTransaction(tx)
            dao.insertLedgerEntries(FinancialEngine.buildLedgerEntries(tx))
            val newBal = syncAccountBalance(accountId)
            require(account.allowOverdraft || newBal >= 0L) {
                "Saldo akun '${account.name}' tidak mencukupi untuk pembayaran '${sub.name}'."
            }

            dao.insertSubscriptionPayment(
                SubscriptionPaymentEntity(
                    id = "subp-${UUID.randomUUID().toString().take(8)}",
                    subscriptionId = sub.id,
                    cycleKey = cycleKey,
                    amount = sub.amount,
                    transactionId = txId,
                    accountId = accountId,
                    paidAt = now
                )
            )
            dao.upsertSubscription(
                PlanningEngine.advanceSubscriptionAfterPayment(sub, cycleKey, now)
            )
            dao.markNetWorthSnapshotsStaleSince(now)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = idempAuditId ?: "aud-${UUID.randomUUID().toString().take(8)}",
                    action = if (fromNotificationAction) "NOTIFICATION_ACTION" else "SUBSCRIPTION_PAY",
                    entityId = sub.id,
                    summary = "Bayar tagihan ${sub.name} siklus $cycleKey (${sub.amount})",
                    timestamp = now
                )
            )
            tx
        }
        notifyDataMutated()
        return paidTx
    }

    suspend fun snoozeSubscriptionOrReminder(
        targetKind: String,
        targetId: String,
        hours: Long = 24L,
        idempotencyKey: String? = null
    ) {
        db.withTransaction {
            val idempAuditId = idempotencyKey?.takeIf { it.isNotBlank() }?.let {
                "aud-notif-${NotificationActionIdempotency.hashKey(it)}"
            }
            if (idempAuditId != null && dao.getAuditLogById(idempAuditId) != null) {
                return@withTransaction
            }
            val delta = hours.coerceAtLeast(1L) * 3600L * 1000L
            val now = System.currentTimeMillis()
            if (targetKind == "SUBSCRIPTION") {
                val sub = dao.getSubscriptionById(targetId) ?: return@withTransaction
                dao.upsertSubscription(PlanningEngine.snoozeSubscription(sub, delta, now))
            } else {
                val rem = dao.getReminderById(targetId) ?: return@withTransaction
                dao.upsertReminder(rem.copy(dueDateMillis = rem.dueDateMillis + delta))
            }
            dao.insertAuditLog(
                AuditLogEntity(
                    id = idempAuditId ?: "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "NOTIFICATION_ACTION",
                    entityId = targetId,
                    summary = "Tunda $targetKind selama $hours jam",
                    timestamp = now
                )
            )
        }
        notifyDataMutated()
    }

    // M20: Capture Net Worth Snapshot
    suspend fun captureNetWorthSnapshot(nowMillis: Long = System.currentTimeMillis()): NetWorthSnapshotEntity {
        val snap = db.withTransaction {
            val accounts = dao.getAllAccounts()
            val debts = dao.getAllDebts()
            val entries = dao.getAllLedgerEntries()
            val pos = FinancialEngine.computeFinancialPosition(accounts, debts, entries)
            val periodKey = PlanningEngine.jakartaMonthKey(nowMillis)
            val entity = NetWorthSnapshotEntity(
                id = "nw-$periodKey",
                periodKey = periodKey,
                timestamp = nowMillis,
                totalCash = pos.totalOwnedBalances,
                totalReceivables = pos.totalReceivables,
                totalAssets = pos.totalAssets,
                totalLiabilities = pos.totalLiabilities,
                netWorth = pos.netWorth,
                kind = "ACTUAL",
                isStale = false
            )
            dao.upsertNetWorthSnapshot(entity)
            entity
        }
        notifyDataMutated()
        return snap
    }

    suspend fun runIntegrityAndReconciliation(): ReconciliationReport = db.withTransaction {
        val accounts = dao.getAllAccounts()
        val txs = dao.getAllTransactions()
        val entries = dao.getAllLedgerEntries()
        val debts = dao.getAllDebts()
        FinancialEngine.runReconciliationAudit(accounts, txs, entries, debts)
    }

    suspend fun recordAuditLog(action: String, entityId: String, summary: String) {
        db.withTransaction {
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = action,
                    entityId = entityId,
                    summary = summary,
                    timestamp = System.currentTimeMillis()
                )
            )
        }
    }

    internal suspend fun computeAccountBalanceSql(accountId: String): Long =
        dao.computeAccountBalanceFromLedger(accountId)

    private suspend fun syncAccountBalance(accountId: String): Long {
        val bal = dao.computeAccountBalanceFromLedger(accountId)
        dao.updateCachedBalance(accountId, bal, System.currentTimeMillis())
        return bal
    }

    private fun computeCashDelta(accountId: String, entries: List<LedgerEntryEntity>): Long {
        var delta = 0L
        for (le in entries) {
            if (!le.isReversed && le.kind == LedgerAccountKind.ASSET_CASH && le.accountId == accountId) {
                delta = if (le.side == LedgerSide.DEBIT) {
                    FinancialEngine.safeAdd(delta, le.amount)
                } else {
                    FinancialEngine.safeSub(delta, le.amount)
                }
            }
        }
        return delta
    }

    private suspend fun validateRefundParentInTransaction(
        refundId: String?,
        parentId: String?,
        refundAmount: Long
    ): TransactionEntity {
        val validParentId = requireNotNull(parentId?.takeIf { it.isNotBlank() }) {
            "Transaksi REFUND wajib memiliki parentTransactionId yang valid."
        }
        if (refundId != null) {
            require(validParentId != refundId) {
                "Transaksi REFUND tidak dapat menautkan dirinya sendiri sebagai parent."
            }
        }
        val parent = requireNotNull(dao.getTransactionById(validParentId)) {
            "Transaksi pengeluaran asal tidak ditemukan."
        }
        require(FinancialEngine.isActive(parent)) {
            "Transaksi asal sudah dibatalkan."
        }
        require(parent.type == TransactionType.EXPENSE || parent.type == TransactionType.DEBT_INTEREST_PAID) {
            "Refund hanya dapat ditautkan ke transaksi EXPENSE atau DEBT_INTEREST_PAID."
        }
        val otherRefunds = dao.getActiveRefundsForParent(parent.id)
            .filter { refundId == null || it.id != refundId }
            .fold(0L) { acc, r -> FinancialEngine.safeAdd(acc, r.amount) }
        val totalWithNew = FinancialEngine.safeAdd(otherRefunds, refundAmount)
        require(totalWithNew <= parent.amount) {
            "Total refund melebihi nominal transaksi asal."
        }
        return parent
    }

    private suspend fun notifyDataMutated() {
        runCatchingCancellable { onDataMutated?.invoke() }
    }
}
