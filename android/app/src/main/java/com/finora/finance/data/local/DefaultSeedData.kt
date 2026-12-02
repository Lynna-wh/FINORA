package com.finora.finance.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.domain.model.ThemeMode

/**
 * Canonical offline-first Indonesian default configuration and transaction categories.
 * Seeding always uses IGNORE semantics so user-customized settings and categories are never overwritten.
 */
object DefaultSeedData {

    fun defaultSettings(): AppSettingsEntity = AppSettingsEntity(
        id = "singleton",
        hasCompletedOnboarding = false,
        themeMode = ThemeMode.DARK,
        dateFormat = "DD MMM YYYY",
        firstDayOfWeek = 1,
        defaultAccountId = null,
        hideAmounts = false,
        pinEnabled = false,
        biometricEnabled = false,
        autoLockTimeoutSec = 60,
        screenshotPrivacyEnabled = true,
        notificationsEnabled = true,
        scheduledBackupEnabled = false,
        scheduledBackupTreeUri = null,
        demoDataActive = false,
        schemaVersion = 3
    )

    fun defaultEmergencyFundConfig(nowMillis: Long = System.currentTimeMillis()): EmergencyFundConfigEntity =
        EmergencyFundConfigEntity(
            id = "singleton",
            targetMonths = 6,
            linkedGoalId = null,
            essentialCategoryIdsCsv = "cat-exp-food,cat-exp-transport,cat-exp-bills,cat-exp-health",
            monthlyTargetContribution = null,
            updatedAt = nowMillis
        )

    fun defaultCategories(nowMillis: Long = System.currentTimeMillis()): List<CategoryEntity> = listOf(
        CategoryEntity("cat-exp-food", "Makanan & Minuman", CategoryKind.EXPENSE, null, "Utensils", "#F59E0B", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-transport", "Transportasi", CategoryKind.EXPENSE, null, "Car", "#38BDF8", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-bills", "Tagihan & Utilitas", CategoryKind.EXPENSE, null, "Receipt", "#F43F5E", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-health", "Kesehatan", CategoryKind.EXPENSE, null, "HeartPulse", "#10B981", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-shopping", "Belanja", CategoryKind.EXPENSE, null, "ShoppingBag", "#EC4899", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-lifestyle", "Hiburan & Gaya Hidup", CategoryKind.EXPENSE, null, "Sparkles", "#8B5CF6", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-education", "Pendidikan", CategoryKind.EXPENSE, null, "GraduationCap", "#6366F1", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-family", "Keluarga & Sosial", CategoryKind.EXPENSE, null, "Users", "#14B8A6", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-exp-other", "Pengeluaran Lainnya", CategoryKind.EXPENSE, null, "MoreHorizontal", "#64748B", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-inc-salary", "Gaji & Pendapatan", CategoryKind.INCOME, null, "Briefcase", "#10B981", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-inc-business", "Usaha & Freelance", CategoryKind.INCOME, null, "Store", "#06B6D4", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-inc-investment", "Investasi & Dividen", CategoryKind.INCOME, null, "TrendingUp", "#7C5CFF", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-inc-gift", "Bonus & Hadiah", CategoryKind.INCOME, null, "Gift", "#F59E0B", isDefault = true, isArchived = false, createdAt = nowMillis),
        CategoryEntity("cat-inc-other", "Pemasukan Lainnya", CategoryKind.INCOME, null, "PlusCircle", "#64748B", isDefault = true, isArchived = false, createdAt = nowMillis)
    )

    fun seedIntoSupportDb(db: SupportSQLiteDatabase, nowMillis: Long = System.currentTimeMillis()) {
        val settings = defaultSettings()
        db.execSQL(
            """
            INSERT OR IGNORE INTO `app_settings` (
                `id`, `hasCompletedOnboarding`, `themeMode`, `dateFormat`, `firstDayOfWeek`,
                `defaultAccountId`, `hideAmounts`, `pinEnabled`, `biometricEnabled`,
                `autoLockTimeoutSec`, `screenshotPrivacyEnabled`, `notificationsEnabled`,
                `scheduledBackupEnabled`, `scheduledBackupTreeUri`, `demoDataActive`, `schemaVersion`
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any?>(
                settings.id,
                if (settings.hasCompletedOnboarding) 1 else 0,
                settings.themeMode.name,
                settings.dateFormat,
                settings.firstDayOfWeek,
                settings.defaultAccountId,
                if (settings.hideAmounts) 1 else 0,
                if (settings.pinEnabled) 1 else 0,
                if (settings.biometricEnabled) 1 else 0,
                settings.autoLockTimeoutSec,
                if (settings.screenshotPrivacyEnabled) 1 else 0,
                if (settings.notificationsEnabled) 1 else 0,
                if (settings.scheduledBackupEnabled) 1 else 0,
                settings.scheduledBackupTreeUri,
                if (settings.demoDataActive) 1 else 0,
                settings.schemaVersion
            )
        )

        val ef = defaultEmergencyFundConfig(nowMillis)
        db.execSQL(
            """
            INSERT OR IGNORE INTO `emergency_fund_config` (
                `id`, `targetMonths`, `linkedGoalId`, `essentialCategoryIdsCsv`,
                `monthlyTargetContribution`, `updatedAt`
            ) VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any?>(
                ef.id,
                ef.targetMonths,
                ef.linkedGoalId,
                ef.essentialCategoryIdsCsv,
                ef.monthlyTargetContribution,
                ef.updatedAt
            )
        )

        for (cat in defaultCategories(nowMillis)) {
            db.execSQL(
                """
                INSERT OR IGNORE INTO `categories` (
                    `id`, `name`, `kind`, `parentId`, `icon`, `colorHex`,
                    `isDefault`, `isArchived`, `createdAt`
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    cat.id,
                    cat.name,
                    cat.kind.name,
                    cat.parentId,
                    cat.icon,
                    cat.colorHex,
                    if (cat.isDefault) 1 else 0,
                    if (cat.isArchived) 1 else 0,
                    cat.createdAt
                )
            )
        }
    }
}
