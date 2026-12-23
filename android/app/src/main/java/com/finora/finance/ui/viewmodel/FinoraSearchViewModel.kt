package com.finora.finance.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.finora.finance.FinoraApp
import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.GlobalSearchResults
import com.finora.finance.ui.navigation.FinoraRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*

data class SearchCorpus(
    val transactions: List<TransactionEntity> = emptyList(),
    val accounts: List<AccountEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val budgets: List<BudgetEntity> = emptyList(),
    val savingsGoals: List<SavingsGoalEntity> = emptyList(),
    val debts: List<DebtEntity> = emptyList(),
    val subscriptions: List<SubscriptionBillEntity> = emptyList()
)

data class SearchResultEntry(
    val id: String,
    val moduleLabel: String,
    val title: String,
    val subtitle: String,
    val amount: Long?,
    val targetRoute: String
)

data class FinoraSearchUiState(
    val query: String = "",
    val isSearching: Boolean = false,
    val rawResults: GlobalSearchResults = GlobalSearchResults("", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
    val entries: List<SearchResultEntry> = emptyList(),
    val errorMessage: String? = null
) {
    val isEmptyQuery: Boolean get() = query.trim().isEmpty()
    val isEmptyResults: Boolean get() = !isEmptyQuery && !isSearching && errorMessage == null && entries.isEmpty()
}

/**
 * Pure coroutine search coordinator (debounced + flatMapLatest cancellation-safe),
 * testable directly on JVM without Android framework stubs.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class FinoraSearchCoordinator(
    scope: CoroutineScope,
    corpusFlow: Flow<SearchCorpus>,
    debounceMs: Long = 200L
) {
    private val queryFlow = MutableStateFlow("")
    private val retryTrigger = MutableStateFlow(0)
    private val _state = MutableStateFlow(FinoraSearchUiState())
    val state: StateFlow<FinoraSearchUiState> = _state.asStateFlow()

    init {
        combine(
            queryFlow
                .debounce(debounceMs)
                .distinctUntilChanged(),
            retryTrigger
        ) { q, _ -> q }
            .flatMapLatest { activeQuery ->
                if (activeQuery.trim().isEmpty()) {
                    flowOf(FinoraSearchUiState(query = activeQuery, isSearching = false))
                } else {
                    flow {
                        emit(
                            FinoraSearchUiState(
                                query = activeQuery,
                                isSearching = true,
                                rawResults = _state.value.rawResults,
                                entries = _state.value.entries
                            )
                        )
                        emitAll(
                            corpusFlow.map { corpus ->
                                buildSearchUiState(activeQuery, corpus)
                            }
                        )
                    }.catch { e ->
                        if (e is CancellationException) throw e
                        emit(
                            FinoraSearchUiState(
                                query = activeQuery,
                                isSearching = false,
                                errorMessage = e.message ?: "Gagal melakukan pencarian."
                            )
                        )
                    }
                }
            }
            .onEach { _state.value = it }
            .launchIn(scope)
    }

    fun onQueryChange(newQuery: String) {
        queryFlow.value = newQuery
        _state.update {
            if (newQuery.trim().isEmpty()) {
                FinoraSearchUiState(query = newQuery, isSearching = false)
            } else {
                it.copy(query = newQuery, isSearching = true, errorMessage = null)
            }
        }
    }

    fun clearQuery() {
        onQueryChange("")
    }

    fun retry() {
        retryTrigger.value += 1
    }

    companion object {
        internal fun buildSearchUiState(query: String, corpus: SearchCorpus): FinoraSearchUiState {
            val res = PlanningEngine.globalSearchAllModules(
                query = query,
                transactions = corpus.transactions,
                accounts = corpus.accounts,
                categories = corpus.categories,
                budgets = corpus.budgets,
                savingsGoals = corpus.savingsGoals,
                debts = corpus.debts,
                subscriptions = corpus.subscriptions
            )
            val txMap = corpus.transactions.associateBy { it.id }
            val accMap = corpus.accounts.associateBy { it.id }
            val catMap = corpus.categories.associateBy { it.id }
            val budgetMap = corpus.budgets.associateBy { it.id }
            val goalMap = corpus.savingsGoals.associateBy { it.id }
            val debtMap = corpus.debts.associateBy { it.id }
            val subMap = corpus.subscriptions.associateBy { it.id }

            val entries = buildList {
                res.transactionIds.take(25).forEach { id ->
                    txMap[id]?.let { tx ->
                        add(
                            SearchResultEntry(
                                id = "tx-$id",
                                moduleLabel = "Transaksi",
                                title = tx.description,
                                subtitle = tx.type.name,
                                amount = tx.amount,
                                targetRoute = FinoraRoutes.TRANSACTIONS
                            )
                        )
                    }
                }
                res.accountIds.forEach { id ->
                    accMap[id]?.let { acc ->
                        add(
                            SearchResultEntry(
                                id = "acc-$id",
                                moduleLabel = "Akun",
                                title = acc.name,
                                subtitle = acc.type.name,
                                amount = acc.cachedBalance,
                                targetRoute = FinoraRoutes.ACCOUNTS
                            )
                        )
                    }
                }
                res.categoryIds.forEach { id ->
                    catMap[id]?.let { cat ->
                        add(
                            SearchResultEntry(
                                id = "cat-$id",
                                moduleLabel = "Kategori",
                                title = cat.name,
                                subtitle = cat.kind.name,
                                amount = null,
                                targetRoute = FinoraRoutes.CATEGORIES
                            )
                        )
                    }
                }
                res.budgetIds.forEach { id ->
                    budgetMap[id]?.let { b ->
                        add(
                            SearchResultEntry(
                                id = "bud-$id",
                                moduleLabel = "Anggaran",
                                title = b.name,
                                subtitle = b.periodType.name,
                                amount = b.limitAmount,
                                targetRoute = FinoraRoutes.BUDGET
                            )
                        )
                    }
                }
                res.savingsGoalIds.forEach { id ->
                    goalMap[id]?.let { g ->
                        add(
                            SearchResultEntry(
                                id = "sav-$id",
                                moduleLabel = "Tabungan",
                                title = g.name,
                                subtitle = g.category,
                                amount = g.currentAmount,
                                targetRoute = FinoraRoutes.SAVINGS
                            )
                        )
                    }
                }
                res.debtIds.forEach { id ->
                    debtMap[id]?.let { d ->
                        add(
                            SearchResultEntry(
                                id = "debt-$id",
                                moduleLabel = "Utang/Piutang",
                                title = d.counterpartyName,
                                subtitle = d.direction.name,
                                amount = (d.principalAmount - d.paidPrincipalAmount).coerceAtLeast(0L),
                                targetRoute = FinoraRoutes.DEBTS
                            )
                        )
                    }
                }
                res.subscriptionIds.forEach { id ->
                    subMap[id]?.let { s ->
                        add(
                            SearchResultEntry(
                                id = "sub-$id",
                                moduleLabel = "Tagihan",
                                title = s.name,
                                subtitle = s.cycle.name,
                                amount = s.amount,
                                targetRoute = FinoraRoutes.SUBSCRIPTIONS
                            )
                        )
                    }
                }
            }
            return FinoraSearchUiState(
                query = query,
                isSearching = false,
                rawResults = res,
                entries = entries,
                errorMessage = null
            )
        }
    }
}

class FinoraSearchViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as FinoraApp).repository

    private val corpusFlow: Flow<SearchCorpus> = combine(
        combine(repo.observeTransactions(), repo.observeAccounts(), repo.observeCategories()) { txs, acc, cats ->
            Triple(txs, acc, cats)
        },
        combine(repo.observeBudgets(), repo.observeSavingsGoals(), repo.observeDebts(), repo.observeSubscriptions()) { b, g, d, s ->
            listOf(b, g, d, s)
        }
    ) { (txs, acc, cats), rest ->
        @Suppress("UNCHECKED_CAST")
        SearchCorpus(
            transactions = txs,
            accounts = acc,
            categories = cats,
            budgets = rest[0] as List<BudgetEntity>,
            savingsGoals = rest[1] as List<SavingsGoalEntity>,
            debts = rest[2] as List<DebtEntity>,
            subscriptions = rest[3] as List<SubscriptionBillEntity>
        )
    }

    private val coordinator = FinoraSearchCoordinator(
        scope = viewModelScope,
        corpusFlow = corpusFlow,
        debounceMs = 200L
    )

    val uiState: StateFlow<FinoraSearchUiState> = coordinator.state

    fun onQueryChange(newQuery: String) = coordinator.onQueryChange(newQuery)
    fun clearQuery() = coordinator.clearQuery()
    fun retry() = coordinator.retry()
}
