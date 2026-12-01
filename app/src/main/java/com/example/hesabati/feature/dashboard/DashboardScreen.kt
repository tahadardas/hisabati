package com.example.hesabati.feature.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.InsightSeverity
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.viewmodel.DashboardUiState
import com.example.hesabati.viewmodel.HesabatiViewModel
import java.math.BigDecimal

@Composable
fun DashboardScreen(
    uiState: DashboardUiState,
    savedDraftSummary: String? = null,
    viewModel: HesabatiViewModel,
    listState: LazyListState = rememberLazyListState(),
    onQuickAction: (TransactionType) -> Unit,
    onResumeDraft: () -> Unit = {},
    onNavigateTab: (Int) -> Unit,
    onNavigateSubRoute: (String) -> Unit,
    onOpenDebts: (DebtDirection?) -> Unit = { onNavigateTab(3) },
    onSelectTransaction: (FinancialTransactionEntity) -> Unit
) {
    val semantic = LocalHesabatiColors.current
    val cur = uiState.evalCurrency
    val arDigits = uiState.useArabicDigits
    val hide = uiState.hideBalances
    fun fmt(v: BigDecimal, c: String = cur) = MoneyFormatter.format(v, c, arDigits, hide)

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF0C342C), HesabatiPalette.EmeraldDeep, Color(0xFF176654))
                        )
                    )
                    .drawBehind {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(HesabatiPalette.AccentGold.copy(alpha = 0.22f), Color.Transparent),
                                center = Offset(size.width * 0.12f, size.height * 0.15f),
                                radius = size.width * 0.45f
                            ),
                            center = Offset(size.width * 0.12f, size.height * 0.15f),
                            radius = size.width * 0.45f
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color(0xFF4BE0BA).copy(alpha = 0.14f), Color.Transparent),
                                center = Offset(size.width * 0.88f, size.height * 0.85f),
                                radius = size.width * 0.4f
                            ),
                            center = Offset(size.width * 0.88f, size.height * 0.85f),
                            radius = size.width * 0.4f
                        )
                    }
                    .padding(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "حساباتي",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = HesabatiPalette.AccentGold,
                                    fontWeight = FontWeight.Bold
                                )
                                uiState.activeFiscalYear?.label?.takeIf { it.isNotBlank() }?.let { fy ->
                                    Surface(
                                        color = Color.White.copy(alpha = 0.13f),
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text(
                                            text = fy,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White.copy(alpha = 0.9f),
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "صافي الثروة الشخصية المقوّمة بـ $cur",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.78f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(
                                onClick = { viewModel.toggleHideBalances() },
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.12f),
                                modifier = Modifier.size(40.dp).testTag("toggle_hide_balances")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (hide) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = "إخفاء أو إظهار الأرصدة",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Surface(
                                onClick = { onNavigateSubRoute("daily_closing") },
                                shape = CircleShape,
                                color = HesabatiPalette.AccentGold.copy(alpha = 0.18f),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.FactCheck,
                                        contentDescription = "الإغلاق اليومي",
                                        tint = HesabatiPalette.AccentGold,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = fmt(uiState.netWorth),
                            style = MaterialTheme.typography.displaySmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("dashboard_net_worth")
                        )
                    }

                    if (!uiState.isValuationComplete || uiState.missingRateCurrencies.isNotEmpty()) {
                        Surface(
                            color = HesabatiPalette.Warning.copy(alpha = 0.28f),
                            shape = RoundedCornerShape(12.dp),
                            onClick = { onNavigateSubRoute("exchange_rates") }
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.Warning, contentDescription = null, tint = HesabatiPalette.AccentGold, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = "تقييم غير مكتمل — أضف سعر الصرف اليدوي لـ: ${uiState.missingRateCurrencies.joinToString("، ")}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                if (uiState.unconvertedBalances.isNotEmpty()) {
                                    val unconvText = uiState.unconvertedBalances.entries.joinToString(" • ") { (c, amt) ->
                                        fmt(amt, c)
                                    }
                                    Text(
                                        text = "أرصدة غير محوّلة: $unconvText",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.9f)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            color = Color.White.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text("المتاح للصرف الشخصي", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.74f))
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = fmt(uiState.availableToSpend),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = Color(0xFF9AF0D9),
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Surface(
                            color = Color.White.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text("إجمالي النقد الشخصي", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.74f))
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = fmt(uiState.personalCash),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        savedDraftSummary?.let { summary ->
            item(key = "saved_draft_banner") {
                SavedDraftResumeCard(
                    draftSummary = summary,
                    onResume = onResumeDraft,
                    onDiscard = { viewModel.clearTransactionDraft(showToast = true) }
                )
            }
        }

        item(key = "quick_actions") {
            SectionHeader(title = "إدخال سريع خلال 5 ثوانٍ")
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "qa_lent") { QuickActionPill("أقرضتُ (لي)", Icons.Filled.CallMade, semantic.income) { onOpenDebts(DebtDirection.LENT) } }
                item(key = "qa_borrowed") { QuickActionPill("اقترضتُ (عليّ)", Icons.Filled.Gavel, semantic.expense) { onOpenDebts(DebtDirection.BORROWED) } }
                item(key = "qa_col") { QuickActionPill("قبض زبون", Icons.Filled.CallReceived, semantic.income) { onQuickAction(TransactionType.CUSTOMER_COLLECTION) } }
                item(key = "qa_cexp") { QuickActionPill("مصروف شركة", Icons.Filled.BusinessCenter, semantic.expense) { onQuickAction(TransactionType.COMPANY_EXPENSE) } }
                item(key = "qa_pexp") { QuickActionPill("مصروف شخصي", Icons.Filled.ShoppingBag, semantic.warning) { onQuickAction(TransactionType.PERSONAL_EXPENSE) } }
                item(key = "qa_adv") { QuickActionPill("استلام سلفة", Icons.Filled.AccountBalanceWallet, semantic.transfer) { onQuickAction(TransactionType.COMPANY_ADVANCE) } }
                item(key = "qa_handover") { QuickActionPill("تسليم محاسب", Icons.Filled.Handshake, HesabatiPalette.EmeraldDeep) { onQuickAction(TransactionType.CASH_HANDOVER) } }
                item(key = "qa_transfer") { QuickActionPill("تحويل محفظة", Icons.Filled.SwapHoriz, semantic.transfer) { onQuickAction(TransactionType.WALLET_TRANSFER) } }
                item(key = "qa_salary") { QuickActionPill("استلام راتب", Icons.Filled.Payments, semantic.income) { onQuickAction(TransactionType.SALARY) } }
            }
        }

        if (uiState.wallets.isNotEmpty()) {
            item(key = "wallets_currency_strip") {
                SectionHeader(
                    title = "حساباتك وعملة كل حساب",
                    actionLabel = "إدارة المحافظ",
                    onActionClick = { onNavigateTab(3) }
                )
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(uiState.wallets, key = { it.wallet.id }) { ws ->
                        val wCur = ws.wallet.defaultCurrencyCode
                        val wBal = ws.totalsByCurrency[wCur] ?: BigDecimal.ZERO
                        val borderColor = semantic.cardBorder
                        val cardBorder = remember(borderColor) { androidx.compose.foundation.BorderStroke(1.dp, borderColor) }
                        Surface(
                            onClick = { onNavigateTab(3) },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = cardBorder,
                            modifier = Modifier.widthIn(min = 164.dp, max = 220.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = ws.wallet.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    StatusBadge(text = wCur, color = semantic.gold)
                                }
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = fmt(wBal, wCur),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.Lock,
                                        contentDescription = null,
                                        tint = semantic.textSecondary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "مقفل على عملة $wCur",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = semantic.textSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "kpi_tiles") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricKpiTile(
                        label = "أموال الشركات بعهدتي",
                        value = fmt(uiState.totalCompanyFundsInCustody),
                        valueColor = semantic.transfer,
                        icon = Icons.Filled.Domain,
                        subtitle = "مستقلة عن ثروتي",
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigateTab(2) }
                    )
                    MetricKpiTile(
                        label = "تسويات ومصاريف معلقة",
                        value = fmt(uiState.totalPendingSettlements),
                        valueColor = semantic.warning,
                        icon = Icons.Filled.PendingActions,
                        subtitle = "بانتظار المحاسب",
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigateTab(2) }
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricKpiTile(
                        label = "المدخرات المخصصة",
                        value = fmt(uiState.totalSavingsAllocated),
                        valueColor = semantic.income,
                        icon = Icons.Filled.Savings,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigateTab(3) }
                    )
                    MetricKpiTile(
                        label = "الديون والإثبات القانوني",
                        value = fmt(uiState.totalPersonalReceivables.subtract(uiState.totalPersonalLiabilities)),
                        valueColor = if (uiState.totalPersonalReceivables >= uiState.totalPersonalLiabilities) semantic.income else semantic.expense,
                        icon = Icons.Filled.Gavel,
                        subtitle = "لي ${fmt(uiState.totalPersonalReceivables)} | عليّ ${fmt(uiState.totalPersonalLiabilities)}",
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenDebts(null) }
                    )
                }
            }
        }

        item {
            HesabatiCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ملخص اليوم", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    StatusBadge(
                        text = if (uiState.unresolvedConflictsCount == 0) "سجل متوازن" else "${uiState.unresolvedConflictsCount} تعارض للمراجعة",
                        color = if (uiState.unresolvedConflictsCount == 0) semantic.income else semantic.warning
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("دخل اليوم", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                        Text(fmt(uiState.todayIncome), style = MaterialTheme.typography.titleSmall, color = semantic.income, fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("مصروف اليوم", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                        Text(fmt(uiState.todayExpense), style = MaterialTheme.typography.titleSmall, color = semantic.expense, fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("مقبوضات زبائن", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                        Text("${uiState.todayCollectionsCount} عملية", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (uiState.insights.isNotEmpty()) {
            item {
                SectionHeader(title = "تنبيهات وذكاء مالي محلي (${uiState.insights.size})")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.insights.take(4).forEach { insight ->
                        val color = when (insight.severity) {
                            InsightSeverity.CRITICAL -> semantic.expense
                            InsightSeverity.WARNING -> semantic.warning
                            InsightSeverity.INFO -> semantic.transfer
                        }
                        HesabatiCard(
                            onClick = {
                                when (insight.actionRoute) {
                                    "companies" -> onNavigateTab(2)
                                    "personal" -> onNavigateTab(3)
                                    null -> Unit
                                    else -> onNavigateSubRoute(insight.actionRoute)
                                }
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(color.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Filled.NotificationsActive, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(insight.titleAr, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    Text(insight.messageAr, style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            SectionHeader(title = "المؤشرات والرسوم البيانية")
            HesabatiCard {
                IncomeExpenseBarChart(
                    income = uiState.monthlyIncome,
                    expense = uiState.monthlyExpense,
                    incomeLabel = fmt(uiState.monthlyIncome),
                    expenseLabel = fmt(uiState.monthlyExpense)
                )
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(14.dp))
                Text("توزيع الأصول الشخصية", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                val goldVal = uiState.goldSummary?.let { it.estimatedMarketValue ?: it.totalCostBasis } ?: BigDecimal.ZERO
                val assetSlices = remember(uiState.availableToSpend, uiState.totalSavingsAllocated, goldVal, uiState.totalPersonalReceivables, semantic) {
                    listOf(
                        DonutSlice("نقد متاح", uiState.availableToSpend, semantic.income),
                        DonutSlice("مدخرات مخصصة", uiState.totalSavingsAllocated, semantic.transfer),
                        DonutSlice("أصول الذهب", goldVal, semantic.gold),
                        DonutSlice("مستحقات لي", uiState.totalPersonalReceivables, semantic.warning)
                    )
                }
                DonutAllocationChart(
                    slices = assetSlices,
                    centerTitle = "الأصول",
                    centerValue = cur
                )
            }
        }

        if (uiState.budgets.isNotEmpty()) {
            item {
                SectionHeader(title = "موازنات الشهر", actionLabel = "إدارة", onActionClick = { onNavigateTab(3) })
                HesabatiCard {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        uiState.budgets.take(3).forEach { bp ->
                            val barColor = if (bp.isExceeded) semantic.expense else if (bp.ratio >= 0.8f) semantic.warning else semantic.income
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(bp.budget.categoryNameAr, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${fmt(bp.spent, bp.budget.currencyCode)} / ${fmt(bp.budget.allocatedAmount, bp.budget.currencyCode)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = barColor
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { bp.ratio.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                                    color = barColor,
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            SectionHeader(title = "آخر الحركات المالية", actionLabel = "عرض الكل", onActionClick = { onNavigateTab(1) })
        }

        if (uiState.recentTransactions.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Filled.ReceiptLong,
                    title = "لا توجد حركات مالية بعد",
                    description = "ابدأ بتسجيل أول حركة مالية (قبض، سلفة، مصروف، راتب) خلال 5 ثوانٍ من زر الإضافة.",
                    actionText = "تسجيل أول حركة",
                    onAction = { onQuickAction(TransactionType.PERSONAL_EXPENSE) }
                )
            }
        } else {
            items(uiState.recentTransactions.take(6), key = { it.id }) { tx ->
                TransactionRowCard(
                    tx = tx,
                    useArabicDigits = arDigits,
                    hideBalances = hide,
                    onClick = { onSelectTransaction(tx) }
                )
            }
        }
    }
}

@Composable
private fun QuickActionPill(
    label: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit
) {
    val cardBorderColor = LocalHesabatiColors.current.cardBorder
    val pillBorder = remember(cardBorderColor) { androidx.compose.foundation.BorderStroke(1.dp, cardBorderColor.copy(alpha = 0.75f)) }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        border = pillBorder,
        modifier = Modifier.defaultMinSize(minWidth = 92.dp, minHeight = 76.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(color.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
fun TransactionRowCard(
    tx: FinancialTransactionEntity,
    useArabicDigits: Boolean,
    hideBalances: Boolean,
    onClick: () -> Unit
) {
    val semantic = LocalHesabatiColors.current
    val (accent, sign) = when (tx.transactionType) {
        TransactionType.SALARY, TransactionType.BONUS, TransactionType.PERSONAL_INCOME,
        TransactionType.COMPANY_ADVANCE, TransactionType.CUSTOMER_COLLECTION,
        TransactionType.REIMBURSEMENT, TransactionType.LOAN_RECEIVED_BACK,
        TransactionType.BORROWING, TransactionType.GOLD_SALE, TransactionType.OPENING_BALANCE -> semantic.income to "+"
        TransactionType.WALLET_TRANSFER, TransactionType.FX_BUY, TransactionType.FX_SELL,
        TransactionType.ADVANCE_SETTLEMENT, TransactionType.COLLECTION_SETTLEMENT -> semantic.transfer to ""
        TransactionType.REVERSAL -> semantic.warning to "↺ "
        else -> semantic.expense to "-"
    }

    HesabatiCard(onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.13f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (tx.transactionType.isCompanyRelated) Icons.Filled.Business else Icons.Filled.AccountBalanceWallet,
                        contentDescription = tx.transactionType.labelAr,
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = tx.transactionType.labelAr,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (tx.status == TransactionStatus.REVERSED) {
                            StatusBadge("معكوس", semantic.warning)
                        }
                    }
                    Text(
                        text = tx.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${tx.documentNumber} • ${ReportingEngine.formatDateArabic(tx.transactionDateEpochMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.textSecondary
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = "$sign${MoneyFormatter.format(tx.amount, tx.currencyCode, useArabicDigits, hideBalances)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
            }
        }
    }
}
