package com.finora.finance.ui.modules

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.data.local.EmergencyFundConfigEntity
import com.finora.finance.data.local.SavingsGoalEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.EmergencyFundStatus
import com.finora.finance.ui.components.*

/**
 * M18: Emergency Fund Planner Screen.
 */
@Composable
fun EmergencyFundScreen(
    status: EmergencyFundStatus,
    config: EmergencyFundConfigEntity?,
    categories: List<CategoryEntity>,
    goals: List<SavingsGoalEntity>,
    operationState: UiOperationState,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onSaveConfig: (Int, String?, String, Long?) -> Unit,
    onDismissOperation: () -> Unit
) {
    var showConfig by remember { mutableStateOf(false) }
    val colors = FinoraTheme.colors
    val progress = (status.progressBps / 10_000f).coerceIn(0f, 1f)

    FinoraScreen(
        title = "Dana Darurat",
        subtitle = "Target ${status.targetMonths} bulan pengeluaran esensial",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        actions = {
            TextButton(onClick = { showConfig = true }) { Text("Atur") }
        },
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "ef_hero") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Progres Dana Darurat")
                            Text(
                                "${status.progressBps / 100}.${(status.progressBps % 100) / 10}%",
                                style = MaterialTheme.typography.headlineSmall.tabularNumeric(),
                                color = colors.secondary
                            )
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = colors.secondary)
                            Text(
                                "Terkumpul ${Formatters.formatIdr(status.currentFundAmount, hideAmounts)} dari ${Formatters.formatIdr(status.targetFundAmount, hideAmounts)}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (!status.hasSufficientExpenseData) {
                                Surface(shape = MaterialTheme.shapes.medium, color = colors.warning.copy(alpha = 0.16f)) {
                                    Text(
                                        "Belum cukup data pengeluaran esensial 90 hari. Target dihitung Rp0 sampai ada transaksi.",
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                }
                item(key = "ef_metrics") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(label = "Rata-rata Pengeluaran Esensial / Bulan", value = Formatters.formatIdr(status.monthlyEssentialExpense, hideAmounts))
                        FinanceSummaryCard(label = "Kekurangan Target", value = Formatters.formatIdr(status.deficitAmount, hideAmounts), valueColor = colors.expense)
                        FinanceSummaryCard(
                            label = "Kontribusi Bulanan Disarankan",
                            value = Formatters.formatIdr(status.suggestedMonthlyContribution, hideAmounts),
                            valueColor = colors.income
                        )
                        FinanceSummaryCard(
                            label = "Estimasi Waktu Tercapai",
                            value = status.estimatedMonthsToTarget?.let { "$it bulan" } ?: "Belum dapat diperkirakan"
                        )
                    }
                }
                item(key = "ef_config") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FinoraSectionHeader(title = "Konfigurasi Saat Ini")
                            Text("Periode perlindungan: ${config?.targetMonths ?: status.targetMonths} bulan", style = MaterialTheme.typography.bodySmall)
                            Text(
                                "Kategori esensial: ${config?.essentialCategoryIdsCsv?.ifBlank { "Semua kategori" } ?: "Default"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                            Text(
                                "Target tabungan tertaut: ${goals.firstOrNull { it.id == config?.linkedGoalId }?.name ?: "Semua tabungan kategori EMERGENCY"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
                val expenseCategories = categories.filter { !it.isArchived && it.kind == CategoryKind.EXPENSE }
                if (expenseCategories.isNotEmpty()) {
                    item { FinoraSectionHeader(title = "Kategori Pengeluaran Tersedia") }
                    items(expenseCategories, key = { it.id }) { cat ->
                        FinanceSummaryCard(
                            label = cat.name,
                            value = if (PlanningEngine.isCategoryEssential(config?.essentialCategoryIdsCsv.orEmpty(), cat.id)) "Esensial" else "Non-Esensial",
                            sublabel = "ID: ${cat.id}"
                        )
                    }
                }
            }
        }
    )

    if (showConfig) {
        EmergencyFundConfigDialog(
            config = config,
            goals = goals,
            categories = categories,
            onDismiss = { showConfig = false },
            onConfirm = { months, goalId, csv, monthly ->
                onSaveConfig(months, goalId, csv, monthly)
                showConfig = false
            }
        )
    }
}

@Composable
private fun EmergencyFundConfigDialog(
    config: EmergencyFundConfigEntity?,
    goals: List<SavingsGoalEntity>,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onConfirm: (Int, String?, String, Long?) -> Unit
) {
    var monthsText by remember { mutableStateOf((config?.targetMonths ?: 6).toString()) }
    var linkedGoalId by remember { mutableStateOf(config?.linkedGoalId) }
    var categoriesCsv by remember { mutableStateOf(config?.essentialCategoryIdsCsv.orEmpty()) }
    var monthlyDigits by remember { mutableStateOf(config?.monthlyTargetContribution?.toString() ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Konfigurasi Dana Darurat") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                Text("Bulan Perlindungan (1–36)", style = MaterialTheme.typography.labelMedium)
                FinoraChipRow(
                    items = listOf("3" to "3 bln", "6" to "6 bln", "9" to "9 bln", "12" to "12 bln"),
                    selectedKey = monthsText,
                    onSelect = { monthsText = it }
                )
                FinoraTextField(
                    value = monthsText,
                    onValueChange = { input -> monthsText = input.filter(Char::isDigit).take(2) },
                    label = "Target Bulan",
                    errorText = if (monthsText.toIntOrNull() !in 1..36) "Masukkan 1–36 bulan." else null
                )
                FinoraAmountField(rawDigits = monthlyDigits, onDigitsChange = { monthlyDigits = it }, label = "Kontribusi Bulanan (opsional)")
                Text("Kategori Esensial (ID dipisah koma; kosongkan = semua)", style = MaterialTheme.typography.labelMedium)
                FinoraTextField(
                    value = categoriesCsv,
                    onValueChange = { categoriesCsv = it },
                    label = "Daftar ID Kategori",
                    singleLine = false
                )
                if (categories.isNotEmpty() || goals.isNotEmpty()) {
                    var expanded by remember { mutableStateOf(false) }
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Sembunyikan Pilihan" else "Pilih Kategori / Target") }
                    if (expanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            categories.filter { !it.isArchived && it.kind == CategoryKind.EXPENSE }.forEach { cat ->
                                val include = categoriesCsv.split(",").map { it.trim() }.contains(cat.id)
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = include,
                                        onCheckedChange = { checked ->
                                            val set = categoriesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
                                            if (checked) set += cat.id else set -= cat.id
                                            categoriesCsv = set.sorted().joinToString(",")
                                        }
                                    )
                                    Text("${cat.name} (${cat.id})", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (goals.isNotEmpty()) {
                                Text("Target Tabungan Tertaut", style = MaterialTheme.typography.labelMedium)
                                FinoraChipRow(
                                    items = listOf("" to "Semua") + goals.map { it.id to it.name.take(14) },
                                    selectedKey = linkedGoalId.orEmpty(),
                                    onSelect = { linkedGoalId = it.ifBlank { null } }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = monthsText.toIntOrNull() in 1..36,
                onClick = {
                    onConfirm(
                        monthsText.toIntOrNull()?.coerceIn(1, 36) ?: 6,
                        linkedGoalId,
                        categoriesCsv.trim(),
                        monthlyDigits.toLongOrNull()?.takeIf { it > 0L }
                    )
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}
