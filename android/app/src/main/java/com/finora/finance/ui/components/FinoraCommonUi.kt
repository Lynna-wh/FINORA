package com.finora.finance.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.Formatters
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType
import java.time.Instant
import java.time.ZoneId

@Composable
fun FinoraSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = FinoraTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.onBackground,
            modifier = Modifier.weight(1f)
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            FinoraTextButton(text = actionLabel, onClick = onAction)
        }
    }
}

@Composable
fun FinoraOperationBanner(
    state: UiOperationState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    when (state) {
        UiOperationState.Idle -> Unit
        is UiOperationState.InFlight -> {
            FinoraCard(
                modifier = modifier,
                containerColor = colors.surfaceVariant,
                contentPadding = PaddingValues(FinoraSpacing.md)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.secondary)
                    Text("Memproses: ${state.label}…", style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                }
            }
        }
        is UiOperationState.Success -> {
            FinoraCard(
                modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
                containerColor = colors.success.copy(alpha = 0.12f),
                contentPadding = PaddingValues(FinoraSpacing.md)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = colors.success)
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) { Text("Tutup") }
                }
            }
        }
        is UiOperationState.Error -> {
            FinoraCard(
                modifier = modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                containerColor = colors.error.copy(alpha = 0.12f),
                contentPadding = PaddingValues(FinoraSpacing.md)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
                ) {
                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = colors.error)
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) { Text("Tutup") }
                }
            }
        }
    }
}

@Composable
fun FinoraChipRow(
    items: List<Pair<String, String>>,
    selectedKey: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
    ) {
        items.forEach { (key, label) ->
            val selected = key == selectedKey
            FilterChip(
                selected = selected,
                onClick = { onSelect(key) },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = colors.primary,
                    selectedLabelColor = colors.onPrimary,
                    containerColor = colors.surfaceVariant,
                    labelColor = colors.onSurface
                ),
                border = BorderStroke(
                    1.dp,
                    if (selected) colors.secondary else colors.outline.copy(alpha = 0.5f)
                )
            )
        }
    }
}

