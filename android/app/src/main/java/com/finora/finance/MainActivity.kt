package com.finora.finance

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Window
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import com.finora.finance.domain.engine.NavigationGate
import androidx.navigation.compose.*
import androidx.room.Room
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.*
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.data.repository.runCatchingCancellable
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.*
import com.finora.finance.export.TabularImportEngine
import com.finora.finance.worker.FinoraWorkScheduler
import com.finora.finance.notification.*
import com.finora.finance.security.*
import com.finora.finance.ui.components.FinoraScreen
import com.finora.finance.ui.navigation.FinoraRoutes
import com.finora.finance.ui.modules.*
import com.finora.finance.ui.viewmodel.*
import com.finora.finance.widget.FinoraWidgetConstants
import com.finora.finance.widget.FinoraWidgetUpdater
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

class FinoraApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        runCatching { FinoraWorkScheduler.scheduleRecurringWorker(this) }
        appScope.launch {
            runCatchingCancellable {
                val settings = settingsReader()
                if (settings?.scheduledBackupEnabled == true && !settings.scheduledBackupTreeUri.isNullOrBlank()) {
                    FinoraWorkScheduler.schedulePeriodicBackup(this@FinoraApp, settings.scheduledBackupTreeUri)
                }
            }
        }
    }

    val database: FinoraDatabase by lazy {
        Room.databaseBuilder(this, FinoraDatabase::class.java, "finora.db")
            .addMigrations(FinoraDatabase.MIGRATION_1_2, FinoraDatabase.MIGRATION_2_3, FinoraDatabase.MIGRATION_3_4)
            .addCallback(FinoraDatabase.seedCallback())
            .build()
    }

    @Volatile
    internal var onRepositoryMutatedHook: (suspend () -> Unit)? = null

    val repository: FinoraRepository by lazy {
        FinoraRepository(database) {
            FinoraWidgetUpdater.updateAllWidgets(this)
            onRepositoryMutatedHook?.invoke()
        }
    }

    val notificationActionStore: NotificationActionStore by lazy {
        NotificationActionStore(this)
    }

    val preferencesStore: FinoraPreferencesStore by lazy {
        FinoraPreferencesStore(this)
    }

    @Volatile
    internal var settingsReader: suspend () -> AppSettingsEntity? = {
        database.dao().getSettings()
    }

    @Volatile
    internal var settingsFlowProvider: () -> Flow<AppSettingsEntity?> = {
        repository.observeSettings()
    }

    @Volatile
    internal var notificationActivityLauncher: (Context, Intent) -> Unit = { ctx, launchIntent ->
        ctx.startActivity(launchIntent)
    }
}

enum class StartupSecurityPhase {
    LOADING,
    SETTINGS_AVAILABLE,
    SETTINGS_DATABASE_ERROR
}

data class SettingsLoadState(
    val isLoaded: Boolean = false,
    val phase: StartupSecurityPhase = StartupSecurityPhase.LOADING,
    val settings: AppSettingsEntity = DefaultSeedData.defaultSettings(),
    val errorMessage: String? = null
)

data class PendingNotificationAction(
    val token: String,
    val action: String,
    val navTarget: String,
    val targetKind: String,
    val targetId: String,
    val notificationId: Int,
    val attemptCount: Int = 0,
    val lastError: String? = null
)

internal fun StoredNotificationAction.toPendingNotificationAction(): PendingNotificationAction =
    PendingNotificationAction(
        token = token,
        action = action,
        navTarget = navTarget,
        targetKind = targetKind,
        targetId = targetId,
        notificationId = notificationId,
        attemptCount = attemptCount,
        lastError = lastError
    )

internal fun resolveRetriedPendingNotificationAction(
    active: PendingNotificationAction,
    clearedStored: StoredNotificationAction?
): PendingNotificationAction =
    clearedStored?.toPendingNotificationAction() ?: active.copy(lastError = null)

data class NotificationActionContext(
    val action: String,
    val targetKind: String,
    val targetId: String,
    val notificationId: Int
)

internal fun resolveStartupSettingsState(
    seedCompleted: Boolean,
    seedError: String?,
    storedSettings: AppSettingsEntity?,
    settingsReadError: String?
): SettingsLoadState {
    if (seedError != null || settingsReadError != null) {
        val err = seedError ?: settingsReadError ?: "Gagal membaca pengaturan aplikasi."
        return SettingsLoadState(
            isLoaded = true,
            phase = StartupSecurityPhase.SETTINGS_DATABASE_ERROR,
            settings = sanitizeLegacySettings(storedSettings).copy(screenshotPrivacyEnabled = true),
            errorMessage = err
        )
    }
    if (!seedCompleted) {
        return SettingsLoadState(
            isLoaded = false,
            phase = StartupSecurityPhase.LOADING,
            settings = sanitizeLegacySettings(storedSettings)
        )
    }
    if (storedSettings == null) {
        return SettingsLoadState(
            isLoaded = true,
            phase = StartupSecurityPhase.SETTINGS_DATABASE_ERROR,
            settings = sanitizeLegacySettings(null).copy(screenshotPrivacyEnabled = true),
            errorMessage = "Pengaturan aplikasi belum tersedia setelah inisialisasi."
        )
    }
    return SettingsLoadState(
        isLoaded = true,
        phase = StartupSecurityPhase.SETTINGS_AVAILABLE,
        settings = sanitizeLegacySettings(storedSettings)
    )
}

/**
 * Legacy `pinEnabled` / `biometricEnabled` Room columns are retained for schema compatibility
 * but are ignored: in-app App PIN was removed from the product. They are surfaced as false and
 * never gate navigation, notification actions, widgets, or backups.
 */
internal fun sanitizeLegacySettings(stored: AppSettingsEntity?): AppSettingsEntity =
    (stored ?: DefaultSeedData.defaultSettings()).copy(pinEnabled = false, biometricEnabled = false)

internal fun computeEffectiveScreenshotPrivacy(settingsState: SettingsLoadState): Boolean {
    if (!settingsState.isLoaded) return true
    if (settingsState.phase == StartupSecurityPhase.SETTINGS_DATABASE_ERROR) return true
    return settingsState.settings.screenshotPrivacyEnabled
}

internal fun resolveLightSystemBarDarkScrim(): Int =
    (0x80 shl 24) or (0x1B shl 16) or (0x1B shl 8) or 0x1B

internal fun buildNotificationIntentToken(
    action: String?,
    deferredAction: String?,
    navTarget: String?,
    quickTxType: String?,
    targetKind: String?,
    targetId: String?,
    notificationId: Int
): String = listOf(
    action.orEmpty(),
    deferredAction.orEmpty(),
    navTarget.orEmpty(),
    quickTxType.orEmpty(),
    targetKind.orEmpty(),
    targetId.orEmpty(),
    notificationId.toString()
).joinToString("|")

