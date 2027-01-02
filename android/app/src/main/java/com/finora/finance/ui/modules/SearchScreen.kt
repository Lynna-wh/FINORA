package com.finora.finance.ui.modules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import com.finora.finance.core.designsystem.*
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.ui.components.*
import com.finora.finance.ui.viewmodel.FinoraSearchCoordinator
import com.finora.finance.ui.viewmodel.FinoraSearchUiState
import com.finora.finance.ui.viewmodel.SearchCorpus
import com.finora.finance.ui.viewmodel.SearchResultEntry
import kotlinx.coroutines.flow.Flow

/**
 * M14: Global Search Screen.
 */
@Composable
fun SearchScreen(
    scope: kotlinx.coroutines.CoroutineScope,
    corpusFlow: Flow<SearchCorpus>,
    onBack: () -> Unit,
    onNavigateToResult: (String) -> Unit,
    hideAmounts: Boolean = false
) {
    val coordinator = remember { FinoraSearchCoordinator(scope, corpusFlow) }
    val state by coordinator.state.collectAsState()

    FinoraScreen(
        title = "Pencarian Global",
        subtitle = "Transaksi, akun, kategori, anggaran, tabungan, utang, langganan",
        onNavigateBack = onBack,
        content = { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                Column(modifier = Modifier.padding(FinoraSpacing.lg), verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)) {
                    FinoraTextField(
                        value = state.query,
                        onValueChange = coordinator::onQueryChange,
                        label = "Cari data keuangan",
                        placeholder = "Contoh: makan, bca, listrik…"
                    )
                    if (state.query.isNotBlank()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = coordinator::clearQuery) { Text("Bersihkan") }
                            if (state.errorMessage != null) {
                                TextButton(onClick = coordinator::retry) { Text("Coba Lagi") }
                            }
                        }
                    }
                }
                SearchBody(
                    state = state,
                    hideAmounts = hideAmounts,
                    onNavigateToResult = onNavigateToResult
                )
            }
        }
    )
}

@Composable
private fun SearchBody(
    state: FinoraSearchUiState,
    hideAmounts: Boolean,
    onNavigateToResult: (String) -> Unit
) {
    when {
        state.isEmptyQuery -> {
            FinoraEmptyState(
                title = "Mulai Pencarian",
                description = "Ketik kata kunci untuk mencari di seluruh modul keuangan.",
                icon = Icons.Rounded.Search
            )
        }
        state.isSearching -> {
            FinoraLoadingState(message = "Mencari…")
        }
        state.errorMessage != null -> {
            FinoraErrorState(
                title = "Pencarian Gagal",
                message = state.errorMessage ?: "Terjadi kesalahan."
            )
        }
        state.isEmptyResults -> {
            FinoraEmptyState(
                title = "Tidak Ditemukan",
                description = "Tidak ada hasil untuk '${state.query}'.",
                icon = Icons.Rounded.SearchOff
            )
        }
        else -> {
            val grouped = state.entries.groupBy { it.moduleLabel }
            LazyColumn(
                contentPadding = PaddingValues(FinoraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                grouped.forEach { (module, entries) ->
                    item(key = "hdr-$module") { FinoraSectionHeader(title = "$module (${entries.size})") }
                    items(entries, key = { it.id + it.title }) { entry ->
                        SearchEntryCard(entry = entry, hideAmounts = hideAmounts, onClick = { onNavigateToResult(entry.targetRoute) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchEntryCard(entry: SearchResultEntry, hideAmounts: Boolean, onClick: () -> Unit) {
    FinoraCard(modifier = Modifier.clickableCard(onClick)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.title, style = MaterialTheme.typography.titleSmall)
            Text(entry.subtitle, style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.onSurfaceVariant)
            entry.amount?.let {
                Text(Formatters.formatIdr(it, hideAmounts), style = MaterialTheme.typography.bodyMedium.tabularNumeric())
            }
        }
    }
}

private fun Modifier.clickableCard(onClick: () -> Unit): Modifier =
    this.clickable(role = Role.Button, onClick = onClick)
