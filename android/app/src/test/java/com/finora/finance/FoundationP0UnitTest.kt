package com.finora.finance

import com.finora.finance.data.local.AppSettingsEntity
import com.finora.finance.data.local.DefaultSeedData
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.domain.model.ThemeMode
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType
import com.finora.finance.notification.NotificationActionIdempotency
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.notification.NotificationActionStore
import com.finora.finance.notification.NotificationPreferencesBackend
import com.finora.finance.notification.NotificationPreferencesEditor
import com.finora.finance.notification.NotificationSnapshotStorage
import com.finora.finance.notification.SharedPreferencesNotificationStorage
import com.finora.finance.notification.StoredNotificationAction
import com.finora.finance.notification.StoredNotificationStatus
import com.finora.finance.notification.resolveNotificationPinGuardState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FoundationP0UnitTest {

    private class FakeNotificationSnapshotStorage : NotificationSnapshotStorage {
        var snapshotRaw: String? = null
        var corruptedRaw: String? = null
        var failNextWrites: Boolean = false
        var failCorruptedBackup: Boolean = false

        override fun readSnapshotRaw(): String? = snapshotRaw

        override fun writeSnapshotRaw(raw: String): Boolean {
            if (failNextWrites) return false
            snapshotRaw = raw
            return true
        }

        override fun readCorruptedRaw(): String? = corruptedRaw

        override fun writeCorruptedRaw(raw: String?): Boolean {
            if (failCorruptedBackup) return false
            corruptedRaw = raw
            return true
        }

        override fun clearAll(): Boolean {
            if (failNextWrites) return false
            snapshotRaw = null
            corruptedRaw = null
            return true
        }
    }

    @Test
    fun verifyDefaultSeedSettingsEmergencyConfigAndCategoriesAreValidAndUnique() {
        val settings = DefaultSeedData.defaultSettings()
        assertEquals("singleton", settings.id)
        assertEquals(ThemeMode.DARK, settings.themeMode)
        assertFalse(settings.pinEnabled)
        assertFalse(settings.biometricEnabled)
        assertFalse(settings.hideAmounts)
        assertTrue(settings.screenshotPrivacyEnabled)
        assertTrue(settings.notificationsEnabled)
        assertEquals(60, settings.autoLockTimeoutSec)
        assertEquals(3, settings.schemaVersion)

        val now = 1_732_800_000_000L
        val ef = DefaultSeedData.defaultEmergencyFundConfig(now)
        assertEquals("singleton", ef.id)
        assertEquals(6, ef.targetMonths)

        val categories = DefaultSeedData.defaultCategories(now)
        assertEquals(14, categories.size)
        assertEquals(14, categories.map { it.id }.toSet().size)
        assertTrue(categories.any { it.kind == CategoryKind.EXPENSE })
        assertTrue(categories.any { it.kind == CategoryKind.INCOME })

        val categoryIds = categories.map { it.id }.toSet()
        ef.essentialCategoryIdsCsv.split(",").map { it.trim() }.forEach { essentialId ->
            assertTrue("Missing essential category $essentialId", essentialId in categoryIds)
        }
    }

    @Test
    fun verifyAutoLockTimeoutLogicForForegroundRelock() {
        val t0 = 1_732_800_000_000L
        assertFalse(shouldRelockOnForeground(pinEnabled = false, lastBackgroundedAtMillis = t0, autoLockTimeoutSec = 60, nowMillis = t0 + 120_000L))
        assertFalse(shouldRelockOnForeground(pinEnabled = true, lastBackgroundedAtMillis = null, autoLockTimeoutSec = 60, nowMillis = t0 + 120_000L))
        assertFalse(shouldRelockOnForeground(pinEnabled = true, lastBackgroundedAtMillis = t0, autoLockTimeoutSec = 60, nowMillis = t0 + 59_000L))
        assertTrue(shouldRelockOnForeground(pinEnabled = true, lastBackgroundedAtMillis = t0, autoLockTimeoutSec = 60, nowMillis = t0 + 60_000L))
        assertTrue(shouldRelockOnForeground(pinEnabled = true, lastBackgroundedAtMillis = t0, autoLockTimeoutSec = 0, nowMillis = t0))
    }

    @Test
    fun verifyTopLevelRouteWhitelistValidation() {
        listOf("home", "transactions", "budget", "reports", "settings", "subscriptions").forEach {
            assertTrue(isValidTopLevelRoute(it))
        }
        assertFalse(isValidTopLevelRoute(null))
        assertFalse(isValidTopLevelRoute(""))
        assertFalse(isValidTopLevelRoute("unknown_route"))
    }

    @Test
    fun verifyReconciliationDetectsOrphanedRefundParent() {
        val now = 1_732_800_000_000L
        val acc = com.finora.finance.data.local.AccountEntity(
            id = "acc-1",
            name = "BCA",
            type = com.finora.finance.domain.model.AccountType.BANK,
            openingBalance = 0L,
            cachedBalance = 100_000L,
            createdAt = now,
            updatedAt = now
        )
        val orphanRefund = TransactionEntity(
            id = "ref-orphan",
            type = TransactionType.REFUND,
            status = TransactionStatus.POSTED,
            amount = 100_000L,
            accountId = acc.id,
            parentTransactionId = "missing-parent",
            description = "Refund yatim",
            dateMillis = now,
            postingKey = "ref:orphan",
            createdAt = now,
            updatedAt = now
        )
        val report = FinancialEngine.runReconciliationAudit(
            accounts = listOf(acc),
            transactions = listOf(orphanRefund),
            entries = FinancialEngine.buildLedgerEntries(orphanRefund)
        )
        assertFalse(report.isHealthy)
        assertTrue(report.issues.any { it.code == "ORPHANED_REFUND_PARENT" })
    }

    @Test
    fun verifyPlanningEngineWorksCleanlyWithDefaultSeededEmergencyFundConfig() {
        val now = 1_732_800_000_000L
        val cfg = DefaultSeedData.defaultEmergencyFundConfig(now)
        val tx = TransactionEntity(
            id = "tx-ef-1",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.POSTED,
            amount = 2_000_000L,
            accountId = "acc-1",
            categoryId = "cat-exp-food",
            description = "Belanja",
            dateMillis = now - 86_400_000L,
            postingKey = "ef-seed-1",
            createdAt = now,
            updatedAt = now
        )
        val status = PlanningEngine.computeEmergencyFundStatus(cfg, listOf(tx), emptyList(), now)
        assertTrue(status.hasSufficientExpenseData)
        assertEquals(2_000_000L, status.monthlyEssentialExpense)
        assertEquals(12_000_000L, status.targetFundAmount)
    }

    @Test
    fun verifyStartupSecurityStateResolvesAllSixStatesFailClosed() {
        // 1. LOADING before seed finishes
        val loading = resolveStartupSecurityState(
            seedCompleted = false,
            seedError = null,
            storedSettings = null,
            settingsReadError = null,
            hasKeystorePin = false,
            keystoreReadError = null
        )
        assertFalse(loading.isLoaded)
        assertEquals(StartupSecurityPhase.LOADING, loading.phase)

        // 2. Database/seed/keystore errors ALWAYS fail closed
        val seedErr = resolveStartupSecurityState(false, "Disk penuh", null, null, false, null)
        assertTrue(seedErr.isLoaded)
        assertEquals(StartupSecurityPhase.SETTINGS_DATABASE_ERROR, seedErr.phase)
        assertTrue(seedErr.settings.pinEnabled)
        assertTrue(seedErr.settings.screenshotPrivacyEnabled)

        val dbErr = resolveStartupSecurityState(true, null, null, "SQLite corrupt", false, null)
        assertEquals(StartupSecurityPhase.SETTINGS_DATABASE_ERROR, dbErr.phase)
        assertTrue(dbErr.settings.pinEnabled)

        val ksErr = resolveStartupSecurityState(true, null, DefaultSeedData.defaultSettings(), null, false, "Keystore locked")
        assertEquals(StartupSecurityPhase.SETTINGS_DATABASE_ERROR, ksErr.phase)
        assertTrue(ksErr.settings.pinEnabled)

        // 3. null settings AFTER seed without Keystore PIN -> fail-closed SETTINGS_DATABASE_ERROR (never silent unlock)
        val nullAfterSeed = resolveStartupSecurityState(true, null, null, null, false, null)
        assertEquals(StartupSecurityPhase.SETTINGS_DATABASE_ERROR, nullAfterSeed.phase)
        assertTrue(nullAfterSeed.settings.pinEnabled)

        // 4. null settings AFTER seed WITH Keystore PIN -> SECURITY_CONFIGURATION_MISMATCH
        val nullWithKeystorePin = resolveStartupSecurityState(true, null, null, null, true, null)
        assertEquals(StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH, nullWithKeystorePin.phase)
        assertTrue(nullWithKeystorePin.hasPinConfigured)
        assertTrue(nullWithKeystorePin.settings.pinEnabled)

        // 5. pinEnabled=true & !hasKeystorePin -> SECURITY_CONFIGURATION_MISMATCH (missing Keystore PIN)
        val missingKeystore = resolveStartupSecurityState(
            true, null, AppSettingsEntity(pinEnabled = true), null, false, null
        )
        assertEquals(StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH, missingKeystore.phase)
        assertFalse(missingKeystore.hasPinConfigured)
        assertTrue(missingKeystore.settings.pinEnabled)

        // 6. pinEnabled=false & hasKeystorePin=true -> SECURITY_CONFIGURATION_MISMATCH (forces lock)
        val staleDbFlag = resolveStartupSecurityState(
            true, null, AppSettingsEntity(pinEnabled = false), null, true, null
        )
        assertEquals(StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH, staleDbFlag.phase)
        assertTrue(staleDbFlag.hasPinConfigured)
        assertTrue(staleDbFlag.settings.pinEnabled)

        // 7. Normal PIN_CONFIGURED
        val pinConfigured = resolveStartupSecurityState(
            true, null, AppSettingsEntity(pinEnabled = true, hasCompletedOnboarding = true), null, true, null
        )
        assertEquals(StartupSecurityPhase.PIN_CONFIGURED, pinConfigured.phase)
        assertTrue(pinConfigured.hasPinConfigured)
        assertTrue(pinConfigured.settings.pinEnabled)

        // 8. FRESH_INSTALL_WITHOUT_PIN and SETTINGS_AVAILABLE
        val fresh = resolveStartupSecurityState(
            true, null, AppSettingsEntity(pinEnabled = false, hasCompletedOnboarding = false), null, false, null
        )
        assertEquals(StartupSecurityPhase.FRESH_INSTALL_WITHOUT_PIN, fresh.phase)
        assertFalse(fresh.settings.pinEnabled)

        val normal = resolveStartupSecurityState(
            true, null, AppSettingsEntity(pinEnabled = false, hasCompletedOnboarding = true), null, false, null
        )
        assertEquals(StartupSecurityPhase.SETTINGS_AVAILABLE, normal.phase)
        assertFalse(normal.settings.pinEnabled)
    }

    @Test
    fun verifyScreenshotPrivacyMatrixEnforcesFlagSecureOnLockErrorAndMismatch() {
        val loading = SettingsLoadState(isLoaded = false, phase = StartupSecurityPhase.LOADING)
        assertTrue(computeEffectiveScreenshotPrivacy(loading, isLocked = false))

        val unlockedPrivacyOff = SettingsLoadState(
            isLoaded = true,
            phase = StartupSecurityPhase.PIN_CONFIGURED,
            hasPinConfigured = true,
            settings = AppSettingsEntity(pinEnabled = true, screenshotPrivacyEnabled = false)
        )
        // Even if user disabled screenshot privacy, lock screen ALWAYS enforces FLAG_SECURE
        assertTrue(computeEffectiveScreenshotPrivacy(unlockedPrivacyOff, isLocked = true))
        // Once unlocked with privacy disabled, FLAG_SECURE may clear
        assertFalse(computeEffectiveScreenshotPrivacy(unlockedPrivacyOff, isLocked = false))

        val errorState = SettingsLoadState(
            isLoaded = true,
            phase = StartupSecurityPhase.SETTINGS_DATABASE_ERROR,
            settings = AppSettingsEntity(screenshotPrivacyEnabled = false)
        )
        assertTrue(computeEffectiveScreenshotPrivacy(errorState, isLocked = false))

        val mismatchState = SettingsLoadState(
            isLoaded = true,
            phase = StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH,
            settings = AppSettingsEntity(screenshotPrivacyEnabled = false)
        )
        assertTrue(computeEffectiveScreenshotPrivacy(mismatchState, isLocked = false))
    }

    @Test
    fun verifyLightSystemBarDarkScrimHasNonZeroContrastAndNotificationTokenIsDeterministic() {
        val scrim = resolveLightSystemBarDarkScrim()
        val alpha = (scrim ushr 24) and 0xFF
        assertTrue("Expected visible alpha scrim for API 26-28 light bars", alpha >= 0x80)

        val tokenA = buildNotificationIntentToken(
            action = "act",
            deferredAction = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            navTarget = "subscriptions",
            quickTxType = null,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-1",
            notificationId = 101
        )
        val tokenB = buildNotificationIntentToken(
            action = "act",
            deferredAction = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            navTarget = "subscriptions",
            quickTxType = null,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-1",
            notificationId = 101
        )
        val tokenC = buildNotificationIntentToken(
            action = "act",
            deferredAction = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            navTarget = "subscriptions",
            quickTxType = null,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-1",
            notificationId = 101
        )
        assertEquals(tokenA, tokenB)
        assertNotEquals(tokenA, tokenC)
    }

    @Test
    fun verifyNotificationPinGuardFailsClosedOnPinMismatchNullSettingsAndErrors() {
        // 1. DB pinEnabled = true -> defer
        assertTrue(
            resolveNotificationPinGuardState(
                storedSettings = AppSettingsEntity(pinEnabled = true),
                settingsReadError = null,
                hasKeystorePin = true,
                keystoreReadError = null
            ).mustDeferOrBlockImmediateExecution
        )

        // 2. DB pinEnabled = false BUT Keystore still has PIN (mismatch) -> defer
        assertTrue(
            resolveNotificationPinGuardState(
                storedSettings = AppSettingsEntity(pinEnabled = false),
                settingsReadError = null,
                hasKeystorePin = true,
                keystoreReadError = null
            ).mustDeferOrBlockImmediateExecution
        )

        // 3. Settings null -> defer/block (NEVER treat null as PIN disabled)
        assertTrue(
            resolveNotificationPinGuardState(
                storedSettings = null,
                settingsReadError = null,
                hasKeystorePin = false,
                keystoreReadError = null
            ).mustDeferOrBlockImmediateExecution
        )

        // 4. Settings DB read error -> defer/block
        assertTrue(
            resolveNotificationPinGuardState(
                storedSettings = AppSettingsEntity(pinEnabled = false),
                settingsReadError = "SQLite error",
                hasKeystorePin = false,
                keystoreReadError = null
            ).mustDeferOrBlockImmediateExecution
        )

        // 5. Keystore check exception -> defer/block
        assertTrue(
            resolveNotificationPinGuardState(
                storedSettings = AppSettingsEntity(pinEnabled = false),
                settingsReadError = null,
                hasKeystorePin = false,
                keystoreReadError = "Keystore inaccessible"
            ).mustDeferOrBlockImmediateExecution
        )

        // 6. Clean unlocked state (settings loaded, pinEnabled=false, hasKeystorePin=false, no errors) -> allow immediate execution
        assertFalse(
            resolveNotificationPinGuardState(
                storedSettings = AppSettingsEntity(pinEnabled = false),
                settingsReadError = null,
                hasKeystorePin = false,
                keystoreReadError = null
            ).mustDeferOrBlockImmediateExecution
        )

        val canonA = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-1",
            notificationId = 101
        )
        val canonB = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-1",
            notificationId = 101
        )
        assertEquals(canonA, canonB)
        assertEquals(24, NotificationActionIdempotency.hashKey(canonA).length)
    }

    @Test
    fun verifyReconciliationDetectsNullWrongTypeInactiveAndOverRefundedParents() {
        val now = 1_732_800_000_000L
        val inc = TransactionEntity("inc-1", TransactionType.INCOME, TransactionStatus.POSTED, 500_000L, accountId = "acc-1", description = "Gaji", dateMillis = now, postingKey = "i1", createdAt = now, updatedAt = now)
        val voidedExp = TransactionEntity("exp-void", TransactionType.EXPENSE, TransactionStatus.VOIDED, 500_000L, accountId = "acc-1", description = "Batal", dateMillis = now, postingKey = "ev", createdAt = now, updatedAt = now)
        val validExp = TransactionEntity("exp-ok", TransactionType.EXPENSE, TransactionStatus.POSTED, 200_000L, accountId = "acc-1", description = "Makan", dateMillis = now, postingKey = "eo", createdAt = now, updatedAt = now)

        val nullParentRefund = TransactionEntity("ref-null", TransactionType.REFUND, TransactionStatus.POSTED, 50_000L, accountId = "acc-1", parentTransactionId = null, description = "R1", dateMillis = now, postingKey = "rn", createdAt = now, updatedAt = now)
        val incomeParentRefund = TransactionEntity("ref-inc", TransactionType.REFUND, TransactionStatus.POSTED, 50_000L, accountId = "acc-1", parentTransactionId = inc.id, description = "R2", dateMillis = now, postingKey = "ri", createdAt = now, updatedAt = now)
        val voidedParentRefund = TransactionEntity("ref-void", TransactionType.REFUND, TransactionStatus.POSTED, 50_000L, accountId = "acc-1", parentTransactionId = voidedExp.id, description = "R3", dateMillis = now, postingKey = "rv", createdAt = now, updatedAt = now)
        val overRefund = TransactionEntity("ref-over", TransactionType.REFUND, TransactionStatus.POSTED, 250_000L, accountId = "acc-1", parentTransactionId = validExp.id, description = "R4", dateMillis = now, postingKey = "ro", createdAt = now, updatedAt = now)

        val txs = listOf(inc, voidedExp, validExp, nullParentRefund, incomeParentRefund, voidedParentRefund, overRefund)
        val entries = txs.flatMap { FinancialEngine.buildLedgerEntries(it) }
        val bal = FinancialEngine.computeAccountBalance("acc-1", entries)
        val acc = com.finora.finance.data.local.AccountEntity("acc-1", "BCA", com.finora.finance.domain.model.AccountType.BANK, 0L, bal, createdAt = now, updatedAt = now)

        val report = FinancialEngine.runReconciliationAudit(listOf(acc), txs, entries)
        assertFalse(report.isHealthy)
        val codes = report.issues.map { it.code }.toSet()
        assertTrue("ORPHANED_REFUND_PARENT" in codes)
        assertTrue("INVALID_REFUND_PARENT_TYPE" in codes)
        assertTrue("INVALID_REFUND_PARENT_STATUS" in codes)
        assertTrue("OVER_REFUNDED_PARENT" in codes)
    }

    @Test
    fun verifyNotificationActionStoreCommitFailurePreservesPreviousSnapshotAndPropagatesError() {
        val storage = FakeNotificationSnapshotStorage()
        val store = NotificationActionStore(storage)
        val actionA = StoredNotificationAction(
            token = "tok-a",
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            navTarget = "subscriptions",
            targetKind = "SUBSCRIPTION",
            targetId = "sub-a",
            notificationId = 101,
            createdAtMillis = 1000L
        )
        val actionB = StoredNotificationAction(
            token = "tok-b",
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            navTarget = "subscriptions",
            targetKind = "SUBSCRIPTION",
            targetId = "sub-b",
            notificationId = 102,
            createdAtMillis = 2000L
        )

        assertTrue(store.enqueuePendingIfAbsent(actionA).isSuccess)
        assertEquals(1, store.getPendingActions().size)
        val snapshotBeforeFailure = storage.snapshotRaw

        // Simulate commit() returning false on enqueue, markCompleted, and recordFailure
        storage.failNextWrites = true
        val failedEnqueue = store.enqueuePendingIfAbsent(actionB)
        assertTrue(failedEnqueue.isFailure)
        assertEquals("COMMIT_FAILED", store.lastPersistenceError.value?.code)
        assertEquals(snapshotBeforeFailure, storage.snapshotRaw)
        assertNull(store.getAction(actionB.token))

        val failedComplete = store.markCompleted(actionA.token)
        assertTrue(failedComplete.isFailure)
        assertEquals(StoredNotificationStatus.PENDING, store.getAction(actionA.token)?.status)

        val failedRecordErr = store.recordFailure(actionA.token, "Saldo kurang")
        assertTrue(failedRecordErr.isFailure)
        assertEquals(0, store.getAction(actionA.token)?.attemptCount)

        // Simulate process recreation after persistence failure -> actionA remains intact and retryable
        storage.failNextWrites = false
        val recreatedStore = NotificationActionStore(storage)
        val restored = recreatedStore.getFirstPendingAction()
        assertNotNull(restored)
        assertEquals(actionA.token, restored!!.token)
        assertEquals(StoredNotificationStatus.PENDING, restored.status)
    }

    @Test
    fun verifyNotificationActionStoreCorruptedJsonQuarantinesOriginalAndRecoversValidEntriesSafely() {
        val storage = FakeNotificationSnapshotStorage()
        val mixedCorruptedPayload = """
            {
              "actions": [
                {
                  "token": "tok-valid-pending",
                  "action": "com.finora.finance.ACTION_SNOOZE_REMINDER",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-valid",
                  "notificationId": 201,
                  "status": "PENDING",
                  "attemptCount": 0,
                  "lastError": null,
                  "createdAtMillis": 1000,
                  "updatedAtMillis": 1000
                },
                {
                  "token": "tok-valid-completed",
                  "action": "com.finora.finance.ACTION_MARK_SUBSCRIPTION_PAID",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-done",
                  "notificationId": 202,
                  "status": "COMPLETED",
                  "attemptCount": 0,
                  "lastError": null,
                  "createdAtMillis": 900,
                  "updatedAtMillis": 950
                },
                {
                  "token": "tok-ambiguous-missing-target",
                  "action": "com.finora.finance.ACTION_MARK_SUBSCRIPTION_PAID",
                  "navTarget": "subscriptions",
                  "status": "PENDING",
                  "notificationId": "NOT_AN_INT"
                }
              ]
            }
        """.trimIndent()
        storage.snapshotRaw = mixedCorruptedPayload

        val store = NotificationActionStore(storage)
        val restoreRes = store.restoreSnapshot()
        assertTrue(restoreRes.isSuccess)
        val pending = store.getPendingActions()
        assertEquals(1, pending.size)
        assertEquals("tok-valid-pending", pending.first().token)
        assertTrue(store.isCompleted("tok-valid-completed"))
        assertNull(store.getAction("tok-ambiguous-missing-target"))
        assertEquals(mixedCorruptedPayload, store.getCorruptedSnapshotBackup())
        assertEquals("CORRUPTED_JSON_RECOVERED", store.lastPersistenceError.value?.code)
        assertTrue(store.lastPersistenceError.value?.hasCorruptedPayload == true)

        // Recovered COMPLETED token cannot be re-enqueued
        assertNull(
            store.enqueuePendingIfAbsent(
                StoredNotificationAction(
                    token = "tok-valid-completed",
                    action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                    navTarget = "subscriptions",
                    targetKind = "SUBSCRIPTION",
                    targetId = "sub-done",
                    notificationId = 202
                )
            ).getOrThrow()
        )

        // Unrecoverable garbage JSON quarantines payload safely without fabricating entries
        val unrecoverableStorage = FakeNotificationSnapshotStorage().apply {
            snapshotRaw = "{{{not_valid_json_at_all"
        }
        val unrecoverableStore = NotificationActionStore(unrecoverableStorage)
        assertTrue(unrecoverableStore.restoreSnapshot().isSuccess)
        assertTrue(unrecoverableStore.getPendingActions().isEmpty())
        assertEquals("{{{not_valid_json_at_all", unrecoverableStore.getCorruptedSnapshotBackup())
        assertEquals("CORRUPTED_JSON_QUARANTINED", unrecoverableStore.lastPersistenceError.value?.code)
    }

    @Test
    fun verifyNotificationActionStoreConcurrentEnqueueAndCompletionIsSerializedAndLossless() = runBlocking {
        val storage = FakeNotificationSnapshotStorage()
        val store = NotificationActionStore(storage)

        val enqueued = (1..20).map { idx ->
            async(Dispatchers.IO) {
                store.enqueuePendingIfAbsent(
                    StoredNotificationAction(
                        token = "tok-conc-$idx",
                        action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
                        navTarget = "subscriptions",
                        targetKind = "SUBSCRIPTION",
                        targetId = "sub-$idx",
                        notificationId = 300 + idx,
                        createdAtMillis = 1000L + idx
                    )
                )
            }
        }.awaitAll()

        assertTrue(enqueued.all { it.isSuccess && it.getOrNull() != null })
        assertEquals(20, store.getPendingActions().size)

        val completions = (1..10).map { idx ->
            async(Dispatchers.IO) {
                store.markCompleted("tok-conc-$idx")
            }
        }.awaitAll()
        assertTrue(completions.all { it.isSuccess })
        assertEquals(10, store.getPendingActions().size)
        assertEquals(10, store.getCompletedTokens().size)
    }

    @Test
    fun verifyDismissingPersistenceErrorPreservesQuarantinedBackupForSubsequentRecoveryAndDedup() {
        val storage = FakeNotificationSnapshotStorage()
        val doneToken = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-done-med04",
            notificationId = 901
        )
        val pendingToken = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-pend-med04",
            notificationId = 902
        )
        val quarantinedPayload = """
            {
              "actions": [
                {
                  "token": "$doneToken",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-done-med04",
                  "notificationId": 901,
                  "status": "COMPLETED",
                  "attemptCount": 0,
                  "lastError": null,
                  "createdAtMillis": 1000,
                  "updatedAtMillis": 1100
                },
                {
                  "token": "$pendingToken",
                  "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-pend-med04",
                  "notificationId": 902,
                  "status": "PENDING",
                  "attemptCount": 0,
                  "lastError": null,
                  "createdAtMillis": 1200,
                  "updatedAtMillis": 1200
                },
                {"token": "corrupt-node", "notificationId": "BAD_INT"}
              ]
            }
        """.trimIndent()
        storage.snapshotRaw = quarantinedPayload

        val store = NotificationActionStore(storage)
        assertTrue(store.restoreSnapshot().isSuccess)
        assertEquals("CORRUPTED_JSON_RECOVERED", store.lastPersistenceError.value?.code)
        assertEquals(quarantinedPayload, store.getCorruptedSnapshotBackup())
        assertEquals(quarantinedPayload, storage.corruptedRaw)

        // Dismissing persistence error must ONLY clear UI error state, NOT delete/mutate quarantined backup
        store.clearPersistenceError()
        assertNull(store.lastPersistenceError.value)
        assertEquals(quarantinedPayload, storage.corruptedRaw)
        assertEquals(quarantinedPayload, store.getCorruptedSnapshotBackup())

        // Even if current snapshot holds a stale PENDING for doneToken or lost pendingToken,
        // subsequent retryRecoveryFromCorruptedPayload() must still read preserved backup and enforce COMPLETED > PENDING
        storage.snapshotRaw = """
            {
              "actions": [
                {
                  "token": "$doneToken",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-done-med04",
                  "notificationId": 901,
                  "status": "PENDING",
                  "attemptCount": 1,
                  "lastError": null,
                  "createdAtMillis": 1000,
                  "updatedAtMillis": 1050
                }
              ]
            }
        """.trimIndent()
        val recoveryRes = store.retryRecoveryFromCorruptedPayload()
        assertTrue(recoveryRes.isSuccess)
        val summary = recoveryRes.getOrThrow()
        assertTrue(summary.hadCorruptedPayload)
        assertEquals(2, summary.recoveredActionCount)
        assertTrue(store.isCompleted(doneToken))
        assertEquals(listOf(pendingToken), store.getPendingActions().map { it.token })
        // Backup remains intact after retryRecoveryFromCorruptedPayload (no automatic destructive cleanup)
        assertEquals(quarantinedPayload, storage.corruptedRaw)
        assertEquals(quarantinedPayload, store.getCorruptedSnapshotBackup())

        // Commit failure while explicitly clearing backup propagates failure without wiping backup state
        storage.failCorruptedBackup = true
        assertTrue(store.clearCorruptedSnapshotBackup().isFailure)
        assertEquals(quarantinedPayload, storage.corruptedRaw)

        // Only explicit clearCorruptedSnapshotBackup() removes the backup when storage commit succeeds
        storage.failCorruptedBackup = false
        assertTrue(store.clearCorruptedSnapshotBackup().isSuccess)
        assertNull(storage.corruptedRaw)
        assertNull(store.getCorruptedSnapshotBackup())
    }

    @Test
    fun verifyPartialCompletedTokenRecoversAcrossOrderingCurrentPendingAndProcessRecreation() {
        val tokenBeforeAfter = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-partial-1",
            notificationId = 9101
        )
        val tokenVsCurrentPending = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-partial-2",
            notificationId = 9102
        )
        val fullCompletedToken = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-full-done",
            notificationId = 9103
        )
        val fullPendingToken = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-full-pending",
            notificationId = 9104
        )

        // Scenario A: corrupted payload contains PENDING before AND after a minimal COMPLETED entry
        // (only token, action, status), alongside full COMPLETED, full PENDING, and corrupt node.
        val corruptedPayload = """
            {
              "actions": [
                {
                  "token": "$tokenBeforeAfter",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-partial-1",
                  "notificationId": 9101,
                  "status": "PENDING",
                  "createdAtMillis": 1000,
                  "updatedAtMillis": 1000
                },
                {
                  "token": "$tokenBeforeAfter",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "status": "COMPLETED"
                },
                {
                  "token": "$tokenBeforeAfter",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-partial-1",
                  "notificationId": 9101,
                  "status": "PENDING",
                  "createdAtMillis": 1001,
                  "updatedAtMillis": 1001
                },
                {
                  "token": "$fullCompletedToken",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-full-done",
                  "notificationId": 9103,
                  "status": "COMPLETED",
                  "createdAtMillis": 1002,
                  "updatedAtMillis": 1005
                },
                {
                  "token": "$fullPendingToken",
                  "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-full-pending",
                  "notificationId": 9104,
                  "status": "PENDING",
                  "createdAtMillis": 1003,
                  "updatedAtMillis": 1003
                },
                {"token": "partial-pending-missing-fields", "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}", "status": "PENDING"},
                {"token": "broken-json-node", "notificationId": "NAN"}
              ]
            }
        """.trimIndent()

        val storage = FakeNotificationSnapshotStorage().apply {
            snapshotRaw = corruptedPayload
        }
        val store = NotificationActionStore(storage)
        val restoreRes = store.restoreSnapshot()
        assertTrue(restoreRes.isSuccess)
        assertEquals("CORRUPTED_JSON_RECOVERED", store.lastPersistenceError.value?.code)

        // Exact token preserved as COMPLETED, included in dedup/getCompletedTokens, never in getPendingActions, no invented targets
        assertTrue(store.isCompleted(tokenBeforeAfter))
        assertTrue(store.isCompleted(fullCompletedToken))
        assertTrue(tokenBeforeAfter in store.getCompletedTokens())
        assertTrue(fullCompletedToken in store.getCompletedTokens())
        assertEquals(listOf(fullPendingToken), store.getPendingActions().map { it.token })
        assertNull(store.getAction("partial-pending-missing-fields"))

        val recoveredMinimal = store.getAction(tokenBeforeAfter)!!
        assertEquals(tokenBeforeAfter, recoveredMinimal.token)
        assertEquals(StoredNotificationStatus.COMPLETED, recoveredMinimal.status)
        assertEquals("", recoveredMinimal.targetId)
        assertEquals("", recoveredMinimal.targetKind)
        assertEquals("", recoveredMinimal.navTarget)
        assertEquals(-1, recoveredMinimal.notificationId)

        // Cannot be re-enqueued as PENDING
        assertNull(
            store.enqueuePendingIfAbsent(
                StoredNotificationAction(
                    token = tokenBeforeAfter,
                    action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                    navTarget = "subscriptions",
                    targetKind = "SUBSCRIPTION",
                    targetId = "sub-partial-1",
                    notificationId = 9101
                )
            ).getOrThrow()
        )

        // Process recreation simulation: fresh NotificationActionStore reads persisted recovered snapshot cleanly
        val recreatedStore = NotificationActionStore(storage)
        assertTrue(recreatedStore.restoreSnapshot().isSuccess)
        assertNull(recreatedStore.lastPersistenceError.value)
        assertTrue(recreatedStore.isCompleted(tokenBeforeAfter))
        assertTrue(recreatedStore.isCompleted(fullCompletedToken))
        assertEquals(listOf(fullPendingToken), recreatedStore.getPendingActions().map { it.token })

        // MED-04 invariant: dismissing persistence error preserves backup; backup stays intact through retry
        store.clearPersistenceError()
        assertNull(store.lastPersistenceError.value)
        assertEquals(corruptedPayload, store.getCorruptedSnapshotBackup())

        // Scenario B: current snapshot contains a stale PENDING for tokenVsCurrentPending while quarantined backup
        // has a minimal COMPLETED entry (only token, action, status); retryRecoveryFromCorruptedPayload must promote COMPLETED.
        val backupWithMinimalCompleted = """
            {
              "actions": [
                {
                  "token": "$tokenVsCurrentPending",
                  "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}",
                  "status": "COMPLETED"
                },
                {"token": "corrupt-sibling", "notificationId": "BAD_INT"}
              ]
            }
        """.trimIndent()
        storage.corruptedRaw = backupWithMinimalCompleted
        storage.snapshotRaw = """
            {
              "actions": [
                {
                  "token": "$tokenVsCurrentPending",
                  "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-partial-2",
                  "notificationId": 9102,
                  "status": "PENDING",
                  "attemptCount": 2,
                  "lastError": "temp",
                  "createdAtMillis": 1100,
                  "updatedAtMillis": 1200
                }
              ]
            }
        """.trimIndent()

        val retryRes = recreatedStore.retryRecoveryFromCorruptedPayload()
        assertTrue(retryRes.isSuccess)
        val summary = retryRes.getOrThrow()
        assertTrue(summary.hadCorruptedPayload)
        assertEquals(1, summary.recoveredActionCount)
        assertTrue(recreatedStore.isCompleted(tokenVsCurrentPending))
        assertTrue(tokenVsCurrentPending in recreatedStore.getCompletedTokens())
        assertTrue(recreatedStore.getPendingActions().none { it.token == tokenVsCurrentPending })
        assertEquals(backupWithMinimalCompleted, storage.corruptedRaw)
    }

    @Test
    fun verifyPartialCompletedRecoveryWorksInMalformedOuterJsonAndRejectsPartialPending() {
        val tokenOnlyCompleted = "com.finora.finance.ACTION_MARK_SUBSCRIPTION_PAID|SUBSCRIPTION|sub-malformed|9201"
        val partialPendingToken = "com.finora.finance.ACTION_SNOOZE_REMINDER|SUBSCRIPTION|sub-malformed-pend|9202"
        // Syntactically broken outer JSON so recoverValidSnapshotEntries takes the balanced-object fallback branch
        val malformedOuterPayload = """
            {"actions": [
              {"token": "$tokenOnlyCompleted", "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}", "status": "COMPLETED"},
              {"token": "$partialPendingToken", "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}", "status": "PENDING", "targetId": "sub-malformed-pend"},
              BROKEN_TRAILING_SYNTAX
        """.trimIndent()

        val storage = FakeNotificationSnapshotStorage().apply {
            snapshotRaw = malformedOuterPayload
        }
        val store = NotificationActionStore(storage)
        assertTrue(store.restoreSnapshot().isSuccess)
        assertTrue(store.isCompleted(tokenOnlyCompleted))
        assertTrue(tokenOnlyCompleted in store.getCompletedTokens())
        assertTrue(store.getPendingActions().isEmpty())
        assertNull(store.getAction(partialPendingToken))
        assertEquals(malformedOuterPayload, store.getCorruptedSnapshotBackup())
    }

    /**
     * Simulates Android SharedPreferencesImpl's exact memory-first commit semantics:
     * 1. Editor mutations update the backend's in-memory map BEFORE disk persistence.
     * 2. A failed commit leaves the in-memory map mutated and returns false.
     * 3. A subsequent successful commit flushes the ENTIRE current in-memory map to disk.
     * 4. Fresh backend instances load strictly from the last persisted disk state.
     */
    private class SimulatedSharedPreferencesDisk {
        private val lock = Any()
        private val diskMap = linkedMapOf<String, String>()

        fun snapshot(): Map<String, String> = synchronized(lock) { LinkedHashMap(diskMap) }

        fun writeWholeMap(map: Map<String, String>) = synchronized(lock) {
            diskMap.clear()
            diskMap.putAll(map)
        }

        fun newBackend(): SimulatedSharedPreferencesBackend = SimulatedSharedPreferencesBackend(this)
    }

    private class SimulatedSharedPreferencesBackend(
        private val disk: SimulatedSharedPreferencesDisk
    ) : NotificationPreferencesBackend {
        private val lock = Any()
        private val memoryMap = linkedMapOf<String, String>().apply { putAll(disk.snapshot()) }
        @Volatile
        var failCommits: Boolean = false

        fun inspectMemory(): Map<String, String> = synchronized(lock) { LinkedHashMap(memoryMap) }

        override fun getString(key: String, defaultValue: String?): String? = synchronized(lock) {
            memoryMap[key] ?: defaultValue
        }

        override fun edit(): NotificationPreferencesEditor = object : NotificationPreferencesEditor {
            private var clearRequested = false
            private val pendingWrites = linkedMapOf<String, String?>()

            override fun putString(key: String, value: String): NotificationPreferencesEditor {
                pendingWrites[key] = value
                return this
            }

            override fun remove(key: String): NotificationPreferencesEditor {
                pendingWrites[key] = null
                return this
            }

            override fun clear(): NotificationPreferencesEditor {
                clearRequested = true
                pendingWrites.clear()
                return this
            }

            override fun commit(): Boolean = synchronized(lock) {
                // Memory-first mutation (exact Android SharedPreferencesImpl behavior)
                if (clearRequested) {
                    memoryMap.clear()
                }
                for ((k, v) in pendingWrites) {
                    if (v == null) {
                        memoryMap.remove(k)
                    } else {
                        memoryMap[k] = v
                    }
                }
                if (failCommits) {
                    return@synchronized false
                }
                // Disk flush persists the ENTIRE current in-memory map
                disk.writeWholeMap(memoryMap)
                true
            }
        }
    }

    @Test
    fun verifySharedPreferencesStorageFailedSnapshotWriteDoesNotLeakIntoSubsequentCorruptedBackupCommit() {
        // Scenario A: Start with committed snapshot A and corrupted backup B
        val disk = SimulatedSharedPreferencesDisk()
        val backend = disk.newBackend()
        val storage = SharedPreferencesNotificationStorage(backend)

        assertTrue(storage.writeSnapshotRaw("A"))
        assertTrue(storage.writeCorruptedRaw("B"))
        assertEquals("A", storage.readSnapshotRaw())
        assertEquals("B", storage.readCorruptedRaw())

        // Attempt to write snapshot C; force commit=false (backend memory becomes poisoned with C)
        backend.failCommits = true
        assertFalse(storage.writeSnapshotRaw("C"))
        assertEquals("C", backend.inspectMemory()[SharedPreferencesNotificationStorage.KEY_SNAPSHOT])
        assertEquals("A", storage.readSnapshotRaw())
        assertEquals("B", storage.readCorruptedRaw())

        // Perform a successful corrupted-backup write; snapshot C must NOT leak to disk
        backend.failCommits = false
        assertTrue(storage.writeCorruptedRaw("B2"))
        assertEquals("A", storage.readSnapshotRaw())
        assertEquals("B2", storage.readCorruptedRaw())
        assertEquals("A", disk.snapshot()[SharedPreferencesNotificationStorage.KEY_SNAPSHOT])
        assertEquals("B2", disk.snapshot()[SharedPreferencesNotificationStorage.KEY_CORRUPTED_SNAPSHOT])

        val freshStorage = SharedPreferencesNotificationStorage(disk.newBackend())
        assertEquals("A", freshStorage.readSnapshotRaw())
        assertEquals("B2", freshStorage.readCorruptedRaw())
    }

    @Test
    fun verifySharedPreferencesStorageFailedBackupDeleteDoesNotDeleteBackupOnSubsequentSnapshotCommit() {
        // Scenario B: Start with committed snapshot A and corrupted backup B
        val disk = SimulatedSharedPreferencesDisk()
        val backend = disk.newBackend()
        val storage = SharedPreferencesNotificationStorage(backend)

        assertTrue(storage.writeSnapshotRaw("A"))
        assertTrue(storage.writeCorruptedRaw("B"))

        // Attempt writeCorruptedRaw(null); force commit=false (backend memory removes backup key)
        backend.failCommits = true
        assertFalse(storage.writeCorruptedRaw(null))
        assertNull(backend.inspectMemory()[SharedPreferencesNotificationStorage.KEY_CORRUPTED_SNAPSHOT])
        assertEquals("A", storage.readSnapshotRaw())
        assertEquals("B", storage.readCorruptedRaw())

        // Perform a successful snapshot write; backup B must remain persisted on disk
        backend.failCommits = false
        assertTrue(storage.writeSnapshotRaw("C"))
        assertEquals("C", storage.readSnapshotRaw())
        assertEquals("B", storage.readCorruptedRaw())
        assertEquals("C", disk.snapshot()[SharedPreferencesNotificationStorage.KEY_SNAPSHOT])
        assertEquals("B", disk.snapshot()[SharedPreferencesNotificationStorage.KEY_CORRUPTED_SNAPSHOT])

        val freshStorage = SharedPreferencesNotificationStorage(disk.newBackend())
        assertEquals("C", freshStorage.readSnapshotRaw())
        assertEquals("B", freshStorage.readCorruptedRaw())
    }

    @Test
    fun verifySharedPreferencesStorageFailedBackupWriteDoesNotPersistOnSubsequentSnapshotCommit() {
        // Scenario C: Start with committed snapshot A and no backup (null)
        val disk = SimulatedSharedPreferencesDisk()
        val backend = disk.newBackend()
        val storage = SharedPreferencesNotificationStorage(backend)

        assertTrue(storage.writeSnapshotRaw("A"))
        assertNull(storage.readCorruptedRaw())

        // Attempt writeCorruptedRaw("B"); force commit=false (backend memory gains B)
        backend.failCommits = true
        assertFalse(storage.writeCorruptedRaw("B"))
        assertEquals("B", backend.inspectMemory()[SharedPreferencesNotificationStorage.KEY_CORRUPTED_SNAPSHOT])
        assertEquals("A", storage.readSnapshotRaw())
        assertNull(storage.readCorruptedRaw())

        // Perform a successful snapshot write; B must NOT be accidentally persisted
        backend.failCommits = false
        assertTrue(storage.writeSnapshotRaw("C"))
        assertEquals("C", storage.readSnapshotRaw())
        assertNull(storage.readCorruptedRaw())
        assertEquals("C", disk.snapshot()[SharedPreferencesNotificationStorage.KEY_SNAPSHOT])
        assertFalse(SharedPreferencesNotificationStorage.KEY_CORRUPTED_SNAPSHOT in disk.snapshot())

        val freshStorage = SharedPreferencesNotificationStorage(disk.newBackend())
        assertEquals("C", freshStorage.readSnapshotRaw())
        assertNull(freshStorage.readCorruptedRaw())
    }

    @Test
    fun verifySharedPreferencesStorageFailedClearAllPreservesBothKeysAcrossSubsequentWrites() {
        // Scenario D (branch 1: subsequent snapshot write preserves backup B)
        val disk1 = SimulatedSharedPreferencesDisk()
        val backend1 = disk1.newBackend()
        val storage1 = SharedPreferencesNotificationStorage(backend1)
        assertTrue(storage1.writeSnapshotRaw("A"))
        assertTrue(storage1.writeCorruptedRaw("B"))

        backend1.failCommits = true
        assertFalse(storage1.clearAll())
        assertTrue(backend1.inspectMemory().isEmpty())
        assertEquals("A", storage1.readSnapshotRaw())
        assertEquals("B", storage1.readCorruptedRaw())

        backend1.failCommits = false
        assertTrue(storage1.writeSnapshotRaw("C"))
        assertEquals("C", storage1.readSnapshotRaw())
        assertEquals("B", storage1.readCorruptedRaw())

        val fresh1 = SharedPreferencesNotificationStorage(disk1.newBackend())
        assertEquals("C", fresh1.readSnapshotRaw())
        assertEquals("B", fresh1.readCorruptedRaw())

        // Scenario D (branch 2: subsequent corrupted backup write preserves snapshot A)
        val disk2 = SimulatedSharedPreferencesDisk()
        val backend2 = disk2.newBackend()
        val storage2 = SharedPreferencesNotificationStorage(backend2)
        assertTrue(storage2.writeSnapshotRaw("A"))
        assertTrue(storage2.writeCorruptedRaw("B"))

        backend2.failCommits = true
        assertFalse(storage2.clearAll())
        assertTrue(backend2.inspectMemory().isEmpty())
        assertEquals("A", storage2.readSnapshotRaw())
        assertEquals("B", storage2.readCorruptedRaw())

        backend2.failCommits = false
        assertTrue(storage2.writeCorruptedRaw("D"))
        assertEquals("A", storage2.readSnapshotRaw())
        assertEquals("D", storage2.readCorruptedRaw())

        val fresh2 = SharedPreferencesNotificationStorage(disk2.newBackend())
        assertEquals("A", fresh2.readSnapshotRaw())
        assertEquals("D", fresh2.readCorruptedRaw())
    }

    @Test
    fun verifySharedPreferencesStorageRepeatedFailuresAndConcurrentReadsWritesNeverLeak() = runBlocking {
        // Scenario E: Repeated multi-key failures followed by successful recovery + concurrent stress
        val disk = SimulatedSharedPreferencesDisk()
        val backend = disk.newBackend()
        val storage = SharedPreferencesNotificationStorage(backend)

        assertTrue(storage.writeSnapshotRaw("A"))
        assertTrue(storage.writeCorruptedRaw("B"))

        backend.failCommits = true
        assertFalse(storage.writeSnapshotRaw("bad-1"))
        assertFalse(storage.writeCorruptedRaw("bad-corrupt"))
        assertFalse(storage.clearAll())
        assertFalse(storage.writeCorruptedRaw(null))
        assertFalse(storage.writeSnapshotRaw("bad-2"))
        assertEquals("A", storage.readSnapshotRaw())
        assertEquals("B", storage.readCorruptedRaw())

        backend.failCommits = false
        assertTrue(storage.writeSnapshotRaw("good-3"))
        assertEquals("good-3", storage.readSnapshotRaw())
        assertEquals("B", storage.readCorruptedRaw())

        val fresh = SharedPreferencesNotificationStorage(disk.newBackend())
        assertEquals("good-3", fresh.readSnapshotRaw())
        assertEquals("B", fresh.readCorruptedRaw())

        // Concurrent serialized storage access never exposes partial/inconsistent pair
        val jobs = (1..16).map { idx ->
            async(Dispatchers.IO) {
                if (idx % 2 == 0) {
                    storage.writeSnapshotRaw("snap-$idx")
                } else {
                    val s = storage.readSnapshotRaw()
                    val c = storage.readCorruptedRaw()
                    assertNotNull(s)
                    assertEquals("B", c)
                }
            }
        }
        jobs.awaitAll()
        assertEquals("B", SharedPreferencesNotificationStorage(disk.newBackend()).readCorruptedRaw())
    }

    @Test
    fun verifyRealSharedPreferencesStorageWithNotificationActionStorePreservesMed04AndMed05AcrossCommitFailures() {
        // Scenario F: Full end-to-end integration of real SharedPreferencesNotificationStorage + NotificationActionStore
        val disk = SimulatedSharedPreferencesDisk()
        val backend = disk.newBackend()
        val storage = SharedPreferencesNotificationStorage(backend)

        val partialDoneToken = "com.finora.finance.ACTION_MARK_SUBSCRIPTION_PAID|SUBSCRIPTION|sub-med06-done|9601"
        val validPendingToken = "com.finora.finance.ACTION_SNOOZE_REMINDER|SUBSCRIPTION|sub-med06-pend|9602"
        val secondPendingToken = "com.finora.finance.ACTION_SNOOZE_REMINDER|SUBSCRIPTION|sub-med06-pend2|9603"

        val corruptedPayload = """
            {
              "actions": [
                {"token": "$partialDoneToken", "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}", "status": "COMPLETED"},
                {
                  "token": "$validPendingToken",
                  "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-med06-pend",
                  "notificationId": 9602,
                  "status": "PENDING",
                  "createdAtMillis": 1000,
                  "updatedAtMillis": 1000
                },
                {"token": "corrupt-node", "notificationId": "BAD_INT"}
              ]
            }
        """.trimIndent()
        assertTrue(storage.writeSnapshotRaw(corruptedPayload))

        val store = NotificationActionStore(storage)
        assertTrue(store.restoreSnapshot().isSuccess)
        assertEquals("CORRUPTED_JSON_RECOVERED", store.lastPersistenceError.value?.code)
        assertTrue(store.isCompleted(partialDoneToken))
        assertEquals(listOf(validPendingToken), store.getPendingActions().map { it.token })
        assertEquals(corruptedPayload, store.getCorruptedSnapshotBackup())

        // MED-04: Dismiss persistence error keeps backup
        store.clearPersistenceError()
        assertNull(store.lastPersistenceError.value)
        assertEquals(corruptedPayload, store.getCorruptedSnapshotBackup())

        // Simulate failed explicit backup clear (commit=false) -> must fail and NOT lose backup on next snapshot commit
        backend.failCommits = true
        assertTrue(store.clearCorruptedSnapshotBackup().isFailure)
        assertEquals(corruptedPayload, store.getCorruptedSnapshotBackup())

        // Simulate failed enqueue commit -> must fail and preserve previous snapshot
        assertTrue(
            store.enqueuePendingIfAbsent(
                StoredNotificationAction(
                    token = secondPendingToken,
                    action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
                    navTarget = "subscriptions",
                    targetKind = "SUBSCRIPTION",
                    targetId = "sub-med06-pend2",
                    notificationId = 9603,
                    createdAtMillis = 2000
                )
            ).isFailure
        )
        assertEquals("COMMIT_FAILED", store.lastPersistenceError.value?.code)

        // Now subsequent successful snapshot write (completing validPendingToken) must NOT delete backup
        backend.failCommits = false
        assertTrue(store.markCompleted(validPendingToken).isSuccess)
        assertEquals(corruptedPayload, store.getCorruptedSnapshotBackup())
        assertTrue(store.isCompleted(partialDoneToken))
        assertTrue(store.isCompleted(validPendingToken))
        assertTrue(store.getPendingActions().isEmpty())

        // Fresh process/backend instance still observes preserved backup and both COMPLETED tokens
        val restartedStore = NotificationActionStore(SharedPreferencesNotificationStorage(disk.newBackend()))
        assertTrue(restartedStore.restoreSnapshot().isSuccess)
        assertEquals(corruptedPayload, restartedStore.getCorruptedSnapshotBackup())
        assertTrue(restartedStore.isCompleted(partialDoneToken))
        assertTrue(restartedStore.isCompleted(validPendingToken))
        assertNull(restartedStore.getAction(secondPendingToken))
    }

    @Test
    fun verifyNotificationRetryConversionPreservesIdentityContextAndClearsError() {
        val storage = FakeNotificationSnapshotStorage()
        val store = NotificationActionStore(storage)
        val token = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-retry-1",
            notificationId = 7101
        )
        val initial = StoredNotificationAction(
            token = token,
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            navTarget = "subscriptions",
            targetKind = "SUBSCRIPTION",
            targetId = "sub-retry-1",
            notificationId = 7101,
            status = StoredNotificationStatus.PENDING,
            attemptCount = 0,
            lastError = null,
            createdAtMillis = 1000L,
            updatedAtMillis = 1000L
        )
        assertTrue(store.enqueuePendingIfAbsent(initial).isSuccess)
        val failedStored = store.recordFailure(token, "Saldo tidak cukup", nowMillis = 2000L).getOrThrow()!!
        val activePending = failedStored.toPendingNotificationAction()
        assertEquals(1, activePending.attemptCount)
        assertEquals("Saldo tidak cukup", activePending.lastError)

        // Branch 1: clearErrorForRetry returns updated StoredNotificationAction -> converts to PendingNotificationAction
        val clearedStored = store.clearErrorForRetry(token, nowMillis = 3000L).getOrThrow()!!
        val fromStored = resolveRetriedPendingNotificationAction(active = activePending, clearedStored = clearedStored)
        assertEquals(token, fromStored.token)
        assertEquals(NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID, fromStored.action)
        assertEquals("subscriptions", fromStored.navTarget)
        assertEquals("SUBSCRIPTION", fromStored.targetKind)
        assertEquals("sub-retry-1", fromStored.targetId)
        assertEquals(7101, fromStored.notificationId)
        assertEquals(1, fromStored.attemptCount)
        assertNull(fromStored.lastError)

        // Branch 2: clearErrorForRetry returns null -> falls back to active.copy(lastError = null) preserving identity & context
        val fallback = resolveRetriedPendingNotificationAction(active = activePending, clearedStored = null)
        assertEquals(activePending.copy(lastError = null), fallback)
        assertNull(fallback.lastError)
    }

    @Test
    fun verifyExecuteEnablePinMapsPersistedSettingsAndPropagatesFailuresToUnitResult() = runBlocking {
        var storedPin: String? = null
        var persistCalled = 0

        // 1. Success path returns persisted AppSettingsEntity and maps cleanly to Result.success(Unit)
        val okSettingsRes = executeEnablePin(
            newPin = "4826",
            setPin = { pin ->
                require(pin.length in 4..8 && pin.all { it.isDigit() }) { "PIN harus 4-8 digit." }
                storedPin = pin
            },
            persistPinEnabled = {
                persistCalled += 1
                DefaultSeedData.defaultSettings().copy(pinEnabled = true, themeMode = ThemeMode.LIGHT)
            }
        )
        val okUnitRes: Result<Unit> = okSettingsRes.map { Unit }
        assertTrue(okSettingsRes.isSuccess)
        assertTrue(okUnitRes.isSuccess)
        assertEquals(Unit, okUnitRes.getOrThrow())
        assertEquals("4826", storedPin)
        assertEquals(1, persistCalled)
        assertTrue(okSettingsRes.getOrThrow().pinEnabled)
        assertEquals(ThemeMode.LIGHT, okSettingsRes.getOrThrow().themeMode)

        // 2. PIN validation failure aborts before settings persistence and preserves error in Result<Unit>
        storedPin = null
        persistCalled = 0
        val badPinSettingsRes = executeEnablePin(
            newPin = "12",
            setPin = { pin ->
                require(pin.length in 4..8 && pin.all { it.isDigit() }) { "PIN harus 4-8 digit." }
                storedPin = pin
            },
            persistPinEnabled = {
                persistCalled += 1
                DefaultSeedData.defaultSettings().copy(pinEnabled = true)
            }
        )
        val badPinUnitRes: Result<Unit> = badPinSettingsRes.map { Unit }
        assertTrue(badPinSettingsRes.isFailure)
        assertTrue(badPinUnitRes.isFailure)
        assertEquals("PIN harus 4-8 digit.", badPinUnitRes.exceptionOrNull()?.message)
        assertNull(storedPin)
        assertEquals(0, persistCalled)

        // 3. Settings persistence failure is NOT swallowed when mapped to Result<Unit>
        val dbFailSettingsRes = executeEnablePin(
            newPin = "4826",
            setPin = { pin -> storedPin = pin },
            persistPinEnabled = {
                persistCalled += 1
                error("DISK_WRITE_FAILED")
            }
        )
        val dbFailUnitRes: Result<Unit> = dbFailSettingsRes.map { Unit }
        assertTrue(dbFailSettingsRes.isFailure)
        assertTrue(dbFailUnitRes.isFailure)
        assertEquals("DISK_WRITE_FAILED", dbFailUnitRes.exceptionOrNull()?.message)
        assertEquals(1, persistCalled)
    }
}

