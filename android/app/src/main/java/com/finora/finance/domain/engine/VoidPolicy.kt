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

    /** Why [tx] cannot be voided, or null when it can. Debt/goal/subscription links are guarded for integrity. */
    fun voidBlockReason(tx: TransactionEntity): String? = when {
        tx.status == TransactionStatus.VOIDED -> "Transaksi sudah dibatalkan (void)."
        tx.status == TransactionStatus.REVERSED -> "Transaksi sudah dibalik (reversed)."
        tx.debtId != null ->
            "Transaksi terkait utang/piutang tidak dapat di-void langsung karena saldo pokok utang akan tidak sinkron."
        tx.savingsGoalId != null ->
            "Transaksi terkait target tabungan tidak dapat di-void langsung karena progres target akan tidak sinkron."
        tx.subscriptionBillId != null ->
            "Transaksi pembayaran tagihan tidak dapat di-void langsung karena status siklus tagihan akan tidak sinkron."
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
}
