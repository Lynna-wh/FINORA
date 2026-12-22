package com.finora.finance.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.finoraPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "finora_prefs")

data class FinoraOperationalPrefs(
    val lastBackupAtMillis: Long? = null,
    val lastBackupStatus: String? = null,
    val lastImportAtMillis: Long? = null,
    val preferredReportRange: String = "MONTH"
)

/**
 * Lightweight DataStore store for non-financial operational metadata.
 * Authoritative financial and privacy settings remain in Room (AppSettingsEntity).
 */
class FinoraPreferencesStore(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.finoraPrefsDataStore)

    val operationalPrefs: Flow<FinoraOperationalPrefs> = dataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { prefs ->
            FinoraOperationalPrefs(
                lastBackupAtMillis = prefs[KEY_LAST_BACKUP_AT],
                lastBackupStatus = prefs[KEY_LAST_BACKUP_STATUS],
                lastImportAtMillis = prefs[KEY_LAST_IMPORT_AT],
                preferredReportRange = prefs[KEY_PREFERRED_REPORT_RANGE] ?: "MONTH"
            )
        }

    suspend fun recordBackupOutcome(timestampMillis: Long, status: String) {
        dataStore.edit { prefs ->
            prefs[KEY_LAST_BACKUP_AT] = timestampMillis
            prefs[KEY_LAST_BACKUP_STATUS] = status
        }
    }

    suspend fun recordImportCompleted(timestampMillis: Long) {
        dataStore.edit { prefs ->
            prefs[KEY_LAST_IMPORT_AT] = timestampMillis
        }
    }

    suspend fun setPreferredReportRange(range: String) {
        dataStore.edit { prefs ->
            prefs[KEY_PREFERRED_REPORT_RANGE] = range
        }
    }

    companion object {
        private val KEY_LAST_BACKUP_AT = longPreferencesKey("last_backup_at")
        private val KEY_LAST_BACKUP_STATUS = stringPreferencesKey("last_backup_status")
        private val KEY_LAST_IMPORT_AT = longPreferencesKey("last_import_at")
        private val KEY_PREFERRED_REPORT_RANGE = stringPreferencesKey("preferred_report_range")
    }
}
