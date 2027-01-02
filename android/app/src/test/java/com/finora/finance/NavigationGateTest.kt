package com.finora.finance

import com.finora.finance.domain.engine.NavigationGate
import com.finora.finance.domain.engine.NavigationGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationGateTest {

    @Test
    fun noPendingRouteIsAlwaysIdle() {
        for (settings in listOf(true, false)) for (graph in listOf(true, false)) {
            assertEquals(Decision.IDLE, NavigationGate.decide(settings, null, graph))
        }
    }

    @Test
    fun graphNotAttachedNeverNavigates() {
        // The recreate() crash: settings already available, graph not yet attached.
        assertEquals(Decision.WAIT_GRAPH, NavigationGate.decide(true, "transactions", false))
    }

    @Test
    fun settingsUnavailableWaitsEvenWhenGraphReady() {
        assertEquals(Decision.WAIT_SETTINGS, NavigationGate.decide(false, "transactions", true))
        assertEquals(Decision.WAIT_SETTINGS, NavigationGate.decide(false, "transactions", false))
    }

    @Test
    fun readyAndAvailableNavigates() {
        assertEquals(Decision.NAVIGATE, NavigationGate.decide(true, "subscriptions", true))
    }

    /** Models FinoraRoot's effect: pending target retained while waiting, consumed exactly once after success. */
    @Test
    fun pendingTargetIsRetainedUntilGraphReadyAndConsumedExactlyOnce() {
        var pending: String? = "transactions"
        var navigations = 0
        var consumed = 0
        fun effect(settings: Boolean, graph: Boolean) {
            if (NavigationGate.decide(settings, pending, graph) == Decision.NAVIGATE) {
                navigations++
                pending = null
                consumed++
            }
        }
        // First composition of a recreated activity: settings available, graph missing.
        effect(settings = true, graph = false)
        assertEquals("transactions", pending)
        assertEquals(0, navigations)
        // Re-run for unrelated key changes before the graph is attached: still retained.
        effect(settings = true, graph = false)
        assertEquals("transactions", pending)
        // Graph attached.
        effect(settings = true, graph = true)
        assertEquals(null, pending)
        assertEquals(1, navigations)
        // Later re-runs must not navigate again.
        effect(settings = true, graph = true)
        effect(settings = true, graph = true)
        assertEquals(1, navigations)
        assertEquals(1, consumed)
    }

    @Test
    fun settingsBecomingAvailableAfterGraphStillNavigatesOnce() {
        var pending: String? = "subscriptions"
        var navigations = 0
        fun effect(settings: Boolean, graph: Boolean) {
            if (NavigationGate.decide(settings, pending, graph) == Decision.NAVIGATE) { navigations++; pending = null }
        }
        effect(false, true)
        assertEquals("subscriptions", pending)
        effect(true, true)
        effect(true, true)
        assertEquals(1, navigations)
        assertEquals(null, pending)
    }
}
