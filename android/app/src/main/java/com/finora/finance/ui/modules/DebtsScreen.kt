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
import com.finora.finance.data.local.DebtEntity
import com.finora.finance.data.local.DebtPaymentEntity
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.InterestRateParser
import com.finora.finance.domain.model.DebtDirection
import com.finora.finance.ui.components.*

/**
 * M07: Debt & Receivables Management Screen.
 * Real Room-backed debts/payments with principal/interest separation.
 */
@Composable
fun DebtsScreen(
    debts: List<DebtEntity>,
    payments: List<DebtPaymentEntity>,
    accounts: List<AccountEntity>,
    operationState: UiOperationState,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onCreateDebt: (
        direction: DebtDirection,
        counterpartyName: String,
        principalAmount: Long,
        accountId: String,
        annualInterestRateBps: Long,
        minimumMonthlyPayment: Long?,
        payoffPriorityOrder: Int,
        dueDateMillis: Long?,
        notes: String,
        recordInitialCashMovement: Boolean,
        onDone: (Result<DebtEntity>) -> Unit
    ) -> Unit,
    onRecordPayment: (
        debtId: String,
        principalPayment: Long,
        interestPayment: Long,
        accountId: String?,
        notes: String,
        onDone: (Result<DebtPaymentEntity>) -> Unit
    ) -> Unit,
    onUpdatePlan: (debtId: String, rateBps: Long, minPayment: Long?, priority: Int, dueMillis: Long?, notes: String) -> Unit,
    onDeleteDebt: (String) -> Unit,
    onCancelDebt: (String) -> Unit,
    onDismissOperation: () -> Unit
) {
    var showCreate by remember { mutableStateOf(false) }
    var paymentTarget by remember { mutableStateOf<DebtEntity?>(null) }
    var editTarget by remember { mutableStateOf<DebtEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<DebtEntity?>(null) }
    var cancelTarget by remember { mutableStateOf<DebtEntity?>(null) }

    val active = debts.filter { !it.isSettled }
    val cancelled = debts.filter { com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(it) }
    val settled = debts.filter { it.isSettled && !com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(it) }
    val totalBorrowed = active.filter { it.direction == DebtDirection.BORROWED }
        .fold(0L) { acc, d -> FinancialEngine.safeAdd(acc, d.remainingPrincipal()) }
    val totalReceivable = active.filter { it.direction == DebtDirection.LENT }
        .fold(0L) { acc, d -> FinancialEngine.safeAdd(acc, d.remainingPrincipal()) }

    FinoraScreen(
        title = "Utang & Piutang",
        subtitle = "${active.size} aktif · ${settled.size} lunas",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = {
            FinoraFab(onClick = { showCreate = true }, contentDescription = "Catat Utang/Piutang")
        },
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "debt_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(
                            label = "Total Utang (Kewajiban)",
                            value = Formatters.formatIdr(totalBorrowed, hideAmounts),
                            valueColor = FinoraTheme.colors.expense
                        )
                        FinanceSummaryCard(
                            label = "Total Piutang (Aset)",
                            value = Formatters.formatIdr(totalReceivable, hideAmounts),
                            valueColor = FinoraTheme.colors.income
                        )
                    }
                }
                if (debts.isEmpty()) {
                    item(key = "debt_empty") {
                        FinoraEmptyState(
                            title = "Belum ada catatan utang/piutang",
                            description = "Catat utang atau piutang untuk memantau pokok dan bunga.",
                            icon = Icons.Rounded.AccountBalance
                        )
                    }
                } else {
                    if (active.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Belum Lunas (${active.size})") }
                        items(active, key = { it.id }) { debt ->
                            DebtCard(
                                debt = debt,
                                paymentCount = payments.count { it.debtId == debt.id },
                                hideAmounts = hideAmounts,
                                onPay = { paymentTarget = debt },
                                onEdit = { editTarget = debt },
                                onDelete = { cancelTarget = debt }
                            )
                        }
                    }
                    if (settled.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Lunas (${settled.size})") }
                        items(settled, key = { it.id }) { debt ->
                            DebtCard(
                                debt = debt,
                                paymentCount = payments.count { it.debtId == debt.id },
                                hideAmounts = hideAmounts,
                                onPay = null,
                                onEdit = null,
                                onDelete = { deleteTarget = debt }
                            )
                        }
                    }
                    if (cancelled.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Dibatalkan (${cancelled.size})") }
                        items(cancelled, key = { it.id }) { debt ->
                            DebtCard(
                                debt = debt,
                                paymentCount = 0,
                                hideAmounts = hideAmounts,
                                onPay = null,
                                onEdit = null,
                                onDelete = null
                            )
                        }
                    }
                }
            }
        }
    )

    if (showCreate) {
        DebtCreateDialog(
            accounts = accounts,
            onDismiss = { showCreate = false },
            onConfirm = { dir, name, principal, accountId, rateBps, minPay, due, notes, cashMove, onDone ->
                onCreateDebt(dir, name, principal, accountId, rateBps, minPay, 1, due, notes, cashMove, onDone)
            },
            onSuccess = { showCreate = false }
        )
    }

    paymentTarget?.let { debt ->
        DebtPaymentDialog(
            debt = debt,
            accounts = accounts,
            hideAmounts = hideAmounts,
            onDismiss = { paymentTarget = null },
            onConfirm = { principal, interest, accountId, notes, onDone ->
                onRecordPayment(debt.id, principal, interest, accountId, notes, onDone)
            },
            onSuccess = { paymentTarget = null }
        )
    }

    editTarget?.let { debt ->
        DebtPlanEditDialog(
            debt = debt,
            onDismiss = { editTarget = null },
            onConfirm = { rateBps, minPay, priority, dueMillis, notes ->
                onUpdatePlan(debt.id, rateBps, minPay, priority, dueMillis, notes)
                editTarget = null
            }
        )
    }

    cancelTarget?.let { debt ->
        FinoraConfirmDialog(
            title = "Batalkan Utang",
            message = "Batalkan '${debt.counterpartyName}'? Transaksi awal akan di-void (saldo dikembalikan, riwayat tetap tersimpan). " +
                "Hanya bisa jika belum ada pembayaran sama sekali; utang yang sudah memiliki riwayat pembayaran ditolak.",
            confirmLabel = "Batalkan Utang",
            isDestructive = true,
            onConfirm = {
                onCancelDebt(debt.id)
                cancelTarget = null
            },
            onDismiss = { cancelTarget = null }
        )
    }

    deleteTarget?.let { debt ->
        FinoraConfirmDialog(
            title = "Hapus Catatan",
            message = "Hapus '${debt.counterpartyName}'? Hanya dapat dihapus jika belum ada pembayaran/transaksi terkait.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = {
                onDeleteDebt(debt.id)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

private fun DebtEntity.remainingPrincipal(): Long =
    (principalAmount - paidPrincipalAmount).coerceAtLeast(0L)

@Composable
private fun DebtCard(
    debt: DebtEntity,
    paymentCount: Int,
    hideAmounts: Boolean,
    onPay: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    val colors = FinoraTheme.colors
    val remaining = debt.remainingPrincipal()
    val isBorrowed = debt.direction == DebtDirection.BORROWED
    val directionLabel = if (isBorrowed) "Utang" else "Piutang"
    val dueText = debt.dueDateMillis?.let { " · Jatuh tempo ${Formatters.formatDateId(it)}" } ?: ""

    FinoraCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        debt.counterpartyName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1
                    )
                    Text(
                        "$directionLabel · ${InterestRateParser.formatBpsAsPercent(debt.annualInterestRateBps)} p.a.$dueText",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
                FinoraStatusBadge(
                    label = if (com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(debt)) "Dibatalkan" else if (debt.isSettled) "Lunas" else directionLabel,
                    color = if (com.finora.finance.domain.engine.DebtCancelPolicy.isCancelled(debt)) colors.onSurfaceVariant else if (debt.isSettled) colors.success else if (isBorrowed) colors.expense else colors.income,
                    icon = if (isBorrowed) Icons.Rounded.TrendingDown else Icons.Rounded.TrendingUp
                )
            }
            Text(
                "Sisa Pokok: ${Formatters.formatIdr(remaining, hideAmounts)}",
                style = MaterialTheme.typography.titleMedium.tabularNumeric(),
                color = if (isBorrowed) colors.expense else colors.income
            )
            Text(
                "Pokok ${Formatters.formatIdr(debt.principalAmount, hideAmounts)} · Dibayar ${Formatters.formatIdr(debt.paidPrincipalAmount, hideAmounts)} · Bunga ${Formatters.formatIdr(debt.interestPaidOrReceived, hideAmounts)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
            Text(
                "$paymentCount pembayaran tercatat" + if (debt.notes.isNotBlank()) " · ${debt.notes}" else "",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onPay != null) {
                    OutlinedButton(onClick = onPay, modifier = Modifier.weight(1f)) { Text("Bayar") }
                }
                if (onEdit != null) {
                    OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f)) { Text("Ubah") }
                }
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("Hapus", color = colors.error) }
                }
            }
        }
    }
}

