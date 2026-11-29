package com.finora.finance

import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.FinoraDatabase
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.widget.FinoraWidgetConstants
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class FinoraApp : Application() {
    val database: FinoraDatabase by lazy {
        Room.databaseBuilder(this, FinoraDatabase::class.java, "finora.db")
            .addMigrations(FinoraDatabase.MIGRATION_1_2, FinoraDatabase.MIGRATION_2_3)
            .build()
    }
    val repository: FinoraRepository by lazy { FinoraRepository(database) }
}

class FinoraViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as FinoraApp).repository

    val accounts = repo.observeAccounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transactions = repo.observeTransactions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val ledgerEntries = repo.observeLedgerEntries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val debts = repo.observeDebts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val budgets = repo.observeBudgets().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val savingsGoals = repo.observeSavingsGoals().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val hideAmounts = MutableStateFlow(false)

    val position = combine(accounts, debts, ledgerEntries) { acc, dbt, le ->
        FinancialEngine.computeFinancialPosition(acc, dbt, le)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FinancialEngine.computeFinancialPosition(emptyList(), emptyList(), emptyList()))

    fun toggleHideAmounts() {
        hideAmounts.value = !hideAmounts.value
    }

    fun createSampleAccount(name: String, openingBalance: Long) {
        viewModelScope.launch {
            repo.createAccount(name, com.finora.finance.domain.model.AccountType.BANK, openingBalance)
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val initialRoute = intent?.getStringExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET) ?: "home"
        setContent {
            FinoraTheme(darkTheme = true) {
                FinoraRoot(initialRoute = initialRoute)
            }
        }
    }
}

@Composable
fun FinoraRoot(vm: FinoraViewModel = viewModel(), initialRoute: String = "home") {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: initialRoute
    val position by vm.position.collectAsState()
    val transactions by vm.transactions.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val hideAmounts by vm.hideAmounts.collectAsState()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            FloatingBottomNavigation(
                currentRoute = route,
                onNavigate = { target -> navController.navigate(target) { launchSingleTop = true } },
                onQuickAdd = { navController.navigate("transactions") }
            )
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = if (initialRoute in listOf("home", "transactions", "budget", "reports", "settings", "subscriptions")) initialRoute else "home",
            modifier = Modifier.padding(padding)
        ) {
            composable("home") {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item {
                        Text("FINORA", style = MaterialTheme.typography.headlineMedium)
                        Text("Pahami Uang Anda · Offline-First", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    item {
                        BalanceCard(
                            availableCash = position.totalAvailableCash,
                            netWorth = position.netWorth,
                            totalAssets = position.totalAssets,
                            totalLiabilities = position.totalLiabilities,
                            hideAmounts = hideAmounts,
                            onToggleHide = vm::toggleHideAmounts
                        )
                    }
                    items(transactions.take(10)) { tx ->
                        FinanceSummaryCard(
                            label = "${tx.type.name} · ${Formatters.formatDateId(tx.dateMillis)}",
                            value = Formatters.formatIdr(tx.amount, hideAmounts),
                            sublabel = tx.description
                        )
                    }
                }
            }
            composable("transactions") {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Riwayat Transaksi (${transactions.size})", style = MaterialTheme.typography.headlineMedium)
                    if (accounts.isEmpty()) {
                        Button(onClick = { vm.createSampleAccount("Dompet Utama", 0L) }) {
                            Text("Buat Akun Dompet Utama")
                        }
                    }
                }
            }
            composable("budget") {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Anggaran Bulanan", style = MaterialTheme.typography.headlineMedium)
                    BudgetGauge(totalSpent = 0L, monthlyLimit = 0L, segments = emptyList(), hideAmounts = hideAmounts)
                }
            }
            composable("reports") {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Text("Laporan Keuangan", style = MaterialTheme.typography.headlineMedium)
                }
            }
            composable("settings") {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Text("Profil & Keamanan", style = MaterialTheme.typography.headlineMedium)
                }
            }
            composable("subscriptions") {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Text("Langganan & Tagihan Rutin", style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
    }
}
