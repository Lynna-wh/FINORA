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
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.*
import com.finora.finance.ui.components.*

/**
 * M03: Accounts & Wallets Management Screen.
 */
@Composable
fun AccountsScreen(
    accounts: List<AccountEntity>,
    hideAmounts: Boolean,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onCreateAccount: (String, AccountType, Long, Boolean) -> Unit,
    onUpdateAccount: (String, String, AccountType, Boolean, String) -> Unit,
    onArchiveAccount: (String, Boolean) -> Unit,
    onDeleteAccount: (String) -> Unit,
    onDismissOperation: () -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var accountToEdit by remember { mutableStateOf<AccountEntity?>(null) }
    val colors = FinoraTheme.colors

    FinoraScreen(
        title = "Dompet & Akun",
        subtitle = "${accounts.size} Akun Terdaftar",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = {
            FinoraFab(onClick = { showCreateDialog = true }, contentDescription = "Tambah Akun")
        }
    ) { padding ->
        if (accounts.isEmpty()) {
            FinoraEmptyState(
                title = "Belum ada akun",
                description = "Mulai dengan membuat akun kas atau bank untuk mencatat transaksi.",
                icon = Icons.Rounded.AccountBalanceWallet,
                actionLabel = "Buat Akun Pertama",
                onAction = { showCreateDialog = true },
                modifier = Modifier.padding(padding).padding(FinoraSpacing.lg)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                items(accounts.filter { !it.isArchived }, key = { it.id }) { acc ->
                    AccountItemCard(acc, hideAmounts, onClick = { accountToEdit = acc })
                }
                val archived = accounts.filter { it.isArchived }
                if (archived.isNotEmpty()) {
                    item {
                        FinoraSectionHeader(title = "Arsip (${archived.size})")
                    }
                    items(archived, key = { it.id }) { acc ->
                        AccountItemCard(acc, hideAmounts, onClick = { accountToEdit = acc }, alpha = 0.6f)
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AccountEditDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, type, bal, overdraft ->
                onCreateAccount(name, type, bal, overdraft)
                showCreateDialog = false
            }
        )
    }

    accountToEdit?.let { acc ->
        AccountEditDialog(
            account = acc,
            onDismiss = { accountToEdit = null },
            onConfirm = { name, type, _, overdraft ->
                onUpdateAccount(acc.id, name, type, overdraft, acc.description)
                accountToEdit = null
            },
            onArchive = { onArchiveAccount(acc.id, !acc.isArchived); accountToEdit = null },
            onDelete = { onDeleteAccount(acc.id); accountToEdit = null }
        )
    }
}

@Composable
private fun AccountItemCard(
    acc: AccountEntity,
    hideAmounts: Boolean,
    onClick: () -> Unit,
    alpha: Float = 1f
) {
    val colors = FinoraTheme.colors
    FinoraCard(
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        containerColor = colors.surface.copy(alpha = alpha)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = colors.primary.copy(alpha = 0.12f),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.AccountBalanceWallet, contentDescription = null, tint = colors.primary)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(acc.name, style = MaterialTheme.typography.titleMedium)
                Text(acc.type.name, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            Text(
                Formatters.formatIdr(acc.cachedBalance, hideAmounts),
                style = MaterialTheme.typography.titleMedium.tabularNumeric(),
                color = if (acc.cachedBalance < 0) colors.error else colors.onSurface
            )
        }
    }
}

@Composable
private fun AccountEditDialog(
    account: AccountEntity? = null,
    onDismiss: () -> Unit,
    onConfirm: (String, AccountType, Long, Boolean) -> Unit,
    onArchive: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    var name by remember { mutableStateOf(account?.name ?: "") }
    var type by remember { mutableStateOf(account?.type ?: AccountType.BANK) }
    var balanceDigits by remember { mutableStateOf(account?.openingBalance?.toString() ?: "0") }
    var allowOverdraft by remember { mutableStateOf(account?.allowOverdraft ?: false) }
    val isEdit = account != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isEdit) "Ubah Akun" else "Tambah Akun") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                FinoraTextField(value = name, onValueChange = { name = it }, label = "Nama Akun")

                Text("Tipe Akun", style = MaterialTheme.typography.labelMedium)
                FinoraChipRow(
                    items = AccountType.entries.map { it.name to it.name },
                    selectedKey = type.name,
                    onSelect = { type = AccountType.valueOf(it) }
                )

                if (!isEdit) {
                    FinoraAmountField(rawDigits = balanceDigits, onDigitsChange = { balanceDigits = it }, label = "Saldo Awal")
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = allowOverdraft, onCheckedChange = { allowOverdraft = it })
                    Text("Izinkan Saldo Negatif (Overdraft)", style = MaterialTheme.typography.bodySmall)
                }

                if (isEdit && onArchive != null) {
                    FinoraTextButton(
                        text = if (account?.isArchived == true) "Aktifkan Kembali" else "Arsipkan Akun",
                        onClick = onArchive
                    )
                }
                if (isEdit && onDelete != null) {
                    FinoraTextButton(
                        text = "Hapus Akun (Jika Kosong)",
                        onClick = onDelete,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                onClick = { onConfirm(name, type, balanceDigits.toLongOrNull() ?: 0L, allowOverdraft) },
                enabled = name.isNotBlank()
            )
        },
        dismissButton = {
            FinoraTextButton(text = "Batal", onClick = onDismiss)
        }
    )
}
