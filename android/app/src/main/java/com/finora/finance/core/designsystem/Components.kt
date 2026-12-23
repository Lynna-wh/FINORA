package com.finora.finance.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.CategoryBreakdownItem

@Composable
fun FinoraCard(
    modifier: Modifier = Modifier,
    containerColor: Color = FinoraTheme.colors.surface,
    contentPadding: PaddingValues = PaddingValues(FinoraSpacing.lg),
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = FinoraTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .border(1.dp, colors.outline.copy(alpha = 0.45f), MaterialTheme.shapes.large)
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm),
            content = content
        )
    }
}

@Composable
fun FinoraPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false
) {
    val colors = FinoraTheme.colors
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
            disabledContainerColor = colors.disabled.copy(alpha = 0.35f),
            disabledContentColor = colors.onSurfaceVariant
        )
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = colors.onPrimary
            )
            Spacer(Modifier.width(FinoraSpacing.sm))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun FinoraSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false
) {
    val colors = FinoraTheme.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) colors.secondary else colors.outline
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) colors.secondary.copy(alpha = 0.16f) else Color.Transparent,
            contentColor = if (selected) colors.onSurface else colors.onSurfaceVariant,
            disabledContentColor = colors.disabled
        )
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun FinoraTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = FinoraTheme.colors
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = colors.secondary,
            disabledContentColor = colors.disabled
        )
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun FinoraTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    errorText: String? = null,
    supportingText: String? = null,
    singleLine: Boolean = true,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    val colors = FinoraTheme.colors
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it, color = colors.onSurfaceVariant) } },
        supportingText = {
            when {
                !errorText.isNullOrBlank() -> Text(errorText, color = colors.error)
                !supportingText.isNullOrBlank() -> Text(supportingText, color = colors.onSurfaceVariant)
            }
        },
        isError = !errorText.isNullOrBlank(),
        singleLine = singleLine,
        enabled = enabled,
        keyboardOptions = keyboardOptions,
        shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.secondary,
            unfocusedBorderColor = colors.outline,
            errorBorderColor = colors.error,
            focusedLabelColor = colors.secondary,
            unfocusedLabelColor = colors.onSurfaceVariant,
            cursorColor = colors.secondary
        ),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
fun FinoraAmountField(
    rawDigits: String,
    onDigitsChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    errorText: String? = null,
    supportingText: String? = null,
    enabled: Boolean = true
) {
    val colors = FinoraTheme.colors
    OutlinedTextField(
        value = rawDigits,
        onValueChange = { input ->
            val filtered = input.filter(Char::isDigit).take(15)
            onDigitsChange(filtered)
        },
        label = { Text(label) },
        prefix = { Text("Rp ", style = MaterialTheme.typography.bodyLarge.tabularNumeric(), color = colors.onSurfaceVariant) },
        textStyle = MaterialTheme.typography.titleMedium.tabularNumeric(),
        supportingText = {
            when {
                !errorText.isNullOrBlank() -> Text(errorText, color = colors.error)
                !supportingText.isNullOrBlank() -> Text(supportingText, color = colors.onSurfaceVariant)
            }
        },
        isError = !errorText.isNullOrBlank(),
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.secondary,
            unfocusedBorderColor = colors.outline,
            errorBorderColor = colors.error,
            focusedLabelColor = colors.secondary,
            unfocusedLabelColor = colors.onSurfaceVariant,
            cursorColor = colors.secondary
        ),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
fun FinoraTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onNavigateBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val colors = FinoraTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = FinoraSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
    ) {
        if (onNavigateBack != null) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Kembali",
                    tint = colors.onSurface
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            content = actions
        )
    }
}

@Composable
fun FinoraStatusBadge(
    label: String,
    color: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = FinoraSpacing.sm, vertical = FinoraSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun FinoraLoadingState(
    message: String = "Memuat data keuangan…",
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(FinoraSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FinoraSpacing.md)
    ) {
        CircularProgressIndicator(color = colors.secondary, strokeWidth = 3.dp)
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun FinoraEmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.AccountBalanceWallet,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = FinoraTheme.colors
    FinoraCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = FinoraSpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(colors.surfaceVariant, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = colors.secondary)
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                Spacer(Modifier.height(FinoraSpacing.xs))
                FinoraPrimaryButton(text = actionLabel, onClick = onAction)
            }
        }
    }
}

@Composable
fun FinoraErrorState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    retryLabel: String = "Coba Lagi",
    onRetry: (() -> Unit)? = null
) {
    val colors = FinoraTheme.colors
    FinoraCard(
        modifier = modifier,
        containerColor = colors.error.copy(alpha = 0.08f)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = colors.error,
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FinoraSpacing.xs)
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                Text(message, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        if (onRetry != null) {
            FinoraSecondaryButton(text = retryLabel, onClick = onRetry)
        }
    }
}

