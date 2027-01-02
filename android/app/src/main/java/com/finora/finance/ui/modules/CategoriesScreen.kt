package com.finora.finance.ui.modules

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.domain.model.CategoryKind
import com.finora.finance.ui.components.*

/**
 * M04: Categories Management Screen.
 */
@Composable
fun CategoriesScreen(
    categories: List<CategoryEntity>,
    operationState: UiOperationState,
    onBack: () -> Unit,
    onSaveCategory: (CategoryEntity) -> Unit,
    onArchiveCategory: (String, Boolean) -> Unit,
    onDeleteCategory: (String) -> Unit,
    onDismissOperation: () -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var categoryToEdit by remember { mutableStateOf<CategoryEntity?>(null) }
    var selectedKind by remember { mutableStateOf(CategoryKind.EXPENSE) }
    val colors = FinoraTheme.colors

    FinoraScreen(
        title = "Kategori",
        subtitle = "Klasifikasi Pengeluaran & Pemasukan",
        onNavigateBack = onBack,
        operationState = operationState,
        onDismissOperation = onDismissOperation,
        floatingActionButton = {
            FinoraFab(onClick = { showCreateDialog = true }, contentDescription = "Tambah Kategori")
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            TabRow(
                selectedTabIndex = if (selectedKind == CategoryKind.EXPENSE) 0 else 1,
                containerColor = MaterialTheme.colorScheme.background,
                contentColor = colors.primary,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        Modifier.tabIndicatorOffset(tabPositions[if (selectedKind == CategoryKind.EXPENSE) 0 else 1]),
                        color = colors.primary
                    )
                }
            ) {
                Tab(
                    selected = selectedKind == CategoryKind.EXPENSE,
                    onClick = { selectedKind = CategoryKind.EXPENSE },
                    text = { Text("Pengeluaran") }
                )
                Tab(
                    selected = selectedKind == CategoryKind.INCOME,
                    onClick = { selectedKind = CategoryKind.INCOME },
                    text = { Text("Pemasukan") }
                )
            }

            val filtered = categories.filter { it.kind == selectedKind }
            if (filtered.isEmpty()) {
                FinoraEmptyState(
                    title = "Kategori Kosong",
                    description = "Belum ada kategori untuk tipe ini.",
                    icon = Icons.Rounded.Category
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(FinoraSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
                ) {
                    items(filtered.filter { !it.isArchived }, key = { it.id }) { cat ->
                        CategoryItemCard(cat, onClick = { categoryToEdit = cat })
                    }
                    val archived = filtered.filter { it.isArchived }
                    if (archived.isNotEmpty()) {
                        item { FinoraSectionHeader(title = "Arsip") }
                        items(archived, key = { it.id }) { cat ->
                            CategoryItemCard(cat, onClick = { categoryToEdit = cat }, alpha = 0.5f)
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CategoryEditDialog(
            kind = selectedKind,
            onDismiss = { showCreateDialog = false },
            onConfirm = { onSaveCategory(it); showCreateDialog = false }
        )
    }

    categoryToEdit?.let { cat ->
        CategoryEditDialog(
            category = cat,
            onDismiss = { categoryToEdit = null },
            onConfirm = { onSaveCategory(it); categoryToEdit = null },
            onArchive = { onArchiveCategory(cat.id, !cat.isArchived); categoryToEdit = null },
            onDelete = { onDeleteCategory(cat.id); categoryToEdit = null }
        )
    }
}

@Composable
private fun CategoryItemCard(cat: CategoryEntity, onClick: () -> Unit, alpha: Float = 1f) {
    val colors = FinoraTheme.colors
    FinoraCard(
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        containerColor = colors.surface.copy(alpha = alpha)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = runCatching { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(cat.colorHex)) }
                            .getOrDefault(colors.secondary).copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.medium
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Category,
                    contentDescription = null,
                    tint = runCatching { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(cat.colorHex)) }.getOrDefault(colors.secondary)
                )
            }
            Text(cat.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (cat.isDefault) {
                FinoraStatusBadge(label = "Bawaan", color = colors.outline, icon = Icons.Rounded.Lock)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.outline)
        }
    }
}

@Composable
private fun CategoryEditDialog(
    category: CategoryEntity? = null,
    kind: CategoryKind = CategoryKind.EXPENSE,
    onDismiss: () -> Unit,
    onConfirm: (CategoryEntity) -> Unit,
    onArchive: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    var name by remember { mutableStateOf(category?.name ?: "") }
    var colorHex by remember { mutableStateOf(category?.colorHex ?: "#809076") }
    val isEdit = category != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isEdit) "Ubah Kategori" else "Tambah Kategori") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
            ) {
                FinoraTextField(value = name, onValueChange = { name = it }, label = "Nama Kategori")
                Text("Tipe: ${if (category?.kind == CategoryKind.INCOME || kind == CategoryKind.INCOME) "Pemasukan" else "Pengeluaran"}", style = MaterialTheme.typography.labelSmall)

                if (isEdit && onArchive != null) {
                    FinoraTextButton(text = if (category?.isArchived == true) "Aktifkan" else "Arsipkan", onClick = onArchive)
                }
                if (isEdit && onDelete != null && !category!!.isDefault) {
                    FinoraTextButton(text = "Hapus Kategori", onClick = onDelete)
                }
            }
        },
        confirmButton = {
            FinoraPrimaryButton(
                text = "Simpan",
                onClick = {
                    val id = category?.id ?: "cat-${java.util.UUID.randomUUID().toString().take(8)}"
                    onConfirm(CategoryEntity(
                        id = id,
                        name = name,
                        kind = category?.kind ?: kind,
                        icon = "Category",
                        colorHex = colorHex,
                        createdAt = category?.createdAt ?: System.currentTimeMillis()
                    ))
                },
                enabled = name.isNotBlank()
            )
        },
        dismissButton = {
            FinoraTextButton(text = "Batal", onClick = onDismiss)
        }
    )
}
