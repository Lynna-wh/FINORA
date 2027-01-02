package com.finora.finance.ui.modules

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.data.local.RecurringTransactionEntity
import com.finora.finance.data.local.ReminderEntity
import com.finora.finance.data.local.SubscriptionBillEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.domain.model.RecurrenceFrequency
import com.finora.finance.domain.model.TransactionType
import com.finora.finance.ui.components.*

/**
 * M13: Notifications & Reminders, plus M23 notification preference surface.
 */
@Composable
fun NotificationsScreen(
    notificationsEnabled: Boolean,
    hideAmounts: Boolean,
    reminders: List<ReminderEntity>,
    recurring: List<RecurringTransactionEntity>,
    subscriptions: List<SubscriptionBillEntity>,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onSetNotificationsEnabled: (Boolean) -> Unit,
    onSaveReminder: (ReminderEntity, (Result<ReminderEntity>) -> Unit) -> Unit,
    onCompleteReminder: (String, Boolean) -> Unit,
    onDeleteReminder: (String) -> Unit,
    onSaveRecurring: (RecurringTransactionEntity, (Result<RecurringTransactionEntity>) -> Unit) -> Unit,
    onSetRecurringActive: (String, Boolean) -> Unit,
    onDeleteRecurring: (String) -> Unit,
    onProcessDueRecurring: () -> Unit,
    onSnoozeSubscription: (String, String, Long) -> Unit,
    onRefreshWidgets: () -> Unit,
    onDismissOperation: () -> Unit
) {
    val context = LocalContext.current
    var permissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionGranted = granted
    }
    var showReminderDialog by remember { mutableStateOf(false) }
    var showRecurringDialog by remember { mutableStateOf(false) }
    var deleteReminderTarget by remember { mutableStateOf<ReminderEntity?>(null) }
    var deleteRecurringTarget by remember { mutableStateOf<RecurringTransactionEntity?>(null) }
    val colors = FinoraTheme.colors

    FinoraScreen(
        title = "Notifikasi & Pengingat",
        subtitle = "${reminders.count { !it.isCompleted }} pengingat aktif",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        actions = {
            IconButton(onClick = onRefreshWidgets) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Perbarui Widget")
            }
        },
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "nt_settings") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Preferensi Notifikasi")
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Notifikasi Aktif", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "Pengingat tagihan, jadwal berulang, dan aksi notifikasi.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant
                                    )
                                }
                                Switch(checked = notificationsEnabled, onCheckedChange = onSetNotificationsEnabled)
                            }
                            if (!permissionGranted) {
                                Surface(shape = MaterialTheme.shapes.medium, color = colors.warning.copy(alpha = 0.16f)) {
                                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Izin notifikasi belum diberikan.", style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = {
                                            if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }) { Text("Minta Izin") }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "nt_reminder_header") {
                    FinoraSectionHeader(title = "Pengingat", actionLabel = "Tambah", onAction = { showReminderDialog = true })
                }
                if (reminders.isEmpty()) {
                    item { FinoraEmptyState(title = "Belum ada pengingat", description = "Tambahkan pengingat tagihan atau tujuan keuangan.", icon = Icons.Rounded.NotificationsNone) }
                } else {
                    items(reminders, key = { it.id }) { rem ->
                        FinoraCard {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(rem.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    FinoraStatusBadge(
                                        label = if (rem.isCompleted) "Selesai" else "Aktif",
                                        color = if (rem.isCompleted) colors.success else colors.secondary,
                                        icon = if (rem.isCompleted) Icons.Rounded.CheckCircle else Icons.Rounded.Schedule
                                    )
                                }
                                Text(
                                    "${rem.kind} · ${Formatters.formatDateId(rem.dueDateMillis)}" +
                                        (rem.amount?.let { " · ${Formatters.formatIdr(it, hideAmounts)}" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { onCompleteReminder(rem.id, !rem.isCompleted) }) {
                                        Text(if (rem.isCompleted) "Buka Ulang" else "Selesaikan")
                                    }
                                    TextButton(onClick = { deleteReminderTarget = rem }) { Text("Hapus", color = colors.error) }
                                }
                            }
                        }
                    }
                }

                item(key = "nt_recurring_header") {
                    FinoraSectionHeader(
                        title = "Jadwal Berulang",
                        actionLabel = "Tambah",
                        onAction = { showRecurringDialog = true }
                    )
                }
                item(key = "nt_recurring_process") {
                    OutlinedButton(onClick = onProcessDueRecurring, modifier = Modifier.fillMaxWidth()) {
                        Text("Proses Jadwal yang Jatuh Tempo")
                    }
                }
                if (recurring.isEmpty()) {
                    item { FinoraEmptyState(title = "Belum ada jadwal berulang", description = "Otomatiskan transaksi rutin bulanan/mingguan.", icon = Icons.Rounded.Autorenew) }
                } else {
                    items(recurring, key = { it.id }) { rec ->
                        FinoraCard {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(rec.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    FinoraStatusBadge(
                                        label = if (rec.isActive) "Aktif" else "Dijeda",
                                        color = if (rec.isActive) colors.success else colors.disabled,
                                        icon = Icons.Rounded.Autorenew
                                    )
                                }
                                Text(
                                    "${rec.type.name} · ${rec.frequency.name} · ${Formatters.formatIdr(rec.amount, hideAmounts)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                Text(
                                    "Jadwal berikutnya: ${Formatters.formatDateId(rec.nextRunMillis)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { onSetRecurringActive(rec.id, !rec.isActive) }) {
                                        Text(if (rec.isActive) "Jeda" else "Aktifkan")
                                    }
                                    TextButton(onClick = { deleteRecurringTarget = rec }) { Text("Hapus", color = colors.error) }
                                }
                            }
                        }
                    }
                }

                if (subscriptions.isNotEmpty()) {
                    item { FinoraSectionHeader(title = "Tagihan dengan Pengingat") }
                    items(subscriptions.filter { it.isActive }, key = { "sub-${it.id}" }) { sub ->
                        FinanceSummaryCard(
                            label = sub.name,
                            value = Formatters.formatIdr(sub.amount, hideAmounts),
                            sublabel = "Jatuh tempo ${Formatters.formatDateId(PlanningEngine.effectiveDueMillis(sub))} · ${sub.cycle.name}"
                        )
                    }
                }
                item(key = "nt_actions_info") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FinoraSectionHeader(title = "Aksi Notifikasi (M23)")
                            Text(
                                "Aksi 'Tandai Lunas' dan 'Tunda 24 jam' pada notifikasi diproses idempoten oleh NotificationActionReceiver dan tercatat pada buku besar setelah dikonfirmasi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = {
                                    subscriptions.firstOrNull { it.isActive }?.let { first ->
                                        onSnoozeSubscription("SUBSCRIPTION", first.id, 24L)
                                    }
                                },
                                enabled = subscriptions.any { it.isActive },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Tunda Tagihan Aktif 24 Jam") }
                        }
                    }
                }
            }
        }
    )

    if (showReminderDialog) {
        ReminderEditDialog(
            onDismiss = { showReminderDialog = false },
            onConfirm = { reminder ->
                onSaveReminder(reminder) { res ->
                    res.onSuccess { showReminderDialog = false }
                }
            }
        )
    }

    if (showRecurringDialog) {
        RecurringCreateDialog(
            accounts = accounts,
            categories = categories,
            onDismiss = { showRecurringDialog = false },
            onConfirm = { rec ->
                onSaveRecurring(rec) { res ->
                    res.onSuccess { showRecurringDialog = false }
                }
            }
        )
    }

    deleteReminderTarget?.let { rem ->
        FinoraConfirmDialog(
            title = "Hapus Pengingat",
            message = "Hapus '${rem.title}'?",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = { onDeleteReminder(rem.id); deleteReminderTarget = null },
            onDismiss = { deleteReminderTarget = null }
        )
    }

    deleteRecurringTarget?.let { rec ->
        FinoraConfirmDialog(
            title = "Hapus Jadwal Berulang",
            message = "Hapus '${rec.title}'? Riwayat transaksi yang sudah dibuat tetap tersimpan.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = { onDeleteRecurring(rec.id); deleteRecurringTarget = null },
            onDismiss = { deleteRecurringTarget = null }
        )
    }
}

