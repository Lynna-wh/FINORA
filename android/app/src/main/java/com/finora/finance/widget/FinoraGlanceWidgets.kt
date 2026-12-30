package com.finora.finance.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.finora.finance.FinoraApp
import com.finora.finance.MainActivity
import com.finora.finance.data.local.FinoraDao
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.TransactionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZonedDateTime

object FinoraWidgetConstants {
    const val EXTRA_NAV_TARGET = "finora_nav_target"
    const val EXTRA_QUICK_TX_TYPE = "finora_quick_tx_type"
}

private val BgNoirDeVigne = ColorProvider(Color(0xFF111A19))
private val SurfaceEmeraldDark = ColorProvider(Color(0xFF172321))
private val ElevatedEmeraldDark = ColorProvider(Color(0xFF20302C))
private val PrimaryEmerald = ColorProvider(Color(0xFF284139))
private val AccentWasabi = ColorProvider(Color(0xFF809076))
private val TextPrimary = ColorProvider(Color(0xFFEFF3F0))
private val TextMuted = ColorProvider(Color(0xFFA7B5AB))
private val IncomeEmerald = ColorProvider(Color(0xFF52B788))
private val ExpenseCoral = ColorProvider(Color(0xFFE57373))

internal data class WidgetSnapshotData(
    val availableCash: Long,
    val netWorth: Long,
    val liabilities: Long,
    val monthIncome: Long,
    val monthExpense: Long,
    val budgetLimit: Long,
    val budgetSpent: Long,
    val upcomingBills: List<Pair<String, String>>,
    val maskAmounts: Boolean
)

/**
 * Pure Room-backed snapshot builder for widgets A-E.
 * Uses current Asia/Jakarta calendar month, category budget scope when configured,
 * refund deductions, and privacy masking when settings are unavailable or hideAmounts is true.
 * Legacy `pinEnabled` Room flags are ignored; in-app App PIN is not part of the product.
 */
internal suspend fun buildWidgetSnapshotData(
    dao: FinoraDao,
    nowMillis: Long = System.currentTimeMillis()
): WidgetSnapshotData {
    val settings = dao.getSettings()
    val mask = settings == null || settings.hideAmounts
    val accounts = dao.getAllAccounts()
    val debts = dao.getAllDebts()
    val entries = dao.getAllLedgerEntries()
    val txs = dao.getAllTransactions()
    val budgets = dao.getAllBudgets()
    val subs = dao.getAllSubscriptions()

    val pos = FinancialEngine.computeFinancialPosition(accounts, debts, entries)
    val nowZdt: ZonedDateTime = Instant.ofEpochMilli(nowMillis).atZone(Formatters.JAKARTA_ZONE)
    val monthStartMillis = nowZdt.withDayOfMonth(1)
        .withHour(0).withMinute(0).withSecond(0).withNano(0)
        .toInstant().toEpochMilli()

    val period = FinancialEngine.computePeriodSummary(txs, monthStartMillis, nowMillis)
    val overallBudget = budgets.firstOrNull { it.isActive && it.categoryId == null }
        ?: budgets.firstOrNull { it.isActive }

    val budgetSpent = if (overallBudget?.categoryId != null) {
        var gross = 0L
        var refunds = 0L
        for (tx in txs) {
            if (!FinancialEngine.isActive(tx)) continue
            if (tx.dateMillis < monthStartMillis || tx.dateMillis > nowMillis) continue
            if (tx.categoryId != overallBudget.categoryId) continue
            when (tx.type) {
                TransactionType.EXPENSE, TransactionType.DEBT_INTEREST_PAID -> gross += tx.amount
                TransactionType.REFUND -> refunds += tx.amount
                else -> Unit
            }
        }
        (gross - refunds).coerceAtLeast(0L)
    } else {
        period.totalExpense
    }

    val activeSubs = subs
        .filter { it.isActive }
        .sortedBy { PlanningEngine.effectiveDueMillis(it) }
        .take(3)
        .map { it.name to "${Formatters.formatDateId(PlanningEngine.effectiveDueMillis(it))} · ${Formatters.formatIdr(it.amount, mask)}" }

    return WidgetSnapshotData(
        availableCash = pos.totalAvailableCash,
        netWorth = pos.netWorth,
        liabilities = pos.totalLiabilities,
        monthIncome = period.totalIncome,
        monthExpense = period.totalExpense,
        budgetLimit = overallBudget?.limitAmount ?: 0L,
        budgetSpent = budgetSpent,
        upcomingBills = activeSubs,
        maskAmounts = mask
    )
}