@Composable
private fun DebtCreateDialog(
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onConfirm: (
        DebtDirection,
        String,
        Long,
        String,
        Long,
        Long?,
        Long?,
        String,
        Boolean,
        (Result<DebtEntity>) -> Unit
    ) -> Unit,
    onSuccess: () -> Unit
) {
    val activeAccounts = accounts.filter { it.isActive && !it.isArchived }
    var direction by remember { mutableStateOf(DebtDirection.BORROWED) }
    var name by remember { mutableStateOf("") }
    var principalDigits by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf(activeAccounts.firstOrNull()?.id) }
    var ratePercent by remember { mutableStateOf("") }
    var minPayDigits by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var dueMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var recordCash by remember { mutableStateOf(true) }
    var formError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Catat Utang / Piutang") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                FinoraChipRow(
                    items = listOf("BORROWED" to "Utang (Saya Pinjam)", "LENT" to "Piutang (Saya Pinjamkan)"),
                    selectedKey = direction.name,
                    onSelect = { direction = if (it == "LENT") DebtDirection.LENT else DebtDirection.BORROWED }
                )
                FinoraTextField(value = name, onValueChange = { name = it }, label = "Nama Pihak Terkait")
                FinoraAmountField(rawDigits = principalDigits, onDigitsChange = { principalDigits = it }, label = "Pokok (IDR)")
                if (activeAccounts.isEmpty()) {
                    Text(
                        "Belum ada akun aktif. Buat akun terlebih dahulu di menu Akun.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FinoraTheme.colors.error
                    )
                } else {
                    AccountDropdownSelector(
                        label = "Akun Kas Terkait",
                        accounts = activeAccounts,
                        selectedAccountId = accountId,
                        onSelect = { accountId = it }
                    )
                }
                FinoraTextField(
                    value = ratePercent,
                    onValueChange = { input -> ratePercent = input.filter { it.isDigit() || it == '.' || it == ',' }.take(6) },
                    label = "Bunga Tahunan (%)",
                    supportingText = "Kosongkan jika tanpa bunga"
                )
                FinoraAmountField(rawDigits = minPayDigits, onDigitsChange = { minPayDigits = it }, label = "Cicilan Minimum (opsional)")
                FinoraDateField(label = "Jatuh Tempo (opsional)", dateMillis = dueMillis, onDateChange = { dueMillis = it })
                FinoraTextField(value = notes, onValueChange = { notes = it }, label = "Catatan", singleLine = false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = recordCash, onCheckedChange = { recordCash = it })
                    Text("Catat arus kas awal (pokok)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                }
                formError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.error)
                }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = name.isNotBlank() && (principalDigits.toLongOrNull() ?: 0L) > 0L && accountId != null,
                onClick = {
                    val principal = principalDigits.toLongOrNull() ?: 0L
                    val rateResult = if (ratePercent.isBlank()) {
                        InterestRateParser.Result.Valid(0L)
                    } else {
                        InterestRateParser.parsePercentToBps(ratePercent)
                    }
                    val rateBps = when (rateResult) {
                        is InterestRateParser.Result.Valid -> rateResult.bps
                        is InterestRateParser.Result.Invalid -> {
                            formError = rateResult.reason
                            return@FinoraPrimaryButton
                        }
                    }
                    formError = null
                    onConfirm(
                        direction,
                        name.trim(),
                        principal,
                        accountId!!,
                        rateBps,
                        minPayDigits.toLongOrNull()?.takeIf { it > 0L },
                        dueMillis,
                        notes.trim(),
                        recordCash
                    ) { result ->
                        result.onSuccess { onSuccess() }
                            .onFailure { err ->
                                formError = err.message ?: "Gagal menyimpan catatan utang."
                            }
                    }
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}

