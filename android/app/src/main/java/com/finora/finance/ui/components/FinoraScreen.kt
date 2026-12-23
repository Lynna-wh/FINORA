package com.finora.finance.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.finora.finance.UiOperationState
import com.finora.finance.core.designsystem.*

/**
 * Standard FINORA screen scaffold (M01-M23).
 * Includes top bar with title/subtitle, drawer/back navigation, and operation status banner.
 */
@Composable
fun FinoraScreen(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onNavigateBack: (() -> Unit)? = null,
    onShowDrawer: (() -> Unit)? = null,
    operationState: UiOperationState = UiOperationState.Idle,
    onDismissOperation: () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.(PaddingValues) -> Unit
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                FinoraTopBar(
                    title = title,
                    subtitle = subtitle,
                    onNavigateBack = onNavigateBack,
                    actions = {
                        actions()
                        if (onShowDrawer != null) {
                            IconButton(onClick = onShowDrawer) {
                                Icon(Icons.Rounded.Menu, contentDescription = "Menu Modul")
                            }
                        }
                    }
                )
                FinoraOperationBanner(state = operationState, onDismiss = onDismissOperation)
            }
        },
        floatingActionButton = floatingActionButton,
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize()) {
            content(padding)
        }
    }
}

@Composable
fun FinoraFab(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        containerColor = FinoraTheme.colors.primary,
        contentColor = FinoraTheme.colors.onPrimary,
        shape = MaterialTheme.shapes.medium
    ) {
        Icon(Icons.Rounded.Add, contentDescription = contentDescription)
    }
}
