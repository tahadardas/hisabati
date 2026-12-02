package com.example.hesabati.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.money.ArabicTextUtils
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun HesabatiCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit
) {
    val borderColor = LocalHesabatiColors.current.cardBorder
    val border = remember(borderColor) { BorderStroke(1.dp, borderColor.copy(alpha = 0.72f)) }
    val cardShape = remember { RoundedCornerShape(18.dp) }
    if (onClick != null) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = cardShape,
            color = containerColor,
            tonalElevation = 1.dp,
            border = border,
            onClick = onClick
        ) {
            Column(modifier = Modifier.padding(16.dp), content = content)
        }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = cardShape,
            color = containerColor,
            tonalElevation = 1.dp,
            border = border
        ) {
            Column(modifier = Modifier.padding(16.dp), content = content)
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.secondary)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (actionLabel != null && onActionClick != null) {
            TextButton(
                onClick = onActionClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
fun StatusBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    containerColor: Color? = null
) {
    val semantic = LocalHesabatiColors.current
    val (bgColor, fgColor) = when {
        containerColor != null -> containerColor to color
        color == semantic.income -> semantic.incomeContainer to semantic.onIncomeContainer
        color == semantic.expense -> semantic.expenseContainer to semantic.onExpenseContainer
        color == semantic.warning -> semantic.warningContainer to semantic.onWarningContainer
        color == semantic.transfer -> semantic.transferContainer to semantic.onTransferContainer
        else -> color.copy(alpha = 0.14f) to color
    }
    Surface(
        modifier = modifier,
        color = bgColor,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = fgColor,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun MetricKpiTile(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    icon: ImageVector? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    HesabatiCard(modifier = modifier, onClick = onClick) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(valueColor.copy(alpha = 0.13f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = valueColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = LocalHesabatiColors.current.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = LocalHesabatiColors.current.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    description: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    HesabatiCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 18.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalHesabatiColors.current.textSecondary,
                textAlign = TextAlign.Center
            )
            if (actionText != null && onAction != null) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = onAction) {
                    Text(actionText)
                }
            }
        }
    }
}

/**
 * Fintech Amount Field with built-in instant math calculator (+, -, *, /) and LTR numeric direction.
 */
