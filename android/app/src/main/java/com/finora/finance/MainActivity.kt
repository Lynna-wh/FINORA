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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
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
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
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
import com.finora.finance.ui.security.PinLockScreen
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

    val preferencesStore: FinoraPreferencesStore by lazy {
        FinoraPreferencesStore(this)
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

internal enum class PinTransitionAction {
    SET_LOCKED,
    KEEP_UNLOCKED,
    UNLOCK,
    NO_OP
}

/**
 * Product scope change: in-app PIN locking (and PIN-dependent biometric unlock) is deferred to
 * Future Features for the current release. Keep [PinSecurityController] and [PinLockScreen]
 * isolated and reversible without destructively modifying Room schema or persisted settings rows.
 */
internal const val APP_PIN_FEATURE_ENABLED: Boolean = false

/**
 * Authoritative security-state controller shared across startup/Room Flow observation and all
 * PIN/biometric/recovery writers.
 *
 * When [pinFeatureEnabled] is false, legacy Room flags (`pinEnabled`, `biometricEnabled`) and
 * pre-existing Keystore PIN material are ignored non-destructively so the app never locks out.
 */
internal class PinSecurityController(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ensureInitialSeed: suspend () -> Unit,
    private val observeSettings: () -> Flow<AppSettingsEntity?>,
    private val readAuthoritativeSettings: suspend () -> AppSettingsEntity?,
    private val updateSettings: suspend ((AppSettingsEntity) -> AppSettingsEntity) -> AppSettingsEntity,
    private val isKeystorePinConfigured: suspend () -> Boolean,
    private val verifyKeystorePin: suspend (String) -> Boolean,
    private val setKeystorePin: suspend (String) -> Unit,
    private val clearKeystorePin: suspend () -> Unit,
    private val prepareKeystorePin: suspend (String) -> Any = { it },
    private val writePreparedKeystorePin: suspend (String, Any) -> Unit = { pin, _ -> setKeystorePin(pin) },
    private val verifyStoredKeystorePinMatches: suspend (String, Any) -> Boolean = { pin, _ -> verifyKeystorePin(pin) },
    private val recordAuditLog: suspend (String, String, String) -> Unit = { _, _, _ -> },
    private val onLockedApplied: () -> Unit = {},
    private val pinFeatureEnabled: Boolean = APP_PIN_FEATURE_ENABLED,
    private val maxTransientFlowRetries: Int = DEFAULT_MAX_TRANSIENT_FLOW_RETRIES,
    private val transientRetryDelayMs: Long = DEFAULT_TRANSIENT_FLOW_RETRY_DELAY_MS,
    private val healthySubscriptionStabilityMs: Long = DEFAULT_HEALTHY_SUBSCRIPTION_STABILITY_MS
) {
    private val _settingsState = MutableStateFlow(SettingsLoadState())
    val settingsState: StateFlow<SettingsLoadState> = _settingsState.asStateFlow()

    private val _isLocked = MutableStateFlow(pinFeatureEnabled)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    // Strict lock acquisition order when nested: stateMutex -> keystoreWriteMutex.
    private val stateMutex = Mutex()
    private val keystoreWriteMutex = Mutex()
    private val opLock = Any()

    private var lastEffectivePinEnabled: Boolean? = null
    private var securityEpoch: Long = 0L
    private var nextOpId: Long = 0L
    private var maxClaimedKeystoreOpId: Long = 0L
    private var activeKeystoreWriterOpId: Long = 0L
    private var completedEnableOpId: Long = 0L
    private var lastCommittedEnableEpoch: Long = 0L
    private var lastSecurityCommitEpoch: Long = 0L
    private var lastDisableEpoch: Long = 0L
    private var lastExternalLockEpoch: Long = 0L

    private var collectionJob: Job? = null

    private val _reconciliationCount = MutableStateFlow(0L)
    internal val reconciliationCount: StateFlow<Long> = _reconciliationCount.asStateFlow()

    @Volatile
    internal var rejectedStaleCollectorCountForTest: Int = 0
        private set

    @Volatile
    internal var cancelledCollectorCountForTest: Int = 0
        private set

    @Volatile
    internal var staleFlowFailureIgnoredCountForTest: Int = 0
        private set

    @Volatile
    internal var totalFlowSubscriptionsForTest: Int = 0
        private set

    @Volatile
    internal var currentFlowRetryAttemptForTest: Int = 0
        private set

    @Volatile
    internal var retryBudgetResetCountForTest: Int = 0
        private set

    @Volatile
    internal var exhaustedRetryLoopCountForTest: Int = 0
        private set

    @Volatile
    internal var onBeforeAcquireMutexInCollectorForTest: (suspend () -> Unit)? = null

    @Volatile
    internal var onBeforeKeystoreWriteInEnableForTest: (suspend (String) -> Unit)? = null

    @Volatile
    internal var onAfterKeystoreWriteInEnableForTest: (suspend (String) -> Unit)? = null

    fun start() {
        collectionJob?.cancel()
        synchronized(opLock) {
            currentFlowRetryAttemptForTest = 0
        }
        collectionJob = scope.launch(ioDispatcher) {
            val seedRes = runCatching { ensureInitialSeed() }
            if (seedRes.isFailure) {
                val seedErr = seedRes.exceptionOrNull()
                if (seedErr is CancellationException) throw seedErr
                val keystoreCheck = if (pinFeatureEnabled) {
                    runCatching { isKeystorePinConfigured() }
                } else {
                    Result.success(false)
                }
                val resolved = resolveStartupSecurityState(
                    seedCompleted = false,
                    seedError = seedErr?.message ?: "Gagal menginisialisasi database.",
                    storedSettings = null,
                    settingsReadError = null,
                    hasKeystorePin = keystoreCheck.getOrDefault(false),
                    keystoreReadError = keystoreCheck.exceptionOrNull()?.message,
                    pinFeatureEnabled = pinFeatureEnabled
                )
                stateMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    synchronized(opLock) {
                        securityEpoch += 1L
                    }
                    lastEffectivePinEnabled = pinFeatureEnabled
                    _isLocked.value = pinFeatureEnabled
                    _settingsState.value = resolved
                    _reconciliationCount.value += 1L
                }
                if (pinFeatureEnabled) onLockedApplied()
                return@launch
            }

            // A subscription resets the consecutive transient retry budget only after staying open
            // and healthy (reconciled without DB/security error) for healthySubscriptionStabilityMs.
            var flowRetryAttempt = 0
            while (currentCoroutineContext().isActive) {
                val subscriptionEpoch = synchronized(opLock) { securityEpoch }
                val attemptStateMutex = Mutex()
                var flowErrored = false
                var subscriptionFailed = false
                var stabilityJob: Job? = null

                fun cancelStabilityTimerLocked() {
                    stabilityJob?.cancel()
                    stabilityJob = null
                }

                try {
                    coroutineScope {
                        val attemptScope = this
                        totalFlowSubscriptionsForTest += 1
                        observeSettings()
                            .map<AppSettingsEntity?, Result<AppSettingsEntity?>> { stored ->
                                Result.success(stored)
                            }
                            .catch { e ->
                                if (e is CancellationException) throw e
                                attemptStateMutex.withLock {
                                    flowErrored = true
                                    subscriptionFailed = true
                                    cancelStabilityTimerLocked()
                                }
                                emit(Result.failure(e))
                            }
                            .collectLatest { storedResult ->
                                try {
                                    val reconciledHealthy = processObservedEmission(
                                        storedResult = storedResult,
                                        subscriptionEpoch = subscriptionEpoch
                                    )
                                    attemptStateMutex.withLock {
                                        if (!reconciledHealthy || subscriptionFailed) {
                                            cancelStabilityTimerLocked()
                                        } else if (stabilityJob == null && currentCoroutineContext().isActive) {
                                            val resetAfterMs = healthySubscriptionStabilityMs.coerceAtLeast(0L)
                                            stabilityJob = attemptScope.launch {
                                                if (resetAfterMs > 0L) {
                                                    delay(resetAfterMs)
                                                }
                                                attemptStateMutex.withLock {
                                                    if (!subscriptionFailed && !flowErrored) {
                                                        synchronized(opLock) {
                                                            flowRetryAttempt = 0
                                                            currentFlowRetryAttemptForTest = 0
                                                            retryBudgetResetCountForTest += 1
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } catch (ce: CancellationException) {
                                    cancelledCollectorCountForTest += 1
                                    throw ce
                                }
                            }
                        attemptStateMutex.withLock {
                            cancelStabilityTimerLocked()
                        }
                    }
                } finally {
                    stabilityJob?.cancel()
                }

                val didError = attemptStateMutex.withLock { flowErrored }
                if (!didError) {
                    break
                }
                val exhausted = synchronized(opLock) {
                    if (flowRetryAttempt >= maxTransientFlowRetries.coerceAtLeast(0)) {
                        exhaustedRetryLoopCountForTest += 1
                        true
                    } else {
                        flowRetryAttempt += 1
                        currentFlowRetryAttemptForTest = flowRetryAttempt
                        false
                    }
                }
                if (exhausted) {
                    break
                }
                delay(transientRetryDelayMs.coerceAtLeast(1L))
            }
        }
    }

    fun stop() {
        collectionJob?.cancel()
        collectionJob = null
    }

    private suspend fun processObservedEmission(
        storedResult: Result<AppSettingsEntity?>,
        subscriptionEpoch: Long
    ): Boolean {
        currentCoroutineContext().ensureActive()
        val preEpoch = synchronized(opLock) { securityEpoch }
        if (storedResult.isFailure) {
            val flowErr = storedResult.exceptionOrNull()
            if (flowErr is CancellationException) throw flowErr
            onBeforeAcquireMutexInCollectorForTest?.invoke()
            currentCoroutineContext().ensureActive()

            var lockedTriggered = false
            var reconciledHealthy = false
            stateMutex.withLock {
                currentCoroutineContext().ensureActive()
                val currentEpoch = synchronized(opLock) { securityEpoch }
                if (preEpoch != currentEpoch) {
                    rejectedStaleCollectorCountForTest += 1
                    staleFlowFailureIgnoredCountForTest += 1
                    _reconciliationCount.value += 1L
                    return@withLock
                }

                val committedAfterSubscription = synchronized(opLock) {
                    lastSecurityCommitEpoch > subscriptionEpoch
                }
                val action = reconcileFromAuthoritativeLocked(
                    markExternalActivationAsLock = true,
                    advanceEpochOnChange = true,
                    flowObservationError = if (committedAfterSubscription) {
                        null
                    } else {
                        flowErr?.message ?: "Gagal membaca status keamanan."
                    }
                )
                val currentPhase = _settingsState.value.phase
                if (committedAfterSubscription && currentPhase != StartupSecurityPhase.SETTINGS_DATABASE_ERROR) {
                    staleFlowFailureIgnoredCountForTest += 1
                }
                reconciledHealthy = currentPhase != StartupSecurityPhase.SETTINGS_DATABASE_ERROR &&
                    currentPhase != StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH
                lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                _reconciliationCount.value += 1L
            }
            if (lockedTriggered) {
                onLockedApplied()
            }
            return reconciledHealthy
        }

        // Unlocked cancellable pre-read: allows collectLatest to supersede slow reads cleanly.
        runCatching { readAuthoritativeSettings() }.onFailure { if (it is CancellationException) throw it }
        if (pinFeatureEnabled) {
            runCatching { isKeystorePinConfigured() }.onFailure { if (it is CancellationException) throw it }
        }
        onBeforeAcquireMutexInCollectorForTest?.invoke()
        currentCoroutineContext().ensureActive()

        var lockedTriggered = false
        var reconciledHealthy = false
        stateMutex.withLock {
            currentCoroutineContext().ensureActive()
            val currentEpoch = synchronized(opLock) { securityEpoch }
            if (preEpoch != currentEpoch) {
                // Superseded by an authoritative security-state mutation while collector was in flight.
                rejectedStaleCollectorCountForTest += 1
                _reconciliationCount.value += 1L
                return@withLock
            }
            val action = reconcileFromAuthoritativeLocked(
                markExternalActivationAsLock = true,
                advanceEpochOnChange = true
            )
            val currentPhase = _settingsState.value.phase
            reconciledHealthy = currentPhase != StartupSecurityPhase.SETTINGS_DATABASE_ERROR &&
                currentPhase != StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH
            lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
            _reconciliationCount.value += 1L
        }
        if (lockedTriggered) {
            onLockedApplied()
        }
        return reconciledHealthy
    }

    private suspend fun reconcileFromAuthoritativeLocked(
        markExternalActivationAsLock: Boolean,
        advanceEpochOnChange: Boolean,
        flowObservationError: String? = null
    ): PinTransitionAction {
        val dbResult = runCatching { readAuthoritativeSettings() }
        val dbErr = dbResult.exceptionOrNull()
        if (dbErr is CancellationException) throw dbErr
        val keystoreResult = if (pinFeatureEnabled) {
            runCatching { isKeystorePinConfigured() }
        } else {
            Result.success(false)
        }
        val ksErr = keystoreResult.exceptionOrNull()
        if (ksErr is CancellationException) throw ksErr

        val resolved = resolveStartupSecurityState(
            seedCompleted = true,
            seedError = null,
            storedSettings = dbResult.getOrNull(),
            settingsReadError = dbErr?.message ?: flowObservationError,
            hasKeystorePin = keystoreResult.getOrDefault(false),
            keystoreReadError = ksErr?.message,
            pinFeatureEnabled = pinFeatureEnabled
        )
        if (!pinFeatureEnabled) {
            if (advanceEpochOnChange && lastEffectivePinEnabled != false) {
                synchronized(opLock) { securityEpoch += 1L }
            }
            lastEffectivePinEnabled = false
            _isLocked.value = false
            _settingsState.value = resolved
            return PinTransitionAction.UNLOCK
        }

        val effectivePinEnabled = resolved.settings.pinEnabled ||
            resolved.hasPinConfigured ||
            resolved.phase == StartupSecurityPhase.SETTINGS_DATABASE_ERROR
        val failClosedPhase =
            resolved.phase == StartupSecurityPhase.SETTINGS_DATABASE_ERROR ||
                resolved.phase == StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH
        val prev = lastEffectivePinEnabled
        val action = when {
            prev == null -> {
                if (effectivePinEnabled) PinTransitionAction.SET_LOCKED else PinTransitionAction.UNLOCK
            }
            !effectivePinEnabled -> PinTransitionAction.UNLOCK
            failClosedPhase && !_isLocked.value -> PinTransitionAction.SET_LOCKED
            !prev && effectivePinEnabled -> {
                if (markExternalActivationAsLock) PinTransitionAction.SET_LOCKED else PinTransitionAction.KEEP_UNLOCKED
            }
            else -> PinTransitionAction.NO_OP
        }
        lastEffectivePinEnabled = effectivePinEnabled
        when (action) {
            PinTransitionAction.SET_LOCKED -> {
                if (advanceEpochOnChange) {
                    synchronized(opLock) {
                        securityEpoch += 1L
                        if (markExternalActivationAsLock && (prev == false || failClosedPhase)) {
                            lastExternalLockEpoch = securityEpoch
                            activeKeystoreWriterOpId = 0L
                        }
                    }
                }
                _isLocked.value = true
            }
            PinTransitionAction.UNLOCK -> {
                if (advanceEpochOnChange && prev != false) {
                    synchronized(opLock) { securityEpoch += 1L }
                }
                _isLocked.value = false
            }
            PinTransitionAction.KEEP_UNLOCKED -> {
                _isLocked.value = false
            }
            PinTransitionAction.NO_OP -> Unit
        }
        _settingsState.value = resolved
        return action
    }

    private suspend fun cleanupOwnUncommittedWriteOnCancel(opId: Long) {
        withContext(NonCancellable) {
            stateMutex.withLock {
                keystoreWriteMutex.withLock {
                    val stillOwnsUncommitted = synchronized(opLock) {
                        activeKeystoreWriterOpId == opId && completedEnableOpId < opId
                    }
                    if (stillOwnsUncommitted) {
                        runCatching { clearKeystorePin() }
                        synchronized(opLock) {
                            if (activeKeystoreWriterOpId == opId) {
                                activeKeystoreWriterOpId = 0L
                            }
                            securityEpoch += 1L
                        }
                        reconcileFromAuthoritativeLocked(
                            markExternalActivationAsLock = true,
                            advanceEpochOnChange = false
                        )
                        _reconciliationCount.value += 1L
                    }
                }
            }
        }
    }

    suspend fun enablePin(newPin: String): Result<Unit> = withContext(ioDispatcher) {
        if (!pinFeatureEnabled) {
            return@withContext Result.failure(UnsupportedOperationException("Fitur kunci PIN ditangguhkan untuk rilis ini."))
        }
        if (newPin.length !in 4..8 || !newPin.all { it.isDigit() }) {
            return@withContext Result.failure(IllegalArgumentException("PIN harus 4-8 digit."))
        }

        val (opId, startEpoch) = synchronized(opLock) {
            val id = ++nextOpId
            id to securityEpoch
        }

        // Phase 1 (unlocked): expensive PIN preparation / PBKDF2 work outside all mutexes.
        val preparedPayload: Any = try {
            prepareKeystorePin(newPin)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            var lockedTriggered = false
            stateMutex.withLock {
                val superseded = synchronized(opLock) {
                    completedEnableOpId > opId || activeKeystoreWriterOpId > opId
                }
                if (!superseded) {
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = true
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                }
                _reconciliationCount.value += 1L
            }
            if (lockedTriggered) onLockedApplied()
            return@withContext Result.failure(err)
        }

        currentCoroutineContext().ensureActive()
        onBeforeKeystoreWriteInEnableForTest?.invoke(newPin)
        currentCoroutineContext().ensureActive()

        // Phase 2: Serialized Keystore mutation under keystoreWriteMutex with generation ownership check.
        var wroteKeystore = false
        val writeFailure: Throwable? = try {
            keystoreWriteMutex.withLock {
                currentCoroutineContext().ensureActive()
                val rejectReason = synchronized(opLock) {
                    when {
                        lastDisableEpoch > startEpoch -> "Aktivasi PIN dibatalkan karena PIN dinonaktifkan."
                        lastExternalLockEpoch > startEpoch -> "PIN diaktifkan secara eksternal; buka kunci aplikasi terlebih dahulu."
                        completedEnableOpId > opId -> "Aktivasi PIN digantikan oleh operasi yang sudah selesai."
                        maxClaimedKeystoreOpId > opId -> "Aktivasi PIN digantikan oleh penulisan PIN lebih baru."
                        else -> {
                            maxClaimedKeystoreOpId = opId
                            activeKeystoreWriterOpId = opId
                            null
                        }
                    }
                }
                if (rejectReason != null) {
                    IllegalStateException(rejectReason)
                } else {
                    writePreparedKeystorePin(newPin, preparedPayload)
                    wroteKeystore = true
                    null
                }
            }
        } catch (ce: CancellationException) {
            if (wroteKeystore) {
                cleanupOwnUncommittedWriteOnCancel(opId)
            } else {
                synchronized(opLock) {
                    if (activeKeystoreWriterOpId == opId) activeKeystoreWriterOpId = 0L
                }
            }
            throw ce
        } catch (err: Throwable) {
            synchronized(opLock) {
                if (activeKeystoreWriterOpId == opId) {
                    activeKeystoreWriterOpId = 0L
                }
            }
            err
        }

        if (writeFailure != null) {
            var lockedTriggered = false
            stateMutex.withLock {
                val superseded = synchronized(opLock) {
                    completedEnableOpId > opId || activeKeystoreWriterOpId > opId
                }
                if (!superseded) {
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = true
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                }
                _reconciliationCount.value += 1L
            }
            if (lockedTriggered) onLockedApplied()
            return@withContext Result.failure(writeFailure)
        }

        try {
            currentCoroutineContext().ensureActive()
            onAfterKeystoreWriteInEnableForTest?.invoke(newPin)
            currentCoroutineContext().ensureActive()
        } catch (ce: CancellationException) {
            cleanupOwnUncommittedWriteOnCancel(opId)
            throw ce
        }

        // Phase 3: Atomic ownership verification + DB commit under stateMutex -> keystoreWriteMutex.
        var lockedTriggered = false
        val result: Result<Unit> = stateMutex.withLock {
            keystoreWriteMutex.withLock {
                val abortMsg = synchronized(opLock) {
                    when {
                        lastDisableEpoch > startEpoch -> "Aktivasi PIN dibatalkan karena PIN dinonaktifkan."
                        lastExternalLockEpoch > startEpoch -> "PIN diaktifkan secara eksternal; buka kunci aplikasi terlebih dahulu."
                        activeKeystoreWriterOpId != opId || completedEnableOpId > opId ->
                            "Aktivasi PIN digantikan oleh operasi keamanan lain."
                        else -> null
                    }
                }
                if (abortMsg != null) {
                    val shouldCleanupOwnLateKeystore = synchronized(opLock) {
                        wroteKeystore &&
                            lastDisableEpoch > startEpoch &&
                            activeKeystoreWriterOpId == opId &&
                            lastCommittedEnableEpoch <= lastDisableEpoch
                    }
                    if (shouldCleanupOwnLateKeystore) {
                        runCatching { clearKeystorePin() }
                        synchronized(opLock) {
                            if (activeKeystoreWriterOpId == opId) activeKeystoreWriterOpId = 0L
                        }
                    }
                    val supersededByNewerEnable = synchronized(opLock) {
                        completedEnableOpId > opId || activeKeystoreWriterOpId > opId
                    }
                    if (!supersededByNewerEnable) {
                        val action = reconcileFromAuthoritativeLocked(
                            markExternalActivationAsLock = true,
                            advanceEpochOnChange = true
                        )
                        lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    }
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(IllegalStateException(abortMsg))
                }

                val persistRes = runCatching { updateSettings { it.copy(pinEnabled = true) } }
                if (persistRes.isFailure) {
                    val err = persistRes.exceptionOrNull()!!
                    if (err is CancellationException) throw err
                    synchronized(opLock) {
                        securityEpoch += 1L
                        if (activeKeystoreWriterOpId == opId) {
                            activeKeystoreWriterOpId = 0L
                        }
                    }
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(err)
                }

                val updatedSettings = persistRes.getOrThrow()
                val keystoreCheck = runCatching { isKeystorePinConfigured() }
                val hasPin = keystoreCheck.getOrElse { err ->
                    if (err is CancellationException) throw err
                    synchronized(opLock) { securityEpoch += 1L }
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(err)
                }
                val matchCheck = if (hasPin) {
                    runCatching { verifyStoredKeystorePinMatches(newPin, preparedPayload) }
                } else {
                    Result.success(false)
                }
                val pinMatches = matchCheck.getOrElse { err ->
                    if (err is CancellationException) throw err
                    synchronized(opLock) { securityEpoch += 1L }
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(err)
                }
                val stillOwner = synchronized(opLock) { activeKeystoreWriterOpId == opId }
                if (!hasPin || !pinMatches || !stillOwner) {
                    synchronized(opLock) { securityEpoch += 1L }
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(
                        IllegalStateException("PIN Keystore tidak cocok dengan operasi aktivasi yang dikomit.")
                    )
                }

                synchronized(opLock) {
                    securityEpoch += 1L
                    completedEnableOpId = maxOf(completedEnableOpId, opId)
                    lastCommittedEnableEpoch = securityEpoch
                    lastSecurityCommitEpoch = securityEpoch
                }
                lastEffectivePinEnabled = true
                _isLocked.value = false
                _settingsState.value = resolveStartupSecurityState(
                    seedCompleted = true,
                    seedError = null,
                    storedSettings = updatedSettings,
                    settingsReadError = null,
                    hasKeystorePin = true,
                    keystoreReadError = null,
                    pinFeatureEnabled = pinFeatureEnabled
                )
                _reconciliationCount.value += 1L
                Result.success(Unit)
            }
        }
        if (lockedTriggered) onLockedApplied()
        result
    }

    suspend fun disablePin(currentPin: String): Boolean = withContext(ioDispatcher) {
        if (!pinFeatureEnabled) return@withContext false
        val verified = runCatching {
            isKeystorePinConfigured() && verifyKeystorePin(currentPin)
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            false
        }
        if (!verified) return@withContext false

        var lockedTriggered = false
        val disabled = stateMutex.withLock {
            keystoreWriteMutex.withLock {
                synchronized(opLock) {
                    securityEpoch += 1L
                    lastDisableEpoch = securityEpoch
                    activeKeystoreWriterOpId = 0L
                }
                val clearRes = runCatching { clearKeystorePin() }
                val clearErr = clearRes.exceptionOrNull()
                if (clearErr is CancellationException) throw clearErr
                if (clearErr != null) {
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    _reconciliationCount.value += 1L
                    return@withLock false
                }

                val persistRes = runCatching {
                    updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
                }
                if (persistRes.isFailure) {
                    val err = persistRes.exceptionOrNull()!!
                    if (err is CancellationException) throw err
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    _reconciliationCount.value += 1L
                    return@withLock false
                }

                val hasRemainingPin = runCatching { isKeystorePinConfigured() }.getOrDefault(true)
                val updated = persistRes.getOrThrow()
                if (hasRemainingPin) {
                    val action = reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    lockedTriggered = (action == PinTransitionAction.SET_LOCKED)
                    _reconciliationCount.value += 1L
                    return@withLock false
                }

                synchronized(opLock) {
                    lastSecurityCommitEpoch = securityEpoch
                }
                lastEffectivePinEnabled = false
                _isLocked.value = false
                _settingsState.value = resolveStartupSecurityState(
                    seedCompleted = true,
                    seedError = null,
                    storedSettings = updated,
                    settingsReadError = null,
                    hasKeystorePin = false,
                    keystoreReadError = null,
                    pinFeatureEnabled = pinFeatureEnabled
                )
                _reconciliationCount.value += 1L
                true
            }
        }
        if (lockedTriggered) onLockedApplied()
        disabled
    }

    suspend fun verifyAndUnlock(
        candidate: String,
        onWrongPin: () -> Unit
    ): Result<Boolean> = withContext(ioDispatcher) {
        if (!pinFeatureEnabled) {
            _isLocked.value = false
            return@withContext Result.success(true)
        }
        val verified = runCatching { verifyKeystorePin(candidate) }.getOrElse { err ->
            if (err is CancellationException) throw err
            false
        }
        if (!verified) {
            onWrongPin()
            return@withContext Result.success(false)
        }

        val res: Result<Boolean> = stateMutex.withLock {
            val dbRes = runCatching { readAuthoritativeSettings() }
            val ksRes = runCatching { isKeystorePinConfigured() }
            if (dbRes.isFailure || ksRes.isFailure) {
                val err = dbRes.exceptionOrNull() ?: ksRes.exceptionOrNull()!!
                if (err is CancellationException) throw err
                val action = reconcileFromAuthoritativeLocked(
                    markExternalActivationAsLock = true,
                    advanceEpochOnChange = true
                )
                if (action == PinTransitionAction.SET_LOCKED) onLockedApplied()
                _reconciliationCount.value += 1L
                return@withLock Result.failure(err)
            }
            val stored = dbRes.getOrNull()
            val hasPin = ksRes.getOrDefault(false)
            if (stored != null && !stored.pinEnabled && hasPin) {
                val syncRes = runCatching { updateSettings { it.copy(pinEnabled = true) } }
                if (syncRes.isFailure) {
                    val err = syncRes.exceptionOrNull()!!
                    if (err is CancellationException) throw err
                    return@withLock Result.failure(err)
                }
                val updated = syncRes.getOrThrow()
                synchronized(opLock) {
                    securityEpoch += 1L
                    lastSecurityCommitEpoch = securityEpoch
                }
                lastEffectivePinEnabled = true
                _isLocked.value = false
                _settingsState.value = resolveStartupSecurityState(
                    seedCompleted = true,
                    seedError = null,
                    storedSettings = updated,
                    settingsReadError = null,
                    hasKeystorePin = true,
                    keystoreReadError = null,
                    pinFeatureEnabled = pinFeatureEnabled
                )
            } else {
                synchronized(opLock) {
                    securityEpoch += 1L
                    lastSecurityCommitEpoch = securityEpoch
                }
                lastEffectivePinEnabled = (stored?.pinEnabled == true) || hasPin
                _isLocked.value = false
                if (stored != null) {
                    _settingsState.value = resolveStartupSecurityState(
                        seedCompleted = true,
                        seedError = null,
                        storedSettings = stored,
                        settingsReadError = null,
                        hasKeystorePin = hasPin,
                        keystoreReadError = null,
                        pinFeatureEnabled = pinFeatureEnabled
                    )
                }
            }
            _reconciliationCount.value += 1L
            Result.success(true)
        }
        res
    }

    suspend fun recoverMissingKeystorePin(newPin: String): Result<Unit> = withContext(ioDispatcher) {
        if (!pinFeatureEnabled) {
            return@withContext Result.failure(UnsupportedOperationException("Fitur pemulihan PIN ditangguhkan untuk rilis ini."))
        }
        if (newPin.length !in 4..8 || !newPin.all { it.isDigit() }) {
            return@withContext Result.failure(IllegalArgumentException("PIN harus 4-8 digit."))
        }
        val opId = synchronized(opLock) { ++nextOpId }
        val prepared = runCatching { prepareKeystorePin(newPin) }.getOrElse { err ->
            if (err is CancellationException) throw err
            return@withContext Result.failure(err)
        }

        stateMutex.withLock {
            keystoreWriteMutex.withLock {
                val writeRes = runCatching {
                    synchronized(opLock) {
                        maxClaimedKeystoreOpId = maxOf(maxClaimedKeystoreOpId, opId)
                        activeKeystoreWriterOpId = opId
                    }
                    writePreparedKeystorePin(newPin, prepared)
                }
                if (writeRes.isFailure) {
                    val err = writeRes.exceptionOrNull()!!
                    if (err is CancellationException) throw err
                    synchronized(opLock) {
                        if (activeKeystoreWriterOpId == opId) activeKeystoreWriterOpId = 0L
                        securityEpoch += 1L
                    }
                    reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(err)
                }

                val hasPin = runCatching { isKeystorePinConfigured() }.getOrDefault(false)
                val matches = if (hasPin) runCatching { verifyStoredKeystorePinMatches(newPin, prepared) }.getOrDefault(false) else false
                if (!hasPin || !matches) {
                    synchronized(opLock) {
                        if (activeKeystoreWriterOpId == opId) activeKeystoreWriterOpId = 0L
                        securityEpoch += 1L
                    }
                    reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(IllegalStateException("Pemulihan PIN Keystore gagal diverifikasi."))
                }

                val dbRes = runCatching {
                    val updated = updateSettings { it.copy(pinEnabled = true) }
                    recordAuditLog(
                        "SECURITY_KEYSTORE_RECOVERY",
                        "singleton",
                        "Pemulihan PIN Keystore dengan PIN baru"
                    )
                    updated
                }
                if (dbRes.isFailure) {
                    val err = dbRes.exceptionOrNull()!!
                    if (err is CancellationException) throw err
                    synchronized(opLock) { securityEpoch += 1L }
                    reconcileFromAuthoritativeLocked(
                        markExternalActivationAsLock = true,
                        advanceEpochOnChange = false
                    )
                    _reconciliationCount.value += 1L
                    return@withLock Result.failure(err)
                }
                val updated = dbRes.getOrThrow()
                synchronized(opLock) {
                    securityEpoch += 1L
                    completedEnableOpId = maxOf(completedEnableOpId, opId)
                    lastCommittedEnableEpoch = securityEpoch
                    lastSecurityCommitEpoch = securityEpoch
                }
                lastEffectivePinEnabled = true
                _isLocked.value = false
                _settingsState.value = resolveStartupSecurityState(
                    seedCompleted = true,
                    seedError = null,
                    storedSettings = updated,
                    settingsReadError = null,
                    hasKeystorePin = true,
                    keystoreReadError = null,
                    pinFeatureEnabled = pinFeatureEnabled
                )
                _reconciliationCount.value += 1L
                Result.success(Unit)
            }
        }
    }

    suspend fun onBiometricAuthenticated(): Result<Unit> = withContext(ioDispatcher) {
        if (!pinFeatureEnabled) {
            return@withContext Result.failure(UnsupportedOperationException("Autentikasi biometrik kunci aplikasi ditangguhkan untuk rilis ini."))
        }
        stateMutex.withLock {
            val ksRes = runCatching { isKeystorePinConfigured() }
            if (ksRes.isFailure) {
                val err = ksRes.exceptionOrNull()!!
                if (err is CancellationException) throw err
                return@withLock Result.failure(IllegalStateException(err.message ?: "Gagal memeriksa Keystore PIN."))
            }
            val keystoreHasPin = ksRes.getOrDefault(false)
            val dbRes = runCatching { readAuthoritativeSettings() }
            if (dbRes.isFailure) {
                val err = dbRes.exceptionOrNull()!!
                if (err is CancellationException) throw err
                return@withLock Result.failure(IllegalStateException(err.message ?: "Gagal membaca pengaturan database."))
            }
            val stored = dbRes.getOrNull() ?: return@withLock Result.failure(
                IllegalStateException("Pengaturan database tidak tersedia.")
            )
            if (!stored.biometricEnabled) {
                return@withLock Result.failure(IllegalStateException("Biometrik tidak aktif."))
            }
            if (!keystoreHasPin) {
                return@withLock Result.failure(
                    IllegalStateException("PIN Keystore tidak ditemukan. Pulihkan kunci terlebih dahulu.")
                )
            }
            if (!stored.pinEnabled) {
                val syncRes = runCatching { updateSettings { it.copy(pinEnabled = true) } }
                if (syncRes.isFailure) {
                    val err = syncRes.exceptionOrNull()!!
                    if (err is CancellationException) throw err
                    return@withLock Result.failure(
                        IllegalStateException(err.message ?: "Gagal menyinkronkan pengaturan PIN ke database.")
                    )
                }
                val updatedSettings = syncRes.getOrThrow()
                synchronized(opLock) {
                    securityEpoch += 1L
                    lastSecurityCommitEpoch = securityEpoch
                }
                lastEffectivePinEnabled = true
                _settingsState.value = resolveStartupSecurityState(
                    seedCompleted = true,
                    seedError = null,
                    storedSettings = updatedSettings,
                    settingsReadError = null,
                    hasKeystorePin = true,
                    keystoreReadError = null,
                    pinFeatureEnabled = pinFeatureEnabled
                )
            } else {
                synchronized(opLock) {
                    securityEpoch += 1L
                    lastSecurityCommitEpoch = securityEpoch
                }
                lastEffectivePinEnabled = true
            }
            _isLocked.value = false
            _reconciliationCount.value += 1L
            Result.success(Unit)
        }
    }

    fun lockNow(): Boolean {
        if (!pinFeatureEnabled) return false
        val current = _settingsState.value
        return if (current.settings.pinEnabled || current.hasPinConfigured) {
            _isLocked.value = true
            true
        } else {
            false
        }
    }

    fun relockOnForegroundIfTimedOut(
        lastBackgroundedAtMillis: Long?,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (!pinFeatureEnabled) return false
        val currentState = _settingsState.value
        val pinActive = currentState.settings.pinEnabled || currentState.hasPinConfigured
        return if (shouldRelockOnForeground(pinActive, lastBackgroundedAtMillis, currentState.settings.autoLockTimeoutSec, nowMillis, pinFeatureEnabled)) {
            _isLocked.value = true
            true
        } else {
            false
        }
    }

    fun updateDisplayPreferenceOptimistically(transform: (AppSettingsEntity) -> AppSettingsEntity) {
        _settingsState.update { current ->
            val candidate = transform(current.settings)
            current.copy(
                settings = current.settings.copy(
                    hideAmounts = candidate.hideAmounts,
                    themeMode = candidate.themeMode,
                    screenshotPrivacyEnabled = candidate.screenshotPrivacyEnabled,
                    pinEnabled = if (pinFeatureEnabled) current.settings.pinEnabled else false,
                    biometricEnabled = if (pinFeatureEnabled && current.settings.pinEnabled && current.hasPinConfigured) {
                        candidate.biometricEnabled
                    } else {
                        false
                    }
                )
            )
        }
    }

    companion object {
        internal const val DEFAULT_MAX_TRANSIENT_FLOW_RETRIES: Int = 3
        internal const val DEFAULT_TRANSIENT_FLOW_RETRY_DELAY_MS: Long = 100L
        internal const val DEFAULT_HEALTHY_SUBSCRIPTION_STABILITY_MS: Long = 5_000L
    }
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
    keystoreReadError: String?,
    pinFeatureEnabled: Boolean = APP_PIN_FEATURE_ENABLED
): SettingsLoadState {
    if (!pinFeatureEnabled) {
        if (seedError != null || settingsReadError != null) {
            val err = seedError ?: settingsReadError ?: "Gagal membaca pengaturan aplikasi."
            return SettingsLoadState(
                isLoaded = true,
                phase = StartupSecurityPhase.SETTINGS_DATABASE_ERROR,
                hasPinConfigured = false,
                settings = (storedSettings ?: DefaultSeedData.defaultSettings()).copy(
                    pinEnabled = false,
                    biometricEnabled = false,
                    screenshotPrivacyEnabled = true
                ),
                errorMessage = err
            )
        }
        if (!seedCompleted) {
            return SettingsLoadState(
                isLoaded = false,
                phase = StartupSecurityPhase.LOADING,
                hasPinConfigured = false,
                settings = (storedSettings ?: DefaultSeedData.defaultSettings()).copy(
                    pinEnabled = false,
                    biometricEnabled = false
                )
            )
        }
        if (storedSettings == null) {
            return SettingsLoadState(
                isLoaded = true,
                phase = StartupSecurityPhase.SETTINGS_DATABASE_ERROR,
                hasPinConfigured = false,
                settings = DefaultSeedData.defaultSettings().copy(
                    pinEnabled = false,
                    biometricEnabled = false,
                    screenshotPrivacyEnabled = true
                ),
                errorMessage = "Pengaturan aplikasi belum tersedia setelah inisialisasi."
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
            settings = storedSettings.copy(pinEnabled = false, biometricEnabled = false)
        )
    }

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
    nowMillis: Long = System.currentTimeMillis(),
    pinFeatureEnabled: Boolean = APP_PIN_FEATURE_ENABLED
): Boolean {
    if (!pinFeatureEnabled || !pinEnabled || lastBackgroundedAtMillis == null) return false
    val elapsedSec = ((nowMillis - lastBackgroundedAtMillis).coerceAtLeast(0L)) / 1000L
    return elapsedSec >= autoLockTimeoutSec.coerceAtLeast(0)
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
    private val pinManager: PinManagerContract
        get() = finoraApp.pinManagerProvider(finoraApp)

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

    private var lastBackgroundedAtMillis: Long? = null
    private var lockoutJob: Job? = null
    private val consumedNotificationTokens = LinkedHashSet<String>()
    private val notificationExecutionMutex = Mutex()
    private val recoveryInFlight = AtomicBoolean(false)

    internal val securityController: PinSecurityController = PinSecurityController(
        scope = viewModelScope,
        ioDispatcher = Dispatchers.IO,
        ensureInitialSeed = { repo.ensureInitialSeed() },
        observeSettings = { finoraApp.settingsFlowProvider() },
        readAuthoritativeSettings = { finoraApp.settingsReader() },
        updateSettings = { transform -> repo.updateSettings(transform) },
        isKeystorePinConfigured = { finoraApp.pinConfiguredChecker(finoraApp) },
        verifyKeystorePin = { candidate -> pinManager.verifyPin(candidate) },
        setKeystorePin = { newPin -> pinManager.setPin(newPin) },
        clearKeystorePin = { pinManager.clearPin() },
        prepareKeystorePin = { newPin ->
            val mgr = pinManager
            if (mgr is PinSecurityManager) mgr.preparePinMaterial(newPin) else newPin
        },
        writePreparedKeystorePin = { newPin, prepared ->
            val mgr = pinManager
            if (mgr is PinSecurityManager && prepared is PinSecurityManager.PreparedPinMaterial) {
                mgr.commitPreparedPinMaterial(prepared)
            } else {
                mgr.setPin(newPin)
            }
        },
        verifyStoredKeystorePinMatches = { newPin, prepared ->
            val mgr = pinManager
            if (mgr is PinSecurityManager && prepared is PinSecurityManager.PreparedPinMaterial) {
                mgr.matchesPreparedPinMaterial(prepared)
            } else {
                mgr.verifyPin(newPin)
            }
        },
        recordAuditLog = { action, entityId, summary -> repo.recordAuditLog(action, entityId, summary) },
        onLockedApplied = { syncLockoutCountdown() }
    )

    val settingsState: StateFlow<SettingsLoadState> = securityController.settingsState
    val isLocked: StateFlow<Boolean> = securityController.isLocked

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
        startSecurityInitialization()
        viewModelScope.launch(Dispatchers.IO) {
            combine(settingsState, isLocked, _pendingNotificationAction) { state, locked, pending ->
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
        securityController.start()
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
                val currentState = settingsState.value
                val currentLocked = isLocked.value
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

    fun submitPin(candidate: String) {
        if (!APP_PIN_FEATURE_ENABLED) return
        val currentState = settingsState.value
        if (!currentState.isLoaded) return
        if (!currentState.settings.pinEnabled && !currentState.hasPinConfigured) {
            return
        }
        if (_isVerifyingPin.value) return
        _isVerifyingPin.value = true

        viewModelScope.launch(Dispatchers.IO) {
            var wrongHandled = false
            val res = securityController.verifyAndUnlock(
                candidate = candidate,
                onWrongPin = {
                    wrongHandled = true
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
            )
            if (res.isFailure) {
                _pinError.value = res.exceptionOrNull()?.message ?: "Gagal menyinkronkan pengaturan PIN ke database."
            } else if (!wrongHandled && res.getOrDefault(false)) {
                _pinError.value = null
                _lockoutRemainingSec.value = 0
                lockoutJob?.cancel()
            }
            _isVerifyingPin.value = false
        }
    }

    fun verifyPinForSecurityAction(candidate: String, onResult: (Boolean) -> Unit) {
        if (!APP_PIN_FEATURE_ENABLED) {
            onResult(false)
            return
        }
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
        if (!APP_PIN_FEATURE_ENABLED) {
            onResult(Result.failure(UnsupportedOperationException("Fitur pemulihan PIN ditangguhkan untuk rilis ini.")))
            return
        }
        if (!recoveryInFlight.compareAndSet(false, true)) {
            onResult(Result.failure(IllegalStateException("Proses pemulihan sedang berlangsung.")))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val res = try {
                securityController.recoverMissingKeystorePin(newPin).also { outcome ->
                    if (outcome.isSuccess) {
                        _pinError.value = null
                        _lockoutRemainingSec.value = 0
                        lockoutJob?.cancel()
                    }
                }
            } finally {
                recoveryInFlight.set(false)
            }
            withContext(Dispatchers.Main) {
                onResult(res)
            }
        }
    }

    fun onBiometricAuthenticated() {
        if (!APP_PIN_FEATURE_ENABLED) return
        val currentState = settingsState.value
        if (!currentState.settings.biometricEnabled) return
        viewModelScope.launch(Dispatchers.IO) {
            val res = securityController.onBiometricAuthenticated()
            if (res.isSuccess) {
                _pinError.value = null
                _lockoutRemainingSec.value = 0
                lockoutJob?.cancel()
            } else {
                _pinError.value = res.exceptionOrNull()?.message ?: "Gagal membuka kunci biometrik."
            }
        }
    }

    fun onBiometricError(message: String) {
        if (!APP_PIN_FEATURE_ENABLED) return
        if (message.isNotBlank()) {
            _pinError.value = message
        }
    }

    fun lockNow() {
        if (!APP_PIN_FEATURE_ENABLED) return
        if (securityController.lockNow()) {
            syncLockoutCountdown()
        }
    }

    fun onAppBackgrounded(nowMillis: Long = System.currentTimeMillis()) {
        lastBackgroundedAtMillis = nowMillis
    }

    fun onAppForegrounded(nowMillis: Long = System.currentTimeMillis()) {
        if (APP_PIN_FEATURE_ENABLED && securityController.relockOnForegroundIfTimedOut(lastBackgroundedAtMillis, nowMillis)) {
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
        val nextHide = !settingsState.value.settings.hideAmounts
        securityController.updateDisplayPreferenceOptimistically { it.copy(hideAmounts = nextHide) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(hideAmounts = nextHide) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        securityController.updateDisplayPreferenceOptimistically { it.copy(themeMode = mode) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(themeMode = mode) }
        }
    }

    fun setScreenshotPrivacy(enabled: Boolean) {
        securityController.updateDisplayPreferenceOptimistically { it.copy(screenshotPrivacyEnabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { it.copy(screenshotPrivacyEnabled = enabled) }
        }
    }

    fun enablePin(newPin: String, onResult: (Result<Unit>) -> Unit = {}) {
        if (!APP_PIN_FEATURE_ENABLED) {
            onResult(Result.failure(UnsupportedOperationException("Fitur kunci PIN ditangguhkan untuk rilis ini.")))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val callbackResult = securityController.enablePin(newPin)
            withContext(Dispatchers.Main) {
                onResult(callbackResult)
            }
        }
    }

    fun disablePin(currentPin: String, onResult: (Boolean) -> Unit = {}) {
        if (!APP_PIN_FEATURE_ENABLED) {
            onResult(false)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val verified = securityController.disablePin(currentPin)
            if (verified) {
                _pinError.value = null
                _lockoutRemainingSec.value = 0
                lockoutJob?.cancel()
            }
            withContext(Dispatchers.Main) {
                onResult(verified)
            }
        }
    }

    fun setBiometricEnabled(enabled: Boolean) {
        if (!APP_PIN_FEATURE_ENABLED) return
        val current = settingsState.value
        if (enabled && (!current.settings.pinEnabled || !current.hasPinConfigured)) return
        securityController.updateDisplayPreferenceOptimistically { it.copy(biometricEnabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateSettings { cur ->
                if (enabled && !cur.pinEnabled) cur else cur.copy(biometricEnabled = enabled)
            }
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

    fun deleteTransactionAction(txId: String, allowUnlockReconciled: Boolean = false, onDone: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = mutationExecutor.execute("Hapus Transaksi", "Transaksi dihapus.") {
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
        securityController.updateDisplayPreferenceOptimistically { it.copy(notificationsEnabled = enabled) }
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
        // Do not call setIntent(intent): overwriting activity.intent changes its Action from
        // ACTION_MAIN to a custom test action, causing ActivityScenario.activityMatchesIntent()
        // to drop PAUSED/STOPPED/DESTROYED and recreate() lifecycle events.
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

    if (APP_PIN_FEATURE_ENABLED && isLocked) {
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
            startDestination = FinoraRoutes.HOME,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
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
                    pendingNotificationAction?.takeIf { it.lastError != null }?.let { failedNotif ->
                        item(key = "home_pending_notif_retry") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = FinoraTheme.colors.error.copy(alpha = 0.14f),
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
                    items(transactions.take(10), key = { it.id }) { tx ->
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
                        onRecordTransaction = { tx, done -> vm.recordTransactionAction(tx, done) },
                        onRecordRefund = { parentId, amount, accountId, notes, done ->
                            vm.recordRefundAction(parentId, amount, accountId, notes, done)
                        },
                        onDeleteTransaction = { vm.deleteTransactionAction(it) },
                        onDismissOperation = vm::clearOperationState
                    )
                }
            }

            composable(FinoraRoutes.ACCOUNTS) {
                val accounts by vm.accounts.collectAsState(initial = emptyList())
                val opState by vm.operationState.collectAsState()
                AccountsScreen(
                    accounts = accounts,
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
            val opState by vm.operationState.collectAsState()
            BudgetsScreen(
                budgets = budgets,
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
                    onNavigateToResult = { target -> navigateTopLevel(navController, target) }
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
                        onCheckedChange = { checked ->
                            if (APP_PIN_FEATURE_ENABLED && !checked && settings.pinEnabled && hasPinConfigured) {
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

        if (APP_PIN_FEATURE_ENABLED) {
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
        } else {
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
                        "FINORA mengandalkan kunci layar sistem perangkat Anda. Fitur PIN & biometrik dalam aplikasi ditangguhkan untuk rilis mendatang.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("settings_deferred_pin_notice")
                    )
                }
            }
        }
    }

    if (APP_PIN_FEATURE_ENABLED && showSetPinDialog) {
        AlertDialog(
            onDismissRequest = { if (!dialogBusy) showSetPinDialog = false },
            title = { Text("Atur PIN Keamanan") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                        Text(pinDialogError!!, color = FinoraTheme.colors.error, style = MaterialTheme.typography.labelMedium)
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

    if (APP_PIN_FEATURE_ENABLED && showDisablePinDialog) {
        AlertDialog(
            onDismissRequest = { if (!dialogBusy) showDisablePinDialog = false },
            title = { Text("Nonaktifkan PIN") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                        Text(pinDialogError!!, color = FinoraTheme.colors.error, style = MaterialTheme.typography.labelMedium)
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

    if (APP_PIN_FEATURE_ENABLED && showDisablePrivacyPinDialog) {
        AlertDialog(
            onDismissRequest = { if (!dialogBusy) showDisablePrivacyPinDialog = false },
            title = { Text("Konfirmasi PIN Privasi") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                        Text(pinDialogError!!, color = FinoraTheme.colors.error, style = MaterialTheme.typography.labelMedium)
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
