package com.finora.finance.data.repository

import androidx.room.withTransaction
import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import java.util.UUID

class FinoraRepository(private val db: FinoraDatabase) {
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

    suspend fun createAccount(
        name: String,
        type: AccountType,
        openingBalance: Long,
        allowOverdraft: Boolean = false
    ): AccountEntity = db.withTransaction {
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

    suspend fun recordTransaction(tx: TransactionEntity): TransactionEntity = db.withTransaction {
        require(tx.amount > 0L) { "Nominal harus lebih dari Rp0." }
        if (tx.type == TransactionType.TRANSFER || tx.type == TransactionType.SAVINGS_TRANSFER) {
            require(tx.destinationAccountId != null && tx.destinationAccountId != tx.accountId) {
                "Akun tujuan transfer harus berbeda dari akun sumber."
            }
        }
        dao.insertTransaction(tx)
        val entries = FinancialEngine.buildLedgerEntries(tx)
        dao.insertLedgerEntries(entries)
        syncAccountBalance(tx.accountId)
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

    suspend fun recordRefund(
        parentTransactionId: String?,
        amount: Long,
        accountId: String,
        categoryId: String? = null,
        description: String? = null,
        notes: String = "",
        dateMillis: Long = System.currentTimeMillis()
    ): TransactionEntity = db.withTransaction {
        require(amount > 0L) { "Nominal refund harus lebih besar dari Rp0." }
        var resolvedCategory = categoryId ?: "cat-exp-other"
        var resolvedDesc = description?.trim().orEmpty()

        if (parentTransactionId != null) {
            val parent = requireNotNull(dao.getTransactionById(parentTransactionId)) {
                "Transaksi pengeluaran asal tidak ditemukan."
            }
            require(FinancialEngine.isActive(parent)) { "Transaksi asal sudah dibatalkan." }
            require(parent.type == TransactionType.EXPENSE || parent.type == TransactionType.DEBT_INTEREST_PAID) {
                "Refund hanya dapat ditautkan ke pengeluaran."
            }
            val alreadyRefunded = dao.getAllTransactions()
                .filter { FinancialEngine.isActive(it) && it.type == TransactionType.REFUND && it.parentTransactionId == parent.id }
                .sumOf { it.amount }
            require(alreadyRefunded + amount <= parent.amount) {
                "Total refund melebihi nominal pengeluaran asal."
            }
            resolvedCategory = parent.categoryId ?: resolvedCategory
            if (resolvedDesc.isEmpty()) resolvedDesc = "Refund: ${parent.description}"
        }

        val now = System.currentTimeMillis()
        val txId = "tx-${UUID.randomUUID().toString().take(8)}"
        val tx = TransactionEntity(
            id = txId,
            type = TransactionType.REFUND,
            status = TransactionStatus.POSTED,
            amount = amount,
            accountId = accountId,
            categoryId = resolvedCategory,
            parentTransactionId = parentTransactionId,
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

    /**
     * Reverses prior ledger entries atomically before applying edited values.
     */
    suspend fun editTransaction(updated: TransactionEntity, allowUnlockReconciled: Boolean = false) =
        db.withTransaction {
            val existing = requireNotNull(dao.getTransactionById(updated.id)) { "Transaksi tidak ditemukan." }
            if (existing.status == TransactionStatus.RECONCILED && !allowUnlockReconciled) {
                error("Transaksi sudah direkonsiliasi.")
            }
            val reversalId = "rev-${UUID.randomUUID().toString().take(8)}"
            dao.markLedgerEntriesReversed(existing.id, reversalId)
            val saved = updated.copy(
                status = TransactionStatus.EDITED,
                reconciledAt = null,
                updatedAt = System.currentTimeMillis()
            )
            dao.updateTransaction(saved)
            val freshEntries = FinancialEngine.buildLedgerEntries(saved).map {
                it.copy(id = "${it.id}-${System.currentTimeMillis()}")
            }
            dao.insertLedgerEntries(freshEntries)
            syncAccountBalance(existing.accountId)
            existing.destinationAccountId?.let { syncAccountBalance(it) }
            syncAccountBalance(saved.accountId)
            saved.destinationAccountId?.let { syncAccountBalance(it) }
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

    suspend fun deleteTransaction(txId: String, allowUnlockReconciled: Boolean = false) =
        db.withTransaction {
            val existing = requireNotNull(dao.getTransactionById(txId)) { "Transaksi tidak ditemukan." }
            if (existing.status == TransactionStatus.RECONCILED && !allowUnlockReconciled) {
                error("Transaksi terkonsiliasi harus dibuka kunci terlebih dahulu.")
            }
            dao.deleteLedgerEntriesForTransaction(txId)
            dao.deleteTransactionById(txId)
            syncAccountBalance(existing.accountId)
            existing.destinationAccountId?.let { syncAccountBalance(it) }
            dao.markNetWorthSnapshotsStaleSince(existing.dateMillis)
            dao.insertAuditLog(
                AuditLogEntity(
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "TX_DELETE",
                    entityId = txId,
                    summary = "Hapus transaksi ${existing.description}",
                    timestamp = System.currentTimeMillis()
                )
            )
        }

    // M16: Subscriptions & Bills
    suspend fun createSubscriptionBill(sub: SubscriptionBillEntity): SubscriptionBillEntity = db.withTransaction {
        require(sub.name.isNotBlank()) { "Nama tagihan/langganan wajib diisi." }
        require(sub.amount > 0L) { "Nominal tagihan harus lebih dari Rp0." }
        dao.upsertSubscription(sub)
        sub
    }

    suspend fun updateSubscriptionAmount(subscriptionId: String, newAmount: Long, reason: String) = db.withTransaction {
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

    suspend fun markSubscriptionPaid(
        subscriptionId: String,
        overrideAccountId: String? = null,
        fromNotificationAction: Boolean = false
    ): TransactionEntity = db.withTransaction {
        val sub = requireNotNull(dao.getSubscriptionById(subscriptionId)) { "Tagihan tidak ditemukan." }
        val cycleKey = PlanningEngine.computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle)
        val postingKey = "sub:${sub.id}:$cycleKey"
        if (sub.lastPaidCycleKey == cycleKey || dao.getActiveTransactionByPostingKey(postingKey) != null) {
            error("Tagihan '${sub.name}' siklus $cycleKey sudah lunas.")
        }

        val accountId = overrideAccountId ?: sub.accountId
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
        syncAccountBalance(accountId)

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
        dao.insertAuditLog(
            AuditLogEntity(
                id = "aud-${UUID.randomUUID().toString().take(8)}",
                action = if (fromNotificationAction) "NOTIFICATION_ACTION" else "SUBSCRIPTION_PAY",
                entityId = sub.id,
                summary = "Bayar tagihan ${sub.name} siklus $cycleKey (${sub.amount})",
                timestamp = now
            )
        )
        tx
    }

    suspend fun snoozeSubscriptionOrReminder(targetKind: String, targetId: String, hours: Long = 24L) =
        db.withTransaction {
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
                    id = "aud-${UUID.randomUUID().toString().take(8)}",
                    action = "NOTIFICATION_ACTION",
                    entityId = targetId,
                    summary = "Tunda $targetKind selama $hours jam",
                    timestamp = now
                )
            )
        }

    // M20: Capture Net Worth Snapshot
    suspend fun captureNetWorthSnapshot(nowMillis: Long = System.currentTimeMillis()): NetWorthSnapshotEntity =
        db.withTransaction {
            val accounts = dao.getAllAccounts()
            val debts = dao.getAllDebts()
            val entries = dao.getAllLedgerEntries()
            val pos = FinancialEngine.computeFinancialPosition(accounts, debts, entries)
            val periodKey = PlanningEngine.jakartaMonthKey(nowMillis)
            val snap = NetWorthSnapshotEntity(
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
            dao.upsertNetWorthSnapshot(snap)
            snap
        }

    suspend fun runIntegrityAndReconciliation(): ReconciliationReport {
        val accounts = dao.getAllAccounts()
        val txs = dao.getAllTransactions()
        val entries = dao.getAllLedgerEntries()
        return FinancialEngine.runReconciliationAudit(accounts, txs, entries)
    }

    private suspend fun syncAccountBalance(accountId: String) {
        val entries = dao.getAllLedgerEntries()
        val bal = FinancialEngine.computeAccountBalance(accountId, entries)
        dao.updateCachedBalance(accountId, bal, System.currentTimeMillis())
    }
}
