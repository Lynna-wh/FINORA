package com.finora.finance

import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.BudgetEntity
import com.finora.finance.data.local.EmergencyFundConfigEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.engine.ReportPeriodKey
import com.finora.finance.domain.engine.ReportPeriods
import com.finora.finance.domain.engine.TransactionDirection
import com.finora.finance.domain.model.BudgetPeriodType
import com.finora.finance.domain.model.ImportColumnMapping
import com.finora.finance.domain.model.LedgerAccountKind
import com.finora.finance.domain.model.LedgerSide
import com.finora.finance.export.CsvExporterImporter
import com.finora.finance.export.TabularImportEngine
import com.finora.finance.export.XlsxExporter
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for defects confirmed during the Stage 3 source audit gap closure
 * (M18 essential-category rule shared by the engine and the UI).
 */
class Stage3AuditRegressionTest {

    @Test
    fun essentialCategoryRuleUsesExactTokensNotSubstrings() {
        val csv = "cat-exp-food,cat-exp-bills"
        assertTrue(PlanningEngine.isCategoryEssential(csv, "cat-exp-food"))
        assertTrue(PlanningEngine.isCategoryEssential(csv, "cat-exp-bills"))
        // "cat-exp-foo" is a substring of "cat-exp-food" and must NOT match.
        assertFalse(PlanningEngine.isCategoryEssential(csv, "cat-exp-foo"))
        assertFalse(PlanningEngine.isCategoryEssential(csv, "cat-exp"))
        assertFalse(PlanningEngine.isCategoryEssential(csv, "cat-exp-shopping"))
    }

    @Test
    fun blankEssentialListMeansAllCategoriesAreEssentialLikeTheEngine() {
        assertTrue(PlanningEngine.isCategoryEssential("", "cat-exp-shopping"))
        assertTrue(PlanningEngine.isCategoryEssential("  , ,", "cat-exp-shopping"))
        assertEquals(emptySet<String>(), PlanningEngine.parseEssentialCategoryIds(" , "))
    }

    @Test
    fun essentialCsvNormalizationTrimsDedupesAndKeepsOrder() {
        assertEquals("b,a,c", PlanningEngine.normalizeEssentialCategoryCsv(" b , a,,b, c ,a"))
        assertEquals("", PlanningEngine.normalizeEssentialCategoryCsv(" , ,"))
    }

    @Test
    fun emergencyFundEngineAndUiRuleAgreeOnBlankList() {
        val now = 1_732_800_000_000L
        val day = 86_400_000L
        fun tx(id: String, cat: String, amount: Long, daysAgo: Long) = TransactionEntity(
            id, TransactionType.EXPENSE, TransactionStatus.POSTED, amount, accountId = "a", categoryId = cat,
            description = "t", dateMillis = now - daysAgo * day, postingKey = "k$id", createdAt = now, updatedAt = now
        )
        val txs = listOf(tx("1", "cat-exp-food", 1_000_000L, 5), tx("2", "cat-exp-shopping", 500_000L, 6))
        fun cfg(csv: String) = EmergencyFundConfigEntity(
            targetMonths = 6, linkedGoalId = null, essentialCategoryIdsCsv = csv,
            monthlyTargetContribution = null, updatedAt = now
        )
        val all = PlanningEngine.computeEmergencyFundStatus(cfg(""), txs, emptyList(), now)
        val foodOnly = PlanningEngine.computeEmergencyFundStatus(cfg("cat-exp-food"), txs, emptyList(), now)
        assertEquals(1_500_000L, all.monthlyEssentialExpense)
        assertEquals(1_000_000L, foodOnly.monthlyEssentialExpense)
        // The UI labels must match what the engine counted.
        assertTrue(PlanningEngine.isCategoryEssential("", "cat-exp-shopping"))
        assertFalse(PlanningEngine.isCategoryEssential("cat-exp-food", "cat-exp-shopping"))
    }

    // ---- M09 / M10: export / import integrity ------------------------------------------------

    private val t0 = 1_732_800_000_000L

    private fun tx(
        id: String,
        type: TransactionType = TransactionType.EXPENSE,
        status: TransactionStatus = TransactionStatus.POSTED,
        amount: Long = 10_000L,
        desc: String = "Item $id",
        account: String = "acc-1"
    ) = TransactionEntity(
        id, type, status, amount, accountId = account, categoryId = "cat-exp-other",
        description = desc, dateMillis = t0, postingKey = "k$id", createdAt = t0, updatedAt = t0
    )

    private fun exportCsv(list: List<TransactionEntity>, names: Map<String, String> = emptyMap()): Pair<String, Int> {
        val out = java.io.ByteArrayOutputStream()
        val n = CsvExporterImporter.exportTransactions(out, list, names)
        return out.toString(Charsets.UTF_8.name()) to n
    }

