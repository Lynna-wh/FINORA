package com.finora.finance.domain.engine

import com.finora.finance.domain.model.TransactionType

/**
 * Cash-direction grouping used by the Transactions list filter chips and amount colouring.
 * Derived from the ledger shape in [FinancialEngine.buildLedgerEntries]: a type is INFLOW/OUTFLOW
 * only when it unambiguously moves cash in/out of one account. OPENING_BALANCE,
 * SAVINGS_ALLOCATION (virtual memo) and RECONCILIATION_ADJUSTMENT (sign-dependent) are
 * deliberately in no group and appear only under "Semua".
 */
object TransactionDirection {
    val INFLOW_TYPES: Set<TransactionType> = setOf(
        TransactionType.INCOME,
        TransactionType.REFUND,
        TransactionType.DEBT_BORROW,
        TransactionType.RECEIVABLE_REPAY_PRINCIPAL,
        TransactionType.RECEIVABLE_INTEREST_RECEIVED
    )
    val OUTFLOW_TYPES: Set<TransactionType> = setOf(
        TransactionType.EXPENSE,
        TransactionType.DEBT_INTEREST_PAID,
        TransactionType.DEBT_REPAY_PRINCIPAL,
        TransactionType.DEBT_LEND
    )
    val TRANSFER_TYPES: Set<TransactionType> = setOf(
        TransactionType.TRANSFER,
        TransactionType.SAVINGS_TRANSFER
    )

    /**
     * Self-contained types an import may create. Everything else needs a linked debt, goal, parent
     * transaction, second account or balance context and must go through its dedicated flow.
     */
    val IMPORTABLE_TYPES: Set<TransactionType> = setOf(
        TransactionType.INCOME,
        TransactionType.EXPENSE,
        TransactionType.DEBT_INTEREST_PAID,
        TransactionType.RECEIVABLE_INTEREST_RECEIVED
    )

    fun isOutflow(type: TransactionType): Boolean = type in OUTFLOW_TYPES
}