private suspend fun loadWidgetData(context: Context): WidgetSnapshotData = withContext(Dispatchers.IO) {
    val db = (context.applicationContext as FinoraApp).database
    buildWidgetSnapshotData(db.dao())
}

private fun launchAppIntent(context: Context, targetRoute: String, quickType: String? = null): Intent =
    Intent(context, MainActivity::class.java).apply {
        action = "com.finora.finance.WIDGET_ACTION_${targetRoute}_${quickType ?: "DEFAULT"}"
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, targetRoute)
        if (quickType != null) putExtra(FinoraWidgetConstants.EXTRA_QUICK_TX_TYPE, quickType)
    }

object FinoraWidgetUpdater {
    suspend fun updateAllWidgets(context: Context) {
        BalanceOverviewWidget().updateAll(context)
        MonthlyBudgetWidget().updateAll(context)
        QuickActionsWidget().updateAll(context)
        UpcomingBillsWidget().updateAll(context)
        FinancialSnapshotWidget().updateAll(context)
    }
}

@Composable
private fun WidgetErrorContent(context: Context, title: String) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(BgNoirDeVigne)
            .padding(14.dp)
            .clickable(actionStartActivity(launchAppIntent(context, "home"))),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = TextStyle(color = TextMuted, fontSize = 11.sp))
        Spacer(GlanceModifier.height(4.dp))
        Text("Ketuk untuk membuka FINORA", style = TextStyle(color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium))
    }
}

// Widget A: Balance Overview
class BalanceOverviewWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = runCatching { loadWidgetData(context) }.getOrNull()
        provideContent {
            if (data != null) BalanceOverviewContent(context, data)
            else WidgetErrorContent(context, "FINORA · Saldo Tersedia")
        }
    }
}

@Composable
private fun BalanceOverviewContent(context: Context, data: WidgetSnapshotData) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(BgNoirDeVigne)
            .padding(14.dp)
            .clickable(actionStartActivity(launchAppIntent(context, "home"))),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("FINORA · Saldo Tersedia", style = TextStyle(color = AccentWasabi, fontSize = 11.sp))
        Spacer(GlanceModifier.height(4.dp))
        Text(
            Formatters.formatIdr(data.availableCash, data.maskAmounts),
            style = TextStyle(color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        )
        Spacer(GlanceModifier.height(8.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
            Text("Kekayaan Bersih: ", style = TextStyle(color = TextMuted, fontSize = 11.sp))
            Text(
                Formatters.formatIdr(data.netWorth, data.maskAmounts),
                style = TextStyle(color = IncomeEmerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            )
        }
    }
}

class BalanceOverviewWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BalanceOverviewWidget()
}

// Widget B: Monthly Budget
class MonthlyBudgetWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = runCatching { loadWidgetData(context) }.getOrNull()
        provideContent {
            if (data == null) {
                WidgetErrorContent(context, "FINORA · Anggaran Bulanan")
                return@provideContent
            }
            val pct = if (data.budgetLimit > 0L) ((data.budgetSpent * 100L) / data.budgetLimit) else 0L
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(BgNoirDeVigne)
                    .padding(14.dp)
                    .clickable(actionStartActivity(launchAppIntent(context, "budget"))),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("FINORA · Anggaran Bulanan", style = TextStyle(color = TextMuted, fontSize = 11.sp))
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    if (data.budgetLimit > 0L) "Terpakai $pct%" else "Belum diatur",
                    style = TextStyle(color = AccentWasabi, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                )
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    "Keluar: ${Formatters.formatIdr(data.budgetSpent, data.maskAmounts)}",
                    style = TextStyle(color = TextPrimary, fontSize = 12.sp)
                )
            }
        }
    }
}

class MonthlyBudgetWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MonthlyBudgetWidget()
}

