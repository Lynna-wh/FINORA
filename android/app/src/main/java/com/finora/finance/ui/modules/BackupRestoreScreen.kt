package com.finora.finance.ui.modules

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.BackupMetadataEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.BackupExportResult
import com.finora.finance.domain.model.BackupRestoreResult
import com.finora.finance.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * M11: Backup & Restore Screen.
 * Uses existing encrypted FinoraBackupCodec envelopes via SAF document I/O.
 */
@Composable
fun BackupRestoreScreen(
    backupMetadata: List<BackupMetadataEntity>,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onExportBackup: (String?, (Result<BackupExportResult>) -> Unit) -> Unit,
    onRestoreBackup: (String, String?, Boolean, (Result<BackupRestoreResult>) -> Unit) -> Unit,
    onDismissOperation: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = FinoraTheme.colors

    var passphrase by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingRestoreJson by remember { mutableStateOf<String?>(null) }
    var pendingRestoreName by remember { mutableStateOf("") }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            isBusy = true
            val pass = passphrase.trim().ifBlank { null }
            onExportBackup(pass) { res ->
                isBusy = false
                res.onSuccess { export ->
                    scope.launch {
                        val writeRes = withContext(Dispatchers.IO) {
                            runCatching {
                                context.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(export.envelopeJson.toByteArray(Charsets.UTF_8))
                                } ?: throw IllegalStateException("Tidak dapat menulis berkas.")
                            }
                        }
                        writeRes.onSuccess {
                            statusMessage = "Cadangan tersimpan (${export.recordCount} record, ${if (export.encrypted) "terenkripsi" else "tanpa sandi"})."
                        }.onFailure { errorMessage = it.message ?: "Gagal menyimpan berkas cadangan." }
                    }
                }.onFailure { err ->
                    errorMessage = err.message ?: "Gagal membuat cadangan."
                }
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            input.bufferedReader(Charsets.UTF_8).readText()
                        } ?: throw IllegalStateException("Berkas tidak dapat dibaca.")
                    }
                }
                res.onSuccess { json ->
                    if (json.length > 50_000_000) {
                        errorMessage = "Berkas cadangan terlalu besar."
                    } else {
                        pendingRestoreJson = json
                        pendingRestoreName = queryBackupName(context, uri)
                        showRestoreConfirm = true
                    }
                }.onFailure { errorMessage = it.message ?: "Gagal membaca berkas cadangan." }
            }
        }
    }

    FinoraScreen(
        title = "Cadangan & Pulihkan",
        subtitle = "${backupMetadata.size} riwayat cadangan",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "br_pass") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Kata Sandi Cadangan (opsional)")
                            FinoraTextField(
                                value = passphrase,
                                onValueChange = { passphrase = it },
                                label = "Frasa Sandi Enkripsi",
                                supportingText = "Kosongkan untuk cadangan tanpa enkripsi frasa."
                            )
                        }
                    }
                }
                item(key = "br_export") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Buat Cadangan")
                            Text(
                                "Cadangan memuat seluruh data keuangan dalam format .finora.json (schema v3).",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                            FinoraPrimaryButton(
                                text = if (isBusy) "Menyiapkan cadangan…" else "Ekspor Cadangan",
                                enabled = !isBusy,
                                onClick = { saveLauncher.launch("finora-cadangan-${System.currentTimeMillis()}.finora.json") }
                            )
                        }
                    }
                }
                item(key = "br_restore") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Pulihkan Cadangan")
                            Text(
                                "Validasi integritas & checksum dilakukan sebelum data diganti.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { openLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Pilih Berkas Cadangan") }
                        }
                    }
                }
                statusMessage?.let { msg ->
                    item(key = "br_status") {
                        Surface(shape = MaterialTheme.shapes.medium, color = colors.success.copy(alpha = 0.14f)) {
                            Text(msg, modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                errorMessage?.let { msg ->
                    item(key = "br_error") {
                        Surface(shape = MaterialTheme.shapes.medium, color = colors.error.copy(alpha = 0.14f)) {
                            Text(msg, modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall, color = colors.error)
                        }
                    }
                }
                if (backupMetadata.isNotEmpty()) {
                    item { FinoraSectionHeader(title = "Riwayat Cadangan") }
                    items(backupMetadata.take(20), key = { it.id }) { meta ->
                        FinanceSummaryCard(
                            label = "${meta.fileName} · ${meta.status}",
                            value = "${meta.recordCount} record · ${if (meta.encrypted) "Terenkripsi" else "Plain"}",
                            sublabel = "${Formatters.formatDateId(meta.createdAt)} · SHA-256 ${meta.checksumSha256.take(12)}…"
                        )
                    }
                }
            }
        }
    )

    if (showRestoreConfirm) {
        val json = pendingRestoreJson
        val pass = passphrase.trim().ifBlank { null }
        FinoraConfirmDialog(
            title = "Pulihkan Cadangan",
            message = "Berkas: $pendingRestoreName\n\nSeluruh data saat ini akan DIGANTI oleh isi cadangan. Tindakan ini tidak dapat dibatalkan. Lanjutkan?",
            confirmLabel = "Ya, Pulihkan",
            isDestructive = true,
            onConfirm = {
                showRestoreConfirm = false
                if (json == null) {
                    errorMessage = "Berkas cadangan tidak tersedia."
                } else {
                    isBusy = true
                    onRestoreBackup(json, pass, true) { res ->
                        isBusy = false
                        res.onSuccess { r ->
                            statusMessage = "Pemulihan selesai: ${r.accountsRestored} akun, ${r.transactionsRestored} transaksi, ${r.subscriptionsRestored} langganan."
                        }.onFailure { err ->
                            errorMessage = err.message ?: "Pemulihan gagal: cadangan tidak valid atau sandi salah."
                        }
                        pendingRestoreJson = null
                    }
                }
            },
            onDismiss = { showRestoreConfirm = false; pendingRestoreJson = null }
        )
    }
}

private fun queryBackupName(context: Context, uri: Uri): String {
    val proj = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
    context.contentResolver.query(uri, proj, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) return cursor.getString(idx)
        }
    }
    return uri.lastPathSegment ?: "cadangan.finora.json"
}