@Composable
private fun DebtPaymentDialog(
    debt: DebtEntity,
    accounts: List<AccountEntity>,
    hideAmounts: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Long, Long, String?, String, (Result<DebtPaymentEntity>) -> Unit) -> Unit,
    onSuccess: () -> Unit
) {
    val activeAccounts = accounts.filter { it.isActive && !it.isArchived }
    val remaining = debt.remainingPrincipal()
    var principalDigits by remember { mutableStateOf("") }
    var interestDigits by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf(debt.accountId) }
    var notes by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bayar ${debt.counterpartyName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                Text(
                    "Sisa pokok: ${Formatters.formatIdr(remaining, hideAmounts)}",
                    style = MaterialTheme.typography.bodyMedium
                )
                FinoraAmountField(rawDigits = principalDigits, onDigitsChange = { principalDigits = it }, label = "Pembayaran Pokok (IDR)")
                FinoraAmountField(rawDigits = interestDigits, onDigitsChange = { interestDigits = it }, label = "Pembayaran Bunga/biaya (IDR)")
                if (activeAccounts.isNotEmpty()) {
                    AccountDropdownSelector(
                        label = "Akun Pembayaran",
                        accounts = activeAccounts,
                        selectedAccountId = accountId.ifBlank { activeAccounts.first().id },
                        onSelect = { accountId = it }
                    )
                }
                FinoraTextField(value = notes, onValueChange = { notes = it }, label = "Catatan")
                formError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.error)
                }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Catat Pembayaran",
                enabled = (principalDigits.toLongOrNull() ?: 0L) >= 0L &&
                    (interestDigits.toLongOrNull() ?: 0L) >= 0L &&
                    ((principalDigits.toLongOrNull() ?: 0L) + (interestDigits.toLongOrNull() ?: 0L)) > 0L,
                onClick = {
                    val principal = principalDigits.toLongOrNull() ?: 0L
                    val interest = interestDigits.toLongOrNull() ?: 0L
                    formError = null
                    onConfirm(principal, interest, accountId.ifBlank { null }, notes.trim()) { res ->
                        res.onSuccess { onSuccess() }
                            .onFailure { err -> formError = err.message ?: "Gagal mencatat pembayaran." }
                    }
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}

