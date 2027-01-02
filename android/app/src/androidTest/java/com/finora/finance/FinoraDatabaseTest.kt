package com.finora.finance

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.finora.finance.data.local.AttachmentEntity
import com.finora.finance.data.local.BudgetEntity
import com.finora.finance.data.local.BudgetPeriodEntity
import com.finora.finance.data.local.FinoraDatabase
import com.finora.finance.data.local.RecurringTransactionEntity
import com.finora.finance.data.local.SubscriptionBillEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.model.*
import com.finora.finance.export.TabularImportEngine
import com.finora.finance.export.XlsxExporter
import com.finora.finance.export.XlsxImporter
import com.finora.finance.worker.BackupDestinationSink
import com.finora.finance.worker.FinoraWorkScheduler
import com.finora.finance.worker.RecurringAndReminderWorker
import com.finora.finance.worker.ScheduledBackupWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class FinoraDatabaseTest {
    private lateinit var db: FinoraDatabase
    private lateinit var repo: FinoraRepository

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            FinoraDatabase::class.java
        ).allowMainThreadQueries().build()
        repo = FinoraRepository(db)
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun testAtomicEditReversalRefundOverRefundGuardAndZeroOrphanDelete() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 5_000_000L)
        val now = System.currentTimeMillis()
        val tx = TransactionEntity(
            id = "tx-100",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.POSTED,
            amount = 200_000L,
            accountId = acc.id,
            categoryId = "cat-exp-food",
            description = "Makan Siang",
            dateMillis = now,
            postingKey = "pk-100",
            createdAt = now,
            updatedAt = now
        )
        repo.recordTransaction(tx)
        repo.editTransaction(tx.copy(amount = 350_000L))
        repo.recordRefund(parentTransactionId = "tx-100", amount = 100_000L, accountId = acc.id)

        // Over-refund above remaining 250_000L must be rejected
        val overRefund = runCatching {
            repo.recordRefund(parentTransactionId = "tx-100", amount = 300_000L, accountId = acc.id)
        }
        assertTrue(overRefund.isFailure)

        val reportAfterRefund = repo.runIntegrityAndReconciliation()
        assertTrue(reportAfterRefund.isHealthy)
        assertEquals(4_750_000L, db.dao().getAllAccounts().first().cachedBalance)
        assertTrue(db.verifyDatabaseIntegrity())

        // Decision 4.2: delete of an accounting-affecting transaction == VOID (record + audit kept, ledger reversed).
        repo.deleteTransaction("tx-100")
        assertEquals(TransactionStatus.VOIDED, db.dao().getTransactionById("tx-100")!!.status)
        assertTrue(db.dao().getAllLedgerEntries().filter { it.transactionId == "tx-100" }.all { it.isReversed })
        assertEquals(5_000_000L, db.dao().getAllAccounts().first().cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testForeignKeyRestrictAndDuplicatePostingKeyConstraint() = runBlocking {
        val acc = repo.createAccount("Mandiri", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()

        val dup = runCatching {
            repo.recordTransaction(
                TransactionEntity(
                    id = "tx-dup",
                    type = TransactionType.INCOME,
                    status = TransactionStatus.POSTED,
                    amount = 50_000L,
                    accountId = acc.id,
                    description = "Duplikat",
                    dateMillis = now,
                    postingKey = "open:${acc.id}",
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
        assertTrue(dup.exceptionOrNull() is SQLiteConstraintException)

        val deleteRestricted = runCatching {
            db.openHelper.writableDatabase.execSQL("DELETE FROM `accounts` WHERE `id` = '${acc.id}'")
        }
        assertTrue(deleteRestricted.isFailure)
    }

    @Test
    fun testSubscriptionIdempotencyAndPriceHistory() = runBlocking {
        val acc = repo.createAccount("Mandiri", AccountType.BANK, 2_000_000L)
        val now = System.currentTimeMillis()
        val sub = SubscriptionBillEntity(
            id = "sub-1",
            name = "Listrik PLN",
            kind = SubscriptionKind.UTILITY,
            amount = 450_000L,
            cycle = SubscriptionCycle.MONTHLY,
            accountId = acc.id,
            nextDueMillis = now + 86_400_000L,
            createdAt = now,
            updatedAt = now
        )
        repo.createSubscriptionBill(sub)
        repo.updateSubscriptionAmount(sub.id, 500_000L, "Kenaikan pemakaian")
        val paidTx = repo.markSubscriptionPaid(sub.id, fromNotificationAction = true)
        assertEquals(500_000L, paidTx.amount)
        assertEquals(1_500_000L, db.dao().getAllAccounts().first().cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testXlsxRoundTripAndCorruptRejectionOnAndroidXmlPullParser() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_500_000L)
        val now = System.currentTimeMillis()
        val tx = TransactionEntity(
            id = "tx-xlsx-1",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.POSTED,
            amount = 75_000L,
            accountId = acc.id,
            description = "=SUM(1+1) Kopi",
            dateMillis = now,
            postingKey = "pk-xlsx-1",
            createdAt = now,
            updatedAt = now
        )
        repo.recordTransaction(tx)
        val out = ByteArrayOutputStream()
        XlsxExporter.exportWorkbook(out, db.dao().getAllAccounts(), db.dao().getAllTransactions())

        val sheets = XlsxImporter.parseWorkbook(ByteArrayInputStream(out.toByteArray()))
        assertEquals(2, sheets.size)
        val txSheetRows = sheets[1].rows
        assertTrue(txSheetRows.any { row -> row.any { it.contains("SUM(1+1) Kopi") && !it.startsWith("=") } })

        val badXlsx = runCatching {
            XlsxImporter.parseWorkbook(ByteArrayInputStream("bukan-file-zip".toByteArray()))
        }
        assertTrue(badXlsx.isFailure)
    }

    @Test
    fun testMigration1To2And2To3PreservesExistingRowsAndIntegrity() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbName = "finora_migration_test_v1_v3"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `accounts` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `transactions` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `amount` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `debts` (`id` TEXT NOT NULL, `principalAmount` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `app_settings` (`id` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("INSERT INTO `accounts` VALUES ('acc-1', 'BCA Asli')")
                        db.execSQL("INSERT INTO `transactions` VALUES ('tx-1', 'acc-1', 150000)")
                        db.execSQL("INSERT INTO `debts` VALUES ('d-1', 500000)")
                        db.execSQL("INSERT INTO `app_settings` VALUES ('singleton', 1)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        val migratedDb = helper.writableDatabase
        FinoraDatabase.MIGRATION_1_2.migrate(migratedDb)
        FinoraDatabase.MIGRATION_2_3.migrate(migratedDb)

        migratedDb.query("SELECT COUNT(*) FROM `accounts` WHERE `id` = 'acc-1'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
        migratedDb.query("SELECT COUNT(*) FROM `transactions` WHERE `id` = 'tx-1'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
        migratedDb.query("SELECT `schemaVersion` FROM `app_settings` WHERE `id` = 'singleton'").use {
            assertTrue(it.moveToFirst())
            assertEquals(3, it.getInt(0))
        }
        migratedDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='audit_logs'").use {
            assertTrue(it.moveToFirst())
        }
        migratedDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='subscriptions'").use {
            assertTrue(it.moveToFirst())
        }
        migratedDb.query("PRAGMA integrity_check").use {
            assertTrue(it.moveToFirst())
            assertEquals("ok", it.getString(0).lowercase())
        }
        migratedDb.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun testDatabaseSeedingIdempotencyAndPreservesUserSettings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbName = "finora_seed_idempotency_test.db"
        context.deleteDatabase(dbName)
        val seededDb = Room.databaseBuilder(context, FinoraDatabase::class.java, dbName)
            .addCallback(FinoraDatabase.seedCallback())
            .allowMainThreadQueries()
            .build()
        try {
            val seededRepo = FinoraRepository(seededDb)
            val initialSettings = seededDb.dao().getSettings()
            assertNotNull(initialSettings)
            assertEquals(ThemeMode.DARK, initialSettings!!.themeMode)
            assertTrue(initialSettings.screenshotPrivacyEnabled)
            assertFalse(initialSettings.pinEnabled)
            assertFalse(initialSettings.hideAmounts)
            assertEquals(14, seededDb.dao().getCategoryCount())
            assertNotNull(seededDb.dao().getEmergencyFundConfig())

            seededRepo.updateSettings {
                it.copy(
                    themeMode = ThemeMode.LIGHT,
                    screenshotPrivacyEnabled = false,
                    hideAmounts = true
                )
            }

            seededRepo.ensureInitialSeed()
            seededRepo.ensureInitialSeed()

            val afterSettings = seededDb.dao().getSettings()!!
            assertEquals(ThemeMode.LIGHT, afterSettings.themeMode)
            assertFalse(afterSettings.screenshotPrivacyEnabled)
            assertTrue(afterSettings.hideAmounts)
            assertEquals(14, seededDb.dao().getCategoryCount())
        } finally {
            seededDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun testRapidSuccessiveEditTransactionsGenerateUniqueLedgerIds() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 10_000_000L)
        val now = System.currentTimeMillis()
        val tx = TransactionEntity(
            id = "tx-rapid",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.POSTED,
            amount = 100_000L,
            accountId = acc.id,
            categoryId = "cat-exp-food",
            description = "Belanja",
            dateMillis = now,
            postingKey = "pk-rapid",
            createdAt = now,
            updatedAt = now
        )
        repo.recordTransaction(tx)

        for (i in 1..20) {
            val latest = db.dao().getTransactionById("tx-rapid")!!
            repo.editTransaction(latest.copy(amount = 100_000L + i * 1_000L))
        }

        val entries = db.dao().getAllLedgerEntries().filter { it.transactionId == "tx-rapid" }
        assertEquals(21 * 2, entries.size)
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(2, entries.count { !it.isReversed })
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertEquals(10_000_000L - 120_000L, repo.computeAccountBalanceSql(acc.id))
    }

    @Test
    fun testOverdraftAndInactiveOrArchivedAccountGuardsAreAtomic() = runBlocking {
        val strictAcc = repo.createAccount("Dompet Ketat", AccountType.CASH, 100_000L, allowOverdraft = false)
        val flexAcc = repo.createAccount("Kartu Fleksibel", AccountType.BANK, 100_000L, allowOverdraft = true)
        val now = System.currentTimeMillis()

        val overAttempt = runCatching {
            repo.recordTransaction(
                TransactionEntity(
                    id = "tx-over",
                    type = TransactionType.EXPENSE,
                    status = TransactionStatus.POSTED,
                    amount = 250_000L,
                    accountId = strictAcc.id,
                    description = "Melebihi Saldo",
                    dateMillis = now,
                    postingKey = "pk-over",
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
        assertTrue(overAttempt.isFailure)
        assertNull(db.dao().getTransactionById("tx-over"))
        assertEquals(100_000L, db.dao().getAccountById(strictAcc.id)!!.cachedBalance)

        repo.recordTransaction(
            TransactionEntity(
                id = "tx-flex",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.POSTED,
                amount = 250_000L,
                accountId = flexAcc.id,
                description = "Overdraft Diizinkan",
                dateMillis = now,
                postingKey = "pk-flex",
                createdAt = now,
                updatedAt = now
            )
        )
        assertEquals(-150_000L, db.dao().getAccountById(flexAcc.id)!!.cachedBalance)

        db.dao().upsertAccount(strictAcc.copy(isActive = false))
        val inactiveAttempt = runCatching {
            repo.recordTransaction(
                TransactionEntity(
                    id = "tx-inact",
                    type = TransactionType.INCOME,
                    status = TransactionStatus.POSTED,
                    amount = 50_000L,
                    accountId = strictAcc.id,
                    description = "Ke Akun Nonaktif",
                    dateMillis = now,
                    postingKey = "pk-inact",
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
        assertTrue(inactiveAttempt.isFailure)
        assertNull(db.dao().getTransactionById("tx-inact"))

        db.dao().upsertAccount(flexAcc.copy(isArchived = true))
        val archivedAttempt = runCatching {
            repo.recordTransaction(
                TransactionEntity(
                    id = "tx-arch",
                    type = TransactionType.INCOME,
                    status = TransactionStatus.POSTED,
                    amount = 50_000L,
                    accountId = flexAcc.id,
                    description = "Ke Akun Arsip",
                    dateMillis = now,
                    postingKey = "pk-arch",
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
        assertTrue(archivedAttempt.isFailure)
        assertNull(db.dao().getTransactionById("tx-arch"))
    }

    @Test
    fun testDeleteExpenseCascadesChildRefundsLeavingZeroOrphansAndSqlBalanceParity() = runBlocking {
        val acc = repo.createAccount("Mandiri", AccountType.BANK, 2_000_000L)
        val dest = repo.createAccount("GoPay", AccountType.EWALLET, 0L)
        val now = System.currentTimeMillis()

        val exp = TransactionEntity(
            id = "tx-exp-parent",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.POSTED,
            amount = 500_000L,
            accountId = acc.id,
            categoryId = "cat-exp-shopping",
            description = "Belanja",
            dateMillis = now,
            postingKey = "pk-parent",
            createdAt = now,
            updatedAt = now
        )
        repo.recordTransaction(exp)
        val r1 = repo.recordRefund(parentTransactionId = exp.id, amount = 100_000L, accountId = acc.id)
        val r2 = repo.recordRefund(parentTransactionId = exp.id, amount = 150_000L, accountId = acc.id)
        repo.recordTransaction(
            TransactionEntity(
                id = "tx-tr-1",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.POSTED,
                amount = 300_000L,
                accountId = acc.id,
                destinationAccountId = dest.id,
                description = "Top Up",
                dateMillis = now,
                postingKey = "pk-tr-1",
                createdAt = now,
                updatedAt = now
            )
        )

        repo.deleteTransaction(exp.id)

        assertEquals(TransactionStatus.VOIDED, db.dao().getTransactionById(exp.id)!!.status)
        assertEquals(TransactionStatus.VOIDED, db.dao().getTransactionById(r1.id)!!.status)
        assertEquals(TransactionStatus.VOIDED, db.dao().getTransactionById(r2.id)!!.status)
        assertTrue(db.dao().getAllTransactions().filter { it.type == TransactionType.REFUND }.all { it.status == TransactionStatus.VOIDED })

        val allEntries = db.dao().getAllLedgerEntries()
        val expectedMandiri = FinancialEngine.computeAccountBalance(acc.id, allEntries)
        val sqlMandiri = repo.computeAccountBalanceSql(acc.id)
        assertEquals(1_700_000L, expectedMandiri)
        assertEquals(expectedMandiri, sqlMandiri)
        assertEquals(expectedMandiri, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    // --- HIGH-03 Regression Tests: Atomic Overdraft & Status Guards on editTransaction / deleteTransaction ---

    @Test
    fun testEditIncomeShrinkBelowSpentFailsAtomicallyWhenOverdraftDisabled() = runBlocking {
        val acc = repo.createAccount("BCA Ketat", AccountType.BANK, 0L, allowOverdraft = false)
        val now = System.currentTimeMillis()
        val inc = TransactionEntity("tx-inc-1", TransactionType.INCOME, TransactionStatus.POSTED, 500_000L, accountId = acc.id, description = "Gaji", dateMillis = now, postingKey = "pk-i1", createdAt = now, updatedAt = now)
        val exp = TransactionEntity("tx-exp-1", TransactionType.EXPENSE, TransactionStatus.POSTED, 400_000L, accountId = acc.id, description = "Sewa", dateMillis = now + 1, postingKey = "pk-e1", createdAt = now, updatedAt = now)
        repo.recordTransaction(inc)
        repo.recordTransaction(exp)
        assertEquals(100_000L, db.dao().getAccountById(acc.id)!!.cachedBalance)

        // Shrinking INCOME from 500k to 100k would push BCA Ketat to -300k -> must fail atomically
        val attempt = runCatching { repo.editTransaction(inc.copy(amount = 100_000L)) }
        assertTrue(attempt.isFailure)
        assertEquals(500_000L, db.dao().getTransactionById(inc.id)!!.amount)
        assertEquals(100_000L, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testEditIncomeMoveFromSpentAccountToAnotherFailsAtomically() = runBlocking {
        val accA = repo.createAccount("BCA", AccountType.BANK, 0L, allowOverdraft = false)
        val accB = repo.createAccount("Mandiri", AccountType.BANK, 0L, allowOverdraft = false)
        val now = System.currentTimeMillis()
        val inc = TransactionEntity("tx-inc-mv", TransactionType.INCOME, TransactionStatus.POSTED, 500_000L, accountId = accA.id, description = "Bonus", dateMillis = now, postingKey = "pk-mv1", createdAt = now, updatedAt = now)
        val exp = TransactionEntity("tx-exp-mv", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = accA.id, description = "Belanja", dateMillis = now + 1, postingKey = "pk-mv2", createdAt = now, updatedAt = now)
        repo.recordTransaction(inc)
        repo.recordTransaction(exp)

        // Moving INCOME from BCA (already spent 300k) to Mandiri would drop BCA to -300k
        val attempt = runCatching { repo.editTransaction(inc.copy(accountId = accB.id)) }
        assertTrue(attempt.isFailure)
        assertEquals(accA.id, db.dao().getTransactionById(inc.id)!!.accountId)
        assertEquals(200_000L, db.dao().getAccountById(accA.id)!!.cachedBalance)
        assertEquals(0L, db.dao().getAccountById(accB.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testEditTransferChangeDestinationAfterSpendFailsAtomically() = runBlocking {
        val accA = repo.createAccount("BCA", AccountType.BANK, 1_000_000L, allowOverdraft = false)
        val accB = repo.createAccount("GoPay", AccountType.EWALLET, 0L, allowOverdraft = false)
        val accC = repo.createAccount("OVO", AccountType.EWALLET, 0L, allowOverdraft = false)
        val now = System.currentTimeMillis()

        val transfer = TransactionEntity("tx-tr-src", TransactionType.TRANSFER, TransactionStatus.POSTED, 500_000L, accountId = accA.id, destinationAccountId = accB.id, description = "Topup GoPay", dateMillis = now, postingKey = "pk-tr-mv", createdAt = now, updatedAt = now)
        val spendB = TransactionEntity("tx-exp-b", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = accB.id, description = "Jajan", dateMillis = now + 1, postingKey = "pk-exp-b", createdAt = now, updatedAt = now)
        repo.recordTransaction(transfer)
        repo.recordTransaction(spendB)

        // Changing destination B -> C would drop GoPay to -300k
        val attempt = runCatching { repo.editTransaction(transfer.copy(destinationAccountId = accC.id)) }
        assertTrue(attempt.isFailure)
        assertEquals(accB.id, db.dao().getTransactionById(transfer.id)!!.destinationAccountId)
        assertEquals(200_000L, db.dao().getAccountById(accB.id)!!.cachedBalance)
        assertEquals(0L, db.dao().getAccountById(accC.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testDeleteSpentIncomeAndIncomingTransferFailAtomicallyWhenOverdraftDisabled() = runBlocking {
        val accA = repo.createAccount("BCA", AccountType.BANK, 1_000_000L, allowOverdraft = false)
        val accB = repo.createAccount("Dana", AccountType.EWALLET, 0L, allowOverdraft = false)
        val now = System.currentTimeMillis()

        val incA = TransactionEntity("tx-del-inc", TransactionType.INCOME, TransactionStatus.POSTED, 400_000L, accountId = accA.id, description = "Masuk", dateMillis = now, postingKey = "pk-di", createdAt = now, updatedAt = now)
        val expA = TransactionEntity("tx-del-exp", TransactionType.EXPENSE, TransactionStatus.POSTED, 1_200_000L, accountId = accA.id, description = "Besar", dateMillis = now + 1, postingKey = "pk-de", createdAt = now, updatedAt = now)
        repo.recordTransaction(incA)
        repo.recordTransaction(expA) // accA balance now 200k; deleting incA would make accA = -200k

        val deleteIncAttempt = runCatching { repo.deleteTransaction(incA.id) }
        assertTrue(deleteIncAttempt.isFailure)
        assertNotNull(db.dao().getTransactionById(incA.id))
        assertEquals(200_000L, db.dao().getAccountById(accA.id)!!.cachedBalance)

        val tr = TransactionEntity("tx-del-tr", TransactionType.TRANSFER, TransactionStatus.POSTED, 200_000L, accountId = accA.id, destinationAccountId = accB.id, description = "Topup", dateMillis = now + 2, postingKey = "pk-dt", createdAt = now, updatedAt = now)
        val expB = TransactionEntity("tx-del-eb", TransactionType.EXPENSE, TransactionStatus.POSTED, 150_000L, accountId = accB.id, description = "Pakai Dana", dateMillis = now + 3, postingKey = "pk-eb", createdAt = now, updatedAt = now)
        repo.recordTransaction(tr)
        repo.recordTransaction(expB) // accB balance 50k; deleting tr would make accB = -150k

        val deleteTrAttempt = runCatching { repo.deleteTransaction(tr.id) }
        assertTrue(deleteTrAttempt.isFailure)
        assertNotNull(db.dao().getTransactionById(tr.id))
        assertEquals(50_000L, db.dao().getAccountById(accB.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testEditReversedAndVoidedTransactionsAreRejectedAtomically() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()
        val reversedTx = TransactionEntity("tx-rev", TransactionType.EXPENSE, TransactionStatus.REVERSED, 100_000L, accountId = acc.id, description = "Reversed", dateMillis = now, postingKey = "pk-rev", createdAt = now, updatedAt = now)
        val voidedTx = TransactionEntity("tx-void", TransactionType.EXPENSE, TransactionStatus.VOIDED, 100_000L, accountId = acc.id, description = "Voided", dateMillis = now, postingKey = "pk-void", createdAt = now, updatedAt = now)
        db.dao().insertTransaction(reversedTx)
        db.dao().insertTransaction(voidedTx)

        assertTrue(runCatching { repo.editTransaction(reversedTx.copy(amount = 200_000L)) }.isFailure)
        assertTrue(runCatching { repo.editTransaction(voidedTx.copy(amount = 200_000L)) }.isFailure)
        assertEquals(TransactionStatus.REVERSED, db.dao().getTransactionById("tx-rev")!!.status)
        assertEquals(TransactionStatus.VOIDED, db.dao().getTransactionById("tx-void")!!.status)
        assertEquals(1_000_000L, db.dao().getAccountById(acc.id)!!.cachedBalance)
    }

    @Test
    fun testOverdraftPermittedAccountsAllowNegativeEditAndDeleteWhilePreservingParity() = runBlocking {
        val flexA = repo.createAccount("Flex A", AccountType.BANK, 0L, allowOverdraft = true)
        val flexB = repo.createAccount("Flex B", AccountType.BANK, 0L, allowOverdraft = true)
        val flexC = repo.createAccount("Flex C", AccountType.BANK, 0L, allowOverdraft = true)
        val now = System.currentTimeMillis()

        val inc = TransactionEntity("tx-fx-inc", TransactionType.INCOME, TransactionStatus.POSTED, 500_000L, accountId = flexA.id, description = "Inc", dateMillis = now, postingKey = "pk-fi", createdAt = now, updatedAt = now)
        val exp = TransactionEntity("tx-fx-exp", TransactionType.EXPENSE, TransactionStatus.POSTED, 400_000L, accountId = flexA.id, description = "Exp", dateMillis = now + 1, postingKey = "pk-fe", createdAt = now, updatedAt = now)
        repo.recordTransaction(inc)
        repo.recordTransaction(exp)

        // 1. Shrink spent INCOME + move to Flex B
        repo.editTransaction(inc.copy(amount = 100_000L, accountId = flexB.id))
        assertEquals(-400_000L, repo.computeAccountBalanceSql(flexA.id))
        assertEquals(100_000L, repo.computeAccountBalanceSql(flexB.id))

        // 2. Delete spent INCOME from Flex B
        repo.deleteTransaction(inc.id)
        assertEquals(0L, repo.computeAccountBalanceSql(flexB.id))

        // 3. Transfer Flex B -> Flex C and spend on C, then delete transfer cleanly
        val tr = TransactionEntity("tx-fx-tr", TransactionType.TRANSFER, TransactionStatus.POSTED, 300_000L, accountId = flexB.id, destinationAccountId = flexC.id, description = "Tr", dateMillis = now + 2, postingKey = "pk-ft", createdAt = now, updatedAt = now)
        val expC = TransactionEntity("tx-fx-ec", TransactionType.EXPENSE, TransactionStatus.POSTED, 250_000L, accountId = flexC.id, description = "Exp C", dateMillis = now + 3, postingKey = "pk-fc", createdAt = now, updatedAt = now)
        repo.recordTransaction(tr)
        repo.recordTransaction(expC)
        repo.deleteTransaction(tr.id)

        assertEquals(-250_000L, db.dao().getAccountById(flexC.id)!!.cachedBalance)
        assertEquals(repo.computeAccountBalanceSql(flexC.id), db.dao().getAccountById(flexC.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    // --- P0 v3 Regression Tests: REFUND Parent Integrity & Atomic Rollback ---

    @Test
    fun testEditRefundRemovingParentTransactionIdIsRejectedAtomically() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()
        val exp = TransactionEntity("tx-exp-r1", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = acc.id, description = "Belanja", dateMillis = now, postingKey = "pk-er1", createdAt = now, updatedAt = now)
        repo.recordTransaction(exp)
        val refund = repo.recordRefund(parentTransactionId = exp.id, amount = 100_000L, accountId = acc.id, dateMillis = now + 1)

        val nullAttempt = runCatching {
            repo.editTransaction(refund.copy(parentTransactionId = null))
        }
        assertTrue(nullAttempt.isFailure)

        val blankAttempt = runCatching {
            repo.editTransaction(refund.copy(parentTransactionId = "   "))
        }
        assertTrue(blankAttempt.isFailure)

        val persistedRefund = db.dao().getTransactionById(refund.id)!!
        assertEquals(exp.id, persistedRefund.parentTransactionId)
        assertEquals(TransactionStatus.POSTED, persistedRefund.status)
        assertEquals(800_000L, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertEquals(800_000L, repo.computeAccountBalanceSql(acc.id))
        assertEquals(800_000L, FinancialEngine.computeAccountBalance(acc.id, db.dao().getAllLedgerEntries()))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testEditRefundReassigningToIncomeParentIsRejectedAtomically() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()
        val exp = TransactionEntity("tx-exp-r2", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = acc.id, description = "Belanja", dateMillis = now, postingKey = "pk-er2", createdAt = now, updatedAt = now)
        val inc = TransactionEntity("tx-inc-r2", TransactionType.INCOME, TransactionStatus.POSTED, 500_000L, accountId = acc.id, description = "Gaji", dateMillis = now + 1, postingKey = "pk-ir2", createdAt = now, updatedAt = now)
        repo.recordTransaction(exp)
        repo.recordTransaction(inc)
        val refund = repo.recordRefund(parentTransactionId = exp.id, amount = 100_000L, accountId = acc.id, dateMillis = now + 2)

        val attempt = runCatching {
            repo.editTransaction(refund.copy(parentTransactionId = inc.id))
        }
        assertTrue(attempt.isFailure)

        assertEquals(exp.id, db.dao().getTransactionById(refund.id)!!.parentTransactionId)
        assertEquals(1_300_000L, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertEquals(1_300_000L, repo.computeAccountBalanceSql(acc.id))
        assertEquals(1_300_000L, FinancialEngine.computeAccountBalance(acc.id, db.dao().getAllLedgerEntries()))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testEditRefundReassigningToTransferParentIsRejectedAtomically() = runBlocking {
        val accA = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val accB = repo.createAccount("GoPay", AccountType.EWALLET, 0L)
        val now = System.currentTimeMillis()
        val exp = TransactionEntity("tx-exp-r3", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = accA.id, description = "Belanja", dateMillis = now, postingKey = "pk-er3", createdAt = now, updatedAt = now)
        val tr = TransactionEntity("tx-tr-r3", TransactionType.TRANSFER, TransactionStatus.POSTED, 400_000L, accountId = accA.id, destinationAccountId = accB.id, description = "Topup", dateMillis = now + 1, postingKey = "pk-tr3", createdAt = now, updatedAt = now)
        repo.recordTransaction(exp)
        repo.recordTransaction(tr)
        val refund = repo.recordRefund(parentTransactionId = exp.id, amount = 100_000L, accountId = accA.id, dateMillis = now + 2)

        val attempt = runCatching {
            repo.editTransaction(refund.copy(parentTransactionId = tr.id))
        }
        assertTrue(attempt.isFailure)

        assertEquals(exp.id, db.dao().getTransactionById(refund.id)!!.parentTransactionId)
        assertEquals(400_000L, db.dao().getAccountById(accA.id)!!.cachedBalance)
        assertEquals(400_000L, db.dao().getAccountById(accB.id)!!.cachedBalance)
        assertEquals(400_000L, repo.computeAccountBalanceSql(accA.id))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testEditRefundMovingBetweenValidExpensesRecalculatesOldAndNewParentTotals() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()
        val expOld = TransactionEntity("tx-exp-old", TransactionType.EXPENSE, TransactionStatus.POSTED, 200_000L, accountId = acc.id, description = "Lama", dateMillis = now, postingKey = "pk-eold", createdAt = now, updatedAt = now)
        val expNew = TransactionEntity("tx-exp-new", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = acc.id, description = "Baru", dateMillis = now + 1, postingKey = "pk-enew", createdAt = now, updatedAt = now)
        repo.recordTransaction(expOld)
        repo.recordTransaction(expNew)

        val movedRefund = repo.recordRefund(parentTransactionId = expOld.id, amount = 200_000L, accountId = acc.id, dateMillis = now + 2)
        // Old parent is full (200k/200k); moving refund to expNew succeeds within 300k cap
        repo.editTransaction(movedRefund.copy(parentTransactionId = expNew.id))

        assertEquals(expNew.id, db.dao().getTransactionById(movedRefund.id)!!.parentTransactionId)
        assertTrue(db.dao().getActiveRefundsForParent(expOld.id).isEmpty())
        assertEquals(200_000L, db.dao().getActiveRefundsForParent(expNew.id).sumOf { it.amount })

        // Old parent now has full 200k refund room freed, while new parent only has 100k left
        assertTrue(runCatching {
            repo.recordRefund(parentTransactionId = expNew.id, amount = 150_000L, accountId = acc.id, dateMillis = now + 3)
        }.isFailure)
        val newRefundOnOldParent = repo.recordRefund(parentTransactionId = expOld.id, amount = 150_000L, accountId = acc.id, dateMillis = now + 4)
        assertEquals(150_000L, db.dao().getActiveRefundsForParent(expOld.id).sumOf { it.amount })
        assertEquals(expOld.id, newRefundOnOldParent.parentTransactionId)

        val expectedBal = 1_000_000L - 200_000L - 300_000L + 200_000L + 150_000L
        assertEquals(expectedBal, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertEquals(expectedBal, repo.computeAccountBalanceSql(acc.id))
        assertEquals(expectedBal, FinancialEngine.computeAccountBalance(acc.id, db.dao().getAllLedgerEntries()))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testEditRefundMovingToNewParentExceedingCapIsRejectedAtomically() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 2_000_000L)
        val now = System.currentTimeMillis()
        val expA = TransactionEntity("tx-exp-a", TransactionType.EXPENSE, TransactionStatus.POSTED, 500_000L, accountId = acc.id, description = "A", dateMillis = now, postingKey = "pk-ea", createdAt = now, updatedAt = now)
        val expB = TransactionEntity("tx-exp-b", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = acc.id, description = "B", dateMillis = now + 1, postingKey = "pk-eb", createdAt = now, updatedAt = now)
        repo.recordTransaction(expA)
        repo.recordTransaction(expB)

        val rA = repo.recordRefund(parentTransactionId = expA.id, amount = 250_000L, accountId = acc.id, dateMillis = now + 2)
        val rB = repo.recordRefund(parentTransactionId = expB.id, amount = 100_000L, accountId = acc.id, dateMillis = now + 3)
        // Moving rA (250k) onto expB (already has rB=100k, total=350k > 300k cap) must fail atomically
        val attempt = runCatching {
            repo.editTransaction(rA.copy(parentTransactionId = expB.id))
        }
        assertTrue(attempt.isFailure)

        assertEquals(expA.id, db.dao().getTransactionById(rA.id)!!.parentTransactionId)
        assertEquals(expB.id, db.dao().getTransactionById(rB.id)!!.parentTransactionId)
        assertEquals(250_000L, db.dao().getActiveRefundsForParent(expA.id).sumOf { it.amount })
        assertEquals(100_000L, db.dao().getActiveRefundsForParent(expB.id).sumOf { it.amount })

        val expectedBal = 2_000_000L - 500_000L - 300_000L + 250_000L + 100_000L
        assertEquals(expectedBal, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertEquals(expectedBal, repo.computeAccountBalanceSql(acc.id))
        assertEquals(expectedBal, FinancialEngine.computeAccountBalance(acc.id, db.dao().getAllLedgerEntries()))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertTrue(db.verifyDatabaseIntegrity())
    }

    @Test
    fun testCreateRefundWithNullOrInvalidParentIsRejectedAtomically() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()
        val inc = TransactionEntity("tx-inc-cr", TransactionType.INCOME, TransactionStatus.POSTED, 500_000L, accountId = acc.id, description = "Gaji", dateMillis = now, postingKey = "pk-icr", createdAt = now, updatedAt = now)
        val voidExp = TransactionEntity("tx-exp-void", TransactionType.EXPENSE, TransactionStatus.VOIDED, 300_000L, accountId = acc.id, description = "Void", dateMillis = now + 1, postingKey = "pk-ev", createdAt = now, updatedAt = now)
        repo.recordTransaction(inc)
        db.dao().insertTransaction(voidExp)

        assertTrue(runCatching {
            repo.recordRefund(parentTransactionId = null, amount = 50_000L, accountId = acc.id, dateMillis = now + 2)
        }.isFailure)
        assertTrue(runCatching {
            repo.recordRefund(parentTransactionId = inc.id, amount = 50_000L, accountId = acc.id, dateMillis = now + 2)
        }.isFailure)
        assertTrue(runCatching {
            repo.recordTransaction(
                TransactionEntity("tx-ref-orphan", TransactionType.REFUND, TransactionStatus.POSTED, 50_000L, accountId = acc.id, parentTransactionId = null, description = "Orphan", dateMillis = now + 3, postingKey = "pk-ro", createdAt = now, updatedAt = now)
            )
        }.isFailure)
        assertTrue(runCatching {
            repo.recordTransaction(
                TransactionEntity("tx-ref-voidp", TransactionType.REFUND, TransactionStatus.POSTED, 50_000L, accountId = acc.id, parentTransactionId = voidExp.id, description = "VoidP", dateMillis = now + 4, postingKey = "pk-rvp", createdAt = now, updatedAt = now)
            )
        }.isFailure)

        assertTrue(db.dao().getAllTransactions().none { it.type == TransactionType.REFUND })
        assertEquals(1_500_000L, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertEquals(1_500_000L, repo.computeAccountBalanceSql(acc.id))
        assertEquals(1_500_000L, FinancialEngine.computeAccountBalance(acc.id, db.dao().getAllLedgerEntries()))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertTrue(db.verifyDatabaseIntegrity())
    }

    @Test
    fun testConcurrentRecordRefundContentionRespectsParentCapAtomically() = runBlocking {
        // Repeat multiple rounds to expose Room/SQLite transaction race conditions deterministically
        repeat(5) { round ->
            val acc = repo.createAccount("BCA Paralel-$round", AccountType.BANK, 1_000_000L)
            val now = 1_732_800_000_000L + round * 10_000L
            val parentTx = TransactionEntity(
                id = "tx-exp-conc-$round",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.POSTED,
                amount = 500_000L,
                accountId = acc.id,
                categoryId = "cat-exp-shopping",
                description = "Belanja Paralel $round",
                dateMillis = now,
                postingKey = "pk-exp-conc-$round",
                createdAt = now,
                updatedAt = now
            )
            repo.recordTransaction(parentTx)
            // Pre-existing refund uses 200_000L -> only 300_000L refundable balance remains
            repo.recordRefund(
                parentTransactionId = parentTx.id,
                amount = 200_000L,
                accountId = acc.id,
                description = "Refund Awal $round",
                dateMillis = now + 1L
            )

            // Launch 6 concurrent 100_000L refunds (600_000L requested vs 300_000L remaining)
            val equalResults = (1..6).map { idx ->
                async(Dispatchers.IO) {
                    runCatching {
                        repo.recordRefund(
                            parentTransactionId = parentTx.id,
                            amount = 100_000L,
                            accountId = acc.id,
                            description = "Refund Paralel $round-$idx",
                            dateMillis = now + 10L + idx
                        )
                    }
                }
            }.awaitAll()

            assertEquals(3, equalResults.count { it.isSuccess })
            assertEquals(3, equalResults.count { it.isFailure })

            val activeRefunds = db.dao().getActiveRefundsForParent(parentTx.id)
            assertEquals(4, activeRefunds.size)
            assertEquals(500_000L, activeRefunds.sumOf { it.amount })
            assertTrue(activeRefunds.sumOf { it.amount } <= parentTx.amount)

            // Rejected attempts leave zero partial audit logs or orphan ledger entries
            val refundAuditCount = db.openHelper.readableDatabase.query(
                "SELECT COUNT(*) FROM audit_logs WHERE action = 'TX_REFUND' AND entityId IN (SELECT id FROM transactions WHERE parentTransactionId = ?)",
                arrayOf(parentTx.id)
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(4, refundAuditCount)

            val expectedBal = 1_000_000L
            assertEquals(expectedBal, db.dao().getAccountById(acc.id)!!.cachedBalance)
            assertEquals(expectedBal, repo.computeAccountBalanceSql(acc.id))
            assertEquals(expectedBal, FinancialEngine.computeAccountBalance(acc.id, db.dao().getAllLedgerEntries()))
        }

        // Mixed-amount concurrent contention against a tight 250_000L remaining cap
        val mixAcc = repo.createAccount("Mandiri Mix", AccountType.BANK, 2_000_000L)
        val mixNow = 1_732_900_000_000L
        val mixParent = TransactionEntity(
            id = "tx-exp-mix",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.POSTED,
            amount = 400_000L,
            accountId = mixAcc.id,
            categoryId = "cat-exp-food",
            description = "Makan Tim",
            dateMillis = mixNow,
            postingKey = "pk-exp-mix",
            createdAt = mixNow,
            updatedAt = mixNow
        )
        repo.recordTransaction(mixParent)
        repo.recordRefund(parentTransactionId = mixParent.id, amount = 150_000L, accountId = mixAcc.id, dateMillis = mixNow + 1L)

        val mixedRequests = listOf(150_000L, 150_000L, 100_000L, 100_000L)
        val mixedResults = mixedRequests.mapIndexed { idx, amt ->
            async(Dispatchers.IO) {
                runCatching {
                    repo.recordRefund(
                        parentTransactionId = mixParent.id,
                        amount = amt,
                        accountId = mixAcc.id,
                        description = "Mix Refund #$idx",
                        dateMillis = mixNow + 10L + idx
                    )
                }
            }
        }.awaitAll()

        assertTrue(mixedResults.any { it.isSuccess })
        assertTrue(mixedResults.any { it.isFailure })
        val mixRefunds = db.dao().getActiveRefundsForParent(mixParent.id)
        val totalMixRefunded = mixRefunds.sumOf { it.amount }
        assertTrue("Committed refunds ($totalMixRefunded) must not exceed parent (${mixParent.amount})", totalMixRefunded <= mixParent.amount)

        val expectedMixBal = 2_000_000L - mixParent.amount + totalMixRefunded
        assertEquals(expectedMixBal, db.dao().getAccountById(mixAcc.id)!!.cachedBalance)
        assertEquals(expectedMixBal, repo.computeAccountBalanceSql(mixAcc.id))
        assertEquals(expectedMixBal, FinancialEngine.computeAccountBalance(mixAcc.id, db.dao().getAllLedgerEntries()))

        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertTrue(db.verifyDatabaseIntegrity())
    }

    @Test
    fun testUpsertAccountPreservesTransactionsAndOpeningBalanceWithoutForeignKeyConflict() = runBlocking {
        val acc = repo.createAccount("BCA Utama", AccountType.BANK, 1_000_000L, allowOverdraft = false)
        val now = System.currentTimeMillis()
        repo.recordTransaction(
            TransactionEntity(
                id = "tx-upsert-acc",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.POSTED,
                amount = 150_000L,
                accountId = acc.id,
                categoryId = "cat-exp-food",
                description = "Makan Siang",
                dateMillis = now,
                postingKey = "pk-upsert-acc",
                createdAt = now,
                updatedAt = now
            )
        )

        val refreshed = db.dao().getAccountById(acc.id)!!
        assertEquals(850_000L, refreshed.cachedBalance)

        // @Upsert must perform UPDATE rather than SQLite INSERT OR REPLACE (DELETE + INSERT),
        // preserving child transactions and ledger rows without ForeignKey.RESTRICT violation.
        db.dao().upsertAccount(refreshed.copy(isActive = false, updatedAt = now + 100L))
        db.dao().upsertAccount(db.dao().getAccountById(acc.id)!!.copy(isArchived = true, updatedAt = now + 200L))

        val updated = db.dao().getAccountById(acc.id)!!
        assertFalse(updated.isActive)
        assertTrue(updated.isArchived)
        assertEquals(850_000L, updated.cachedBalance)
        assertNotNull(db.dao().getTransactionById("tx-upsert-acc"))
        assertEquals(850_000L, repo.computeAccountBalanceSql(acc.id))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertTrue(db.verifyDatabaseIntegrity())
    }

    @Test
    fun testUpsertSubscriptionPreservesPriceHistoryAndPaymentsInsteadOfCascadeDeleting() = runBlocking {
        val acc = repo.createAccount("Mandiri Tagihan", AccountType.BANK, 3_000_000L)
        val now = 1_732_800_000_000L
        val sub = repo.createSubscriptionBill(
            SubscriptionBillEntity(
                id = "sub-upsert-fk",
                name = "Internet Fiber",
                kind = SubscriptionKind.UTILITY,
                amount = 400_000L,
                cycle = SubscriptionCycle.MONTHLY,
                accountId = acc.id,
                nextDueMillis = now,
                createdAt = now,
                updatedAt = now
            )
        )

        // updateSubscriptionAmount inserts SubscriptionPriceHistoryEntity then calls upsertSubscription(...)
        repo.updateSubscriptionAmount(sub.id, 450_000L, "Kenaikan paket")
        // markSubscriptionPaid inserts SubscriptionPaymentEntity then calls upsertSubscription(...)
        repo.markSubscriptionPaid(sub.id, fromNotificationAction = false)
        // A second update/upsert on the subscription must also keep both child history and payment rows intact
        repo.updateSubscriptionAmount(sub.id, 475_000L, "Penyesuaian tahunan")

        val priceHistoryCount = db.openHelper.readableDatabase.query(
            "SELECT COUNT(*) FROM subscription_price_history WHERE subscriptionId = ?",
            arrayOf(sub.id)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        }
        val paymentCount = db.openHelper.readableDatabase.query(
            "SELECT COUNT(*) FROM subscription_payments WHERE subscriptionId = ?",
            arrayOf(sub.id)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        }

        assertEquals(2, priceHistoryCount)
        assertEquals(1, paymentCount)
        assertEquals(2_550_000L, db.dao().getAccountById(acc.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertTrue(db.verifyDatabaseIntegrity())
    }

    @Test
    fun testDebtSeparationRecurringIdempotencyImportRollbackAndBackupRestoreRecovery() = runBlocking {
        val now = 1_732_800_000_000L
        val bca = repo.createAccount("BCA Utama", AccountType.BANK, 2_000_000L)
        val archived = repo.createAccount("Lama", AccountType.CASH, 100_000L)
        repo.setAccountArchived(archived.id, true)

        // Archived account rejects transactions
        val archivedAttempt = runCatching {
            repo.recordTransaction(
                TransactionEntity("tx-arch", TransactionType.EXPENSE, TransactionStatus.POSTED, 10_000L, accountId = archived.id, description = "Test", dateMillis = now, postingKey = "arch1", createdAt = now, updatedAt = now)
            )
        }
        assertTrue(archivedAttempt.isFailure)

        // Debt borrow + repayment separates principal from interest
        val debt = repo.createDebt(DebtDirection.BORROWED, "Bank X", 1_000_000L, bca.id, annualInterestRateBps = 1200L, dateMillis = now)
        repo.recordDebtPayment(debt.id, principalPayment = 400_000L, interestPayment = 25_000L, dateMillis = now + 1000L)
        val updatedDebt = db.dao().getDebtById(debt.id)!!
        assertEquals(400_000L, updatedDebt.paidPrincipalAmount)
        assertEquals(25_000L, updatedDebt.interestPaidOrReceived)
        assertFalse(updatedDebt.isSettled)
        assertEquals(2_575_000L, db.dao().getAccountById(bca.id)!!.cachedBalance)

        // Recurring execution is idempotent for the same period
        val rec = repo.saveRecurringTransaction(
            RecurringTransactionEntity("rec-1", "Internet", TransactionType.EXPENSE, 200_000L, bca.id, categoryId = "cat-exp-bills", frequency = RecurrenceFrequency.MONTHLY, nextRunMillis = now - 1000L, createdAt = now - 1000L)
        )
        val firstRun = repo.processDueRecurringTransactions(now)
        val secondRun = repo.processDueRecurringTransactions(now)
        assertEquals(1, firstRun.processedCount)
        assertEquals(0, secondRun.processedCount)
        assertTrue(db.dao().getRecurringById(rec.id)!!.nextRunMillis > now)

        // Import commit exceeding overdraft rolls back atomically
        val hugeDraft = ImportedTransactionDraft(1, now, TransactionType.EXPENSE, "Terlalu Besar", 99_000_000L, "cat-exp-other", "", "sig-huge", false)
        val rollbackImport = runCatching { repo.commitImportedTransactions(listOf(hugeDraft), bca.id) }
        assertTrue(rollbackImport.isFailure)
        assertEquals(2_375_000L, db.dao().getAccountById(bca.id)!!.cachedBalance)

        // Backup export -> failed tampered restore preserves existing DB -> valid restore restores cleanly
        val exported = repo.exportBackupEnvelope("Pass123!")
        val badRestore = repo.restoreBackupEnvelope(exported.envelopeJson.replace("FINORA_BACKUP", "CORRUPT"), "Pass123!", confirmReplaceExisting = true)
        assertTrue(badRestore.isFailure)
        assertEquals(2_375_000L, db.dao().getAccountById(bca.id)!!.cachedBalance)

        val unconfirmed = repo.restoreBackupEnvelope(exported.envelopeJson, "Pass123!", confirmReplaceExisting = false)
        assertTrue(unconfirmed.isFailure)

        val okRestore = repo.restoreBackupEnvelope(exported.envelopeJson, "Pass123!", confirmReplaceExisting = true)
        assertTrue(okRestore.isSuccess)
        assertEquals(2_375_000L, db.dao().getAccountById(bca.id)!!.cachedBalance)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertTrue(db.verifyDatabaseIntegrity())
    }

    @Test
    fun testScheduledBackupWorkerLifecycleFailureRetryAndCancellation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)

        // 1. Unique work scheduling & repeated scheduling deduplication
        FinoraWorkScheduler.scheduleRecurringWorker(context)
        FinoraWorkScheduler.schedulePeriodicBackup(context, "content://com.android.externalstorage.documents/tree/primary%3AFinora")
        FinoraWorkScheduler.schedulePeriodicBackup(context, "content://com.android.externalstorage.documents/tree/primary%3AFinora")
        val backupInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(FinoraWorkScheduler.WORK_NAME_SCHEDULED_BACKUP)
            .get()
        assertEquals(1, backupInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, backupInfos[0].state)

        // 2. Constructible through standard TestListenableWorkerBuilder (no custom constructor crash)
        repo.createAccount("Mandiri", AccountType.BANK, 500_000L)
        repo.updateSettings {
            it.copy(
                scheduledBackupEnabled = true,
                scheduledBackupTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AFinora"
            )
        }

        val worker = TestListenableWorkerBuilder<ScheduledBackupWorker>(context).build().apply {
            databaseOverride = db
        }

        // 2a. Permission revoked -> Result.failure() + PERMISSION_REVOKED metadata
        val revokedSink = object : BackupDestinationSink {
            override fun hasWritePermission(treeUriString: String) = false
            override fun writeBackupBytes(treeUriString: String, fileName: String, payloadBytes: ByteArray) =
                Result.failure<Long>(SecurityException("No permission"))
        }
        assertEquals(ListenableWorker.Result.failure(), worker.executeBackup(db, revokedSink, 0))
        assertEquals("PERMISSION_REVOKED", db.dao().getAllBackupMetadata().first().status)

        // 2b. Output stream / write failure -> Result.retry() when attempt < MAX, Result.failure() at limit, metadata FAILED (NOT SUCCESS)
        val failingSink = object : BackupDestinationSink {
            override fun hasWritePermission(treeUriString: String) = true
            override fun writeBackupBytes(treeUriString: String, fileName: String, payloadBytes: ByteArray) =
                Result.failure<Long>(IOException("OutputStream unavailable"))
        }
        assertEquals(ListenableWorker.Result.retry(), worker.executeBackup(db, failingSink, 0))
        assertEquals("FAILED", db.dao().getAllBackupMetadata().first().status)
        assertEquals(ListenableWorker.Result.failure(), worker.executeBackup(db, failingSink, ScheduledBackupWorker.MAX_BACKUP_RETRY_ATTEMPTS))

        // 2c. Successful backup -> non-empty write verified -> metadata SUCCESS
        var capturedBytes = 0
        val okSink = object : BackupDestinationSink {
            override fun hasWritePermission(treeUriString: String) = true
            override fun writeBackupBytes(treeUriString: String, fileName: String, payloadBytes: ByteArray): Result<Long> {
                capturedBytes = payloadBytes.size
                return Result.success(payloadBytes.size.toLong())
            }
        }
        assertEquals(ListenableWorker.Result.success(), worker.executeBackup(db, okSink, 0))
        assertTrue(capturedBytes > 0)
        assertEquals("SUCCESS", db.dao().getAllBackupMetadata().first().status)

        // 2d. CancellationException during write propagates cleanly
        val cancelSink = object : BackupDestinationSink {
            override fun hasWritePermission(treeUriString: String) = true
            override fun writeBackupBytes(treeUriString: String, fileName: String, payloadBytes: ByteArray): Result<Long> {
                throw CancellationException("Cancelled mid-write")
            }
        }
        val cancelled = runCatching { worker.executeBackup(db, cancelSink, 0) }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)

        // 3. RecurringAndReminderWorker constructed via standard builder executes cleanly
        val recWorker = TestListenableWorkerBuilder<RecurringAndReminderWorker>(context).build().apply {
            databaseOverride = db
        }
        assertEquals(ListenableWorker.Result.success(), recWorker.doWork())
    }




    @Test
    fun testXlsxStrictRelationshipValidation() = runBlocking {
        val workbookXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <sheets><sheet name="S1" sheetId="1" r:id="rId1"/></sheets>
            </workbook>
        """.trimIndent()

        // 1. Missing rels file
        val zipNoRels = createXlsxZip(mapOf("xl/workbook.xml" to workbookXml))
        val ex1 = try { XlsxImporter.parseWorkbook(ByteArrayInputStream(zipNoRels)); null } catch (e: Exception) { e }
        assertNotNull(ex1)
        assertTrue(ex1!!.message!!.contains("relasi workbook XLSX tidak ditemukan"))

        // 2. External target
        val relsExternal = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="http://evil.com" TargetMode="External"/>
            </Relationships>
        """.trimIndent()
        val zipExternal = createXlsxZip(mapOf("xl/workbook.xml" to workbookXml, "xl/_rels/workbook.xml.rels" to relsExternal))
        val ex2 = try { XlsxImporter.parseWorkbook(ByteArrayInputStream(zipExternal)); null } catch (e: Exception) { e }
        assertNotNull(ex2)
        assertTrue(ex2!!.message!!.contains("Target lembar kerja eksternal tidak diizinkan"))

        // 3. Path Traversal
        val relsTraversal = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="../outside.xml"/>
            </Relationships>
        """.trimIndent()
        val zipTraversal = createXlsxZip(mapOf("xl/workbook.xml" to workbookXml, "xl/_rels/workbook.xml.rels" to relsTraversal))
        val ex3 = try { XlsxImporter.parseWorkbook(ByteArrayInputStream(zipTraversal)); null } catch (e: Exception) { e }
        assertNotNull(ex3)
        assertTrue(ex3!!.message!!.contains("Path traversal terdeteksi"))

        // 4. Missing ZIP entry
        val relsMissingEntry = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/missing.xml"/>
            </Relationships>
        """.trimIndent()
        val zipMissingEntry = createXlsxZip(mapOf("xl/workbook.xml" to workbookXml, "xl/_rels/workbook.xml.rels" to relsMissingEntry))
        val ex4 = try { XlsxImporter.parseWorkbook(ByteArrayInputStream(zipMissingEntry)); null } catch (e: Exception) { e }
        assertNotNull(ex4)
        assertTrue(ex4!!.message!!.contains("Berkas lembar kerja tidak ditemukan"))
    }



    private fun createXlsxZip(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (path, content) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun testXlsxResourceBoundsAndBackupEntityCompletenessWithAttachmentsAndDemoFilter() = runBlocking {

        val now = 1_732_800_000_000L
        // 1. Invalid ZIP, excessive ZIP entries, malformed XML rejected cleanly
        val badZip = ByteArrayInputStream("not-a-zip".toByteArray())
        assertTrue(runCatching { XlsxImporter.parseWorkbook(badZip) }.isFailure)

        val tooManyEntriesOut = ByteArrayOutputStream()
        ZipOutputStream(tooManyEntriesOut).use { zip ->
            repeat(XlsxImporter.MAX_ZIP_ENTRIES + 2) { i ->
                zip.putNextEntry(ZipEntry("entry_$i.txt"))
                zip.write("x".toByteArray())
                zip.closeEntry()
            }
        }
        assertTrue(runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(tooManyEntriesOut.toByteArray())) }.isFailure)

        val malformedXmlOut = ByteArrayOutputStream()
        ZipOutputStream(malformedXmlOut).use { zip ->
            zip.putNextEntry(ZipEntry("xl/workbook.xml"))
            zip.write("<workbook/>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write("<worksheet><row><unclosed>".toByteArray())
            zip.closeEntry()
        }
        assertTrue(runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(malformedXmlOut.toByteArray())) }.isFailure)

        // 2. Demo BudgetPeriod exclusion & AttachmentEntity + AuditLogEntity round-trip
        val bca = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val demoBudget = BudgetEntity("b-demo", "Demo Budget", null, BudgetPeriodType.MONTHLY, 500_000L, isDemo = true, createdAt = now, updatedAt = now)
        db.dao().upsertBudget(demoBudget)
        db.dao().upsertBudgetPeriod(BudgetPeriodEntity("bp-demo", "b-demo", "2026-11", 500_000L, 0L, now))

        val realTx = repo.recordTransaction(
            TransactionEntity("tx-att", TransactionType.EXPENSE, TransactionStatus.POSTED, 50_000L, accountId = bca.id, description = "Struk", dateMillis = now, postingKey = "att1", createdAt = now, updatedAt = now)
        )
        db.dao().insertAttachments(listOf(AttachmentEntity("att-1", realTx.id, "nota.pdf", "application/pdf", 2048L, "content://doc/1", now)))

        val exported = repo.exportBackupEnvelope("BackupPass#1")
        val restored = repo.restoreBackupEnvelope(exported.envelopeJson, "BackupPass#1", confirmReplaceExisting = true)
        assertTrue(restored.isSuccess)
        assertEquals(1, db.dao().getAllAttachments().size)
        assertEquals(0, db.dao().getAllBudgetPeriods().size)
        assertTrue(db.dao().getAllAuditLogs().any { it.action == "BACKUP_RESTORE" })
    }

    // --- Room v3 -> v4 (decision 4.1/4.3) and VOID/unvoid (decision 4.2): require an Android device/emulator ---

    @Test
    fun testMigration3To4BackfillsAnchorAndPreservesRows() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbName = "mig34-${System.nanoTime()}.db"
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE `recurring_transactions` (`id` TEXT NOT NULL, `nextRunMillis` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `amount` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE TABLE `subscriptions` (`id` TEXT NOT NULL, `nextDueMillis` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `amount` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE TABLE `app_settings` (`id` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("INSERT INTO `app_settings` VALUES ('singleton', 3)")
                        // legacy v3 rows (arbitrary epoch values); exact fallback rule is verified in AnchorVoidSnoozeTest + sqlite harness
                        db.execSQL("INSERT INTO `recurring_transactions` VALUES ('r1', 1804050000000, 1801630800000, 1000)")
                        db.execSQL("INSERT INTO `subscriptions` VALUES ('s1', 1804050000000, 1801630800000, 2000)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        val d = helper.writableDatabase
        FinoraDatabase.MIGRATION_3_4.migrate(d)
        d.query("SELECT `anchorDay`, `amount` FROM `recurring_transactions` WHERE `id` = 'r1'").use {
            assertTrue(it.moveToFirst()); assertTrue(it.getInt(0) in 1..31); assertEquals(1000L, it.getLong(1))
        }
        d.query("SELECT `anchorDay`, `snoozedUntilMillis`, `amount` FROM `subscriptions` WHERE `id` = 's1'").use {
            assertTrue(it.moveToFirst()); assertTrue(it.getInt(0) in 1..31); assertTrue(it.isNull(1)); assertEquals(2000L, it.getLong(2))
        }
        d.query("SELECT `schemaVersion` FROM `app_settings`").use { assertTrue(it.moveToFirst()); assertEquals(4, it.getInt(0)) }
        helper.close(); ctx.deleteDatabase(dbName)
    }

    @Test
    fun testVoidThenUnvoidRestoresBalanceAndRefundsAndRejectsRefundOnVoidedParent() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()
        val exp = TransactionEntity("tx-v1", TransactionType.EXPENSE, TransactionStatus.POSTED, 300_000L, accountId = acc.id, description = "Belanja", dateMillis = now, postingKey = "pk-v1", createdAt = now, updatedAt = now)
        repo.recordTransaction(exp)
        val refund = repo.recordRefund(parentTransactionId = exp.id, amount = 100_000L, accountId = acc.id)
        assertEquals(800_000L, repo.computeAccountBalanceSql(acc.id))

        repo.voidTransaction(exp.id, "uji")
        assertEquals(1_000_000L, repo.computeAccountBalanceSql(acc.id))
        assertEquals(TransactionStatus.VOIDED, db.dao().getTransactionById(refund.id)!!.status)
        assertTrue(runCatching { repo.recordRefund(parentTransactionId = exp.id, amount = 10_000L, accountId = acc.id) }.isFailure)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)

        repo.unvoidTransaction(exp.id)
        assertEquals(800_000L, repo.computeAccountBalanceSql(acc.id))
        assertNotEquals(TransactionStatus.VOIDED, db.dao().getTransactionById(refund.id)!!.status)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testVoidDebtPaymentReversesPaidPrincipalAtomicallyAndUnvoidRestores() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val debt = repo.createDebt(DebtDirection.BORROWED, "Budi", 500_000L, acc.id)
        val dp = repo.recordDebtPayment(debt.id, principalPayment = 200_000L, interestPayment = 10_000L, accountId = acc.id)
        assertEquals(200_000L, db.dao().getDebtById(debt.id)!!.paidPrincipalAmount)

        repo.voidTransaction(dp.principalTransactionId!!, "uji")
        assertEquals(0L, db.dao().getDebtById(debt.id)!!.paidPrincipalAmount)
        assertEquals(10_000L, db.dao().getDebtById(debt.id)!!.interestPaidOrReceived)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        assertTrue(runCatching { repo.voidTransaction(dp.principalTransactionId!!, "dua kali") }.isFailure) // no double reversal
        assertEquals(0L, db.dao().getDebtById(debt.id)!!.paidPrincipalAmount)

        repo.unvoidTransaction(dp.principalTransactionId!!)
        assertEquals(200_000L, db.dao().getDebtById(debt.id)!!.paidPrincipalAmount)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    @Test
    fun testVoidSavingsContributionReversesGoalAndRejectsWhenWithdrawnLater() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()
        val goal = repo.saveSavingsGoal(com.finora.finance.data.local.SavingsGoalEntity("g-v", "Liburan", "Umum", 500_000L, 0L, createdAt = now, updatedAt = now))
        val c1 = repo.contributeToSavingsGoal(goal.id, 300_000L, acc.id)
        assertEquals(300_000L, db.dao().getSavingsGoalById(goal.id)!!.currentAmount)
        repo.voidTransaction(c1.id)
        assertEquals(0L, db.dao().getSavingsGoalById(goal.id)!!.currentAmount)
        repo.unvoidTransaction(c1.id)
        assertEquals(300_000L, db.dao().getSavingsGoalById(goal.id)!!.currentAmount)

        repo.contributeToSavingsGoal(goal.id, 200_000L, acc.id, isWithdrawal = true)
        // voiding the deposit now would make the goal negative -> rejected, nothing changed
        assertTrue(runCatching { repo.voidTransaction(c1.id) }.isFailure)
        assertEquals(100_000L, db.dao().getSavingsGoalById(goal.id)!!.currentAmount)
        assertNotEquals(TransactionStatus.VOIDED, db.dao().getTransactionById(c1.id)!!.status)
    }

    @Test
    fun testVoidBillPaymentRestoresOriginalCycleAndAllowsRepayment() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val due = 1_800_000_000_000L
        val sub = repo.createSubscriptionBill(
            SubscriptionBillEntity("sub-v", "Musik", SubscriptionKind.SUBSCRIPTION, 50_000L, SubscriptionCycle.MONTHLY, accountId = acc.id,
                nextDueMillis = due, createdAt = due, updatedAt = due)
        )
        val originalKey = com.finora.finance.domain.engine.PlanningEngine.computeSubscriptionCycleKey(due, SubscriptionCycle.MONTHLY)
        val paid = repo.markSubscriptionPaid(subscriptionId = sub.id)
        assertEquals(originalKey, db.dao().getSubscriptionById(sub.id)!!.lastPaidCycleKey)

        repo.voidTransaction(paid.id)
        val reverted = db.dao().getSubscriptionById(sub.id)!!
        assertEquals(sub.nextDueMillis, reverted.nextDueMillis)
        assertNull(reverted.lastPaidCycleKey)
        assertEquals(1_000_000L, repo.computeAccountBalanceSql(acc.id))

        val repaid = repo.markSubscriptionPaid(subscriptionId = sub.id) // same cycle can be paid again after void
        assertEquals(originalKey, db.dao().getSubscriptionById(sub.id)!!.lastPaidCycleKey)
        assertNotEquals(paid.id, repaid.id)
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
    }

    // ---- Cancel Debt (option 2) ----
    private suspend fun outstandingActive(): Long = db.dao().getAllDebts()
        .filter { !it.isSettled }.sumOf { (it.principalAmount - it.paidPrincipalAmount).coerceAtLeast(0L) }

    @Test
    fun testCancelDebtWithoutPaymentsVoidsOriginationKeepsHistoryAndIsIdempotent() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val other = repo.createAccount("Dompet", AccountType.CASH, 77_000L)
        val debt = repo.createDebt(DebtDirection.BORROWED, "Budi", 500_000L, acc.id)
        assertEquals(1_500_000L, repo.computeAccountBalanceSql(acc.id))
        val txCountBefore = db.dao().getAllTransactions().size

        repo.cancelDebt(debt.id, "salah catat")

        assertEquals(1_000_000L, repo.computeAccountBalanceSql(acc.id))
        assertEquals(77_000L, repo.computeAccountBalanceSql(other.id))               // unrelated account untouched
        assertEquals(txCountBefore, db.dao().getAllTransactions().size)               // nothing physically deleted
        val init = db.dao().getTransactionsForDebt(debt.id).single()
        assertEquals(TransactionStatus.VOIDED, init.status)
        val d = db.dao().getDebtById(debt.id)!!
        assertTrue(com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(d))
        assertEquals(0L, outstandingActive())
        assertTrue(db.dao().getAllAuditLogs().any { it.action == "DEBT_CANCEL" && it.entityId == debt.id && it.summary.contains("500000") })
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)

        assertTrue(runCatching { repo.cancelDebt(debt.id) }.isFailure)                 // repeat: rejected, no extra effect
        assertEquals(1_000_000L, repo.computeAccountBalanceSql(acc.id))
        assertEquals(1, db.dao().getAllAuditLogs().count { it.action == "DEBT_CANCEL" })
        assertTrue(runCatching { repo.unvoidTransaction(init.id) }.isFailure)          // cancelled origination cannot be resurrected
        assertTrue(runCatching { repo.voidTransaction(init.id) }.isFailure)
    }

    @Test
    fun testCancelDebtRejectedWhenAnyPaymentExists() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val one = repo.createDebt(DebtDirection.BORROWED, "Satu", 500_000L, acc.id)
        repo.recordDebtPayment(one.id, principalPayment = 100_000L, interestPayment = 0L, accountId = acc.id)
        val many = repo.createDebt(DebtDirection.BORROWED, "Banyak", 400_000L, acc.id)
        repo.recordDebtPayment(many.id, principalPayment = 50_000L, interestPayment = 0L, accountId = acc.id)
        repo.recordDebtPayment(many.id, principalPayment = 10_000L, interestPayment = 5_000L, accountId = acc.id)
        val before = repo.computeAccountBalanceSql(acc.id)
        for (id in listOf(one.id, many.id)) {
            val err = runCatching { repo.cancelDebt(id) }.exceptionOrNull()
            assertNotNull(err)
            assertTrue(err!!.message!!.contains("riwayat pembayaran"))
            assertFalse(com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(db.dao().getDebtById(id)!!))
        }
        assertEquals(before, repo.computeAccountBalanceSql(acc.id))
        assertTrue(db.dao().getAllTransactions().none { it.status == TransactionStatus.VOIDED })
    }

    @Test
    fun testCancelDebtIsAtomicWhenVoidWouldOverdrawAccount() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 0L)
        val debt = repo.createDebt(DebtDirection.BORROWED, "Budi", 500_000L, acc.id)     // +500k
        val now = System.currentTimeMillis()
        repo.recordTransaction(TransactionEntity("tx-spend", TransactionType.EXPENSE, TransactionStatus.POSTED, 400_000L, accountId = acc.id,
            description = "Belanja", dateMillis = now, postingKey = "spend-1", createdAt = now, updatedAt = now))
        val auditBefore = db.dao().getAllAuditLogs().size
        assertTrue(runCatching { repo.cancelDebt(debt.id) }.isFailure)                    // would leave -400k -> guard rejects
        assertEquals(100_000L, repo.computeAccountBalanceSql(acc.id))
        val d = db.dao().getDebtById(debt.id)!!
        assertFalse(com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(d))
        assertEquals(0L, d.paidPrincipalAmount)
        assertEquals(500_000L, d.principalAmount)
        assertEquals(TransactionStatus.POSTED, db.dao().getTransactionsForDebt(debt.id).single().status)
        assertEquals(auditBefore, db.dao().getAllAuditLogs().size)                        // nothing partially written
    }

    @Test
    fun testBackupRestorePreservesCancelledDebtAndVoidedLinkedTransactions() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val cancelled = repo.createDebt(DebtDirection.BORROWED, "Batal", 300_000L, acc.id)
        repo.cancelDebt(cancelled.id, "uji")
        val debt = repo.createDebt(DebtDirection.BORROWED, "Budi", 500_000L, acc.id)
        val dp = repo.recordDebtPayment(debt.id, principalPayment = 200_000L, interestPayment = 0L, accountId = acc.id)
        repo.voidTransaction(dp.principalTransactionId!!, "uji")
        val balance = repo.computeAccountBalanceSql(acc.id)
        val ledgerBefore = db.dao().getAllLedgerEntries().map { Triple(it.transactionId, it.isReversed, it.reversedByTxId) }.sortedBy { it.first + it.second }
        val auditBefore = db.dao().getAllAuditLogs().map { it.action }.toSet()

        val exported = repo.exportBackupEnvelope("BackupPass#1")
        val restored = repo.restoreBackupEnvelope(exported.envelopeJson, "BackupPass#1", confirmReplaceExisting = true)
        assertTrue(restored.isSuccess)

        assertEquals(balance, repo.computeAccountBalanceSql(acc.id))
        assertTrue(com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(db.dao().getDebtById(cancelled.id)!!))
        assertEquals(0L, db.dao().getDebtById(debt.id)!!.paidPrincipalAmount)
        assertEquals(TransactionStatus.VOIDED, db.dao().getTransactionById(dp.principalTransactionId!!)!!.status)
        assertEquals(ledgerBefore, db.dao().getAllLedgerEntries().map { Triple(it.transactionId, it.isReversed, it.reversedByTxId) }.sortedBy { it.first + it.second })
        assertTrue(db.dao().getAllAuditLogs().map { it.action }.containsAll(auditBefore.filter { it == "TX_VOID" || it == "DEBT_CANCEL" }))
        assertTrue(repo.runIntegrityAndReconciliation().isHealthy)

        // no second reversal after restore; unvoid restores exactly once
        assertTrue(runCatching { repo.voidTransaction(dp.principalTransactionId!!) }.isFailure)
        assertEquals(0L, db.dao().getDebtById(debt.id)!!.paidPrincipalAmount)
        repo.unvoidTransaction(dp.principalTransactionId!!)
        assertEquals(200_000L, db.dao().getDebtById(debt.id)!!.paidPrincipalAmount)
        assertEquals(balance - 200_000L, repo.computeAccountBalanceSql(acc.id))
        assertTrue(runCatching { repo.unvoidTransaction(dp.principalTransactionId!!) }.isFailure)
    }

    @Test
    fun testRepeatedBackupRestoreIsIdempotentForVoidedAndCancelledData() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val cancelled = repo.createDebt(DebtDirection.LENT, "Batal", 300_000L, acc.id)
        repo.cancelDebt(cancelled.id)
        val debt = repo.createDebt(DebtDirection.BORROWED, "Budi", 500_000L, acc.id)
        val dp = repo.recordDebtPayment(debt.id, principalPayment = 100_000L, interestPayment = 0L, accountId = acc.id)
        repo.voidTransaction(dp.principalTransactionId!!)
        suspend fun snapshot() = Triple(
            repo.computeAccountBalanceSql(acc.id),
            db.dao().getAllTransactions().map { it.id to it.status }.sortedBy { it.first },
            db.dao().getAllDebts().map { Triple(it.id, it.paidPrincipalAmount, it.isSettled) }.sortedBy { it.first }
        )
        val first = snapshot()
        repeat(3) {
            val exported = repo.exportBackupEnvelope("BackupPass#1")
            assertTrue(repo.restoreBackupEnvelope(exported.envelopeJson, "BackupPass#1", confirmReplaceExisting = true).isSuccess)
            assertEquals(first, snapshot())
            assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        }
        assertEquals(1, db.dao().getTransactionsForDebt(debt.id).count { it.status == TransactionStatus.VOIDED })
        assertEquals(1, db.dao().getTransactionsForDebt(cancelled.id).size)       // no duplicate origination/reversal
    }

    @Test
    fun testUserNotesCannotSpoofCancelledStateAndCancelledDebtCannotBeEdited() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        assertTrue(runCatching { repo.createDebt(DebtDirection.BORROWED, "Spoof", 100_000L, acc.id, notes = "[DIBATALKAN] palsu") }.isFailure)
        val d = repo.createDebt(DebtDirection.LENT, "Batal", 200_000L, acc.id)
        assertTrue(runCatching { repo.updateDebtPlanMetadata(d.id, 0L, null, 1, null, "[DIBATALKAN] palsu") }.isFailure)
        repo.cancelDebt(d.id)
        assertTrue(runCatching { repo.updateDebtPlanMetadata(d.id, 0L, null, 1, null, "ubah") }.isFailure)
        val after = db.dao().getDebtById(d.id)!!
        assertTrue(com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(after))
    }

    private suspend fun forgedRestore(from: String, to: String): Result<*> {
        val exported = repo.exportBackupEnvelope(null)
        val payload = com.finora.finance.security.BackupCryptoManager.validateAndDecrypt(exported.envelopeJson, null).getOrThrow()
        val forged = payload.replace("\"notes\":\"$from\"", "\"notes\":\"$to\"")
        assertTrue("forgery must change the payload", forged != payload)
        return repo.restoreBackupEnvelope(com.finora.finance.security.BackupCryptoManager.createEnvelope(forged, null), null, confirmReplaceExisting = true)
    }

    @Test
    fun testRestoreRejectsForgedCancelMarkerOnSettledDebtAtomically() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val debt = repo.createDebt(DebtDirection.BORROWED, "Budi", 500_000L, acc.id, notes = "catatan-asli")
        repo.recordDebtPayment(debt.id, principalPayment = 500_000L, interestPayment = 0L, accountId = acc.id)
        val before = Triple(repo.computeAccountBalanceSql(acc.id), db.dao().getAllTransactions().map { it.id to it.status }.sortedBy { it.first }, db.dao().getAllDebts())
        assertTrue(forgedRestore("catatan-asli", "[DIBATALKAN] palsu").isFailure)
        // restore is atomic: nothing changed, the ordinary paid debt is still "Lunas", not cancelled
        assertEquals(before, Triple(repo.computeAccountBalanceSql(acc.id), db.dao().getAllTransactions().map { it.id to it.status }.sortedBy { it.first }, db.dao().getAllDebts()))
        val after = db.dao().getDebtById(debt.id)!!
        assertTrue(after.isSettled)
        assertTrue(!com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(after))
    }

    @Test
    fun testRestoreRejectsMarkerOnActiveDebtAndKeepsLegitCancelledMarkerAcrossRepeatedRestore() = runBlocking {
        val acc = repo.createAccount("BCA", AccountType.BANK, 1_000_000L)
        val active = repo.createDebt(DebtDirection.LENT, "Aktif", 100_000L, acc.id, notes = "aktif-asli")
        val cancelled = repo.createDebt(DebtDirection.LENT, "Batal", 300_000L, acc.id)
        repo.cancelDebt(cancelled.id, "salah catat")
        assertTrue(forgedRestore("aktif-asli", "[DIBATALKAN] aktif").isFailure)
        assertEquals("aktif-asli", db.dao().getDebtById(active.id)!!.notes)
        val notesBefore = db.dao().getDebtById(cancelled.id)!!.notes
        val balance = repo.computeAccountBalanceSql(acc.id)
        repeat(2) {
            val exported = repo.exportBackupEnvelope("BackupPass#1")
            assertTrue(repo.restoreBackupEnvelope(exported.envelopeJson, "BackupPass#1", confirmReplaceExisting = true).isSuccess)
            val restored = db.dao().getDebtById(cancelled.id)!!
            assertEquals(notesBefore, restored.notes)
            assertTrue(com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(restored))
            assertEquals(balance, repo.computeAccountBalanceSql(acc.id))
            assertEquals(1, db.dao().getTransactionsForDebt(cancelled.id).count { it.status == TransactionStatus.VOIDED })
            assertTrue(repo.runIntegrityAndReconciliation().isHealthy)
        }
    }
}
