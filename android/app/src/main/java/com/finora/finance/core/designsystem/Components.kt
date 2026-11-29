package com.finora.finance.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.CategoryBreakdownItem

@Composable
fun FinanceSummaryCard(
    label: String,
    value: String,
    sublabel: String? = null,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text = value, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = valueColor)
            if (!sublabel.isNullOrBlank()) {
                Text(text = sublabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun BalanceCard(
    availableCash: Long,
    netWorth: Long,
    totalAssets: Long,
    totalLiabilities: Long,
    hideAmounts: Boolean,
    onToggleHide: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column {
                    Text("Total Saldo Tersedia", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = Formatters.formatIdr(availableCash, hideAmounts),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                TextButton(onClick = onToggleHide) {
                    Text(if (hideAmounts) "Tampilkan" else "Sembunyikan")
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("Total Aset", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Formatters.formatIdr(totalAssets, hideAmounts), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Column {
                    Text("Liabilitas", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Formatters.formatIdr(totalLiabilities, hideAmounts), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = FinoraTokens.ExpenseCoral)
                }
                Column {
                    Text("Kekayaan Bersih", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Formatters.formatIdr(netWorth, hideAmounts), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = FinoraTokens.IncomeEmerald)
                }
            }
        }
    }
}

/**
 * Reference Screen A: Semicircular multicolor spending gauge drawn from real database records.
 */
@Composable
fun BudgetGauge(
    totalSpent: Long,
    monthlyLimit: Long,
    segments: List<CategoryBreakdownItem>,
    hideAmounts: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(165.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                val trackColor = MaterialTheme.colorScheme.surfaceVariant
                Canvas(modifier = Modifier.size(240.dp, 130.dp)) {
                    val stroke = 20.dp.toPx()
                    val diameter = size.width - stroke
                    val topLeft = Offset(stroke / 2f, stroke / 2f)
                    val arcSize = Size(diameter, diameter)
                    drawArc(
                        color = trackColor,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                    val denom = maxOf(monthlyLimit, totalSpent, 1L).toFloat()
                    var start = 180f
                    for (seg in segments.take(6)) {
                        val sweep = ((seg.amount.toFloat() / denom) * 180f).coerceAtMost(360f - start)
                        if (sweep > 0f) {
                            drawArc(
                                color = Color(android.graphics.Color.parseColor(seg.colorHex)),
                                startAngle = start,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = stroke, cap = StrokeCap.Butt)
                            )
                            start += sweep
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Total Pengeluaran", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Formatters.formatIdr(totalSpent, hideAmounts), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        if (monthlyLimit > 0L) "Batas ${Formatters.formatIdr(monthlyLimit, hideAmounts)}" else "Batas belum diatur",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun FloatingBottomNavigation(
    currentRoute: String,
    onNavigate: (String) -> Unit,
    onQuickAdd: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        tonalElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onNavigate("home") }) {
                Icon(Icons.Rounded.Home, contentDescription = "Beranda", tint = if (currentRoute == "home") FinoraTokens.VioletAccent else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { onNavigate("transactions") }) {
                Icon(Icons.Rounded.ReceiptLong, contentDescription = "Transaksi", tint = if (currentRoute == "transactions") FinoraTokens.VioletAccent else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(FinoraTokens.VioletAccent, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                IconButton(onClick = onQuickAdd) {
                    Icon(Icons.Rounded.Add, contentDescription = "Catat Cepat", tint = Color.White)
                }
            }
            IconButton(onClick = { onNavigate("budget") }) {
                Icon(Icons.Rounded.PieChart, contentDescription = "Anggaran", tint = if (currentRoute == "budget") FinoraTokens.VioletAccent else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { onNavigate("reports") }) {
                Icon(Icons.Rounded.BarChart, contentDescription = "Laporan", tint = if (currentRoute == "reports") FinoraTokens.VioletAccent else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { onNavigate("settings") }) {
                Icon(Icons.Rounded.Person, contentDescription = "Profil", tint = if (currentRoute == "settings") FinoraTokens.VioletAccent else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