// Widget C: Quick Actions
class QuickActionsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            Row(
                modifier = GlanceModifier.fillMaxSize().background(BgNoirDeVigne).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                WidgetActionChip(
                    label = "- Keluar",
                    color = ExpenseCoral,
                    bg = SurfaceEmeraldDark,
                    modifier = GlanceModifier.defaultWeight(),
                    intent = launchAppIntent(context, "transactions", TransactionType.EXPENSE.name)
                )
                Spacer(GlanceModifier.width(6.dp))
                WidgetActionChip(
                    label = "+ Masuk",
                    color = IncomeEmerald,
                    bg = PrimaryEmerald,
                    modifier = GlanceModifier.defaultWeight(),
                    intent = launchAppIntent(context, "transactions", TransactionType.INCOME.name)
                )
                Spacer(GlanceModifier.width(6.dp))
                WidgetActionChip(
                    label = "Transfer",
                    color = AccentWasabi,
                    bg = ElevatedEmeraldDark,
                    modifier = GlanceModifier.defaultWeight(),
                    intent = launchAppIntent(context, "transactions", TransactionType.TRANSFER.name)
                )
            }
        }
    }
}

@Composable
private fun WidgetActionChip(
    label: String,
    color: ColorProvider,
    bg: ColorProvider,
    modifier: GlanceModifier,
    intent: Intent
) {
    Box(
        modifier = modifier
            .background(bg)
            .padding(vertical = 10.dp, horizontal = 6.dp)
            .clickable(actionStartActivity(intent)),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = TextStyle(color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold))
    }
}

class QuickActionsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuickActionsWidget()
}

// Widget D: Upcoming Bills
class UpcomingBillsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = runCatching { loadWidgetData(context) }.getOrNull()
        provideContent {
            if (data == null) {
                WidgetErrorContent(context, "FINORA · Tagihan Mendatang")
                return@provideContent
            }
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(BgNoirDeVigne)
                    .padding(14.dp)
                    .clickable(actionStartActivity(launchAppIntent(context, "subscriptions")))
            ) {
                Text("FINORA · Tagihan Mendatang", style = TextStyle(color = AccentWasabi, fontSize = 11.sp))
                Spacer(GlanceModifier.height(6.dp))
                if (data.upcomingBills.isEmpty()) {
                    Text("Tidak ada tagihan aktif.", style = TextStyle(color = TextPrimary, fontSize = 12.sp))
                } else {
                    data.upcomingBills.forEach { (name, detail) ->
                        Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(name, style = TextStyle(color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium), modifier = GlanceModifier.defaultWeight())
                            Text(detail, style = TextStyle(color = TextMuted, fontSize = 11.sp))
                        }
                    }
                }
            }
        }
    }
}

class UpcomingBillsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = UpcomingBillsWidget()
}

// Widget E: Financial Snapshot
class FinancialSnapshotWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = runCatching { loadWidgetData(context) }.getOrNull()
        provideContent {
            if (data == null) {
                WidgetErrorContent(context, "FINORA · Ringkasan Finansial")
                return@provideContent
            }
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(BgNoirDeVigne)
                    .padding(14.dp)
                    .clickable(actionStartActivity(launchAppIntent(context, "home")))
            ) {
                Text("FINORA · Ringkasan Finansial", style = TextStyle(color = AccentWasabi, fontSize = 11.sp))
                Spacer(GlanceModifier.height(6.dp))
                SnapshotRow("Saldo Kas", Formatters.formatIdr(data.availableCash, data.maskAmounts), TextPrimary)
                SnapshotRow("Masuk Bulan Ini", Formatters.formatIdr(data.monthIncome, data.maskAmounts, true), IncomeEmerald)
                SnapshotRow("Keluar Bulan Ini", Formatters.formatIdr(-data.monthExpense, data.maskAmounts), ExpenseCoral)
                SnapshotRow("Liabilitas", Formatters.formatIdr(data.liabilities, data.maskAmounts), TextMuted)
            }
        }
    }
}

@Composable
private fun SnapshotRow(label: String, value: String, valueColor: ColorProvider) {
    Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = TextStyle(color = TextMuted, fontSize = 11.sp), modifier = GlanceModifier.defaultWeight())
        Text(value, style = TextStyle(color = valueColor, fontSize = 12.sp, fontWeight = FontWeight.Bold))
    }
}

class FinancialSnapshotWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FinancialSnapshotWidget()
}