    @Test
    fun csvExportExcludesVoidedAndReversedAndUsesAccountNames() {
        val list = listOf(
            tx("a", desc = "Aktif"),
            tx("v", status = TransactionStatus.VOIDED, desc = "Dibatalkan"),
            tx("r", status = TransactionStatus.REVERSED, desc = "Dibalik"),
            tx("e", status = TransactionStatus.EDITED, desc = "Diedit")
        )
        val (csv, n) = exportCsv(list, mapOf("acc-1" to "BCA Utama"))
        assertEquals(2, n)
        assertTrue(csv.contains("Aktif"))
        assertTrue(csv.contains("Diedit"))
        assertFalse(csv.contains("Dibatalkan"))
        assertFalse(csv.contains("Dibalik"))
        assertTrue(csv.contains("BCA Utama"))
        assertFalse(csv.contains(",acc-1,"))
    }

    @Test
    fun csvExportFallsBackToAccountIdWhenNameUnknown() {
        val (csv, _) = exportCsv(listOf(tx("a", account = "acc-x")), mapOf("acc-1" to "BCA"))
        assertTrue(csv.contains(",acc-x,"))
    }

    @Test
    fun exportedCsvReimportDoesNotResurrectVoidedRows() {
        val list = listOf(tx("a", desc = "Aktif"), tx("v", status = TransactionStatus.VOIDED, desc = "Dibatalkan"))
        val (csv, _) = exportCsv(list)
        val rows = CsvExporterImporter.parseCsv(java.io.ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val preview = TabularImportEngine.previewImport(
            rows, ImportColumnMapping(0, 1, 2, 4, notesColumn = 6, statusColumn = 5), emptyList()
        )
        assertEquals(1, preview.validRows.size)
        assertEquals("Aktif", preview.validRows[0].description)
    }

    @Test
    fun importSkipsVoidedAndReversedStatusRowsWithAVisibleReason() {
        val rows = listOf(
            listOf("Tanggal", "Tipe", "Deskripsi", "Nominal", "Status"),
            listOf("2026-11-20", "EXPENSE", "Normal", "1000", "POSTED"),
            listOf("2026-11-20", "EXPENSE", "Void", "2000", "voided"),
            listOf("2026-11-20", "EXPENSE", "Rev", "3000", "REVERSED")
        )
        val preview = TabularImportEngine.previewImport(rows, ImportColumnMapping(0, 1, 2, 3, statusColumn = 4), emptyList())
        assertEquals(listOf("Normal"), preview.validRows.map { it.description })
        assertEquals(2, preview.errorRows.size)
        assertTrue(preview.errorRows.all { it.reason.contains("tidak diimpor") })
    }

    @Test
    fun importRejectsTypesThatNeedLinkedRecords() {
        val linked = listOf(
            "REFUND", "OPENING_BALANCE", "DEBT_BORROW", "DEBT_REPAY_PRINCIPAL", "DEBT_LEND",
            "RECEIVABLE_REPAY_PRINCIPAL", "SAVINGS_ALLOCATION", "RECONCILIATION_ADJUSTMENT", "TRANSFER", "SAVINGS_TRANSFER"
        )
        val rows = listOf(listOf("Tanggal", "Tipe", "Deskripsi", "Nominal")) +
            linked.map { listOf("2026-11-20", it, "Baris $it", "5000") } +
            listOf(
                listOf("2026-11-20", "INCOME", "Gaji", "9000"),
                listOf("2026-11-20", "PENGELUARAN", "Makan", "7000"),
                listOf("2026-11-20", "BUNGA_UTANG", "Bunga", "100")
            )
        val preview = TabularImportEngine.previewImport(rows, ImportColumnMapping(0, 1, 2, 3), emptyList())
        assertEquals(listOf("Gaji", "Makan", "Bunga"), preview.validRows.map { it.description })
        assertEquals(linked.size, preview.errorRows.size)
        assertTrue(preview.errorRows.all { it.reason.contains("tidak didukung") })
    }

    @Test
    fun workbookSheetPickerChoosesTransactionSheetNotAccountsSheet() {
        val accounts = listOf(listOf("Akun", "Tipe", "Saldo IDR"), listOf("BCA", "BANK", "1000"))
        val txs = listOf(listOf("Tanggal", "Tipe", "Deskripsi", "Nominal IDR"), listOf("2026-11-20", "EXPENSE", "Kopi", "5000"))
        assertEquals(txs, TabularImportEngine.pickTransactionSheetRows(listOf(accounts, txs)))
        assertEquals(txs, TabularImportEngine.pickTransactionSheetRows(listOf(txs, accounts)))
        // No recognizable sheet: previous behaviour (first sheet).
        assertEquals(accounts, TabularImportEngine.pickTransactionSheetRows(listOf(accounts)))
        assertEquals(emptyList<List<String>>(), TabularImportEngine.pickTransactionSheetRows(emptyList()))
    }

    @Test
    fun xlsxExportCountsOnlyActiveTransactions() {
        val acc = AccountEntity("acc-1", "BCA", com.finora.finance.domain.model.AccountType.BANK, 0L, 0L, createdAt = t0, updatedAt = t0)
        val out = java.io.ByteArrayOutputStream()
        val n = XlsxExporter.exportWorkbook(
            out, listOf(acc),
            listOf(tx("a", desc = "Aktif"), tx("v", status = TransactionStatus.VOIDED, desc = "Dibatalkan"))
        )
        assertEquals(1, n)
        val zip = java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(out.toByteArray()))
        var sheet2 = ""
        while (true) {
            val e = zip.nextEntry ?: break
            if (e.name == "xl/worksheets/sheet2.xml") sheet2 = zip.readBytes().toString(Charsets.UTF_8)
        }
        assertTrue(sheet2.contains("Aktif"))
        assertFalse(sheet2.contains("Dibatalkan"))
    }