@Composable
private fun ReminderEditDialog(
    onDismiss: () -> Unit,
    onConfirm: (ReminderEntity) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("TAGIHAN") }
    var amountDigits by remember { mutableStateOf("") }
    var dueMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isEnabled by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah Pengingat") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                FinoraTextField(value = title, onValueChange = { title = it }, label = "Judul Pengingat")
                Text("Jenis", style = MaterialTheme.typography.labelMedium)
                FinoraChipRow(
                    items = listOf("TAGIHAN" to "Tagihan", "TABUNGAN" to "Tabungan", "UTANG" to "Utang", "LAINNYA" to "Lainnya"),
                    selectedKey = kind,
                    onSelect = { kind = it }
                )
                FinoraAmountField(rawDigits = amountDigits, onDigitsChange = { amountDigits = it }, label = "Nominal (opsional)")
                FinoraDateField(label = "Tanggal Pengingat", dateMillis = dueMillis, onDateChange = { dueMillis = it })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isEnabled, onCheckedChange = { isEnabled = it })
                    Text("Aktif", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = title.isNotBlank(),
                onClick = {
                    val now = System.currentTimeMillis()
                    onConfirm(
                        ReminderEntity(
                            id = "rem-" + java.util.UUID.randomUUID().toString().take(8),
                            title = title.trim(),
                            kind = kind,
                            dueDateMillis = dueMillis,
                            amount = amountDigits.toLongOrNull()?.takeIf { it > 0L },
                            isEnabled = isEnabled,
                            createdAt = now
                        )
                    )
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}

@Composable
private fun RecurringCreateDialog(
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onConfirm: (RecurringTransactionEntity) -> Unit
) {
    val activeAccounts = accounts.filter { it.isActive && !it.isArchived }
    var title by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(TransactionType.EXPENSE) }
    var amountDigits by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf(activeAccounts.firstOrNull()?.id) }
    var categoryId by remember { mutableStateOf<String?>(null) }
    var frequency by remember { mutableStateOf(RecurrenceFrequency.MONTHLY) }
    var nextRun by remember { mutableLongStateOf(System.currentTimeMillis()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah Jadwal Berulang") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                FinoraTextField(value = title, onValueChange = { title = it }, label = "Judul Jadwal")
                FinoraChipRow(
                    items = listOf("EXPENSE" to "Keluar", "INCOME" to "Masuk"),
                    selectedKey = type.name,
                    onSelect = { key ->
                        type = if (key == "INCOME") TransactionType.INCOME else TransactionType.EXPENSE
                        categoryId = null // a category of the other kind must not stay selected invisibly
                    }
                )
                FinoraAmountField(rawDigits = amountDigits, onDigitsChange = { amountDigits = it }, label = "Nominal (IDR)")
                if (activeAccounts.isEmpty()) {
                    Text("Belum ada akun aktif.", style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.error)
                } else {
                    AccountDropdownSelector(label = "Akun", accounts = activeAccounts, selectedAccountId = accountId, onSelect = { accountId = it })
                }
                CategoryDropdownSelector(
                    label = "Kategori",
                    categories = categories,
                    selectedCategoryId = categoryId,
                    onSelect = { categoryId = it },
                    allowNone = true,
                    kind = if (type == TransactionType.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE
                )
                FinoraChipRow(
                    items = RecurrenceFrequency.entries.filter { it != RecurrenceFrequency.CUSTOM }.map { it.name to it.name },
                    selectedKey = frequency.name,
                    onSelect = { key -> RecurrenceFrequency.entries.firstOrNull { it.name == key }?.let { frequency = it } }
                )
                FinoraDateField(label = "Jadwal Berikutnya", dateMillis = nextRun, onDateChange = { nextRun = it })
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = title.isNotBlank() && (amountDigits.toLongOrNull() ?: 0L) > 0L && accountId != null,
                onClick = {
                    onConfirm(
                        RecurringTransactionEntity(
                            id = "rec-" + java.util.UUID.randomUUID().toString().take(8),
                            title = title.trim(),
                            type = type,
                            amount = amountDigits.toLongOrNull() ?: 0L,
                            accountId = accountId!!,
                            categoryId = categoryId,
                            frequency = frequency,
                            nextRunMillis = nextRun,
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}
