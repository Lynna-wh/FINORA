package com.finora.finance.domain.engine

/**
 * Pure decision for the one-shot "pending navigation target" (notification / widget deep link).
 *
 * A pending target may only be acted on once (1) the startup security phase allows it and (2) the NavHost has
 * attached its graph. During Activity recreation the first composition can run the navigation effect before the
 * Scaffold has subcomposed the NavHost; touching `NavController.graph` then throws
 * "You must call setGraph() before calling getGraph()". In that case the target must be RETAINED, not consumed,
 * and navigation retried when readiness changes (no delays or sleeps).
 */
object NavigationGate {
    enum class Decision { IDLE, WAIT_SETTINGS, WAIT_GRAPH, NAVIGATE }

    fun decide(settingsAvailable: Boolean, pendingRoute: String?, graphReady: Boolean): Decision = when {
        pendingRoute == null -> Decision.IDLE
        !settingsAvailable -> Decision.WAIT_SETTINGS
        !graphReady -> Decision.WAIT_GRAPH
        else -> Decision.NAVIGATE
    }
}