    // ---- M13: recurring schedule type allowlist ------------------------------------------------

    @Test
    fun recurringSchedulesOnlyGenerateSelfContainedTypes() {
        assertEquals(
            setOf(TransactionType.INCOME, TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.SAVINGS_TRANSFER),
            PlanningEngine.RECURRING_SUPPORTED_TYPES
        )
        listOf(
            TransactionType.REFUND, TransactionType.DEBT_BORROW, TransactionType.DEBT_REPAY_PRINCIPAL,
            TransactionType.DEBT_LEND, TransactionType.RECEIVABLE_REPAY_PRINCIPAL,
            TransactionType.SAVINGS_ALLOCATION, TransactionType.OPENING_BALANCE,
            TransactionType.RECONCILIATION_ADJUSTMENT
        ).forEach { assertFalse(it.name, it in PlanningEngine.RECURRING_SUPPORTED_TYPES) }
    }

    // ---- M02: transaction list direction filters -----------------------------------------------

    @Test
    fun directionGroupsAreDisjointAndCoverAllCashMovingTypes() {
        val groups = listOf(
            TransactionDirection.INFLOW_TYPES, TransactionDirection.OUTFLOW_TYPES, TransactionDirection.TRANSFER_TYPES
        )
        for (i in groups.indices) for (j in i + 1 until groups.size) {
            assertTrue(groups[i].intersect(groups[j]).isEmpty())
        }
        // Every type except the three deliberately ungrouped ones must be reachable from a filter chip.
        val ungrouped = setOf(
            TransactionType.OPENING_BALANCE, TransactionType.SAVINGS_ALLOCATION, TransactionType.RECONCILIATION_ADJUSTMENT
        )
        val covered = groups.flatten().toSet()
        assertEquals(TransactionType.entries.toSet() - ungrouped, covered)
    }

    @Test
    fun debtAndReceivablePrincipalMovesAreClassifiedByCashDirection() {
        assertTrue(TransactionType.DEBT_REPAY_PRINCIPAL in TransactionDirection.OUTFLOW_TYPES)
        assertTrue(TransactionType.DEBT_LEND in TransactionDirection.OUTFLOW_TYPES)
        assertTrue(TransactionType.RECEIVABLE_INTEREST_RECEIVED in TransactionDirection.INFLOW_TYPES)
        assertTrue(TransactionDirection.isOutflow(TransactionType.DEBT_REPAY_PRINCIPAL))
        assertFalse(TransactionDirection.isOutflow(TransactionType.INCOME))
    }

    @Test
    fun directionGroupsMatchTheRealLedgerCashSideOnTheSourceAccount() {
        fun cashSide(type: TransactionType): LedgerSide? {
            val t = tx("d-$type", type = type).copy(destinationAccountId = "acc-2", debtId = "debt-1", savingsGoalId = "g-1")
            return FinancialEngine.buildLedgerEntries(t)
                .firstOrNull { it.kind == LedgerAccountKind.ASSET_CASH && it.accountId == "acc-1" }?.side
        }
        TransactionDirection.INFLOW_TYPES.forEach { assertEquals(it.name, LedgerSide.DEBIT, cashSide(it)) }
        TransactionDirection.OUTFLOW_TYPES.forEach { assertEquals(it.name, LedgerSide.CREDIT, cashSide(it)) }
        // Transfers debit the destination and credit the source.
        TransactionDirection.TRANSFER_TYPES.forEach { assertEquals(it.name, LedgerSide.CREDIT, cashSide(it)) }
    }

    // ---- M04: the numbers the Budgets screen now renders come from the shared engine -------------

