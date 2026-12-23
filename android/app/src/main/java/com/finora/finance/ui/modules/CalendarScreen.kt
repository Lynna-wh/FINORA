package com.finora.finance.ui.modules

import androidx.compose.foundation.BorderStroke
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
import com.finora.finance.data.local.CalendarCustomEventEntity
import com.finora.finance.data.local.DebtEntity
import com.finora.finance.data.local.RecurringTransactionEntity
import com.finora.finance.data.local.ReminderEntity
import com.finora.finance.data.local.SubscriptionBillEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.CalendarEventItem
import com.finora.finance.domain.model.CalendarEventSource
import com.finora.finance.ui.components.*
import java.time.Instant
import java.time.YearMonth
import java.time.ZonedDateTime

/**
 * M17: Financial Calendar Screen.
 */
@Composable
fun FinancialCalendarScreen(
    transactions: List<TransactionEntity>,
    subscriptions: List<SubscriptionBillEntity>,
    recurring: List<RecurringTransactionEntity>,
    debts: List<DebtEntity>,
    reminders: List<ReminderEntity>,
    customEvents: List<CalendarCustomEventEntity>,
    operationState: UiOperationState,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onSaveCustomEvent: (CalendarCustomEventEntity, (Result<CalendarCustomEventEntity>) -> Unit) -> Unit,
    onCompleteCustomEvent: (String, Boolean) -> Unit,
    onDeleteCustomEvent: (String) -> Unit,
    onDismissOperation: () -> Unit
) {
    val zone = PlanningEngine.jakartaZone()
    var visibleMonth by remember { mutableStateOf(YearMonth.now(zone)) }
    var selectedDayKey by remember { mutableStateOf(PlanningEngine.jakartaDayKey(System.currentTimeMillis())) }
    var showAddEvent by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<CalendarCustomEventEntity?>(null) }

    val monthStart = visibleMonth.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val monthEnd = visibleMonth.atEndOfMonth().atTime(23, 59, 59).atZone(zone).toInstant().toEpochMilli()

    val events = remember(
        transactions, subscriptions, recurring, debts, reminders, customEvents, monthStart, monthEnd
    ) {
        PlanningEngine.buildFinancialCalendarEvents(
            transactions = transactions,
            subscriptions = subscriptions,
            recurring = recurring,
            debts = debts,
            reminders = reminders,
            customEvents = customEvents,
            startMillis = monthStart,
            endMillis = monthEnd
        )
    }
    val eventsByDay = events.groupBy { it.dayKey }
    val selectedEvents = eventsByDay[selectedDayKey].orEmpty()

    FinoraScreen(
        title = "Kalender Keuangan",
        subtitle = "Agenda keuangan bulanan (Asia/Jakarta)",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = {
            FinoraFab(onClick = { showAddEvent = true }, contentDescription = "Tambah Agenda")
        },
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "cal_month_nav") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { visibleMonth = visibleMonth.minusMonths(1) }) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = "Bulan sebelumnya")
                        }
                        Text(visibleMonth.toString(), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { visibleMonth = visibleMonth.plusMonths(1) }) {
                            Icon(Icons.Rounded.ChevronRight, contentDescription = "Bulan berikutnya")
                        }
                    }
                }
                item(key = "cal_grid") {
                    CalendarMonthGrid(
                        month = visibleMonth,
                        eventsByDay = eventsByDay,
                        selectedDayKey = selectedDayKey,
                        onSelectDay = { selectedDayKey = it }
                    )
                }
                item(key = "cal_selected_header") {
                    FinoraSectionHeader(
                        title = "Agenda $selectedDayKey (${selectedEvents.size})",
                        actionLabel = if (selectedEvents.isEmpty()) null else "${selectedEvents.size} item",
                        onAction = null
                    )
                }
                if (selectedEvents.isEmpty()) {
                    item(key = "cal_selected_empty") {
                        FinoraEmptyState(
                            title = "Tidak ada agenda",
                            description = "Pilih tanggal lain atau tambahkan agenda baru.",
                            icon = Icons.Rounded.EventNote
                        )
                    }
                } else {
                    items(selectedEvents, key = { it.id }) { ev ->
                        CalendarEventCard(
                            ev = ev,
                            hideAmounts = hideAmounts,
                            onToggleComplete = {
                                if (ev.source == CalendarEventSource.CUSTOM && ev.relatedEntityId != null) {
                                    onCompleteCustomEvent(ev.relatedEntityId, !ev.isCompleted)
                                }
                            },
                            onDelete = if (ev.source == CalendarEventSource.CUSTOM) {
                                {
                                    customEvents.firstOrNull { it.id == ev.relatedEntityId }?.let { deleteTarget = it }
                                }
                            } else null
                        )
                    }
                }
                item { FinoraSectionHeader(title = "Ringkasan Bulan ${visibleMonth}") }
                item(key = "cal_month_summary") {
                    val inflow = events.filter { it.isInflow && it.amount != null }.sumOf { it.amount ?: 0L }
                    val outflow = events.filter { !it.isInflow && it.amount != null }.sumOf { it.amount ?: 0L }
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(label = "Total Masuk Terjadwal", value = Formatters.formatIdr(inflow, hideAmounts), valueColor = FinoraTheme.colors.income)
                        FinanceSummaryCard(label = "Total Keluar Terjadwal", value = Formatters.formatIdr(outflow, hideAmounts), valueColor = FinoraTheme.colors.expense)
                    }
                }
            }
        }
    )

    if (showAddEvent) {
        CalendarEventDialog(
            defaultDayKey = selectedDayKey,
            onDismiss = { showAddEvent = false },
            onConfirm = { event ->
                onSaveCustomEvent(event) { res -> res.onSuccess { showAddEvent = false } }
            }
        )
    }

    deleteTarget?.let { target ->
        FinoraConfirmDialog(
            title = "Hapus Agenda",
            message = "Hapus agenda '${target.title}'?",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = { onDeleteCustomEvent(target.id); deleteTarget = null },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun CalendarMonthGrid(
    month: YearMonth,
    eventsByDay: Map<String, List<CalendarEventItem>>,
    selectedDayKey: String,
    onSelectDay: (String) -> Unit
) {
    val colors = FinoraTheme.colors
    val firstDayOffset = (month.atDay(1).dayOfWeek.value + 6) % 7 // Monday-first grid
    val cells = firstDayOffset + month.lengthOfMonth()
    val rowCount = (cells + 6) / 7
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min").forEach {
                Text(
                    it,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
        for (row in 0 until rowCount) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (col in 0 until 7) {
                    val dayNum = row * 7 + col - firstDayOffset + 1
                    if (dayNum in 1..month.lengthOfMonth()) {
                        val dayKey = "%04d-%02d-%02d".format(month.year, month.monthValue, dayNum)
                        val dayEvents = eventsByDay[dayKey].orEmpty()
                        val isSelected = dayKey == selectedDayKey
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .padding(2.dp)
                                .heightIn(min = 40.dp)
                                .clickable { onSelectDay(dayKey) },
                            shape = MaterialTheme.shapes.small,
                            color = if (isSelected) colors.primary else colors.surface,
                            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.4f))
                        ) {
                            Column(
                                modifier = Modifier.padding(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    "$dayNum",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isSelected) colors.onPrimary else colors.onSurface
                                )
                                if (dayEvents.isNotEmpty()) {
                                    Text(
                                        "${dayEvents.size}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSelected) colors.onPrimary else colors.secondary
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarEventCard(
    ev: CalendarEventItem,
    hideAmounts: Boolean,
    onToggleComplete: () -> Unit,
    onDelete: (() -> Unit)?
) {
    val colors = FinoraTheme.colors
    FinoraCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(ev.title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(
                    "${ev.source.name} · ${Formatters.formatDateId(ev.dateMillis)}" + if (ev.isCompleted) " · Selesai" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
            ev.amount?.let { amount ->
                Text(
                    Formatters.formatIdr(if (ev.isInflow) amount else -amount, hideAmounts),
                    style = MaterialTheme.typography.bodyMedium.tabularNumeric(),
                    color = if (ev.isInflow) colors.income else colors.expense
                )
            }
        }
        if (ev.source == CalendarEventSource.CUSTOM) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onToggleComplete) { Text(if (ev.isCompleted) "Buka Ulang" else "Selesaikan") }
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Hapus", color = colors.error) }
            }
        }
    }
}

@Composable
private fun CalendarEventDialog(
    defaultDayKey: String,
    onDismiss: () -> Unit,
    onConfirm: (CalendarCustomEventEntity) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("AGENDA") }
    var amountDigits by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var dateMillis by remember {
        mutableLongStateOf(
            runCatching {
                java.time.LocalDate.parse(defaultDayKey).atTime(9, 0)
                    .atZone(PlanningEngine.jakartaZone()).toInstant().toEpochMilli()
            }.getOrDefault(System.currentTimeMillis())
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah Agenda Kalender") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                FinoraTextField(value = title, onValueChange = { title = it }, label = "Judul Agenda")
                FinoraChipRow(
                    items = listOf("AGENDA" to "Agenda", "TAGIHAN" to "Tagihan", "PEMASUKAN" to "Pemasukan", "PENGELUARAN" to "Pengeluaran"),
                    selectedKey = kind,
                    onSelect = { kind = it }
                )
                FinoraAmountField(rawDigits = amountDigits, onDigitsChange = { amountDigits = it }, label = "Nominal (opsional)")
                FinoraDateField(label = "Tanggal", dateMillis = dateMillis, onDateChange = { dateMillis = it })
                FinoraTextField(value = notes, onValueChange = { notes = it }, label = "Catatan", singleLine = false)
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                enabled = title.isNotBlank(),
                onClick = {
                    onConfirm(
                        CalendarCustomEventEntity(
                            id = "cal-" + java.util.UUID.randomUUID().toString().take(8),
                            title = title.trim(),
                            dateMillis = dateMillis,
                            amount = amountDigits.toLongOrNull()?.takeIf { it > 0L },
                            kind = kind,
                            notes = notes.trim(),
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
            )
        },
        dismissButton = { FinoraTextButton(text = "Batal", onClick = onDismiss) }
    )
}
