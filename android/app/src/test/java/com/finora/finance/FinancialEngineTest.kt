package com.finora.finance

import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import com.finora.finance.export.XlsxImporter
import org.junit.Assert.*
import org.junit.Test

class FinancialEngineTest {

    @Test
    fun verifyMasterPlanRupiahWalkthroughAndInvariants() {
        val now = 1_700_000_000_000L
        val bca = AccountEntity("bca", "Bank BCA", AccountType.BANK, 10_000_000L, 10_000_000L, createdAt = now, updatedAt = now)
        val cash = AccountEntity("cash", "Tunai", AccountType.CASH, 500_000L, 500_000L, createdAt = now, updatedAt = now)
        val gopay = AccountEntity("gopay", "GoPay", AccountType.EWALLET, 0L, 0L, createdAt = now, updatedAt = now)

        val txs = listOf(
            TransactionEntity("t1", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 10_000_000L, accountId = "bca", description = "Saldo awal BCA", dateMillis = now, postingKey = "open:bca", createdAt = now, updatedAt = now),
            TransactionEntity("t2", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 500_000L, accountId = "cash", description = "Saldo awal Tunai", dateMillis = now, postingKey = "open:cash", createdAt = now, updatedAt = now),
            TransactionEntity("t3", TransactionType.TRANSFER, TransactionStatus.POSTED, 1_000_000L, accountId = "bca", destinationAccountId = "gopay", description = "Top up GoPay", dateMillis = now + 1000, postingKey = "tr:1", createdAt = now, updatedAt = now),
            TransactionEntity("t4", TransactionType.SAVINGS_ALLOCATION, TransactionStatus.POSTED, 2_000_000L, accountId = "bca", savingsGoalId = "goal1", description = "Alokasi virtual", dateMillis = now + 2000, postingKey = "sav:1", createdAt = now, updatedAt = now),
            TransactionEntity("t5", TransactionType.DEBT_BORROW, TransactionStatus.POSTED, 3_000_000L, accountId = "bca", debtId = "d1", description = "Pinjaman", dateMillis = now + 3000, postingKey = "db:1", createdAt = now, updatedAt = now),
            TransactionEntity("t6", TransactionType.DEBT_REPAY_PRINCIPAL, TransactionStatus.POSTED, 1_000_000L, accountId = "bca", debtId = "d1", description = "Cicil pokok", dateMillis = now + 4000, postingKey = "dr:1", createdAt = now, updatedAt = now),
            TransactionEntity("t7", TransactionType.DEBT_INTEREST_PAID, TransactionStatus.POSTED, 50_000L, accountId = "bca", debtId = "d1", description = "Bunga utang", dateMillis = now + 4000, postingKey = "di:1", createdAt = now, updatedAt = now),
            TransactionEntity("t8", TransactionType.DEBT_LEND, TransactionStatus.POSTED, 500_000L, accountId = "cash", debtId = "d2", description = "Beri piutang", dateMillis = now + 5000, postingKey = "dl:1", createdAt = now, updatedAt = now)
        )

        val entries = mutableListOf<LedgerEntryEntity>()
        txs.forEach { entries += FinancialEngine.buildLedgerEntries(it) }

        val debts = listOf(
            DebtEntity("d1", DebtDirection.BORROWED, "Koperasi", "", 3_000_000L, 1_000_000L, 50_000L, accountId = "bca", createdAt = now, updatedAt = now),
            DebtEntity("d2", DebtDirection.LENT, "Rama", "", 500_000L, 0L, 0L, accountId = "cash", createdAt = now, updatedAt = now)
        )

        val pos = FinancialEngine.computeFinancialPosition(listOf(bca, cash, gopay), debts, entries)
        val summary = FinancialEngine.computePeriodSummary(txs, now, now + 10_000L)

        assertEquals(10_950_000L, FinancialEngine.computeAccountBalance("bca", entries))
        assertEquals(0L, FinancialEngine.computeAccountBalance("cash", entries))
        assertEquals(1_000_000L, FinancialEngine.computeAccountBalance("gopay", entries))
        assertEquals(12_450_000L, pos.totalAssets)
        assertEquals(2_000_000L, pos.totalLiabilities)
        assertEquals(10_450_000L, pos.netWorth)
        assertEquals(0L, summary.totalIncome)
        assertEquals(50_000L, summary.totalExpense)
        assertEquals(-50_000L, summary.netCashFlow)
    }

