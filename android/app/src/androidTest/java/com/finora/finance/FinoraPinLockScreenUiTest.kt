package com.finora.finance

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finora.finance.core.designsystem.FinoraTheme
import com.finora.finance.ui.security.PinLockScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class FinoraPinLockScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun testRecoveryDoubleClickDisablesSubmitShowsProgressAndAllowsSingleRetryAfterFailure() {
        val invocationCount = AtomicInteger(0)
        var pendingCallback: ((Result<Unit>) -> Unit)? = null

        composeRule.setContent {
            FinoraTheme(darkTheme = true) {
                PinLockScreen(
                    biometricEnabled = false,
                    biometricAvailable = false,
                    hasPinConfigured = false,
                    lockoutRemainingSec = 0,
                    errorMessage = null,
                    onSubmitPin = {},
                    onRequestBiometric = {},
                    onRecoverKeystoreWithNewPin = { _, cb ->
                        invocationCount.incrementAndGet()
                        pendingCallback = cb
                    }
                )
            }
        }

        composeRule.onNodeWithTag("pin_recovery_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("pin_recovery_confirm_checkbox").performClick()
        composeRule.onNodeWithTag("pin_recovery_input").performTextInput("7391")
        composeRule.onNodeWithTag("pin_recovery_confirm_input").performTextInput("7391")

        // First click starts recovery -> disables submit, shows progress indicator, invokes callback once
        composeRule.onNodeWithTag("pin_recovery_submit_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, invocationCount.get())
        composeRule.onNodeWithTag("pin_recovery_submit_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("pin_recovery_progress").assertIsDisplayed()

        // Attempting to click while busy must NOT double-submit
        runCatching { composeRule.onNodeWithTag("pin_recovery_submit_button").performClick() }
        composeRule.waitForIdle()
        assertEquals(1, invocationCount.get())

        // Simulated recovery failure restores button enabled state and displays error
        composeRule.runOnUiThread {
            pendingCallback?.invoke(Result.failure(IllegalStateException("Keystore sementara sibuk")))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pin_recovery_error").assertIsDisplayed()
        composeRule.onNodeWithTag("pin_recovery_submit_button").assertIsEnabled()

        // Retry submission succeeds and closes dialog
        composeRule.onNodeWithTag("pin_recovery_submit_button").performClick()
        composeRule.waitForIdle()
        assertEquals(2, invocationCount.get())
        composeRule.runOnUiThread {
            pendingCallback?.invoke(Result.success(Unit))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pin_recovery_submit_button").assertDoesNotExist()
    }
}
