package com.finora.finance

import com.finora.finance.data.local.*
import com.finora.finance.data.repository.*
import com.finora.finance.domain.engine.DebtCancelPolicy
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import com.finora.finance.export.CsvExporterImporter
import com.finora.finance.export.TabularImportEngine
import com.finora.finance.security.BackupCryptoManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.ZonedDateTime

class Stage2DomainAndDataUnitTest {

    @Test
    fun verifyCategoryBreakdownMonthlyTrendAndBudgetEvaluationWithRefundAndTransferExclusion() {
        val tBase = ZonedDateTime.of(2026, 11, 15, 10, 0, 0, 0, Formatters.JAKARTA_ZONE)
        val now = tBase.toInstant().toEpochMilli()
        val monthStart = tBase.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).toInstant().toEpochMilli()
        val prevMonth = tBase.minusMonths(1).toInstant().toEpochMilli()

        val cats = DefaultSeedData.defaultCategories(now)
        val txs = listOf(
            TransactionEntity("inc-1", TransactionType.INCOME, TransactionStatus.POSTED, 8_000_000L, accountId = "bca", categoryId = "cat-inc-salary", description = "Gaji", dateMillis = now, postingKey = "s2:inc1", createdAt = now, updatedAt = now),
            TransactionEntity("tr-1", TransactionType.TRANSFER, TransactionStatus.POSTED, 2_000_000L, accountId = "bca", destinationAccountId = "gopay", description = "Topup", dateMillis = now, postingKey = "s2:tr1", createdAt = now, updatedAt = now),
            TransactionEntity("exp-1", TransactionType.EXPENSE, TransactionStatus.POSTED, 1_000_000L, accountId = "bca", categoryId = "cat-exp-food", description = "Makan", dateMillis = now, postingKey = "s2:exp1", createdAt = now, updatedAt = now),
            TransactionEntity("ref-1", TransactionType.REFUND, TransactionStatus.POSTED, 200_000L, accountId = "bca", categoryId = "cat-exp-food", parentTransactionId = "exp-1", description = "Refund Makan", dateMillis = now, postingKey = "s2:ref1", createdAt = now, updatedAt = now),
            TransactionEntity("exp-2", TransactionType.EXPENSE, TransactionStatus.POSTED, 400_000L, accountId = "bca", categoryId = "cat-exp-bills", description = "Listrik", dateMillis = now, postingKey = "s2:exp2", createdAt = now, updatedAt = now),
            TransactionEntity("exp-prev", TransactionType.EXPENSE, TransactionStatus.POSTED, 600_000L, accountId = "bca", categoryId = "cat-exp-food", description = "Makan Bulan Lalu", dateMillis = prevMonth, postingKey = "s2:prev", createdAt = prevMonth, updatedAt = prevMonth)
        )

        val breakdown = FinancialEngine.computeCategoryBreakdown(txs, cats, monthStart, now, CategoryKind.EXPENSE)
        assertEquals(2, breakdown.size)
        assertEquals("cat-exp-food", breakdown[0].categoryId)
        assertEquals(800_000L, breakdown[0].amount)
        assertEquals("cat-exp-bills", breakdown[1].categoryId)
        assertEquals(400_000L, breakdown[1].amount)

        val trend = FinancialEngine.computeMonthlyTrend(txs, monthsCount = 6, nowMillis = now)
        assertEquals(6, trend.size)
        val nov = trend.last()
        assertEquals("2026-11", nov.monthKey)
        assertEquals(8_000_000L, nov.totalIncome)
        assertEquals(1_400_000L, nov.grossExpense)
        assertEquals(200_000L, nov.totalRefunds)
        assertEquals(1_200_000L, nov.netExpense)
        assertEquals(6_800_000L, nov.netCashFlow)