    @Test
    fun verifyRefundLedgerAndNetSummaryMath() {
        val now = 1_700_000_000_000L
        val exp = TransactionEntity("e1", TransactionType.EXPENSE, TransactionStatus.POSTED, 250_000L, accountId = "bca", categoryId = "cat-exp-food", description = "Makan", dateMillis = now, postingKey = "e1", createdAt = now, updatedAt = now)
        val ref = TransactionEntity("r1", TransactionType.REFUND, TransactionStatus.POSTED, 100_000L, accountId = "bca", categoryId = "cat-exp-food", parentTransactionId = "e1", description = "Refund Makan", dateMillis = now + 1000L, postingKey = "r1", createdAt = now, updatedAt = now)
        val entries = FinancialEngine.buildLedgerEntries(exp) + FinancialEngine.buildLedgerEntries(ref)
        val summary = FinancialEngine.computePeriodSummary(listOf(exp, ref), now, now + 5000L)

        assertEquals(-150_000L, FinancialEngine.computeAccountBalance("bca", entries))
        assertEquals(0L, summary.totalIncome)
        assertEquals(250_000L, summary.grossExpense)
        assertEquals(100_000L, summary.totalRefunds)
        assertEquals(150_000L, summary.totalExpense)
    }

    @Test
    fun verifyPlanningEngineModulesM16ToM21AndFormulaSanitization() {
        val now = 1_732_800_000_000L
        val sub = SubscriptionBillEntity(
            id = "sub1",
            name = "Internet",
            kind = SubscriptionKind.UTILITY,
            amount = 300_000L,
            cycle = SubscriptionCycle.MONTHLY,
            accountId = "bca",
            nextDueMillis = now + 2 * 86_400_000L,
            createdAt = now,
            updatedAt = now
        )
        val subSummary = PlanningEngine.computeSubscriptionSummary(listOf(sub), now)
        assertEquals(1, subSummary.activeCount)
        assertEquals(300_000L, subSummary.monthlyNormalizedTotal)

        val debts = listOf(
            DebtEntity("d1", DebtDirection.BORROWED, "Kartu A", "", 4_000_000L, 0L, 0L, annualInterestRateBps = 2400L, minimumMonthlyPayment = 400_000L, payoffPriorityOrder = 2, accountId = "bca", createdAt = now, updatedAt = now),
            DebtEntity("d2", DebtDirection.BORROWED, "Pinjaman B", "", 1_200_000L, 0L, 0L, annualInterestRateBps = 0L, minimumMonthlyPayment = 200_000L, payoffPriorityOrder = 1, accountId = "bca", createdAt = now, updatedAt = now)
        )
        val avalanche = PlanningEngine.simulateDebtPayoffPlan(debts, DebtPayoffStrategy.AVALANCHE, 500_000L)
        val snowball = PlanningEngine.simulateDebtPayoffPlan(debts, DebtPayoffStrategy.SNOWBALL, 500_000L)
        assertEquals("Kartu A", avalanche.payoffOrder.first().counterpartyName)
        assertEquals("Pinjaman B", snowball.payoffOrder.first().counterpartyName)
        assertTrue(avalanche.totalInterestPaid <= snowball.totalInterestPaid)
        assertTrue(avalanche.interestSaved > 0L)

        assertEquals("SUM(1+1)", XlsxImporter.sanitizeCellText("=SUM(1+1)"))
        assertEquals("calc", XlsxImporter.sanitizeCellText("+calc"))
    }

    @Test
    fun verifyIndonesianCurrencyFormat() {
        assertEquals("Rp1.500.000", Formatters.formatIdr(1_500_000L))
        assertEquals("-Rp250.000", Formatters.formatIdr(-250_000L))
        assertEquals("Rp••••••", Formatters.formatIdr(1_500_000L, hideAmounts = true))
    }

    @Test
    fun benchmarkEngineAtScale1kAnd10k() {
        val now = System.currentTimeMillis()
        for (n in listOf(1_000, 10_000)) {
            val acc = AccountEntity("bca", "BCA", AccountType.BANK, 1_000_000_000L, 1_000_000_000L, createdAt = now, updatedAt = now)
            val txs = (0 until n).map { i ->
                TransactionEntity(
                    id = "tx-$i",
                    type = if (i % 10 == 0) TransactionType.INCOME else TransactionType.EXPENSE,
                    status = TransactionStatus.POSTED,
                    amount = 25_000L + (i % 500),
                    accountId = "bca",
                    categoryId = "cat-exp-food",
                    description = "Benchmark #$i",
                    dateMillis = now - i * 60_000L,
                    postingKey = "bench:$i",
                    createdAt = now,
                    updatedAt = now
                )
            }
            val startNs = System.nanoTime()
            val entries = txs.flatMap { FinancialEngine.buildLedgerEntries(it) }
            val summary = FinancialEngine.computePeriodSummary(txs, 0L, now + 1000L)
            val forecast = PlanningEngine.computeCashFlowForecast(listOf(acc), txs, entries, emptyList(), emptyList(), emptyList(), 30, true, 500_000L, now)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertEquals(n, summary.transactionCount)
            assertEquals(30, forecast.points.size)
            assertTrue("Elapsed $elapsedMs ms exceeds 5000ms budget for N=$n", elapsedMs < 5000L)
        }
    }
}