internal fun applyScreenshotPrivacyFlag(window: Window, screenshotPrivacyEnabled: Boolean) {
    if (screenshotPrivacyEnabled) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

internal fun isValidTopLevelRoute(route: String?): Boolean =
    com.finora.finance.ui.navigation.FinoraRoutes.isValidRoute(route)

sealed interface UiOperationState {
    data object Idle : UiOperationState
    data class InFlight(val label: String) : UiOperationState
    data class Success(val message: String, val timestampMillis: Long) : UiOperationState
    data class Error(val message: String, val timestampMillis: Long) : UiOperationState
}

/**
 * Pure coroutine single-flight mutation guard: prevents duplicate tap submissions,
 * propagates [CancellationException] directly, and updates [UiOperationState] monotonically.
 */
internal class SingleFlightMutationExecutor(
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val mutationMutex = Mutex()
    private val _state = MutableStateFlow<UiOperationState>(UiOperationState.Idle)
    val state: StateFlow<UiOperationState> = _state.asStateFlow()

    suspend fun <T> execute(label: String, successMessage: String, block: suspend () -> T): Result<T> {
        if (!mutationMutex.tryLock()) {
            return Result.failure(IllegalStateException("Operasi '$label' sedang berlangsung."))
        }
        return try {
            _state.value = UiOperationState.InFlight(label)
            val value = block()
            _state.value = UiOperationState.Success(successMessage, nowProvider())
            Result.success(value)
        } catch (e: CancellationException) {
            _state.value = UiOperationState.Idle
            throw e
        } catch (t: Throwable) {
            _state.value = UiOperationState.Error(t.message ?: "Operasi gagal.", nowProvider())
            Result.failure(t)
        } finally {
            mutationMutex.unlock()
        }
    }

    fun clear() {
        _state.value = UiOperationState.Idle
    }
}

class FinoraViewModel(app: Application) : AndroidViewModel(app) {
    private val finoraApp = app as FinoraApp
    private val repo = finoraApp.repository
    private val actionStore = finoraApp.notificationActionStore
    private val prefsStore = finoraApp.preferencesStore
    private val mutationExecutor = SingleFlightMutationExecutor()

    val operationState: StateFlow<UiOperationState> = mutationExecutor.state
    val savingsContributions = repo.observeSavingsContributions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val debtPayments = repo.observeDebtPayments().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val subscriptionPriceHistory = repo.observeSubscriptionPriceHistory().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val subscriptionPayments = repo.observeSubscriptionPayments().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val backupMetadata = repo.observeBackupMetadata().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val auditLogs = repo.observeAuditLogs().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val operationalPrefs = prefsStore.operationalPrefs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FinoraOperationalPrefs())

    val accounts = repo.observeAccounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transactions = repo.observeTransactions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val ledgerEntries = repo.observeLedgerEntries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val debts = repo.observeDebts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val budgets = repo.observeBudgets().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val savingsGoals = repo.observeSavingsGoals().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val categories = repo.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val subscriptions = repo.observeSubscriptions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recurringTransactions = repo.observeRecurringTransactions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reminders = repo.observeReminders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val calendarCustomEvents = repo.observeCalendarCustomEvents().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val emergencyFundConfig = repo.observeEmergencyFundConfig().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val netWorthSnapshots = repo.observeNetWorthSnapshots().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _pendingNavTarget = MutableStateFlow<String?>(null)
    val pendingNavTarget: StateFlow<String?> = _pendingNavTarget.asStateFlow()

    private val _pendingQuickTxType = MutableStateFlow<String?>(null)
    val pendingQuickTxType: StateFlow<String?> = _pendingQuickTxType.asStateFlow()

    private val _pendingNotificationAction = MutableStateFlow<PendingNotificationAction?>(null)
    val pendingNotificationAction: StateFlow<PendingNotificationAction?> = _pendingNotificationAction.asStateFlow()

    private val _activeNotificationContext = MutableStateFlow<NotificationActionContext?>(null)
    val activeNotificationContext: StateFlow<NotificationActionContext?> = _activeNotificationContext.asStateFlow()

    private val _notificationPersistenceError = MutableStateFlow<NotificationStoreError?>(null)
    val notificationPersistenceError: StateFlow<NotificationStoreError?> = _notificationPersistenceError.asStateFlow()

    private val consumedNotificationTokens = LinkedHashSet<String>()
    private val notificationExecutionMutex = Mutex()
    private val recoveryInFlight = AtomicBoolean(false)

    private val _settingsState = MutableStateFlow(SettingsLoadState())
    val settingsState: StateFlow<SettingsLoadState> = _settingsState.asStateFlow()

    val hideAmounts: StateFlow<Boolean> = settingsState
        .map { it.settings.hideAmounts }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val position = combine(accounts, debts, ledgerEntries) { acc, dbt, le ->
        FinancialEngine.computeFinancialPosition(acc, dbt, le)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        FinancialEngine.computeFinancialPosition(emptyList(), emptyList(), emptyList())
    )

    val monthSummary = transactions.map { txs ->
        val now = System.currentTimeMillis()
        val nowZdt = java.time.Instant.ofEpochMilli(now).atZone(Formatters.JAKARTA_ZONE)
        val monthStart = nowZdt.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).withNano(0)
            .toInstant().toEpochMilli()
        FinancialEngine.computePeriodSummary(txs, monthStart, now)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        FinancialEngine.computePeriodSummary(emptyList(), 0L, 0L)
    )

    val budgetEvaluations = combine(budgets, transactions) { b, txs ->
        FinancialEngine.evaluateBudgets(b, txs)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categoryBreakdown = combine(transactions, categories) { txs, cats ->
        val now = System.currentTimeMillis()
        val nowZdt = java.time.Instant.ofEpochMilli(now).atZone(Formatters.JAKARTA_ZONE)
        val monthStart = nowZdt.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).withNano(0)
            .toInstant().toEpochMilli()
        FinancialEngine.computeCategoryBreakdown(txs, cats, monthStart, now)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val monthlyTrend = transactions.map { txs ->
        FinancialEngine.computeMonthlyTrend(txs, monthsCount = 6)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val subscriptionSummary = subscriptions.map { subs ->
        PlanningEngine.computeSubscriptionSummary(subs)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        PlanningEngine.computeSubscriptionSummary(emptyList())
    )

    val emergencyFundStatus = combine(emergencyFundConfig, transactions, savingsGoals) { cfg, txs, goals ->
        PlanningEngine.computeEmergencyFundStatus(
            config = cfg ?: DefaultSeedData.defaultEmergencyFundConfig(),
            transactions = txs,
            savingsGoals = goals
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        PlanningEngine.computeEmergencyFundStatus(DefaultSeedData.defaultEmergencyFundConfig(), emptyList(), emptyList())
    )

    val cashFlowForecast = combine(
        combine(accounts, transactions, ledgerEntries) { acc, txs, le -> Triple(acc, txs, le) },
        combine(subscriptions, recurringTransactions, debts) { subs, rec, dbt -> Triple(subs, rec, dbt) }
    ) { (acc, txs, le), (subs, rec, dbt) ->
        PlanningEngine.computeCashFlowForecast(
            accounts = acc,
            transactions = txs,
            ledgerEntries = le,
            subscriptions = subs,
            recurring = rec,
            debts = dbt,
            horizonDays = 90
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        PlanningEngine.computeCashFlowForecast(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    )

    val netWorthSeries = combine(netWorthSnapshots, position) { snaps, pos ->
        PlanningEngine.buildNetWorthHistorySeries(snaps, pos)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val searchCorpus: StateFlow<SearchCorpus> = combine(
        combine(transactions, accounts, categories) { txs, acc, cats -> Triple(txs, acc, cats) },
        combine(budgets, savingsGoals, debts) { b, g, d -> Triple(b, g, d) },
        subscriptions
    ) { (txs, acc, cats), (b, g, d), subs ->
        SearchCorpus(
            transactions = txs,
            accounts = acc,
            categories = cats,
            budgets = b,
            savingsGoals = g,
            debts = d,
            subscriptions = subs
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SearchCorpus())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            actionStore.lastPersistenceError.collect { err ->
                _notificationPersistenceError.value = err
            }
        }
        restorePersistedNotificationStateAsync()
        startSettingsInitialization()
        viewModelScope.launch(Dispatchers.IO) {
            combine(settingsState, _pendingNotificationAction) { state, pending ->
                state to pending
            }.collect { (state, pending) ->
                drainPendingNotificationsIfReady(state, pending)
            }
        }
    }

    private fun restorePersistedNotificationStateAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            notificationExecutionMutex.withLock {
                val restoredSnapshot = actionStore.restoreSnapshot().getOrNull()
                val completed = restoredSnapshot?.actions
                    ?.filter { it.status == StoredNotificationStatus.COMPLETED }
                    ?.mapTo(LinkedHashSet()) { it.token }
                    ?: actionStore.getCompletedTokens()
                synchronized(consumedNotificationTokens) {
                    consumedNotificationTokens.clear()
                    consumedNotificationTokens.addAll(completed)
                }
                val restoredPending = selectNextPendingActionLocked(excludeTokens = emptySet())?.let { stored ->
                    if (stored.lastError != null) {
                        val clearedRes = actionStore.clearErrorForRetry(stored.token)
                        if (clearedRes.isSuccess) {
                            (clearedRes.getOrNull() ?: stored.copy(lastError = null)).toPendingNotificationAction()
                        } else {
                            stored.toPendingNotificationAction()
                        }
                    } else {
                        stored.toPendingNotificationAction()
                    }
                }
                _pendingNotificationAction.value = restoredPending
                val restoredContext = restoredSnapshot?.activeRecordPaymentContext
                    ?: actionStore.getActiveRecordPaymentContext()
                if (restoredContext != null) {
                    _activeNotificationContext.value = NotificationActionContext(
                        action = restoredContext.action,
                        targetKind = restoredContext.targetKind,
                        targetId = restoredContext.targetId,
                        notificationId = restoredContext.notificationId
                    )
                    if (_pendingNavTarget.value == null) {
                        _pendingNavTarget.value = "transactions"
                    }
                }
            }
        }
    }

    fun retrySecurityInitialization() {
        startSettingsInitialization()
    }

    private fun startSettingsInitialization() {
        viewModelScope.launch(Dispatchers.IO) {
            val seedRes = runCatchingCancellable { repo.ensureInitialSeed() }
            val seedError = seedRes.exceptionOrNull()?.message
            val readRes = if (seedError == null) {
                runCatchingCancellable { finoraApp.settingsReader() }
            } else {
                Result.failure(IllegalStateException(seedError))
            }
            val resolved = resolveStartupSettingsState(
                seedCompleted = seedError == null,
                seedError = seedError,
                storedSettings = readRes.getOrNull(),
                settingsReadError = readRes.exceptionOrNull()?.message
            )
            _settingsState.value = resolved
            if (seedError == null && resolved.phase == StartupSecurityPhase.SETTINGS_AVAILABLE) {
                finoraApp.settingsFlowProvider().collect { stored ->
                    _settingsState.update { current ->
                        if (stored == null || !current.isLoaded) {
                            current
                        } else {
                            current.copy(settings = sanitizeLegacySettings(stored))
                        }
                    }
                }
            }
        }
    }

    private fun clearLaunchIntentExtras(intent: Intent) {
        intent.removeExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET)
        intent.removeExtra(FinoraWidgetConstants.EXTRA_QUICK_TX_TYPE)
        intent.removeExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION)
        intent.removeExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID)
        intent.removeExtra(NotificationActionReceiver.EXTRA_TARGET_KIND)
        intent.removeExtra(NotificationActionReceiver.EXTRA_TARGET_ID)
        intent.removeExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN)
    }

    private fun isSettingsReady(state: SettingsLoadState): Boolean =
        state.isLoaded && state.phase == StartupSecurityPhase.SETTINGS_AVAILABLE

    private fun isValidPendingNotificationAction(action: PendingNotificationAction): Boolean =
        action.token.isNotBlank() &&
            action.action in NotificationActionReceiver.SUPPORTED_ACTIONS &&
            action.targetKind.isNotBlank() &&
            action.targetId.isNotBlank() &&
            action.navTarget.isNotBlank()

    private fun selectNextPendingActionLocked(excludeTokens: Set<String>): StoredNotificationAction? {
        val completedInMem = synchronized(consumedNotificationTokens) { HashSet(consumedNotificationTokens) }
        return actionStore.getPendingActions().firstOrNull { candidate ->
            candidate.token !in excludeTokens && candidate.token !in completedInMem
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val notificationEnqueueDispatcher = Dispatchers.IO.limitedParallelism(1)

    fun enqueueLaunchIntent(intent: Intent?) {
        if (intent == null) return
        val navTarget = intent.getStringExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET)
        val quickType = intent.getStringExtra(FinoraWidgetConstants.EXTRA_QUICK_TX_TYPE)
        val deferredAction = intent.getStringExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION)
        val notifId = intent.getIntExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, -1)
        val targetKind = intent.getStringExtra(NotificationActionReceiver.EXTRA_TARGET_KIND)
        val targetId = intent.getStringExtra(NotificationActionReceiver.EXTRA_TARGET_ID)
        val explicitToken = intent.getStringExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN)

        if (deferredAction.isNullOrBlank()) {
            if (isValidTopLevelRoute(navTarget)) {
                _pendingNavTarget.value = navTarget
            }
            if (!quickType.isNullOrBlank()) {
                _pendingQuickTxType.value = quickType
                if (_pendingNavTarget.value == null) _pendingNavTarget.value = "transactions"
            }
            clearLaunchIntentExtras(intent)
            return
        }

        if (deferredAction !in NotificationActionReceiver.SUPPORTED_ACTIONS || targetId.isNullOrBlank()) {
            clearLaunchIntentExtras(intent)
            return
        }

        val resolvedKind = targetKind?.takeIf { it.isNotBlank() } ?: "SUBSCRIPTION"
        val resolvedNav = if (isValidTopLevelRoute(navTarget)) {
            navTarget!!
        } else if (deferredAction == NotificationActionReceiver.ACTION_RECORD_PAYMENT) {
            "transactions"
        } else if (resolvedKind == "SUBSCRIPTION") {
            "subscriptions"
        } else {
            "home"
        }
        val token = explicitToken?.takeIf { it.isNotBlank() }
            ?: NotificationActionIdempotency.buildCanonicalToken(
                action = deferredAction,
                targetKind = resolvedKind,
                targetId = targetId,
                notificationId = notifId
            )

        // Serial dispatcher: coroutines start (and take the mutex) in call order, so intents delivered
        // in order are enqueued in order. Plain Dispatchers.IO may start them in any order.
        viewModelScope.launch(notificationEnqueueDispatcher) {
            var shouldClearExtras = false
            notificationExecutionMutex.withLock {
                val alreadyCompleted = synchronized(consumedNotificationTokens) {
                    consumedNotificationTokens.contains(token)
                } || actionStore.isCompleted(token)

                if (alreadyCompleted) {
                    shouldClearExtras = true
                } else {
                    val enqueueRes = actionStore.enqueuePendingIfAbsent(
                        StoredNotificationAction(
                            token = token,
                            action = deferredAction,
                            navTarget = resolvedNav,
                            targetKind = resolvedKind,
                            targetId = targetId,
                            notificationId = notifId
                        )
                    )
                    if (enqueueRes.isSuccess) {
                        shouldClearExtras = true
                        val persisted = enqueueRes.getOrNull()
                        if (persisted != null) {
                            val currentHead = _pendingNotificationAction.value
                            if (currentHead == null) {
                                val nextHead = selectNextPendingActionLocked(excludeTokens = emptySet()) ?: persisted
                                _pendingNotificationAction.value = nextHead.toPendingNotificationAction()
                                if (isValidTopLevelRoute(nextHead.navTarget)) {
                                    _pendingNavTarget.value = nextHead.navTarget
                                }
                            }
                        }
                    }
                }
            }
            if (shouldClearExtras) {
                withContext(Dispatchers.Main) {
                    clearLaunchIntentExtras(intent)
                }
            }
        }
    }

    fun consumePendingNavTarget() {
        _pendingNavTarget.value = null
    }

    fun clearQuickTxType() {
        _pendingQuickTxType.value = null
    }

    fun clearNotificationPersistenceError() {
        viewModelScope.launch(Dispatchers.IO) {
            notificationExecutionMutex.withLock {
                actionStore.clearPersistenceError()
                _notificationPersistenceError.value = null
            }
        }
    }

    fun clearNotificationContext() {
        viewModelScope.launch(Dispatchers.IO) {
            notificationExecutionMutex.withLock {
                val clearRes = actionStore.clearActiveRecordPaymentContext()
                if (clearRes.isSuccess) {
                    val cleared = clearRes.getOrNull()
                    val ctx = _activeNotificationContext.value
                    _activeNotificationContext.value = null
                    val notifId = ctx?.notificationId ?: cleared?.notificationId ?: -1
                    if (notifId >= 0) {
                        val notifMgr = finoraApp.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        runCatching { notifMgr.cancel(notifId) }
                    }
                }
            }
        }
    }

    fun retryPendingNotificationAction() {
        val current = _pendingNotificationAction.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            notificationExecutionMutex.withLock {
                val active = _pendingNotificationAction.value ?: current
                val clearedRes = actionStore.clearErrorForRetry(active.token)
                if (clearedRes.isSuccess) {
                    _pendingNotificationAction.value = resolveRetriedPendingNotificationAction(
                        active = active,
                        clearedStored = clearedRes.getOrNull()
                    )
                } else {
                    _pendingNotificationAction.value = active.copy(
                        lastError = clearedRes.exceptionOrNull()?.message
                            ?: active.lastError
                            ?: "Gagal menyiapkan coba ulang aksi notifikasi."
                    )
                }
            }
        }
    }

    fun dismissPendingNotificationAction() {
        val current = _pendingNotificationAction.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            notificationExecutionMutex.withLock {
                val active = _pendingNotificationAction.value ?: current
                val markRes = actionStore.markCompleted(active.token)
                if (markRes.isFailure) {
                    _pendingNotificationAction.value = active.copy(
                        lastError = markRes.exceptionOrNull()?.message ?: "Gagal menyimpan status selesai aksi notifikasi."
                    )
                    return@withLock
                }
                synchronized(consumedNotificationTokens) {
                    consumedNotificationTokens.add(active.token)
                }
                if (active.notificationId >= 0) {
                    val notifMgr = finoraApp.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    runCatching { notifMgr.cancel(active.notificationId) }
                }
                val nextPending = selectNextPendingActionLocked(excludeTokens = setOf(active.token))
                _pendingNotificationAction.value = nextPending?.toPendingNotificationAction()
            }
        }
    }

    private suspend fun drainPendingNotificationsIfReady(
        state: SettingsLoadState,
        pending: PendingNotificationAction?
    ) {
        if (pending == null || !isSettingsReady(state)) return
        if (pending.lastError != null) return

        notificationExecutionMutex.withLock {
            val processedInPass = HashSet<String>()
            val notifMgr = finoraApp.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            while (processedInPass.size < MAX_NOTIFICATION_DRAIN_PER_PASS) {
                val currentState = settingsState.value
                if (!isSettingsReady(currentState)) {
                    break
                }

                val currentPending = _pendingNotificationAction.value ?: break
                if (currentPending.lastError != null) break
                if (!processedInPass.add(currentPending.token)) {
                    break
                }

                val alreadyCompleted = synchronized(consumedNotificationTokens) {
                    consumedNotificationTokens.contains(currentPending.token)
                } || actionStore.isCompleted(currentPending.token)

                if (alreadyCompleted) {
                    if (actionStore.getAction(currentPending.token)?.status == StoredNotificationStatus.PENDING) {
                        val markRes = actionStore.markCompleted(currentPending.token)
                        if (markRes.isFailure) {
                            _pendingNotificationAction.value = currentPending.copy(
                                lastError = markRes.exceptionOrNull()?.message ?: "Gagal memperbarui status notifikasi."
                            )
                            break
                        }
                    }
                    val nextPending = selectNextPendingActionLocked(excludeTokens = processedInPass)
                    _pendingNotificationAction.value = nextPending?.toPendingNotificationAction()
                    if (nextPending == null) break
                    yield()
                    continue
                }

                if (!isValidPendingNotificationAction(currentPending)) {
                    val markRes = actionStore.markCompleted(currentPending.token)
                    if (markRes.isFailure) {
                        _pendingNotificationAction.value = currentPending.copy(
                            lastError = markRes.exceptionOrNull()?.message ?: "Gagal membersihkan entri notifikasi tidak valid."
                        )
                        break
                    }
                    synchronized(consumedNotificationTokens) {
                        consumedNotificationTokens.add(currentPending.token)
                    }
                    val nextPending = selectNextPendingActionLocked(excludeTokens = processedInPass)
                    _pendingNotificationAction.value = nextPending?.toPendingNotificationAction()
                    if (nextPending == null) break
                    yield()
                    continue
                }

                var advancedToNext = false
                when (currentPending.action) {
                    NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID -> {
                        val res = runCatchingCancellable {
                            repo.markSubscriptionPaid(
                                subscriptionId = currentPending.targetId,
                                fromNotificationAction = true,
                                idempotencyKey = currentPending.token
                            )
                        }
                        if (res.isSuccess) {
                            val markRes = actionStore.markCompleted(currentPending.token)
                            if (markRes.isFailure) {
                                _pendingNotificationAction.value = currentPending.copy(
                                    lastError = markRes.exceptionOrNull()?.message
                                        ?: "Pembayaran berhasil tetapi gagal menyimpan status selesai antrean."
                                )
                                break
                            }
                            synchronized(consumedNotificationTokens) {
                                consumedNotificationTokens.add(currentPending.token)
                            }
                            if (_activeNotificationContext.value == null && isValidTopLevelRoute(currentPending.navTarget)) {
                                _pendingNavTarget.value = currentPending.navTarget
                            }
                            if (currentPending.notificationId >= 0) {
                                runCatching { notifMgr.cancel(currentPending.notificationId) }
                            }
                            val nextPending = selectNextPendingActionLocked(excludeTokens = processedInPass)
                            _pendingNotificationAction.value = nextPending?.toPendingNotificationAction()
                            advancedToNext = nextPending != null
                        } else {
                            val errMsg = res.exceptionOrNull()?.message ?: "Gagal menandai tagihan lunas."
                            val failRes = actionStore.recordFailure(currentPending.token, errMsg)
                            _pendingNotificationAction.value = failRes.getOrNull()?.toPendingNotificationAction()
                                ?: currentPending.copy(attemptCount = currentPending.attemptCount + 1, lastError = errMsg)
                            break
                        }
                    }

                    NotificationActionReceiver.ACTION_SNOOZE_REMINDER -> {
                        val res = runCatchingCancellable {
                            repo.snoozeSubscriptionOrReminder(
                                targetKind = currentPending.targetKind,
                                targetId = currentPending.targetId,
                                hours = 24L,
                                idempotencyKey = currentPending.token
                            )
                        }
                        if (res.isSuccess) {
                            val markRes = actionStore.markCompleted(currentPending.token)
                            if (markRes.isFailure) {
                                _pendingNotificationAction.value = currentPending.copy(
                                    lastError = markRes.exceptionOrNull()?.message
                                        ?: "Tunda pengingat berhasil tetapi gagal menyimpan status selesai antrean."
                                )
                                break
                            }
                            synchronized(consumedNotificationTokens) {
                                consumedNotificationTokens.add(currentPending.token)
                            }
                            if (_activeNotificationContext.value == null && isValidTopLevelRoute(currentPending.navTarget)) {
                                _pendingNavTarget.value = currentPending.navTarget
                            }
                            if (currentPending.notificationId >= 0) {
                                runCatching { notifMgr.cancel(currentPending.notificationId) }
                            }
                            val nextPending = selectNextPendingActionLocked(excludeTokens = processedInPass)
                            _pendingNotificationAction.value = nextPending?.toPendingNotificationAction()
                            advancedToNext = nextPending != null
                        } else {
                            val errMsg = res.exceptionOrNull()?.message ?: "Gagal menunda pengingat."
                            val failRes = actionStore.recordFailure(currentPending.token, errMsg)
                            _pendingNotificationAction.value = failRes.getOrNull()?.toPendingNotificationAction()
                                ?: currentPending.copy(attemptCount = currentPending.attemptCount + 1, lastError = errMsg)
                            break
                        }
                    }

                    NotificationActionReceiver.ACTION_RECORD_PAYMENT -> {
                        val promoteRes = actionStore.promoteToActiveRecordPaymentContext(
                            StoredNotificationAction(
                                token = currentPending.token,
                                action = currentPending.action,
                                navTarget = currentPending.navTarget,
                                targetKind = currentPending.targetKind,
                                targetId = currentPending.targetId,
                                notificationId = currentPending.notificationId
                            )
                        )
                        if (promoteRes.isFailure) {
                            _pendingNotificationAction.value = currentPending.copy(
                                lastError = promoteRes.exceptionOrNull()?.message
                                    ?: "Gagal menyimpan konteks catat pembayaran."
                            )
                            break
                        }
                        val persistedCtx = promoteRes.getOrThrow()
                        synchronized(consumedNotificationTokens) {
                            consumedNotificationTokens.add(currentPending.token)
                        }
                        _activeNotificationContext.value = NotificationActionContext(
                            action = persistedCtx.action,
                            targetKind = persistedCtx.targetKind,
                            targetId = persistedCtx.targetId,
                            notificationId = persistedCtx.notificationId
                        )
                        _pendingNavTarget.value = "transactions"
                        val nextPending = selectNextPendingActionLocked(excludeTokens = processedInPass)
                        _pendingNotificationAction.value = nextPending?.toPendingNotificationAction()
                        advancedToNext = nextPending != null
                    }

                    else -> {
                        val markRes = actionStore.markCompleted(currentPending.token)
                        if (markRes.isFailure) {
                            _pendingNotificationAction.value = currentPending.copy(
                                lastError = markRes.exceptionOrNull()?.message ?: "Aksi notifikasi tidak dikenal."
                            )
                            break
                        }
                        synchronized(consumedNotificationTokens) {
                            consumedNotificationTokens.add(currentPending.token)
                        }
                        val nextPending = selectNextPendingActionLocked(excludeTokens = processedInPass)
                        _pendingNotificationAction.value = nextPending?.toPendingNotificationAction()
                        advancedToNext = nextPending != null
                    }
                }

                if (!advancedToNext) break
                yield()
            }
        }
    }

    private fun updateSettingsOptimistically(transform: (AppSettingsEntity) -> AppSettingsEntity) {
        _settingsState.update { current -> current.copy(settings = transform(current.settings)) }
    }

    fun toggleHideAmounts() {
        val nextHide = !settingsState.value.settings.hideAmounts
        updateSettingsOptimistically { it.copy(hideAmounts = nextHide) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(hideAmounts = nextHide) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        updateSettingsOptimistically { it.copy(themeMode = mode) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(themeMode = mode) }
        }
    }

    fun setScreenshotPrivacy(enabled: Boolean) {
        updateSettingsOptimistically { it.copy(screenshotPrivacyEnabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(screenshotPrivacyEnabled = enabled) }
        }
    }

    fun createSampleAccount(name: String, openingBalance: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Buat Akun", "Akun '$name' berhasil dibuat.") {
                repo.createAccount(name, AccountType.BANK, openingBalance)
            }
        }
    }

    fun clearOperationState() {
        mutationExecutor.clear()
    }

    fun recordTransactionAction(tx: TransactionEntity, onDone: (Result<TransactionEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Transaksi", "Transaksi tersimpan.") {
                repo.recordTransaction(tx)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun recordRefundAction(
        parentTransactionId: String,
        amount: Long,
        accountId: String,
        notes: String = "",
        onDone: (Result<TransactionEntity>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Catat Refund", "Refund berhasil dicatat.") {
                repo.recordRefund(parentTransactionId = parentTransactionId, amount = amount, accountId = accountId, notes = notes)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun exportBackupAction(passphrase: String?, onDone: (Result<BackupExportResult>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Ekspor Cadangan", "Cadangan siap disimpan.") {
                repo.exportBackupEnvelope(passphrase).also {
                    prefsStore.recordBackupOutcome(System.currentTimeMillis(), "SUCCESS")
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun restoreBackupAction(
        rawEnvelopeJson: String,
        passphrase: String?,
        confirmReplaceExisting: Boolean,
        onDone: (Result<BackupRestoreResult>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Pulihkan Cadangan", "Data berhasil dipulihkan.") {
                repo.restoreBackupEnvelope(rawEnvelopeJson, passphrase, confirmReplaceExisting).getOrThrow().also {
                    prefsStore.recordBackupOutcome(System.currentTimeMillis(), "RESTORED")
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun commitImportAction(
        drafts: List<ImportedTransactionDraft>,
        targetAccountId: String,
        skipDuplicates: Boolean = true,
        onDone: (Result<Int>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Impor Transaksi", "Impor transaksi selesai.") {
                repo.commitImportedTransactions(drafts, targetAccountId, skipDuplicates).also { count ->
                    if (count > 0) prefsStore.recordImportCompleted(System.currentTimeMillis())
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun processDueRecurringAction() {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Proses Jadwal Berulang", "Jadwal berulang diperbarui.") {
                repo.processDueRecurringTransactions()
            }
        }
    }

    fun setScheduledBackupAction(enabled: Boolean, treeUri: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            val label = if (enabled) "Aktifkan Cadangan Terjadwal" else "Nonaktifkan Cadangan Terjadwal"
            val msg = if (enabled) "Cadangan terjadwal diaktifkan." else "Cadangan terjadwal dinonaktifkan."
            mutationExecutor.execute(label, msg) {
                if (enabled) {
                    require(!treeUri.isNullOrBlank()) { "Pilih folder SAF sebelum mengaktifkan cadangan terjadwal." }
                    repo.updateSettings {
                        it.copy(scheduledBackupEnabled = true, scheduledBackupTreeUri = treeUri)
                    }
                    FinoraWorkScheduler.schedulePeriodicBackup(finoraApp, treeUri)
                } else {
                    repo.updateSettings {
                        it.copy(scheduledBackupEnabled = false)
                    }
                    FinoraWorkScheduler.cancelPeriodicBackup(finoraApp)
                }
            }
        }
    }

    // --- Stage 3 Full Module Mutations (M02-M23) ---

    fun editTransactionAction(updated: TransactionEntity, allowUnlockReconciled: Boolean = false, onDone: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Ubah Transaksi", "Transaksi diperbarui.") {
                repo.editTransaction(updated, allowUnlockReconciled)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun unvoidTransactionAction(txId: String, onDone: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Pulihkan Transaksi", "Transaksi dipulihkan.") {
                repo.unvoidTransaction(txId)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun deleteTransactionAction(txId: String, allowUnlockReconciled: Boolean = false, onDone: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Batalkan (Void) Transaksi", "Transaksi dibatalkan (void).") {
                repo.deleteTransaction(txId, allowUnlockReconciled)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun createAccountAction(name: String, type: AccountType, openingBalance: Long, allowOverdraft: Boolean, onDone: (Result<com.finora.finance.data.local.AccountEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Tambah Akun", "Akun '$name' berhasil dibuat.") {
                repo.createAccount(name, type, openingBalance, allowOverdraft)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun updateAccountAction(accountId: String, name: String, type: AccountType, allowOverdraft: Boolean, description: String, onDone: (Result<com.finora.finance.data.local.AccountEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Ubah Akun", "Akun '$name' diperbarui.") {
                repo.updateAccount(accountId, name, type, allowOverdraft, description)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun setAccountArchivedAction(accountId: String, archived: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val msg = if (archived) "Akun diarsipkan." else "Akun diaktifkan kembali."
            mutationExecutor.execute("Status Akun", msg) {
                repo.setAccountArchived(accountId, archived)
            }
        }
    }

    fun deleteAccountAction(accountId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Akun", "Akun kosong dihapus.") {
                repo.deleteAccountIfUnused(accountId)
            }
        }
    }

    fun saveCategoryAction(category: com.finora.finance.data.local.CategoryEntity, onDone: (Result<com.finora.finance.data.local.CategoryEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Kategori", "Kategori '${category.name}' tersimpan.") {
                repo.saveCategory(category)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun setCategoryArchivedAction(categoryId: String, archived: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Arsip Kategori", if (archived) "Kategori diarsipkan." else "Kategori diaktifkan.") {
                repo.setCategoryArchived(categoryId, archived)
            }
        }
    }

    fun deleteCategoryAction(categoryId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Kategori", "Kategori dihapus.") {
                repo.deleteCategoryIfUnused(categoryId)
            }
        }
    }

    fun saveBudgetAction(budget: com.finora.finance.data.local.BudgetEntity, onDone: (Result<com.finora.finance.data.local.BudgetEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Anggaran", "Anggaran '${budget.name}' tersimpan.") {
                repo.saveBudget(budget)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun deleteBudgetAction(budgetId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Anggaran", "Anggaran dihapus.") {
                repo.deleteBudget(budgetId)
            }
        }
    }

    fun saveSavingsGoalAction(goal: com.finora.finance.data.local.SavingsGoalEntity, onDone: (Result<com.finora.finance.data.local.SavingsGoalEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Target", "Target '${goal.name}' tersimpan.") {
                repo.saveSavingsGoal(goal)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun deleteSavingsGoalAction(goalId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Target", "Target tabungan dihapus.") {
                repo.deleteSavingsGoalIfUnused(goalId)
            }
        }
    }

    fun contributeToSavingsGoalAction(
        goalId: String,
        amount: Long,
        sourceAccountId: String,
        destinationAccountId: String?,
        isVirtualAllocation: Boolean,
        isWithdrawal: Boolean,
        notes: String,
        onDone: (Result<TransactionEntity>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val label = if (isWithdrawal) "Tarik Tabungan" else "Setor Tabungan"
            val res = mutationExecutor.execute(label, "$label berhasil dicatat.") {
                repo.contributeToSavingsGoal(
                    goalId = goalId,
                    amount = amount,
                    sourceAccountId = sourceAccountId,
                    destinationAccountId = destinationAccountId,
                    isVirtualAllocation = isVirtualAllocation,
                    isWithdrawal = isWithdrawal,
                    notes = notes
                )
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun createDebtAction(
        direction: DebtDirection,
        counterpartyName: String,
        principalAmount: Long,
        accountId: String,
        annualInterestRateBps: Long,
        minimumMonthlyPayment: Long?,
        payoffPriorityOrder: Int,
        dueDateMillis: Long?,
        notes: String,
        recordInitialCashMovement: Boolean,
        onDone: (Result<com.finora.finance.data.local.DebtEntity>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Catat Utang/Piutang", "Catatan '$counterpartyName' tersimpan.") {
                repo.createDebt(
                    direction = direction,
                    counterpartyName = counterpartyName,
                    principalAmount = principalAmount,
                    accountId = accountId,
                    annualInterestRateBps = annualInterestRateBps,
                    minimumMonthlyPayment = minimumMonthlyPayment,
                    payoffPriorityOrder = payoffPriorityOrder,
                    dueDateMillis = dueDateMillis,
                    notes = notes,
                    recordInitialCashMovement = recordInitialCashMovement
                )
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun recordDebtPaymentAction(
        debtId: String,
        principalPayment: Long,
        interestPayment: Long,
        accountId: String?,
        notes: String,
        onDone: (Result<com.finora.finance.data.local.DebtPaymentEntity>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Bayar Utang/Piutang", "Pembayaran pokok/bunga tercatat.") {
                repo.recordDebtPayment(
                    debtId = debtId,
                    principalPayment = principalPayment,
                    interestPayment = interestPayment,
                    accountId = accountId,
                    notes = notes
                )
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun updateDebtPlanMetadataAction(
        debtId: String,
        annualInterestRateBps: Long,
        minimumMonthlyPayment: Long?,
        payoffPriorityOrder: Int,
        dueDateMillis: Long?,
        notes: String
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Ubah Prioritas Utang", "Parameter pelunasan utang diperbarui.") {
                repo.updateDebtPlanMetadata(debtId, annualInterestRateBps, minimumMonthlyPayment, payoffPriorityOrder, dueDateMillis, notes)
            }
        }
    }

    fun cancelDebtAction(debtId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Batalkan Utang", "Utang dibatalkan; saldo awal dibalik dan riwayat tetap tersimpan.") {
                repo.cancelDebt(debtId)
            }
        }
    }

    fun deleteDebtAction(debtId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Utang", "Catatan utang dihapus.") {
                repo.deleteDebtIfUnused(debtId)
            }
        }
    }

    fun createSubscriptionAction(sub: SubscriptionBillEntity, onDone: (Result<SubscriptionBillEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Tagihan", "Tagihan '${sub.name}' tersimpan.") {
                repo.createSubscriptionBill(sub)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun updateSubscriptionAmountAction(subscriptionId: String, newAmount: Long, reason: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Ubah Tarif Tagihan", "Tarif tagihan & histori harga diperbarui.") {
                repo.updateSubscriptionAmount(subscriptionId, newAmount, reason)
            }
        }
    }

    fun markSubscriptionPaidAction(subscriptionId: String, overrideAccountId: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Bayar Tagihan", "Tagihan ditandai lunas dan tercatat ke buku besar.") {
                repo.markSubscriptionPaid(subscriptionId, overrideAccountId = overrideAccountId)
            }
        }
    }

    fun snoozeSubscriptionOrReminderAction(targetKind: String, targetId: String, hours: Long = 24L) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Tunda Pengingat", "Jadwal ditunda $hours jam.") {
                repo.snoozeSubscriptionOrReminder(targetKind, targetId, hours)
            }
        }
    }

    fun setSubscriptionActiveAction(subscriptionId: String, active: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Status Tagihan", if (active) "Tagihan diaktifkan." else "Tagihan dinonaktifkan.") {
                repo.setSubscriptionActive(subscriptionId, active)
            }
        }
    }

    fun deleteSubscriptionAction(subscriptionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Tagihan", "Tagihan dihapus.") {
                repo.deleteSubscriptionIfUnused(subscriptionId)
            }
        }
    }

    fun saveRecurringAction(rec: RecurringTransactionEntity, onDone: (Result<RecurringTransactionEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Jadwal Berulang", "Jadwal '${rec.title}' tersimpan.") {
                repo.saveRecurringTransaction(rec)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun setRecurringActiveAction(recurringId: String, active: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Status Jadwal", if (active) "Jadwal diaktifkan." else "Jadwal dijeda.") {
                repo.setRecurringActive(recurringId, active)
            }
        }
    }

    fun deleteRecurringAction(recurringId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Jadwal", "Jadwal berulang dihapus.") {
                repo.deleteRecurringTransaction(recurringId)
            }
        }
    }

    fun saveReminderAction(reminder: com.finora.finance.data.local.ReminderEntity, onDone: (Result<com.finora.finance.data.local.ReminderEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Pengingat", "Pengingat '${reminder.title}' tersimpan.") {
                repo.saveReminder(reminder)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun setReminderCompletedAction(reminderId: String, completed: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Status Pengingat", if (completed) "Pengingat selesai." else "Pengingat dibuka ulang.") {
                repo.setReminderCompleted(reminderId, completed)
            }
        }
    }

    fun deleteReminderAction(reminderId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Pengingat", "Pengingat dihapus.") {
                repo.deleteReminder(reminderId)
            }
        }
    }

    fun saveCalendarCustomEventAction(event: CalendarCustomEventEntity, onDone: (Result<CalendarCustomEventEntity>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Simpan Agenda", "Agenda '${event.title}' tersimpan.") {
                repo.saveCalendarCustomEvent(event)
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun setCalendarCustomEventCompletedAction(eventId: String, completed: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Status Agenda", if (completed) "Agenda selesai." else "Agenda dibuka kembali.") {
                repo.setCalendarCustomEventCompleted(eventId, completed)
            }
        }
    }

    fun deleteCalendarCustomEventAction(eventId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Hapus Agenda", "Agenda kalender dihapus.") {
                repo.deleteCalendarCustomEvent(eventId)
            }
        }
    }

    fun updateEmergencyFundConfigAction(
        targetMonths: Int,
        linkedGoalId: String?,
        essentialCategoryIdsCsv: String,
        monthlyTargetContribution: Long?
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Simpan Dana Darurat", "Konfigurasi dana darurat diperbarui.") {
                repo.updateEmergencyFundConfig(targetMonths, linkedGoalId, essentialCategoryIdsCsv, monthlyTargetContribution)
            }
        }
    }

    fun captureNetWorthSnapshotAction() {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Rekam Kekayaan Bersih", "Snapshot kekayaan bersih bulan ini direkam.") {
                repo.captureNetWorthSnapshot()
            }
        }
    }

    fun setPreferredReportRangeAction(range: String) {
        viewModelScope.launch(Dispatchers.IO) {
            prefsStore.setPreferredReportRange(range)
        }
    }

    fun setNotificationsEnabledAction(enabled: Boolean) {
        updateSettingsOptimistically { it.copy(notificationsEnabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(notificationsEnabled = enabled) }
        }
    }

    fun setDateFormatAction(dateFormat: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(dateFormat = dateFormat) }
        }
    }

    fun setFirstDayOfWeekAction(dayOfWeek: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(firstDayOfWeek = dayOfWeek) }
        }
    }

    fun setDefaultAccountIdAction(accountId: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(defaultAccountId = accountId) }
        }
    }

    fun refreshWidgetsAction() {
        viewModelScope.launch(Dispatchers.IO) {
            mutationExecutor.execute("Perbarui Widget", "Semua widget layar utama diperbarui.") {
                FinoraWidgetUpdater.updateAllWidgets(finoraApp)
            }
        }
    }

    suspend fun runIntegrityAuditNow(): ReconciliationReport = withContext(Dispatchers.IO) {
        repo.runIntegrityAndReconciliation()
    }

    companion object {
        private const val MAX_NOTIFICATION_DRAIN_PER_PASS = 64
    }
}

