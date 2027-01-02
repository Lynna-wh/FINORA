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
import androidx.compose.ui.semantics.Role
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
    transactions: List<TransactionEntity>,
    hideAmounts: Boolean,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onBudgetEvaluated: (BudgetEvaluation) -> Unit = {},
    onSaveBudget: (BudgetEntity) -> Unit = {},
    onDeleteBudget: (String) -> Unit = {},
    onDismissOperation: () -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<BudgetEntity?>(null) }
    val colors = FinoraTheme.colors
    // Real spending per active budget (active transactions only, refunds netted) from the shared engine.
    val evaluations = remember(budgets, transactions) {
        FinancialEngine.evaluateBudgets(budgets, transactions).associateBy { it.budgetId }
    }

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
                        BudgetItemCard(budg, evaluations[budg.id], hideAmounts, onDelete = { deleteTarget = budg })
                    }
                    if (budgets.any { !it.isActive }) {
                        item { FinoraSectionHeader(title = "Non-Aktif (${budgets.count { !it.isActive }})") }
                        items(budgets.filter { !it.isActive }, key = { it.id }) { budg ->
                            BudgetItemCard(budg, null, hideAmounts, onDelete = { deleteTarget = budg })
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

    deleteTarget?.let { budget ->
        FinoraConfirmDialog(
            title = "Hapus Anggaran",
            message = "Hapus anggaran '${budget.name}'? Transaksi tidak terpengaruh.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = { onDeleteBudget(budget.id); deleteTarget = null },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun BudgetItemCard(
    budget: BudgetEntity,
    evaluation: BudgetEvaluation?,
    hideAmounts: Boolean,
    onDelete: () -> Unit
) {
    val colors = FinoraTheme.colors
    // Inactive budgets are not evaluated: show the limit only, never a fake "0 spent".
    val spent = evaluation?.spentAmount
    val remaining = evaluation?.remainingAmount
    val bps = evaluation?.utilizationBps ?: 0L
    FinoraCard(containerColor = colors.surface) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(budget.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Batas: ${Formatters.formatIdr(budget.limitAmount, hideAmounts)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
                if (remaining != null) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            Formatters.formatIdr(remaining, hideAmounts),
                            style = MaterialTheme.typography.titleMedium.tabularNumeric(),
                            color = if (evaluation?.isExceeded == true) colors.error else colors.income
                        )
                        Text("sisa", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            if (evaluation != null && spent != null) {
                // Float only drives the progress bar drawing; money stays in Long.
                LinearProgressIndicator(
                    progress = { (bps.coerceIn(0L, 10_000L) / 10_000f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (evaluation.isExceeded) colors.error else colors.secondary
                )
                Text(
                    "Terpakai ${Formatters.formatIdr(spent, hideAmounts)} · ${bps / 100}%" +
                        if (evaluation.isExceeded) " · melebihi batas" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (evaluation.isExceeded) colors.error else colors.onSurfaceVariant
                )
            }
            Text(
                "Ambang peringatan: ${budget.warningThresholdsCsv.replace(",", "%, ")}%" +
                    (evaluation?.triggeredThresholds?.takeIf { it.isNotEmpty() }?.let { " · tercapai: ${it.joinToString("%, ")}%" } ?: ""),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant
            )
            TextButton(onClick = onDelete) { Text("Hapus", color = colors.error) }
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
