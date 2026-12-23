package com.finora.finance.ui.navigation

/**
 * Canonical native Navigation Compose routes covering all 23 FINORA modules (M01–M23).
 * Bottom bar retains 5 primary destinations + Quick Add (`transactions`) while secondary modules
 * remain reachable via Dashboard shortcuts, Hub ("modules"), Reports/Analytics, and Settings.
 */
object FinoraRoutes {
    const val HOME = "home"                         // M01 Dashboard
    const val TRANSACTIONS = "transactions"         // M02 Transactions
    const val ACCOUNTS = "accounts"                 // M03 Accounts & Wallets
    const val CATEGORIES = "categories"             // M04 Categories
    const val BUDGET = "budget"                     // M05 Budgets
    const val SAVINGS = "savings"                   // M06 Savings Goals
    const val DEBTS = "debts"                       // M07 Debt & Receivables
    const val ANALYTICS = "analytics"               // M08 Analytics & Insights
    const val REPORTS = "reports"                   // M09 Reports
    const val IMPORT_EXPORT = "import_export"       // M10 Import/Export
    const val BACKUP_RESTORE = "backup_restore"     // M11 Backup/Restore
    const val NOTIFICATIONS = "notifications"       // M13 Notifications & Reminders + M23 Actions
    const val SEARCH = "search"                     // M14 Global Search
    const val SETTINGS = "settings"                 // M12 Security/Privacy + M15 Settings
    const val SUBSCRIPTIONS = "subscriptions"       // M16 Subscription & Bill Manager
    const val CALENDAR = "calendar"                 // M17 Financial Calendar
    const val EMERGENCY_FUND = "emergency_fund"     // M18 Emergency Fund
    const val CASH_FLOW = "cash_flow"               // M19 Cash Flow Forecast
    const val NET_WORTH = "net_worth"               // M20 Net Worth History
    const val DEBT_PAYOFF = "debt_payoff"           // M21 Debt Payoff Planner
    const val MODULES = "modules"                   // 23-Module Hub + M22 Widget Center

    val TOP_LEVEL_BOTTOM_TABS = setOf(HOME, TRANSACTIONS, BUDGET, REPORTS, SETTINGS)

    val ALL_ROUTES = setOf(
        HOME,
        TRANSACTIONS,
        ACCOUNTS,
        CATEGORIES,
        BUDGET,
        SAVINGS,
        DEBTS,
        ANALYTICS,
        REPORTS,
        IMPORT_EXPORT,
        BACKUP_RESTORE,
        NOTIFICATIONS,
        SEARCH,
        SETTINGS,
        SUBSCRIPTIONS,
        CALENDAR,
        EMERGENCY_FUND,
        CASH_FLOW,
        NET_WORTH,
        DEBT_PAYOFF,
        MODULES
    )

    fun isValidRoute(route: String?): Boolean = route != null && route in ALL_ROUTES
}
