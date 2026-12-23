package com.finora.finance.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.finora.finance.FinoraApp
import com.finora.finance.data.local.DebtEntity
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.DebtDirection
import com.finora.finance.domain.model.DebtPayoffPlanResult
import com.finora.finance.domain.model.DebtPayoffStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*

data class DebtPayoffUiState(
    val strategy: DebtPayoffStrategy = DebtPayoffStrategy.AVALANCHE,
    val extraMonthlyDigits: String = "",
    val extraMonthlyPayment: Long = 0L,
    val validationError: String? = null,
    val isLoading: Boolean = true,
    val activeBorrowedDebts: List<DebtEntity> = emptyList(),
    val plan: DebtPayoffPlanResult = DebtPayoffPlanResult(
        strategy = DebtPayoffStrategy.AVALANCHE,
        activeDebtCount = 0,
        totalStartingPrincipal = 0L,
        monthlyBudgetUsed = 0L,
        monthsToDebtFree = 0,
        totalInterestPaid = 0L,
        baselineMonthsMinimumOnly = 0,
        baselineInterestMinimumOnly = 0L,
        interestSaved = 0L,
        monthsSaved = 0,
        payoffOrder = emptyList()
    ),
    val errorMessage: String? = null
)

/**
 * Pure coroutine Debt Payoff Planner coordinator (M21).
 * Reads debts reactively and runs non-mutating simulation via [PlanningEngine.simulateDebtPayoffPlan].
 */
class DebtPayoffCoordinator(
    scope: CoroutineScope,
    debtsFlow: Flow<List<DebtEntity>>
) {
    private val strategyFlow = MutableStateFlow(DebtPayoffStrategy.AVALANCHE)
    private val extraDigitsFlow = MutableStateFlow("")
    private val retryFlow = MutableStateFlow(0)
    private val _state = MutableStateFlow(DebtPayoffUiState())
    val state: StateFlow<DebtPayoffUiState> = _state.asStateFlow()

    init {
        combine(
            debtsFlow,
            strategyFlow,
            extraDigitsFlow,
            retryFlow
        ) { debts, strategy, rawDigits, _ ->
            computeState(debts, strategy, rawDigits)
        }
            .catch { e ->
                if (e is CancellationException) throw e
                emit(
                    _state.value.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Gagal menghitung simulasi pelunasan utang."
                    )
                )
            }
            .onEach { _state.value = it }
            .launchIn(scope)
    }

    fun selectStrategy(strategy: DebtPayoffStrategy) {
        strategyFlow.value = strategy
    }

    fun onExtraMonthlyDigitsChange(rawInput: String) {
        extraDigitsFlow.value = rawInput.filter(Char::isDigit).take(13)
    }

    fun retry() {
        retryFlow.value += 1
    }

    companion object {
        private const val MAX_EXTRA_MONTHLY_IDR = 1_000_000_000_000L

        internal fun computeState(
            debts: List<DebtEntity>,
            strategy: DebtPayoffStrategy,
            rawDigits: String
        ): DebtPayoffUiState {
            val activeBorrowed = debts.filter {
                it.direction == DebtDirection.BORROWED &&
                    !it.isSettled &&
                    (it.principalAmount - it.paidPrincipalAmount) > 0L
            }
            val parsedExtra = if (rawDigits.isBlank()) 0L else rawDigits.toLongOrNull()
            val validationError = when {
                rawDigits.isNotBlank() && parsedExtra == null -> "Nominal tambahan tidak valid."
                parsedExtra != null && parsedExtra > MAX_EXTRA_MONTHLY_IDR ->
                    "Nominal tambahan melebihi batas simulasi (Rp1.000.000.000.000)."
                else -> null
            }
            val safeExtra = (parsedExtra ?: 0L).coerceIn(0L, MAX_EXTRA_MONTHLY_IDR)
            val plan = PlanningEngine.simulateDebtPayoffPlan(
                debts = debts,
                strategy = strategy,
                extraMonthlyPayment = safeExtra
            )
            return DebtPayoffUiState(
                strategy = strategy,
                extraMonthlyDigits = rawDigits,
                extraMonthlyPayment = safeExtra,
                validationError = validationError,
                isLoading = false,
                activeBorrowedDebts = activeBorrowed,
                plan = plan,
                errorMessage = null
            )
        }
    }
}

class DebtPayoffViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as FinoraApp).repository
    private val coordinator = DebtPayoffCoordinator(
        scope = viewModelScope,
        debtsFlow = repo.observeDebts()
    )

    val uiState: StateFlow<DebtPayoffUiState> = coordinator.state

    fun selectStrategy(strategy: DebtPayoffStrategy) = coordinator.selectStrategy(strategy)
    fun onExtraMonthlyDigitsChange(rawInput: String) = coordinator.onExtraMonthlyDigitsChange(rawInput)
    fun retry() = coordinator.retry()
}
