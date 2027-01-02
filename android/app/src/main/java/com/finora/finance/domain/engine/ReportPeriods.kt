package com.finora.finance.domain.engine

import java.time.Instant
import java.time.ZonedDateTime

enum class ReportPeriodKey(val label: String) {
    THIS_MONTH("Bulan Ini"),
    LAST_MONTH("Bulan Lalu"),
    LAST_3_MONTHS("3 Bulan Terakhir"),
    THIS_YEAR("Tahun Ini")
}

/** Inclusive [startMillis]..[endMillis] range, in Asia/Jakarta calendar terms. */
data class ReportPeriodRange(
    val key: ReportPeriodKey,
    val startMillis: Long,
    val endMillis: Long
) {
    val label: String get() = key.label
    fun contains(dateMillis: Long): Boolean = dateMillis in startMillis..endMillis
}

/**
 * Report period selector ranges (M09). Same convention as the dashboard month summary:
 * open periods end at "now"; LAST_MONTH is the complete previous calendar month.
 */
object ReportPeriods {
    fun resolve(key: ReportPeriodKey, nowMillis: Long): ReportPeriodRange {
        val now: ZonedDateTime = Instant.ofEpochMilli(nowMillis).atZone(Formatters.JAKARTA_ZONE)
        val monthStart = now.withDayOfMonth(1).toLocalDate().atStartOfDay(Formatters.JAKARTA_ZONE)
        return when (key) {
            ReportPeriodKey.THIS_MONTH ->
                ReportPeriodRange(key, monthStart.toInstant().toEpochMilli(), nowMillis)
            ReportPeriodKey.LAST_MONTH ->
                ReportPeriodRange(
                    key,
                    monthStart.minusMonths(1).toInstant().toEpochMilli(),
                    monthStart.toInstant().toEpochMilli() - 1L
                )
            ReportPeriodKey.LAST_3_MONTHS ->
                ReportPeriodRange(key, monthStart.minusMonths(2).toInstant().toEpochMilli(), nowMillis)
            ReportPeriodKey.THIS_YEAR ->
                ReportPeriodRange(
                    key,
                    now.toLocalDate().withDayOfYear(1).atStartOfDay(Formatters.JAKARTA_ZONE).toInstant().toEpochMilli(),
                    nowMillis
                )
        }
    }
}
