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
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.ImportColumnMapping
import com.finora.finance.domain.model.ImportPreviewResult
import com.finora.finance.domain.model.ImportedTransactionDraft
import com.finora.finance.export.CsvExporterImporter
import com.finora.finance.export.TabularImportEngine
import com.finora.finance.export.XlsxExporter
import com.finora.finance.export.XlsxImporter
import com.finora.finance.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * M10: Data Import & Export Screen.
 * SAF-based file selection, CSV/XLSX export, preview-driven validated import.
 */
@Composable
fun ImportExportScreen(
    transactions: List<TransactionEntity>,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onCommitImport: (List<ImportedTransactionDraft>, String, Boolean, (Result<Int>) -> Unit) -> Unit,
    onDismissOperation: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = FinoraTheme.colors

    var preview by remember { mutableStateOf<ImportPreviewResult?>(null) }
    var previewFileName by remember { mutableStateOf("") }
    var previewRows by remember { mutableStateOf<List<List<String>>>(emptyList()) }
    var targetAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isActive && !it.isArchived }?.id) }
    var skipDuplicates by remember { mutableStateOf(true) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isParsing by remember { mutableStateOf(false) }

    fun readRows(uri: Uri, fileName: String) {
        isParsing = true
        errorMessage = null
        statusMessage = null
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val lower = fileName.lowercase()
                    val rows = context.contentResolver.openInputStream(uri)?.use { input ->
                        when {
                            lower.endsWith(".xlsx") -> TabularImportEngine.pickTransactionSheetRows(
                                XlsxImporter.parseWorkbook(input).map { it.rows }
                            )
                            else -> CsvExporterImporter.parseCsv(input)
                        }
                    } ?: throw IllegalStateException("Berkas tidak dapat dibaca.")
                    rows
                }
            }
            isParsing = false
            res.onSuccess { rows ->
                if (rows.isEmpty()) {
                    errorMessage = "Berkas kosong atau tidak memiliki baris data."
                    return@onSuccess
                }
                val header = rows.first()
                val mapping = ImportColumnMapping(
                    dateColumn = header.indexOfOr(0, "tanggal", "date"),
                    typeColumn = header.indexOfOr(1, "tipe", "type", "jenis"),
                    descriptionColumn = header.indexOfOr(2, "deskripsi", "description", "keterangan"),
                    amountColumn = header.indexOfOr(4, "nominal", "amount", "jumlah"),
                    categoryColumn = header.indexOf("kategori", "category").takeIf { it >= 0 },
                    notesColumn = header.indexOf("catatan", "notes", "note").takeIf { it >= 0 },
                    statusColumn = header.indexOf("status").takeIf { it >= 0 }
                )
                previewRows = rows
                previewFileName = fileName
                preview = if (header.size >= 4) {
                    TabularImportEngine.previewImport(rows, mapping, transactions, categories)
                } else {
                    null
                }
                if (preview == null) {
                    errorMessage = "Struktur kolom tidak dikenali. Minimal: Tanggal, Tipe, Deskripsi, Nominal."
                }
            }.onFailure { err ->
                errorMessage = err.message ?: "Gagal membaca berkas."
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = queryDisplayName(context, uri)
            readRows(uri, name)
        }
    }

    val csvExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            CsvExporterImporter.exportTransactions(out, transactions, accounts.associate { it.id to it.name })
                        } ?: throw IllegalStateException("Tidak dapat menulis berkas.")
                    }
                }
                res.onSuccess { written -> statusMessage = "Ekspor CSV selesai ($written transaksi aktif)." }
                    .onFailure { errorMessage = it.message ?: "Ekspor CSV gagal." }
            }
        }
    }

    val xlsxExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            XlsxExporter.exportWorkbook(out, accounts, transactions)
                        } ?: throw IllegalStateException("Tidak dapat menulis berkas.")
                    }
                }
                res.onSuccess { written -> statusMessage = "Ekspor XLSX selesai ($written transaksi aktif)." }
                    .onFailure { errorMessage = it.message ?: "Ekspor XLSX gagal." }
            }
        }
    }

    FinoraScreen(
        title = "Impor & Ekspor",
        subtitle = "${transactions.size} transaksi tersedia",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        content = { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                item(key = "ie_export") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Ekspor Data")
                            Text(
                                "Ekspor seluruh transaksi aktif ke berkas CSV atau XLSX (formula dinetralisasi).",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { csvExportLauncher.launch("finora-transaksi-${System.currentTimeMillis()}.csv") },
                                    modifier = Modifier.weight(1f)
                                ) { Text("CSV") }
                                OutlinedButton(
                                    onClick = { xlsxExportLauncher.launch("finora-transaksi-${System.currentTimeMillis()}.xlsx") },
                                    modifier = Modifier.weight(1f)
                                ) { Text("XLSX") }
                            }
                        }
                    }
                }

                item(key = "ie_import_pick") {
                    FinoraCard {
                        Column(verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                            FinoraSectionHeader(title = "Impor Transaksi")
                            Text(
                                "Pilih berkas CSV/XLSX. Data divalidasi dan dipratinjau sebelum disimpan.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                            FinoraPrimaryButton(
                                text = if (isParsing) "Membaca berkas…" else "Pilih Berkas",
                                enabled = !isParsing,
                                onClick = {
                                    importLauncher.launch(
                                        arrayOf(
                                            "text/csv",
                                            "text/comma-separated-values",
                                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                            "application/octet-stream",
                                            "text/plain"
                                        )
                                    )
                                }
                            )
                        }
                    }
                }

                statusMessage?.let { msg ->
                    item(key = "ie_status") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = colors.success.copy(alpha = 0.14f)
                        ) {
                            Text(msg, modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                errorMessage?.let { msg ->
                    item(key = "ie_error") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = colors.error.copy(alpha = 0.14f)
                        ) {
                            Text(msg, modifier = Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall, color = colors.error)
                        }
                    }
                }

                preview?.let { pv ->
                    item(key = "ie_preview_summary") {
                        FinoraCard {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                FinoraSectionHeader(title = "Pratinjau: $previewFileName")
                                Text("Valid: ${pv.validRows.size} · Duplikat: ${pv.duplicateRows.size} · Error: ${pv.errorRows.size}", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Total nominal valid: ${Formatters.formatIdr(pv.validRows.sumOf { it.amount })}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                if (accounts.isNotEmpty()) {
                                    AccountDropdownSelector(
                                        label = "Akun Tujuan Impor",
                                        accounts = accounts,
                                        selectedAccountId = targetAccountId,
                                        onSelect = { targetAccountId = it }
                                    )
                                }
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(checked = skipDuplicates, onCheckedChange = { skipDuplicates = it })
                                    Text("Lewati baris duplikat", style = MaterialTheme.typography.bodySmall)
                                }
                                FinoraPrimaryButton(
                                    text = "Simpan ${pv.validRows.count { !it.isDuplicate || !skipDuplicates }} Transaksi",
                                    enabled = targetAccountId != null && pv.validRows.isNotEmpty(),
                                    onClick = {
                                        val target = targetAccountId ?: return@FinoraPrimaryButton
                                        onCommitImport(pv.validRows, target, skipDuplicates) { res ->
                                            res.onSuccess { count ->
                                                statusMessage = "Impor selesai: $count transaksi tersimpan."
                                                preview = null
                                                previewRows = emptyList()
                                            }.onFailure { err ->
                                                errorMessage = err.message ?: "Impor gagal."
                                            }
                                        }
                                    }
                                )
                                TextButton(onClick = { preview = null; previewRows = emptyList() }) { Text("Batal Pratinjau") }
                            }
                        }
                    }
                    if (pv.errorRows.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Baris Bermasalah (${pv.errorRows.size})") }
                        items(pv.errorRows.take(20)) { err ->
                            FinoraCard(containerColor = colors.error.copy(alpha = 0.08f)) {
                                Column {
                                    Text("Baris ${err.rowNumber}", style = MaterialTheme.typography.labelMedium, color = colors.error)
                                    Text(err.reason, style = MaterialTheme.typography.bodySmall)
                                    Text(err.rawSummary, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1)
                                }
                            }
                        }
                    }
                    if (pv.validRows.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Baris Valid (${pv.validRows.size})") }
                        items(pv.validRows.take(30), key = { "valid-${it.rowNumber}-${it.dedupSignature}" }) { draft ->
                            FinanceSummaryCard(
                                label = "Baris ${draft.rowNumber} · ${draft.type.name}${if (draft.isDuplicate) " · DUPLIKAT" else ""}",
                                value = Formatters.formatIdr(draft.amount),
                                sublabel = "${Formatters.formatDateId(draft.dateMillis)} · ${draft.description}"
                            )
                        }
                    }
                }
            }
        }
    )
}

private fun List<String>.indexOf(vararg names: String): Int {
    val lower = this.map { it.trim().lowercase() }
    for (n in names) {
        val idx = lower.indexOfFirst { it.contains(n) }
        if (idx >= 0) return idx
    }
    return -1
}

private fun List<String>.indexOfOr(fallback: Int, vararg names: String): Int {
    val idx = indexOf(*names)
    return if (idx >= 0) idx else fallback.coerceAtMost((size - 1).coerceAtLeast(0))
}

private fun queryDisplayName(context: Context, uri: Uri): String {
    val proj = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
    context.contentResolver.query(uri, proj, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) return cursor.getString(idx)
        }
    }
    return uri.lastPathSegment ?: "import.csv"
}
