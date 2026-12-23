package com.finora.finance.ui.modules

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.finora.finance.core.designsystem.*
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.CashFlowForecastPoint
import com.finora.finance.domain.model.CashFlowForecastResult
import com.finora.finance.ui.components.*

/**
 * M19: Cash Flow Forecast Screen.
 */
@Composable
fun CashFlowForecastScreen(
    forecast: CashFlowForecastResult,
    hideAmounts: Boolean,
    onBack: () -> Unit
) {
    val colors = FinoraTheme.colors
    var horizonDays by remember { mutableStateOf(30) }
    val visiblePoints = remember(forecast, horizonDays) {
        forecast.points.filter { it.dayIndex <= horizonDays }
    }

    FinoraScreen(
        title = "Proyeksi Arus Kas",
        subtitle = "Simulasi ${horizonDays} hari ke depan",
        onNavigateBack = onBack,
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "cf_horizon") {
                    FinoraChipRow(
                        items = listOf("7" to "7 Hari", "30" to "30 Hari", "60" to "60 Hari", "90" to "90 Hari"),
                        selectedKey = horizonDays.toString(),
                        onSelect = { horizonDays = it.toIntOrNull() ?: 30 }
                    )
                }
                item(key = "cf_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(label = "Saldo Kas Awal", value = Formatters.formatIdr(forecast.startingCashBalance, hideAmounts))
                        FinanceSummaryCard(
                            label = "Proyeksi Saldo Akhir",
                            value = Formatters.formatIdr(forecast.endingProjectedBalance, hideAmounts),
                            valueColor = if (forecast.endingProjectedBalance >= 0L) colors.income else colors.expense
                        )
                        FinanceSummaryCard(
                            label = "Saldo Minimum Proyeksi",
                            value = Formatters.formatIdr(forecast.minimumProjectedBalance, hideAmounts),
                            valueColor = if (forecast.minimumProjectedBalance >= 0L) colors.income else colors.expense,
                            sublabel = "${forecast.deficitDayCount} hari berpotensi defisit"
                        )
                        FinanceSummaryCard(
                            label = "Total Proyeksi Masuk / Keluar",
                            value = "${Formatters.formatIdr(forecast.totalProjectedInflow, hideAmounts)} / ${Formatters.formatIdr(forecast.totalProjectedOutflow, hideAmounts)}"
                        )
                    }
                }
                item(key = "cf_assumptions") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FinoraSectionHeader(title = "Asumsi Proyeksi")
                            Text(
                                "• Proyeksi BUKAN transaksi pasti; hanya estimasi berdasarkan saldo saat ini, tagihan/langganan aktif, jadwal berulang, dan rata-rata pengeluaran variabel historis.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "• Transfer antar-akun internal tidak dihitung sebagai pemasukan/pengeluaran.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "• Nilai aktual dapat berbeda karena transaksi tak terjadwal.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
                if (visiblePoints.isEmpty()) {
                    item { FinoraEmptyState(title = "Data belum cukup", description = "Catat transaksi dan saldo akun untuk membuat proyeksi.", icon = Icons.Rounded.Insights) }
                } else {
                    item { FinoraSectionHeader(title = "Rincian Harian (Proyeksi)") }
                    items(visiblePoints, key = { it.dayKey }) { point ->
                        ForecastPointRow(point, hideAmounts)
                    }
                }
            }
        }
    )
}

@Composable
private fun ForecastPointRow(point: CashFlowForecastPoint, hideAmounts: Boolean) {
    val colors = FinoraTheme.colors
    FinoraCard {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Hari ${point.dayIndex} · ${point.dayKey}", style = MaterialTheme.typography.labelMedium)
                Text(
                    Formatters.formatIdr(point.projectedBalance, hideAmounts),
                    style = MaterialTheme.typography.bodyMedium.tabularNumeric(),
                    color = if (point.projectedBalance >= 0L) colors.onSurface else colors.error
                )
            }
            Text(
                "Masuk ${Formatters.formatIdr(point.scheduledInflow, hideAmounts)} · Keluar terjadwal ${Formatters.formatIdr(point.scheduledOutflow, hideAmounts)} · Variabel est. ${Formatters.formatIdr(point.estimatedVariableOutflow, hideAmounts)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
            if (point.hasDeficitWarning) {
                FinoraStatusBadge(label = "Potensi Defisit", color = colors.error, icon = Icons.Rounded.WarningAmber)
            }
        }
    }
}
