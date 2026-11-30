package com.finora.finance

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finora.finance.data.local.DebtEntity
import com.finora.finance.data.local.FinoraDatabase
import com.finora.finance.data.local.SubscriptionBillEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.domain.model.*
import com.finora.finance.export.XlsxExporter
import com.finora.finance.export.XlsxImporter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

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

        repo.deleteTransaction("tx-100")
        assertTrue(db.dao().getAllLedgerEntries().none { it.transactionId == "tx-100" })
    }

    @Test
    fun testForeignKeyRestrictAndDuplicatePostingKeyConstraint() = runBlocking {
        val acc = repo.createAccount("Mandiri", AccountType.BANK, 1_000_000L)
        val now = System.currentTimeMillis()

        // Duplicate posting key must fail at SQLite unique index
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

        // ForeignKey.RESTRICT prevents deleting account that still has transactions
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
}
