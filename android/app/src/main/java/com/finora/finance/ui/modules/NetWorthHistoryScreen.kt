package com.finora.finance.ui.modules

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.FinancialPosition
import com.finora.finance.domain.model.NetWorthHistoryPoint
import com.finora.finance.ui.components.*

/**
 * M20: Net Worth History Screen.
 */
@Composable
fun NetWorthHistoryScreen(
    position: FinancialPosition,
    series: List<NetWorthHistoryPoint>,
    operationState: UiOperationState,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onCaptureSnapshot: () -> Unit,
    onDismissOperation: () -> Unit
) {
    val colors = FinoraTheme.colors
    val ordered = remember(series) { series.sortedBy { it.timestamp } }
    val maxAbs = remember(ordered) {
        ordered.maxOfOrNull { maxOf(kotlin.math.abs(it.netWorth), kotlin.math.abs(it.totalAssets)) }?.coerceAtLeast(1L) ?: 1L
    }

    FinoraScreen(
        title = "Riwayat Kekayaan Bersih",
        subtitle = "Aset − Liabilitas = Kekayaan Bersih",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        actions = {
            TextButton(onClick = onCaptureSnapshot) { Text("Rekam Snapshot") }
        },
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "nw_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(label = "Kekayaan Bersih Saat Ini", value = Formatters.formatIdr(position.netWorth, hideAmounts), valueColor = if (position.netWorth >= 0L) colors.income else colors.expense)
                        FinanceSummaryCard(label = "Total Aset", value = Formatters.formatIdr(position.totalAssets, hideAmounts), sublabel = "Kas ${Formatters.formatIdr(position.totalOwnedBalances, hideAmounts)} · Piutang ${Formatters.formatIdr(position.totalReceivables, hideAmounts)}")
                        FinanceSummaryCard(label = "Total Liabilitas", value = Formatters.formatIdr(position.totalLiabilities, hideAmounts), valueColor = colors.expense)
                    }
                }
                if (ordered.isEmpty()) {
                    item { FinoraEmptyState(title = "Belum ada riwayat", description = "Rekam snapshot bulanan untuk melacak tren kekayaan bersih.", icon = Icons.Rounded.ShowChart) }
                } else {
                    item { FinoraSectionHeader(title = "Tren Historis (${ordered.size} titik)") }
                    items(ordered, key = { it.periodKey + it.kind }) { point ->
                        NetWorthPointCard(point, maxAbs, hideAmounts)
                    }
                }
            }
        }
    )
}

@Composable
private fun NetWorthPointCard(point: NetWorthHistoryPoint, maxAbs: Long, hideAmounts: Boolean) {
    val colors = FinoraTheme.colors
    val ratio = (kotlin.math.abs(point.netWorth).toFloat() / maxAbs.toFloat()).coerceIn(0f, 1f)
    FinoraCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "${point.periodKey} · ${point.kind}" + if (point.isStale) " · STALE" else "",
                    style = MaterialTheme.typography.labelMedium
                )
                Text(
                    Formatters.formatIdr(point.netWorth, hideAmounts),
                    style = MaterialTheme.typography.bodyMedium.tabularNumeric(),
                    color = if (point.netWorth >= 0L) colors.income else colors.expense
                )
            }
            LinearProgressIndicator(
                progress = { ratio },
                modifier = Modifier.fillMaxWidth(),
                color = if (point.netWorth >= 0L) colors.income else colors.expense
            )
            Text(
                "Aset ${Formatters.formatIdr(point.totalAssets, hideAmounts)} · Liabilitas ${Formatters.formatIdr(point.totalLiabilities, hideAmounts)} · ${Formatters.formatDateId(point.timestamp)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}
