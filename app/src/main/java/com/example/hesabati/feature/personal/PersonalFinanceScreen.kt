package com.example.hesabati.feature.personal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.*
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.smart.GoldValuationEngine
import com.example.hesabati.core.smart.SmartSalaryAllocationEngine
import com.example.hesabati.data.LedgerPostingService
import com.example.hesabati.data.OperationRequestIdentity
import com.example.hesabati.viewmodel.DebtUiState
import com.example.hesabati.viewmodel.GoldPortfolioUiState
import com.example.hesabati.viewmodel.HesabatiViewModel
import com.example.hesabati.viewmodel.PersonalFinanceUiState
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

@Composable
fun PersonalFinanceScreen(
    personalState: PersonalFinanceUiState,
    goldState: GoldPortfolioUiState,
    debtState: DebtUiState,
    monthlyExpense: BigDecimal,
    viewModel: HesabatiViewModel,
    listState: LazyListState = rememberLazyListState(),
    onQuickAction: (TransactionType) -> Unit,
    initialTab: Int? = null,
    onConsumeInitialTab: () -> Unit = {},
    initialDebtDirection: DebtDirection? = null,
    onConsumeInitialDebtDirection: () -> Unit = {}
) {
    var selectedTab by remember { mutableIntStateOf(initialTab ?: 0) }

    LaunchedEffect(initialTab) {
        if (initialTab != null) {
            selectedTab = initialTab
            onConsumeInitialTab()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column {
                Text(
                    text = "أموالي وإدارة الثروة",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
                ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 12.dp) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("المحافظ الهجينة") })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("الراتب الذكي") })
                    Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("الموازنات والمدخرات") })
                    Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("الذهب") })
                    Tab(selected = selectedTab == 4, onClick = { selectedTab = 4 }, text = { Text("الديون والإثبات") })
                }
            }
        }

        when (selectedTab) {
            0 -> HybridWalletsTab(personalState, viewModel, listState, onQuickAction)
            1 -> SmartSalaryTab(personalState, debtState.debts, monthlyExpense, viewModel)
            2 -> BudgetsAndSavingsTab(personalState, viewModel)
            3 -> GoldPortfolioTab(goldState, viewModel)
            4 -> DebtsAndProjectsTab(
                debtState = debtState,
                projects = personalState.projects,
                projectSpendByCurrency = personalState.projectSpendByCurrency,
                viewModel = viewModel,
                initialDebtDirection = initialDebtDirection,
                onConsumeInitialDebtDirection = onConsumeInitialDebtDirection
            )
        }
    }
}

