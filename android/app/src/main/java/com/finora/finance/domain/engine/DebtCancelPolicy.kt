package com.finora.finance.domain.engine

import com.finora.finance.data.local.DebtEntity

/**
 * Cancel Debt (product decision, option 2): only a debt with NO payments at all may be cancelled.
 * Representation (no schema change): origination transaction is VOIDED (ledger reversed, history kept), and the debt row
 * becomes principal=0 / paid=0 / interest=0 / isSettled=true with [MARKER] prefixed in notes. The original principal
 * stays in the voided origination transaction and in the DEBT_CANCEL audit entry. A zero-principal settled debt is
 * excluded by every consumer (active lists, outstanding totals, forecast, net worth).
 */
object DebtCancelPolicy {
    const val MARKER = "[DIBATALKAN]"

    fun isCancelled(d: DebtEntity): Boolean = d.isSettled && d.principalAmount == 0L && d.notes.startsWith(MARKER)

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
        principalAmount = 0L,
        paidPrincipalAmount = 0L,
        interestPaidOrReceived = 0L,
        isSettled = true,
        notes = (MARKER + (if (reason.isNotBlank()) " ${reason.trim()}" else "") + (if (d.notes.isNotBlank()) " | ${d.notes}" else "")),
        updatedAt = now
    )
}
