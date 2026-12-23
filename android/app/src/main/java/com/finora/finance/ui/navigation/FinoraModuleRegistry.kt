package com.finora.finance.ui.navigation

/**
 * Single canonical registry of the 23 FINORA modules (M01-M23).
 *
 * Sources of truth: README.md "Daftar 23 Modul Inti" and FINANCIAL_RULES.md.
 * - [route] is non-null only when the module is a navigable Compose destination.
 * - Android platform modules (widget / notification actions) are represented by
 *   their real integration mechanism instead of an artificial screen route.
 */
data class FinoraModule(
    val id: String,
    val name: String,
    val description: String,
    val route: String?,
    val mechanism: Mechanism
) {
    enum class Mechanism {
        /** Navigable Jetpack Compose destination. */
        COMPOSE_SCREEN,

        /** Jetpack Glance AppWidget (home screen). */
        APP_WIDGET,

        /** Broadcast receiver handling notification actions. */
        NOTIFICATION_ACTION_RECEIVER
    }
}

object FinoraModuleRegistry {
    val modules: List<FinoraModule> = listOf(
        FinoraModule("M01", "Dashboard", "Ringkasan finansial utama", FinoraRoutes.HOME, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M02", "Transactions", "Riwayat, pencatatan, refund & hapus transaksi", FinoraRoutes.TRANSACTIONS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M03", "Accounts & Wallets", "Kelola akun, dompet & saldo", FinoraRoutes.ACCOUNTS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M04", "Categories", "Klasifikasi pemasukan & pengeluaran", FinoraRoutes.CATEGORIES, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M05", "Budgets", "Batasan pengeluaran per periode", FinoraRoutes.BUDGET, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M06", "Savings Goals", "Target tabungan & kontribusi", FinoraRoutes.SAVINGS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M07", "Debt & Receivables", "Utang, piutang, cicilan & bunga", FinoraRoutes.DEBTS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M08", "Analytics", "Tren, kategori & rasio keuangan", FinoraRoutes.ANALYTICS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M09", "Reports", "Laporan periode & ekspor PDF/CSV", FinoraRoutes.REPORTS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M10", "Import/Export", "Impor CSV/XLSX dengan pratinjau & ekspor", FinoraRoutes.IMPORT_EXPORT, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M11", "Backup/Restore", "Cadangan terenkripsi & pemulihan tervalidasi", FinoraRoutes.BACKUP_RESTORE, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M12", "Security/Privacy", "Privasi nominal, tangkapan layar & keamanan (PIN ditangguhkan)", FinoraRoutes.SETTINGS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M13", "Notifications", "Pengingat, jadwal berulang & izin notifikasi", FinoraRoutes.NOTIFICATIONS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M14", "Global Search", "Pencarian lintas seluruh modul", FinoraRoutes.SEARCH, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M15", "Settings", "Preferensi aplikasi & konfigurasi", FinoraRoutes.SETTINGS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M16", "Subscription & Bill Manager", "Langganan, tagihan & riwayat tarif", FinoraRoutes.SUBSCRIPTIONS, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M17", "Financial Calendar", "Agenda keuangan bulanan & harian", FinoraRoutes.CALENDAR, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M18", "Emergency Fund Planner", "Target dana darurat & progres", FinoraRoutes.EMERGENCY_FUND, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M19", "Cash Flow Forecast", "Proyeksi arus kas 7-90 hari", FinoraRoutes.CASH_FLOW, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M20", "Net Worth History", "Riwayat aset, liabilitas & kekayaan bersih", FinoraRoutes.NET_WORTH, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M21", "Debt Payoff Planner", "Simulasi strategi pelunasan utang", FinoraRoutes.DEBT_PAYOFF, FinoraModule.Mechanism.COMPOSE_SCREEN),
        FinoraModule("M22", "Home Screen Widget", "5 widget Glance (A-E) di layar utama", null, FinoraModule.Mechanism.APP_WIDGET),
        FinoraModule("M23", "Notification Actions", "Aksi Tandai Lunas / Tunda / Catat Pembayaran", null, FinoraModule.Mechanism.NOTIFICATION_ACTION_RECEIVER)
    )

    fun byId(id: String): FinoraModule? = modules.firstOrNull { it.id == id }

    fun navigableModules(): List<FinoraModule> = modules.filter { it.route != null }

    /** What tapping a module card in the hub must do. Never a fake screen for M22/M23. */
    sealed interface HubTarget {
        data class Navigate(val route: String) : HubTarget
        data class Explain(val title: String, val message: String) : HubTarget
    }

    fun hubTarget(module: FinoraModule): HubTarget = when (module.mechanism) {
        FinoraModule.Mechanism.COMPOSE_SCREEN -> HubTarget.Navigate(
            requireNotNull(module.route) { "Modul ${module.id} layar Compose tanpa route" }
        )
        FinoraModule.Mechanism.APP_WIDGET -> HubTarget.Explain(
            title = "M22 · Home Screen Widget",
            message = "Widget FINORA adalah komponen layar utama Android (Jetpack Glance), bukan layar di dalam aplikasi. " +
                "Tambahkan atau kelola Widget A–E (Saldo, Anggaran, Aksi Cepat, Tagihan, Ringkasan) dari launcher: tahan layar utama → Widget → FINORA. " +
                "Nominal pada widget mengikuti pengaturan privasi aktif (sembunyikan nominal) dan penyamaran aman bila pengaturan tidak tersedia."
        )
        FinoraModule.Mechanism.NOTIFICATION_ACTION_RECEIVER -> HubTarget.Explain(
            title = "M23 · Notification Actions",
            message = "Aksi notifikasi dipanggil dari notifikasi tagihan FINORA, bukan dari layar aplikasi. " +
                "Tandai Lunas langsung menjalankan operasi pelunasan tagihan; Tunda 24 Jam langsung menjalankan operasi penundaan; " +
                "Catat Pembayaran membuka alur pencatatan transaksi di aplikasi; Lihat Detail membuka tujuan navigasi terkait. " +
                "Aksi bersifat idempoten dan menjaga integritas buku besar/repository."
        )
    }
}
