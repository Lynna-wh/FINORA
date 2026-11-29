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
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.TransactionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object FinoraWidgetConstants {
    const val EXTRA_NAV_TARGET = "finora_nav_target"
    const val EXTRA_QUICK_TX_TYPE = "finora_quick_tx_type"
}

private val BgNavy = ColorProvider(Color(0xFF0F172A))
private val SurfaceSlate = ColorProvider(Color(0xFF1E293B))
private val AccentViolet = ColorProvider(Color(0xFF7C5CFF))
private val TextWhite = ColorProvider(Color(0xFFF8FAFC))
private val TextMuted = ColorProvider(Color(0xFF94A3B8))
private val IncomeEmerald = ColorProvider(Color(0xFF10B981))
private val ExpenseRose = ColorProvider(Color(0xFFF43F5E))

private data class WidgetSnapshotData(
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

private suspend fun loadWidgetData(context: Context): WidgetSnapshotData = withContext(Dispatchers.IO) {
    val db = (context.applicationContext as FinoraApp).database
    val dao = db.dao()
    val settings = dao.getSettings()
    val mask = settings == null || settings.hideAmounts || settings.pinEnabled
    val accounts = dao.getAllAccounts()
    val debts = dao.getAllDebts()
    val entries = dao.getAllLedgerEntries()
    val txs = dao.getAllTransactions()
    val budgets = dao.getAllBudgets()
    val subs = dao.getAllSubscriptions()

    val pos = FinancialEngine.computeFinancialPosition(accounts, debts, entries)
    val now = System.currentTimeMillis()
    val thirtyDaysAgo = now - 30L * 24L * 3600L * 1000L
    val period = FinancialEngine.computePeriodSummary(txs, thirtyDaysAgo, now)
    val overallBudget = budgets.firstOrNull { it.isActive && it.categoryId == null } ?: budgets.firstOrNull { it.isActive }
    val activeSubs = subs
        .filter { it.isActive }
        .sortedBy { it.nextDueMillis }
        .take(3)
        .map { it.name to "${Formatters.formatDateId(it.nextDueMillis)} · ${Formatters.formatIdr(it.amount, mask)}" }

    WidgetSnapshotData(
        availableCash = pos.totalAvailableCash,
        netWorth = pos.netWorth,
        liabilities = pos.totalLiabilities,
        monthIncome = period.totalIncome,
        monthExpense = period.totalExpense,
        budgetLimit = overallBudget?.limitAmount ?: 0L,
        budgetSpent = period.totalExpense,
        upcomingBills = activeSubs,
        maskAmounts = mask
    )
}

private fun launchAppIntent(context: Context, targetRoute: String, quickType: String? = null): Intent =
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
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

// Widget A: Balance Overview
class BalanceOverviewWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = loadWidgetData(context)
        provideContent { BalanceOverviewContent(context, data) }
    }
}

@Composable
private fun BalanceOverviewContent(context: Context, data: WidgetSnapshotData) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(BgNavy)
            .padding(14.dp)
            .clickable(actionStartActivity(launchAppIntent(context, "home"))),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("FINORA · Saldo Tersedia", style = TextStyle(color = TextMuted, fontSize = 11.sp))
        Spacer(GlanceModifier.height(4.dp))
        Text(
            Formatters.formatIdr(data.availableCash, data.maskAmounts),
            style = TextStyle(color = TextWhite, fontSize = 18.sp, fontWeight = FontWeight.Bold)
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
        val data = loadWidgetData(context)
        provideContent {
            val pct = if (data.budgetLimit > 0L) ((data.budgetSpent * 100L) / data.budgetLimit) else 0L
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(BgNavy)
                    .padding(14.dp)
                    .clickable(actionStartActivity(launchAppIntent(context, "budget"))),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("FINORA · Anggaran Bulanan", style = TextStyle(color = TextMuted, fontSize = 11.sp))
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    if (data.budgetLimit > 0L) "Terpakai $pct%" else "Belum diatur",
                    style = TextStyle(color = AccentViolet, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                )
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    "Keluar: ${Formatters.formatIdr(data.budgetSpent, data.maskAmounts)}",
                    style = TextStyle(color = TextWhite, fontSize = 12.sp)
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
                modifier = GlanceModifier.fillMaxSize().background(BgNavy).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                WidgetActionChip(
                    label = "- Keluar",
                    color = ExpenseRose,
                    modifier = GlanceModifier.defaultWeight(),
                    intent = launchAppIntent(context, "transactions", TransactionType.EXPENSE.name)
                )
                Spacer(GlanceModifier.width(6.dp))
                WidgetActionChip(
                    label = "+ Masuk",
                    color = IncomeEmerald,
                    modifier = GlanceModifier.defaultWeight(),
                    intent = launchAppIntent(context, "transactions", TransactionType.INCOME.name)
                )
                Spacer(GlanceModifier.width(6.dp))
                WidgetActionChip(
                    label = "Transfer",
                    color = AccentViolet,
                    modifier = GlanceModifier.defaultWeight(),
                    intent = launchAppIntent(context, "transactions", TransactionType.TRANSFER.name)
                )
            }
        }
    }
}

@Composable
private fun WidgetActionChip(label: String, color: ColorProvider, modifier: GlanceModifier, intent: Intent) {
    Box(
        modifier = modifier
            .background(SurfaceSlate)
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
        val data = loadWidgetData(context)
        provideContent {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(BgNavy)
                    .padding(14.dp)
                    .clickable(actionStartActivity(launchAppIntent(context, "subscriptions")))
            ) {
                Text("FINORA · Tagihan Mendatang", style = TextStyle(color = TextMuted, fontSize = 11.sp))
                Spacer(GlanceModifier.height(6.dp))
                if (data.upcomingBills.isEmpty()) {
                    Text("Tidak ada tagihan aktif.", style = TextStyle(color = TextWhite, fontSize = 12.sp))
                } else {
                    data.upcomingBills.forEach { (name, detail) ->
                        Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(name, style = TextStyle(color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.Medium), modifier = GlanceModifier.defaultWeight())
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
        val data = loadWidgetData(context)
        provideContent {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(BgNavy)
                    .padding(14.dp)
                    .clickable(actionStartActivity(launchAppIntent(context, "home")))
            ) {
                Text("FINORA · Ringkasan Finansial", style = TextStyle(color = TextMuted, fontSize = 11.sp))
                Spacer(GlanceModifier.height(6.dp))
                SnapshotRow("Saldo Kas", Formatters.formatIdr(data.availableCash, data.maskAmounts), TextWhite)
                SnapshotRow("Masuk 30 Hr", Formatters.formatIdr(data.monthIncome, data.maskAmounts, true), IncomeEmerald)
                SnapshotRow("Keluar 30 Hr", Formatters.formatIdr(-data.monthExpense, data.maskAmounts), ExpenseRose)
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
