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
import com.finora.finance.core.designsystem.*
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.InterestRateParser
import com.finora.finance.domain.model.DebtPayoffOrderItem
import com.finora.finance.domain.model.DebtPayoffPlanResult
import com.finora.finance.domain.model.DebtPayoffStrategy
import com.finora.finance.ui.components.*

/**
 * M21: Debt Payoff Planner Screen.
 */
@Composable
fun DebtPayoffScreen(
    strategy: DebtPayoffStrategy,
    extraMonthlyDigits: String,
    plan: DebtPayoffPlanResult,
    isLoading: Boolean,
    validationError: String?,
    errorMessage: String?,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onSelectStrategy: (DebtPayoffStrategy) -> Unit,
    onExtraMonthlyChange: (String) -> Unit,
    onRetry: () -> Unit
) {
    val colors = FinoraTheme.colors
    FinoraScreen(
        title = "Rencana Pelunasan Utang",
        subtitle = "Simulasi strategi berdasarkan utang aktual",
        onNavigateBack = onBack,
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "dp_strategy") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Strategi Pelunasan")
                            FinoraChipRow(
                                items = listOf(
                                    DebtPayoffStrategy.AVALANCHE.name to "Avalanche (bunga tertinggi)",
                                    DebtPayoffStrategy.SNOWBALL.name to "Snowball (saldo terendah)",
                                    DebtPayoffStrategy.CUSTOM.name to "Prioritas Manual"
                                ),
                                selectedKey = strategy.name,
                                onSelect = { key ->
                                    DebtPayoffStrategy.entries.firstOrNull { it.name == key }?.let(onSelectStrategy)
                                }
                            )
                            FinoraAmountField(
                                rawDigits = extraMonthlyDigits,
                                onDigitsChange = onExtraMonthlyChange,
                                label = "Tambahan Pembayaran / Bulan (IDR)",
                                errorText = validationError
                            )
                            Text(
                                "Simulasi read-only: tidak mengubah buku besar atau catatan utang.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
                if (isLoading) {
                    item { FinoraLoadingState(message = "Menghitung rencana pelunasan…") }
                }
                errorMessage?.let { msg ->
                    item { FinoraErrorState(title = "Simulasi Gagal", message = msg, onRetry = onRetry) }
                }
                item(key = "dp_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                        FinanceSummaryCard(label = "Utang Aktif", value = "${plan.activeDebtCount} utang")
                        FinanceSummaryCard(label = "Total Pokok Awal", value = Formatters.formatIdr(plan.totalStartingPrincipal, hideAmounts))
                        FinanceSummaryCard(label = "Anggaran Bulanan Digunakan", value = Formatters.formatIdr(plan.monthlyBudgetUsed, hideAmounts))
                        FinanceSummaryCard(
                            label = "Estimasi Lunas",
                            value = if (plan.activeDebtCount == 0) "Tidak ada utang aktif" else "${plan.monthsToDebtFree} bulan",
                            valueColor = colors.secondary
                        )
                        FinanceSummaryCard(
                            label = "Estimasi Total Bunga",
                            value = Formatters.formatIdr(plan.totalInterestPaid, hideAmounts),
                            valueColor = colors.expense
                        )
                        FinanceSummaryCard(
                            label = "Penghematan vs Minimum Only",
                            value = Formatters.formatIdr(plan.interestSaved, hideAmounts),
                            sublabel = "${plan.monthsSaved} bulan lebih cepat dari baseline ${plan.baselineMonthsMinimumOnly} bulan / bunga ${Formatters.formatIdr(plan.baselineInterestMinimumOnly, hideAmounts)}",
                            valueColor = colors.income
                        )
                    }
                }
                if (plan.activeDebtCount == 0) {
                    item { FinoraEmptyState(title = "Tidak ada utang aktif", description = "Catat utang di menu Utang & Piutang untuk menyusun rencana.", icon = Icons.Rounded.CheckCircleOutline) }
                } else {
                    item { FinoraSectionHeader(title = "Urutan Pelunasan") }
                    items(plan.payoffOrder, key = { it.debtId }) { order ->
                        PayoffOrderCard(order, hideAmounts)
                    }
                }
            }
        }
    )
}

@Composable
private fun PayoffOrderCard(order: DebtPayoffOrderItem, hideAmounts: Boolean) {
    val colors = FinoraTheme.colors
    FinoraCard {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(order.counterpartyName, style = MaterialTheme.typography.titleSmall)
            Text(
                "Lunas di bulan ke-${order.payoffMonthIndex} · Pokok ${Formatters.formatIdr(order.startingBalance, hideAmounts)}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Bunga ${InterestRateParser.formatBpsAsPercent(order.annualInterestRateBps)} p.a. · Minimum ${Formatters.formatIdr(order.minimumMonthlyPayment, hideAmounts)} · Est. bunga ${Formatters.formatIdr(order.totalInterestPaid, hideAmounts)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}
