package com.finora.finance

import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class RecurrenceForecastBoundaryTest {
    private val jkt = ZoneId.of("Asia/Jakarta")
    private fun ms(y: Int, m: Int, d: Int, h: Int = 9) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, jkt).toInstant().toEpochMilli()
    private fun day(x: Long) = Instant.ofEpochMilli(x).atZone(jkt).toLocalDate().toString()
    private fun rec(id: String, type: TransactionType, amount: Long, freq: RecurrenceFrequency, next: Long, created: Long, last: String? = null, custom: Int? = null) =
        RecurringTransactionEntity(id, id, type, amount, "a", destinationAccountId = if (type == TransactionType.TRANSFER) "b" else null,
            frequency = freq, customIntervalDays = custom, nextRunMillis = next, lastRunPeriodKey = last, createdAt = created)

    @Test fun monthEndAnchor31ClampsToFebThenReturnsTo31() {
        var c = ms(2027, 1, 31); val seen = mutableListOf<String>()
        repeat(4) { c = PlanningEngine.computeNextRecurringMillis(c, RecurrenceFrequency.MONTHLY, null, 31); seen += day(c) }
        assertEquals(listOf("2027-02-28", "2027-03-31", "2027-04-30", "2027-05-31"), seen)
    }

    @Test fun leapYearYearlyAndQuarterlyBoundaries() {
        assertEquals("2028-02-29", day(PlanningEngine.computeNextRecurringMillis(ms(2027, 2, 28), RecurrenceFrequency.YEARLY, null, 29)))
        assertEquals("2029-02-28", day(PlanningEngine.computeNextRecurringMillis(ms(2028, 2, 29), RecurrenceFrequency.YEARLY, null, 29)))
        assertEquals("2027-05-31", day(PlanningEngine.computeNextRecurringMillis(ms(2027, 2, 28), RecurrenceFrequency.QUARTERLY, null, 31)))
        assertEquals("2027-01-02", day(PlanningEngine.computeNextRecurringMillis(ms(2026, 12, 31), RecurrenceFrequency.CUSTOM, 2, null)))
    }

    @Test fun jakartaDayBoundaryIsRespected() {
        // 23:30 Jakarta on the 31st must stay on the 31st locally (UTC date is still the 31st, 16:30Z).
        val late = ms(2027, 1, 31, 23)
        assertEquals("2027-02-28", day(PlanningEngine.computeNextRecurringMillis(late, RecurrenceFrequency.MONTHLY, null, 31)))
    }

    @Test fun forecastProjectsEveryOccurrenceAndExcludesTransfers() {
        val now = ms(2027, 1, 1)
        val acc = AccountEntity("a", "A", AccountType.BANK, 0L, 0L, createdAt = now, updatedAt = now)
        val open = TransactionEntity("op", TransactionType.OPENING_BALANCE, TransactionStatus.POSTED, 1_000_000L, accountId = "a", description = "x", dateMillis = now - 1, postingKey = "op", createdAt = now, updatedAt = now)
        val recs = listOf(
            rec("in", TransactionType.INCOME, 100_000L, RecurrenceFrequency.WEEKLY, now + 86_400_000L, now),
            rec("out", TransactionType.EXPENSE, 10_000L, RecurrenceFrequency.DAILY, now + 86_400_000L, now),
            rec("tr", TransactionType.TRANSFER, 999_000L, RecurrenceFrequency.WEEKLY, now + 86_400_000L, now)
        )
        val f = PlanningEngine.computeCashFlowForecast(listOf(acc), listOf(open), FinancialEngine.buildLedgerEntries(open), emptyList(), recs, emptyList(), 30, false, 0L, now)
        assertEquals(5 * 100_000L, f.totalProjectedInflow)   // days 1,8,15,22,29
        assertEquals(30 * 10_000L, f.totalProjectedOutflow)  // every day in horizon
    }

    @Test fun forecastSkipsRunAlreadyExecutedAndNeverDuplicates() {
        val now = ms(2027, 3, 1)
        val r = rec("m", TransactionType.EXPENSE, 50_000L, RecurrenceFrequency.MONTHLY, ms(2027, 3, 5), ms(2027, 1, 5), last = "2027-03")
        val runs = PlanningEngine.recurringOccurrencesBetween(r, now, ms(2027, 6, 30))
        assertEquals(listOf("2027-04-05", "2027-05-05", "2027-06-05"), runs.map(::day))
        assertEquals(runs.size, runs.toSet().size)
    }

    @Test fun calendarListsEveryRecurringRunInWindowWithUniqueIds() {
        val start = ms(2027, 1, 1); val end = ms(2027, 1, 31, 23)
        val r = rec("w", TransactionType.INCOME, 1L, RecurrenceFrequency.WEEKLY, ms(2027, 1, 3), start)
        val ev = PlanningEngine.buildFinancialCalendarEvents(emptyList(), emptyList(), listOf(r), emptyList(), emptyList(), emptyList(), start, end)
        assertEquals(5, ev.size)
        assertEquals(5, ev.map { it.id }.toSet().size)
    }
}