class MainActivity : FragmentActivity() {
    private var viewModelRef: FinoraViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        applyScreenshotPrivacyFlag(window, true)

        setContent {
            val vm: FinoraViewModel = viewModel()
            SideEffect {
                viewModelRef = vm
            }
            LaunchedEffect(vm) {
                vm.enqueueLaunchIntent(intent)
            }

            val settingsState by vm.settingsState.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDarkTheme = when (settingsState.settings.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> systemDark
            }

            LaunchedEffect(isDarkTheme) {
                val lightDarkScrim = resolveLightSystemBarDarkScrim()
                enableEdgeToEdge(
                    statusBarStyle = if (isDarkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, lightDarkScrim)
                    },
                    navigationBarStyle = if (isDarkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, lightDarkScrim)
                    }
                )
            }

            val effectiveScreenshotPrivacy = remember(settingsState) {
                computeEffectiveScreenshotPrivacy(settingsState)
            }
            LaunchedEffect(effectiveScreenshotPrivacy) {
                applyScreenshotPrivacyFlag(window, effectiveScreenshotPrivacy)
            }

            FinoraTheme(darkTheme = isDarkTheme) {
                FinoraRoot(vm = vm)
            }
        }
    }

    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        viewModelRef?.enqueueLaunchIntent(intent)
    }

    internal fun dispatchLaunchIntent(intent: Intent) {
        // Do not call setIntent(intent): overwriting activity.intent changes its Action from
        // ACTION_MAIN to a custom test action, causing ActivityScenario.activityMatchesIntent()
        // to drop PAUSED/STOPPED/DESTROYED and recreate() lifecycle events.
        viewModelRef?.enqueueLaunchIntent(intent)
    }
}