@Composable
fun FinanceSummaryCard(
    label: String,
    value: String,
    sublabel: String? = null,
    valueColor: Color = FinoraTheme.colors.onSurface,
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.surface,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .border(1.dp, colors.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
                .padding(FinoraSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.tabularNumeric(),
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!sublabel.isNullOrBlank()) {
                Text(
                    text = sublabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun BalanceCard(
    availableCash: Long,
    netWorth: Long,
    totalAssets: Long,
    totalLiabilities: Long,
    hideAmounts: Boolean,
    onToggleHide: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surface
    ) {
        Column(
            modifier = Modifier
                .border(1.dp, colors.outline.copy(alpha = 0.45f), MaterialTheme.shapes.extraLarge)
                .padding(FinoraSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(FinoraSpacing.lg)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.sm),
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Total Saldo Tersedia",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(FinoraSpacing.xs))
                    Text(
                        text = Formatters.formatIdr(availableCash, hideAmounts),
                        style = MaterialTheme.typography.headlineMedium.tabularNumeric(),
                        fontWeight = FontWeight.ExtraBold,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FinoraTextButton(
                    text = if (hideAmounts) "Tampilkan" else "Sembunyikan",
                    onClick = onToggleHide
                )
            }
            HorizontalDivider(color = colors.outline.copy(alpha = 0.35f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(FinoraSpacing.sm)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Total Aset",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        Formatters.formatIdr(totalAssets, hideAmounts),
                        style = MaterialTheme.typography.bodySmall.tabularNumeric(),
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Liabilitas",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        Formatters.formatIdr(totalLiabilities, hideAmounts),
                        style = MaterialTheme.typography.bodySmall.tabularNumeric(),
                        fontWeight = FontWeight.SemiBold,
                        color = colors.expense,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Kekayaan Bersih",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        Formatters.formatIdr(netWorth, hideAmounts),
                        style = MaterialTheme.typography.bodySmall.tabularNumeric(),
                        fontWeight = FontWeight.SemiBold,
                        color = colors.income,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Semicircular multicolor spending gauge drawn from real database records.
 * Adaptive height prevents text collision under large font scaling and compact screen widths.
 */
@Composable
fun BudgetGauge(
    totalSpent: Long,
    monthlyLimit: Long,
    segments: List<CategoryBreakdownItem>,
    hideAmounts: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surface
    ) {
        Column(
            modifier = Modifier
                .border(1.dp, colors.outline.copy(alpha = 0.45f), MaterialTheme.shapes.extraLarge)
                .padding(FinoraSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 165.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                val trackColor = colors.surfaceVariant
                val fallbackColor = colors.secondary
                Canvas(
                    modifier = Modifier
                        .widthIn(max = 240.dp)
                        .fillMaxWidth()
                        .height(130.dp)
                ) {
                    val stroke = 20.dp.toPx()
                    val diameter = (size.width - stroke).coerceAtLeast(1f)
                    val topLeft = Offset((size.width - diameter) / 2f, stroke / 2f)
                    val arcSize = Size(diameter, diameter)
                    drawArc(
                        color = trackColor,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                    val denom = maxOf(monthlyLimit, totalSpent, 1L).toFloat()
                    var start = 180f
                    for (seg in segments.take(6)) {
                        val sweep = ((seg.amount.toFloat() / denom) * 180f).coerceAtMost(360f - start)
                        if (sweep > 0f) {
                            val segColor = runCatching {
                                Color(android.graphics.Color.parseColor(seg.colorHex))
                            }.getOrElse { fallbackColor }
                            drawArc(
                                color = segColor,
                                startAngle = start,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = stroke, cap = StrokeCap.Butt)
                            )
                            start += sweep
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .padding(top = 68.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "Total Pengeluaran",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant
                    )
                    Text(
                        Formatters.formatIdr(totalSpent, hideAmounts),
                        style = MaterialTheme.typography.headlineMedium.tabularNumeric(),
                        fontWeight = FontWeight.ExtraBold,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (monthlyLimit > 0L) "Batas ${Formatters.formatIdr(monthlyLimit, hideAmounts)}" else "Batas belum diatur",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun FloatingBottomNavigation(
    currentRoute: String,
    onNavigate: (String) -> Unit,
    onQuickAdd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FinoraTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.navigationBars
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
            )
            .padding(horizontal = FinoraSpacing.sm, vertical = FinoraSpacing.sm)
            .testTag("floating_bottom_nav_container")
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, colors.outline.copy(alpha = 0.4f), MaterialTheme.shapes.large)
                .testTag("floating_bottom_nav_bar"),
            shape = MaterialTheme.shapes.large,
            color = colors.surface.copy(alpha = 0.97f),
            tonalElevation = 4.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = FinoraSpacing.xs, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { onNavigate(com.finora.finance.ui.navigation.FinoraRoutes.HOME) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.Rounded.Home,
                        contentDescription = "Beranda",
                        tint = if (currentRoute == com.finora.finance.ui.navigation.FinoraRoutes.HOME) colors.secondary else colors.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { onNavigate(com.finora.finance.ui.navigation.FinoraRoutes.TRANSACTIONS) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ReceiptLong,
                        contentDescription = "Transaksi",
                        tint = if (currentRoute == com.finora.finance.ui.navigation.FinoraRoutes.TRANSACTIONS) colors.secondary else colors.onSurfaceVariant
                    )
                }
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    FilledIconButton(
                        onClick = onQuickAdd,
                        modifier = Modifier.size(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = colors.primary,
                            contentColor = colors.onPrimary
                        )
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Catat Cepat")
                    }
                }
                IconButton(
                    onClick = { onNavigate(com.finora.finance.ui.navigation.FinoraRoutes.BUDGET) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.Rounded.PieChart,
                        contentDescription = "Anggaran",
                        tint = if (currentRoute == com.finora.finance.ui.navigation.FinoraRoutes.BUDGET) colors.secondary else colors.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { onNavigate(com.finora.finance.ui.navigation.FinoraRoutes.REPORTS) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.Rounded.BarChart,
                        contentDescription = "Laporan",
                        tint = if (currentRoute == com.finora.finance.ui.navigation.FinoraRoutes.REPORTS) colors.secondary else colors.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { onNavigate(com.finora.finance.ui.navigation.FinoraRoutes.SETTINGS) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.Rounded.Person,
                        contentDescription = "Profil",
                        tint = if (currentRoute == com.finora.finance.ui.navigation.FinoraRoutes.SETTINGS) colors.secondary else colors.onSurfaceVariant
                    )
                }
            }
        }
    }
}
