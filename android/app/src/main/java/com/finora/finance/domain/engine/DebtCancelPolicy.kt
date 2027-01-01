package com.finora.finance.domain.engine

import com.finora.finance.data.local.DebtEntity

/**
 * Cancel Debt (product decision, option 2): only a debt with NO payments at all may be cancelled.
 * Representation (no schema change): origination transaction is VOIDED (ledger reversed, history kept), and the debt row
 * keeps its principal (reconciliation requires principal > 0 and paid <= principal) but is marked
 * paidPrincipal=principal (outstanding = 0), interest=0, isSettled=true, with [MARKER] prefixed in notes. No debt_payments
 * row is created, so "no payments" stays true. Outstanding 0 + settled excludes it from active lists, totals, forecast and
 * net worth; the original amount stays in the voided origination transaction and in the DEBT_CANCEL audit entry.
 */
object DebtCancelPolicy {
    const val MARKER = "[DIBATALKAN]"

    fun isCancelled(d: DebtEntity): Boolean = d.isSettled && d.notes.startsWith(MARKER)

    /** User-entered notes must not start with the system marker, otherwise an ordinary paid debt would look cancelled. */
    fun userNotesBlockReason(notes: String): String? =
        if (notes.trimStart().startsWith(MARKER)) "Catatan tidak boleh diawali penanda sistem $MARKER." else null

    /**
     * Restore/import validation: a debt whose notes start with [MARKER] is only valid if it has exactly the shape
     * produced by [cancelled]: settled, paidPrincipal == principal, no interest, and NO debt_payments rows.
     * Anything else is a forged or corrupted marker (it would make an ordinary debt look cancelled). Returns the
     * violation message, or null when the debt is fine (including every debt without the marker).
     */
    fun restoreMarkerViolation(d: DebtEntity, paymentCount: Int): String? {
        if (!d.notes.startsWith(MARKER)) return null
        val legit = d.isSettled && d.principalAmount > 0L && d.paidPrincipalAmount == d.principalAmount &&
            d.interestPaidOrReceived == 0L && paymentCount == 0
        return if (legit) null else
            "Cadangan ditolak: utang '${d.counterpartyName}' memiliki penanda $MARKER yang tidak sah (bukan utang batal tanpa pembayaran)."
    }

    /** Reason the debt cannot be cancelled, or null. Inputs come from actual DB rows, not from UI state. */
    fun blockReason(d: DebtEntity, paymentCount: Int, otherActiveLinkedTxCount: Int): String? = when {
        isCancelled(d) -> "Utang sudah dibatalkan."
        paymentCount > 0 || otherActiveLinkedTxCount > 0 ->
            "Utang '${d.counterpartyName}' tidak dapat dibatalkan karena sudah memiliki riwayat pembayaran."
        d.paidPrincipalAmount != 0L || d.interestPaidOrReceived != 0L ->
            "Utang '${d.counterpartyName}' tidak dapat dibatalkan karena sudah memiliki riwayat pembayaran."
        d.isSettled -> "Utang yang sudah lunas tidak dapat dibatalkan."
        else -> null
    }

    fun cancelled(d: DebtEntity, reason: String, now: Long): DebtEntity = d.copy(
        paidPrincipalAmount = d.principalAmount,
        interestPaidOrReceived = 0L,
        isSettled = true,
        notes = (MARKER + (if (reason.isNotBlank()) " ${reason.trim()}" else "") + (if (d.notes.isNotBlank()) " | ${d.notes}" else "")),
        updatedAt = now
    )
}
