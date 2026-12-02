package com.finora.finance

import android.content.Context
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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import com.finora.finance.notification.StoredNotificationAction
import com.finora.finance.notification.StoredNotificationStatus
import com.finora.finance.security.BiometricAuthHelper
import com.finora.finance.security.BiometricAuthenticator
import com.finora.finance.security.PinManagerContract
import com.finora.finance.security.PinSecurityManager
import com.finora.finance.widget.FinoraWidgetConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
        app.notificationActivityLauncher = { ctx, launch -> ctx.startActivity(launch) }
        app.onRepositoryMutatedHook = null
        runBlocking(Dispatchers.IO) {
            PinSecurityManager(app).clearPin()
            app.notificationActionStore.setStorageForTest(SharedPreferencesNotificationStorage(app))
            app.notificationActionStore.clearAll()
            app.database.clearAllTables()
            app.repository.ensureInitialSeed()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun testHomeScreenPrivacyToggleBottomNavAndRecreation() {
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()
        composeRule.onNodeWithText("Total Saldo Tersedia").assertIsDisplayed()

        composeRule.onNodeWithText("Sembunyikan").performClick()
        composeRule.onNodeWithText("Tampilkan").assertIsDisplayed()
        composeRule.onNodeWithText("Tampilkan").performClick()
        composeRule.onNodeWithText("Sembunyikan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Anggaran").performClick()
        composeRule.onNodeWithText("Anggaran Bulanan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Laporan").performClick()
        composeRule.onNodeWithText("Laporan Keuangan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Profil").performClick()
        composeRule.onNodeWithText("Profil & Keamanan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Beranda").performClick()
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()

        composeRule.activityRule.scenario.recreate()
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()
    }

    @Test
    fun testQuickAddRoutingAndCreatePrimaryAccountPersistsToRoom() {
        val app = composeRule.activity.application as FinoraApp
        composeRule.onNodeWithContentDescription("Catat Cepat").performClick()
        composeRule.onNodeWithText("Riwayat Transaksi (0)").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Catat Cepat").performClick()
        composeRule.onNodeWithText("Riwayat Transaksi (0)").assertIsDisplayed()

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
        composeRule.onNodeWithText("Langganan & Tagihan Rutin").assertIsDisplayed()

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
        composeRule.onNodeWithTag("switch_screenshot_privacy").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            var cleared = false
            composeRule.runOnUiThread {
                val flags = composeRule.activity.window.attributes.flags
                cleared = (flags and WindowManager.LayoutParams.FLAG_SECURE) == 0
            }
            cleared
        }

        composeRule.onNodeWithTag("switch_screenshot_privacy").performClick()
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
    fun testPinStartupLockFlowBlocksBypassWithDeterministicBiometricCancelAndSuccess() {
        val app = composeRule.activity.application as FinoraApp
        var shouldSucceedBiometric = false
        app.biometricAuthenticator = object : BiometricAuthenticator {
            override fun canAuthenticate(context: Context): Boolean = true
            override fun prompt(
                activity: FragmentActivity,
                onSuccess: () -> Unit,
                onError: (String) -> Unit
            ) {
                if (shouldSucceedBiometric) {
                    onSuccess()
                } else {
                    onError("Autentikasi biometrik dibatalkan pengguna.")
                }
            }
        }

        try {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings {
                    it.copy(pinEnabled = true, biometricEnabled = true)
                }
            }

            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            // Financial dashboard must not be rendered behind lock screen; failed biometric keeps lock
            assertTrue(composeRule.onAllNodesWithText("Total Saldo Tersedia").fetchSemanticsNodes().isEmpty())
            assertTrue(composeRule.onAllNodesWithTag("floating_bottom_nav_bar").fetchSemanticsNodes().isEmpty())
            composeRule.onNodeWithTag("pin_biometric_button").assertIsDisplayed()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_error_text").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("pin_error_text").assertIsDisplayed()

            // Wrong PIN executes PBKDF2 asynchronously on IO, stays locked, and clears input
            listOf("0", "0", "0", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("PIN salah (1/5).").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("pin_lock_screen").assertIsDisplayed()

            // Valid PIN unlocks to Home cleanly
            listOf("2", "5", "8", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Total Saldo Tersedia").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("FINORA").assertIsDisplayed()

            // Verify biometric success unlocks when locked again
            composeRule.onNodeWithContentDescription("Profil").performClick()
            composeRule.onNodeWithTag("settings_lock_now_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }
            shouldSucceedBiometric = true
            composeRule.onNodeWithTag("pin_biometric_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Profil & Keamanan").fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            app.biometricAuthenticator = BiometricAuthHelper
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testActivatingPinLiveLocksImmediatelyAndPreservesLockAcrossRecreation() {
        val app = composeRule.activity.application as FinoraApp
        try {
            composeRule.onNodeWithText("FINORA").assertIsDisplayed()

            // Activate PIN while ViewModel is already alive -> must lock immediately without cold restart
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).setPin("1357")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            // Recreation while locked must stay locked
            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(composeRule.onAllNodesWithText("Total Saldo Tersedia").fetchSemanticsNodes().isEmpty())

            // Unlock with valid PIN
            listOf("1", "3", "5", "7").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
            }

            // Recreation while unlocked stays unlocked (no accidental relock on config change)
            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isEmpty())
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testMissingKeystorePinShowsRecoveryFlowPreservesDataAndAllowsDisablingPin() {
        val app = composeRule.activity.application as FinoraApp
        try {
            runBlocking(Dispatchers.IO) {
                app.repository.createAccount("Dompet Terlindungi", AccountType.BANK, 750_000L)
                PinSecurityManager(app).clearPin()
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_recovery_button").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("pin_mismatch_notice").assertIsDisplayed()

            // Recover Keystore with a new PIN through explicit user acknowledgement dialog
            composeRule.onNodeWithTag("pin_recovery_button").performClick()
            composeRule.onNodeWithTag("pin_recovery_confirm_checkbox").performClick()
            composeRule.onNodeWithTag("pin_recovery_input").performTextInput("7391")
            composeRule.onNodeWithTag("pin_recovery_confirm_input").performTextInput("7391")
            composeRule.onNodeWithTag("pin_recovery_submit_button").performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
            }

            // Room data preserved and new PIN is configured in Keystore
            val accounts = runBlocking(Dispatchers.IO) { app.database.dao().getAllAccounts() }
            assertEquals(1, accounts.size)
            assertEquals("Dompet Terlindungi", accounts.first().name)
            assertTrue(runBlocking(Dispatchers.IO) { PinSecurityManager(app).hasPinConfigured() })

            // New PIN works to disable PIN lock cleanly in Settings
            composeRule.onNodeWithContentDescription("Profil").performClick()
            composeRule.onNodeWithTag("settings_pin_action_button").performClick()
            composeRule.onNodeWithTag("settings_disable_pin_input").performTextInput("7391")
            composeRule.onNodeWithTag("settings_disable_pin_confirm").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Atur PIN").fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testFlagSecureEnforcedWhileLockedEvenWhenSettingOffAndRequiresPinToDisable() {
        val app = composeRule.activity.application as FinoraApp
        try {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings {
                    it.copy(pinEnabled = true, screenshotPrivacyEnabled = false)
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            // Lock screen MUST enforce FLAG_SECURE even when screenshotPrivacyEnabled=false
            composeRule.runOnUiThread {
                val flags = composeRule.activity.window.attributes.flags
                assertTrue(
                    "FLAG_SECURE must stay active while lock screen is visible",
                    (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
                )
            }

            // Unlock with PIN -> FLAG_SECURE clears because setting was false
            listOf("2", "5", "8", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                var cleared = false
                composeRule.runOnUiThread {
                    cleared = (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) == 0
                }
                cleared
            }

            // Re-enable screenshot privacy, then toggling it off requires PIN confirmation dialog
            composeRule.onNodeWithContentDescription("Profil").performClick()
            composeRule.onNodeWithTag("switch_screenshot_privacy").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                var set = false
                composeRule.runOnUiThread {
                    set = (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
                }
                set
            }

            composeRule.onNodeWithTag("switch_screenshot_privacy").performClick()
            composeRule.onNodeWithTag("screenshot_privacy_pin_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("screenshot_privacy_pin_input").performTextInput("2580")
            composeRule.onNodeWithTag("screenshot_privacy_pin_confirm_button").performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                var clearedAgain = false
                composeRule.runOnUiThread {
                    clearedAgain = (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) == 0
                }
                clearedAgain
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
    fun testDeferredNotificationActionAndRecordPaymentContextExecuteOnlyAfterPinUnlock() {
        val app = composeRule.activity.application as FinoraApp
        try {
            val now = 1_732_800_000_000L
            lateinit var accId: String
            runBlocking(Dispatchers.IO) {
                val acc = app.repository.createAccount("BCA", AccountType.BANK, 2_000_000L)
                accId = acc.id
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-deferred",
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
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            // Dispatch deferred subscription-paid intent while locked -> must NOT pay before unlock
            val deferredPayIntent = Intent(app, MainActivity::class.java).apply {
                action = "com.finora.finance.TEST_NOTIF_DEFERRED_PAY"
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 4001)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-deferred")
            }
            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(deferredPayIntent)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                app.notificationActionStore.getFirstPendingAction() != null
            }
            composeRule.waitForIdle()
            assertEquals(2_000_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })

            // Unlock with PIN -> deferred subscription payment runs once and navigates to subscriptions
            listOf("2", "5", "8", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Langganan & Tagihan Rutin").fetchSemanticsNodes().isNotEmpty() &&
                    runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance } == 1_700_000L
            }

            // Dispatch ACTION_RECORD_PAYMENT -> navigates to transactions with target context banner
            val recordPayIntent = Intent(app, MainActivity::class.java).apply {
                action = "com.finora.finance.TEST_NOTIF_RECORD_PAY"
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "transactions")
                putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_RECORD_PAYMENT)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 4002)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "DEBT")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "debt-42")
            }
            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(recordPayIntent)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Catat Pembayaran (DEBT · debt-42)").assertIsDisplayed()
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.notificationActionStore.clearAll()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testNotificationPendingSurvivesRecreationAndProcessDeathAndExecutesOnlyOnceAfterPinUnlock() {
        val app = composeRule.activity.application as FinoraApp
        val now = 1_732_800_000_000L
        try {
            runBlocking(Dispatchers.IO) {
                val acc = app.repository.createAccount("BCA", AccountType.BANK, 2_000_000L)
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-pd",
                        name = "Paket Data",
                        kind = SubscriptionKind.SUBSCRIPTION,
                        amount = 150_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            fun makeSnoozeIntent() = Intent(app, MainActivity::class.java).apply {
                action = "com.finora.finance.TEST_NOTIF_SNOOZE_PD"
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_SNOOZE_REMINDER)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 7001)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-pd")
            }

            // Duplicate identical snooze intents while pending must queue ONCE and NOT mutate DB before unlock
            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(makeSnoozeIntent())
                composeRule.activity.dispatchLaunchIntent(makeSnoozeIntent())
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                app.notificationActionStore.getFirstPendingAction() != null
            }
            composeRule.waitForIdle()
            assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-pd")!!.nextDueMillis })

            // Survives Activity.recreate() while locked
            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-pd")!!.nextDueMillis })
            assertNotNull(app.notificationActionStore.getFirstPendingAction())

            // Simulate OS process death before PIN unlock via fresh ViewModel instance
            val freshStore = ViewModelStore()
            try {
                val freshVm = ViewModelProvider(
                    freshStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                )[FinoraViewModel::class.java]
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    freshVm.settingsState.value.isLoaded && freshVm.isLocked.value
                }
                assertNotNull(freshVm.pendingNotificationAction.value)
                assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-pd")!!.nextDueMillis })

                freshVm.submitPin("2580")
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    !freshVm.isLocked.value &&
                        freshVm.pendingNotificationAction.value == null &&
                        runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-pd")!!.nextDueMillis } ==
                        now + 24L * 3600L * 1000L
                }
            } finally {
                freshStore.clear()
            }

            // Simulate second process restart and replay identical completed intent -> must NOT snooze again
            val secondStore = ViewModelStore()
            try {
                val secondVm = ViewModelProvider(
                    secondStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                )[FinoraViewModel::class.java]
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    secondVm.settingsState.value.isLoaded && secondVm.isLocked.value
                }
                secondVm.enqueueLaunchIntent(makeSnoozeIntent())
                secondVm.submitPin("2580")
                composeRule.waitUntil(timeoutMillis = 5_000L) { !secondVm.isLocked.value }
                composeRule.waitForIdle()
                assertEquals(
                    now + 24L * 3600L * 1000L,
                    runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-pd")!!.nextDueMillis }
                )
            } finally {
                secondStore.clear()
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
    fun testRecordPaymentContextSurvivesRecreationAndProcessDeathUntilCleared() {
        val app = composeRule.activity.application as FinoraApp
        try {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            val recordIntent = Intent(app, MainActivity::class.java).apply {
                action = "com.finora.finance.TEST_NOTIF_RECORD_PAY_PD"
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "transactions")
                putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_RECORD_PAYMENT)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 7002)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "DEBT")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "debt-99")
            }
            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(recordIntent)
            }
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isEmpty())
            assertNull(app.notificationActionStore.getActiveRecordPaymentContext())

            listOf("2", "5", "8", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Catat Pembayaran (DEBT · debt-99)").assertIsDisplayed()

            // Survives Activity.recreate()
            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Catat Pembayaran (DEBT · debt-99)").assertIsDisplayed()

            // Survives simulated OS process death via fresh ViewModel instance
            val freshStore = ViewModelStore()
            try {
                val freshVm = ViewModelProvider(
                    freshStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                )[FinoraViewModel::class.java]
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    freshVm.activeNotificationContext.value != null
                }
                assertEquals("DEBT", freshVm.activeNotificationContext.value?.targetKind)
                assertEquals("debt-99", freshVm.activeNotificationContext.value?.targetId)
            } finally {
                freshStore.clear()
            }

            // Dismissing completes/clears persisted context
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
    fun testDeferredNotificationFailureRetainsPendingForRetryAndSucceedsWithoutDuplication() {
        val app = composeRule.activity.application as FinoraApp
        val now = 1_732_800_000_000L
        try {
            lateinit var accId: String
            runBlocking(Dispatchers.IO) {
                val acc = app.repository.createAccount("Dompet Minim", AccountType.CASH, 50_000L, allowOverdraft = false)
                accId = acc.id
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-retry",
                        name = "Listrik",
                        kind = SubscriptionKind.UTILITY,
                        amount = 300_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            val token = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-retry",
                notificationId = 7003
            )
            val payIntent = Intent(app, MainActivity::class.java).apply {
                action = "com.finora.finance.TEST_NOTIF_RETRY"
                putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "home")
                putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 7003)
                putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-retry")
                putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, token)
            }
            composeRule.runOnUiThread {
                composeRule.activity.dispatchLaunchIntent(payIntent)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                app.notificationActionStore.getAction(token) != null
            }
            composeRule.waitForIdle()

            // Unlock -> insufficient funds fails repository call -> MUST remain PENDING and show retry banner
            listOf("2", "5", "8", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pending_notification_retry_banner").fetchSemanticsNodes().isNotEmpty()
            }
            val failedAction = app.notificationActionStore.getAction(token)!!
            assertEquals(StoredNotificationStatus.PENDING, failedAction.status)
            assertTrue(failedAction.attemptCount >= 1)
            assertFalse(app.notificationActionStore.isCompleted(token))
            assertEquals(50_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })

            // Top up balance and click retry -> pays ONCE cleanly and marks COMPLETED
            runBlocking(Dispatchers.IO) {
                app.repository.recordTransaction(
                    TransactionEntity(
                        id = "tx-topup-ui",
                        type = TransactionType.INCOME,
                        status = TransactionStatus.POSTED,
                        amount = 500_000L,
                        accountId = accId,
                        description = "Topup",
                        dateMillis = now,
                        postingKey = "pk-ui-tu",
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
            composeRule.onNodeWithTag("notif_retry_action_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pending_notification_retry_banner").fetchSemanticsNodes().isEmpty() &&
                    app.notificationActionStore.isCompleted(token)
            }
            assertEquals(250_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.notificationActionStore.clearAll()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testBiometricUnlockOnConfigurationMismatchRepairsDbAndHandlesDbFailureFailClosed() {
        val app = composeRule.activity.application as FinoraApp
        app.biometricAuthenticator = object : BiometricAuthenticator {
            override fun canAuthenticate(context: Context): Boolean = true
            override fun prompt(
                activity: FragmentActivity,
                onSuccess: () -> Unit,
                onError: (String) -> Unit
            ) {
                onSuccess()
            }
        }

        try {
            runBlocking(Dispatchers.IO) {
                app.repository.createAccount("Dompet Mismatch", AccountType.BANK, 1_000_000L)
                PinSecurityManager(app).setPin("2580")
                // Trigger SECURITY_CONFIGURATION_MISMATCH: Keystore has PIN, DB pinEnabled=false, biometric=true
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = true) }
                // Inject SQLite trigger causing DB write failure during mismatch sync
                app.database.openHelper.writableDatabase.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS fail_settings_write BEFORE INSERT ON app_settings BEGIN SELECT RAISE(ABORT, 'DB_WRITE_FAILED'); END;"
                )
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            // Automatic biometric prompt failed DB sync -> MUST stay locked, NOT falsely unlock or claim PIN_CONFIGURED
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_error_text").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("pin_lock_screen").assertIsDisplayed()
            assertFalse(runBlocking(Dispatchers.IO) { app.database.dao().getSettings()!!.pinEnabled })

            // Remove DB write failure trigger and retry biometric unlock -> syncs pinEnabled=true & unlocks cleanly
            runBlocking(Dispatchers.IO) {
                app.database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_settings_write")
            }
            composeRule.onNodeWithTag("pin_biometric_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
            }

            val repairedSettings = runBlocking(Dispatchers.IO) { app.database.dao().getSettings()!! }
            assertTrue(repairedSettings.pinEnabled)
            assertTrue(runBlocking(Dispatchers.IO) { PinSecurityManager(app).hasPinConfigured() })
            assertTrue(runBlocking(Dispatchers.IO) { PinSecurityManager(app).verifyPin("2580") })
            val accounts = runBlocking(Dispatchers.IO) { app.database.dao().getAllAccounts() }
            assertEquals(1, accounts.size)
            assertEquals("Dompet Mismatch", accounts.first().name)
        } finally {
            app.biometricAuthenticator = BiometricAuthHelper
            runBlocking(Dispatchers.IO) {
                runCatching { app.database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_settings_write") }
                PinSecurityManager(app).clearPin()
                app.notificationActionStore.clearAll()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testMultiItemNotificationQueueDrainsSequentiallyInOrderAfterPinUnlockAndSurvivesRecreation() {
        val app = composeRule.activity.application as FinoraApp
        val now = 1_732_800_000_000L
        try {
            lateinit var accId: String
            runBlocking(Dispatchers.IO) {
                val acc = app.repository.createAccount("BCA Antrean", AccountType.BANK, 2_000_000L)
                accId = acc.id
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-q1",
                        name = "Musik Bulanan",
                        kind = SubscriptionKind.SUBSCRIPTION,
                        amount = 100_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-q2",
                        name = "Cloud Storage",
                        kind = SubscriptionKind.SUBSCRIPTION,
                        amount = 250_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = acc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }

            val tok1 = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-q1",
                notificationId = 8101
            )
            val tok2 = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-q2",
                notificationId = 8102
            )
            val tok3 = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_RECORD_PAYMENT,
                targetKind = "DEBT",
                targetId = "debt-q3",
                notificationId = 8103
            )

            fun dispatchItem(intent: Intent, expectedCount: Int) {
                composeRule.runOnUiThread {
                    composeRule.activity.dispatchLaunchIntent(intent)
                }
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    app.notificationActionStore.getPendingActions().size == expectedCount
                }
            }

            dispatchItem(
                Intent(app, MainActivity::class.java).apply {
                    action = "com.finora.finance.TEST_MULTI_Q1"
                    putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                    putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_SNOOZE_REMINDER)
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 8101)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-q1")
                    putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, tok1)
                },
                expectedCount = 1
            )
            dispatchItem(
                Intent(app, MainActivity::class.java).apply {
                    action = "com.finora.finance.TEST_MULTI_Q2"
                    putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                    putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID)
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 8102)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-q2")
                    putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, tok2)
                },
                expectedCount = 2
            )
            dispatchItem(
                Intent(app, MainActivity::class.java).apply {
                    action = "com.finora.finance.TEST_MULTI_Q3"
                    putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "transactions")
                    putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_RECORD_PAYMENT)
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 8103)
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "DEBT")
                    putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "debt-q3")
                    putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, tok3)
                },
                expectedCount = 3
            )

            // No DB mutation before unlock, and all 3 items survive Activity.recreate()
            assertEquals(2_000_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
            composeRule.activityRule.scenario.recreate()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf(tok1, tok2, tok3), app.notificationActionStore.getPendingActions().map { it.token })
            assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-q1")!!.nextDueMillis })
            assertNull(runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-q2")!!.lastPaidCycleKey })

            // Single PIN unlock must drain all 3 queued actions sequentially without restart or extra tap
            listOf("2", "5", "8", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()

            val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                app.notificationActionStore.getPendingActions().isEmpty() &&
                    vm.pendingNotificationAction.value == null &&
                    composeRule.onAllNodesWithTag("tx_notification_context_banner").fetchSemanticsNodes().isNotEmpty()
            }

            assertTrue(app.notificationActionStore.isCompleted(tok1))
            assertTrue(app.notificationActionStore.isCompleted(tok2))
            assertTrue(app.notificationActionStore.isCompleted(tok3))
            assertEquals(now + 24L * 3600L * 1000L, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-q1")!!.nextDueMillis })
            assertNotNull(runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-q2")!!.lastPaidCycleKey })
            assertEquals(1_750_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
            composeRule.onNodeWithText("Catat Pembayaran (DEBT · debt-q3)").assertIsDisplayed()
        } finally {
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.notificationActionStore.clearAll()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testMultiItemQueueFirstFailurePreservesSecondItemForRetryAndStopsOnRelock() {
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
                PinSecurityManager(app).setPin("2580")
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_lock_screen").fetchSemanticsNodes().isNotEmpty()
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
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                app.notificationActionStore.getPendingActions().size == 1
            }

            composeRule.runOnUiThread {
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
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                app.notificationActionStore.getPendingActions().size == 2
            }

            // Unlock -> item #1 fails (insufficient balance) -> stops cleanly while item #2 stays PENDING untouched
            listOf("2", "5", "8", "0").forEach { composeRule.onNodeWithText(it).performClick() }
            composeRule.onNodeWithTag("pin_submit_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pending_notification_retry_banner").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(StoredNotificationStatus.PENDING, app.notificationActionStore.getAction(tokFailFirst)?.status)
            assertEquals(StoredNotificationStatus.PENDING, app.notificationActionStore.getAction(tokSecond)?.status)
            assertFalse(app.notificationActionStore.isCompleted(tokSecond))
            assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-ok-second")!!.nextDueMillis })

            // Top up and click Retry -> item #1 completes, then item #2 auto-drains cleanly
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

            // Verify mid-queue relock aborts remaining items until unlocked again
            runBlocking(Dispatchers.IO) {
                app.notificationActionStore.clearAll()
                val lockAcc = app.repository.createAccount("Dompet MidLock", AccountType.BANK, 1_000_000L)
                accId = lockAcc.id
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-lock-1",
                        name = "Tagihan Pertama",
                        kind = SubscriptionKind.SUBSCRIPTION,
                        amount = 100_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = lockAcc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                app.repository.createSubscriptionBill(
                    SubscriptionBillEntity(
                        id = "sub-lock-2",
                        name = "Pengingat Tertunda",
                        kind = SubscriptionKind.SUBSCRIPTION,
                        amount = 50_000L,
                        cycle = SubscriptionCycle.MONTHLY,
                        accountId = lockAcc.id,
                        nextDueMillis = now,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }

            val tokLock1 = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-lock-1",
                notificationId = 8301
            )
            val tokLock2 = NotificationActionIdempotency.buildCanonicalToken(
                action = NotificationActionReceiver.ACTION_SNOOZE_REMINDER,
                targetKind = "SUBSCRIPTION",
                targetId = "sub-lock-2",
                notificationId = 8302
            )

            val lockStore = ViewModelStore()
            try {
                val lockVm = ViewModelProvider(
                    lockStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                )[FinoraViewModel::class.java]
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    lockVm.settingsState.value.isLoaded && lockVm.isLocked.value
                }

                lockVm.enqueueLaunchIntent(
                    Intent(app, MainActivity::class.java).apply {
                        action = "com.finora.finance.TEST_MIDLOCK_1"
                        putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "home")
                        putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_MARK_SUBSCRIPTION_PAID)
                        putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 8301)
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-lock-1")
                        putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, tokLock1)
                    }
                )
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    app.notificationActionStore.getPendingActions().size == 1
                }
                lockVm.enqueueLaunchIntent(
                    Intent(app, MainActivity::class.java).apply {
                        action = "com.finora.finance.TEST_MIDLOCK_2"
                        putExtra(FinoraWidgetConstants.EXTRA_NAV_TARGET, "subscriptions")
                        putExtra(NotificationActionReceiver.EXTRA_DEFERRED_ACTION, NotificationActionReceiver.ACTION_SNOOZE_REMINDER)
                        putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 8302)
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_KIND, "SUBSCRIPTION")
                        putExtra(NotificationActionReceiver.EXTRA_TARGET_ID, "sub-lock-2")
                        putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, tokLock2)
                    }
                )
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    app.notificationActionStore.getPendingActions().size == 2
                }

                // Trigger lockNow() right as item #1 finishes committing
                app.onRepositoryMutatedHook = {
                    if (app.database.dao().getSubscriptionById("sub-lock-1")?.lastPaidCycleKey != null) {
                        lockVm.lockNow()
                    }
                }

                lockVm.submitPin("2580")
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    app.notificationActionStore.isCompleted(tokLock1) && lockVm.isLocked.value
                }
                composeRule.waitForIdle()

                assertEquals(900_000L, runBlocking(Dispatchers.IO) { app.database.dao().getAccountById(accId)!!.cachedBalance })
                assertFalse(app.notificationActionStore.isCompleted(tokLock2))
                assertEquals(now, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-lock-2")!!.nextDueMillis })
                assertEquals(listOf(tokLock2), app.notificationActionStore.getPendingActions().map { it.token })

                // Re-unlocking resumes item #2 cleanly
                app.onRepositoryMutatedHook = null
                lockVm.submitPin("2580")
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    !lockVm.isLocked.value && app.notificationActionStore.isCompleted(tokLock2)
                }
                assertEquals(now + 24L * 3600L * 1000L, runBlocking(Dispatchers.IO) { app.database.dao().getSubscriptionById("sub-lock-2")!!.nextDueMillis })
                assertTrue(app.notificationActionStore.getPendingActions().isEmpty())
            } finally {
                app.onRepositoryMutatedHook = null
                lockStore.clear()
            }
        } finally {
            app.onRepositoryMutatedHook = null
            runBlocking(Dispatchers.IO) {
                PinSecurityManager(app).clearPin()
                app.notificationActionStore.clearAll()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
        }
    }

    @Test
    fun testViewModelRecoverMissingKeystorePinConcurrencySingleFlightFailureAndRetry() {
        val app = composeRule.activity.application as FinoraApp
        val realPinManager = PinSecurityManager(app)
        val setPinCalls = AtomicInteger(0)
        val firstSetPinEntered = CountDownLatch(1)
        val releaseFirstSetPin = CountDownLatch(1)
        val gateFirstCall = java.util.concurrent.atomic.AtomicBoolean(true)

        app.pinManagerProvider = {
            object : PinManagerContract by realPinManager {
                override fun setPin(pin: String) {
                    val callIdx = setPinCalls.incrementAndGet()
                    if (callIdx == 1 && gateFirstCall.get()) {
                        firstSetPinEntered.countDown()
                        releaseFirstSetPin.await(5, TimeUnit.SECONDS)
                    }
                    realPinManager.setPin(pin)
                }
            }
        }

        try {
            runBlocking(Dispatchers.IO) {
                app.repository.createAccount("Dompet Recovery", AccountType.BANK, 800_000L)
                realPinManager.clearPin()
                app.repository.updateSettings { it.copy(pinEnabled = true, biometricEnabled = false) }
                // Cause DB failure during recovery #1 AFTER Keystore setPin runs
                app.database.openHelper.writableDatabase.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS fail_recovery_settings BEFORE INSERT ON app_settings BEGIN SELECT RAISE(ABORT, 'RECOVERY_DB_FAILED'); END;"
                )
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("pin_recovery_button").fetchSemanticsNodes().isNotEmpty()
            }

            val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]
            assertEquals(StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH, vm.settingsState.value.phase)
            assertTrue(vm.isLocked.value)

            // Launch 4 concurrent recovery calls while #1 holds inside Keystore setPin
            val callbackResults = List(4) { CompletableDeferred<Result<Unit>>() }
            vm.recoverMissingKeystorePin("8426") { callbackResults[0].complete(it) }
            assertTrue(firstSetPinEntered.await(5, TimeUnit.SECONDS))

            composeRule.runOnUiThread {
                for (i in 1..3) {
                    vm.recoverMissingKeystorePin("8426") { callbackResults[i].complete(it) }
                }
            }
            releaseFirstSetPin.countDown()

            val outcomes = runBlocking(Dispatchers.IO) { callbackResults.awaitAll() }
            assertEquals(1, setPinCalls.get())
            assertTrue(outcomes.all { it.isFailure })
            assertEquals(3, outcomes.drop(1).count { it.exceptionOrNull()?.message?.contains("berlangsung") == true })

            // Failed DB write must keep app locked, recoverable, and write 0 recovery audit logs
            composeRule.waitForIdle()
            assertTrue(vm.isLocked.value)
            assertEquals(StartupSecurityPhase.SECURITY_CONFIGURATION_MISMATCH, vm.settingsState.value.phase)
            composeRule.onNodeWithTag("pin_recovery_button").assertIsDisplayed()
            val auditCountAfterFailure = runBlocking(Dispatchers.IO) {
                app.database.openHelper.readableDatabase.query(
                    "SELECT COUNT(*) FROM audit_logs WHERE action = 'SECURITY_KEYSTORE_RECOVERY'"
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    cursor.getInt(0)
                }
            }
            assertEquals(0, auditCountAfterFailure)

            // Drop DB failure trigger and perform one clean retry -> unlocks, persists pinEnabled=true, logs audit once
            gateFirstCall.set(false)
            runBlocking(Dispatchers.IO) {
                app.database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_recovery_settings")
            }

            val retryDeferred = CompletableDeferred<Result<Unit>>()
            vm.recoverMissingKeystorePin("8426") { retryDeferred.complete(it) }
            val retryOutcome = runBlocking(Dispatchers.IO) { retryDeferred.await() }
            assertTrue(retryOutcome.isSuccess)

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                !vm.isLocked.value &&
                    vm.settingsState.value.phase == StartupSecurityPhase.PIN_CONFIGURED &&
                    composeRule.onAllNodesWithText("FINORA").fetchSemanticsNodes().isNotEmpty()
            }

            assertEquals(2, setPinCalls.get())
            assertTrue(runBlocking(Dispatchers.IO) { realPinManager.hasPinConfigured() && realPinManager.verifyPin("8426") })
            assertTrue(runBlocking(Dispatchers.IO) { app.database.dao().getSettings()!!.pinEnabled })
            val auditCountAfterRetry = runBlocking(Dispatchers.IO) {
                app.database.openHelper.readableDatabase.query(
                    "SELECT COUNT(*) FROM audit_logs WHERE action = 'SECURITY_KEYSTORE_RECOVERY'"
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    cursor.getInt(0)
                }
            }
            assertEquals(1, auditCountAfterRetry)
            val preservedAccounts = runBlocking(Dispatchers.IO) { app.database.dao().getAllAccounts() }
            assertEquals(1, preservedAccounts.size)
            assertEquals("Dompet Recovery", preservedAccounts.first().name)
            assertEquals(800_000L, preservedAccounts.first().cachedBalance)
        } finally {
            app.pinManagerProvider = { ctx -> PinSecurityManager(ctx) }
            runBlocking(Dispatchers.IO) {
                runCatching { app.database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_recovery_settings") }
                realPinManager.clearPin()
                app.notificationActionStore.clearAll()
                app.repository.updateSettings { it.copy(pinEnabled = false, biometricEnabled = false) }
            }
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
            composeRule.waitUntil(timeoutMillis = 5_000L) {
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
    fun testViewModelEnablePinAndRetryPendingNotificationActionContracts() {
        val app = composeRule.activity.application as FinoraApp
        val realPinManager = PinSecurityManager(app)
        val vm = ViewModelProvider(composeRule.activity)[FinoraViewModel::class.java]

        try {
            // 1. enablePin invalid PIN -> Result<Unit> failure, settings stay pinEnabled=false
            val invalidDeferred = CompletableDeferred<Result<Unit>>()
            vm.enablePin("12") { invalidDeferred.complete(it) }
            val invalidOutcome = runBlocking(Dispatchers.IO) { invalidDeferred.await() }
            assertTrue(invalidOutcome.isFailure)
            assertFalse(runBlocking(Dispatchers.IO) { app.database.dao().getSettings()?.pinEnabled ?: true })

            // 2. enablePin valid PIN -> Result.success(Unit), Room settings pinEnabled=true, phase=PIN_CONFIGURED
            val validDeferred = CompletableDeferred<Result<Unit>>()
            vm.enablePin("4826") { validDeferred.complete(it) }
            val validOutcome = runBlocking(Dispatchers.IO) { validDeferred.await() }
            assertTrue(validOutcome.isSuccess)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                vm.settingsState.value.phase == StartupSecurityPhase.PIN_CONFIGURED &&
                    vm.settingsState.value.hasPinConfigured &&
                    vm.settingsState.value.settings.pinEnabled
            }
            assertTrue(runBlocking(Dispatchers.IO) { app.database.dao().getSettings()?.pinEnabled == true })
            assertTrue(runBlocking(Dispatchers.IO) { realPinManager.hasPinConfigured() && realPinManager.verifyPin("4826") })

            // 3. retryPendingNotificationAction after transient execution failure converts StoredNotificationAction ->
            //    PendingNotificationAction cleanly, clears lastError, preserves target context, and completes drain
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
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    retryVm.settingsState.value.phase == StartupSecurityPhase.PIN_CONFIGURED && retryVm.isLocked.value
                }
                retryVm.submitPin("4826")
                composeRule.waitUntil(timeoutMillis = 5_000L) { !retryVm.isLocked.value }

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
            } finally {
                retryStore.clear()
            }
        } finally {
            runBlocking(Dispatchers.IO) {
                realPinManager.clearPin()
                app.notificationActionStore.clearAll()
                app.database.clearAllTables()
                app.repository.ensureInitialSeed()
            }
        }
    }
}
