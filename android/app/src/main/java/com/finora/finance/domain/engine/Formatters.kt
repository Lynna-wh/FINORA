package com.finora.finance.domain.engine

import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

object Formatters {
    val JAKARTA_ZONE: ZoneId = ZoneId.of("Asia/Jakarta")
    private val ID_LOCALE = Locale("id", "ID")

    fun formatIdr(amount: Long, hideAmounts: Boolean = false, showPlus: Boolean = false): String {
        if (hideAmounts) return "Rp••••••"
        val nf = NumberFormat.getIntegerInstance(ID_LOCALE)
        val formatted = nf.format(abs(amount))
        return when {
            amount < 0L -> "-Rp$formatted"
            showPlus && amount > 0L -> "+Rp$formatted"
            else -> "Rp$formatted"
        }
    }

    fun parseRupiahInput(raw: String): Long? {
        val trimmed = raw.trim()
        val negative = trimmed.startsWith("-")
        val withoutSign = if (negative) trimmed.substring(1).trim() else trimmed
        val cleaned = withoutSign
            .removePrefix("Rp")
            .removePrefix("rp")
            .replace(".", "")
            .replace(Regex(",\\d+$"), "")
            .replace(Regex("\\s+"), "")
        val parsed = cleaned.toLongOrNull() ?: return null
        if (parsed < 0L) return null
        return if (negative) -parsed else parsed
    }

    fun formatDateId(millis: Long, pattern: String = "dd MMM yyyy"): String {
        val formatter = DateTimeFormatter.ofPattern(pattern, ID_LOCALE).withZone(JAKARTA_ZONE)
        return formatter.format(Instant.ofEpochMilli(millis))
    }
}
