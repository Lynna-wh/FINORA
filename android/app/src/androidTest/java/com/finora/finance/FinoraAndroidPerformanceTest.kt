package com.finora.finance

import android.content.Context
import android.os.Debug
import android.util.Log
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.FinoraDatabase
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.AccountType
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FinoraAndroidPerformanceTest {
    private lateinit var context: Context
    private val dbName = "finora_android_perf_benchmark.db"

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun teardown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun benchmarkRoomQueriesAndFinancialEnginesAt1k10kAnd50k() = runBlocking {
        val db = Room.databaseBuilder(context, FinoraDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        try {
            val now = 1_732_800_000_000L
            for (n in listOf(1_000, 10_000, 50_000)) {
                db.clearAllTables()
                val acc = AccountEntity("bca", "BCA", AccountType.BANK, 1_000_000_000L, 1_000_000_000L, createdAt = now, updatedAt = now)
                db.dao().upsertAccount(acc)

                val txs = (0 until n).map { i ->
                    TransactionEntity(
                        id = "perf-$n-$i",
                        type = if (i % 10 == 0) TransactionType.INCOME else TransactionType.EXPENSE,
                        status = TransactionStatus.POSTED,
                        amount = 20_000L + (i % 500),
                        accountId = acc.id,
                        categoryId = "cat-exp-food",
                        description = "Perf #$i",
                        dateMillis = now - i * 60_000L,
                        postingKey = "perf:$n:$i",
                        createdAt = now,
                        updatedAt = now
                    )
                }
                val entries = txs.flatMap { FinancialEngine.buildLedgerEntries(it) }

                val t0 = System.nanoTime()
                db.withTransaction {
                    txs.forEach { db.dao().insertTransaction(it) }
                    entries.chunked(500).forEach { db.dao().insertLedgerEntries(it) }
                }
                val insertMs = (System.nanoTime() - t0) / 1_000_000L

                val t1 = System.nanoTime()
                val loadedTxs = db.dao().getAllTransactions()
                val loadedEntries = db.dao().getAllLedgerEntries()
                val summary = FinancialEngine.computePeriodSummary(loadedTxs, 0L, now + 1000L)
                val pos = FinancialEngine.computeFinancialPosition(listOf(acc), emptyList(), loadedEntries)
                val forecast = PlanningEngine.computeCashFlowForecast(
                    listOf(acc), loadedTxs, loadedEntries, emptyList(), emptyList(), emptyList(),
                    horizonDays = 30, includeEstimatedVariable = true, lowBalanceThreshold = 500_000L, nowMillis = now
                )
                val computeMs = (System.nanoTime() - t1) / 1_000_000L
                val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)

                Log.i(
                    "FINORA_PERF",
                    "N=$n insertMs=$insertMs queryAndComputeMs=$computeMs nativeHeapMB=${"%.2f".format(nativeMb)}"
                )

                assertEquals(n, summary.transactionCount)
                assertEquals(pos.totalAssets, pos.netWorth)
                assertEquals(30, forecast.points.size)
                assertTrue("Compute $computeMs ms too slow for N=$n", computeMs < 20_000L)
            }
        } finally {
            db.close()
        }
    }
}
