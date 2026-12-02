package com.finora.finance.data.repository

import androidx.room.withTransaction
import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import com.finora.finance.notification.NotificationActionIdempotency
import java.util.UUID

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
    fun observeReminders() = dao.observeReminders()
    fun observeSubscriptions() = dao.observeSubscriptions()
    fun observeCalendarCustomEvents() = dao.observeCalendarCustomEvents()
    fun observeNetWorthSnapshots() = dao.observeNetWorthSnapshots()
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
     * Atomically deletes a transaction and any linked child REFUND transactions
     * while enforcing overdraft constraints on every affected account.
     */
    suspend fun deleteTransaction(txId: String, allowUnlockReconciled: Boolean = false) {
        db.withTransaction {
            val existing = requireNotNull(dao.getTransactionById(txId)) { "Transaksi tidak ditemukan." }
            if (existing.status == TransactionStatus.RECONCILED && !allowUnlockReconciled) {
                error("Transaksi terkonsiliasi harus dibuka kunci terlebih dahulu.")
            }

            val childRefunds = dao.getAllRefundsForParent(txId)
            if (childRefunds.any { it.status == TransactionStatus.RECONCILED } && !allowUnlockReconciled) {
                error("Refund tertaut sudah direkonsiliasi dan harus dibuka kunci terlebih dahulu.")
            }

            val affectedAccountIds = mutableSetOf<String>()
            affectedAccountIds += existing.accountId
            existing.destinationAccountId?.let { affectedAccountIds += it }
            for (refund in childRefunds) {
                affectedAccountIds += refund.accountId
                refund.destinationAccountId?.let { affectedAccountIds += it }
            }
            val preDeleteBalances = affectedAccountIds.associateWith { dao.computeAccountBalanceFromLedger(it) }

            var earliestDateMillis = existing.dateMillis
            for (refund in childRefunds) {
                if (refund.dateMillis < earliestDateMillis) earliestDateMillis = refund.dateMillis
                dao.deleteLedgerEntriesForTransaction(refund.id)
                dao.deleteTransactionById(refund.id)
            }

            dao.deleteLedgerEntriesForTransaction(txId)
            dao.deleteTransactionById(txId)

            for (accountId in affectedAccountIds) {
                val newBal = syncAccountBalance(accountId)
                val preBal = preDeleteBalances[accountId] ?: 0L
                if (newBal < 0L && newBal < preBal) {
                    val acc = requireNotNull(dao.getAccountById(accountId)) { "Akun tidak ditemukan." }
                    require(acc.allowOverdraft) {
                        "Penghapusan transaksi ditolak: saldo akun '${acc.name}' akan menjadi negatif (overdraft dinonaktifkan)."
                    }
                }
            }
            dao.markNetWorthSnapshotsStaleSince(earliestDateMillis)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_DELETE",
                    entityId = txId,
                    summary = "Hapus transaksi ${existing.description} (+${childRefunds.size} refund tertaut)",
                    timestamp = System.currentTimeMillis()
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
            dao.upsertSubscription(sub)
            sub
        }
        notifyDataMutated()
        return created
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
            val postingKey = "sub:${sub.id}:$cycleKey"
            if (sub.lastPaidCycleKey == cycleKey || dao.getActiveTransactionByPostingKey(postingKey) != null) {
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
                sub.copy(
                    lastPaidCycleKey = cycleKey,
                    nextDueMillis = PlanningEngine.computeNextDueMillis(sub.nextDueMillis, sub.cycle, sub.customIntervalDays),
                    updatedAt = now
                )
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
                dao.upsertSubscription(sub.copy(nextDueMillis = sub.nextDueMillis + delta, updatedAt = now))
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

    suspend fun runIntegrityAndReconciliation(): ReconciliationReport {
        val accounts = dao.getAllAccounts()
        val txs = dao.getAllTransactions()
        val entries = dao.getAllLedgerEntries()
        return FinancialEngine.runReconciliationAudit(accounts, txs, entries)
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
                delta += if (le.side == LedgerSide.DEBIT) le.amount else -le.amount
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
            .sumOf { it.amount }
        require(otherRefunds + refundAmount <= parent.amount) {
            "Total refund melebihi nominal transaksi asal."
        }
        return parent
    }

    private suspend fun notifyDataMutated() {
        runCatching { onDataMutated?.invoke() }
    }
}
