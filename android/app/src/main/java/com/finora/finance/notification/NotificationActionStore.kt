package com.finora.finance.notification

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.security.MessageDigest

object NotificationActionIdempotency {
    fun buildCanonicalToken(
        action: String,
        targetKind: String,
        targetId: String,
        notificationId: Int
    ): String = listOf(
        action.trim(),
        targetKind.trim().ifEmpty { "SUBSCRIPTION" },
        targetId.trim(),
        notificationId.toString()
    ).joinToString("|")

    fun hashKey(key: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
}

@Serializable
enum class StoredNotificationStatus {
    PENDING,
    COMPLETED
}

@Serializable
data class StoredNotificationAction(
    val token: String,
    val action: String,
    val navTarget: String,
    val targetKind: String,
    val targetId: String,
    val notificationId: Int,
    val status: StoredNotificationStatus = StoredNotificationStatus.PENDING,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Serializable
data class StoredRecordPaymentContext(
    val token: String,
    val action: String,
    val targetKind: String,
    val targetId: String,
    val notificationId: Int,
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Serializable
data class NotificationActionStoreSnapshot(
    val actions: List<StoredNotificationAction> = emptyList(),
    val activeRecordPaymentContext: StoredRecordPaymentContext? = null
)

class NotificationPersistenceException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

data class NotificationStoreError(
    val code: String,
    val message: String,
    val hasCorruptedPayload: Boolean = false,
    val recoveredActionCount: Int = 0,
    val occurredAtMillis: Long = System.currentTimeMillis()
)

data class NotificationStoreRecoverySummary(
    val recoveredActionCount: Int,
    val recoveredContext: Boolean,
    val hadCorruptedPayload: Boolean
)

interface NotificationSnapshotStorage {
    fun readSnapshotRaw(): String?
    fun writeSnapshotRaw(raw: String): Boolean
    fun readCorruptedRaw(): String?
    fun writeCorruptedRaw(raw: String?): Boolean
    fun clearAll(): Boolean
}

internal interface NotificationPreferencesEditor {
    fun putString(key: String, value: String): NotificationPreferencesEditor
    fun remove(key: String): NotificationPreferencesEditor
    fun clear(): NotificationPreferencesEditor
    fun commit(): Boolean
}

internal interface NotificationPreferencesBackend {
    fun getString(key: String, defaultValue: String?): String?
    fun edit(): NotificationPreferencesEditor
}

private class AndroidNotificationPreferencesBackend(
    private val prefs: SharedPreferences
) : NotificationPreferencesBackend {
    override fun getString(key: String, defaultValue: String?): String? =
        prefs.getString(key, defaultValue)

    override fun edit(): NotificationPreferencesEditor =
        AndroidNotificationPreferencesEditor(prefs.edit())

    private class AndroidNotificationPreferencesEditor(
        private val editor: SharedPreferences.Editor
    ) : NotificationPreferencesEditor {
        override fun putString(key: String, value: String): NotificationPreferencesEditor {
            editor.putString(key, value)
            return this
        }

        override fun remove(key: String): NotificationPreferencesEditor {
            editor.remove(key)
            return this
        }

        override fun clear(): NotificationPreferencesEditor {
            editor.clear()
            return this
        }

        override fun commit(): Boolean = editor.commit()
    }
}

class SharedPreferencesNotificationStorage internal constructor(
    private val backend: NotificationPreferencesBackend
) : NotificationSnapshotStorage {
    constructor(context: Context) : this(
        AndroidNotificationPreferencesBackend(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        )
    )

    private val storageLock = Any()
    private var lastCommittedSnapshotRaw: String? = backend.getString(KEY_SNAPSHOT, null)
    private var lastCommittedCorruptedRaw: String? = backend.getString(KEY_CORRUPTED_SNAPSHOT, null)
    private var inMemoryDirty: Boolean = false

    override fun readSnapshotRaw(): String? = synchronized(storageLock) {
        if (inMemoryDirty) lastCommittedSnapshotRaw else backend.getString(KEY_SNAPSHOT, null)
    }

    override fun writeSnapshotRaw(raw: String): Boolean = synchronized(storageLock) {
        commitFullStateLocked(
            nextSnapshotRaw = raw,
            nextCorruptedRaw = lastCommittedCorruptedRaw,
            useClear = false
        )
    }

    override fun readCorruptedRaw(): String? = synchronized(storageLock) {
        if (inMemoryDirty) lastCommittedCorruptedRaw else backend.getString(KEY_CORRUPTED_SNAPSHOT, null)
    }

    override fun writeCorruptedRaw(raw: String?): Boolean = synchronized(storageLock) {
        commitFullStateLocked(
            nextSnapshotRaw = lastCommittedSnapshotRaw,
            nextCorruptedRaw = raw,
            useClear = false
        )
    }

    override fun clearAll(): Boolean = synchronized(storageLock) {
        commitFullStateLocked(
            nextSnapshotRaw = null,
            nextCorruptedRaw = null,
            useClear = true
        )
    }

    private fun commitFullStateLocked(
        nextSnapshotRaw: String?,
        nextCorruptedRaw: String?,
        useClear: Boolean
    ): Boolean {
        val editor = backend.edit()
        if (useClear) {
            editor.clear()
        } else {
            if (nextSnapshotRaw != null) {
                editor.putString(KEY_SNAPSHOT, nextSnapshotRaw)
            } else {
                editor.remove(KEY_SNAPSHOT)
            }
            if (nextCorruptedRaw != null) {
                editor.putString(KEY_CORRUPTED_SNAPSHOT, nextCorruptedRaw)
            } else {
                editor.remove(KEY_CORRUPTED_SNAPSHOT)
            }
        }
        var committed = false
        try {
            committed = editor.commit()
            if (committed) {
                lastCommittedSnapshotRaw = nextSnapshotRaw
                lastCommittedCorruptedRaw = nextCorruptedRaw
                inMemoryDirty = false
            }
            return committed
        } finally {
            if (!committed) {
                // SharedPreferencesImpl mutates in-memory mMap before disk write; keep authoritative committed state.
                inMemoryDirty = true
            }
        }
    }

    companion object {
        internal const val PREFS_NAME = "finora_notification_actions"
        internal const val KEY_SNAPSHOT = "snapshot_v1"
        internal const val KEY_CORRUPTED_SNAPSHOT = "corrupted_snapshot_v1"
    }
}

/**
 * Durable local store backed by synchronous commits so deferred notification
 * actions, deduplication tokens, retry states, and record-payment contexts survive
 * Activity.recreate(), OS process death, and temporary Room DB unavailability.
 *
 * Explicitly checks commit() return values, preserves previous valid snapshots on
 * write failure, and safely quarantines/recovers valid entries from corrupted JSON.
 */
class NotificationActionStore internal constructor(
    initialStorage: NotificationSnapshotStorage
) {
    constructor(context: Context) : this(SharedPreferencesNotificationStorage(context.applicationContext))

    private var storage: NotificationSnapshotStorage = initialStorage
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _lastPersistenceError = MutableStateFlow<NotificationStoreError?>(null)
    val lastPersistenceError: StateFlow<NotificationStoreError?> = _lastPersistenceError.asStateFlow()

    internal fun setStorageForTest(nextStorage: NotificationSnapshotStorage) {
        synchronized(lock) {
            storage = nextStorage
            _lastPersistenceError.value = null
        }
    }

    private fun readSnapshotLocked(): Result<NotificationActionStoreSnapshot> {
        val raw = runCatching { storage.readSnapshotRaw() }.getOrElse { err ->
            val msg = err.message ?: "Gagal membaca penyimpanan antrean notifikasi."
            _lastPersistenceError.value = NotificationStoreError(
                code = "READ_FAILED",
                message = msg,
                hasCorruptedPayload = runCatching { storage.readCorruptedRaw() != null }.getOrDefault(false)
            )
            return Result.failure(NotificationPersistenceException(msg, err))
        }
        if (raw == null) {
            return Result.success(NotificationActionStoreSnapshot())
        }

        val decoded = runCatching {
            json.decodeFromString<NotificationActionStoreSnapshot>(raw)
        }
        if (decoded.isSuccess) {
            return decoded
        }

        // Preserve original corrupted payload before attempting any recovery or snapshot update.
        val backupSaved = runCatching { storage.writeCorruptedRaw(raw) }.getOrDefault(false)
        if (!backupSaved) {
            val msg = "Data antrean notifikasi rusak dan gagal mencadangkan payload asli."
            _lastPersistenceError.value = NotificationStoreError(
                code = "CORRUPTED_BACKUP_FAILED",
                message = msg,
                hasCorruptedPayload = true,
                recoveredActionCount = 0
            )
            return Result.failure(NotificationPersistenceException(msg, decoded.exceptionOrNull()))
        }

        val recovered = recoverValidSnapshotEntries(raw)
        val writeRes = writeSnapshotLocked(recovered)
        if (writeRes.isFailure) {
            val msg = "Data antrean notifikasi rusak; payload asli dicadangkan tetapi pemulihan gagal disimpan."
            _lastPersistenceError.value = NotificationStoreError(
                code = "CORRUPTED_RECOVERY_COMMIT_FAILED",
                message = msg,
                hasCorruptedPayload = true,
                recoveredActionCount = recovered.actions.size
            )
            return Result.failure(NotificationPersistenceException(msg, writeRes.exceptionOrNull()))
        }

        val persisted = writeRes.getOrThrow()
        _lastPersistenceError.value = NotificationStoreError(
            code = if (persisted.actions.isNotEmpty() || persisted.activeRecordPaymentContext != null) {
                "CORRUPTED_JSON_RECOVERED"
            } else {
                "CORRUPTED_JSON_QUARANTINED"
            },
            message = if (persisted.actions.isNotEmpty() || persisted.activeRecordPaymentContext != null) {
                "Antrean notifikasi rusak terdeteksi; ${persisted.actions.size} entri valid berhasil dipulihkan dan payload rusak dicadangkan."
            } else {
                "Antrean notifikasi rusak terdeteksi dan dicadangkan tanpa mengeksekusi entri tidak valid."
            },
            hasCorruptedPayload = true,
            recoveredActionCount = persisted.actions.size
        )
        return Result.success(persisted)
    }

    private fun writeSnapshotLocked(snapshot: NotificationActionStoreSnapshot): Result<NotificationActionStoreSnapshot> {
        val pending = snapshot.actions
            .filter { it.status == StoredNotificationStatus.PENDING }
            .sortedBy { it.createdAtMillis }
        val completed = snapshot.actions
            .filter { it.status == StoredNotificationStatus.COMPLETED }
            .sortedByDescending { it.updatedAtMillis }
            .take(MAX_COMPLETED_HISTORY)
        val bounded = snapshot.copy(actions = pending + completed)

        val encoded = runCatching { json.encodeToString(bounded) }.getOrElse { err ->
            val msg = err.message ?: "Gagal menyerialisasi antrean notifikasi."
            _lastPersistenceError.value = NotificationStoreError(
                code = "SERIALIZATION_FAILED",
                message = msg,
                hasCorruptedPayload = runCatching { storage.readCorruptedRaw() != null }.getOrDefault(false)
            )
            return Result.failure(NotificationPersistenceException(msg, err))
        }

        val committed = runCatching { storage.writeSnapshotRaw(encoded) }.getOrDefault(false)
        if (!committed) {
            val msg = "Gagal menyimpan antrean notifikasi ke penyimpanan lokal (commit=false)."
            _lastPersistenceError.value = NotificationStoreError(
                code = "COMMIT_FAILED",
                message = msg,
                hasCorruptedPayload = runCatching { storage.readCorruptedRaw() != null }.getOrDefault(false)
            )
            return Result.failure(NotificationPersistenceException(msg))
        }
        return Result.success(bounded)
    }

    private fun recoverValidSnapshotEntries(raw: String): NotificationActionStoreSnapshot {
        val candidates = mutableListOf<StoredNotificationAction>()
        var recoveredCtx: StoredRecordPaymentContext? = null

        val rootObj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        if (rootObj != null) {
            val actionsArray = rootObj["actions"] as? JsonArray
            if (actionsArray != null) {
                for (elem in actionsArray) {
                    val obj = elem as? JsonObject ?: continue
                    val parsed = decodeRecoveredAction(obj)
                    if (parsed != null) {
                        candidates += parsed
                    }
                }
            }
            val ctxElem = rootObj["activeRecordPaymentContext"]
            if (ctxElem != null && ctxElem !is JsonNull && ctxElem is JsonObject) {
                if (hasRequiredContextKeys(ctxElem)) {
                    val parsedCtx = runCatching {
                        json.decodeFromJsonElement<StoredRecordPaymentContext>(ctxElem)
                    }.getOrNull()
                    if (parsedCtx != null && isValidRecoveredContext(parsedCtx)) {
                        recoveredCtx = parsedCtx
                    }
                }
            }
        } else {
            for (objRaw in extractBalancedJsonObjects(raw)) {
                val obj = runCatching { json.parseToJsonElement(objRaw) as? JsonObject }.getOrNull() ?: continue
                val parsedAction = decodeRecoveredAction(obj)
                if (parsedAction != null) {
                    candidates += parsedAction
                } else if (recoveredCtx == null && hasRequiredContextKeys(obj)) {
                    val parsedCtx = runCatching {
                        json.decodeFromJsonElement<StoredRecordPaymentContext>(obj)
                    }.getOrNull()
                    if (parsedCtx != null && isValidRecoveredContext(parsedCtx)) {
                        recoveredCtx = parsedCtx
                    }
                }
            }
        }

        // Deduplicate by token; COMPLETED status always wins over PENDING to avoid duplicate mutation.
        val deduped = LinkedHashMap<String, StoredNotificationAction>()
        for (entry in candidates) {
            val existing = deduped[entry.token]
            if (existing == null ||
                (existing.status == StoredNotificationStatus.PENDING && entry.status == StoredNotificationStatus.COMPLETED)
            ) {
                deduped[entry.token] = entry
            }
        }
        return NotificationActionStoreSnapshot(
            actions = deduped.values.toList(),
            activeRecordPaymentContext = recoveredCtx
        )
    }

    private fun JsonObject.optNonBlankString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.optInt(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()

    private fun JsonObject.optLong(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

    private fun decodeRecoveredAction(obj: JsonObject): StoredNotificationAction? {
        if (!hasRequiredActionKeys(obj)) return null
        val token = obj.optNonBlankString("token") ?: return null
        val statusRaw = obj.optNonBlankString("status")

        if (statusRaw == StoredNotificationStatus.COMPLETED.name) {
            val fullDecoded = runCatching {
                json.decodeFromJsonElement<StoredNotificationAction>(obj)
            }.getOrNull()
            if (fullDecoded != null &&
                fullDecoded.token == token &&
                fullDecoded.status == StoredNotificationStatus.COMPLETED
            ) {
                return fullDecoded
            }
            val now = System.currentTimeMillis()
            // Preserve the exact completion marker without inventing target IDs, account IDs, or financial fields.
            return StoredNotificationAction(
                token = token,
                action = obj.optNonBlankString("action") ?: "COMPLETED",
                navTarget = obj.optNonBlankString("navTarget") ?: "",
                targetKind = obj.optNonBlankString("targetKind") ?: "",
                targetId = obj.optNonBlankString("targetId") ?: "",
                notificationId = obj.optInt("notificationId") ?: -1,
                status = StoredNotificationStatus.COMPLETED,
                attemptCount = (obj.optInt("attemptCount") ?: 0).coerceAtLeast(0),
                lastError = null,
                createdAtMillis = obj.optLong("createdAtMillis") ?: now,
                updatedAtMillis = obj.optLong("updatedAtMillis") ?: now
            )
        }

        val parsed = runCatching {
            json.decodeFromJsonElement<StoredNotificationAction>(obj)
        }.getOrNull() ?: return null
        return parsed.takeIf { isValidRecoveredAction(it) }
    }

    private fun hasRequiredActionKeys(obj: JsonObject): Boolean {
        val token = obj.optNonBlankString("token") ?: return false
        val status = obj.optNonBlankString("status")
        if (status == StoredNotificationStatus.COMPLETED.name) {
            return token.isNotBlank()
        }
        val action = obj.optNonBlankString("action") ?: return false
        val targetId = obj.optNonBlankString("targetId") ?: return false
        val targetKind = obj.optNonBlankString("targetKind") ?: return false
        val navTarget = obj.optNonBlankString("navTarget") ?: return false
        val notifId = obj.optInt("notificationId")
        return action.isNotBlank() &&
            targetId.isNotBlank() &&
            targetKind.isNotBlank() &&
            navTarget.isNotBlank() &&
            notifId != null
    }

    private fun hasRequiredContextKeys(obj: JsonObject): Boolean {
        val token = obj.optNonBlankString("token")
        val action = obj.optNonBlankString("action")
        val targetKind = obj.optNonBlankString("targetKind")
        val targetId = obj.optNonBlankString("targetId")
        val notifId = obj.optInt("notificationId")
        return !token.isNullOrBlank() &&
            action == NotificationActionReceiver.ACTION_RECORD_PAYMENT &&
            !targetKind.isNullOrBlank() &&
            !targetId.isNullOrBlank() &&
            notifId != null
    }

    private fun isValidRecoveredAction(action: StoredNotificationAction): Boolean {
        if (action.token.isBlank()) return false
        if (action.status == StoredNotificationStatus.COMPLETED) return true
        return action.action in NotificationActionReceiver.SUPPORTED_ACTIONS &&
            action.targetId.isNotBlank() &&
            action.targetKind.isNotBlank() &&
            action.navTarget.isNotBlank()
    }

    private fun isValidRecoveredContext(ctx: StoredRecordPaymentContext): Boolean =
        ctx.token.isNotBlank() &&
            ctx.action == NotificationActionReceiver.ACTION_RECORD_PAYMENT &&
            ctx.targetKind.isNotBlank() &&
            ctx.targetId.isNotBlank()

    private fun extractBalancedJsonObjects(raw: String): List<String> {
        val objects = mutableListOf<String>()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '{') {
                var depth = 0
                var inString = false
                var escaped = false
                var start = i
                var j = i
                while (j < raw.length) {
                    val ch = raw[j]
                    if (inString) {
                        if (escaped) {
                            escaped = false
                        } else if (ch == '\\') {
                            escaped = true
                        } else if (ch == '"') {
                            inString = false
                        }
                    } else {
                        when (ch) {
                            '"' -> inString = true
                            '{' -> {
                                if (depth == 0) start = j
                                depth++
                            }
                            '}' -> {
                                depth--
                                if (depth == 0) {
                                    val candidate = raw.substring(start, j + 1)
                                    // Prefer inner leaf objects (actions / context) rather than broken outer wrapper.
                                    if (!candidate.contains("\"actions\"")) {
                                        objects += candidate
                                    }
                                    i = j
                                    break
                                }
                            }
                        }
                    }
                    j++
                }
            }
            i++
        }
        return objects
    }

    fun restoreSnapshot(): Result<NotificationActionStoreSnapshot> = synchronized(lock) {
        readSnapshotLocked()
    }

    fun getCorruptedSnapshotBackup(): String? = synchronized(lock) {
        runCatching { storage.readCorruptedRaw() }.getOrNull()
    }

    fun retryRecoveryFromCorruptedPayload(): Result<NotificationStoreRecoverySummary> = synchronized(lock) {
        val corrupted = runCatching { storage.readCorruptedRaw() }.getOrElse { err ->
            return@synchronized Result.failure(
                NotificationPersistenceException("Gagal membaca payload rusak yang dicadangkan.", err)
            )
        } ?: return@synchronized Result.success(
            NotificationStoreRecoverySummary(0, recoveredContext = false, hadCorruptedPayload = false)
        )
        val recovered = recoverValidSnapshotEntries(corrupted)
        val current = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
        val mergedByToken = LinkedHashMap<String, StoredNotificationAction>()
        for (a in current.actions) {
            val existing = mergedByToken[a.token]
            if (existing == null ||
                (existing.status == StoredNotificationStatus.PENDING && a.status == StoredNotificationStatus.COMPLETED)
            ) {
                mergedByToken[a.token] = a
            }
        }
        for (a in recovered.actions) {
            val existing = mergedByToken[a.token]
            if (existing == null ||
                (existing.status == StoredNotificationStatus.PENDING && a.status == StoredNotificationStatus.COMPLETED)
            ) {
                mergedByToken[a.token] = a
            }
        }
        val merged = NotificationActionStoreSnapshot(
            actions = mergedByToken.values.toList(),
            activeRecordPaymentContext = current.activeRecordPaymentContext ?: recovered.activeRecordPaymentContext
        )
        val writeRes = writeSnapshotLocked(merged)
        if (writeRes.isFailure) return@synchronized Result.failure(writeRes.exceptionOrNull()!!)
        Result.success(
            NotificationStoreRecoverySummary(
                recoveredActionCount = recovered.actions.size,
                recoveredContext = recovered.activeRecordPaymentContext != null,
                hadCorruptedPayload = true
            )
        )
    }

    fun clearCorruptedSnapshotBackup(): Result<Unit> = synchronized(lock) {
        val ok = runCatching { storage.writeCorruptedRaw(null) }.getOrDefault(false)
        if (!ok) {
            return@synchronized Result.failure(
                NotificationPersistenceException("Gagal menghapus cadangan payload rusak (commit=false).")
            )
        }
        _lastPersistenceError.value = null
        Result.success(Unit)
    }

    fun clearPersistenceError() {
        _lastPersistenceError.value = null
    }

    fun getAction(token: String): StoredNotificationAction? = synchronized(lock) {
        readSnapshotLocked().getOrNull()?.actions?.firstOrNull { it.token == token }
    }

    fun isCompleted(token: String): Boolean = synchronized(lock) {
        readSnapshotLocked().getOrNull()?.actions?.any {
            it.token == token && it.status == StoredNotificationStatus.COMPLETED
        } ?: false
    }

    fun getCompletedTokens(): Set<String> = synchronized(lock) {
        readSnapshotLocked().getOrNull()?.actions
            ?.filter { it.status == StoredNotificationStatus.COMPLETED }
            ?.mapTo(LinkedHashSet()) { it.token }
            ?: emptySet()
    }

    fun getPendingActions(): List<StoredNotificationAction> = synchronized(lock) {
        readSnapshotLocked().getOrNull()?.actions
            ?.filter { it.status == StoredNotificationStatus.PENDING && isValidRecoveredAction(it) }
            ?.sortedBy { it.createdAtMillis }
            ?: emptyList()
    }

    fun getFirstPendingAction(): StoredNotificationAction? = synchronized(lock) {
        readSnapshotLocked().getOrNull()?.actions
            ?.filter { it.status == StoredNotificationStatus.PENDING && isValidRecoveredAction(it) }
            ?.minByOrNull { it.createdAtMillis }
    }

    fun getActiveRecordPaymentContext(): StoredRecordPaymentContext? = synchronized(lock) {
        readSnapshotLocked().getOrNull()?.activeRecordPaymentContext
    }

    /**
     * Persists a pending notification action if the token is neither already PENDING nor COMPLETED.
     * Returns Result.success(null) only if already completed, Result.success(entry) if persisted/pending,
     * or Result.failure if durable persistence failed.
     */
    fun enqueuePendingIfAbsent(candidate: StoredNotificationAction): Result<StoredNotificationAction?> =
        synchronized(lock) {
            if (!isValidRecoveredAction(candidate.copy(status = StoredNotificationStatus.PENDING))) {
                return@synchronized Result.failure(
                    NotificationPersistenceException("Entri aksi notifikasi tidak valid atau data wajib kosong.")
                )
            }
            val snapshot = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
            val existing = snapshot.actions.firstOrNull { it.token == candidate.token }
            if (existing != null) {
                return@synchronized if (existing.status == StoredNotificationStatus.COMPLETED) {
                    Result.success(null)
                } else {
                    Result.success(existing)
                }
            }
            val nextEntry = candidate.copy(status = StoredNotificationStatus.PENDING)
            val writeRes = writeSnapshotLocked(snapshot.copy(actions = snapshot.actions + nextEntry))
            if (writeRes.isFailure) {
                return@synchronized Result.failure(writeRes.exceptionOrNull()!!)
            }
            Result.success(nextEntry)
        }

    fun markCompleted(token: String, nowMillis: Long = System.currentTimeMillis()): Result<Unit> =
        synchronized(lock) {
            val snapshot = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
            val idx = snapshot.actions.indexOfFirst { it.token == token }
            val updatedActions = if (idx >= 0) {
                snapshot.actions.toMutableList().apply {
                    this[idx] = this[idx].copy(
                        status = StoredNotificationStatus.COMPLETED,
                        lastError = null,
                        updatedAtMillis = nowMillis
                    )
                }
            } else {
                snapshot.actions + StoredNotificationAction(
                    token = token,
                    action = "COMPLETED",
                    navTarget = "home",
                    targetKind = "SUBSCRIPTION",
                    targetId = "",
                    notificationId = -1,
                    status = StoredNotificationStatus.COMPLETED,
                    createdAtMillis = nowMillis,
                    updatedAtMillis = nowMillis
                )
            }
            writeSnapshotLocked(snapshot.copy(actions = updatedActions)).map { Unit }
        }

    fun recordFailure(
        token: String,
        errorMessage: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<StoredNotificationAction?> = synchronized(lock) {
        val snapshot = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
        val idx = snapshot.actions.indexOfFirst { it.token == token }
        if (idx < 0) return@synchronized Result.success(null)
        val updated = snapshot.actions[idx].copy(
            status = StoredNotificationStatus.PENDING,
            attemptCount = snapshot.actions[idx].attemptCount + 1,
            lastError = errorMessage,
            updatedAtMillis = nowMillis
        )
        val nextList = snapshot.actions.toMutableList().apply { this[idx] = updated }
        val writeRes = writeSnapshotLocked(snapshot.copy(actions = nextList))
        if (writeRes.isFailure) return@synchronized Result.failure(writeRes.exceptionOrNull()!!)
        Result.success(updated)
    }

    fun clearErrorForRetry(
        token: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<StoredNotificationAction?> = synchronized(lock) {
        val snapshot = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
        val idx = snapshot.actions.indexOfFirst { it.token == token }
        if (idx < 0) return@synchronized Result.success(null)
        val current = snapshot.actions[idx]
        if (current.status != StoredNotificationStatus.PENDING) return@synchronized Result.success(null)
        val updated = current.copy(lastError = null, updatedAtMillis = nowMillis)
        val nextList = snapshot.actions.toMutableList().apply { this[idx] = updated }
        val writeRes = writeSnapshotLocked(snapshot.copy(actions = nextList))
        if (writeRes.isFailure) return@synchronized Result.failure(writeRes.exceptionOrNull()!!)
        Result.success(updated)
    }

    fun promoteToActiveRecordPaymentContext(
        pending: StoredNotificationAction,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<StoredRecordPaymentContext> = synchronized(lock) {
        val snapshot = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
        val context = StoredRecordPaymentContext(
            token = pending.token,
            action = pending.action,
            targetKind = pending.targetKind,
            targetId = pending.targetId,
            notificationId = pending.notificationId,
            createdAtMillis = nowMillis
        )
        val idx = snapshot.actions.indexOfFirst { it.token == pending.token }
        val updatedActions = if (idx >= 0) {
            snapshot.actions.toMutableList().apply {
                this[idx] = this[idx].copy(
                    status = StoredNotificationStatus.COMPLETED,
                    lastError = null,
                    updatedAtMillis = nowMillis
                )
            }
        } else {
            snapshot.actions + pending.copy(
                status = StoredNotificationStatus.COMPLETED,
                lastError = null,
                updatedAtMillis = nowMillis
            )
        }
        val writeRes = writeSnapshotLocked(
            snapshot.copy(
                actions = updatedActions,
                activeRecordPaymentContext = context
            )
        )
        if (writeRes.isFailure) return@synchronized Result.failure(writeRes.exceptionOrNull()!!)
        Result.success(context)
    }

    fun clearActiveRecordPaymentContext(): Result<StoredRecordPaymentContext?> = synchronized(lock) {
        val snapshot = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
        val prev = snapshot.activeRecordPaymentContext
        if (prev != null) {
            val writeRes = writeSnapshotLocked(snapshot.copy(activeRecordPaymentContext = null))
            if (writeRes.isFailure) return@synchronized Result.failure(writeRes.exceptionOrNull()!!)
        }
        Result.success(prev)
    }

    fun removePendingAction(token: String): Result<Unit> = synchronized(lock) {
        val snapshot = readSnapshotLocked().getOrElse { return@synchronized Result.failure(it) }
        writeSnapshotLocked(snapshot.copy(actions = snapshot.actions.filterNot { it.token == token }))
            .map { Unit }
    }

    fun clearAll(): Result<Unit> = synchronized(lock) {
        val committed = runCatching { storage.clearAll() }.getOrDefault(false)
        if (!committed) {
            val msg = "Gagal membersihkan penyimpanan antrean notifikasi (commit=false)."
            _lastPersistenceError.value = NotificationStoreError(
                code = "CLEAR_FAILED",
                message = msg
            )
            return@synchronized Result.failure(NotificationPersistenceException(msg))
        }
        _lastPersistenceError.value = null
        Result.success(Unit)
    }

    companion object {
        private const val MAX_COMPLETED_HISTORY = 200
    }
}