@Composable
fun AmountFieldWithCalculator(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    currencyCode: String,
    modifier: Modifier = Modifier,
    testTag: String = "amount_input",
    imeAction: ImeAction = ImeAction.Next
) {
    var showCalc by remember { mutableStateOf(false) }
    var calcExpr by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current

    Column(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = { raw ->
                val cleaned = ArabicTextUtils.normalizeDigitsToEnglish(raw)
                    .filter { it.isDigit() || it == '.' }
                if (cleaned.count { it == '.' } <= 1) onValueChange(cleaned)
            },
            label = { Text("$label ($currencyCode)") },
            textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            shape = RoundedCornerShape(14.dp),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = imeAction
            ),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
                onDone = { focusManager.clearFocus() }
            ),
            trailingIcon = {
                IconButton(onClick = {
                    showCalc = !showCalc
                    if (showCalc && calcExpr.isBlank()) calcExpr = value
                }) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (showCalc) MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Calculate,
                            contentDescription = "حاسبة المبلغ",
                            tint = if (showCalc) MaterialTheme.colorScheme.secondary else LocalHesabatiColors.current.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
        )

        if (showCalc) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                val buttons = remember {
                    listOf(
                        listOf("7", "8", "9", "+"),
                        listOf("4", "5", "6", "-"),
                        listOf("1", "2", "3", "*"),
                        listOf("C", "0", ".", "=")
                    )
                }
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("حاسبة سريعة", style = MaterialTheme.typography.labelLarge)
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = calcExpr.ifBlank { "0" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    buttons.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            row.forEach { key ->
                                FilledTonalButton(
                                    onClick = {
                                        when (key) {
                                            "C" -> calcExpr = ""
                                            "=" -> {
                                                val res = evaluateSimpleExpression(calcExpr)
                                                if (res != null) {
                                                    val plain = res.stripTrailingZeros().toPlainString()
                                                    calcExpr = plain
                                                    onValueChange(plain)
                                                    showCalc = false
                                                }
                                            }
                                            else -> calcExpr += key
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text(key, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

fun evaluateSimpleExpression(expr: String): BigDecimal? {
    val clean = expr.replace(" ", "")
    if (clean.isBlank()) return null
    return runCatching {
        val opIdx = clean.indexOfAny(charArrayOf('+', '-', '*', '/'), startIndex = 1)
        if (opIdx < 0) return BigDecimal(clean)
        val left = BigDecimal(clean.substring(0, opIdx))
        val op = clean[opIdx]
        val right = BigDecimal(clean.substring(opIdx + 1))
        when (op) {
            '+' -> left.add(right)
            '-' -> left.subtract(right).max(BigDecimal.ZERO)
            '*' -> left.multiply(right)
            '/' -> if (right.compareTo(BigDecimal.ZERO) == 0) null else left.divide(right, 2, RoundingMode.HALF_UP)
            else -> null
        }
    }.getOrNull()
}

@Composable
fun ChipSelectorRow(
    items: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val chipShape = remember { RoundedCornerShape(12.dp) }
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items, key = { it.first }) { (key, label) ->
            val selected = key == selectedKey
            FilterChip(
                selected = selected,
                onClick = { onSelect(key) },
                shape = chipShape,
                label = {
                    Text(
                        text = label,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    )
                },
                leadingIcon = if (selected) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null
            )
        }
    }
}

// ======================== NATIVE COMPOSE CANVAS CHARTS (ZERO EXTERNAL BLOAT) ========================

@Immutable
data class DonutSlice(
    val label: String,
    val value: BigDecimal,
    val color: Color
)

private data class PreparedDonutSlice(
    val label: String,
    val color: Color,
    val sweepAngle: Float,
    val percentageLabel: String
)

@Composable
fun DonutAllocationChart(
    slices: List<DonutSlice>,
    centerTitle: String,
    centerValue: String,
    modifier: Modifier = Modifier
) {
    val prepared = remember(slices) {
        val pos = slices.filter { it.value > BigDecimal.ZERO }
        val total = pos.fold(BigDecimal.ZERO) { acc, s -> acc.add(s.value) }
        if (total <= BigDecimal.ZERO) {
            emptyList()
        } else {
            val hundred = BigDecimal(100)
            pos.map { s ->
                val sweep = s.value.divide(total, 6, RoundingMode.HALF_UP).toFloat() * 360f
                val pct = s.value.multiply(hundred).divide(total, 1, RoundingMode.HALF_UP)
                    .stripTrailingZeros().toPlainString()
                PreparedDonutSlice(
                    label = s.label,
                    color = s.color,
                    sweepAngle = sweep.coerceAtLeast(1.5f),
                    percentageLabel = "$pct%"
                )
            }
        }
    }
    if (prepared.isEmpty()) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = LocalHesabatiColors.current.textSecondary)
            Text("لا توجد بيانات كافية للرسم البياني حالياً", style = MaterialTheme.typography.bodyMedium, color = LocalHesabatiColors.current.textSecondary)
        }
        return
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier.size(128.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
                var startAngle = -90f
                val stroke = Stroke(width = 22.dp.toPx(), cap = StrokeCap.Butt)
                prepared.forEach { slice ->
                    drawArc(
                        color = slice.color,
                        startAngle = startAngle,
                        sweepAngle = slice.sweepAngle,
                        useCenter = false,
                        style = stroke,
                        size = Size(size.width, size.height),
                        topLeft = Offset.Zero
                    )
                    startAngle += slice.sweepAngle
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(centerTitle, style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                Text(centerValue, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            prepared.take(5).forEach { slice ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(slice.color))
                        Text(slice.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(slice.percentageLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun IncomeExpenseBarChart(
    income: BigDecimal,
    expense: BigDecimal,
    incomeLabel: String,
    expenseLabel: String,
    modifier: Modifier = Modifier
) {
    val semantic = LocalHesabatiColors.current
    val maxVal = income.max(expense).max(BigDecimal.ONE)
    val incFrac = income.divide(maxVal, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
    val expFrac = expense.divide(maxVal, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الدخل الشهري", style = MaterialTheme.typography.bodySmall)
                Text(incomeLabel, style = MaterialTheme.typography.labelLarge, color = semantic.income, fontWeight = FontWeight.Bold)
            }
            LinearProgressIndicator(
                progress = { incFrac },
                modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(6.dp)),
                color = semantic.income,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("المصاريف الشهرية", style = MaterialTheme.typography.bodySmall)
                Text(expenseLabel, style = MaterialTheme.typography.labelLarge, color = semantic.expense, fontWeight = FontWeight.Bold)
            }
            LinearProgressIndicator(
                progress = { expFrac },
                modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(6.dp)),
                color = semantic.expense,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
    }
}
