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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.AppSettingsEntity
import com.finora.finance.data.local.DefaultSeedData
import com.finora.finance.data.local.FinoraDatabase
import com.finora.finance.data.repository.FinoraRepository
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.AccountType
import com.finora.finance.domain.model.ThemeMode
import com.finora.finance.notification.NotificationActionIdempotency
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.notification.NotificationActionStore
import com.finora.finance.notification.NotificationStoreError
import com.finora.finance.notification.StoredNotificationAction
import com.finora.finance.notification.StoredNotificationStatus
import com.finora.finance.security.BiometricAuthHelper
import com.finora.finance.security.BiometricAuthenticator
import com.finora.finance.security.PinManagerContract
import com.finora.finance.security.PinSecurityManager
import com.finora.finance.ui.security.PinLockScreen
import com.finora.finance.widget.FinoraWidgetConstants
import com.finora.finance.widget.FinoraWidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicBoolean

class FinoraApp : Application() {
    val database: FinoraDatabase by lazy {
        Room.databaseBuilder(this, FinoraDatabase::class.java, "finora.db")
            .addMigrations(FinoraDatabase.MIGRATION_1_2, FinoraDatabase.MIGRATION_2_3)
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

    @Volatile
    var biometricAuthenticator: BiometricAuthenticator = BiometricAuthHelper

    @Volatile
    internal var pinManagerProvider: (Context) -> PinManagerContract = { ctx ->
        PinSecurityManager(ctx)
    }

    @Volatile
    internal var pinConfiguredChecker: (Context) -> Boolean = { ctx ->
        pinManagerProvider(ctx).hasPinConfigured()
    }

    @Volatile
    internal var settingsReader: suspend () -> AppSettingsEntity? = {
        database.dao().getSettings()
    }

    @Volatile
    internal var notificationActivityLauncher: (Context, Intent) -> Unit = { ctx, launchIntent ->
        ctx.startActivity(launchIntent)
    }
}

enum class StartupSecurityPhase {
    LOADING,
    FRESH_INSTALL_WITHOUT_PIN,
    SETTINGS_AVAILABLE,
    PIN_CONFIGURED,
    SECURITY_CONFIGURATION_MISMATCH,
    SETTINGS_DATABASE_ERROR
}

data class SettingsLoadState(
    val isLoaded: Boolean = false,
    val phase: StartupSecurityPhase = StartupSecurityPhase.LOADING,
    val hasPinConfigured: Boolean = false,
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

internal suspend fun executeEnablePin(
    newPin: String,
    setPin: (String) -> Unit,
    persistPinEnabled: suspend () -> AppSettingsEntity
): Result<AppSettingsEntity> = runCatching {
    setPin(newPin)
    persistPinEnabled()
}

data class NotificationActionContext(
    val action: String,
    val targetKind: String,
    val targetId: String,
    val notificationId: Int
)

internal fun resolveStartupSecurityState(
    seedCompleted: Boolean,
    seedError: String?,
    storedSettings: AppSettingsEntity?,
    settingsReadError: String?,
    hasKeystorePin: Boolean,
    keystoreReadError: String?
): SettingsLoadState {
    if (seedError != null || settingsReadError != null || keystoreReadError != null) {
        val err = seedError ?: settingsReadError ?: keystoreReadError ?: "Gagal membaca status keamanan."
        return SettingsLoadState(
            isLoaded = true,
            phase = StartupSecurityPhase.SETTINGS_DATABASE_ERROR,
            hasPinConfigured = hasKeystorePin,
            settings = (storedSettings ?: DefaultSeedData.defaultSettings()).copy(
                pinEnabled = true,
                screenshotPrivacyEnabled = true
            ),
            errorMessage = err
        )
    }
    if (!seedCompleted) {
        return SettingsLoadState(
            isLoaded = false,
            phase = StartupSecurityPhase.LOADING,
            hasPinConfigured = hasKeystorePin,
            settings = storedSettings ?: DefaultSeedData.defaultSettings()
        )
    }
    if (storedSettings == null) {
        return if (hasKeystorePin) {
            SettingsLoadState(
                isLoaded = true,
                phase = StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH,
                hasPinConfigured = true,
                settings = DefaultSeedData.defaultSettings().copy(
                    pinEnabled = true,
                    screenshotPrivacyEnabled = true
                ),
                errorMessage = "Pengaturan database hilang sementara PIN Keystore masih aktif."
            )
        } else {
            SettingsLoadState(
                isLoaded = true,
                phase = StartupSecurityPhase.SETTINGS_DATABASE_ERROR,
                hasPinConfigured = false,
                settings = DefaultSeedData.defaultSettings().copy(
                    pinEnabled = true,
                    screenshotPrivacyEnabled = true
                ),
                errorMessage = "Pengaturan aplikasi belum tersedia setelah inisialisasi."
            )
        }
    }
    if (storedSettings.pinEnabled || hasKeystorePin) {
        val phase = if (storedSettings.pinEnabled && hasKeystorePin) {
            StartupSecurityPhase.PIN_CONFIGURED
        } else {
            StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH
        }
        return SettingsLoadState(
            isLoaded = true,
            phase = phase,
            hasPinConfigured = hasKeystorePin,
            settings = storedSettings.copy(pinEnabled = true)
        )
    }
    val phase = if (!storedSettings.hasCompletedOnboarding) {
        StartupSecurityPhase.FRESH_INSTALL_WITHOUT_PIN
    } else {
        StartupSecurityPhase.SETTINGS_AVAILABLE
    }
    return SettingsLoadState(
        isLoaded = true,
        phase = phase,
        hasPinConfigured = false,
        settings = storedSettings
    )
}

internal fun computeEffectiveScreenshotPrivacy(
    settingsState: SettingsLoadState,
    isLocked: Boolean
): Boolean {
    if (!settingsState.isLoaded) return true
    if (isLocked) return true
    if (settingsState.phase == StartupSecurityPhase.SETTINGS_DATABASE_ERROR ||
        settingsState.phase == StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH
    ) {
        return true
    }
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

internal fun shouldRelockOnForeground(
    pinEnabled: Boolean,
    lastBackgroundedAtMillis: Long?,
    autoLockTimeoutSec: Int,
    nowMillis: Long = System.currentTimeMillis()
): Boolean {
    if (!pinEnabled || lastBackgroundedAtMillis == null) return false
    val elapsedSec = ((nowMillis - lastBackgroundedAtMillis).coerceAtLeast(0L)) / 1000L
    return elapsedSec >= autoLockTimeoutSec.coerceAtLeast(0)
}

internal fun isValidTopLevelRoute(route: String?): Boolean =
    route in setOf("home", "transactions", "budget", "reports", "settings", "subscriptions")

class FinoraViewModel(app: Application) : AndroidViewModel(app) {
    private val finoraApp = app as FinoraApp
    private val repo = finoraApp.repository
    private val actionStore = finoraApp.notificationActionStore
    private val pinManager: PinManagerContract
        get() = finoraApp.pinManagerProvider(finoraApp)

    val accounts = repo.observeAccounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transactions = repo.observeTransactions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val ledgerEntries = repo.observeLedgerEntries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val debts = repo.observeDebts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val budgets = repo.observeBudgets().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val savingsGoals = repo.observeSavingsGoals().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val categories = repo.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _settingsState = MutableStateFlow(SettingsLoadState())
    val settingsState: StateFlow<SettingsLoadState> = _settingsState.asStateFlow()

    private val _isLocked = MutableStateFlow(true)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _isVerifyingPin = MutableStateFlow(false)
    val isVerifyingPin: StateFlow<Boolean> = _isVerifyingPin.asStateFlow()

    private val _pinError = MutableStateFlow<String?>(null)
    val pinError: StateFlow<String?> = _pinError.asStateFlow()

    private val _pinErrorNonce = MutableStateFlow(0)
    val pinErrorNonce: StateFlow<Int> = _pinErrorNonce.asStateFlow()

    private val _lockoutRemainingSec = MutableStateFlow(0)
    val lockoutRemainingSec: StateFlow<Int> = _lockoutRemainingSec.asStateFlow()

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

    private var lastEffectivePinEnabled: Boolean? = null
    private var lastBackgroundedAtMillis: Long? = null
    private var lockoutJob: Job? = null
    private var securityCollectionJob: Job? = null
    private val consumedNotificationTokens = LinkedHashSet<String>()
    private val notificationExecutionMutex = Mutex()
    private val recoveryInFlight = AtomicBoolean(false)

    val hideAmounts: StateFlow<Boolean> = _settingsState
        .map { it.settings.hideAmounts }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val position = combine(accounts, debts, ledgerEntries) { acc, dbt, le ->
        FinancialEngine.computeFinancialPosition(acc, dbt, le)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        FinancialEngine.computeFinancialPosition(emptyList(), emptyList(), emptyList())
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            actionStore.lastPersistenceError.collect { err ->
                _notificationPersistenceError.value = err
            }
        }
        restorePersistedNotificationStateAsync()
        startSecurityInitialization()
        viewModelScope.launch(Dispatchers.IO) {
            combine(_settingsState, _isLocked, _pendingNotificationAction) { state, locked, pending ->
                Triple(state, locked, pending)
            }.collect { (state, locked, pending) ->
                drainPendingNotificationsIfUnlocked(state, locked, pending)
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
        startSecurityInitialization()
    }

    private fun startSecurityInitialization() {
        securityCollectionJob?.cancel()
        securityCollectionJob = viewModelScope.launch(Dispatchers.IO) {
            val seedResult = runCatching { repo.ensureInitialSeed() }
            if (seedResult.isFailure) {
                val keystoreCheck = runCatching { finoraApp.pinConfiguredChecker(finoraApp) }
                val resolved = resolveStartupSecurityState(
                    seedCompleted = false,
                    seedError = seedResult.exceptionOrNull()?.message ?: "Gagal menginisialisasi database.",
                    storedSettings = null,
                    settingsReadError = null,
                    hasKeystorePin = keystoreCheck.getOrDefault(false),
                    keystoreReadError = keystoreCheck.exceptionOrNull()?.message
                )
                lastEffectivePinEnabled = true
                _isLocked.value = true
                _settingsState.value = resolved
                return@launch
            }

            repo.observeSettings()
                .map<AppSettingsEntity?, Result<AppSettingsEntity?>> { Result.success(it) }
                .catch { e -> emit(Result.failure(e)) }
                .collect { storedResult ->
                    val keystoreCheck = runCatching { finoraApp.pinConfiguredChecker(finoraApp) }
                    val resolved = resolveStartupSecurityState(
                        seedCompleted = true,
                        seedError = null,
                        storedSettings = storedResult.getOrNull(),
                        settingsReadError = storedResult.exceptionOrNull()?.message,
                        hasKeystorePin = keystoreCheck.getOrDefault(false),
                        keystoreReadError = keystoreCheck.exceptionOrNull()?.message
                    )
                    val effectivePinEnabled = resolved.settings.pinEnabled || resolved.hasPinConfigured ||
                        resolved.phase == StartupSecurityPhase.SETTINGS_DATABASE_ERROR
                    val prev = lastEffectivePinEnabled
                    when {
                        prev == null -> {
                            _isLocked.value = effectivePinEnabled
                            if (effectivePinEnabled) syncLockoutCountdown()
                        }
                        !effectivePinEnabled -> {
                            _isLocked.value = false
                        }
                        !prev && effectivePinEnabled -> {
                            _isLocked.value = true
                            syncLockoutCountdown()
                        }
                    }
                    lastEffectivePinEnabled = effectivePinEnabled
                    _settingsState.value = resolved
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

    private fun isUnlockedAndSecurityReady(state: SettingsLoadState, locked: Boolean): Boolean {
        if (locked || !state.isLoaded) return false
        return state.phase != StartupSecurityPhase.LOADING &&
            state.phase != StartupSecurityPhase.SETTINGS_DATABASE_ERROR &&
            state.phase != StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH
    }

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

        viewModelScope.launch(Dispatchers.IO) {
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

    private suspend fun drainPendingNotificationsIfUnlocked(
        state: SettingsLoadState,
        locked: Boolean,
        pending: PendingNotificationAction?
    ) {
        if (pending == null || !isUnlockedAndSecurityReady(state, locked)) return
        if (pending.lastError != null) return

        notificationExecutionMutex.withLock {
            val processedInPass = HashSet<String>()
            val notifMgr = finoraApp.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            while (processedInPass.size < MAX_NOTIFICATION_DRAIN_PER_PASS) {
                val currentState = _settingsState.value
                val currentLocked = _isLocked.value
                if (!isUnlockedAndSecurityReady(currentState, currentLocked)) {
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
                        val res = runCatching {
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
                        val res = runCatching {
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

    fun submitPin(candidate: String) {
        val currentState = _settingsState.value
        if (!currentState.isLoaded) return
        if (!currentState.settings.pinEnabled && !currentState.hasPinConfigured) {
            _isLocked.value = false
            return
        }
        if (_isVerifyingPin.value) return
        _isVerifyingPin.value = true

        viewModelScope.launch(Dispatchers.IO) {
            val verified = runCatching { pinManager.verifyPin(candidate) }.getOrDefault(false)
            if (verified) {
                if (currentState.phase == StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH) {
                    val syncRes = runCatching { repo.updateSettings { it.copy(pinEnabled = true) } }
                    if (syncRes.isFailure) {
                        _pinError.value = syncRes.exceptionOrNull()?.message ?: "Gagal menyinkronkan pengaturan PIN ke database."
                        _isVerifyingPin.value = false
                        return@launch
                    }
                    val updatedSettings = syncRes.getOrThrow()
                    lastEffectivePinEnabled = true
                    _settingsState.update {
                        it.copy(
                            isLoaded = true,
                            phase = StartupSecurityPhase.PIN_CONFIGURED,
                            hasPinConfigured = true,
                            settings = updatedSettings
                        )
                    }
                }
                _pinError.value = null
                _lockoutRemainingSec.value = 0
                lockoutJob?.cancel()
                _isLocked.value = false
            } else {
                val remaining = runCatching { pinManager.getLockoutRemainingSec() }.getOrDefault(0)
                _lockoutRemainingSec.value = remaining
                _pinError.value = if (remaining > 0) {
                    "Terlalu banyak percobaan salah."
                } else {
                    val attempts = runCatching { pinManager.getFailedAttempts() }.getOrDefault(0)
                    "PIN salah ($attempts/5)."
                }
                _pinErrorNonce.value += 1
                if (remaining > 0) startLockoutTicker()
            }
            _isVerifyingPin.value = false
        }
    }

    fun verifyPinForSecurityAction(candidate: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                pinManager.hasPinConfigured() && pinManager.verifyPin(candidate)
            }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                onResult(ok)
            }
        }
    }

    fun recoverMissingKeystorePin(newPin: String, onResult: (Result<Unit>) -> Unit) {
        if (!recoveryInFlight.compareAndSet(false, true)) {
            onResult(Result.failure(IllegalStateException("Proses pemulihan sedang berlangsung.")))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val res = try {
                val attempt = runCatching {
                    require(newPin.length in 4..8 && newPin.all { it.isDigit() }) { "PIN harus 4-8 digit." }
                    pinManager.setPin(newPin)
                    repo.updateSettings { it.copy(pinEnabled = true) }
                    repo.recordAuditLog(
                        action = "SECURITY_KEYSTORE_RECOVERY",
                        entityId = "singleton",
                        summary = "Pemulihan PIN Keystore dengan PIN baru"
                    )
                }
                if (attempt.isSuccess) {
                    lastEffectivePinEnabled = true
                    _pinError.value = null
                    _lockoutRemainingSec.value = 0
                    lockoutJob?.cancel()
                    _settingsState.update {
                        it.copy(
                            isLoaded = true,
                            phase = StartupSecurityPhase.PIN_CONFIGURED,
                            hasPinConfigured = true,
                            settings = it.settings.copy(pinEnabled = true)
                        )
                    }
                    _isLocked.value = false
                }
                attempt
            } finally {
                recoveryInFlight.set(false)
            }
            withContext(Dispatchers.Main) {
                onResult(res)
            }
        }
    }

    fun onBiometricAuthenticated() {
        val currentState = _settingsState.value
        if (!currentState.settings.biometricEnabled) return
        viewModelScope.launch(Dispatchers.IO) {
            if (currentState.phase == StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH) {
                val keystoreHasPin = runCatching { finoraApp.pinConfiguredChecker(finoraApp) }.getOrElse { err ->
                    _pinError.value = err.message ?: "Gagal memeriksa Keystore PIN."
                    return@launch
                }
                if (!keystoreHasPin) {
                    _pinError.value = "PIN Keystore tidak ditemukan. Pulihkan kunci terlebih dahulu."
                    return@launch
                }
                val syncRes = runCatching {
                    repo.updateSettings { it.copy(pinEnabled = true) }
                }
                if (syncRes.isFailure) {
                    _pinError.value = syncRes.exceptionOrNull()?.message
                        ?: "Gagal menyinkronkan pengaturan PIN ke database."
                    return@launch
                }
                val updatedSettings = syncRes.getOrThrow()
                lastEffectivePinEnabled = true
                _pinError.value = null
                _lockoutRemainingSec.value = 0
                lockoutJob?.cancel()
                _settingsState.update {
                    it.copy(
                        isLoaded = true,
                        phase = StartupSecurityPhase.PIN_CONFIGURED,
                        hasPinConfigured = true,
                        settings = updatedSettings
                    )
                }
                _isLocked.value = false
            } else {
                _pinError.value = null
                _lockoutRemainingSec.value = 0
                lockoutJob?.cancel()
                _isLocked.value = false
            }
        }
    }

    fun onBiometricError(message: String) {
        if (message.isNotBlank()) {
            _pinError.value = message
        }
    }

    fun lockNow() {
        val current = _settingsState.value
        if (current.settings.pinEnabled || current.hasPinConfigured) {
            _isLocked.value = true
            syncLockoutCountdown()
        }
    }

    fun onAppBackgrounded(nowMillis: Long = System.currentTimeMillis()) {
        lastBackgroundedAtMillis = nowMillis
    }

    fun onAppForegrounded(nowMillis: Long = System.currentTimeMillis()) {
        val currentState = _settingsState.value
        val pinActive = currentState.settings.pinEnabled || currentState.hasPinConfigured
        if (shouldRelockOnForeground(pinActive, lastBackgroundedAtMillis, currentState.settings.autoLockTimeoutSec, nowMillis)) {
            _isLocked.value = true
            syncLockoutCountdown()
        }
        lastBackgroundedAtMillis = null
    }

    private fun syncLockoutCountdown() {
        viewModelScope.launch(Dispatchers.IO) {
            val remaining = runCatching { pinManager.getLockoutRemainingSec() }.getOrDefault(0)
            _lockoutRemainingSec.value = remaining
            if (remaining > 0) startLockoutTicker()
        }
    }

    private fun startLockoutTicker() {
        lockoutJob?.cancel()
        lockoutJob = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                val rem = runCatching { pinManager.getLockoutRemainingSec() }.getOrDefault(0)
                _lockoutRemainingSec.value = rem
                if (rem <= 0) break
                delay(1000L)
            }
        }
    }

    fun toggleHideAmounts() {
        val nextHide = !_settingsState.value.settings.hideAmounts
        _settingsState.update { it.copy(settings = it.settings.copy(hideAmounts = nextHide)) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(hideAmounts = nextHide) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        _settingsState.update { it.copy(settings = it.settings.copy(themeMode = mode)) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(themeMode = mode) }
        }
    }

    fun setScreenshotPrivacy(enabled: Boolean) {
        _settingsState.update { it.copy(settings = it.settings.copy(screenshotPrivacyEnabled = enabled)) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(screenshotPrivacyEnabled = enabled) }
        }
    }

    fun enablePin(newPin: String, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val settingsRes = executeEnablePin(
                newPin = newPin,
                setPin = { pin -> pinManager.setPin(pin) },
                persistPinEnabled = { repo.updateSettings { it.copy(pinEnabled = true) } }
            )
            val updatedSettings = settingsRes.getOrNull()
            if (updatedSettings != null) {
                lastEffectivePinEnabled = true
                _settingsState.update {
                    it.copy(
                        phase = StartupSecurityPhase.PIN_CONFIGURED,
                        hasPinConfigured = true,
                        settings = updatedSettings
                    )
                }
            }
            val callbackResult: Result<Unit> = settingsRes.map { Unit }
            withContext(Dispatchers.Main) {
                onResult(callbackResult)
            }
        }
    }

    fun disablePin(currentPin: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val verified = runCatching {
                pinManager.hasPinConfigured() && pinManager.verifyPin(currentPin)
            }.getOrDefault(false)
            if (verified) {
                pinManager.clearPin()
                lastEffectivePinEnabled = false
                _isLocked.value = false
                _pinError.value = null
                _settingsState.update {
                    it.copy(
                        phase = StartupSecurityPhase.SETTINGS_AVAILABLE,
                        hasPinConfigured = false,
                        settings = it.settings.copy(pinEnabled = false, biometricEnabled = false)
                    )
                }
                repo.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
            withContext(Dispatchers.Main) {
                onResult(verified)
            }
        }
    }

    fun setBiometricEnabled(enabled: Boolean) {
        val current = _settingsState.value
        if (enabled && (!current.settings.pinEnabled || !current.hasPinConfigured)) return
        _settingsState.update { it.copy(settings = it.settings.copy(biometricEnabled = enabled)) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(biometricEnabled = enabled) }
        }
    }

    fun createSampleAccount(name: String, openingBalance: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.createAccount(name, AccountType.BANK, openingBalance)
        }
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
            val isLocked by vm.isLocked.collectAsState()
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

            val effectiveScreenshotPrivacy = remember(settingsState, isLocked) {
                computeEffectiveScreenshotPrivacy(settingsState, isLocked)
            }
            LaunchedEffect(effectiveScreenshotPrivacy) {
                applyScreenshotPrivacyFlag(window, effectiveScreenshotPrivacy)
            }

            FinoraTheme(darkTheme = isDarkTheme) {
                FinoraRoot(vm = vm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModelRef?.onAppForegrounded()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            viewModelRef?.onAppBackgrounded()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModelRef?.enqueueLaunchIntent(intent)
    }

    internal fun dispatchLaunchIntent(intent: Intent) {
        setIntent(intent)
        viewModelRef?.enqueueLaunchIntent(intent)
    }
}

internal fun navigateTopLevel(navController: NavHostController, target: String) {
    if (!isValidTopLevelRoute(target)) return
    val current = navController.currentBackStackEntry?.destination?.route
    if (current == target) return
    navController.navigate(target) {
        popUpTo(navController.graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
fun FinoraRoot(
    vm: FinoraViewModel = viewModel()
) {
    val settingsState by vm.settingsState.collectAsState()
    val isLocked by vm.isLocked.collectAsState()
    val isVerifyingPin by vm.isVerifyingPin.collectAsState()
    val pinError by vm.pinError.collectAsState()
    val pinErrorNonce by vm.pinErrorNonce.collectAsState()
    val lockoutRemainingSec by vm.lockoutRemainingSec.collectAsState()
    val pendingRoute by vm.pendingNavTarget.collectAsState()
    val pendingQuickTxType by vm.pendingQuickTxType.collectAsState()
    val pendingNotificationAction by vm.pendingNotificationAction.collectAsState()
    val activeNotificationContext by vm.activeNotificationContext.collectAsState()
    val notificationPersistenceError by vm.notificationPersistenceError.collectAsState()

    val context = LocalContext.current
    val biometricAuthenticator =
        (context.applicationContext as? FinoraApp)?.biometricAuthenticator ?: BiometricAuthHelper

    if (!settingsState.isLoaded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .testTag("finora_startup_guard")
        )
        return
    }

    if (settingsState.phase == StartupSecurityPhase.SETTINGS_DATABASE_ERROR) {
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
                    tint = FinoraTokens.ExpenseCoral,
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

    if (isLocked) {
        val activity = context as? FragmentActivity
        val biometricAvailable = remember(context, biometricAuthenticator) {
            biometricAuthenticator.canAuthenticate(context)
        }
        PinLockScreen(
            biometricEnabled = settingsState.settings.biometricEnabled,
            biometricAvailable = biometricAvailable,
            hasPinConfigured = settingsState.hasPinConfigured,
            isVerifying = isVerifyingPin,
            errorNonce = pinErrorNonce,
            lockoutRemainingSec = lockoutRemainingSec,
            errorMessage = pinError,
            onSubmitPin = vm::submitPin,
            onRequestBiometric = {
                if (activity != null && settingsState.settings.biometricEnabled && biometricAvailable) {
                    biometricAuthenticator.prompt(
                        activity = activity,
                        onSuccess = vm::onBiometricAuthenticated,
                        onError = vm::onBiometricError
                    )
                }
            },
            onRecoverKeystoreWithNewPin = vm::recoverMissingKeystorePin
        )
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

    LaunchedEffect(isLocked, settingsState.isLoaded, pendingRoute) {
        if (!isLocked && settingsState.isLoaded && pendingRoute != null) {
            navigateTopLevel(navController, pendingRoute!!)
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
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            composable("home") {
                LazyColumn(
                    state = homeListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item(key = "home_header") {
                        Column {
                            Text("FINORA", style = MaterialTheme.typography.headlineMedium)
                            Text(
                                "Pahami Uang Anda · Offline-First",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    notificationPersistenceError?.let { persistErr ->
                        item(key = "home_notif_persistence_error") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = FinoraTokens.WarningAmber.copy(alpha = 0.16f),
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
                    pendingNotificationAction?.takeIf { it.lastError != null }?.let { failedNotif ->
                        item(key = "home_pending_notif_retry") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = FinoraTokens.ExpenseCoral.copy(alpha = 0.14f),
                                modifier = Modifier.testTag("pending_notification_retry_banner")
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
                                onClick = { navigateTopLevel(navController, "transactions") },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Transaksi", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { navigateTopLevel(navController, "budget") },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Anggaran", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { navigateTopLevel(navController, "subscriptions") },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Tagihan", maxLines = 1)
                            }
                        }
                    }
                    items(transactions.take(10), key = { it.id }) { tx ->
                        FinanceSummaryCard(
                            label = "${tx.type.name} · ${Formatters.formatDateId(tx.dateMillis)}",
                            value = Formatters.formatIdr(tx.amount, hideAmounts),
                            sublabel = tx.description
                        )
                    }
                }
            }

            composable("transactions") {
                LazyColumn(
                    state = txListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "tx_header") {
                        Text("Riwayat Transaksi (${transactions.size})", style = MaterialTheme.typography.headlineMedium)
                    }
                    if (!pendingQuickTxType.isNullOrBlank()) {
                        item(key = "tx_quick_banner") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = FinoraTokens.VioletAccent.copy(alpha = 0.14f)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Aksi Cepat Widget: $pendingQuickTxType",
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = vm::clearQuickTxType) {
                                        Text("Tutup")
                                    }
                                }
                            }
                        }
                    }
                    activeNotificationContext?.let { notifCtx ->
                        item(key = "tx_notification_context_banner") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = FinoraTokens.IncomeEmerald.copy(alpha = 0.14f),
                                modifier = Modifier.testTag("tx_notification_context_banner")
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
                    }
                    if (accounts.isEmpty()) {
                        item(key = "tx_create_primary_account") {
                            Button(
                                onClick = { vm.createSampleAccount("Dompet Utama", 0L) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Buat Akun Dompet Utama")
                            }
                        }
                    }
                    items(transactions, key = { it.id }) { tx ->
                        FinanceSummaryCard(
                            label = "${tx.type.name} · ${Formatters.formatDateId(tx.dateMillis)}",
                            value = Formatters.formatIdr(tx.amount, hideAmounts),
                            sublabel = tx.description
                        )
                    }
                }
            }

            composable("budget") {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text("Anggaran Bulanan", style = MaterialTheme.typography.headlineMedium)
                    BudgetGauge(totalSpent = 0L, monthlyLimit = 0L, segments = emptyList(), hideAmounts = hideAmounts)
                }
            }

            composable("reports") {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Laporan Keuangan", style = MaterialTheme.typography.headlineMedium)
                }
            }

            composable("settings") {
                SettingsScreenContent(
                    settings = settingsState.settings,
                    hasPinConfigured = settingsState.hasPinConfigured,
                    biometricAvailable = remember(context, biometricAuthenticator) {
                        biometricAuthenticator.canAuthenticate(context)
                    },
                    onSetThemeMode = vm::setThemeMode,
                    onToggleHideAmounts = vm::toggleHideAmounts,
                    onSetScreenshotPrivacy = vm::setScreenshotPrivacy,
                    onVerifyPin = vm::verifyPinForSecurityAction,
                    onEnablePin = vm::enablePin,
                    onDisablePin = vm::disablePin,
                    onSetBiometricEnabled = vm::setBiometricEnabled,
                    onLockNow = vm::lockNow
                )
            }

            composable("subscriptions") {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Langganan & Tagihan Rutin", style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
    }
}

@Composable
private fun SettingsScreenContent(
    settings: AppSettingsEntity,
    hasPinConfigured: Boolean,
    biometricAvailable: Boolean,
    onSetThemeMode: (ThemeMode) -> Unit,
    onToggleHideAmounts: () -> Unit,
    onSetScreenshotPrivacy: (Boolean) -> Unit,
    onVerifyPin: (String, (Boolean) -> Unit) -> Unit,
    onEnablePin: (String, (Result<Unit>) -> Unit) -> Unit,
    onDisablePin: (String, (Boolean) -> Unit) -> Unit,
    onSetBiometricEnabled: (Boolean) -> Unit,
    onLockNow: () -> Unit
) {
    var showSetPinDialog by remember { mutableStateOf(false) }
    var showDisablePinDialog by remember { mutableStateOf(false) }
    var showDisablePrivacyPinDialog by remember { mutableStateOf(false) }
    var pinDraft by remember { mutableStateOf("") }
    var pinDialogError by remember { mutableStateOf<String?>(null) }
    var dialogBusy by remember { mutableStateOf(false) }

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
                                    containerColor = FinoraTokens.VioletAccent.copy(alpha = 0.18f),
                                    contentColor = FinoraTokens.VioletAccent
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
                        onCheckedChange = { checked ->
                            if (!checked && settings.pinEnabled && hasPinConfigured) {
                                pinDraft = ""
                                pinDialogError = null
                                dialogBusy = false
                                showDisablePrivacyPinDialog = true
                            } else {
                                onSetScreenshotPrivacy(checked)
                            }
                        },
                        modifier = Modifier.testTag("switch_screenshot_privacy")
                    )
                }
            }
        }

        // PIN & Biometric Security
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Kunci Aplikasi", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Kunci PIN", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            when {
                                settings.pinEnabled && hasPinConfigured -> "Aktif (PBKDF2 Keystore)"
                                settings.pinEnabled && !hasPinConfigured -> "PIN Keystore perlu dipulihkan"
                                else -> "Belum aktif"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = {
                            pinDraft = ""
                            pinDialogError = null
                            dialogBusy = false
                            if (settings.pinEnabled && hasPinConfigured) {
                                showDisablePinDialog = true
                            } else {
                                showSetPinDialog = true
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("settings_pin_action_button")
                    ) {
                        Text(
                            when {
                                settings.pinEnabled && hasPinConfigured -> "Nonaktifkan"
                                settings.pinEnabled && !hasPinConfigured -> "Pulihkan PIN"
                                else -> "Atur PIN"
                            }
                        )
                    }
                }

                if (settings.pinEnabled && hasPinConfigured) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Autentikasi Biometrik", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (biometricAvailable) "Sidik jari / wajah siap digunakan" else "Perangkat keras biometrik belum tersedia",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.biometricEnabled,
                            enabled = biometricAvailable,
                            onCheckedChange = onSetBiometricEnabled,
                            modifier = Modifier.testTag("switch_biometric")
                        )
                    }
                    OutlinedButton(
                        onClick = onLockNow,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("settings_lock_now_button")
                    ) {
                        Text("Kunci Aplikasi Sekarang")
                    }
                }
            }
        }
    }