/** The NavHost has attached its graph once the controller has a current back-stack entry (no exception path). */
internal fun isNavGraphReady(navController: NavHostController): Boolean =
    navController.currentBackStackEntry != null

/**
 * Navigates to a top-level route. Returns false ONLY when the graph is not attached yet (nothing was done, the caller
 * must keep its pending target); true when the request was handled (navigated, already there, or invalid route).
 */
internal fun navigateTopLevel(navController: NavHostController, target: String): Boolean {
    if (!isNavGraphReady(navController)) return false
    if (!isValidTopLevelRoute(target)) return true
    val current = navController.currentBackStackEntry?.destination?.route
    if (current == target) return true
    navController.navigate(target) {
        popUpTo(navController.graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
    return true
}

@Composable
fun FinoraRoot(
    vm: FinoraViewModel = viewModel()
) {
    val settingsState by vm.settingsState.collectAsState()
    val pendingRoute by vm.pendingNavTarget.collectAsState()
    val pendingQuickTxType by vm.pendingQuickTxType.collectAsState()
    val pendingNotificationAction by vm.pendingNotificationAction.collectAsState()
    val activeNotificationContext by vm.activeNotificationContext.collectAsState()
    val notificationPersistenceError by vm.notificationPersistenceError.collectAsState()

    // Diagnostics only: bounded (90 beats) composition heartbeat, active ONLY in debuggable builds (no-op in release).
    // If beats stop while the main thread still answers pings, composition effects are no longer being resumed.
    if ((LocalContext.current.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
        LaunchedEffect(Unit) {
            var beats = 0
            while (beats < 90) {
                delay(1_000L)
                beats++
                android.util.Log.d("FinoraStall", "composition heartbeat n=$beats vm=${System.identityHashCode(vm)}")
            }
        }
    }

    if (!settingsState.isLoaded) {
        SideEffect { android.util.Log.d("FinoraNav", "root branch=startup_guard vm=${System.identityHashCode(vm)} loaded=${settingsState.isLoaded}") }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .testTag("finora_startup_guard")
        )
        return
    }

    if (settingsState.phase == StartupSecurityPhase.SETTINGS_DATABASE_ERROR) {
        SideEffect { android.util.Log.d("FinoraNav", "root branch=security_error_screen phase=${settingsState.phase}") }
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .testTag("security_error_screen"),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = FinoraTheme.colors.error,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Gagal Memuat Pengaturan Keamanan",
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = settingsState.errorMessage ?: "Basis data pengaturan belum siap.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = vm::retrySecurityInitialization,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("security_retry_button")
                ) {
                    Text("Coba Lagi")
                }
            }
        }
        return
    }

    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "home"
    val position by vm.position.collectAsState()
    val transactions by vm.transactions.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val hideAmounts by vm.hideAmounts.collectAsState()

    val homeListState = rememberLazyListState()
    val txListState = rememberLazyListState()

    val navGraphReady = backStack != null
    SideEffect { android.util.Log.d("FinoraNav", "root branch=main vm=${System.identityHashCode(vm)} route=$route destination=${backStack?.destination?.route} graphReady=$navGraphReady pendingRoute=$pendingRoute phase=${settingsState.phase}") }
    LaunchedEffect(settingsState.phase, pendingRoute, navGraphReady) {
        val decision = NavigationGate.decide(
            settingsAvailable = settingsState.phase == StartupSecurityPhase.SETTINGS_AVAILABLE,
            pendingRoute = pendingRoute,
            graphReady = navGraphReady
        )
        android.util.Log.d("FinoraNav", "pendingNav decision=$decision route=$pendingRoute phase=${settingsState.phase} graphReady=$navGraphReady")
        if (decision == NavigationGate.Decision.NAVIGATE && navigateTopLevel(navController, pendingRoute!!)) {
            vm.consumePendingNavTarget()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
        bottomBar = {
            FloatingBottomNavigation(
                currentRoute = route,
                onNavigate = { target -> navigateTopLevel(navController, target) },
                onQuickAdd = { navigateTopLevel(navController, "transactions") }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            pendingNotificationAction?.takeIf { it.lastError != null }?.let { failedNotif ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = FinoraTheme.colors.error.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("pending_notification_retry_banner")
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Aksi notifikasi tertunda gagal: ${failedNotif.lastError}",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = vm::retryPendingNotificationAction,
                                modifier = Modifier.testTag("notif_retry_action_button")
                            ) {
                                Text("Coba Lagi")
                            }
                            TextButton(
                                onClick = vm::dismissPendingNotificationAction,
                                modifier = Modifier.testTag("notif_dismiss_action_button")
                            ) {
                                Text("Tutup")
                            }
                        }
                    }
                }
            }
            NavHost(
                navController = navController,
                startDestination = FinoraRoutes.HOME,
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f)
            ) {
            composable(FinoraRoutes.HOME) {
                LazyColumn(
                    state = homeListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item(key = "home_header") {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column {
                                Text("FINORA", style = MaterialTheme.typography.headlineMedium)
                                Text(
                                    "Pahami Uang Anda · Offline-First",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { navigateTopLevel(navController, FinoraRoutes.MODULES) }) {
                                Icon(Icons.Rounded.Menu, contentDescription = "Menu")
                            }
                        }
                    }
                    notificationPersistenceError?.let { persistErr ->
                        item(key = "home_notif_persistence_error") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = FinoraTheme.colors.warning.copy(alpha = 0.16f),
                                modifier = Modifier.testTag("notification_persistence_error_banner")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = persistErr.message,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = vm::clearNotificationPersistenceError,
                                        modifier = Modifier.testTag("notif_persistence_error_dismiss_button")
                                    ) {
                                        Text("Tutup")
                                    }
                                }
                            }
                        }
                    }
                    item(key = "home_balance_card") {
                        BalanceCard(
                            availableCash = position.totalAvailableCash,
                            netWorth = position.netWorth,
                            totalAssets = position.totalAssets,
                            totalLiabilities = position.totalLiabilities,
                            hideAmounts = hideAmounts,
                            onToggleHide = vm::toggleHideAmounts
                        )
                    }
                    item(key = "home_quick_actions") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { navigateTopLevel(navController, FinoraRoutes.TRANSACTIONS) },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Transaksi", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { navigateTopLevel(navController, FinoraRoutes.BUDGET) },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Anggaran", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { navigateTopLevel(navController, FinoraRoutes.SUBSCRIPTIONS) },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Tagihan", maxLines = 1)
                            }
                        }
                    }
                    val recentActive = transactions.filter { FinancialEngine.isActive(it) }.take(10)
                    if (recentActive.isEmpty()) {
                        item(key = "home_recent_empty") {
                            FinoraEmptyState(
                                title = "Belum ada transaksi",
                                description = "Catat transaksi pertama Anda lewat tombol Transaksi."
                            )
                        }
                    }
                    items(recentActive, key = { it.id }) { tx ->
                        FinanceSummaryCard(
                            label = "${tx.type.name} · ${Formatters.formatDateId(tx.dateMillis)}",
                            value = Formatters.formatIdr(tx.amount, hideAmounts),
                            sublabel = tx.description
                        )
                    }
                }
            }

            composable(FinoraRoutes.TRANSACTIONS) {
                val txs by vm.transactions.collectAsState()
                val accountsState by vm.accounts.collectAsState()
                val cats by vm.categories.collectAsState()
                val opState by vm.operationState.collectAsState()
                Column(modifier = Modifier.fillMaxSize()) {
                    activeNotificationContext?.let { notifCtx ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = FinoraTheme.colors.income.copy(alpha = 0.14f),
                            modifier = Modifier.fillMaxWidth().padding(12.dp).testTag("tx_notification_context_banner")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Catat Pembayaran (${notifCtx.targetKind} · ${notifCtx.targetId})",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = vm::clearNotificationContext) {
                                    Text("Tutup")
                                }
                            }
                        }
                    }
                    TransactionsScreen(
                        transactions = txs,
                        accounts = accountsState,
                        categories = cats,
                        operationState = opState,
                        hideAmounts = hideAmounts,
                        quickTxType = pendingQuickTxType,
                        onClearQuickTxType = vm::clearQuickTxType,
                        onCreatePrimaryAccount = { vm.createSampleAccount("Dompet Utama", 0L) },
                        onRecordTransaction = { tx, done -> vm.recordTransactionAction(tx, done) },
                        onRecordRefund = { parentId, amount, accountId, notes, done ->
                            vm.recordRefundAction(parentId, amount, accountId, notes, done)
                        },
                        onDeleteTransaction = { vm.deleteTransactionAction(it) },
                        onUnvoidTransaction = { vm.unvoidTransactionAction(it) },
                        onDismissOperation = vm::clearOperationState
                    )
                }
            }

            composable(FinoraRoutes.ACCOUNTS) {
                val accounts by vm.accounts.collectAsState(initial = emptyList())
                val opState by vm.operationState.collectAsState()
                AccountsScreen(
                    accounts = accounts,
                    hideAmounts = hideAmounts,
                    operationState = opState,
                    onBack = { navController.popBackStack() },
                    onCreateAccount = vm::createAccountAction,
                    onUpdateAccount = vm::updateAccountAction,
                    onArchiveAccount = vm::setAccountArchivedAction,
                    onDeleteAccount = { vm.deleteAccountAction(it) },
                    onDismissOperation = vm::clearOperationState
                )
            }

            composable(FinoraRoutes.CATEGORIES) {
                val categories by vm.categories.collectAsState(initial = emptyList())
                val opState by vm.operationState.collectAsState()
                CategoriesScreen(
                    categories = categories,
                    operationState = opState,
                    onBack = { navController.popBackStack() },
                    onSaveCategory = vm::saveCategoryAction,
                    onArchiveCategory = vm::setCategoryArchivedAction,
                    onDeleteCategory = { vm.deleteCategoryAction(it) },
                    onDismissOperation = vm::clearOperationState
                )
            }

        composable(FinoraRoutes.BUDGET) {
            val budgets by vm.budgets.collectAsState(initial = emptyList())
            val budgetTxs by vm.transactions.collectAsState()
            val opState by vm.operationState.collectAsState()
            BudgetsScreen(
                budgets = budgets,
                transactions = budgetTxs,
                hideAmounts = hideAmounts,
                operationState = opState,
                onBack = { navController.popBackStack() },
                onSaveBudget = vm::saveBudgetAction,
                onDeleteBudget = { vm.deleteBudgetAction(it) },
                onDismissOperation = vm::clearOperationState
            )
        }

        composable(FinoraRoutes.SAVINGS) {
            val goals by vm.savingsGoals.collectAsState(initial = emptyList())
            val opState by vm.operationState.collectAsState()
            SavingsGoalsScreen(
                goals = goals,
                hideAmounts = hideAmounts,
                operationState = opState,
                onBack = { navController.popBackStack() },
                onSaveGoal = vm::saveSavingsGoalAction,
                onDeleteGoal = { vm.deleteSavingsGoalAction(it) },
                onDismissOperation = vm::clearOperationState
            )
        }

            composable(FinoraRoutes.REPORTS) {
                val monthSummary by vm.monthSummary.collectAsState()
                val positionState by vm.position.collectAsState()
                val monthlyTrend by vm.monthlyTrend.collectAsState()
                val categoryBreakdown by vm.categoryBreakdown.collectAsState()
                val transactionsState by vm.transactions.collectAsState()
                val accountsState by vm.accounts.collectAsState()
                val opState by vm.operationState.collectAsState()
                ReportsScreen(
                    monthSummary = monthSummary,
                    position = positionState,
                    monthlyTrend = monthlyTrend,
                    categoryBreakdown = categoryBreakdown,
                    transactions = transactionsState,
                    accounts = accountsState,
                    operationState = opState,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() },
                    onDismissOperation = vm::clearOperationState
                )
            }

            composable(FinoraRoutes.SETTINGS) {
                SettingsScreenContent(
                    settings = settingsState.settings,
                    onSetThemeMode = vm::setThemeMode,
                    onToggleHideAmounts = vm::toggleHideAmounts,
                    onSetScreenshotPrivacy = vm::setScreenshotPrivacy
                )
            }

            composable(FinoraRoutes.SUBSCRIPTIONS) {
                val subs by vm.subscriptions.collectAsState()
                val accountsState by vm.accounts.collectAsState()
                val summary by vm.subscriptionSummary.collectAsState()
                val opState by vm.operationState.collectAsState()
                SubscriptionsScreen(
                    subscriptions = subs,
                    accounts = accountsState,
                    summary = summary,
                    operationState = opState,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() },
                    onCreate = { sub, done -> vm.createSubscriptionAction(sub, done) },
                    onMarkPaid = { vm.markSubscriptionPaidAction(it) },
                    onSetActive = { id, active -> vm.setSubscriptionActiveAction(id, active) },
                    onDelete = { vm.deleteSubscriptionAction(it) },
                    onUpdateAmount = { id, amount, reason -> vm.updateSubscriptionAmountAction(id, amount, reason) },
                    onDismissOperation = vm::clearOperationState
                )
            }

            composable(FinoraRoutes.MODULES) {
                ModulesHubScreen(
                    onNavigate = { target -> navigateTopLevel(navController, target) },
                    onBack = { navController.popBackStack() }
                )
            }

            // M07 Debts & Receivables
            composable(FinoraRoutes.DEBTS) {
                val debts by vm.debts.collectAsState()
                val payments by vm.debtPayments.collectAsState()
                val accountsState by vm.accounts.collectAsState()
                val opState by vm.operationState.collectAsState()
                DebtsScreen(
                    debts = debts,
                    payments = payments,
                    accounts = accountsState,
                    operationState = opState,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() },
                    onCreateDebt = { direction, name, principal, accountId, rateBps, minPay, priority, due, notes, cashMove, done ->
                        vm.createDebtAction(direction, name, principal, accountId, rateBps, minPay, priority, due, notes, cashMove, done)
                    },
                    onRecordPayment = { debtId, principal, interest, accountId, notes, done ->
                        vm.recordDebtPaymentAction(debtId, principal, interest, accountId, notes, done)
                    },
                    onUpdatePlan = { debtId, rateBps, minPay, priority, due, notes ->
                        vm.updateDebtPlanMetadataAction(debtId, rateBps, minPay, priority, due, notes)
                    },
                    onDeleteDebt = { vm.deleteDebtAction(it) },
                    onCancelDebt = { vm.cancelDebtAction(it) },
                    onDismissOperation = vm::clearOperationState
                )
            }

            // M08 Analytics
            composable(FinoraRoutes.ANALYTICS) {
                val summary by vm.monthSummary.collectAsState()
                val trend by vm.monthlyTrend.collectAsState()
                val breakdown by vm.categoryBreakdown.collectAsState()
                AnalyticsScreen(
                    monthSummary = summary,
                    monthlyTrend = trend,
                    categoryBreakdown = breakdown,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() }
                )
            }

            // M10 Import & Export
            composable(FinoraRoutes.IMPORT_EXPORT) {
                val txs by vm.transactions.collectAsState()
                val accountsState by vm.accounts.collectAsState()
                val cats by vm.categories.collectAsState()
                val opState by vm.operationState.collectAsState()
                ImportExportScreen(
                    transactions = txs,
                    accounts = accountsState,
                    categories = cats,
                    operationState = opState,
                    onBack = { navController.popBackStack() },
                    onCommitImport = { drafts, target, skip, done -> vm.commitImportAction(drafts, target, skip, done) },
                    onDismissOperation = vm::clearOperationState
                )
            }

            // M11 Backup & Restore
            composable(FinoraRoutes.BACKUP_RESTORE) {
                val meta by vm.backupMetadata.collectAsState()
                val opState by vm.operationState.collectAsState()
                BackupRestoreScreen(
                    backupMetadata = meta,
                    operationState = opState,
                    onBack = { navController.popBackStack() },
                    onExportBackup = { passphrase, done -> vm.exportBackupAction(passphrase, done) },
                    onRestoreBackup = { json, passphrase, confirm, done -> vm.restoreBackupAction(json, passphrase, confirm, done) },
                    onDismissOperation = vm::clearOperationState
                )
            }

            // M13 Notifications & Reminders
            composable(FinoraRoutes.NOTIFICATIONS) {
                val remindersState by vm.reminders.collectAsState()
                val recurringState by vm.recurringTransactions.collectAsState()
                val subsState by vm.subscriptions.collectAsState()
                val accountsState by vm.accounts.collectAsState()
                val cats by vm.categories.collectAsState()
                val opState by vm.operationState.collectAsState()
                NotificationsScreen(
                    notificationsEnabled = settingsState.settings.notificationsEnabled,
                    hideAmounts = hideAmounts,
                    reminders = remindersState,
                    recurring = recurringState,
                    subscriptions = subsState,
                    accounts = accountsState,
                    categories = cats,
                    operationState = opState,
                    onBack = { navController.popBackStack() },
                    onSetNotificationsEnabled = vm::setNotificationsEnabledAction,
                    onSaveReminder = { rem, done -> vm.saveReminderAction(rem, done) },
                    onCompleteReminder = { id, done -> vm.setReminderCompletedAction(id, done) },
                    onDeleteReminder = { vm.deleteReminderAction(it) },
                    onSaveRecurring = { rec, done -> vm.saveRecurringAction(rec, done) },
                    onSetRecurringActive = { id, active -> vm.setRecurringActiveAction(id, active) },
                    onDeleteRecurring = { vm.deleteRecurringAction(it) },
                    onProcessDueRecurring = { vm.processDueRecurringAction() },
                    onSnoozeSubscription = { kind, id, hours -> vm.snoozeSubscriptionOrReminderAction(kind, id, hours) },
                    onRefreshWidgets = { vm.refreshWidgetsAction() },
                    onDismissOperation = vm::clearOperationState
                )
            }

            // M14 Global Search
            composable(FinoraRoutes.SEARCH) {
                val corpus by vm.searchCorpus.collectAsState()
                SearchScreen(
                    scope = rememberCoroutineScope(),
                    corpusFlow = remember(corpus) { flowOf(corpus) },
                    onBack = { navController.popBackStack() },
                    onNavigateToResult = { target -> navigateTopLevel(navController, target) },
                    hideAmounts = hideAmounts
                )
            }

            // M17 Financial Calendar
            composable(FinoraRoutes.CALENDAR) {
                val txs by vm.transactions.collectAsState()
                val subsState by vm.subscriptions.collectAsState()
                val recurringState by vm.recurringTransactions.collectAsState()
                val debtsState by vm.debts.collectAsState()
                val remindersState by vm.reminders.collectAsState()
                val customEvents by vm.calendarCustomEvents.collectAsState()
                val opState by vm.operationState.collectAsState()
                FinancialCalendarScreen(
                    transactions = txs,
                    subscriptions = subsState,
                    recurring = recurringState,
                    debts = debtsState,
                    reminders = remindersState,
                    customEvents = customEvents,
                    operationState = opState,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() },
                    onSaveCustomEvent = { ev, done -> vm.saveCalendarCustomEventAction(ev, done) },
                    onCompleteCustomEvent = { id, done -> vm.setCalendarCustomEventCompletedAction(id, done) },
                    onDeleteCustomEvent = { vm.deleteCalendarCustomEventAction(it) },
                    onDismissOperation = vm::clearOperationState
                )
            }

            // M18 Emergency Fund
            composable(FinoraRoutes.EMERGENCY_FUND) {
                val status by vm.emergencyFundStatus.collectAsState()
                val config by vm.emergencyFundConfig.collectAsState()
                val cats by vm.categories.collectAsState()
                val goalsState by vm.savingsGoals.collectAsState()
                val opState by vm.operationState.collectAsState()
                EmergencyFundScreen(
                    status = status,
                    config = config,
                    categories = cats,
                    goals = goalsState,
                    operationState = opState,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() },
                    onSaveConfig = { months, goalId, csv, monthly ->
                        vm.updateEmergencyFundConfigAction(months, goalId, csv, monthly)
                    },
                    onDismissOperation = vm::clearOperationState
                )
            }

            // M19 Cash Flow Forecast
            composable(FinoraRoutes.CASH_FLOW) {
                val forecast by vm.cashFlowForecast.collectAsState()
                CashFlowForecastScreen(
                    forecast = forecast,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() }
                )
            }

            // M20 Net Worth History
            composable(FinoraRoutes.NET_WORTH) {
                val positionState by vm.position.collectAsState()
                val series by vm.netWorthSeries.collectAsState()
                val opState by vm.operationState.collectAsState()
                NetWorthHistoryScreen(
                    position = positionState,
                    series = series,
                    operationState = opState,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() },
                    onCaptureSnapshot = { vm.captureNetWorthSnapshotAction() },
                    onDismissOperation = vm::clearOperationState
                )
            }

            // M21 Debt Payoff Planner
            composable(FinoraRoutes.DEBT_PAYOFF) {
                val payoffVm: DebtPayoffViewModel = viewModel()
                val payoffState by payoffVm.uiState.collectAsState()
                DebtPayoffScreen(
                    strategy = payoffState.strategy,
                    extraMonthlyDigits = payoffState.extraMonthlyDigits,
                    plan = payoffState.plan,
                    isLoading = payoffState.isLoading,
                    validationError = payoffState.validationError,
                    errorMessage = payoffState.errorMessage,
                    hideAmounts = hideAmounts,
                    onBack = { navController.popBackStack() },
                    onSelectStrategy = payoffVm::selectStrategy,
                    onExtraMonthlyChange = payoffVm::onExtraMonthlyDigitsChange,
                    onRetry = payoffVm::retry
                )
            }
        }
    }
    }
}

