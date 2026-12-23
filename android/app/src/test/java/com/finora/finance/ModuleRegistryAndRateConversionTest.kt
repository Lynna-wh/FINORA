package com.finora.finance

import com.finora.finance.domain.engine.InterestRateParser
import com.finora.finance.ui.navigation.FinoraModule
import com.finora.finance.ui.navigation.FinoraModuleRegistry
import com.finora.finance.ui.navigation.FinoraRoutes
import org.junit.Assert.*
import org.junit.Test

/**
 * Canonical M01-M23 module registry and exact APR basis-point conversion tests.
 */
class ModuleRegistryAndRateConversionTest {

    // Canonical names from README.md "Daftar 23 Modul Inti" (authoritative project documentation).
    private val canonicalNames = mapOf(
        "M01" to "Dashboard",
        "M02" to "Transactions",
        "M03" to "Accounts & Wallets",
        "M04" to "Categories",
        "M05" to "Budgets",
        "M06" to "Savings Goals",
        "M07" to "Debt & Receivables",
        "M08" to "Analytics",
        "M09" to "Reports",
        "M10" to "Import/Export",
        "M11" to "Backup/Restore",
        "M12" to "Security/Privacy",
        "M13" to "Notifications",
        "M14" to "Global Search",
        "M15" to "Settings",
        "M16" to "Subscription & Bill Manager",
        "M17" to "Financial Calendar",
        "M18" to "Emergency Fund Planner",
        "M19" to "Cash Flow Forecast",
        "M20" to "Net Worth History",
        "M21" to "Debt Payoff Planner",
        "M22" to "Home Screen Widget",
        "M23" to "Notification Actions"
    )

    @Test
    fun registryHasExactly23UniqueCanonicalModulesWithoutGaps() {
        val modules = FinoraModuleRegistry.modules
        assertEquals(23, modules.size)
        assertEquals(23, modules.map { it.id }.toSet().size)
        val expectedIds = (1..23).map { "M%02d".format(it) }
        assertEquals(expectedIds, modules.map { it.id })
    }

    @Test
    fun registryNamesMatchAuthoritativeDocumentation() {
        assertEquals(23, canonicalNames.size)
        canonicalNames.forEach { (id, name) ->
            val module = FinoraModuleRegistry.byId(id)
            assertNotNull("Modul $id tidak terdaftar", module)
            assertEquals("Nama kanonik $id salah", name, module!!.name)
        }
    }

    @Test
    fun everyNavigableModuleRouteIsRegisteredInFinoraRoutes() {
        for (module in FinoraModuleRegistry.navigableModules()) {
            assertNotNull("Modul ${module.id} tidak punya route", module.route)
            assertTrue(
                "Route ${module.route} untuk ${module.id} tidak terdaftar di FinoraRoutes.ALL_ROUTES",
                FinoraRoutes.isValidRoute(module.route)
            )
        }
    }

    @Test
    fun widgetAndNotificationModulesUseRealAndroidMechanisms() {
        val m22 = FinoraModuleRegistry.byId("M22")!!
        val m23 = FinoraModuleRegistry.byId("M23")!!
        assertEquals(FinoraModule.Mechanism.APP_WIDGET, m22.mechanism)
        assertNull("M22 widget bukan layar Compose biasa", m22.route)
        assertEquals(FinoraModule.Mechanism.NOTIFICATION_ACTION_RECEIVER, m23.mechanism)
        assertNull("M23 aksi notifikasi bukan layar Compose biasa", m23.route)
        // Modules Hub must never be registered as M23.
        assertNotEquals(FINORA_MODULES_HUB_ROUTE, m23.route)
    }

    @Test
    fun securityPrivacyAndSettingsAreDistinctModules() {
        assertEquals(FinoraRoutes.SETTINGS, FinoraModuleRegistry.byId("M12")!!.route)
        assertEquals(FinoraRoutes.SETTINGS, FinoraModuleRegistry.byId("M15")!!.route)
        assertEquals(FinoraRoutes.SEARCH, FinoraModuleRegistry.byId("M14")!!.route)
        assertEquals(FinoraRoutes.NOTIFICATIONS, FinoraModuleRegistry.byId("M13")!!.route)
        assertEquals(FinoraRoutes.SUBSCRIPTIONS, FinoraModuleRegistry.byId("M16")!!.route)
    }

    @Test
    fun aprIntegerPercentConvertsExactly() {
        assertEquals(1200L, validBps("12"))
        assertEquals(0L, validBps("0"))
        assertEquals(10000L, validBps("100"))
    }