    if (showSetPinDialog) {
        AlertDialog(
            onDismissRequest = { if (!dialogBusy) showSetPinDialog = false },
            title = { Text("Atur PIN Keamanan") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Masukkan 4–8 digit angka PIN baru.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = pinDraft,
                        onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pinDraft = it },
                        label = { Text("PIN Baru") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.testTag("settings_set_pin_input")
                    )
                    if (!pinDialogError.isNullOrBlank()) {
                        Text(pinDialogError!!, color = FinoraTokens.ExpenseCoral, style = MaterialTheme.typography.labelMedium)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !dialogBusy,
                    onClick = {
                        dialogBusy = true
                        onEnablePin(pinDraft) { res ->
                            dialogBusy = false
                            if (res.isSuccess) {
                                showSetPinDialog = false
                            } else {
                                pinDialogError = res.exceptionOrNull()?.message ?: "PIN harus 4–8 digit."
                            }
                        }
                    },
                    modifier = Modifier.testTag("settings_set_pin_confirm")
                ) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(enabled = !dialogBusy, onClick = { showSetPinDialog = false }) { Text("Batal") }
            }
        )
    }

    if (showDisablePinDialog) {
        AlertDialog(
            onDismissRequest = { if (!dialogBusy) showDisablePinDialog = false },
            title = { Text("Nonaktifkan PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Masukkan PIN saat ini untuk menonaktifkan kunci.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = pinDraft,
                        onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pinDraft = it },
                        label = { Text("PIN Saat Ini") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.testTag("settings_disable_pin_input")
                    )
                    if (!pinDialogError.isNullOrBlank()) {
                        Text(pinDialogError!!, color = FinoraTokens.ExpenseCoral, style = MaterialTheme.typography.labelMedium)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !dialogBusy,
                    onClick = {
                        dialogBusy = true
                        onDisablePin(pinDraft) { ok ->
                            dialogBusy = false
                            if (ok) {
                                showDisablePinDialog = false
                            } else {
                                pinDialogError = "PIN saat ini salah."
                            }
                        }
                    },
                    modifier = Modifier.testTag("settings_disable_pin_confirm")
                ) { Text("Nonaktifkan") }
            },
            dismissButton = {
                TextButton(enabled = !dialogBusy, onClick = { showDisablePinDialog = false }) { Text("Batal") }
            }
        )
    }

    if (showDisablePrivacyPinDialog) {
        AlertDialog(
            onDismissRequest = { if (!dialogBusy) showDisablePrivacyPinDialog = false },
            title = { Text("Konfirmasi PIN Privasi") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Masukkan PIN Anda untuk menonaktifkan blokir screenshot saat aplikasi terbuka.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = pinDraft,
                        onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pinDraft = it },
                        label = { Text("PIN Saat Ini") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.testTag("screenshot_privacy_pin_input")
                    )
                    if (!pinDialogError.isNullOrBlank()) {
                        Text(pinDialogError!!, color = FinoraTokens.ExpenseCoral, style = MaterialTheme.typography.labelMedium)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !dialogBusy,
                    onClick = {
                        dialogBusy = true
                        onVerifyPin(pinDraft) { ok ->
                            dialogBusy = false
                            if (ok) {
                                onSetScreenshotPrivacy(false)
                                showDisablePrivacyPinDialog = false
                            } else {
                                pinDialogError = "PIN saat ini salah."
                            }
                        }
                    },
                    modifier = Modifier.testTag("screenshot_privacy_pin_confirm_button")
                ) { Text("Konfirmasi") }
            },
            dismissButton = {
                TextButton(enabled = !dialogBusy, onClick = { showDisablePrivacyPinDialog = false }) { Text("Batal") }
            },
            modifier = Modifier.testTag("screenshot_privacy_pin_dialog")
        )
    }
}
