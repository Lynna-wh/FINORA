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
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.TransactionDirection
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType
import com.finora.finance.ui.components.*

/**
 * M02: Transactions Management Screen with real create / refund / delete actions.
 */
@Composable
fun TransactionsScreen(
    transactions: List<TransactionEntity>,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    operationState: UiOperationState,
    hideAmounts: Boolean,
    quickTxType: String?,
    onClearQuickTxType: () -> Unit,
    onCreatePrimaryAccount: () -> Unit,
    onRecordTransaction: (TransactionEntity, (Result<TransactionEntity>) -> Unit) -> Unit,
    onRecordRefund: (String, Long, String, String, (Result<TransactionEntity>) -> Unit) -> Unit,
    onDeleteTransaction: (String) -> Unit,
    onUnvoidTransaction: (String) -> Unit,
    onDismissOperation: () -> Unit
) {
    var showCreate by remember { mutableStateOf(false) }
    var refundTarget by remember { mutableStateOf<TransactionEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<TransactionEntity?>(null) }
    var filterType by remember { mutableStateOf("ALL") }

    LaunchedEffect(quickTxType) {
        if (!quickTxType.isNullOrBlank()) {
            showCreate = true
        }
    }

    val accountNames = accounts.associate { it.id to it.name }
    val categoryNames = categories.associate { it.id to it.name }
    val visible = remember(transactions, filterType) {
        when (filterType) {
            "ALL" -> transactions
            "INFLOW" -> transactions.filter { it.type in TransactionDirection.INFLOW_TYPES }
            "OUTFLOW" -> transactions.filter { it.type in TransactionDirection.OUTFLOW_TYPES }
            "TRANSFER" -> transactions.filter { it.type in TransactionDirection.TRANSFER_TYPES }
            else -> transactions
        }
    }

    FinoraScreen(
        title = "Riwayat Transaksi",
        subtitle = "${visible.size} transaksi",
        onNavigateBack = null,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = { FinoraFab(onClick = { showCreate = true }, contentDescription = "Tambah Transaksi") },
        content = { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                Column(modifier = Modifier.padding(horizontal = FinoraSpacing.lg, vertical = FinoraSpacing.sm)) {
                    if (!quickTxType.isNullOrBlank()) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = FinoraTheme.colors.secondary.copy(alpha = 0.14f)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                Text("Aksi Cepat Widget: $quickTxType", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                                TextButton(onClick = onClearQuickTxType) { Text("Tutup") }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    FinoraChipRow(
                        items = listOf("ALL" to "Semua", "INFLOW" to "Masuk", "OUTFLOW" to "Keluar", "TRANSFER" to "Transfer"),
                        selectedKey = filterType,
                        onSelect = { filterType = it }
                    )
                }
                if (visible.isEmpty()) {
                    if (accounts.isEmpty()) {
                        FinoraEmptyState(
                            title = "Belum ada akun",
                            description = "Buat dompet utama terlebih dahulu sebelum mencatat transaksi.",
                            icon = Icons.Rounded.AccountBalanceWallet,
                            actionLabel = "Buat Akun Dompet Utama",
                            onAction = onCreatePrimaryAccount
                        )
                    } else {
                        FinoraEmptyState(
                            title = "Belum ada transaksi",
                            description = "Tambahkan transaksi pemasukan, pengeluaran, atau transfer.",
                            icon = Icons.Rounded.ReceiptLong
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(FinoraSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
                    ) {
                        items(visible, key = { it.id }) { tx ->
                            FinoraCard {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "${transactionTypeLabel(tx.type)} · ${Formatters.formatDateId(tx.dateMillis)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = FinoraTheme.colors.onSurfaceVariant
                                    )
                                    Text(
                                        Formatters.formatIdr(tx.amount, hideAmounts),
                                        style = MaterialTheme.typography.titleMedium.tabularNumeric(),
                                        color = if (TransactionDirection.isOutflow(tx.type)) FinoraTheme.colors.expense else FinoraTheme.colors.income
                                    )
                                    Text(tx.description, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                    val accLabel = accountNames[tx.accountId] ?: tx.accountId
                                    val destLabel = tx.destinationAccountId?.let { " → ${accountNames[it] ?: it}" }.orEmpty()
                                    val catLabel = tx.categoryId?.let { " · ${categoryNames[it] ?: it}" }.orEmpty()
                                    if (tx.status == TransactionStatus.VOIDED) {
                                        Text(
                                            "DIBATALKAN (VOID) · tidak dihitung dalam saldo, laporan, anggaran, dan proyeksi",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = FinoraTheme.colors.error
                                        )
                                    }
                                    Text(
                                        "$accLabel$destLabel$catLabel · ${tx.status.name}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = FinoraTheme.colors.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (tx.type == TransactionType.EXPENSE && tx.parentTransactionId == null && tx.status != TransactionStatus.REVERSED && tx.status != TransactionStatus.VOIDED) {
                                            TextButton(onClick = { refundTarget = tx }) { Text("Refund") }
                                        }
                                        if (tx.status == TransactionStatus.VOIDED) {
                                            TextButton(onClick = { onUnvoidTransaction(tx.id) }) { Text("Pulihkan") }
                                        } else if (tx.status != TransactionStatus.REVERSED) {
                                            TextButton(onClick = { deleteTarget = tx }) {
                                                Text("Batalkan (Void)", color = FinoraTheme.colors.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    )

    if (showCreate) {
        TransactionCreateDialog(
            accounts = accounts,
            categories = categories,
            initialType = quickTxType?.let { raw ->
                TransactionType.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
            } ?: TransactionType.EXPENSE,
            onDismiss = { showCreate = false; onClearQuickTxType() },
            onConfirm = { tx, done ->
                onRecordTransaction(tx) { res ->
                    res.onSuccess { showCreate = false; onClearQuickTxType() }
                    done(res)
                }
            }
        )
    }

    refundTarget?.let { parent ->
        RefundDialog(
            parent = parent,
            hideAmounts = hideAmounts,
            onDismiss = { refundTarget = null },
            onConfirm = { amount, accountId, notes, done ->
                onRecordRefund(parent.id, amount, accountId, notes) { res ->
                    res.onSuccess { refundTarget = null }
                    done(res)
                }
            }
        )
    }

    deleteTarget?.let { tx ->
        FinoraConfirmDialog(
            title = "Batalkan (Void) Transaksi",
            message = "Batalkan '${tx.description}' (${Formatters.formatIdr(tx.amount, hideAmounts)})? Transaksi tetap tersimpan dengan status VOID beserta riwayat audit dan refund tertaut, tetapi tidak lagi dihitung dalam saldo, laporan, anggaran, dan proyeksi. Dapat dipulihkan jika masih konsisten.",
            confirmLabel = "Void",
            isDestructive = true,
            onConfirm = { onDeleteTransaction(tx.id); deleteTarget = null },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun TransactionCreateDialog(
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    initialType: TransactionType,
    onDismiss: () -> Unit,
    onConfirm: (TransactionEntity, (Result<TransactionEntity>) -> Unit) -> Unit
) {
    val activeAccounts = accounts.filter { it.isActive && !it.isArchived }
    var type by remember { mutableStateOf(initialType) }
    var description by remember { mutableStateOf("") }
    var amountDigits by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf(activeAccounts.firstOrNull()?.id) }
    var destinationAccountId by remember { mutableStateOf<String?>(null) }
    var categoryId by remember { mutableStateOf<String?>(null) }
    var dateMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var notes by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }

    val supportedTypes = listOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.TRANSFER)
    if (type !in supportedTypes) type = TransactionType.EXPENSE

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah Transaksi") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                FinoraChipRow(
                    items = supportedTypes.map { it.name to when (it) {
                        TransactionType.EXPENSE -> "Keluar"
                        TransactionType.INCOME -> "Masuk"
                        else -> "Transfer"
                    } },
                    selectedKey = type.name,
                    onSelect = { key -> TransactionType.entries.firstOrNull { it.name == key }?.let { type = it } }
                )
                FinoraTextField(value = description, onValueChange = { description = it }, label = "Deskripsi")
                FinoraAmountField(rawDigits = amountDigits, onDigitsChange = { amountDigits = it }, label = "Nominal (IDR)")
                if (activeAccounts.isEmpty()) {
                    Text("Belum ada akun aktif.", style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.error)
                } else {
                    AccountDropdownSelector(label = "Akun Sumber", accounts = activeAccounts, selectedAccountId = accountId, onSelect = { accountId = it })
                }
                if (type == TransactionType.TRANSFER) {
                    AccountDropdownSelector(
                        label = "Akun Tujuan",
                        accounts = activeAccounts,
                        selectedAccountId = destinationAccountId,
                        onSelect = { destinationAccountId = it }
                    )
                } else if (type == TransactionType.EXPENSE) {
                    CategoryDropdownSelector(label = "Kategori", categories = categories, selectedCategoryId = categoryId, onSelect = { categoryId = it }, allowNone = true, kind = CategoryKind.EXPENSE)
                }
                FinoraDateField(label = "Tanggal", dateMillis = dateMillis, onDateChange = { dateMillis = it })
                FinoraTextField(value = notes, onValueChange = { notes = it }, label = "Catatan", singleLine = false)
                formError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.error) }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = description.isNotBlank() && (amountDigits.toLongOrNull() ?: 0L) > 0L && accountId != null &&
                    (type != TransactionType.TRANSFER || (destinationAccountId != null && destinationAccountId != accountId)),
                onClick = {
                    val now = System.currentTimeMillis()
                    val tx = TransactionEntity(
                        id = "tx-" + java.util.UUID.randomUUID().toString().take(10),
                        type = type,
                        status = TransactionStatus.POSTED,
                        amount = amountDigits.toLongOrNull() ?: 0L,
                        accountId = accountId!!,
                        destinationAccountId = if (type == TransactionType.TRANSFER) destinationAccountId else null,
                        categoryId = if (type == TransactionType.EXPENSE) categoryId else null,
                        description = description.trim(),
                        notes = notes.trim(),
                        dateMillis = dateMillis,
                        postingKey = "manual-${java.util.UUID.randomUUID().toString().take(12)}",
                        createdAt = now,
                        updatedAt = now
                    )
                    formError = null
                    onConfirm(tx) { res ->
                        res.onFailure { err -> formError = err.message ?: "Gagal menyimpan transaksi." }
                    }
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}

@Composable
private fun RefundDialog(
    parent: TransactionEntity,
    hideAmounts: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Long, String, String, (Result<TransactionEntity>) -> Unit) -> Unit
) {
    var digits by remember { mutableStateOf(parent.amount.toString()) }
    var accountId by remember { mutableStateOf(parent.accountId) }
    var notes by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Catat Refund") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                Text(
                    "Transaksi asal: ${parent.description} (${Formatters.formatIdr(parent.amount, hideAmounts)})",
                    style = MaterialTheme.typography.bodySmall
                )
                FinoraAmountField(rawDigits = digits, onDigitsChange = { digits = it }, label = "Nominal Refund (IDR)")
                FinoraTextField(value = notes, onValueChange = { notes = it }, label = "Catatan")
                formError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.error) }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan Refund",
                enabled = (digits.toLongOrNull() ?: 0L) in 1..parent.amount,
                onClick = {
                    formError = null
                    onConfirm(digits.toLongOrNull() ?: 0L, accountId, notes.trim()) { res ->
                        res.onFailure { err -> formError = err.message ?: "Gagal mencatat refund." }
                    }
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}
