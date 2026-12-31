package com.finora.finance.domain.engine

import com.finora.finance.data.local.LedgerEntryEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType

/**
 * VOID semantics (product decision 4.2). A transaction that has affected accounting is never physically
 * deleted: it keeps its row, audit trail and refund links, its ledger rows are flagged reversed with a
 * deterministic marker, and every financial consumer already excludes it through [FinancialEngine.isActive]
 * (status VOIDED) and the `isReversed = 0` ledger filter.
 *
 * Pure functions only, so the rules are unit-testable on the JVM without Room.
 */
object VoidPolicy {

    /** Ledger marker written to `reversedByTxId` for the voided transaction itself. */
    fun voidMarker(txId: String): String = "void-$txId"

    /** Marker for child refunds voided as a consequence of voiding their parent (restored by unvoid of the parent). */
    fun cascadeMarker(parentId: String): String = "voidcascade-$parentId"

    /** Why [tx] cannot be voided, or null when it can. Linked debt/goal/subscription state is reversed by the Linked* functions below. */
    fun voidBlockReason(tx: TransactionEntity, allowDebtOrigination: Boolean = false): String? = when {
        tx.status == TransactionStatus.VOIDED -> "Transaksi sudah dibatalkan (void)."
        tx.status == TransactionStatus.REVERSED -> "Transaksi sudah dibalik (reversed)."
        !allowDebtOrigination && (tx.type == TransactionType.DEBT_BORROW || tx.type == TransactionType.DEBT_LEND) ->
            "Transaksi pencairan awal utang/piutang tidak dapat di-void langsung; gunakan Batalkan Utang pada detail utang (hanya jika belum ada pembayaran)."
        else -> null
    }

    /** Child refunds that must be voided together with [parent] (only active ones). */
    fun cascadeTargets(parent: TransactionEntity, allRefundsOfParent: List<TransactionEntity>): List<TransactionEntity> =
        if (parent.type == TransactionType.REFUND) emptyList()
        else allRefundsOfParent.filter { it.parentTransactionId == parent.id && FinancialEngine.isActive(it) }

    fun applyVoid(tx: TransactionEntity, nowMillis: Long): TransactionEntity =
        tx.copy(status = TransactionStatus.VOIDED, reconciledAt = null, updatedAt = nowMillis)

    fun reverseLedger(entries: List<LedgerEntryEntity>, txId: String, marker: String): List<LedgerEntryEntity> =
        entries.map { if (it.transactionId == txId && !it.isReversed) it.copy(isReversed = true, reversedByTxId = marker) else it }

    fun restoreLedger(entries: List<LedgerEntryEntity>, marker: String): List<LedgerEntryEntity> =
        entries.map { if (it.isReversed && it.reversedByTxId == marker) it.copy(isReversed = false, reversedByTxId = null) else it }

    /**
     * Why a VOIDED [tx] cannot be restored, or null when consistency is guaranteed.
     * [parent] = the refund's parent (null for non-refunds); [otherActiveRefundTotal] = active refunds of that parent
     * excluding [tx]; [hasRestorableLedger] = ledger rows carrying [voidMarker] still exist.
     */
    fun unvoidBlockReason(
        tx: TransactionEntity,
        parent: TransactionEntity?,
        otherActiveRefundTotal: Long,
        activeDuplicatePostingKey: Boolean,
        hasRestorableLedger: Boolean
    ): String? {
        if (tx.status != TransactionStatus.VOIDED) return "Hanya transaksi berstatus VOID yang dapat dipulihkan."
        if (tx.type == TransactionType.DEBT_BORROW || tx.type == TransactionType.DEBT_LEND)
            return "Utang yang dibatalkan tidak dapat dipulihkan; catat ulang utang tersebut."
        if (!hasRestorableLedger) return "Jurnal transaksi tidak dapat dipulihkan secara konsisten."
        if (activeDuplicatePostingKey) return "Transaksi aktif lain dengan kunci posting yang sama sudah ada."
        if (tx.type == TransactionType.REFUND) {
            if (parent == null) return "Transaksi asal refund tidak ditemukan."
            if (!FinancialEngine.isActive(parent)) return "Transaksi asal refund berstatus VOID; pulihkan transaksi asal terlebih dahulu."
            val total = FinancialEngine.safeAdd(otherActiveRefundTotal, tx.amount)
            if (total > parent.amount) return "Memulihkan refund ini melebihi nominal transaksi asal."
        }
        return null
    }

    // ---- Linked state reversal (debt / savings goal / subscription) -------------------------------
    // Each function is pure and returns either the new linked entity or a rejection reason. The repository applies
    // them inside the same Room transaction as the ledger reversal, so void/unvoid is atomic and never half-applied.

    sealed class Linked<out T> {
        data class Ok<T>(val value: T) : Linked<T>()
        data class Rejected(val reason: String) : Linked<Nothing>()
    }

    private fun isDebtPrincipal(t: TransactionType) =
        t == TransactionType.DEBT_REPAY_PRINCIPAL || t == TransactionType.RECEIVABLE_REPAY_PRINCIPAL
    private fun isDebtInterest(t: TransactionType) =
        t == TransactionType.DEBT_INTEREST_PAID || t == TransactionType.RECEIVABLE_INTEREST_RECEIVED