@Composable
private fun DebtPlanEditDialog(
    debt: DebtEntity,
    onDismiss: () -> Unit,
    onConfirm: (Long, Long?, Int, Long?, String) -> Unit
) {
    var rateText by remember { mutableStateOf(InterestRateParser.formatBpsAsPercent(debt.annualInterestRateBps).removeSuffix("%")) }
    var minPayDigits by remember { mutableStateOf(debt.minimumMonthlyPayment?.toString() ?: "") }
    var priorityText by remember { mutableStateOf(debt.payoffPriorityOrder.toString()) }
    var dueMillis by remember { mutableLongStateOf(debt.dueDateMillis ?: System.currentTimeMillis()) }
    var notes by remember { mutableStateOf(debt.notes) }
    var rateError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ubah Rencana ${debt.counterpartyName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                FinoraTextField(
                    value = rateText,
                    onValueChange = { input -> rateText = input.filter { it.isDigit() || it == '.' || it == ',' }.take(6); rateError = null },
                    label = "Bunga Tahunan (%)",
                    errorText = rateError
                )
                FinoraAmountField(rawDigits = minPayDigits, onDigitsChange = { minPayDigits = it }, label = "Cicilan Minimum (IDR)")
                FinoraTextField(
                    value = priorityText,
                    onValueChange = { input -> priorityText = input.filter(Char::isDigit).take(2) },
                    label = "Urutan Prioritas (1 = utama)"
                )
                FinoraDateField(label = "Jatuh Tempo", dateMillis = dueMillis, onDateChange = { dueMillis = it })
                FinoraTextField(value = notes, onValueChange = { notes = it }, label = "Catatan", singleLine = false)
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                onClick = {
                    when (val rateResult = InterestRateParser.parsePercentToBps(rateText)) {
                        is InterestRateParser.Result.Invalid -> rateError = rateResult.reason
                        is InterestRateParser.Result.Valid -> {
                            rateError = null
                            val priority = priorityText.toIntOrNull()?.coerceAtLeast(1) ?: 1
                            onConfirm(rateResult.bps, minPayDigits.toLongOrNull()?.takeIf { it > 0L }, priority, dueMillis, notes.trim())
                        }
                    }
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}
