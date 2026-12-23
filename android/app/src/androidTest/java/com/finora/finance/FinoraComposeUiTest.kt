package com.finora.finance

import android.content.Intent
import android.view.WindowManager
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finora.finance.data.local.AppSettingsEntity
import com.finora.finance.data.local.DefaultSeedData
import com.finora.finance.data.local.SubscriptionBillEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.model.AccountType
import com.finora.finance.domain.model.SubscriptionCycle
import com.finora.finance.domain.model.SubscriptionKind
import com.finora.finance.domain.model.TransactionStatus
import com.finora.finance.domain.model.TransactionType
import com.finora.finance.notification.NotificationActionIdempotency
import com.finora.finance.notification.NotificationActionReceiver
import com.finora.finance.notification.NotificationSnapshotStorage
import com.finora.finance.notification.SharedPreferencesNotificationStorage
import com.finora.finance.notification.StoredNotificationStatus
import com.finora.finance.security.BiometricAuthHelper
import com.finora.finance.security.PinSecurityManager
import com.finora.finance.widget.FinoraWidgetConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FinoraComposeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun resetAppDatabaseForCleanUiState() {
        val app = composeRule.activity.application as FinoraApp
        app.biometricAuthenticator = BiometricAuthHelper
        app.pinManagerProvider = { ctx -> PinSecurityManager(ctx) }
        app.pinConfiguredChecker = { ctx -> app.pinManagerProvider(ctx).hasPinConfigured() }
        app.settingsReader = { app.database.dao().getSettings() }
        app.settingsFlowProvider = { app.repository.observeSettings() }
        app.notificationActivityLauncher = { ctx, launch -> ctx.startActivity(launch) }
        app.onRepositoryMutatedHook = null
        runBlocking(Dispatchers.IO) {
            PinSecurityManager(app).clearPin()
            app.notificationActionStore.setStorageForTest(SharedPreferencesNotificationStorage(app))
            app.notificationActionStore.clearAll()
            app.database.clearAllTables()
            app.repository.ensureInitialSeed()
        }
        val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            val state = vm.settingsState.value
            state.isLoaded &&
                state.phase == StartupSecurityPhase.FRESH_INSTALL_WITHOUT_PIN &&
                !vm.isLocked.value &&
                composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun testHomeScreenPrivacyToggleBottomNavAndRecreation() {
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()
        composeRule.onNodeWithText("Total Saldo Tersedia").assertIsDisplayed()

        composeRule.onNodeWithText("Sembunyikan").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Tampilkan").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Tampilkan").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Sembunyikan").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithContentDescription("Anggaran").performClick()
        composeRule.onNodeWithText("Anggaran Bulanan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Laporan").performClick()
        composeRule.onNodeWithText("Laporan Keuangan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Profil").performClick()
        composeRule.onNodeWithText("Profil & Keamanan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Beranda").performClick()
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()

        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()
    }

    @Test
    fun testQuickAddRoutingAndCreatePrimaryAccountPersistsToRoom() {
        val app = composeRule.activity.application as FinoraApp
        composeRule.onNodeWithContentDescription("Catat Cepat").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Riwayat Transaksi").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithContentDescription("Catat Cepat").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Riwayat Transaksi").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("Buat Akun Dompet Utama").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Buat Akun Dompet Utama").fetchSemanticsNodes().isEmpty()
        }

        val accounts = runBlocking(Dispatchers.IO) { app.database.dao().getAllAccounts() }
        assertEquals(1, accounts.size)
        assertEquals("Dompet Utama", accounts.first().name)
    }

    @Test
    fun testDashboardQuickActionsNavigationAndScrollStatePreservation() {
        composeRule.onNodeWithText("Tagihan").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Langganan & Tagihan Rutin").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithContentDescription("Beranda").performClick()
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()

        composeRule.onNodeWithText("Anggaran").performClick()
        composeRule.onNodeWithText("Anggaran Bulanan").assertIsDisplayed()
    }

    @Test
    fun testWindowInsetsAndFloatingBottomNavClearSystemNavigationBar() {
        composeRule.onNodeWithTag("floating_bottom_nav_bar").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Catat Cepat").assertIsDisplayed()

        val navBarBounds = composeRule.onNodeWithTag("floating_bottom_nav_bar").getUnclippedBoundsInRoot()
        assertTrue("Bottom bar height must be >= 48.dp", navBarBounds.height >= 48.dp)

        val quickAddBounds = composeRule.onNodeWithContentDescription("Catat Cepat").getUnclippedBoundsInRoot()
        assertTrue(quickAddBounds.height >= 20.dp)
        composeRule.onNodeWithTag("floating_bottom_nav_bar").assertHeightIsAtLeast(48.dp)

        composeRule.runOnUiThread {
            val decor = composeRule.activity.window.decorView
            val rootInsets = ViewCompat.getRootWindowInsets(decor)
            val navBottomPx = rootInsets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            val barBottomPx = with(composeRule.density) { navBarBounds.bottom.toPx() }
            assertTrue(
                "FloatingBottomNavigation bottom ($barBottomPx) must clear system navigation bar (height=${decor.height}, navBottom=$navBottomPx)",
                barBottomPx <= decor.height - navBottomPx + 2f
            )
        }
    }

    @Test
    fun testScreenshotPrivacySettingControlsWindowFlagSecure() {
        composeRule.runOnUiThread {
            val flags = composeRule.activity.window.attributes.flags
            assertTrue(
                "FLAG_SECURE should be active by default when screenshotPrivacyEnabled=true",
                (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            )
        }

        composeRule.onNodeWithContentDescription("Profil").performClick()
        composeRule.onNodeWithText("Profil & Keamanan").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_screenshot_privacy").performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            var cleared = false
            composeRule.runOnUiThread {
                val flags = composeRule.activity.window.attributes.flags
                cleared = (flags and WindowManager.LayoutParams.FLAG_SECURE) == 0
            }
            cleared
        }

        composeRule.onNodeWithTag("switch_screenshot_privacy").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            var restored = false
            composeRule.runOnUiThread {
                val flags = composeRule.activity.window.attributes.flags
                restored = (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            }
            restored
        }
    }

    @Test
    fun testLegacyPinBiometricAndKeystoreStateNeverLocksStartupForegroundOrRecreation() {
        val app = composeRule.activity.application as FinoraApp
        try {
            runBlocking(Dispatchers.IO) {
                app.repository.createAccount("Dompet Terjaga", AccountType.BANK, 750_000L)
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings {
                    it.copy(
                        hasCompletedOnboarding = true,
                        pinEnabled = true,
                        biometricEnabled = true,
                        hideAmounts = true,
                        themeMode = com.finora.finance.domain.model.ThemeMode.LIGHT,
                        screenshotPrivacyEnabled = false,
                        autoLockTimeoutSec = 10
                    )
                }
            }

            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
            }

            // Must open straight to Home without PIN lock screen
            assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())
            composeRule.onNodeWithText("Total Saldo Tersedia").assertIsDisplayed()

            val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
            assertFalse(vm.isLocked.value)
            assertEquals(StartupSecurityPhase.SETTINGS_AVAILABLE, vm.settingsState.value.phase)
            assertFalse(vm.settingsState.value.hasPinConfigured)
            assertFalse(vm.settingsState.value.settings.pinEnabled)
            assertFalse(vm.settingsState.value.settings.biometricEnabled)

            // Unrelated settings and financial records are preserved
            assertTrue(vm.settingsState.value.settings.hideAmounts)
            assertEquals(com.finora.finance.domain.model.ThemeMode.LIGHT, vm.settingsState.value.settings.themeMode)
            assertFalse(vm.settingsState.value.settings.screenshotPrivacyEnabled)

            // Foreground resume after timeout must NOT relock
            composeRule.runOnUiThread {
                vm.onAppBackgrounded(0L)
                vm.onAppForegrounded(10_000_000L)
            }
            composeRule.waitForIdle()
            assertFalse(vm.isLocked.value)
            assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())

            // Simulated process death via fresh ViewModelStore stays unlocked and preserves Room rows
            val freshStore = ViewModelStore()
            try {
                val freshVm = ViewModelProvider(
                    freshStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                )[FinoraViewModel::class.java]
                composeRule.waitUntil(timeoutMillis = 15_000L) {
                    freshVm.settingsState.value.isLoaded
                }
                assertFalse(freshVm.isLocked.value)
                assertEquals(StartupSecurityPhase.SETTINGS_AVAILABLE, freshVm.settingsState.value.phase)
            } finally {
                freshStore.clear()
            }

            val accounts = runBlocking(Dispatchers.IO) { app.database.dao().getAllAccounts() }
            assertEquals(1, accounts.size)
            assertEquals("Dompet Terjaga", accounts.first().name)
            assertEquals(750_000L, accounts.first().cachedBalance)
            val persistedRow = runBlocking(Dispatchers.IO) { app.database.dao().getSettings()!! }
            assertTrue("Legacy Room pinEnabled flag must remain non-destructively preserved", persistedRow.pinEnabled)
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.database.clearAllTables()
                app.repository.ensureInitialSeed()
            }
        }
    }

    @Test
    fun testSettingsHidesPinAndBiometricControlsAndTogglesScreenshotPrivacyWithoutPinDialog() {
        val app = composeRule.activity.application as FinoraApp
        try {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings {
                    it.copy(pinEnabled = true, biometricEnabled = true, screenshotPrivacyEnabled = true)
                }
            }

            composeRule.onNodeWithContentDescription("Profil").performClick()
            composeRule.onNodeWithText("Profil & Keamanan").assertIsDisplayed()

            // No user-facing PIN activation, PIN management, biometric switch, or lock-now controls
            assertTrue(composeRule.onAllNodesWithTag("settings_pin_action_button").fetchSemanticsNodes().isEmpty())
            assertTrue(composeRule.onAllNodesWithTag("switch_biometric").fetchSemanticsNodes().isEmpty())
            assertTrue(composeRule.onAllNodesWithTag("settings_lock_now_button").fetchSemanticsNodes().isEmpty())
            assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())
            composeRule.onNodeWithTag("settings_deferred_pin_notice").performScrollTo().assertIsDisplayed()

            // Toggling screenshot privacy OFF clears FLAG_SECURE directly without showing a PIN confirmation dialog
            composeRule.onNodeWithTag("switch_screenshot_privacy").performScrollTo().performClick()
            assertTrue(composeRule.onAllNodesWithTag("screenshot_privacy_pin_dialog").fetchSemanticsNodes().isEmpty())
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                var cleared = false
                composeRule.runOnUiThread {
                    cleared = (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) == 0
                }
                cleared
            }
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.repository.updateSettings {
                    it.copy(pinEnabled = false, biometricEnabled = false, screenshotPrivacyEnabled = true)
                }
            }
        }
    }

    @Test
    fun testDeferredPinMutationAndLockApisCannotLockOutUsability() {
        val app = composeRule.activity.application as FinoraApp
        val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
        val enableRes = CompletableDeferred<Result<Unit>>()
        val recoveryRes = CompletableDeferred<Result<Unit>>()
        val disableRes = CompletableDeferred<Boolean>()

        composeRule.runOnUiThread {
            vm.enablePin("4826") { enableRes.complete(it) }
            vm.recoverMissingKeystorePin("7391") { recoveryRes.complete(it) }
            vm.disablePin("4826") { disableRes.complete(it) }
            vm.setBiometricEnabled(true)
            vm.onBiometricAuthenticated()
            vm.lockNow()
            vm.submitPin("0000")
        }

        val enableOutcome = runBlocking(Dispatchers.IO) { enableRes.await() }
        val recoveryOutcome = runBlocking(Dispatchers.IO) { recoveryRes.await() }
        val disableOutcome = runBlocking(Dispatchers.IO) { disableRes.await() }
        assertTrue(enableOutcome.isFailure)
        assertTrue(recoveryOutcome.isFailure)
        assertFalse(disableOutcome)

        composeRule.waitForIdle()
        assertFalse(vm.isLocked.value)
        assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()
        assertFalse(runBlocking(Dispatchers.IO) { PinSecurityManager(app).hasPinConfigured() })
    }

    @Test
    fun testNotificationActionsAndRecordPaymentContextDrainAndSurviveProcessDeathWithoutPinLock() {
        val app = composeRule.activity.application as FinoraApp
        val now = 1_732_800_000_000L
        try {
            lateinit var accId: String
            runBlocking(Dispatchers.IO) {
                val acc = app.repository.createAccount("BCA", AccountType.BANK, 2_000_000L)
                accId = acc.id
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-pd",
                        name = "Internet Rumah",
                        kind = SubscriptionKind.UTILITY,
                        amount = 300_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                // Legacy PIN & biometric flags must not block notifications
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = true) }
            }
            val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                vm.settingsState.value.isLoaded && !vm.isLocked.value
            }

            val payTok = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-pd",
                notificationId = 7001
            )
            fun makePayIntent() = Intent(app, MainActivity::class.java).apply {
                action = "com.finora.finance.TEST_NOTIF_PAY_NO_PIN"
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 7001)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-pd")
                putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, payTok)
            }

            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(makePayIntent())
            }
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                app.notificationActionStore.isCompleted(payTok) &&
                    composeRule.onAllNodesWithText("Langganan & Tagihan Rutin").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1_700_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
            assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())

            // Replaying identical completed intent across process restart must NOT pay twice
            val secondStore = ViewModelStore()
            try {
                val secondVm = ViewModelProvider(
                    secondStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                )[FinoraViewModel::class.java]
                composeRule.waitUntil(timeoutMillis = 15_000L) { secondVm.settingsState.value.isLoaded }
                assertFalse(secondVm.isLocked.value)
                secondVm.enqueueLaunchIntent(makePayIntent())
                composeRule.waitForIdle()
                assertEquals(1_700_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
            } finally {
                secondStore.clear()
            }

            // Record payment intent shows context banner across recreate() and ViewModelStore process death until dismissed
            val recordIntent = Intent(app, MainActivity::class.java).apply {
                action = "com.finora.finance.TEST_NOTIF_RECORD_NO_PIN"
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "transactions")
                putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_RECORD_PAYMENT)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 7002)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "DEBT")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "debt-99")
            }
            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(recordIntent)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Catat Pembayaran (DEBT · debt-99)").assertIsDisplayed()

            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNodeWithText("Tutup").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isEmpty() &&
                    app.notificationActionStore.getActiveRecordPaymentContext() == null
            }
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.notificationActionStore.clearAll()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testMultiItemNotificationQueueFailureRetryAndSequentialDrainWithoutPinLock() {
        val app = composeRule.activity.application as FinoraApp
        val now = 1_732_800_000_000L
        try {
            lateinit var accId: String
            runBlocking(Dispatchers.IO) {
                val acc = app.repository.createAccount("Dompet Antrean", AccountType.CASH, 50_000L, allowOverdraft = false)
                accId = acc.id
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-fail-first",
                        name = "Tagihan Besar",
                        kind = SubscriptionKind.UTILITY,
                        amount = 300_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-ok-second",
                        name = "Pengingat Kedua",
                        kind = SubscriptionKind.SUBSCRIPTION,
                        amount = 20_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }

            val tokFailFirst = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-fail-first",
                notificationId = 8201
            )
            val tokSecond = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-ok-second",
                notificationId = 8202
            )

            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(
                    Intent(app, MainActivity::class.java).apply {
                        action = "com.finora.finance.TEST_Q_FAIL_1"
                        putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "home")
                        putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID)
                        putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 8201)
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-fail-first")
                        putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, tokFailFirst)
                    }
                )
                composeRule.activity.dispatchLaunchIntent(
                    Intent(app, MainActivity::class.java).apply {
                        action = "com.finora.finance.TEST_Q_OK_2"
                        putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                        putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_SNOOZE_REMINDER)
                        putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 8202)
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-ok-second")
                        putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, tokSecond)
                    }
                )
            }

            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithTag("pending_notification_retry_banner").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(StoredNotificationStatus.PENDING, app.notificationActionStore.getAction(tokFailFirst)?.status)
            assertEquals(StoredNotificationStatus.PENDING, app.notificationActionStore.getAction(tokSecond)?.status)
            assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-ok-second")!!.nextDueMillis })

            runBlocking(Dispatchers.IO) {
                app.repository.recordTransaction(
                    TransactionEntity(
                        id = "tx-topup-queue",
                        type = TransactionType.INCOME,
                        status = TransactionStatus.POSTED,
                        amount = 500_000L,
                        accountId = accId,
                        description = "Topup Antrean",
                        dateMillis = now,
                        postingKey = "pk-topup-queue",
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
            composeRule.onNodeWithTag("notif_retry_action_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pending_notification_retry_banner").fetchSemanticsNodes().isEmpty() &&
                    app.notificationActionStore.isCompleted(tokFailFirst) &&
                    app.notificationActionStore.isCompleted(tokSecond)
            }
            assertEquals(250_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
            assertEquals(now + 24L * 3600L * 1000L, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-ok-second")!!.nextDueMillis })
        } finally {
            runBlocking(Dispatchers.IO) {
                app.notificationActionStore.clearAll()
            }
        }
    }

    @Test
    fun testDatabaseReadErrorShowsRecoverableErrorScreenWithoutPinLockout() {
        val app = composeRule.activity.application as FinoraApp
        val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
        try {
            app.settingsReader = { error("DB_READ_FAILED") }
            vm.retrySecurityInitialization()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("security_error_screen").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())
            assertFalse(vm.isLocked.value)

            composeRule.runOnUiThread {
                val flags = composeRule.activity.window.attributes.flags
                assertTrue((flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
            }

            app.settingsReader = { app.database.dao().getSettings() }
            composeRule.onNodeWithTag("security_retry_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
            }
            assertFalse(vm.isLocked.value)
        } finally {
            app.settingsReader = { app.database.dao().getSettings() }
        }
    }

    @Test
    fun testDismissingPersistenceErrorBannerPreservesQuarantinedBackupAndRetryRecovery() {
        val app = composeRule.activity.application as FinoraApp
        val now = 1_732_800_000_000L
        val doneToken = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-corrupt-ui-done",
            notificationId = 9401
        )
        val pendingToken = NotificationActionIdempotency.buildCanonicalToken(
            action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
            targetKind = "SUBSCRIPTION",
            targetId = "sub-corrupt-ui-pending",
            notificationId = 9402
        )
        val quarantinedPayload = """
            {
              "actions": [
                {
                  "token": "$doneToken",
                  "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-corrupt-ui-done",
                  "notificationId": 9401,
                  "status": "COMPLETED",
                  "attemptCount": 0,
                  "lastError": null,
                  "createdAtMillis": 1000,
                  "updatedAtMillis": 1050
                },
                {
                  "token": "$pendingToken",
                  "action": "${NotificationActionReceiver.ACTION_SNOOZE_REMINDER}",
                  "navTarget": "subscriptions",
                  "targetKind": "SUBSCRIPTION",
                  "targetId": "sub-corrupt-ui-pending",
                  "notificationId": 9402,
                  "status": "PENDING",
                  "attemptCount": 0,
                  "lastError": null,
                  "createdAtMillis": 1100,
                  "updatedAtMillis": 1100
                },
                {"token": "corrupt-ui-entry", "notificationId": "NOT_A_NUMBER"}
              ]
            }
        """.trimIndent()

        val testStorage = object : NotificationSnapshotStorage {
            @Volatile var raw: String? = quarantinedPayload
            @Volatile var corrupted: String? = null
            override fun readSnapshotRaw(): String? = raw
            override fun writeSnapshotRaw(raw: String): Boolean {
                this.raw = raw
                return true
            }
            override fun readCorruptedRaw(): String? = corrupted
            override fun writeCorruptedRaw(raw: String?): Boolean {
                corrupted = raw
                return true
            }
            override fun clearAll(): Boolean {
                raw = null
                corrupted = null
                return true
            }
        }

        try {
            lateinit var accId: String
            runBlocking(Dispatchers.IO) {
                val acc = app.repository.createAccount("BCA Recovery", AccountType.BANK, 2_000_000L)
                accId = acc.id
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-corrupt-ui-done",
                        name = "Sudah Lunas",
                        kind = SubscriptionKind.SUBSCRIPTION,
                        amount = 300_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-corrupt-ui-pending",
                        name = "Tunda Valid",
                        kind = SubscriptionKind.UTILITY,
                        amount = 150_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }

            app.notificationActionStore.setStorageForTest(testStorage)

            // Deterministically trigger snapshot restore on Dispatchers.IO without relying on Activity.recreate()
            // re-running ViewModel.init; existing FinoraViewModel StateFlow collector surfaces the Home error banner.
            val restoreRes = runBlocking(Dispatchers.IO) {
                app.notificationActionStore.restoreSnapshot()
            }
            assertTrue(restoreRes.isSuccess)

            val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                vm.notificationPersistenceError.value?.code == "CORRUPTED_JSON_RECOVERED" &&
                    composeRule.onAllNodesWithTag("notification_persistence_error_banner").fetchSemanticsNodes().isNotEmpty()
            }

            // Quarantined payload preserved; COMPLETED > PENDING recovery intact; zero unintended financial mutation.
            assertEquals(quarantinedPayload, testStorage.corrupted)
            assertEquals(quarantinedPayload, app.notificationActionStore.getCorruptedSnapshotBackup())
            assertTrue(app.notificationActionStore.isCompleted(doneToken))
            assertEquals(listOf(pendingToken), app.notificationActionStore.getPendingActions().map { it.token })
            assertEquals(2_000_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
            assertNull(runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-corrupt-ui-done")!!.lastPaidCycleKey })
            assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-corrupt-ui-pending")!!.nextDueMillis })
            assertTrue(runBlocking(Dispatchers.IO) { app.database.dao().getAllTransactions().isEmpty() })

            // Dismissing the banner via the actual Home "Tutup" button -> FinoraViewModel.clearNotificationPersistenceError()
            // clears UI error ONLY; quarantined backup remains byte-for-byte intact.
            composeRule.onNodeWithTag("notif_persistence_error_dismiss_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("notification_persistence_error_banner").fetchSemanticsNodes().isEmpty() &&
                    vm.notificationPersistenceError.value == null &&
                    app.notificationActionStore.lastPersistenceError.value == null
            }

            assertEquals(quarantinedPayload, testStorage.corrupted)
            assertEquals(quarantinedPayload, app.notificationActionStore.getCorruptedSnapshotBackup())

            // Simulate a stale PENDING regression for doneToken in current storage, then invoke
            // retryRecoveryFromCorruptedPayload(): preserved backup must still recover & enforce COMPLETED > PENDING.
            testStorage.raw = """
                {
                  "actions": [
                    {
                      "token": "$doneToken",
                      "action": "${NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID}",
                      "navTarget": "subscriptions",
                      "targetKind": "SUBSCRIPTION",
                      "targetId": "sub-corrupt-ui-done",
                      "notificationId": 9401,
                      "status": "PENDING",
                      "attemptCount": 1,
                      "lastError": null,
                      "createdAtMillis": 1000,
                      "updatedAtMillis": 1025
                    }
                  ]
                }
            """.trimIndent()
            val retrySummary = runBlocking(Dispatchers.IO) {
                app.notificationActionStore.retryRecoveryFromCorruptedPayload()
            }.getOrThrow()
            assertTrue(retrySummary.hadCorruptedPayload)
            assertEquals(2, retrySummary.recoveredActionCount)
            assertTrue(app.notificationActionStore.isCompleted(doneToken))
            assertEquals(listOf(pendingToken), app.notificationActionStore.getPendingActions().map { it.token })
            assertEquals(quarantinedPayload, testStorage.corrupted)
            assertEquals(quarantinedPayload, app.notificationActionStore.getCorruptedSnapshotBackup())

            // No unintended financial mutation occurred across restore, dismiss, or recovery retry.
            assertEquals(2_000_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
            assertNull(runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-corrupt-ui-done")!!.lastPaidCycleKey })
            assertTrue(runBlocking(Dispatchers.IO) { app.database.dao().getAllTransactions().isEmpty() })
        } finally {
            app.notificationActionStore.setStorageForTest(SharedPreferencesNotificationStorage(app))
            runBlocking(Dispatchers.IO) {
                app.notificationActionStore.clearAll()
                app.database.clearAllTables()
                app.repository.ensureInitialSeed()
            }
        }
    }

    @Test
    fun testLegacyPinEmissionsAndRetryPendingNotificationActionExecuteWithoutPinLock() {
        val app = composeRule.activity.application as FinoraApp
        val realPinManager = PinSecurityManager(app)
        val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
        val staleInjectionFlow = MutableSharedFlow<AppSettingsEntity?>(extraBufferCapacity = 8)
        app.settingsFlowProvider = { merge(app.repository.observeSettings(), staleInjectionFlow) }
        vm.retrySecurityInitialization()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            vm.settingsState.value.isLoaded &&
                vm.settingsState.value.phase == StartupSecurityPhase.FRESH_INSTALL_WITHOUT_PIN &&
                !vm.isLocked.value
        }

        try {
            // 1. Live Flow emissions carrying legacy pinEnabled=true / biometricEnabled=true + Keystore PIN never lock the app
            val beforeLegacyEmission = vm.securityController.reconciliationCount.value
            runBlocking(Dispatchers.IO) {
                realPinManager.setPin("2580")
                app.repository.updateSettings { it.copy(hasCompletedOnboarding = true) }
                staleInjectionFlow.emit(DefaultSeedData.defaultSettings().copy(pinEnabled = true, biometricEnabled = true, hasCompletedOnboarding = true))
                withTimeout(5_000L) { vm.securityController.reconciliationCount.first { it > beforeLegacyEmission } }
            }
            composeRule.waitForIdle()
            assertFalse(vm.isLocked.value)
            assertEquals(StartupSecurityPhase.SETTINGS_AVAILABLE, vm.settingsState.value.phase)
            assertFalse(vm.settingsState.value.hasPinConfigured)
            assertFalse(vm.settingsState.value.settings.pinEnabled)
            assertFalse(vm.settingsState.value.settings.biometricEnabled)
            assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())

            // 2. retryPendingNotificationAction after transient execution failure drains cleanly without any PIN gate
            val now = 1_732_800_000_000L
            val retryToken = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-retry-live-1",
                notificationId = 9505
            )
            val retryStore = ViewModelStore()
            try {
                val retryVm = ViewModelProvider(
                    retryStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                )[FinoraViewModel::class.java]
                composeRule.waitUntil(timeoutMillis = 15_000L) {
                    retryVm.settingsState.value.isLoaded && !retryVm.isLocked.value
                }

                retryVm.enqueueLaunchIntent(
                    Intent(app, MainActivity::class.java).apply {
                        action = "com.finora.finance.TEST_RETRY_LIVE"
                        putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                        putExtra(
                            NotificationActionReceiver.EXTRA_DEFERRED_ACTION,
                            NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID
                        )
                        putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 9505)
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-retry-live-1")
                        putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, retryToken)
                    }
                )

                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    val p = retryVm.pendingNotificationAction.value
                    p != null && p.token == retryToken && p.attemptCount == 1 && !p.lastError.isNullOrBlank()
                }

                lateinit var accId: String
                runBlocking(Dispatchers.IO) {
                    val acc = app.repository.createAccount("Dompet Retry", AccountType.BANK, 500_000L)
                    accId = acc.id
                    app.repository.createSubscriptionBill(
                        SubscriptionBillEntity(
                            id = "sub-retry-live-1",
                            name = "Tagihan Retry",
                            kind = SubscriptionKind.SUBSCRIPTION,
                            amount = 120_000L,
                            cycle = SubscriptionCycle.MONTHLY,
                            accountId = acc.id,
                            nextDueMillis = now,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                }

                retryVm.retryPendingNotificationAction()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    app.notificationActionStore.isCompleted(retryToken) &&
                        retryVm.pendingNotificationAction.value == null
                }

                assertEquals(380_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
                assertNotNull(runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-retry-live-1")!!.lastPaidCycleKey })
                assertEquals("subscriptions", retryVm.pendingNavTarget.value)
                assertFalse(retryVm.isLocked.value)
            } finally {
                retryStore.clear()
            }
        } finally {
            app.settingsFlowProvider = { app.repository.observeSettings() }
            runBlocking(Dispatchers.IO) {
                realPinManager.clearPin()
                app.notificationActionStore.clearAll()
                app.database.clearAllTables()
                app.repository.ensureInitialSeed()
            }
        }
    }
}
