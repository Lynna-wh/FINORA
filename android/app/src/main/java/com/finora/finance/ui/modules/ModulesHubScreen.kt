package com.finora.finance.ui.modules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.finora.finance.core.designsystem.*
import com.finora.finance.ui.components.FinoraScreen
import com.finora.finance.ui.navigation.FinoraModule
import com.finora.finance.ui.navigation.FinoraModuleRegistry

/**
 * M23 is Notification Actions; M22 is the Home Screen Widget.
 * This hub is navigation infrastructure built from the canonical [FinoraModuleRegistry].
 */
@Composable
fun ModulesHubScreen(
    onNavigate: (String) -> Unit,
    onBack: () -> Unit
) {
    val modules = FinoraModuleRegistry.modules
    var explanation by remember { mutableStateOf<FinoraModuleRegistry.HubTarget.Explain?>(null) }

    FinoraScreen(
        title = "Pusat Modul",
        subtitle = "23 modul inti FINORA",
        onNavigateBack = onBack
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(FinoraSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
        ) {
            items(modules, key = { it.id }) { mod ->
                FinoraCard(
                    modifier = Modifier.clickable {
                        when (val target = FinoraModuleRegistry.hubTarget(mod)) {
                            is FinoraModuleRegistry.HubTarget.Navigate -> onNavigate(target.route)
                            is FinoraModuleRegistry.HubTarget.Explain -> explanation = target
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.lg)
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = FinoraTheme.colors.surfaceVariant,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(moduleIcon(mod), contentDescription = null, tint = FinoraTheme.colors.secondary)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${mod.id} · ${mod.name}", style = MaterialTheme.typography.titleMedium)
                            Text(mod.description, style = MaterialTheme.typography.bodySmall, color = FinoraTheme.colors.onSurfaceVariant)
                            if (mod.mechanism != FinoraModule.Mechanism.COMPOSE_SCREEN) {
                                Text(
                                    if (mod.mechanism == FinoraModule.Mechanism.APP_WIDGET) "Integrasi: Widget Layar Utama" else "Integrasi: Aksi Notifikasi",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FinoraTheme.colors.secondary
                                )
                            }
                        }
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = FinoraTheme.colors.outline)
                    }
                }
            }
        }
    }

    explanation?.let { info ->
        AlertDialog(
            onDismissRequest = { explanation = null },
            title = { Text(info.title) },
            text = { Text(info.message, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                FinoraTextButton(text = "Mengerti", onClick = { explanation = null })
            }
        )
    }
}

private fun moduleIcon(module: FinoraModule): ImageVector = when (module.id) {
    "M01" -> Icons.Rounded.Dashboard
    "M02" -> Icons.Rounded.ReceiptLong
    "M03" -> Icons.Rounded.AccountBalanceWallet
    "M04" -> Icons.Rounded.Category
    "M05" -> Icons.Rounded.PieChart
    "M06" -> Icons.Rounded.Savings
    "M07" -> Icons.Rounded.Handshake
    "M08" -> Icons.Rounded.Insights
    "M09" -> Icons.Rounded.Assessment
    "M10" -> Icons.Rounded.FileUpload
    "M11" -> Icons.Rounded.Backup
    "M12" -> Icons.Rounded.Shield
    "M13" -> Icons.Rounded.Notifications
    "M14" -> Icons.Rounded.Search
    "M15" -> Icons.Rounded.Settings
    "M16" -> Icons.Rounded.Subscriptions
    "M17" -> Icons.Rounded.CalendarMonth
    "M18" -> Icons.Rounded.HealthAndSafety
    "M19" -> Icons.Rounded.ShowChart
    "M20" -> Icons.Rounded.AccountBalance
    "M21" -> Icons.Rounded.AutoGraph
    "M22" -> Icons.Rounded.Widgets
    "M23" -> Icons.Rounded.NotificationAdd
    else -> Icons.Rounded.Extension
}
