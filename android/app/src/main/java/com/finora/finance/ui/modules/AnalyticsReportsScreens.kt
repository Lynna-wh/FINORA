package com.finora.finance.ui.modules

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.ReportPeriodKey
import com.finora.finance.domain.engine.ReportPeriods
import com.finora.finance.domain.model.CategoryBreakdownItem
import com.finora.finance.domain.model.FinancialPosition
import com.finora.finance.domain.model.MonthlyTrendPoint
import com.finora.finance.domain.model.PeriodSummary
import com.finora.finance.export.CsvExporterImporter
import com.finora.finance.export.PdfReportGenerator
import com.finora.finance.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * M08: Financial Analytics & Insights Screen.
 */
@Composable
fun AnalyticsScreen(
    monthSummary: PeriodSummary,
    monthlyTrend: List<MonthlyTrendPoint>,
    categoryBreakdown: List<CategoryBreakdownItem>,
    hideAmounts: Boolean,
    onBack: () -> Unit
) {
    val colors = FinoraTheme.colors
    FinoraScreen(
        title = "Analitik Keuangan",
        subtitle = "Ringkasan bulan berjalan & tren 6 bulan",
        onNavigateBack = onBack,
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "an_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(
                            label = "Pemasukan Bulan Ini",
                            value = Formatters.formatIdr(monthSummary.totalIncome, hideAmounts),
                            valueColor = colors.income
                        )
                        FinanceSummaryCard(
                            label = "Pengeluaran Neto (setelah refund)",
                            value = Formatters.formatIdr(monthSummary.totalExpense, hideAmounts),
                            sublabel = "Bruto ${Formatters.formatIdr(monthSummary.grossExpense, hideAmounts)} · Refund ${Formatters.formatIdr(monthSummary.totalRefunds, hideAmounts)}",
                            valueColor = colors.expense
                        )
                        FinanceSummaryCard(
                            label = "Arus Kas Bersih",
                            value = Formatters.formatIdr(monthSummary.netCashFlow, hideAmounts, showPlus = true),
                            valueColor = if (monthSummary.netCashFlow >= 0L) colors.income else colors.expense,
                            sublabel = "Rasio tabungan ${monthSummary.savingsRateBps / 100}.${(monthSummary.savingsRateBps % 100) / 10}% · ${monthSummary.transactionCount} transaksi"
                        )
                    }
                }
                item { FinoraSectionHeader(title = "Tren 6 Bulan") }
                if (monthlyTrend.isEmpty()) {
                    item { FinoraEmptyState(title = "Belum ada data tren", description = "Catat transaksi untuk melihat tren bulanan.", icon = Icons.Rounded.BarChart) }
                } else {
                    val maxVal = monthlyTrend.maxOfOrNull { maxOf(it.totalIncome, it.grossExpense) }?.coerceAtLeast(1L) ?: 1L
                    items(monthlyTrend, key = { it.monthKey }) { point ->
                        TrendRow(point, maxVal, hideAmounts)
                    }
                }
                item { FinoraSectionHeader(title = "Rincian Kategori Bulan Ini") }
                if (categoryBreakdown.isEmpty()) {
                    item { FinoraEmptyState(title = "Belum ada pengeluaran berkategori", description = "Pengeluaran bulan ini akan muncul di sini.", icon = Icons.Rounded.PieChart) }
                } else {
                    items(categoryBreakdown, key = { it.categoryId }) { item ->
                        FinoraCard {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(item.categoryName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    Text(Formatters.formatIdr(item.amount, hideAmounts), style = MaterialTheme.typography.titleSmall.tabularNumeric())
                                }
                                LinearProgressIndicator(
                                    progress = { (item.percentageBps / 10_000f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = colors.secondary
                                )
                                Text(
                                    "${item.percentageBps / 100}.${(item.percentageBps % 100) / 10}% · ${item.transactionCount} transaksi",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    )
}

@Composable
private fun TrendRow(point: MonthlyTrendPoint, maxVal: Long, hideAmounts: Boolean) {
    val colors = FinoraTheme.colors
    val incomeRatio = (point.totalIncome.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
    val expenseRatio = (point.grossExpense.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
    FinoraCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(point.monthKey, style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(modifier = Modifier.weight(1f)) {
                    LinearProgressIndicator(progress = { incomeRatio }, modifier = Modifier.fillMaxWidth(), color = colors.income)
                }
                Text(Formatters.formatIdr(point.totalIncome, hideAmounts), style = MaterialTheme.typography.bodySmall.tabularNumeric())
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(modifier = Modifier.weight(1f)) {
                    LinearProgressIndicator(progress = { expenseRatio }, modifier = Modifier.fillMaxWidth(), color = colors.expense)
                }
                Text(Formatters.formatIdr(point.grossExpense, hideAmounts), style = MaterialTheme.typography.bodySmall.tabularNumeric())
            }
            Text(
                "Neto ${Formatters.formatIdr(point.netCashFlow, hideAmounts, showPlus = true)} · Refund ${Formatters.formatIdr(point.totalRefunds, hideAmounts)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

/**
 * M09: Reports Screen with real export (PDF & CSV).
 */
@Composable
fun ReportsScreen(
    monthSummary: PeriodSummary,
    position: FinancialPosition,
    monthlyTrend: List<MonthlyTrendPoint>,
    categoryBreakdown: List<CategoryBreakdownItem>,
    transactions: List<TransactionEntity>,
    accounts: List<AccountEntity>,
    operationState: UiOperationState,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onDismissOperation: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = FinoraTheme.colors
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var periodKey by remember { mutableStateOf(ReportPeriodKey.THIS_MONTH) }
    val nowMillis = remember { System.currentTimeMillis() }
    val range = remember(periodKey) { ReportPeriods.resolve(periodKey, nowMillis) }
    // The default period keeps the already computed month summary; other periods use the same engine.
    val periodSummary = remember(periodKey, transactions, monthSummary) {
        if (periodKey == ReportPeriodKey.THIS_MONTH) monthSummary
        else FinancialEngine.computePeriodSummary(transactions, range.startMillis, range.endMillis)
    }
    val periodTransactions = remember(transactions, range) { transactions.filter { range.contains(it.dateMillis) } }

    val pdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            PdfReportGenerator.writeReport(
                                output = out,
                                periodLabel = "Laporan ${range.label}",
                                summary = periodSummary,
                                position = position
                            )
                        } ?: throw IllegalStateException("Tidak dapat menulis berkas PDF.")
                    }
                }
                res.onSuccess { statusMessage = "Laporan PDF berhasil diekspor." }
                    .onFailure { errorMessage = it.message ?: "Ekspor PDF gagal." }
            }
        }
    }

    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            CsvExporterImporter.exportTransactions(out, periodTransactions, accounts.associate { it.id to it.name })
                        } ?: throw IllegalStateException("Tidak dapat menulis berkas CSV.")
                    }
                }
                res.onSuccess { written -> statusMessage = "Laporan CSV berhasil diekspor ($written transaksi aktif)." }
                    .onFailure { errorMessage = it.message ?: "Ekspor CSV gagal." }
            }
        }
    }

    FinoraScreen(
        title = "Laporan Keuangan",
        subtitle = "Ringkasan & ekspor laporan",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "rp_period_selector") {
                    FinoraChipRow(
                        items = ReportPeriodKey.entries.map { it.name to it.label },
                        selectedKey = periodKey.name,
                        onSelect = { key -> ReportPeriodKey.entries.firstOrNull { it.name == key }?.let { periodKey = it } }
                    )
                }
                item(key = "rp_period") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(label = "Saldo Tersedia", value = Formatters.formatIdr(position.totalAvailableCash, hideAmounts))
                        FinanceSummaryCard(label = "Total Aset", value = Formatters.formatIdr(position.totalAssets, hideAmounts), valueColor = colors.income)
                        FinanceSummaryCard(label = "Total Liabilitas", value = Formatters.formatIdr(position.totalLiabilities, hideAmounts), valueColor = colors.expense)
                        FinanceSummaryCard(
                            label = "Kekayaan Bersih",
                            value = Formatters.formatIdr(position.netWorth, hideAmounts),
                            valueColor = if (position.netWorth >= 0L) colors.income else colors.expense
                        )
                        FinanceSummaryCard(
                            label = "Arus Kas ${range.label}",
                            value = Formatters.formatIdr(periodSummary.netCashFlow, hideAmounts, showPlus = true),
                            sublabel = "Masuk ${Formatters.formatIdr(periodSummary.totalIncome, hideAmounts)} · Keluar ${Formatters.formatIdr(periodSummary.totalExpense, hideAmounts)}"
                        )
                    }
                }
                item(key = "rp_export") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Ekspor Laporan")
                            Text(
                                "Buat berkas PDF ringkasan atau CSV transaksi untuk periode yang dipilih. Formula dinetralisasi saat ekspor.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { pdfLauncher.launch("finora-laporan-${System.currentTimeMillis()}.pdf") },
                                    modifier = Modifier.weight(1f)
                                ) { Text("PDF") }
                                OutlinedButton(
                                    onClick = { csvLauncher.launch("finora-laporan-${System.currentTimeMillis()}.csv") },
                                    modifier = Modifier.weight(1f)
                                ) { Text("CSV") }
                            }
                        }
                    }
                }
                statusMessage?.let { msg ->
                    item(key = "rp_status") {
                        Surface(shape = MaterialTheme.shapes.medium, color = colors.success.copy(alpha = 0.14f)) {
                            Text(msg, modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                errorMessage?.let { msg ->
                    item(key = "rp_error") {
                        Surface(shape = MaterialTheme.shapes.medium, color = colors.error.copy(alpha = 0.14f)) {
                            Text(msg, modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall, color = colors.error)
                        }
                    }
                }
                item { FinoraSectionHeader(title = "Pengeluaran per Kategori") }
                if (categoryBreakdown.isEmpty()) {
                    item { FinoraEmptyState(title = "Belum ada pengeluaran", description = "Rincian kategori akan muncul setelah ada transaksi.", icon = Icons.Rounded.PieChart) }
                } else {
                    items(categoryBreakdown, key = { it.categoryId }) { item ->
                        FinanceSummaryCard(
                            label = item.categoryName,
                            value = Formatters.formatIdr(item.amount, hideAmounts),
                            sublabel = "${item.percentageBps / 100}% · ${item.transactionCount} transaksi"
                        )
                    }
                }
                item { FinoraSectionHeader(title = "Tren Bulanan") }
                items(monthlyTrend, key = { it.monthKey }) { point ->
                    FinanceSummaryCard(
                        label = point.monthKey,
                        value = Formatters.formatIdr(point.netCashFlow, hideAmounts, showPlus = true),
                        sublabel = "Masuk ${Formatters.formatIdr(point.totalIncome, hideAmounts)} · Keluar ${Formatters.formatIdr(point.grossExpense, hideAmounts)} · Refund ${Formatters.formatIdr(point.totalRefunds, hideAmounts)}"
                    )
                }
            }
        }
    )
}
