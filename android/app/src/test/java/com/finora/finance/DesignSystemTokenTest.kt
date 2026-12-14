package com.finora.finance

import androidx.compose.ui.graphics.Color
import com.finora.finance.core.designsystem.FinoraShapes
import com.finora.finance.core.designsystem.FinoraSpacing
import com.finora.finance.core.designsystem.FinoraTokens
import com.finora.finance.core.designsystem.FinoraTypography
import com.finora.finance.core.designsystem.semanticColorsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class DesignSystemTokenTest {

    @Test
    fun verifyConfirmedBrandHexAnchorsArePreserved() {
        assertEquals(Color(0xFF111A19), FinoraTokens.NoirDeVigne)
        assertEquals(Color(0xFF284139), FinoraTokens.EmeraldGreen)
        assertEquals(Color(0xFF809076), FinoraTokens.Wasabi)
    }

    @Test
    fun verifySpacingFollows4dpRhythmAndShapesExist() {
        assertEquals(4f, FinoraSpacing.xs.value, 0.001f)
        assertEquals(8f, FinoraSpacing.sm.value, 0.001f)
        assertEquals(12f, FinoraSpacing.md.value, 0.001f)
        assertEquals(16f, FinoraSpacing.lg.value, 0.001f)
        assertEquals(20f, FinoraSpacing.xl.value, 0.001f)
        assertEquals(24f, FinoraSpacing.xxl.value, 0.001f)
        assertEquals(32f, FinoraSpacing.section.value, 0.001f)
        assertNotNull(FinoraShapes.medium)
        assertEquals("tnum", FinoraTypography.displaySmall.fontFeatureSettings)
    }

    @Test
    fun verifyDarkAndLightSemanticContrastMeetsWcagAa() {
        listOf(true, false).forEach { dark ->
            val c = semanticColorsFor(dark)
            assertTrue("onBackground/background contrast (dark=$dark)", contrastRatio(c.onBackground, c.background) >= 4.5)
            assertTrue("onSurface/surface contrast (dark=$dark)", contrastRatio(c.onSurface, c.surface) >= 4.5)
            assertTrue("onSurfaceVariant/surface contrast (dark=$dark)", contrastRatio(c.onSurfaceVariant, c.surface) >= 4.5)
            assertTrue("onPrimary/primary contrast (dark=$dark)", contrastRatio(c.onPrimary, c.primary) >= 4.5)
            assertTrue("secondary/surface contrast (dark=$dark)", contrastRatio(c.secondary, c.surface) >= 3.0)
            assertTrue("income/surface contrast (dark=$dark)", contrastRatio(c.income, c.surface) >= 3.0)
            assertTrue("expense/surface contrast (dark=$dark)", contrastRatio(c.expense, c.surface) >= 3.0)
        }
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(c: Color): Double {
        fun linear(channel: Float): Double {
            val d = channel.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }
}