@Composable
private fun SettingsScreenContent(
    settings: AppSettingsEntity,
    onSetThemeMode: (ThemeMode) -> Unit,
    onToggleHideAmounts: () -> Unit,
    onSetScreenshotPrivacy: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Profil & Keamanan", style = MaterialTheme.typography.headlineMedium)

        // Theme selector
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Tampilan Tema", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        ThemeMode.DARK to "Gelap",
                        ThemeMode.LIGHT to "Terang",
                        ThemeMode.SYSTEM to "Sistem"
                    ).forEach { (mode, label) ->
                        val selected = settings.themeMode == mode
                        OutlinedButton(
                            onClick = { onSetThemeMode(mode) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            colors = if (selected) {
                                ButtonDefaults.outlinedButtonColors(
                                    containerColor = FinoraTheme.colors.secondary.copy(alpha = 0.18f),
                                    contentColor = FinoraTheme.colors.secondary
                                )
                            } else ButtonDefaults.outlinedButtonColors()
                        ) {
                            Text(label, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Privacy & Screenshot protection
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Privasi Layar", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Sembunyikan Nominal Saldo", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Menyamarkan nominal IDR pada layar & widget",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.hideAmounts,
                        onCheckedChange = { onToggleHideAmounts() },
                        modifier = Modifier.testTag("switch_hide_amounts")
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Blokir Screenshot & Rekam Layar", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (settings.screenshotPrivacyEnabled) "Aktif (FLAG_SECURE melarang tangkapan layar)" else "Nonaktif (tangkapan layar diizinkan)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.screenshotPrivacyEnabled,
                        onCheckedChange = { checked -> onSetScreenshotPrivacy(checked) },
                        modifier = Modifier.testTag("switch_screenshot_privacy")
                    )
                }
            }
        }

        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Keamanan Perangkat", style = MaterialTheme.typography.titleMedium)
                Text(
                    "FINORA mengandalkan kunci layar perangkat Android Anda. Aplikasi ini tidak memiliki PIN internal atau kunci biometrik sendiri.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_device_security_notice")
                )
            }
        }
    }
}
