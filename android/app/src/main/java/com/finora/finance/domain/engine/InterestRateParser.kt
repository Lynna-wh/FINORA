package com.finora.finance.domain.engine

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Exact APR percentage -> integer basis points conversion (10_000 bps = 100%).
 * Never uses Double/Float. Accepts Indonesian comma or period decimal separators.
 * Maximum supported rate is 100% (10_000 bps) and at most 2 decimal places (1 bps precision).
 */
object InterestRateParser {
    const val MAX_BPS: Long = 10_000L

    sealed interface Result {
        data class Valid(val bps: Long) : Result
        data class Invalid(val reason: String) : Result
    }

    fun parsePercentToBps(raw: String): Result {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.Invalid("Bunga tahunan wajib diisi (gunakan 0 untuk tanpa bunga).")
        if (trimmed.startsWith("-")) return Result.Invalid("Bunga tidak boleh negatif.")
        if (trimmed.count { it == '.' || it == ',' } > 1) {
            return Result.Invalid("Format bunga tidak valid: gunakan satu pemisah desimal.")
        }
        val normalized = trimmed.replace(',', '.')
        if (!normalized.all { it.isDigit() || it == '.' }) {
            return Result.Invalid("Format bunga tidak valid: hanya angka dan satu pemisah desimal.")
        }
        if (normalized.startsWith('.') || normalized.endsWith('.')) {
            return Result.Invalid("Format bunga tidak valid: lengkapi angka desimal.")
        }
        val decimals = normalized.substringAfter('.', "")
        if (decimals.length > 2) {
            return Result.Invalid("Maksimal 2 desimal (presisi basis poin), contoh 12.5 atau 12.25.")
        }
        val decimal = normalized.toBigDecimalOrNull()
            ?: return Result.Invalid("Format bunga tidak valid.")
        if (decimal < BigDecimal.ZERO) return Result.Invalid("Bunga tidak boleh negatif.")
        val bpsDecimal = decimal.movePointRight(2)
        if (bpsDecimal > BigDecimal.valueOf(MAX_BPS)) {
            return Result.Invalid("Bunga tahunan maksimum 100%.")
        }
        val bps = try {
            bpsDecimal.setScale(0, RoundingMode.UNNECESSARY).toBigIntegerExact().toLongExactCompat()
        } catch (e: ArithmeticException) {
            return Result.Invalid("Format bunga tidak valid.")
        }
        return Result.Valid(bps)
    }

    /** Exact display of basis points as percent, e.g. 1250 -> "12,5%", 1200 -> "12%". */
    fun formatBpsAsPercent(bps: Long): String {
        val negative = bps < 0
        val abs = kotlin.math.abs(bps)
        val whole = abs / 100
        val frac = (abs % 100).toInt()
        val fracText = when {
            frac == 0 -> ""
            frac % 10 == 0 -> ",${frac / 10}"
            else -> "," + frac.toString().padStart(2, '0')
        }
        return (if (negative) "-" else "") + "$whole$fracText%"
    }
}