@Composable
private fun HybridWalletsTab(
    uiState: PersonalFinanceUiState,
    viewModel: HesabatiViewModel,
    listState: LazyListState,
    onQuickAction: (TransactionType) -> Unit
) {
    var showAddWallet by remember { mutableStateOf(false) }
    var walletToEditCurrency by remember { mutableStateOf<WalletEntity?>(null) }
    val semantic = LocalHesabatiColors.current
    fun fmt(v: BigDecimal, cur: String) = MoneyFormatter.format(v, cur, uiState.useArabicDigits, uiState.hideBalances)

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text(
                        text = "نظام تعدد العملات الصارم: لكل محفظة أو صندوق عملة واحدة ثابتة ولا يقبل أي قيود إلا بعملته.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showAddWallet = true }, modifier = Modifier.weight(1f).testTag("add_wallet_button")) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("محفظة / حساب جديد")
                }
                OutlinedButton(onClick = { onQuickAction(TransactionType.WALLET_TRANSFER) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("تحويل محافظ")
                }
            }
        }

        items(uiState.wallets, key = { it.wallet.id }) { ws ->
            val walletCurObj = uiState.currencies.firstOrNull { it.code.equals(ws.wallet.defaultCurrencyCode, true) }
            val walletCurLabel = walletCurObj?.let { "${it.code} • ${it.nameAr}" } ?: ws.wallet.defaultCurrencyCode
            val walletBalance = ws.totalsByCurrency[ws.wallet.defaultCurrencyCode] ?: BigDecimal.ZERO
            HesabatiCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(ws.wallet.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(ws.wallet.walletType.labelAr, style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusBadge(
                            text = ws.wallet.defaultCurrencyCode,
                            color = semantic.gold
                        )
                        StatusBadge(
                            ws.wallet.accessMode.labelAr,
                            if (ws.wallet.accessMode == WalletAccessMode.SHARED) semantic.transfer else semantic.income
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = semantic.textSecondary, modifier = Modifier.size(14.dp))
                        Text(
                            text = "عملة الحساب: $walletCurLabel (مقفل على عملته)",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.textSecondary
                        )
                    }
                    IconButton(
                        onClick = { walletToEditCurrency = ws.wallet },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Filled.CurrencyExchange,
                            contentDescription = "تغيير عملة الحساب غير المستخدم",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (ws.totalsByCurrency.isEmpty()) {
                    Text("الرصيد الحالي: ${fmt(walletBalance, ws.wallet.defaultCurrencyCode)}", style = MaterialTheme.typography.bodyMedium, color = semantic.textSecondary)
                } else {
                    Text("الإجمالي الفعلي للمحفظة (مشتق تلقائياً من الملكيات):", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                    ws.totalsByCurrency.forEach { (cur, total) ->
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(fmt(total, cur), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text("توزيع الملكيات داخل المحفظة:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    ws.ownerSlices.forEach { slice ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(slice.ownerName, style = MaterialTheme.typography.bodySmall, color = if (slice.isPersonal) semantic.income else semantic.transfer)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(fmt(slice.balance, slice.currencyCode), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddWallet) {
        var name by remember { mutableStateOf("") }
        var type by remember { mutableStateOf(WalletType.POCKET_CASH) }
        var mode by remember { mutableStateOf(WalletAccessMode.SHARED) }
        var cur by remember { mutableStateOf(uiState.evalCurrency) }
        AlertDialog(
            onDismissRequest = { showAddWallet = false },
            title = { Text("إنشاء محفظة / حساب بعملة محددة") },
            text = {
                val focusManager = LocalFocusManager.current
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("اسم الحساب / المحفظة") },
                        placeholder = { Text("مثال: صندوق الجيب ($cur)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() })
                    )
                    Text("عملة الحساب (ثابتة — لا يقبل قيوداً إلا بها):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    ChipSelectorRow(uiState.currencies.map { it.code to "${it.code} (${it.symbol})" }, cur, { cur = it })
                    Text("نوع الملكية:", style = MaterialTheme.typography.labelMedium)
                    ChipSelectorRow(WalletAccessMode.entries.map { it.name to it.labelAr }, mode.name, { mode = WalletAccessMode.valueOf(it) })
                    Text("نوع المحفظة:", style = MaterialTheme.typography.labelMedium)
                    ChipSelectorRow(WalletType.entries.map { it.name to it.labelAr }, type.name, { type = WalletType.valueOf(it) })
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val finalName = name.trim().ifBlank { "صندوق $cur" }
                        viewModel.runSafely("تم إنشاء المحفظة «$finalName» بعملة $cur") {
                            viewModel.repository.createWallet(finalName, type, mode, cur, listOf(PERSONAL_OWNER_ID))
                        }
                        showAddWallet = false
                    }
                ) { Text("إنشاء") }
            },
            dismissButton = { TextButton(onClick = { showAddWallet = false }) { Text("إلغاء") } }
        )
    }

    walletToEditCurrency?.let { wallet ->
        var newCur by remember(wallet.id) { mutableStateOf(wallet.defaultCurrencyCode) }
        AlertDialog(
            onDismissRequest = { walletToEditCurrency = null },
            title = { Text("عملة الحساب — ${wallet.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "عملة هذا الحساب الحالية: ${wallet.defaultCurrencyCode}. يمكن تعديل العملة فقط إذا لم تُرحّل أي قيود على هذا الحساب بعد.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    ChipSelectorRow(uiState.currencies.map { it.code to "${it.code} (${it.symbol})" }, newCur, { newCur = it })
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.runSafely("تم تحديث عملة «${wallet.name}» إلى $newCur") {
                        viewModel.repository.updateWalletCurrencyIfUnused(wallet.id, newCur)
                    }
                    walletToEditCurrency = null
                }) { Text("حفظ العملة") }
            },
            dismissButton = { TextButton(onClick = { walletToEditCurrency = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
private fun SmartSalaryTab(
    uiState: PersonalFinanceUiState,
    debts: List<DebtEntity>,
    monthlyExpense: BigDecimal,
    viewModel: HesabatiViewModel
) {
    val cur = uiState.evalCurrency
    val semantic = LocalHesabatiColors.current
    var salaryInput by remember { mutableStateOf("1000") }
    var daysLeft by remember { mutableStateOf("30") }
    var livingEstimate by remember { mutableStateOf("350") }
    var strategy by remember { mutableStateOf(SalaryStrategy.BALANCED) }
    var showAddObligation by remember { mutableStateOf(false) }
    var editingObligation by remember { mutableStateOf<RecurringObligationEntity?>(null) }
    var deletingObligation by remember { mutableStateOf<RecurringObligationEntity?>(null) }

    val salaryBd = salaryInput.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO } ?: BigDecimal.ONE
    val dueDebts = remember(debts, cur) {
        debts
            .filter { (it.direction == DebtDirection.BORROWED || it.direction == DebtDirection.COMPANY_PAYABLE) && it.status != DebtStatus.PAID && it.currencyCode.equals(cur, true) }
            .fold(BigDecimal.ZERO) { a, d -> a.add(d.remainingAmount.divide(BigDecimal(d.installmentCount.coerceAtLeast(1)), 2, RoundingMode.HALF_UP)) }
    }

    val emergencyGoal = uiState.savingGoals.firstOrNull { it.isEmergencyFund }
    val plan = remember(salaryBd, daysLeft, livingEstimate, strategy, uiState.obligations, dueDebts, uiState.savingGoals, monthlyExpense) {
        SmartSalaryAllocationEngine.computePlan(
            SmartSalaryAllocationEngine.SalaryAllocationInput(
                salaryAmount = salaryBd,
                currencyCode = cur,
                daysUntilNextSalary = daysLeft.toIntOrNull()?.coerceAtLeast(1) ?: 30,
                fixedObligations = uiState.obligations.filter { !it.isIncomeTemplate }.map {
                    SmartSalaryAllocationEngine.ObligationInput(it.id, it.title, it.amount, it.isEssential)
                },
                dueDebtsTotal = dueDebts,
                essentialLivingEstimate = livingEstimate.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                historicalMonthlyAverageSpend = monthlyExpense,
                emergencyFundTarget = emergencyGoal?.targetAmount ?: salaryBd.multiply(BigDecimal(3)),
                emergencyFundCurrent = emergencyGoal?.allocatedAmount ?: BigDecimal.ZERO,
                savingGoals = uiState.savingGoals.filter { !it.isEmergencyFund }.map {
                    SmartSalaryAllocationEngine.SavingGoalInput(it.id, it.name, it.targetAmount, it.allocatedAmount, it.monthlyContribution, it.priority)
                },
                strategy = strategy
            )
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HesabatiCard {
                Text("محرك توزيع الراتب الذكي (محلي 100%)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                AmountFieldWithCalculator(salaryInput, { salaryInput = it }, "الراتب المقبوض فعلياً", cur, testTag = "smart_salary_input")
                Spacer(Modifier.height(8.dp))
                val focusManager = LocalFocusManager.current
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = daysLeft,
                        onValueChange = { if (it.all(Char::isDigit)) daysLeft = it },
                        label = { Text("الأيام للراتب القادم") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = livingEstimate,
                        onValueChange = { if (it.all { c -> c.isDigit() || c == '.' }) livingEstimate = it },
                        label = { Text("المعيشة الأساسية") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(10.dp))
                ChipSelectorRow(
                    items = SalaryStrategy.entries.map { it.name to it.labelAr },
                    selectedKey = strategy.name,
                    onSelect = { strategy = SalaryStrategy.valueOf(it) }
                )
            }
        }

        item {
            if (plan.isDeficit) {
                HesabatiCard(containerColor = semantic.expense.copy(alpha = 0.1f)) {
                    Text("تحذير عجز مالي: ${MoneyFormatter.format(plan.deficitAmount, cur)}", style = MaterialTheme.typography.titleMedium, color = semantic.expense, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text("الالتزامات غير المغطاة: ${plan.uncoveredObligations.joinToString("، ")}", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricKpiTile("المصروف اليومي الآمن", MoneyFormatter.format(plan.dailySpendableAllowance, cur), semantic.income, modifier = Modifier.weight(1f))
                    MetricKpiTile("نسبة الادخار والاستثمار", "${plan.savingsRatePercent}%", semantic.transfer, modifier = Modifier.weight(1f))
                }
            }
        }

        items(plan.buckets) { bucket ->
            HesabatiCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${bucket.tierOrder}. ${bucket.titleAr}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    StatusBadge("${bucket.percentageOfSalary}%", semantic.income)
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(MoneyFormatter.format(bucket.amount, cur), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(4.dp))
                Text(bucket.explanationAr, style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
            }
        }

        item {
            SectionHeader("الالتزامات الثابتة والعمليات المتكررة", actionLabel = "+ إضافة التزام", onActionClick = { showAddObligation = true })
        }
        items(uiState.obligations, key = { it.id }) { ob ->
            HesabatiCard(onClick = { editingObligation = ob }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(ob.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                if (ob.isEssential) {
                                    StatusBadge("أساسي", semantic.warning)
                                }
                            }
                            Text(
                                "يوم ${ob.dayOfMonth} من كل شهر • ${MoneyFormatter.format(ob.amount, ob.currencyCode, uiState.useArabicDigits)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.textSecondary
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { editingObligation = ob },
                                modifier = Modifier.testTag("edit_obligation_${ob.id}")
                            ) {
                                Icon(Icons.Filled.Edit, contentDescription = "تعديل الالتزام", tint = MaterialTheme.colorScheme.primary)
                            }
                            IconButton(
                                onClick = { deletingObligation = ob },
                                modifier = Modifier.testTag("delete_obligation_${ob.id}")
                            ) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "حذف الالتزام", tint = semantic.expense)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                val matchingWallet = uiState.wallets.firstOrNull {
                                    it.wallet.defaultCurrencyCode.equals(ob.currencyCode, ignoreCase = true)
                                }?.wallet
                                if (matchingWallet == null) {
                                    viewModel.showMessage("لا توجد محفظة بعملة ${ob.currencyCode}. أنشئ محفظة بعملة ${ob.currencyCode} أولاً.")
                                    return@FilledTonalButton
                                }
                                viewModel.runSafely("تم تسجيل الالتزام كحركة مالية فعلية") {
                                    viewModel.repository.postPersonalExpense(
                                        matchingWallet.id, ob.amount, ob.currencyCode, ob.categoryId, description = "تنفيذ التزام: ${ob.title}"
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("تنفيذ فعلي")
                        }
                        OutlinedButton(
                            onClick = { editingObligation = ob },
                            modifier = Modifier.weight(0.7f)
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("تعديل")
                        }
                    }
                }
            }
        }
    }

    if (showAddObligation || editingObligation != null) {
        val existing = editingObligation
        val expenseCats = remember(uiState.categories) { uiState.categories.filter { !it.isIncome } }
        var title by remember(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
        var amt by remember(existing?.id) { mutableStateOf(existing?.amount?.stripTrailingZeros()?.toPlainString().orEmpty()) }
        var obCurrency by remember(existing?.id) { mutableStateOf(existing?.currencyCode ?: cur) }
        var day by remember(existing?.id) { mutableStateOf((existing?.dayOfMonth ?: 1).toString()) }
        var selectedCatId by remember(existing?.id) { mutableStateOf(existing?.categoryId.orEmpty()) }
        var isEssential by remember(existing?.id) { mutableStateOf(existing?.isEssential ?: true) }

        AlertDialog(
            onDismissRequest = {
                showAddObligation = false
                editingObligation = null
            },
            title = { Text(if (existing == null) "إضافة التزام شهري ثابت" else "تعديل الالتزام الثابت") },
            text = {
                val focusManager = LocalFocusManager.current
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (existing != null) {
                        Text(
                            "تعديل الالتزام يطبّق على الأشهر القادمة وخطة الراتب الذكي دون تغيير الحركات المنفّذة سابقاً.",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.textSecondary
                        )
                    }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("الالتزام (إيجار، فواتير...)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.fillMaxWidth().testTag("obligation_title_input")
                    )
                    AmountFieldWithCalculator(amt, { amt = it }, "المبلغ الشهري", obCurrency, imeAction = ImeAction.Next, testTag = "obligation_amount_input")
                    Text("العملة", style = MaterialTheme.typography.labelMedium)
                    ChipSelectorRow(
                        items = uiState.currencies.map { it.code to "${it.code} (${it.symbol})" },
                        selectedKey = obCurrency,
                        onSelect = { obCurrency = it }
                    )
                    OutlinedTextField(
                        value = day,
                        onValueChange = { if (it.all(Char::isDigit)) day = it },
                        label = { Text("يوم الاستحقاق (1-28)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("obligation_day_input")
                    )
                    if (expenseCats.isNotEmpty()) {
                        Text("التصنيف (اختياري)", style = MaterialTheme.typography.labelMedium)
                        ChipSelectorRow(
                            items = listOf("" to "بدون تصنيف") + expenseCats.map { it.id to it.nameAr },
                            selectedKey = selectedCatId,
                            onSelect = { selectedCatId = it }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isEssential, onCheckedChange = { isEssential = it })
                        Text("التزام أساسي ضروري")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val bd = amt.toBigDecimalOrNull() ?: BigDecimal.ZERO
                        if (title.isNotBlank() && bd > BigDecimal.ZERO) {
                            val entity = if (existing != null) {
                                existing.copy(
                                    title = title.trim(),
                                    categoryId = selectedCatId.ifBlank { null },
                                    amount = bd,
                                    currencyCode = obCurrency,
                                    dayOfMonth = (day.toIntOrNull() ?: existing.dayOfMonth).coerceIn(1, 28),
                                    isEssential = isEssential
                                )
                            } else {
                                RecurringObligationEntity(
                                    title = title.trim(),
                                    categoryId = selectedCatId.ifBlank { null },
                                    amount = bd,
                                    currencyCode = obCurrency,
                                    dayOfMonth = (day.toIntOrNull() ?: 1).coerceIn(1, 28),
                                    isEssential = isEssential
                                )
                            }
                            viewModel.runSafely(if (existing == null) "تم حفظ الالتزام الثابت" else "تم تحديث الالتزام الثابت بنجاح") {
                                viewModel.repository.upsertObligation(entity)
                            }
                            showAddObligation = false
                            editingObligation = null
                        } else {
                            viewModel.showMessage("يرجى إدخال اسم الالتزام ومبلغ صحيح")
                        }
                    },
                    modifier = Modifier.testTag("obligation_save_button")
                ) { Text(if (existing == null) "حفظ" else "حفظ التعديل") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAddObligation = false
                    editingObligation = null
                }) { Text("إلغاء") }
            }
        )
    }

    deletingObligation?.let { ob ->
        AlertDialog(
            onDismissRequest = { deletingObligation = null },
            title = { Text("حذف الالتزام الثابت") },
            text = { Text("هل تريد حذف \"${ob.title}\" من قائمة الالتزامات الثابتة؟ لن تتأثر أي حركات سابقة تم تنفيذها.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.runSafely("تم حذف الالتزام الثابت") {
                            viewModel.repository.deleteObligation(ob.id)
                        }
                        deletingObligation = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = semantic.expense)
                ) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { deletingObligation = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
private fun BudgetsAndSavingsTab(
    uiState: PersonalFinanceUiState,
    viewModel: HesabatiViewModel
) {
    val semantic = LocalHesabatiColors.current
    val cur = uiState.evalCurrency
    var showAddBudget by remember { mutableStateOf(false) }
    var showAddGoal by remember { mutableStateOf(false) }
    var goalToAdjust by remember { mutableStateOf<Pair<SavingGoalEntity, Boolean>?>(null) } // true = allocate, false = release

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SectionHeader("أظرف الموازنات الشهرية", actionLabel = "+ موازنة", onActionClick = { showAddBudget = true })
        }
        if (uiState.budgets.isEmpty()) {
            item { EmptyStateCard(Icons.Filled.PieChart, "لا توجد موازنات شهرية", "خصص سقفاً شهرياً لكل تصنيف لضبط الإنفاق.", "إضافة موازنة", { showAddBudget = true }) }
        } else {
            items(uiState.budgets, key = { it.budget.id }) { bp ->
                val color = if (bp.isExceeded) semantic.expense else if (bp.ratio >= 0.8f) semantic.warning else semantic.income
                HesabatiCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(bp.budget.categoryNameAr, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("${MoneyFormatter.format(bp.spent, bp.budget.currencyCode)} / ${MoneyFormatter.format(bp.budget.allocatedAmount, bp.budget.currencyCode)}", style = MaterialTheme.typography.labelMedium, color = color)
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { bp.ratio.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = color
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("المتبقي: ${MoneyFormatter.format(bp.remaining, bp.budget.currencyCode)}", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                }
            }
        }

        item {
            SectionHeader("أهداف الادخار (دون مضاعفة الأموال)", actionLabel = "+ هدف ادخاري", onActionClick = { showAddGoal = true })
        }
        if (uiState.savingGoals.isEmpty()) {
            item { EmptyStateCard(Icons.Filled.Savings, "لا توجد أهداف ادخارية", "أنشئ صندوق طوارئ أو هدف ادخار مخصص من نقدك المتاح.", "إضافة هدف", { showAddGoal = true }) }
        } else {
            items(uiState.savingGoals, key = { it.id }) { goal ->
                val progress = if (goal.targetAmount > BigDecimal.ZERO) goal.allocatedAmount.divide(goal.targetAmount, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f) else 0f
                HesabatiCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(goal.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        StatusBadge("${(progress * 100).toInt()}%", semantic.income)
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)), color = semantic.income)
                    Spacer(Modifier.height(6.dp))
                    Text("${MoneyFormatter.format(goal.allocatedAmount, goal.currencyCode)} من ${MoneyFormatter.format(goal.targetAmount, goal.currencyCode)}", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { goalToAdjust = goal to true }, modifier = Modifier.weight(1f)) { Text("تخصيص مبلغ") }
                        OutlinedButton(onClick = { goalToAdjust = goal to false }, modifier = Modifier.weight(1f)) { Text("تحرير / سحب") }
                    }
                }
            }
        }
    }

    if (showAddBudget) {
        val expenseCats = uiState.categories.filter { !it.isIncome }
        var catId by remember { mutableStateOf(expenseCats.firstOrNull()?.id.orEmpty()) }
        var amt by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddBudget = false },
            title = { Text("إنشاء موازنة شهرية") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipSelectorRow(expenseCats.take(10).map { it.id to it.nameAr }, catId, { catId = it })
                    AmountFieldWithCalculator(amt, { amt = it }, "المبلغ المخصص للشهر", cur)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val bd = amt.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    val cat = expenseCats.firstOrNull { it.id == catId }
                    if (cat != null && bd > BigDecimal.ZERO) {
                        val monthKey = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM"))
                        viewModel.runSafely("تم حفظ الموازنة الشهرية") {
                            viewModel.repository.upsertBudget(BudgetEntity(categoryId = cat.id, categoryNameAr = cat.nameAr, monthKey = monthKey, currencyCode = cur, allocatedAmount = bd))
                        }
                    }
                    showAddBudget = false
                }) { Text("حفظ") }
            },
            dismissButton = { TextButton(onClick = { showAddBudget = false }) { Text("إلغاء") } }
        )
    }

    if (showAddGoal) {
        var name by remember { mutableStateOf("") }
        var target by remember { mutableStateOf("") }
        var isEmergency by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showAddGoal = false },
            title = { Text("هدف ادخاري جديد") },
            text = {
                val focusManager = LocalFocusManager.current
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("اسم الهدف") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    AmountFieldWithCalculator(target, { target = it }, "المبلغ المستهدف", cur, imeAction = ImeAction.Done)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isEmergency, onCheckedChange = { isEmergency = it })
                        Text("صندوق طوارئ")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val bd = target.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    if (name.isNotBlank() && bd > BigDecimal.ZERO) {
                        viewModel.runSafely("تم إنشاء هدف الادخار") {
                            viewModel.repository.upsertSavingGoal(SavingGoalEntity(name = name.trim(), currencyCode = cur, targetAmount = bd, isEmergencyFund = isEmergency))
                        }
                    }
                    showAddGoal = false
                }) { Text("إنشاء") }
            },
            dismissButton = { TextButton(onClick = { showAddGoal = false }) { Text("إلغاء") } }
        )
    }

    goalToAdjust?.let { (goal, isAllocate) ->
        var amt by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { goalToAdjust = null },
            title = { Text(if (isAllocate) "تخصيص ادخار لـ ${goal.name}" else "تحرير ادخار من ${goal.name}") },
            text = { AmountFieldWithCalculator(amt, { amt = it }, "المبلغ", goal.currencyCode) },
            confirmButton = {
                Button(onClick = {
                    val bd = amt.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    viewModel.runSafely(if (isAllocate) "تم التخصيص بنجاح" else "تم تحرير المبلغ بنجاح") {
                        if (isAllocate) viewModel.repository.allocateToSavingGoal(goal.id, bd)
                        else viewModel.repository.releaseFromSavingGoal(goal.id, bd)
                    }
                    goalToAdjust = null
                }) { Text("تأكيد") }
            },
            dismissButton = { TextButton(onClick = { goalToAdjust = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
private fun GoldPortfolioTab(
    uiState: GoldPortfolioUiState,
    viewModel: HesabatiViewModel
) {
    val cur = uiState.evalCurrency
    val semantic = LocalHesabatiColors.current
    val summary = uiState.goldSummary
    var showBuyDialog by remember { mutableStateOf(false) }
    var showSellDialog by remember { mutableStateOf(false) }
    var showPriceDialog by remember { mutableStateOf(false) }

    val activeLots = remember(uiState.goldLots) {
        uiState.goldLots.filter { it.remainingGrossWeightGrams > BigDecimal.ZERO && !it.isReversed }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            HesabatiCard(containerColor = semantic.goldContainer) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("محفظة أصول الذهب (تقييم يدوي)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { showPriceDialog = true }) { Text("تحديث السعر") }
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("الوزن الإجمالي", style = MaterialTheme.typography.labelSmall)
                        Text("${summary?.totalGrossGrams ?: BigDecimal.ZERO} غ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("الذهب الصافي (24K)", style = MaterialTheme.typography.labelSmall)
                        Text("${summary?.totalPure24kGrams ?: BigDecimal.ZERO} غ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = semantic.warning)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("تكلفة الاقتناء", style = MaterialTheme.typography.labelSmall)
                        Text(MoneyFormatter.format(summary?.totalCostBasis ?: BigDecimal.ZERO, cur, uiState.useArabicDigits, uiState.hideBalances), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val mkt = summary?.estimatedMarketValue
                    Text("القيمة السوقية: ${if (mkt != null) MoneyFormatter.format(mkt, cur, uiState.useArabicDigits, uiState.hideBalances) else "أدخل سعر الغرام"}", style = MaterialTheme.typography.labelMedium)
                    val unreal = summary?.unrealizedProfitLoss
                    if (unreal != null) {
                        Text("ربح غير محقق: ${MoneyFormatter.format(unreal, cur, uiState.useArabicDigits, uiState.hideBalances)}", style = MaterialTheme.typography.labelMedium, color = if (unreal >= BigDecimal.ZERO) semantic.income else semantic.expense)
                    }
                }
                Text("الأرباح المحققة من البيع: ${MoneyFormatter.format(summary?.realizedProfitLoss ?: BigDecimal.ZERO, cur, uiState.useArabicDigits, uiState.hideBalances)}", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showBuyDialog = true }, modifier = Modifier.weight(1f).testTag("buy_gold_button")) { Text("شراء ذهب") }
                OutlinedButton(onClick = { showSellDialog = true }, modifier = Modifier.weight(1f).testTag("sell_gold_button")) { Text("بيع ذهب (FIFO)") }
            }
        }

        items(activeLots, key = { it.id }) { lot ->
            val pure = GoldValuationEngine.computePureWeight(lot.remainingNetGoldWeightGrams, lot.karat)
            HesabatiCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(lot.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            StatusBadge(
                                text = if (lot.isDivisible) "قابل للتجزئة" else "قطعة كاملة",
                                color = if (lot.isDivisible) semantic.income else semantic.warning
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${lot.assetType.labelAr} • عيار ${lot.karat} • إجمالي متبقي ${lot.remainingGrossWeightGrams}غ • صافي ذهب ${lot.remainingNetGoldWeightGrams}غ (24K: ${pure}غ)",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.textSecondary
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            MoneyFormatter.format(lot.remainingBookCost, lot.currencyCode, uiState.useArabicDigits, uiState.hideBalances),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text("التكلفة المتبقية", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                    }
                }
            }
        }
    }

    if (showBuyDialog) {
        var label by remember { mutableStateOf("") }
        var assetType by remember { mutableStateOf(GoldAssetType.BULLION) }
        var karat by remember { mutableStateOf("24") }
        var buyCur by remember { mutableStateOf(cur) }
        var weight by remember { mutableStateOf("") }
        var nonGoldWeight by remember { mutableStateOf("0") }
        var price by remember { mutableStateOf("") }
        var crafting by remember { mutableStateOf("0") }
        var isDivisible by remember { mutableStateOf(assetType.divisibleByDefault) }
        var buyIdentity by remember { mutableStateOf(OperationRequestIdentity()) }
        var lastBuySig by remember { mutableStateOf<String?>(null) }
        var isBuying by remember { mutableStateOf(false) }
        var savingsWarnMsg by remember { mutableStateOf<String?>(null) }

        fun submitGoldBuy(allowReleaseSavings: Boolean) {
            if (isBuying) return
            val matchingWallet = uiState.wallets.firstOrNull {
                it.wallet.defaultCurrencyCode.equals(buyCur, ignoreCase = true)
            }?.wallet
            if (matchingWallet == null) {
                viewModel.showMessage("لا توجد محفظة بعملة $buyCur لشراء الذهب. أنشئ محفظة بعملة $buyCur أولاً.")
                return
            }
            val w = weight.toBigDecimalOrNull() ?: BigDecimal.ZERO
            val nw = nonGoldWeight.toBigDecimalOrNull() ?: BigDecimal.ZERO
            val p = price.toBigDecimalOrNull() ?: BigDecimal.ZERO
            val c = crafting.toBigDecimalOrNull() ?: BigDecimal.ZERO
            val k = karat.toBigDecimalOrNull() ?: BigDecimal(24)
            val sig = listOf(matchingWallet.id, label.trim(), assetType.name, k, w, nw, p, c, buyCur.uppercase(), isDivisible).joinToString("|")
            if (lastBuySig != null && lastBuySig != sig) {
                buyIdentity = OperationRequestIdentity()
            }
            lastBuySig = sig
            val identity = buyIdentity
            val opKey = "gold_buy_${identity.idempotencyKey}"
            if (viewModel.isOperationInFlight(opKey)) return
            isBuying = true
            viewModel.runSafely(
                successMsg = "تم تسجيل شراء الذهب كأصل استثماري",
                operationKey = opKey,
                onResult = { res ->
                    isBuying = false
                    if (res.isSuccess) {
                        showBuyDialog = false
                    } else {
                        val m = res.exceptionOrNull()?.message.orEmpty()
                        if (m.startsWith(LedgerPostingService.SAVINGS_PROTECTION_PREFIX)) {
                            savingsWarnMsg = m.removePrefix(LedgerPostingService.SAVINGS_PROTECTION_PREFIX).trim()
                        }
                    }
                }
            ) {
                viewModel.repository.postGoldPurchase(
                    personalWalletId = matchingWallet.id,
                    label = label,
                    assetType = assetType,
                    karat = k,
                    grossWeightGrams = w,
                    nonGoldWeightGrams = nw,
                    purchasePrice = p,
                    craftingFee = c,
                    commission = BigDecimal.ZERO,
                    currencyCode = buyCur,
                    dateEpochMs = identity.operationDateEpochMs,
                    idempotencyKey = identity.idempotencyKey,
                    isDivisible = isDivisible,
                    allowAutoReleaseSavings = allowReleaseSavings
                )
            }
        }

        AlertDialog(
            onDismissRequest = { if (!isBuying) showBuyDialog = false },
            title = { Text("شراء مقتنى ذهبي") },
            text = {
                val focusManager = LocalFocusManager.current
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("الوصف (سبيكة 10غ، ليرة...)") },
                        enabled = !isBuying,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    ChipSelectorRow(
                        items = GoldAssetType.entries.map { it.name to it.labelAr },
                        selectedKey = assetType.name,
                        onSelect = {
                            val chosen = GoldAssetType.valueOf(it)
                            assetType = chosen
                            isDivisible = chosen.divisibleByDefault
                        }
                    )
                    ChipSelectorRow(listOf("24" to "عيار 24", "22" to "عيار 22", "21" to "عيار 21", "18" to "عيار 18"), karat, { karat = it })
                    ChipSelectorRow(uiState.currencies.map { it.code to "${it.code} (${it.symbol})" }, buyCur, { buyCur = it })
                    OutlinedTextField(
                        value = weight,
                        onValueChange = { weight = it },
                        label = { Text("الوزن الإجمالي بالغرام") },
                        enabled = !isBuying,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    OutlinedTextField(
                        value = nonGoldWeight,
                        onValueChange = { nonGoldWeight = it },
                        label = { Text("وزن الإضافات/الفصوص غير الذهبية (غ - اختياري)") },
                        enabled = !isBuying,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isDivisible, onCheckedChange = { isDivisible = it }, enabled = !isBuying)
                        Text("قابل للتجزئة عند البيع (أزل التحديد للقطع/الليرات الكاملة)", style = MaterialTheme.typography.bodySmall)
                    }
                    AmountFieldWithCalculator(price, { price = it }, "ثمن الشراء", buyCur, imeAction = ImeAction.Next)
                    AmountFieldWithCalculator(crafting, { crafting = it }, "أجور الصياغة والعمولة", buyCur, imeAction = ImeAction.Done)
                }
            },
            confirmButton = {
                Button(enabled = !isBuying, onClick = { submitGoldBuy(allowReleaseSavings = false) }) {
                    if (isBuying) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري الشراء...")
                    } else {
                        Text("تأكيد الشراء")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isBuying, onClick = { showBuyDialog = false }) { Text("إلغاء") } }
        )

        savingsWarnMsg?.let { msg ->
            AlertDialog(
                onDismissRequest = { savingsWarnMsg = null },
                title = { Text("حماية أموال المدخرات") },
                text = { Text("$msg\n\nهل تريد تحرير الجزء الناقص من المدخرات وإتمام شراء الذهب؟") },
                confirmButton = {
                    Button(enabled = !isBuying, onClick = {
                        savingsWarnMsg = null
                        submitGoldBuy(allowReleaseSavings = true)
                    }) { Text("تحرير وإتمام الشراء") }
                },
                dismissButton = { TextButton(onClick = { savingsWarnMsg = null }) { Text("إلغاء") } }
            )
        }
    }

    if (showSellDialog) {
        val activeSellLots = uiState.goldLots.filter { it.remainingGrossWeightGrams > BigDecimal.ZERO && !it.isReversed }
        var method by remember { mutableStateOf(GoldDisposalMethod.FIFO) }
        var selectedLotId by remember { mutableStateOf(activeSellLots.firstOrNull()?.id.orEmpty()) }
        var sellCur by remember { mutableStateOf(cur) }
        var sellGrams by remember { mutableStateOf("") }
        var proceeds by remember { mutableStateOf("") }
        var manualFxRate by remember { mutableStateOf("") }
        var sellIdentity by remember { mutableStateOf(OperationRequestIdentity()) }
        var lastSellSig by remember { mutableStateOf<String?>(null) }
        var isSelling by remember { mutableStateOf(false) }

        val targetLot = activeSellLots.firstOrNull { it.id == selectedLotId }
        val acqCur = if (method == GoldDisposalMethod.SPECIFIC_LOT) targetLot?.currencyCode else activeSellLots.firstOrNull()?.currencyCode
        val needsFx = acqCur != null && !acqCur.equals(sellCur, ignoreCase = true)

        AlertDialog(
            onDismissRequest = { if (!isSelling) showSellDialog = false },
            title = { Text("بيع ذهب") },
            text = {
                val focusManager = LocalFocusManager.current
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipSelectorRow(
                        items = listOf(
                            GoldDisposalMethod.FIFO.name to "تلقائي (FIFO)",
                            GoldDisposalMethod.SPECIFIC_LOT.name to "دفعة/قطعة محددة"
                        ),
                        selectedKey = method.name,
                        onSelect = {
                            method = GoldDisposalMethod.valueOf(it)
                            if (method == GoldDisposalMethod.SPECIFIC_LOT && targetLot != null && !targetLot.isDivisible) {
                                sellGrams = targetLot.remainingGrossWeightGrams.stripTrailingZeros().toPlainString()
                            }
                        }
                    )
                    if (method == GoldDisposalMethod.SPECIFIC_LOT && activeSellLots.isNotEmpty()) {
                        Text("اختر الدفعة/القطعة:", style = MaterialTheme.typography.labelMedium)
                        ChipSelectorRow(
                            items = activeSellLots.map { l -> l.id to "${l.label} (${l.remainingGrossWeightGrams}غ - ${l.currencyCode})" },
                            selectedKey = selectedLotId,
                            onSelect = { id ->
                                selectedLotId = id
                                activeSellLots.firstOrNull { it.id == id }?.let { chosen ->
                                    if (!chosen.isDivisible) {
                                        sellGrams = chosen.remainingGrossWeightGrams.stripTrailingZeros().toPlainString()
                                    }
                                }
                            }
                        )
                    }
                    Text("عملة استلام مبلغ البيع:", style = MaterialTheme.typography.labelMedium)
                    ChipSelectorRow(uiState.currencies.map { it.code to "${it.code} (${it.symbol})" }, sellCur, { sellCur = it })
                    OutlinedTextField(
                        value = sellGrams,
                        onValueChange = { sellGrams = it },
                        label = { Text("الوزن المباع بالغرام") },
                        enabled = !isSelling,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    AmountFieldWithCalculator(proceeds, { proceeds = it }, "إجمالي مبلغ البيع المستلم", sellCur, imeAction = if (needsFx) ImeAction.Next else ImeAction.Done)
                    if (needsFx) {
                        Text(
                            "عملة الشراء ($acqCur) تختلف عن عملة البيع ($sellCur). إذا لم يكن سعر الصرف مسجلاً يدوياً، أدخل سعر الصرف هنا:",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.warning
                        )
                        OutlinedTextField(
                            value = manualFxRate,
                            onValueChange = { manualFxRate = it },
                            label = { Text("سعر الصرف: 1 $acqCur = كم $sellCur (اختياري)") },
                            enabled = !isSelling,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() })
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSelling,
                    onClick = {
                        val matchingWallet = uiState.wallets.firstOrNull {
                            it.wallet.defaultCurrencyCode.equals(sellCur, ignoreCase = true)
                        }?.wallet
                        if (matchingWallet == null) {
                            viewModel.showMessage("لا توجد محفظة بعملة $sellCur لاستلام مبلغ بيع الذهب. أنشئ محفظة بعملة $sellCur أولاً.")
                            return@Button
                        }
                        val g = sellGrams.toBigDecimalOrNull() ?: BigDecimal.ZERO
                        val pr = proceeds.toBigDecimalOrNull() ?: BigDecimal.ZERO
                        val fx = manualFxRate.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }
                        val lotArg = if (method == GoldDisposalMethod.SPECIFIC_LOT) selectedLotId.ifBlank { null } else null
                        val sig = listOf(matchingWallet.id, method.name, lotArg.orEmpty(), sellCur.uppercase(), g, pr, acqCur.orEmpty(), fx?.toPlainString().orEmpty()).joinToString("|")
                        if (lastSellSig != null && lastSellSig != sig) {
                            sellIdentity = OperationRequestIdentity()
                        }
                        lastSellSig = sig
                        val identity = sellIdentity
                        val opKey = "gold_sell_${identity.idempotencyKey}"
                        if (viewModel.isOperationInFlight(opKey)) return@Button
                        isSelling = true
                        viewModel.runSafely(
                            successMsg = "تم تسجيل بيع الذهب وحساب الربح/الخسارة المحققة",
                            operationKey = opKey,
                            onResult = { res ->
                                isSelling = false
                                if (res.isSuccess) showSellDialog = false
                            }
                        ) {
                            viewModel.repository.postGoldSale(
                                personalWalletId = matchingWallet.id,
                                sellGrossWeightGrams = g,
                                saleProceeds = pr,
                                currencyCode = sellCur,
                                method = method,
                                specificLotId = lotArg,
                                dateEpochMs = identity.operationDateEpochMs,
                                idempotencyKey = identity.idempotencyKey,
                                acquisitionCurrencyCode = acqCur,
                                manualFxRateToProceeds = fx
                            )
                        }
                    }
                ) {
                    if (isSelling) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري البيع...")
                    } else {
                        Text("تأكيد البيع")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isSelling, onClick = { showSellDialog = false }) { Text("إلغاء") } }
        )
    }

    if (showPriceDialog) {
        var gramPrice by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPriceDialog = false },
            title = { Text("سعر غرام الذهب عيار 24 اليدوي") },
            text = { AmountFieldWithCalculator(gramPrice, { gramPrice = it }, "السعر لكل 1 غرام 24K", cur) },
            confirmButton = {
                Button(onClick = {
                    val bd = gramPrice.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    viewModel.runSafely(
                        successMsg = "تم تحديث سعر تقييم الذهب يدوياً",
                        onResult = { res -> if (res.isSuccess) showPriceDialog = false }
                    ) {
                        viewModel.repository.addManualGoldPrice(bd, cur)
                    }
                }) { Text("حفظ السعر") }
            },
            dismissButton = { TextButton(onClick = { showPriceDialog = false }) { Text("إلغاء") } }
        )
    }
}

