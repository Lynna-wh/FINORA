package com.finora.finance

import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import com.finora.finance.export.CsvExporterImporter
import com.finora.finance.security.BackupCryptoManager
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class PlanningAndSecurityUnitTest {

    @Test
    fun verifyM16SubscriptionCyclesNormalizationAndSummary() {
        val now = 1_732_800_000_000L
        val subs = listOf(
            SubscriptionBillEntity("s1", "Internet", SubscriptionKind.UTILITY, 300_000L, SubscriptionCycle.MONTHLY, accountId = "bca", nextDueMillis = now + 2 * 86_400_000L, createdAt = now, updatedAt = now),
            SubscriptionBillEntity("s2", "Cloud Tahunan", SubscriptionKind.SUBSCRIPTION, 1_200_000L, SubscriptionCycle.YEARLY, accountId = "bca", nextDueMillis = now - 86_400_000L, createdAt = now, updatedAt = now),
            SubscriptionBillEntity("s3", "Nonaktif", SubscriptionKind.OTHER, 999_000L, SubscriptionCycle.MONTHLY, accountId = "bca", nextDueMillis = now, isActive = false, createdAt = now, updatedAt = now)
        )
        val summary = PlanningEngine.computeSubscriptionSummary(subs, now)
        assertEquals(2, summary.activeCount)
        assertEquals(400_000L, summary.monthlyNormalizedTotal)
        assertEquals(4_800_000L, summary.annualNormalizedTotal)
        assertEquals(1, summary.dueSoonCount)
        assertEquals(1, summary.overdueCount)
        assertEquals(1_500_000L, summary.unpaidCycleTotal)
    }

    @Test
    fun verifyM18EmergencyFundWithEssentialCategoriesAndRefunds() {
        val now = 1_732_800_000_000L
        val cfg = EmergencyFundConfigEntity(
            targetMonths = 6,
            linkedGoalId = "goal-ef",
            essentialCategoryIdsCsv = "cat-exp-food,cat-exp-bills",
            monthlyTargetContribution = 2_000_000L,
            updatedAt = now
        )
        val txs = listOf(
            TransactionEntity("e1", TransactionType.EXPENSE, TransactionStatus.POSTED, 3_000_000L, accountId = "bca", categoryId = "cat-exp-food", description = "Makan", dateMillis = now - 5 * 86_400_000L, postingKey = "ef1", createdAt = now, updatedAt = now),
            TransactionEntity("r1", TransactionType.REFUND, TransactionStatus.POSTED, 500_000L, accountId = "bca", categoryId = "cat-exp-food", parentTransactionId = "e1", description = "Refund", dateMillis = now - 4 * 86_400_000L, postingKey = "ef2", createdAt = now, updatedAt = now),
            TransactionEntity("e2", TransactionType.EXPENSE, TransactionStatus.POSTED, 1_500_000L, accountId = "bca", categoryId = "cat-exp-bills", description = "Listrik", dateMillis = now - 3 * 86_400_000L, postingKey = "ef3", createdAt = now, updatedAt = now),
            TransactionEntity("e3", TransactionType.EXPENSE, TransactionStatus.POSTED, 9_000_000L, accountId = "bca", categoryId = "cat-exp-lifestyle", description = "Hiburan non-esensial", dateMillis = now - 2 * 86_400_000L, postingKey = "ef4", createdAt = now, updatedAt = now)
        )
        val goals = listOf(
            SavingsGoalEntity("goal-ef", "Dana Darurat", "EMERGENCY", 24_000_000L, 8_000_000L, createdAt = now, updatedAt = now)
        )
        val status = PlanningEngine.computeEmergencyFundStatus(cfg, txs, goals, now)
        assertTrue(status.hasSufficientExpenseData)
        assertEquals(4_000_000L, status.monthlyEssentialExpense)
        assertEquals(24_000_000L, status.targetFundAmount)
        assertEquals(8_000_000L, status.currentFundAmount)
        assertEquals(16_000_000L, status.deficitAmount)
        assertEquals(8, status.estimatedMonthsToTarget)
    }

    @Test
    fun verifyM19ForecastExcludesInternalTransfersAndDetectsDeficit() {
        val now = 1_732_800_000_000L
        val acc = AccountEntity("bca", "BCA", AccountType.BANK, 500_000L, 500_000L, createdAt = now, updatedAt = now)
        val open = TransactionEntity("op", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 500_000L, accountId = "bca", description = "Awal", dateMillis = now - 10_000L, postingKey = "op", createdAt = now, updatedAt = now)
        val entries = FinancialEngine.buildLedgerEntries(open)
        val subs = listOf(
            SubscriptionBillEntity("sub1", "Cicilan Besar", SubscriptionKind.INSTALLMENT, 1_200_000L, SubscriptionCycle.MONTHLY, accountId = "bca", nextDueMillis = now + 2 * 86_400_000L, createdAt = now, updatedAt = now)
        )
        val recurring = listOf(
            RecurringTransactionEntity("rec-tr", "Transfer Rutin", TransactionType.TRANSFER, 2_000_000L, accountId = "bca", destinationAccountId = "gopay", frequency = RecurrenceFrequency.MONTHLY, nextRunMillis = now + 1 * 86_400_000L, createdAt = now)
        )
        val forecast = PlanningEngine.computeCashFlowForecast(
            accounts = listOf(acc),
            transactions = listOf(open),
            ledgerEntries = entries,
            subscriptions = subs,
            recurring = recurring,
            debts = emptyList(),
            horizonDays = 7,
            includeEstimatedVariable = false,
            lowBalanceThreshold = 100_000L,
            nowMillis = now
        )
        assertEquals(7, forecast.points.size)
        assertEquals(0L, forecast.totalProjectedInflow)
        assertEquals(1_200_000L, forecast.totalProjectedOutflow)
        assertEquals(-700_000L, forecast.endingProjectedBalance)
        assertTrue(forecast.deficitDayCount > 0)
    }

    @Test
    fun verifyM21DebtPayoffStrategiesWithoutMutatingEntities() {
        val now = 1_732_800_000_000L
        val debts = listOf(
            DebtEntity("d1", DebtDirection.BORROWED, "Kartu A", "", 4_000_000L, 0L, 0L, annualInterestRateBps = 2400L, minimumMonthlyPayment = 400_000L, payoffPriorityOrder = 2, accountId = "bca", createdAt = now, updatedAt = now),
            DebtEntity("d2", DebtDirection.BORROWED, "Pinjaman B", "", 1_200_000L, 0L, 0L, annualInterestRateBps = 0L, minimumMonthlyPayment = 200_000L, payoffPriorityOrder = 1, accountId = "bca", createdAt = now, updatedAt = now)
        )
        val avalanche = PlanningEngine.simulateDebtPayoffPlan(debts, DebtPayoffStrategy.AVALANCHE, 500_000L)
        val snowball = PlanningEngine.simulateDebtPayoffPlan(debts, DebtPayoffStrategy.SNOWBALL, 500_000L)
        val custom = PlanningEngine.simulateDebtPayoffPlan(debts, DebtPayoffStrategy.CUSTOM, 500_000L)

        assertEquals("Kartu A", avalanche.payoffOrder.first().counterpartyName)
        assertEquals("Pinjaman B", snowball.payoffOrder.first().counterpartyName)
        assertEquals("Pinjaman B", custom.payoffOrder.first().counterpartyName)
        assertTrue(avalanche.totalInterestPaid <= snowball.totalInterestPaid)
        assertTrue(avalanche.interestSaved > 0L)
        assertEquals(0L, debts[0].paidPrincipalAmount)
        assertEquals(0L, debts[1].paidPrincipalAmount)
    }

    @Test
    fun verifyBackupCryptoManagerV3EncryptedAndV2Compatibility() {
        val payload = """{"accounts":[{"id":"acc-1","name":"BCA"}],"transactions":[]}"""
        val encryptedEnvelope = BackupCryptoManager.createEnvelope(payload, "RahasiaFinora#2026")
        assertTrue(encryptedEnvelope.contains("\"schemaVersion\":3"))
        val decrypted = BackupCryptoManager.validateAndDecrypt(encryptedEnvelope, "RahasiaFinora#2026")
        assertTrue(decrypted.isSuccess)
        assertEquals(payload, decrypted.getOrThrow())

        // Wrong passphrase & missing passphrase rejected
        assertTrue(BackupCryptoManager.validateAndDecrypt(encryptedEnvelope, "SalahPass").isFailure)
        assertTrue(BackupCryptoManager.validateAndDecrypt(encryptedEnvelope, null).isFailure)

        // Plain v2 envelope still validates cleanly for backward restore
        val checksum = BackupCryptoManager.sha256Hex(payload.toByteArray(Charsets.UTF_8))
        val encodedPayload = kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer(), payload)
        val v2Plain = """{"format":"FINORA_BACKUP","schemaVersion":2,"appVersion":"2.0.0","exportedAt":1732800000000,"currency":"IDR","encrypted":false,"checksumSha256":"$checksum","payloadJson":$encodedPayload}"""
        assertEquals(payload, BackupCryptoManager.validateAndDecrypt(v2Plain, null).getOrThrow())

        // Tampered checksum rejected
        val tampered = v2Plain.replace(checksum, "0".repeat(64))
        assertTrue(BackupCryptoManager.validateAndDecrypt(tampered, null).isFailure)
    }

    @Test
    fun verifyCsvExportWritesExpectedUtf8HeadersAndEscapesQuotes() {
        val now = 1_732_800_000_000L
        val out = ByteArrayOutputStream()
        val tx = TransactionEntity(
            id = "t-csv",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.POSTED,
            amount = 85_000L,
            accountId = "bca",
            description = "Kopi, \"Spesial\"",
            notes = "Catatan\nBaris",
            dateMillis = now,
            postingKey = "csv:1",
            createdAt = now,
            updatedAt = now
        )
        CsvExporterImporter.exportTransactions(out, listOf(tx))
        val csv = out.toString(Charsets.UTF_8.name())
        assertTrue(csv.startsWith("Tanggal,Tipe,Deskripsi,Akun,Nominal IDR,Status,Catatan"))
        assertTrue(csv.contains("\"Kopi, \"\"Spesial\"\"\""))
    }
}