    @Test
    fun budgetEvaluationUsesRealSpendingNetOfRefundsAndIgnoresVoided() {
        val budget = BudgetEntity("b1", "Makan", "cat-exp-food", BudgetPeriodType.MONTHLY, 1_000_000L, createdAt = t0, updatedAt = t0)
        val list = listOf(
            tx("e1", amount = 400_000L).copy(categoryId = "cat-exp-food"),
            tx("e2", amount = 300_000L).copy(categoryId = "cat-exp-food", status = TransactionStatus.VOIDED),
            tx("e3", amount = 999_000L).copy(categoryId = "cat-exp-other"),
            tx("r1", type = TransactionType.REFUND, amount = 100_000L).copy(categoryId = "cat-exp-food")
        )
        val ev = FinancialEngine.evaluateBudgets(listOf(budget), list, nowMillis = t0).single()
        assertEquals(300_000L, ev.spentAmount)
        assertEquals(700_000L, ev.remainingAmount)
        assertEquals(3_000L, ev.utilizationBps)
        assertFalse(ev.isExceeded)
        // A screen that hard-codes spent = 0 would report 1_000_000 remaining / 0 bps; the engine must not.
        assertTrue(ev.spentAmount > 0L)
    }

    @Test
    fun inactiveBudgetsAreNotEvaluated() {
        val budget = BudgetEntity("b2", "Off", null, BudgetPeriodType.MONTHLY, 500_000L, isActive = false, createdAt = t0, updatedAt = t0)
        assertTrue(FinancialEngine.evaluateBudgets(listOf(budget), listOf(tx("x")), nowMillis = t0).isEmpty())
    }

    // ---- M09: report period selector ranges (Asia/Jakarta calendar) ----------------------------

    private fun jakarta(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0) =
        java.time.ZonedDateTime.of(y, m, d, h, min, 0, 0, java.time.ZoneId.of("Asia/Jakarta")).toInstant().toEpochMilli()

    @Test
    fun reportPeriodRangesFollowTheJakartaCalendar() {
        val now = jakarta(2027, 1, 2, 8, 46)
        val thisMonth = ReportPeriods.resolve(ReportPeriodKey.THIS_MONTH, now)
        assertEquals(jakarta(2027, 1, 1), thisMonth.startMillis)
        assertEquals(now, thisMonth.endMillis)

        val lastMonth = ReportPeriods.resolve(ReportPeriodKey.LAST_MONTH, now)
        assertEquals(jakarta(2026, 12, 1), lastMonth.startMillis)
        assertEquals(jakarta(2027, 1, 1) - 1L, lastMonth.endMillis)

        val last3 = ReportPeriods.resolve(ReportPeriodKey.LAST_3_MONTHS, now)
        assertEquals(jakarta(2026, 11, 1), last3.startMillis)

        val year = ReportPeriods.resolve(ReportPeriodKey.THIS_YEAR, now)
        assertEquals(jakarta(2027, 1, 1), year.startMillis)
    }

    @Test
    fun reportPeriodBoundariesAreInclusiveAndMonthEdgesDoNotLeak() {
        val now = jakarta(2027, 3, 15, 12)
        val lastMonth = ReportPeriods.resolve(ReportPeriodKey.LAST_MONTH, now)
        assertTrue(lastMonth.contains(jakarta(2027, 2, 1)))
        assertTrue(lastMonth.contains(jakarta(2027, 2, 28, 23, 59)))
        assertFalse(lastMonth.contains(jakarta(2027, 3, 1)))
        assertFalse(lastMonth.contains(jakarta(2027, 1, 31, 23, 59)))
        // A UTC-based month edge must not shift the Jakarta boundary (UTC+7).
        val jan = ReportPeriods.resolve(ReportPeriodKey.LAST_MONTH, jakarta(2027, 2, 10))
        assertEquals(jakarta(2027, 1, 1), jan.startMillis)
    }

    @Test
    fun reportPeriodSummaryCountsOnlyTransactionsInsideTheSelectedRange() {
        val now = jakarta(2027, 1, 20)
        fun at(id: String, millis: Long, amount: Long) = tx(id, amount = amount).copy(dateMillis = millis)
        val txs = listOf(
            at("dec", jakarta(2026, 12, 10), 100_000L),
            at("jan", jakarta(2027, 1, 5), 40_000L),
            at("oct", jakarta(2026, 10, 5), 999_000L)
        )
        val last = ReportPeriods.resolve(ReportPeriodKey.LAST_MONTH, now)
        assertEquals(100_000L, FinancialEngine.computePeriodSummary(txs, last.startMillis, last.endMillis).totalExpense)
        val last3 = ReportPeriods.resolve(ReportPeriodKey.LAST_3_MONTHS, now)
        assertEquals(140_000L, FinancialEngine.computePeriodSummary(txs, last3.startMillis, last3.endMillis).totalExpense)
    }
}