@Composable
fun AccountDropdownSelector(
    label: String,
    accounts: List<AccountEntity>,
    selectedAccountId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    includeInactive: Boolean = false
) {
    val options = remember(accounts, includeInactive) {
        if (includeInactive) accounts else accounts.filter { it.isActive && !it.isArchived }
    }
    var expanded by remember { mutableStateOf(false) }
    val selected = options.firstOrNull { it.id == selectedAccountId }
    val colors = FinoraTheme.colors

    Box(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = selected?.name ?: if (options.isEmpty()) "Belum ada akun aktif" else "Pilih akun",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = {
                IconButton(onClick = { if (options.isNotEmpty()) expanded = true }) {
                    Icon(Icons.Rounded.ArrowDropDown, contentDescription = "Pilih $label")
                }
            },
            shape = MaterialTheme.shapes.small,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.secondary,
                unfocusedBorderColor = colors.outline
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = options.isNotEmpty(), role = Role.DropdownList) { expanded = true }
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { acc ->
                DropdownMenuItem(
                    text = {
                        Text("${acc.name} (${acc.type.name})")
                    },
                    onClick = {
                        onSelect(acc.id)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
fun CategoryDropdownSelector(
    label: String,
    categories: List<CategoryEntity>,
    selectedCategoryId: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    allowNone: Boolean = false,
    /** When set, only categories of this kind are offered (e.g. EXPENSE for an expense transaction). */
    kind: CategoryKind? = null
) {
    val activeCats = remember(categories, kind) { categories.filter { !it.isArchived && (kind == null || it.kind == kind) } }
    var expanded by remember { mutableStateOf(false) }
    val selected = activeCats.firstOrNull { it.id == selectedCategoryId }
    val colors = FinoraTheme.colors

    Box(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = selected?.name ?: if (allowNone) "Semua Kategori" else "Pilih kategori",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = {
                IconButton(onClick = { expanded = true }) {
                    Icon(Icons.Rounded.ArrowDropDown, contentDescription = "Pilih $label")
                }
            },
            shape = MaterialTheme.shapes.small,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.secondary,
                unfocusedBorderColor = colors.outline
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            if (allowNone) {
                DropdownMenuItem(
                    text = { Text("Semua Kategori") },
                    onClick = {
                        onSelect(null)
                        expanded = false
                    }
                )
            }
            activeCats.forEach { cat ->
                DropdownMenuItem(
                    text = { Text("${cat.name} · ${if (cat.kind.name == "INCOME") "Masuk" else "Keluar"}") },
                    onClick = {
                        onSelect(cat.id)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
fun FinoraDateField(
    label: String,
    dateMillis: Long,
    onDateChange: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var showPicker by remember { mutableStateOf(false) }
    val colors = FinoraTheme.colors
    OutlinedTextField(
        value = Formatters.formatDateId(dateMillis, "dd MMM yyyy"),
        onValueChange = {},
        readOnly = true,
        label = { Text(label) },
        trailingIcon = {
            IconButton(onClick = { showPicker = true }) {
                Icon(Icons.Rounded.CalendarMonth, contentDescription = "Pilih Tanggal")
            }
        },
        shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.secondary,
            unfocusedBorderColor = colors.outline
        ),
        modifier = modifier
            .fillMaxWidth()
            .clickable { showPicker = true }
    )

    if (showPicker) {
        @OptIn(ExperimentalMaterial3Api::class)
        val state = rememberDatePickerState(initialSelectedDateMillis = dateMillis)
        @OptIn(ExperimentalMaterial3Api::class)
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let { pickedUtc ->
                            val localDate = Instant.ofEpochMilli(pickedUtc).atZone(ZoneId.of("UTC")).toLocalDate()
                            val jakartaStart = localDate.atTime(12, 0).atZone(Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
                            onDateChange(jakartaStart)
                        }
                        showPicker = false
                    }
                ) { Text("Pilih") }
            },
            dismissButton = {
                TextButton(onClick = { showPicker = false }) { Text("Batal") }
            }
        ) {
            @OptIn(ExperimentalMaterial3Api::class)
            DatePicker(state = state)
        }
    }
}

@Composable
fun FinoraConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "Ya, Lanjutkan",
    isDestructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = FinoraTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (isDestructive) {
                    ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                } else {
                    ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary)
                }
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}

fun transactionTypeLabel(type: TransactionType): String = when (type) {
    TransactionType.OPENING_BALANCE -> "Saldo Awal"
    TransactionType.INCOME -> "Pemasukan"
    TransactionType.EXPENSE -> "Pengeluaran"
    TransactionType.REFUND -> "Refund"
    TransactionType.TRANSFER -> "Transfer"
    TransactionType.DEBT_BORROW -> "Pinjaman Masuk"
    TransactionType.DEBT_REPAY_PRINCIPAL -> "Cicil Pokok Utang"
    TransactionType.DEBT_INTEREST_PAID -> "Bunga Utang"
    TransactionType.DEBT_LEND -> "Beri Piutang"
    TransactionType.RECEIVABLE_REPAY_PRINCIPAL -> "Terima Pokok Piutang"
    TransactionType.RECEIVABLE_INTEREST_RECEIVED -> "Bunga Piutang"
    TransactionType.SAVINGS_ALLOCATION -> "Alokasi Tabungan"
    TransactionType.SAVINGS_TRANSFER -> "Transfer Tabungan"
    TransactionType.RECONCILIATION_ADJUSTMENT -> "Penyesuaian"
}

@Composable
fun TransactionItemCard(
    tx: TransactionEntity,
    accountName: String,
    destinationAccountName: String?,
    categoryName: String?,
    hideAmounts: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    val isInflow = tx.type in setOf(
        TransactionType.INCOME,
        TransactionType.REFUND,
        TransactionType.OPENING_BALANCE,
        TransactionType.DEBT_BORROW,
        TransactionType.RECEIVABLE_REPAY_PRINCIPAL,
        TransactionType.RECEIVABLE_INTEREST_RECEIVED
    ) || (tx.type == TransactionType.RECONCILIATION_ADJUSTMENT && tx.adjustmentSign >= 0)
    val isTransfer = tx.type == TransactionType.TRANSFER ||
        tx.type == TransactionType.SAVINGS_TRANSFER ||
        tx.type == TransactionType.SAVINGS_ALLOCATION

    val toneColor: Color = when {
        isTransfer -> colors.transfer
        isInflow -> colors.income
        else -> colors.expense
    }
    val icon: ImageVector = when {
        isTransfer -> Icons.AutoMirrored.Rounded.CompareArrows
        isInflow -> Icons.Rounded.ArrowDownward
        else -> Icons.Rounded.ArrowUpward
    }
    val signedAmountText = when {
        hideAmounts -> Formatters.formatIdr(tx.amount, hideAmounts = true)
        isTransfer -> Formatters.formatIdr(tx.amount, hideAmounts = false)
        isInflow -> Formatters.formatIdr(tx.amount, hideAmounts = false, showPlus = true)
        else -> Formatters.formatIdr(-tx.amount, hideAmounts = false)
    }

    FinoraCard(
        modifier = if (onClick != null) modifier.clickable(role = Role.Button, onClick = onClick) else modifier,
        contentPadding = PaddingValues(FinoraSpacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(toneColor.copy(alpha = 0.14f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = transactionTypeLabel(tx.type), tint = toneColor)
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = tx.description,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val accDetail = if (destinationAccountName != null) "$accountName → $destinationAccountName" else accountName
                val catPrefix = if (!categoryName.isNullOrBlank()) "$categoryName · " else ""
                Text(
                    text = "${transactionTypeLabel(tx.type)} · $catPrefix$accDetail",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = Formatters.formatDateId(tx.dateMillis),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                    if (tx.status != TransactionStatus.POSTED) {
                        FinoraStatusBadge(
                            label = tx.status.name,
                            color = if (tx.status == TransactionStatus.RECONCILED) colors.success else colors.warning,
                            icon = Icons.Rounded.Verified
                        )
                    }
                }
            }
            Text(
                text = signedAmountText,
                style = MaterialTheme.typography.titleSmall.tabularNumeric(),
                fontWeight = FontWeight.Bold,
                color = toneColor
            )
        }
    }
}