    @Test
    fun aprOneDecimalConvertsExactly() {
        assertEquals(1250L, validBps("12.5"))
        assertEquals(1250L, validBps("12,5"))
        assertEquals(105L, validBps("1,05"))
    }

    @Test
    fun aprTwoDecimalsConvertsExactly() {
        assertEquals(1225L, validBps("12.25"))
        assertEquals(1225L, validBps("12,25"))
        assertEquals(1L, validBps("0,01"))
    }

    @Test
    fun aprCommaAndPeriodSeparatorsAgree() {
        for (raw in listOf("7", "7.5", "7,5", "19.99", "19,99")) {
            val withComma = raw.replace('.', ',')
            val withPeriod = raw.replace(',', '.')
            assertEquals(validBps(withComma), validBps(withPeriod))
        }
    }

    @Test
    fun aprInvalidInputsAreRejected() {
        for (raw in listOf("", "  ", "abc", "12%", "-5", "1.2.3", ".5", "5.", "1e3", "12,5,5")) {
            assertTrue("Input '$raw' seharusnya ditolak", InterestRateParser.parsePercentToBps(raw) is InterestRateParser.Result.Invalid)
        }
    }

    @Test
    fun aprExcessivePrecisionIsRejected() {
        assertTrue(InterestRateParser.parsePercentToBps("12.345") is InterestRateParser.Result.Invalid)
        assertTrue(InterestRateParser.parsePercentToBps("0,001") is InterestRateParser.Result.Invalid)
    }

    @Test
    fun aprOutOfRangeIsRejected() {
        assertTrue(InterestRateParser.parsePercentToBps("100.01") is InterestRateParser.Result.Invalid)
        assertTrue(InterestRateParser.parsePercentToBps("101") is InterestRateParser.Result.Invalid)
        assertTrue(InterestRateParser.parsePercentToBps("999999") is InterestRateParser.Result.Invalid)
        assertTrue(InterestRateParser.parsePercentToBps("-0.01") is InterestRateParser.Result.Invalid)
    }

    @Test
    fun aprFormatRoundTripsForDisplay() {
        assertEquals("12%", InterestRateParser.formatBpsAsPercent(1200L))
        assertEquals("12,5%", InterestRateParser.formatBpsAsPercent(1250L))
        assertEquals("12,25%", InterestRateParser.formatBpsAsPercent(1225L))
        assertEquals("0%", InterestRateParser.formatBpsAsPercent(0L))
        assertEquals("100%", InterestRateParser.formatBpsAsPercent(10000L))
    }

    @Test
    fun hubTargetNeverFallsBackToNotificationsForWidgetOrNotificationActions() {
        val m22Target = FinoraModuleRegistry.hubTarget(FinoraModuleRegistry.byId("M22")!!)
        val m23Target = FinoraModuleRegistry.hubTarget(FinoraModuleRegistry.byId("M23")!!)
        assertTrue(m22Target is FinoraModuleRegistry.HubTarget.Explain)
        assertTrue(m23Target is FinoraModuleRegistry.HubTarget.Explain)
        val notificationRoute = FinoraRoutes.NOTIFICATIONS
        assertNotEquals(
            FinoraModuleRegistry.HubTarget.Navigate(notificationRoute),
            m22Target
        )
        assertNotEquals(
            FinoraModuleRegistry.HubTarget.Navigate(notificationRoute),
            m23Target
        )
        assertTrue((m22Target as FinoraModuleRegistry.HubTarget.Explain).message.contains("Widget"))
        assertTrue((m23Target as FinoraModuleRegistry.HubTarget.Explain).message.contains("notifikasi"))
    }

    @Test
    fun hubTargetNavigatesEveryComposeModuleToItsRegisteredRoute() {
        for (module in FinoraModuleRegistry.modules.filter { it.mechanism == FinoraModule.Mechanism.COMPOSE_SCREEN }) {
            val target = FinoraModuleRegistry.hubTarget(module)
            assertTrue("${module.id} harus navigasi, bukan explain", target is FinoraModuleRegistry.HubTarget.Navigate)
            assertEquals(module.route, (target as FinoraModuleRegistry.HubTarget.Navigate).route)
        }
    }

    private fun validBps(raw: String): Long {
        val result = InterestRateParser.parsePercentToBps(raw)
        assertTrue("Input '$raw' seharusnya valid, hasil: $result", result is InterestRateParser.Result.Valid)
        return (result as InterestRateParser.Result.Valid).bps
    }

    private companion object {
        const val FINORA_MODULES_HUB_ROUTE = "modules"
    }
}