    fun debtAfterVoid(debt: com.finora.finance.data.local.DebtEntity, tx: TransactionEntity, now: Long): Linked<com.finora.finance.data.local.DebtEntity> = when {
        isDebtPrincipal(tx.type) -> {
            val paid = debt.paidPrincipalAmount - tx.amount
            if (paid < 0L) Linked.Rejected("Void pembayaran pokok membuat total pokok terbayar negatif.")
            else Linked.Ok(debt.copy(paidPrincipalAmount = paid, isSettled = paid >= debt.principalAmount, updatedAt = now))
        }
        isDebtInterest(tx.type) -> {
            val interest = debt.interestPaidOrReceived - tx.amount
            if (interest < 0L) Linked.Rejected("Void pembayaran bunga membuat total bunga negatif.")
            else Linked.Ok(debt.copy(interestPaidOrReceived = interest, updatedAt = now))
        }
        else -> Linked.Ok(debt)
    }

    fun debtAfterUnvoid(debt: com.finora.finance.data.local.DebtEntity, tx: TransactionEntity, now: Long): Linked<com.finora.finance.data.local.DebtEntity> = when {
        isDebtPrincipal(tx.type) -> {
            val paid = FinancialEngine.safeAdd(debt.paidPrincipalAmount, tx.amount)
            if (paid > debt.principalAmount) Linked.Rejected("Memulihkan pembayaran ini melebihi pokok utang/piutang.")
            else Linked.Ok(debt.copy(paidPrincipalAmount = paid, isSettled = paid >= debt.principalAmount, updatedAt = now))
        }
        isDebtInterest(tx.type) ->
            Linked.Ok(debt.copy(interestPaidOrReceived = FinancialEngine.safeAdd(debt.interestPaidOrReceived, tx.amount), updatedAt = now))
        else -> Linked.Ok(debt)
    }

    fun goalAfterVoid(goal: com.finora.finance.data.local.SavingsGoalEntity, amount: Long, isWithdrawal: Boolean, now: Long): Linked<com.finora.finance.data.local.SavingsGoalEntity> {
        val next = if (isWithdrawal) FinancialEngine.safeAdd(goal.currentAmount, amount) else goal.currentAmount - amount
        if (next < 0L) return Linked.Rejected("Void setoran melebihi saldo target saat ini (ada penarikan setelahnya).")
        return Linked.Ok(goal.copy(currentAmount = next, isCompleted = next >= goal.targetAmount, updatedAt = now))
    }

    fun goalAfterUnvoid(goal: com.finora.finance.data.local.SavingsGoalEntity, amount: Long, isWithdrawal: Boolean, now: Long): Linked<com.finora.finance.data.local.SavingsGoalEntity> {
        val next = if (isWithdrawal) goal.currentAmount - amount else FinancialEngine.safeAdd(goal.currentAmount, amount)
        if (next < 0L) return Linked.Rejected("Memulihkan penarikan melebihi saldo target saat ini.")
        return Linked.Ok(goal.copy(currentAmount = next, isCompleted = next >= goal.targetAmount, updatedAt = now))
    }

    /** Posting key convention: `sub:<subscriptionId>:<cycleKey>[:rN]` (suffix when a voided cycle is paid again). */
    fun cycleKeyOf(tx: TransactionEntity): String? =
        tx.subscriptionBillId?.let { id -> tx.postingKey.removePrefix("sub:$id:").takeIf { it != tx.postingKey }?.substringBefore(':')?.takeIf { it.isNotBlank() } }

    /**
     * Reverses a bill payment: only the most recent paid cycle can be reversed, and only when the previous due date
     * is exactly recoverable. Restores the ORIGINAL due date (cycle identity + anchor unchanged), clears paid marker.
     * A snooze cleared by the payment cannot be restored (no history is invented).
     */
    fun subscriptionAfterVoid(sub: com.finora.finance.data.local.SubscriptionBillEntity, tx: TransactionEntity, now: Long): Linked<com.finora.finance.data.local.SubscriptionBillEntity> {
        val key = cycleKeyOf(tx) ?: return Linked.Rejected("Siklus tagihan tidak dapat ditentukan dari transaksi.")
        if (sub.lastPaidCycleKey != key) return Linked.Rejected("Hanya pembayaran siklus terakhir yang dapat di-void; siklus $key bukan siklus terakhir dibayar.")
        val anchor = PlanningEngine.subscriptionAnchorDay(sub)
        val prev = PlanningEngine.previousDueMillis(sub.nextDueMillis, sub.cycle, sub.customIntervalDays, anchor)
            ?: return Linked.Rejected("Tanggal jatuh tempo siklus sebelumnya tidak dapat dipulihkan secara pasti.")
        if (PlanningEngine.computeSubscriptionCycleKey(prev, sub.cycle) != key) return Linked.Rejected("Siklus tagihan tidak cocok dengan transaksi.")
        return Linked.Ok(sub.copy(nextDueMillis = prev, lastPaidCycleKey = null, anchorDay = anchor, snoozedUntilMillis = null, updatedAt = now))
    }

    fun subscriptionAfterUnvoid(sub: com.finora.finance.data.local.SubscriptionBillEntity, tx: TransactionEntity, now: Long): Linked<com.finora.finance.data.local.SubscriptionBillEntity> {
        val key = cycleKeyOf(tx) ?: return Linked.Rejected("Siklus tagihan tidak dapat ditentukan dari transaksi.")
        if (PlanningEngine.computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle) != key || sub.lastPaidCycleKey == key)
            return Linked.Rejected("Siklus $key sudah dibayar ulang atau tagihan telah berpindah siklus; tidak dapat dipulihkan.")
        return Linked.Ok(PlanningEngine.advanceSubscriptionAfterPayment(sub, key, now))
    }
}
