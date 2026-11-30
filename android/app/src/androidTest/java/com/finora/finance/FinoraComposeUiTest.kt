package com.finora.finance

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        runBlocking(Dispatchers.IO) {
            app.database.clearAllTables()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun testHomeScreenPrivacyToggleBottomNavAndRecreation() {
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()
        composeRule.onNodeWithText("Total Saldo Tersedia").assertIsDisplayed()

        // Privacy toggle hides and restores currency amounts
        composeRule.onNodeWithText("Sembunyikan").performClick()
        composeRule.onNodeWithText("Tampilkan").assertIsDisplayed()
        composeRule.onNodeWithText("Tampilkan").performClick()
        composeRule.onNodeWithText("Sembunyikan").assertIsDisplayed()

        // Bottom navigation across implemented Compose routes
        composeRule.onNodeWithContentDescription("Anggaran").performClick()
        composeRule.onNodeWithText("Anggaran Bulanan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Laporan").performClick()
        composeRule.onNodeWithText("Laporan Keuangan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Profil").performClick()
        composeRule.onNodeWithText("Profil & Keamanan").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Beranda").performClick()
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()

        // Activity recreation preserves Compose state & Room integration without crash
        composeRule.activityRule.scenario.recreate()
        composeRule.onNodeWithText("FINORA").assertIsDisplayed()
    }

    @Test
    fun testQuickAddRoutingAndCreatePrimaryAccountPersistsToRoom() {
        val app = composeRule.activity.application as FinoraApp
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
}
