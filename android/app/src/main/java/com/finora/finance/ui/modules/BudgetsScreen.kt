package com.finora.finance.ui.modules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.*
import com.finora.finance.ui.components.*

/**
 * M05: Budgets Management Screen.
 */
@Composable
fun BudgetsScreen(
    budgets: List<BudgetEntity>,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onBudgetEvaluated: (BudgetEvaluation) -> Unit = {},
    onSaveBudget: (BudgetEntity) -> Unit = {},
    onDeleteBudget: (String) -> Unit = {},
    onDismissOperation: () -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    val colors = FinoraTheme.colors

    FinoraScreen(
        title = "Anggaran",
        subtitle = "${budgets.size} Anggaran Aktif",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = {
            FinoraFab(onClick = { showCreateDialog = true }, contentDescription = "Tambah Anggaran")
        },
        content = { padding ->
            if (budgets.isEmpty()) {
                FinoraEmptyState(
                    title = "Belum ada anggaran",
                    description = "Buat anggaran bulanan untuk melacak pengeluaran.",
                    icon = Icons.Rounded.PieChart
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(FinoraSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
                ) {
                    items(budgets.filter { it.isActive }, key = { it.id }) { budg ->
                        BudgetItemCard(budg, onClick = { /* navigate to detail */ })
                    }
                    if (budgets.any { !it.isActive }) {
                        item { FinoraSectionHeader(title = "Non-Aktif (${budgets.count { !it.isActive }})") }
                        items(budgets.filter { !it.isActive }, key = { it.id }) { budg ->
                            BudgetItemCard(budg, onClick = { /* navigate to detail */ })
                        }
                    }
                }
            }
        }
    )

    if (showCreateDialog) {
        BudgetEditDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { onSaveBudget(it); showCreateDialog = false }
        )
    }
}

@Composable
private fun BudgetItemCard(budget: BudgetEntity, onClick: () -> Unit) {
    val colors = FinoraTheme.colors
    val (remaining, bps) = FinancialEngine.computeBudgetRemainingAndUtilizationBps(budget.limitAmount, 0L)
    FinoraCard(
        modifier = Modifier.clickable(onClick = onClick),
        containerColor = colors.surface
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(budget.name, style = MaterialTheme.typography.titleMedium)
                Text("Batas: ${Formatters.formatIdr(budget.limitAmount)}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(Formatters.formatIdr(remaining), style = MaterialTheme.typography.titleMedium.tabularNumeric(), color = if (remaining >= 0) colors.income else colors.error)
                FinoraChipRow(
                    items = listOf("75%" to "75%", "90%" to "90%", "100%" to "100%"),
                    selectedKey = if (bps >= 7500) "75%" else if (bps >= 9000) "90%" else "100%",
                    onSelect = { /* threshold toggle */ }
                )
                Text("${bps.toInt()/100}%", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun BudgetEditDialog(
    onDismiss: () -> Unit,
    onConfirm: (BudgetEntity) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var limitDigits by remember { mutableStateOf("") }
    var thresholdDigits by remember { mutableStateOf("75") }
    val colors = FinoraTheme.colors

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah/Ubah Anggaran") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                FinoraTextField(value = name, onValueChange = { name = it }, label = "Nama Anggaran")
                FinoraAmountField(rawDigits = limitDigits, onDigitsChange = { limitDigits = it }, label = "Batas Maksimal (IDR)")

                Text("Batas Peringatan", style = MaterialTheme.typography.labelMedium)
                FinoraChipRow(
                    items = listOf("50" to "50%", "75" to "75%", "90" to "90%", "100" to "100%"),
                    selectedKey = thresholdDigits,
                    onSelect = { thresholdDigits = it }
                )
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                onClick = {
                    val budget = BudgetEntity(
                        id = java.util.UUID.randomUUID().toString().take(8),
                        name = name,
                        categoryId = null,
                        periodType = BudgetPeriodType.MONTHLY,
                        limitAmount = limitDigits.toLongOrNull() ?: 0L,
                        createdAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis()
                    )
                    onConfirm(budget)
                },
                enabled = name.isNotBlank() && limitDigits.toLongOrNull() ?: 0L > 0
            )
        },
        dismissButton = {
            FinoraTextButton(text = "Batal", onClick = onDismiss)
        }
    )
}
