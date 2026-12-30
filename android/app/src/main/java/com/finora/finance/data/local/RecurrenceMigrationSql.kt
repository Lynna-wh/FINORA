package com.finora.finance.data.local

/**
 * Pure SQL builders for Room migration 3 -> 4 (no Room/Android dependency so they are unit-testable).
 * The rule mirrors PlanningEngine.legacyAnchorDay exactly (Asia/Jakarta = UTC+7 = 25200 s).
 */
object RecurrenceMigrationSql {
    private const val JAKARTA_OFFSET_SECONDS = 25200
    private const val SECONDS_PER_DAY = 86400

    fun anchorBackfillSql(table: String, nextColumn: String): String {
        fun day(col: String) = "CAST(strftime('%d', ($col / 1000) + $JAKARTA_OFFSET_SECONDS, 'unixepoch') AS INTEGER)"
        val lastDay = "strftime('%d', ($nextColumn / 1000) + $JAKARTA_OFFSET_SECONDS + $SECONDS_PER_DAY, 'unixepoch') = '01'"
        return "UPDATE `$table` SET `anchorDay` = CASE WHEN ($lastDay) AND ${day("createdAt")} > ${day(nextColumn)} " +
            "THEN ${day("createdAt")} ELSE ${day(nextColumn)} END WHERE `anchorDay` = 0"
    }
}
