package com.finora.finance.ui.modules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.*
import com.finora.finance.ui.components.*

/**
 * M06: Savings Goals Management Screen.
 */
@Composable
fun SavingsGoalsScreen(
    goals: List<SavingsGoalEntity>,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onSaveGoal: (SavingsGoalEntity) -> Unit = {},
    onDeleteGoal: (String) -> Unit = {},
    onDismissOperation: () -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    val colors = FinoraTheme.colors

    FinoraScreen(
        title = "Target Tabungan",
        subtitle = "${goals.size} Target Tabungan",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = {
            FinoraFab(onClick = { showCreateDialog = true }, contentDescription = "Tambah Target")
        },
        content = { padding ->
            if (goals.isEmpty()) {
                FinoraEmptyState(
                    title = "Belum ada target tabungan",
                    description = "Buat target tabungan untuk menabung rencana.",
                    icon = Icons.Rounded.Savings
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(FinoraSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
                ) {
                    items(goals, key = { it.id }) { goal ->
                        GoalItemCard(goal, onClick = { /* navigate to detail */ })
                    }
                }
            }
        }
    )

    if (showCreateDialog) {
        GoalEditDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { onSaveGoal(it); showCreateDialog = false }
        )
    }
}

@Composable
private fun GoalItemCard(goal: SavingsGoalEntity, onClick: () -> Unit) {
    val colors = FinoraTheme.colors
    val progressPct = if (goal.targetAmount > 0L) (goal.currentAmount.coerceAtLeast(0L) * 100L / goal.targetAmount).coerceAtMost(100L) else 0L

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
                Text(goal.name, style = MaterialTheme.typography.titleMedium)
                Text("Kategori: ${goal.category}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(Formatters.formatIdr(goal.currentAmount), style = MaterialTheme.typography.bodyLarge)
                Text("/${Formatters.formatIdr(goal.targetAmount)}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                FinoraChipRow(
                    items = listOf("25" to "25%", "50" to "50%", "75" to "75%", "100" to "100%"),
                    selectedKey = if (progressPct >= 75) "75" else if (progressPct >= 50) "50" else if (progressPct >= 25) "25" else "100",
                    onSelect = { /* readonly */ }
                )
                Text("${progressPct}% Terkumpul", style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.Rounded.ArrowRight, contentDescription = null, tint = colors.outline)
        }
    }
}

@Composable
private fun GoalEditDialog(
    goal: SavingsGoalEntity? = null,
    onDismiss: () -> Unit,
    onConfirm: (SavingsGoalEntity) -> Unit
) {
    var name by remember { mutableStateOf(goal?.name ?: "") }
    var category by remember { mutableStateOf(goal?.category ?: "Tabungan") }
    var targetDigits by remember { mutableStateOf(goal?.targetAmount?.toString() ?: "0") }
    val colors = FinoraTheme.colors

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (goal != null) "Ubah Target" else "Tambah Target") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                FinoraTextField(value = name, onValueChange = { name = it }, label = "Nama Target")
                FinoraTextField(
                    value = targetDigits, onValueChange = { targetDigits = it }, label = "Target Jumlah (IDR)",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                Text("Kategori", style = MaterialTheme.typography.labelMedium)
                FinoraChipRow(
                    items = listOf("Tabungan" to "Tabungan", "Darurat" to "Darurat", "Khusus" to "Khusus"),
                    selectedKey = category,
                    onSelect = { category = it }
                )
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                onClick = {
                    val savedGoal = SavingsGoalEntity(
                        id = goal?.id ?: java.util.UUID.randomUUID().toString().take(8),
                        name = name,
                        category = category ?: "Tabungan",
                        targetAmount = targetDigits.toLongOrNull() ?: 0L,
                        currentAmount = goal?.currentAmount ?: 0L,
                        linkedAccountId = goal?.linkedAccountId,
                        targetDateMillis = goal?.targetDateMillis,
                        notes = goal?.notes ?: "",
                        createdAt = goal?.createdAt ?: System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis()
                    )
                    onConfirm(savedGoal)
                },
                enabled = name.isNotBlank() && targetDigits.toLongOrNull() ?: 0L > 0
            )
        },
        dismissButton = {
            FinoraTextButton(text = "Batal", onClick = onDismiss)
        }
    )
}
