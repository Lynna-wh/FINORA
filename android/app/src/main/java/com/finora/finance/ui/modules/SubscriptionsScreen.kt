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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.SubscriptionBillEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.SubscriptionCycle
import com.finora.finance.domain.model.SubscriptionKind
import com.finora.finance.domain.model.SubscriptionSummary
import com.finora.finance.ui.components.*

/**
 * M16: Subscription & Bill Manager Screen.
 */
@Composable
fun SubscriptionsScreen(
    subscriptions: List<SubscriptionBillEntity>,
    accounts: List<AccountEntity>,
    summary: SubscriptionSummary,
    operationState: UiOperationState,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onCreate: (SubscriptionBillEntity, (Result<SubscriptionBillEntity>) -> Unit) -> Unit,
    onMarkPaid: (String) -> Unit,
    onSetActive: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onUpdateAmount: (String, Long, String) -> Unit,
    onDismissOperation: () -> Unit
) {
    var showCreate by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<SubscriptionBillEntity?>(null) }
    var editAmountTarget by remember { mutableStateOf<SubscriptionBillEntity?>(null) }
    val active = subscriptions.filter { it.isActive }
    val inactive = subscriptions.filter { !it.isActive }

    FinoraScreen(
        title = "Langganan & Tagihan",
        subtitle = "${active.size} aktif · ${Formatters.formatIdr(summary.monthlyNormalizedTotal, hideAmounts)}/bln",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = { FinoraFab(onClick = { showCreate = true }, contentDescription = "Tambah Tagihan") },
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "sub_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(
                            label = "Total Normalisasi / Bulan",
                            value = Formatters.formatIdr(summary.monthlyNormalizedTotal, hideAmounts)
                        )
                        FinanceSummaryCard(
                            label = "Normalisasi / Tahun",
                            value = Formatters.formatIdr(summary.annualNormalizedTotal, hideAmounts),
                            sublabel = "${summary.overdueCount} terlambat · ${summary.dueSoonCount} jatuh tempo dekat · ${Formatters.formatIdr(summary.unpaidCycleTotal, hideAmounts)} belum dibayar"
                        )
                    }
                }
                if (subscriptions.isEmpty()) {
                    item(key = "sub_empty") {
                        FinoraEmptyState(
                            title = "Belum ada langganan/tagihan",
                            description = "Tambahkan langganan, tagihan listrik, atau cicilan rutin.",
                            icon = Icons.Rounded.ReceiptLong
                        )
                    }
                } else {
                    if (active.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Aktif (${active.size})") }
                        items(active, key = { it.id }) { sub ->
                            SubscriptionCard(
                                sub = sub,
                                hideAmounts = hideAmounts,
                                onMarkPaid = { onMarkPaid(sub.id) },
                                onEditAmount = { editAmountTarget = sub },
                                onToggleActive = { onSetActive(sub.id, false) },
                                onDelete = { deleteTarget = sub }
                            )
                        }
                    }
                    if (inactive.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Non-Aktif (${inactive.size})") }
                        items(inactive, key = { it.id }) { sub ->
                            SubscriptionCard(
                                sub = sub,
                                hideAmounts = hideAmounts,
                                onMarkPaid = null,
                                onEditAmount = null,
                                onToggleActive = { onSetActive(sub.id, true) },
                                onDelete = { deleteTarget = sub }
                            )
                        }
                    }
                }
            }
        }
    )

    if (showCreate) {
        SubscriptionCreateDialog(
            accounts = accounts,
            onDismiss = { showCreate = false },
            onConfirm = { sub, done ->
                onCreate(sub) { res ->
                    res.onSuccess { showCreate = false }
                    done(res)
                }
            }
        )
    }

    editAmountTarget?.let { sub ->
        SubscriptionAmountDialog(
            sub = sub,
            onDismiss = { editAmountTarget = null },
            onConfirm = { newAmount, reason ->
                onUpdateAmount(sub.id, newAmount, reason)
                editAmountTarget = null
            }
        )
    }

    deleteTarget?.let { sub ->
        FinoraConfirmDialog(
            title = "Hapus Tagihan",
            message = "Hapus '${sub.name}'? Hanya dapat dihapus jika belum ada pembayaran/transaksi terkait.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = {
                onDelete(sub.id)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun SubscriptionCard(
    sub: SubscriptionBillEntity,
    hideAmounts: Boolean,
    onMarkPaid: (() -> Unit)?,
    onEditAmount: (() -> Unit)?,
    onToggleActive: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = FinoraTheme.colors
    FinoraCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(sub.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(
                        "${sub.kind.name} · ${sub.cycle.name} · jatuh tempo ${Formatters.formatDateId(sub.nextDueMillis)}${if (PlanningEngine.effectiveDueMillis(sub) > sub.nextDueMillis) " (ditunda ke ${Formatters.formatDateId(PlanningEngine.effectiveDueMillis(sub))})" else ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
                FinoraStatusBadge(
                    label = if (sub.isActive) "Aktif" else "Non-Aktif",
                    color = if (sub.isActive) colors.success else colors.disabled,
                    icon = Icons.Rounded.ReceiptLong
                )
            }
            Text(
                Formatters.formatIdr(sub.amount, hideAmounts),
                style = MaterialTheme.typography.titleMedium.tabularNumeric()
            )
            if (sub.notes.isNotBlank()) {
                Text(sub.notes, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onMarkPaid != null) {
                    OutlinedButton(onClick = onMarkPaid, modifier = Modifier.weight(1f)) { Text("Tandai Lunas") }
                }
                if (onEditAmount != null) {
                    OutlinedButton(onClick = onEditAmount, modifier = Modifier.weight(1f)) { Text("Ubah Tarif") }
                }
                TextButton(onClick = onToggleActive) { Text(if (sub.isActive) "Jeda" else "Aktifkan") }
                TextButton(onClick = onDelete) { Text("Hapus", color = colors.error) }
            }
        }
    }
}

@Composable
private fun SubscriptionCreateDialog(
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onConfirm: (SubscriptionBillEntity, (Result<SubscriptionBillEntity>) -> Unit) -> Unit
) {
    val activeAccounts = accounts.filter { it.isActive && !it.isArchived }
    var name by remember { mutableStateOf("") }
    var amountDigits by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(SubscriptionKind.SUBSCRIPTION) }
    var cycle by remember { mutableStateOf(SubscriptionCycle.MONTHLY) }
    var accountId by remember { mutableStateOf(activeAccounts.firstOrNull()?.id) }
    var nextDue by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var notes by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah Langganan / Tagihan") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                FinoraTextField(value = name, onValueChange = { name = it }, label = "Nama Tagihan")
                FinoraAmountField(rawDigits = amountDigits, onDigitsChange = { amountDigits = it }, label = "Nominal (IDR)")
                Text("Jenis", style = MaterialTheme.typography.labelMedium)
                FinoraChipRow(
                    items = SubscriptionKind.entries.take(4).map { it.name to it.name },
                    selectedKey = kind.name,
                    onSelect = { key -> SubscriptionKind.entries.firstOrNull { it.name == key }?.let { kind = it } }
                )
                Text("Siklus", style = MaterialTheme.typography.labelMedium)
                FinoraChipRow(
                    items = SubscriptionCycle.entries.filter { it != SubscriptionCycle.CUSTOM }.map { it.name to it.name },
                    selectedKey = cycle.name,
                    onSelect = { key -> SubscriptionCycle.entries.firstOrNull { it.name == key }?.let { cycle = it } }
                )
                if (activeAccounts.isEmpty()) {
                    Text(
                        "Belum ada akun aktif. Buat akun terlebih dahulu.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FinoraTheme.colors.error
                    )
                } else {
                    AccountDropdownSelector(
                        label = "Akun Pembayaran",
                        accounts = activeAccounts,
                        selectedAccountId = accountId,
                        onSelect = { accountId = it }
                    )
                }
                FinoraDateField(label = "Jatuh Tempo Berikutnya", dateMillis = nextDue, onDateChange = { nextDue = it })
                FinoraTextField(value = notes, onValueChange = { notes = it }, label = "Catatan", singleLine = false)
                formError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.error) }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = name.isNotBlank() && (amountDigits.toLongOrNull() ?: 0L) > 0L && accountId != null,
                onClick = {
                    val now = System.currentTimeMillis()
                    val sub = SubscriptionBillEntity(
                        id = "sub-" + java.util.UUID.randomUUID().toString().take(8),
                        name = name.trim(),
                        kind = kind,
                        amount = amountDigits.toLongOrNull() ?: 0L,
                        cycle = cycle,
                        accountId = accountId!!,
                        nextDueMillis = nextDue,
                        notes = notes.trim(),
                        createdAt = now,
                        updatedAt = now
                    )
                    formError = null
                    onConfirm(sub) { res ->
                        res.onFailure { err -> formError = err.message ?: "Gagal menyimpan tagihan." }
                    }
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}

@Composable
private fun SubscriptionAmountDialog(
    sub: SubscriptionBillEntity,
    onDismiss: () -> Unit,
    onConfirm: (Long, String) -> Unit
) {
    var digits by remember { mutableStateOf(sub.amount.toString()) }
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ubah Tarif ${sub.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                FinoraAmountField(rawDigits = digits, onDigitsChange = { digits = it }, label = "Tarif Baru (IDR)")
                FinoraTextField(value = reason, onValueChange = { reason = it }, label = "Alasan Perubahan")
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = (digits.toLongOrNull() ?: 0L) > 0L,
                onClick = { onConfirm(digits.toLongOrNull() ?: 0L, reason.trim().ifBlank { "Penyesuaian tarif manual" }) }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}