        val budgets = listOf(
            BudgetEntity("b-food", "Makan", "cat-exp-food", BudgetPeriodType.MONTHLY, 1_000_000L, createdAt = now, updatedAt = now),
            BudgetEntity("b-all", "Total", null, BudgetPeriodType.MONTHLY, 1_000_000L, createdAt = now, updatedAt = now)
        )
        val evals = FinancialEngine.evaluateBudgets(budgets, txs, nowMillis = now)
        val foodEval = evals.first { it.budgetId == "b-food" }
        assertEquals(800_000L, foodEval.spentAmount)
        assertEquals(200_000L, foodEval.remainingAmount)
        assertEquals(8_000L, foodEval.utilizationBps)
        assertEquals(listOf(75), foodEval.triggeredThresholds)
        assertFalse(foodEval.isExceeded)

        val totalEval = evals.first { it.budgetId == "b-all" }
        assertEquals(1_200_000L, totalEval.spentAmount)
        assertTrue(totalEval.isExceeded)
        assertEquals(listOf(75, 90, 100), totalEval.triggeredThresholds)
    }

    @Test
    fun verifyMonthEndRecurrenceClampingAndAnchorRestoration() {
        val jan31 = ZonedDateTime.of(2026, 1, 31, 9, 0, 0, 0, Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
        val febNext = PlanningEngine.computeNextRecurringMillis(jan31, RecurrenceFrequency.MONTHLY, anchorDayOfMonth = 31)
        assertEquals("2026-02-28", PlanningEngine.jakartaDayKey(febNext))

        val marRestored = PlanningEngine.computeNextRecurringMillis(febNext, RecurrenceFrequency.MONTHLY, anchorDayOfMonth = 31)
        assertEquals("2026-03-31", PlanningEngine.jakartaDayKey(marRestored))

        val leapJan31 = ZonedDateTime.of(2024, 1, 31, 9, 0, 0, 0, Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
        val leapFeb = PlanningEngine.computeNextRecurringMillis(leapJan31, RecurrenceFrequency.MONTHLY, anchorDayOfMonth = 31)
        assertEquals("2024-02-29", PlanningEngine.jakartaDayKey(leapFeb))

        assertEquals("2026-01", PlanningEngine.computeRecurringPeriodKey(jan31, RecurrenceFrequency.MONTHLY))
        assertEquals("2026", PlanningEngine.computeRecurringPeriodKey(jan31, RecurrenceFrequency.YEARLY))
    }

    @Test
    fun verifyCalendarAggregationNetWorthSeriesAndGlobalSearchAcrossAllModules() {
        val now = ZonedDateTime.of(2026, 11, 20, 10, 0, 0, 0, Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
        val start = now - 86_400_000L
        val end = now + 7 * 86_400_000L

        val acc = AccountEntity("acc-1", "Bank Mandiri", AccountType.BANK, 5_000_000L, 5_000_000L, createdAt = now, updatedAt = now)
        val cat = DefaultSeedData.defaultCategories(now).first()
        val tx = TransactionEntity("tx-1", TransactionType.EXPENSE, TransactionStatus.POSTED, 125_000L, accountId = acc.id, categoryId = cat.id, description = "Kopi Arabika", dateMillis = now, postingKey = "k1", createdAt = now, updatedAt = now)
        val sub = SubscriptionBillEntity("sub-1", "Internet Biznet", SubscriptionKind.UTILITY, 375_000L, SubscriptionCycle.MONTHLY, accountId = acc.id, nextDueMillis = now + 86_400_000L, createdAt = now, updatedAt = now)
        val rec = RecurringTransactionEntity("rec-1", "Gaji Bulanan", TransactionType.INCOME, 10_000_000L, acc.id, frequency = RecurrenceFrequency.MONTHLY, nextRunMillis = now + 2 * 86_400_000L, createdAt = now)
        val debt = DebtEntity("debt-1", DebtDirection.BORROWED, "Budi", "", 1_000_000L, 0L, 0L, accountId = acc.id, dueDateMillis = now + 3 * 86_400_000L, createdAt = now, updatedAt = now)
        val rem = ReminderEntity("rem-1", "Bayar Pajak", "TAX", now + 4 * 86_400_000L, amount = 500_000L, createdAt = now)
        val custom = CalendarCustomEventEntity("cev-1", "Bonus Tahunan", now + 5 * 86_400_000L, amount = 2_000_000L, kind = "INCOME_EXPECTED", createdAt = now)

        val events = PlanningEngine.buildFinancialCalendarEvents(
            listOf(tx), listOf(sub), listOf(rec), listOf(debt), listOf(rem), listOf(custom), start, end
        )
        assertEquals(6, events.size)
        assertEquals(
            setOf(
                CalendarEventSource.TRANSACTION,
                CalendarEventSource.SUBSCRIPTION,
                CalendarEventSource.RECURRING,
                CalendarEventSource.DEBT_DUE,
                CalendarEventSource.REMINDER,
                CalendarEventSource.CUSTOM
            ),
            events.map { it.source }.toSet()
        )

        val snaps = listOf(
            NetWorthSnapshotEntity("nw-2026-10", "2026-10", now - 30L * 86_400_000L, 4_000_000L, 0L, 4_000_000L, 1_000_000L, 3_000_000L)
        )
        val livePos = FinancialPosition(5_000_000L, 5_000_000L, 0L, 5_000_000L, 1_000_000L, 4_000_000L)
        val series = PlanningEngine.buildNetWorthHistorySeries(snaps, livePos, now)
        assertEquals(2, series.size)
        assertEquals("ACTUAL", series[0].kind)
        assertEquals("CURRENT", series[1].kind)
        assertEquals(4_000_000L, series[1].netWorth)

        val searchKopi = PlanningEngine.globalSearchAllModules(
            "kopi", listOf(tx), listOf(acc), listOf(cat), emptyList(), emptyList(), listOf(debt), listOf(sub)
        )
        assertEquals(listOf("tx-1"), searchKopi.transactionIds)
        assertEquals(1, searchKopi.totalMatches)

        val searchBiz = PlanningEngine.globalSearchAllModules(
            "biznet", listOf(tx), listOf(acc), listOf(cat), emptyList(), emptyList(), listOf(debt), listOf(sub)
        )
        assertEquals(listOf("sub-1"), searchBiz.subscriptionIds)
    }

    @Test
    fun verifyCsvImportParsingSanitizationDuplicateDetectionAndRowErrorReporting() {
        val now = ZonedDateTime.of(2026, 11, 20, 0, 0, 0, 0, Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
        val csv = """
            Tanggal,Tipe,Deskripsi,Nominal,Kategori,Catatan
            2026-11-20,EXPENSE,"=SUM(1+1) Makan, Siang",Rp 75.000,Makanan & Minuman,+cmd
            46346,INCOME,Gaji Tambahan,1500000,Gaji & Pendapatan,Bonus
            2026-11-20,EXPENSE,Makan Siang Eksisting,50000,Makanan & Minuman,Dup check
            2026-11-20,EXPENSE,Makan Siang Eksisting,50000,Makanan & Minuman,Intra-batch dup
            bad-date,EXPENSE,Baris Tanggal Rusak,25000,,
            2026-11-20,TRANSFER,Transfer Antar Akun,100000,,Tidak diizinkan impor
            2026-11-20,EXPENSE,Nominal Nol,0,,
        """.trimIndent()

        val parsedRows = CsvExporterImporter.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val existing = listOf(
            TransactionEntity("ex-1", TransactionType.EXPENSE, TransactionStatus.POSTED, 50_000L, accountId = "bca", description = "Makan Siang Eksisting", dateMillis = now, postingKey = "ex1", createdAt = now, updatedAt = now)
        )
        val preview = TabularImportEngine.previewImport(
            rows = parsedRows,
            mapping = ImportColumnMapping(0, 1, 2, 3, categoryColumn = 4, notesColumn = 5, hasHeaderRow = true),
            existingTransactions = existing,
            existingCategories = DefaultSeedData.defaultCategories(now)
        )

        assertEquals(2, preview.validRows.size)
        assertEquals("SUM(1+1) Makan, Siang", preview.validRows[0].description)
        assertEquals("cmd", preview.validRows[0].notes)
        assertEquals(75_000L, preview.validRows[0].amount)
        assertEquals("cat-exp-food", preview.validRows[0].categoryId)
        assertEquals(TransactionType.INCOME, preview.validRows[1].type)
        assertEquals(1_500_000L, preview.validRows[1].amount)

        assertEquals(2, preview.duplicateRows.size)
        assertEquals(3, preview.errorRows.size)
    }

    @Test
    fun verifyCsvSignedNumbersUnicodeNewlinesFormulaExportAndRoundTrip() {
        val now = ZonedDateTime.of(2026, 11, 21, 9, 0, 0, 0, Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
        val rawCsv = buildString {
            appendLine("Tanggal,Tipe,Deskripsi,Nominal,Kategori,Catatan")
            appendLine("2026-11-21,EXPENSE,Diskon Negatif,-50000,Makanan & Minuman,Harus ditolak bukan jadi positif")
            appendLine("2026-11-21,EXPENSE,Format Rupiah Negatif,\"-Rp 75.000\",Makanan & Minuman,Negatif")
            appendLine("2026-11-21,EXPENSE,\"Kopi, \"\"Spesial\"\" — Rp50rb\",50000,Makanan & Minuman,\"Baris 1\nBaris 2 — éà\"")
            appendLine("2026-11-21,EXPENSE,-diskon awal,30000,Makanan & Minuman,=SUM(1+1)")
            appendLine("2026-11-21,INCOME,Gaji Nol,0,Gaji & Pendapatan,Nol")
        }

        val parsed = CsvExporterImporter.parseCsv(ByteArrayInputStream(rawCsv.toByteArray(Charsets.UTF_8)))
        assertEquals("-50000", parsed[1][3])
        assertEquals("-Rp 75.000", parsed[2][3])

        val preview = TabularImportEngine.previewImport(
            rows = parsed,
            mapping = ImportColumnMapping(0, 1, 2, 3, categoryColumn = 4, notesColumn = 5, hasHeaderRow = true),
            existingTransactions = emptyList(),
            existingCategories = DefaultSeedData.defaultCategories(now)
        )
        assertEquals(2, preview.validRows.size)
        assertEquals(3, preview.errorRows.size)
        assertTrue(preview.errorRows[0].reason.contains("-50000"))
        assertTrue(preview.errorRows[1].reason.contains("-Rp 75.000"))
        assertEquals("Kopi, \"Spesial\" — Rp50rb", preview.validRows[0].description)
        assertTrue(preview.validRows[0].notes.contains("Baris 1\nBaris 2"))
        assertEquals("diskon awal", preview.validRows[1].description)
        assertEquals("SUM(1+1)", preview.validRows[1].notes)

        // Export -> neutralize dangerous formula prefixes on text columns while preserving numeric amount & round-trip
        val txToExport = listOf(
            TransactionEntity("ex-1", TransactionType.EXPENSE, TransactionStatus.POSTED, 120_000L, accountId = "bca", description = "=1+1 Kopi, \"Luwak\"", notes = "-@cmd", dateMillis = now, postingKey = "rt1", createdAt = now, updatedAt = now)
        )
        val out = java.io.ByteArrayOutputStream()
        CsvExporterImporter.exportTransactions(out, txToExport)
        val exportedText = out.toString(Charsets.UTF_8.name())
        assertTrue(exportedText.contains("'=1+1 Kopi, \"\"Luwak\"\""))
        assertTrue(exportedText.contains("'-@cmd"))
        assertTrue(exportedText.contains(",120000,"))

        val reParsed = CsvExporterImporter.parseCsv(ByteArrayInputStream(exportedText.toByteArray(Charsets.UTF_8)))
        assertEquals(2, reParsed.size)
        assertEquals("120000", reParsed[1][4])
    }

    @Test
    fun verifyBackupCodecCompletenessFkRejectionAndCancellableHelper() = runTest {
        val now = 1_732_800_000_000L
        val acc = AccountEntity("acc-1", "BCA", AccountType.BANK, 2_000_000L, 2_000_000L, createdAt = now, updatedAt = now)
        val tx = TransactionEntity("tx-1", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 2_000_000L, accountId = "acc-1", description = "Saldo awal", dateMillis = now, postingKey = "open:acc-1", createdAt = now, updatedAt = now)
        val le = FinancialEngine.buildLedgerEntries(tx)
        val basePayload = FinoraBackupPayload(
            schemaVersion = 3,
            exportedAt = now,
            accounts = listOf(BackupAccountDto(acc.id, acc.name, acc.type, acc.openingBalance, acc.cachedBalance, createdAt = now, updatedAt = now)),
            transactions = listOf(BackupTransactionDto(tx.id, tx.type, tx.status, tx.amount, accountId = tx.accountId, description = tx.description, dateMillis = now, postingKey = tx.postingKey, createdAt = now, updatedAt = now)),
            ledgerEntries = le.map { BackupLedgerEntryDto(it.id, it.transactionId, it.postingKey, it.side, it.kind, it.accountId, amount = it.amount, dateMillis = now, createdAt = now) },
            attachments = listOf(BackupAttachmentDto("att-1", "tx-1", "struk.jpg", "image/jpeg", 1024L, "content://media/1", now)),
            auditLogs = listOf(BackupAuditLogDto("aud-1", "TX_CREATE", "tx-1", "Catat saldo awal", now))
        )

        val decodedOk = FinoraBackupCodec.decodeAndValidate(FinoraBackupCodec.encodePayload(basePayload)).getOrThrow()
        assertEquals(1, decodedOk.attachments.size)
        assertEquals(1, decodedOk.auditLogs.size)

        // Reject unsupported schema version
        assertTrue(
            FinoraBackupCodec.decodeAndValidate(
                FinoraBackupCodec.encodePayload(basePayload.copy(schemaVersion = 99))
            ).isFailure
        )
        // Reject wrong passphrase & tampered ciphertext/checksum envelope
        val env = BackupCryptoManager.createEnvelope(FinoraBackupCodec.encodePayload(basePayload), "Secret#1")
        assertTrue(BackupCryptoManager.validateAndDecrypt(env, "WrongPass").isFailure)
        assertTrue(BackupCryptoManager.validateAndDecrypt(env.replace("\"ciphertextBase64\":\"", "\"ciphertextBase64\":\"AAAA"), "Secret#1").isFailure)
        val plainEnv = BackupCryptoManager.createEnvelope(FinoraBackupCodec.encodePayload(basePayload), null)
        assertTrue(BackupCryptoManager.validateAndDecrypt(plainEnv.replace("\"checksumSha256\":\"", "\"checksumSha256\":\"0000"), null).isFailure)

        // Reject orphaned attachment & orphaned budget period BEFORE DB mutation
        assertTrue(
            FinoraBackupCodec.decodeAndValidate(
                FinoraBackupCodec.encodePayload(
                    basePayload.copy(attachments = listOf(BackupAttachmentDto("att-bad", "missing-tx", "a.jpg", "image/jpeg", 10L, "u", now)))
                )
            ).isFailure
        )
        assertTrue(
            FinoraBackupCodec.decodeAndValidate(
                FinoraBackupCodec.encodePayload(
                    basePayload.copy(budgetPeriods = listOf(BackupBudgetPeriodDto("bp-1", "missing-budget", "2026-11", 1000L, 0L, now)))
                )
            ).isFailure
        )

        // runCatchingCancellable rethrows CancellationException directly
        val cancelThrown = kotlin.runCatching {
            runCatchingCancellable { throw CancellationException("job cancelled") }
        }
        assertTrue(cancelThrown.exceptionOrNull() is CancellationException)
        val nonCancelFailure = runCatchingCancellable { error("transient error") }
        assertTrue(nonCancelFailure.isFailure)
    }

    @Test
    fun backupDecoderRejectsForgedCancelMarkerAndAcceptsLegitCancelledDebt() {
        val now = 1_732_800_000_000L
        val acc = AccountEntity("acc-1", "BCA", AccountType.BANK, 2_000_000L, 2_000_000L, createdAt = now, updatedAt = now)
        val tx = TransactionEntity("tx-1", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 2_000_000L, accountId = "acc-1", description = "Saldo awal", dateMillis = now, postingKey = "open:acc-1", createdAt = now, updatedAt = now)
        val le = FinancialEngine.buildLedgerEntries(tx)
        val base = FinoraBackupPayload(
            schemaVersion = 4,
            exportedAt = now,
            accounts = listOf(BackupAccountDto(acc.id, acc.name, acc.type, acc.openingBalance, acc.cachedBalance, createdAt = now, updatedAt = now)),
            transactions = listOf(BackupTransactionDto(tx.id, tx.type, tx.status, tx.amount, accountId = tx.accountId, description = tx.description, dateMillis = now, postingKey = tx.postingKey, createdAt = now, updatedAt = now)),
            ledgerEntries = le.map { BackupLedgerEntryDto(it.id, it.transactionId, it.postingKey, it.side, it.kind, it.accountId, amount = it.amount, dateMillis = now, createdAt = now) }
        )
        fun debt(id: String, paid: Long, settled: Boolean, notes: String, interest: Long = 0L) = BackupDebtDto(
            id = id, direction = DebtDirection.LENT, counterpartyName = "Budi", principalAmount = 300_000L,
            paidPrincipalAmount = paid, interestPaidOrReceived = interest, accountId = "acc-1", notes = notes,
            isSettled = settled, createdAt = now, updatedAt = now
        )
        fun payment(debtId: String) = BackupDebtPaymentDto("dp-$debtId", debtId, 300_000L, 0L, "acc-1", dateMillis = now, createdAt = now)
        fun decode(p: FinoraBackupPayload) = FinoraBackupCodec.decodeAndValidate(FinoraBackupCodec.encodePayload(p))
        val marker = DebtCancelPolicy.MARKER

        // Legitimate cancelled debt (as produced by the app: settled, paid == principal, no payments) is restorable.
        val legit = decode(base.copy(debts = listOf(debt("d-cancel", 300_000L, true, "$marker salah catat | asal"))))
        assertTrue(legit.isSuccess)
        assertEquals("$marker salah catat | asal", legit.getOrThrow().debts.single().notes)
        // Round trip through encode/decode twice keeps the same data (repeated restore input is stable).
        val again = decode(base.copy(debts = listOf(debt("d-cancel", 300_000L, true, "$marker salah catat | asal"))))
        assertEquals(legit.getOrThrow().debts, again.getOrThrow().debts)

        // Ordinary settled debt (has payments) carrying a forged marker -> rejected.
        assertTrue(decode(base.copy(debts = listOf(debt("d-paid", 300_000L, true, "$marker palsu")), debtPayments = listOf(payment("d-paid")))).isFailure)
        // Marker on an active debt, or with inconsistent amounts -> rejected.
        assertTrue(decode(base.copy(debts = listOf(debt("d-act", 0L, false, "$marker aktif")))).isFailure)
        assertTrue(decode(base.copy(debts = listOf(debt("d-bad", 100_000L, true, "$marker ganjil")))).isFailure)
        assertTrue(decode(base.copy(debts = listOf(debt("d-int", 300_000L, true, "$marker bunga", interest = 5L)))).isFailure)
        // Legitimate shape but a payment row exists for it -> rejected.
        assertTrue(decode(base.copy(debts = listOf(debt("d-cancel", 300_000L, true, "$marker x")), debtPayments = listOf(payment("d-cancel")))).isFailure)
        // Ordinary debts without the marker are unaffected (compatibility with existing backups).
        assertTrue(decode(base.copy(debts = listOf(debt("d-ok", 300_000L, true, "lunas biasa")), debtPayments = listOf(payment("d-ok")))).isSuccess)
        assertTrue(decode(base.copy(schemaVersion = 3, debts = listOf(debt("d-old", 0L, false, "catatan lama")))).isSuccess)
    }

    @Test
    fun verifyFinancialOverflowSafetyAndExtendedReconciliationAudit() {
        // 1. Checked Long addition/subtraction/multiplication throw ArithmeticException instead of silent wraparound
        assertThrows(ArithmeticException::class.java) {
            FinancialEngine.safeAdd(Long.MAX_VALUE, 1L)
        }
        assertThrows(ArithmeticException::class.java) {
            FinancialEngine.safeSub(Long.MIN_VALUE, 1L)
        }
        assertThrows(ArithmeticException::class.java) {
            FinancialEngine.safeMul(Long.MAX_VALUE / 2L, 3L)
        }

        // 2. Basis-point ratio handles values near Long.MAX_VALUE without intermediate Long overflow
        val hugeAmount = Long.MAX_VALUE / 2L
        assertEquals(5_000L, FinancialEngine.safeBpsRatio(hugeAmount, Long.MAX_VALUE - 1L))

        val now = 1_732_800_000_000L
        val hugeDebt = DebtEntity(
            id = "d-huge",
            direction = DebtDirection.BORROWED,
            counterpartyName = "Huge",
            counterpartyContact = "",
            principalAmount = 100_000_000_000_000_000L, // 10^17 IDR (> Long.MAX_VALUE / 1200)
            paidPrincipalAmount = 0L,
            interestPaidOrReceived = 0L,
            annualInterestRateBps = 1200L,
            minimumMonthlyPayment = 10_000_000_000_000_000L,
            accountId = "acc-1",
            createdAt = now,
            updatedAt = now
        )
        val plan = PlanningEngine.simulateDebtPayoffPlan(listOf(hugeDebt), DebtPayoffStrategy.AVALANCHE)
        assertTrue(plan.totalInterestPaid > 0L)

        // 3. Reconciliation catches invalid transfer destination, negative tx, and overpaid debt
        val acc = AccountEntity("acc-1", "BCA", AccountType.BANK, 1_000_000L, 1_000_000L, createdAt = now, updatedAt = now)
        val badTransfer = TransactionEntity("tx-tr", TransactionType.TRANSFER, TransactionStatus.POSTED, 100_000L, accountId = "acc-1", destinationAccountId = "missing-dest", description = "Tr", dateMillis = now, postingKey = "trbad", createdAt = now, updatedAt = now)
        val badDebt = DebtEntity("d-bad", DebtDirection.BORROWED, "Budi", "", 100_000L, 150_000L, 0L, accountId = "acc-1", createdAt = now, updatedAt = now)
        val report = FinancialEngine.runReconciliationAudit(listOf(acc), listOf(badTransfer), emptyList(), listOf(badDebt))
        assertFalse(report.isHealthy)
        assertTrue(report.issues.any { it.code == "INVALID_TRANSFER_DESTINATION" })
        assertTrue(report.issues.any { it.code == "INVALID_DEBT_STATE" })

        // 4. XLSX ZIP resource limits (excessive entries & missing xl/workbook.xml) enforced on JVM boundary
        val tooManyZip = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(tooManyZip).use { z ->
            repeat(com.finora.finance.export.XlsxImporter.MAX_ZIP_ENTRIES + 2) { idx ->
                z.putNextEntry(java.util.zip.ZipEntry("e_$idx.txt"))
                z.write("x".toByteArray())
                z.closeEntry()
            }
        }
        assertTrue(
            kotlin.runCatching {
                com.finora.finance.export.XlsxImporter.parseWorkbook(ByteArrayInputStream(tooManyZip.toByteArray()))
            }.isFailure
        )
    }

    @Test
    fun verifyBackupCodecRoundTripV2CompatibilityAndIntegrityRejection() {
        val now = 1_732_800_000_000L
        val acc = AccountEntity("acc-1", "BCA", AccountType.BANK, 2_000_000L, 2_000_000L, createdAt = now, updatedAt = now)
        val tx = TransactionEntity("tx-1", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 2_000_000L, accountId = "acc-1", description = "Saldo awal", dateMillis = now, postingKey = "open:acc-1", createdAt = now, updatedAt = now)
        val le = FinancialEngine.buildLedgerEntries(tx)

        val payload = FinoraBackupPayload(
            schemaVersion = 3,
            exportedAt = now,
            accounts = listOf(BackupAccountDto(acc.id, acc.name, acc.type, acc.openingBalance, acc.cachedBalance, createdAt = now, updatedAt = now)),
            transactions = listOf(BackupTransactionDto(tx.id, tx.type, tx.status, tx.amount, accountId = tx.accountId, description = tx.description, dateMillis = now, postingKey = tx.postingKey, createdAt = now, updatedAt = now)),
            ledgerEntries = le.map { BackupLedgerEntryDto(it.id, it.transactionId, it.postingKey, it.side, it.kind, it.accountId, amount = it.amount, dateMillis = now, createdAt = now) }
        )

        val encoded = FinoraBackupCodec.encodePayload(payload)
        val envelope = BackupCryptoManager.createEnvelope(encoded, "PassRahasia#99")
        val plainRes = BackupCryptoManager.validateAndDecrypt(envelope, "PassRahasia#99")
        assertTrue(plainRes.isSuccess)

        val decodedRes = FinoraBackupCodec.decodeAndValidate(plainRes.getOrThrow())
        assertTrue(decodedRes.isSuccess)
        val decoded = decodedRes.getOrThrow()
        assertEquals(1, decoded.accounts.size)
        assertEquals(2_000_000L, decoded.accounts.first().cachedBalance)
        assertEquals(2, decoded.ledgerEntries.size)

        // v2 compatibility (omits v3 subscriptions/snapshots/calendar arrays)
        val v2Json = """{"schemaVersion":2,"exportedAt":$now,"accounts":[],"transactions":[],"ledgerEntries":[]}"""
        assertTrue(FinoraBackupCodec.decodeAndValidate(v2Json).isSuccess)

        // Integrity failure (account cached balance mismatch) must be rejected before DB mutation
        val badBalancePayload = FinoraBackupCodec.encodePayload(
            payload.copy(accounts = listOf(BackupAccountDto(acc.id, acc.name, acc.type, acc.openingBalance, 9_999_999L, createdAt = now, updatedAt = now)))
        )
        assertTrue(FinoraBackupCodec.decodeAndValidate(badBalancePayload).isFailure)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun verifySingleFlightMutationExecutorPreventsDuplicateTapsAndPropagatesCancellation() = runTest {
        val executor = SingleFlightMutationExecutor(nowProvider = { 1234L })
        assertEquals(UiOperationState.Idle, executor.state.value)

        // 1. Success transition
        val okRes = executor.execute("Simpan", "Berhasil") { 42 }
        assertEquals(42, okRes.getOrThrow())
        assertEquals(UiOperationState.Success("Berhasil", 1234L), executor.state.value)

        // 2. Concurrent duplicate tap rejected while first is InFlight
        val gate = CompletableDeferred<Unit>()
        val firstJob = async {
            executor.execute("Transfer", "Sukses") {
                gate.await()
                "done"
            }
        }
        runCurrent()
        assertTrue(executor.state.value is UiOperationState.InFlight)
        val dupRes = executor.execute("Transfer", "Sukses") { "dup" }
        assertTrue(dupRes.isFailure)
        gate.complete(Unit)
        assertEquals("done", firstJob.await().getOrThrow())

        // 3. CancellationException propagates directly and resets to Idle (never converted to Error)
        val cancelGate = CompletableDeferred<Unit>()
        val cancellingJob = async {
            executor.execute("Batal", "Tidak") {
                cancelGate.await()
            }
        }
        runCurrent()
        cancellingJob.cancel(CancellationException("User cancelled"))
        val caught = runCatching { cancellingJob.await() }
        assertTrue(caught.exceptionOrNull() is CancellationException)
        assertEquals(UiOperationState.Idle, executor.state.value)

        // 4. Failed mutation enters Error, and retry succeeds cleanly recovering state
        val failRes = executor.execute("Sinkron", "OK") { throw IllegalStateException("Kegagalan sementara") }
        assertTrue(failRes.isFailure)
        assertTrue(executor.state.value is UiOperationState.Error)
        val retryRes = executor.execute("Sinkron", "Pulih") { "ok" }
        assertEquals("ok", retryRes.getOrThrow())
        assertEquals(UiOperationState.Success("Pulih", 1234L), executor.state.value)
    }
}
