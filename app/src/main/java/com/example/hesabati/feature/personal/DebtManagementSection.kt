package com.example.hesabati.feature.personal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.database.DebtEntity
import com.example.hesabati.core.database.DebtPaymentEntity
import com.example.hesabati.core.database.ProjectEntity
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.DebtStatus
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.reporting.ArabicNumberToWords
import com.example.hesabati.core.reporting.ArabicPdfGenerator
import com.example.hesabati.core.reporting.DebtLegalProofEngine
import com.example.hesabati.core.reporting.ShareManager
import com.example.hesabati.core.smart.LearnedSuggestion
import com.example.hesabati.core.smart.SmartInputLearningEngine
import com.example.hesabati.data.OperationRequestIdentity
import com.example.hesabati.viewmodel.DebtUiState
import com.example.hesabati.viewmodel.HesabatiViewModel
import com.example.hesabati.viewmodel.OperationKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode

private enum class DebtFilter(val labelAr: String) {
    ALL("الكل"),
    LENT("ديون لي"),
    BORROWED("ديون عليّ"),
    PAID("مسددة")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebtsAndProjectsTab(
    debtState: DebtUiState,
    projects: List<ProjectEntity>,
    projectSpendByCurrency: Map<String, Map<String, BigDecimal>>,
    viewModel: HesabatiViewModel,
    initialDebtDirection: DebtDirection? = null,
    onConsumeInitialDebtDirection: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cur = debtState.evalCurrency
    val semantic = LocalHesabatiColors.current
    val arDigits = debtState.useArabicDigits
    val hide = debtState.hideBalances
    fun fmt(v: BigDecimal, c: String = cur) = MoneyFormatter.format(v, c, arDigits, hide)

    var selectedFilter by remember { mutableStateOf(DebtFilter.ALL) }
    var createDebtDirection by remember { mutableStateOf<DebtDirection?>(null) }
    var debtToPay by remember { mutableStateOf<DebtEntity?>(null) }
    var proofDebtId by remember { mutableStateOf<String?>(null) }
    var showAllDebtsReport by remember { mutableStateOf(false) }
    var showAddProject by remember { mutableStateOf(false) }

    LaunchedEffect(initialDebtDirection) {
        if (initialDebtDirection != null) {
            createDebtDirection = initialDebtDirection
            onConsumeInitialDebtDirection()
        }
    }

    LaunchedEffect(proofDebtId) {
        viewModel.selectDebtForDetail(proofDebtId)
    }

    val filteredDebts = remember(debtState.debts, selectedFilter) {
        when (selectedFilter) {
            DebtFilter.ALL -> debtState.debts
            DebtFilter.LENT -> debtState.debts.filter {
                (it.direction == DebtDirection.LENT || it.direction == DebtDirection.COMPANY_RECEIVABLE) && it.status != DebtStatus.PAID
            }
            DebtFilter.BORROWED -> debtState.debts.filter {
                (it.direction == DebtDirection.BORROWED || it.direction == DebtDirection.COMPANY_PAYABLE) && it.status != DebtStatus.PAID
            }
            DebtFilter.PAID -> debtState.debts.filter { it.status == DebtStatus.PAID }
        }
    }

    val activeLentCount = remember(debtState.debts) {
        debtState.debts.count { (it.direction == DebtDirection.LENT || it.direction == DebtDirection.COMPANY_RECEIVABLE) && it.status != DebtStatus.PAID }
    }
    val activeBorrowedCount = remember(debtState.debts) {
        debtState.debts.count { (it.direction == DebtDirection.BORROWED || it.direction == DebtDirection.COMPANY_PAYABLE) && it.status != DebtStatus.PAID }
    }
    val confirmedProofCount = remember(debtState.debts) {
        debtState.debts.count { it.proofConfirmedAtEpochMs != null }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. High-Contrast Debt Summary & Legal Verification Overview
        item(key = "debt_summary_card") {
            HesabatiCard(containerColor = MaterialTheme.colorScheme.surface) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Filled.Gavel,
                                contentDescription = "الديون والتوثيق القانوني",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text("مركز الديون والإثبات القانوني", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "موثّق ومؤكد: $confirmedProofCount من ${debtState.debts.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = semantic.textSecondary
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = { showAllDebtsReport = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("open_all_debts_report_btn")
                    ) {
                        Icon(Icons.Filled.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("التقرير الشامل", style = MaterialTheme.typography.labelMedium)
                    }
                }

                Spacer(Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        color = semantic.income.copy(alpha = 0.10f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("لي عند الناس ($activeLentCount)", style = MaterialTheme.typography.labelSmall, color = semantic.income, fontWeight = FontWeight.SemiBold)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = fmt(debtState.totalPersonalReceivables),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = semantic.income,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        color = semantic.expense.copy(alpha = 0.10f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("عليّ للناس ($activeBorrowedCount)", style = MaterialTheme.typography.labelSmall, color = semantic.expense, fontWeight = FontWeight.SemiBold)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = fmt(debtState.totalPersonalLiabilities),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = semantic.expense,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Dual 1-Tap Recording Buttons: Lent vs Borrowed
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { createDebtDirection = DebtDirection.LENT },
                        colors = ButtonDefaults.buttonColors(containerColor = semantic.income, contentColor = Color.White),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("add_lent_debt_button")
                    ) {
                        Icon(Icons.Filled.CallMade, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("أقرضتُ (دين لي)", fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Button(
                        onClick = { createDebtDirection = DebtDirection.BORROWED },
                        colors = ButtonDefaults.buttonColors(containerColor = semantic.expense, contentColor = Color.White),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("add_borrowed_debt_button")
                    ) {
                        Icon(Icons.Filled.CallReceived, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("اقترضتُ (دين عليّ)", fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }

        // 2. Filter Bar
        item(key = "debt_filter_bar") {
            ChipSelectorRow(
                items = DebtFilter.entries.map { it.name to it.labelAr },
                selectedKey = selectedFilter.name,
                onSelect = { selectedFilter = DebtFilter.valueOf(it) }
            )
        }

        // 3. Debt Cards
        if (filteredDebts.isEmpty()) {
            item(key = "debt_empty_state") {
                EmptyStateCard(
                    icon = Icons.Filled.Gavel,
                    title = if (debtState.debts.isEmpty()) "لا توجد ديون مسجلة بعد" else "لا توجد ديون مطابقة للتصفية",
                    description = "سجّل أي مبلغ تقرضه أو تقترضه مع رقم السند والتفقيط العربي وأرسل رسالة إثبات قانونية عبر واتساب بضغطة زر.",
                    actionText = "تسجيل دين جديد",
                    onAction = { createDebtDirection = DebtDirection.LENT }
                )
            }
        } else {
            items(filteredDebts, key = { it.id }) { debt ->
                DebtLegalCard(
                    debt = debt,
                    useArabicDigits = arDigits,
                    hideBalances = hide,
                    onOpenProof = { proofDebtId = debt.id },
                    onRecordPayment = { debtToPay = debt }
                )
            }
        }

        // 4. Personal Projects Section (preserved cleanly)
        item(key = "projects_header") {
            Spacer(Modifier.height(4.dp))
            SectionHeader("المشاريع الشخصية", actionLabel = "+ مشروع", onActionClick = { showAddProject = true })
        }
        if (projects.isEmpty()) {
            item(key = "projects_empty") {
                HesabatiCard {
                    Text(
                        "يمكنك إنشاء مشاريع مالية شخصية (سيارة، منزل، سفر...) ومتابعة تمويلها من زر + مشروع.",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.textSecondary
                    )
                }
            }
        } else {
            items(projects, key = { it.id }) { proj ->
                val spendByCur = projectSpendByCurrency[proj.id].orEmpty()
                val spentInProjCur = spendByCur[proj.currencyCode.uppercase()] ?: BigDecimal.ZERO
                val pct = if (proj.budgetAmount > BigDecimal.ZERO) {
                    spentInProjCur.divide(proj.budgetAmount, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
                } else 0f
                HesabatiCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(proj.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        StatusBadge("${(pct * 100).toInt()}%", semantic.transfer)
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { pct },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = semantic.transfer
                    )
                    Spacer(Modifier.height(4.dp))
                    val spendSummary = if (spendByCur.isEmpty()) {
                        fmt(BigDecimal.ZERO, proj.currencyCode)
                    } else {
                        spendByCur.entries.joinToString(" + ") { (c, amt) -> fmt(amt, c) }
                    }
                    Text(
                        "المصروف الفعلي (من الدفتر): $spendSummary • الموازنة: ${fmt(proj.budgetAmount, proj.currencyCode)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.textSecondary
                    )
                }
            }
        }
    }

    // Create Debt Modal Bottom Sheet (Lent or Borrowed) — FIX 19 & FIX 48 & V3 FIX 55
    createDebtDirection?.let { initialDir ->
        CreateDebtSheet(
            initialDirection = initialDir,
            debtState = debtState,
            viewModel = viewModel,
            isSaving = debtState.isSavingDebt,
            onDismiss = { if (!debtState.isSavingDebt) createDebtDirection = null },
            onSaveDebt = { params, identity, openProofImmediately ->
                if (debtState.isSavingDebt) return@CreateDebtSheet
                var createdDebt: DebtEntity? = null
                viewModel.runOperation(
                    operationKey = OperationKey.SaveDebtLoading,
                    successMsg = null,
                    onResult = { res ->
                        if (res.isSuccess) {
                            val created = createdDebt
                            if (created != null) {
                                viewModel.showMessage("تم تسجيل الدين (${DebtLegalProofEngine.resolveDocumentNumber(created)}) وترحيل القيد المحاسبي")
                                createDebtDirection = null
                                if (openProofImmediately) {
                                    proofDebtId = created.id
                                }
                            } else {
                                createDebtDirection = null
                            }
                        }
                    }
                ) {
                    createdDebt = viewModel.repository.createDebtWithLedger(
                        direction = params.direction,
                        counterpartyName = params.counterpartyName,
                        counterpartyPhone = params.counterpartyPhone,
                        personalWalletId = params.walletId,
                        amount = params.amount,
                        currencyCode = params.currencyCode,
                        installmentCount = params.installmentCount,
                        dueDateEpochMs = params.dueDateEpochMs,
                        notes = params.notes,
                        counterpartyNationalId = params.counterpartyNationalId,
                        witnessName = params.witnessName,
                        witnessPhone = params.witnessPhone,
                        handoverMethod = params.handoverMethod,
                        dateEpochMs = identity.operationDateEpochMs,
                        idempotencyKey = identity.idempotencyKey
                    )
                }
            }
        )
    }

    // Debt Payment Modal Bottom Sheet — FIX 19 & FIX 48 & V3 FIX 55
    debtToPay?.let { debt ->
        RecordDebtPaymentSheet(
            debt = debt,
            debtState = debtState,
            viewModel = viewModel,
            isSaving = debtState.isSavingDebt,
            onDismiss = { if (!debtState.isSavingDebt) debtToPay = null },
            onConfirmPayment = { walletId, principal, fee, note, identity, shareReceiptImmediately ->
                if (debtState.isSavingDebt) return@RecordDebtPaymentSheet
                var recordedPayment: DebtPaymentEntity? = null
                var updatedDebtRef: DebtEntity? = null
                viewModel.runOperation(
                    operationKey = OperationKey.SaveDebtLoading,
                    successMsg = null,
                    onResult = { res ->
                        if (res.isSuccess) {
                            val payment = recordedPayment
                            val updatedDebt = updatedDebtRef ?: debt.copy(paidAmount = debt.paidAmount.add(principal))
                            viewModel.showMessage(
                                if (updatedDebt.remainingAmount.compareTo(BigDecimal.ZERO) == 0) {
                                    "تم سداد الدين بالكامل وإصدار المخالصة"
                                } else {
                                    "تم تسجيل دفعة الدين بنجاح"
                                }
                            )
                            debtToPay = null
                            if (shareReceiptImmediately && payment != null) {
                                val receiptMsg = DebtLegalProofEngine.buildPaymentReceiptLegalMessage(
                                    debt = updatedDebt,
                                    payment = payment,
                                    userFullName = debtState.userFullName,
                                    useArabicDigits = arDigits
                                )
                                ShareManager.shareDirectToWhatsAppPhone(context, updatedDebt.counterpartyPhone, receiptMsg)
                            }
                        }
                    }
                ) {
                    val payment = viewModel.repository.recordDebtPayment(
                        debtId = debt.id,
                        personalWalletId = walletId,
                        principalAmount = principal,
                        interestOrFee = fee,
                        note = note,
                        dateEpochMs = identity.operationDateEpochMs,
                        idempotencyKey = identity.idempotencyKey
                    )
                    recordedPayment = payment
                    updatedDebtRef = viewModel.repository.db.personalWealthDao().getDebtById(debt.id)
                }
            }
        )
    }

    // Legal Debt Proof, Statement & Payment Receipts Sheet (debt-specific query ONLY)
    proofDebtId?.let { targetId ->
        val activeDebt = debtState.debts.firstOrNull { it.id == targetId }
        if (activeDebt != null) {
            DebtLegalProofSheet(
                debt = activeDebt,
                payments = debtState.selectedDebtPayments,
                debtState = debtState,
                viewModel = viewModel,
                onDismiss = { proofDebtId = null },
                onRequestPayment = {
                    proofDebtId = null
                    debtToPay = activeDebt
                }
            )
        } else {
            proofDebtId = null
        }
    }

    // Comprehensive All-Debts Portfolio Report Sheet
    if (showAllDebtsReport) {
        AllDebtsReportSheet(
            debtState = debtState,
            viewModel = viewModel,
            onDismiss = { showAllDebtsReport = false }
        )
    }

    // Add Project Dialog (preserved)
    if (showAddProject) {
        var name by remember { mutableStateOf("") }
        var target by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddProject = false },
            title = { Text("مشروع شخصي جديد") },
            text = {
                val focusManager = LocalFocusManager.current
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("اسم المشروع (سيارة، منزل، سفر...)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    AmountFieldWithCalculator(target, { target = it }, "الموازنة / الهدف المالي", cur, imeAction = ImeAction.Done)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val bd = target.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    if (name.isNotBlank() && bd > BigDecimal.ZERO) {
                        viewModel.runSafely("تم إنشاء المشروع") {
                            viewModel.repository.upsertProject(
                                ProjectEntity(name = name.trim(), currencyCode = cur, budgetAmount = bd, targetAmount = bd)
                            )
                        }
                    }
                    showAddProject = false
                }) { Text("إنشاء") }
            },
            dismissButton = { TextButton(onClick = { showAddProject = false }) { Text("إلغاء") } }
        )
    }
}

@Composable
private fun DebtLegalCard(
    debt: DebtEntity,
    useArabicDigits: Boolean,
    hideBalances: Boolean,
    onOpenProof: () -> Unit,
    onRecordPayment: () -> Unit
) {
    val semantic = LocalHesabatiColors.current
    val isLent = debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE
    val accent = if (isLent) semantic.income else semantic.expense
    val docNo = remember(debt.id, debt.documentNumber) { DebtLegalProofEngine.resolveDocumentNumber(debt) }
    val progress = remember(debt.originalAmount, debt.paidAmount) {
        if (debt.originalAmount > BigDecimal.ZERO) {
            debt.paidAmount.divide(debt.originalAmount, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
        } else 0f
    }
    val (proofLabel, proofColor) = when {
        debt.proofConfirmedAtEpochMs != null -> "مؤكد قانونياً ✓" to semantic.income
        debt.proofSentAtEpochMs != null -> "أُرسل الإثبات" to semantic.warning
        else -> "غير موثّق" to semantic.textSecondary
    }

    HesabatiCard(
        onClick = onOpenProof,
        modifier = Modifier.testTag("debt_card_${debt.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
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
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isLent) Icons.Filled.CallMade else Icons.Filled.CallReceived,
                        contentDescription = debt.direction.labelAr,
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = debt.counterpartyName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${if (isLent) "دين لي (أقرضتُ)" else "دين عليّ (اقترضتُ)"} • $docNo",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            StatusBadge(text = proofLabel, color = proofColor)
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column {
                Text("المتبقي", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = MoneyFormatter.format(debt.remainingAmount, debt.currencyCode, useArabicDigits, hideBalances),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (debt.status == DebtStatus.PAID) semantic.income else accent
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "الأصل: ${MoneyFormatter.format(debt.originalAmount, debt.currencyCode, useArabicDigits, hideBalances)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.textSecondary
                )
                Text(
                    text = if (debt.paidAmount > BigDecimal.ZERO) "مسدّد: ${MoneyFormatter.format(debt.paidAmount, debt.currencyCode, useArabicDigits, hideBalances)} • ${debt.status.labelAr}"
                    else "التاريخ: ${DebtLegalProofEngine.formatDateOnly(debt.createdAtEpochMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.textSecondary
                )
            }
        }

        if (debt.paidAmount > BigDecimal.ZERO) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                color = if (debt.status == DebtStatus.PAID) semantic.income else accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = semantic.cardBorder)
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onOpenProof,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .testTag("debt_proof_btn_${debt.id}")
            ) {
                Icon(Icons.Filled.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("إثبات وتقرير", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }

            if (debt.status != DebtStatus.PAID) {
                Button(
                    onClick = onRecordPayment,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .testTag("debt_pay_btn_${debt.id}")
                ) {
                    Icon(Icons.Filled.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isLent) "استرداد دفعة" else "سداد دفعة", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.income.copy(alpha = 0.14f),
                    modifier = Modifier.weight(1f).height(42.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = semantic.income, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("مسدّد ومخالَص", style = MaterialTheme.typography.labelLarge, color = semantic.income, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private data class NewDebtParams(
    val direction: DebtDirection,
    val counterpartyName: String,
    val counterpartyPhone: String,
    val counterpartyNationalId: String,
    val witnessName: String,
    val witnessPhone: String,
    val handoverMethod: String,
    val walletId: String,
    val currencyCode: String,
    val amount: BigDecimal,
    val installmentCount: Int,
    val dueDateEpochMs: Long?,
    val notes: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateDebtSheet(
    initialDirection: DebtDirection,
    debtState: DebtUiState,
    viewModel: HesabatiViewModel,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSaveDebt: (NewDebtParams, OperationRequestIdentity, Boolean) -> Unit
) {
    val focusManager = LocalFocusManager.current
    val semantic = LocalHesabatiColors.current

    var direction by remember { mutableStateOf(initialDirection) }
    var counterpartyName by remember { mutableStateOf("") }
    var counterpartyPhone by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var selectedCurrency by remember {
        mutableStateOf(
            debtState.wallets.firstOrNull()?.wallet?.defaultCurrencyCode
                ?: debtState.currencies.firstOrNull { it.code.equals("USD", true) }?.code
                ?: debtState.evalCurrency
        )
    }
    var selectedWalletId by remember {
        mutableStateOf(
            debtState.wallets.firstOrNull { it.wallet.defaultCurrencyCode.equals(selectedCurrency, true) }?.wallet?.id
                ?: ""
        )
    }
    val matchingWallets = remember(debtState.wallets, selectedCurrency) {
        debtState.wallets.filter {
            it.wallet.defaultCurrencyCode.equals(selectedCurrency, ignoreCase = true)
        }
    }
    LaunchedEffect(matchingWallets, selectedCurrency) {
        if (matchingWallets.none { it.wallet.id == selectedWalletId }) {
            selectedWalletId = matchingWallets.firstOrNull()?.wallet?.id.orEmpty()
        }
    }
    var handoverMethod by remember { mutableStateOf("نقداً باليد") }
    var showLegalExtras by remember { mutableStateOf(false) }
    var counterpartyNationalId by remember { mutableStateOf("") }
    var witnessName by remember { mutableStateOf("") }
    var witnessPhone by remember { mutableStateOf("") }
    var installmentCountText by remember { mutableStateOf("1") }
    var dueDaysText by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var openProofAfterSave by remember { mutableStateOf(true) }
    var showExitGuard by remember { mutableStateOf(false) }

    val hasUnsavedDebt = counterpartyName.isNotBlank() ||
        amountText.isNotBlank() ||
        notes.isNotBlank() ||
        counterpartyPhone.isNotBlank() ||
        witnessName.isNotBlank()
    val currentHasUnsavedDebt by rememberUpdatedState(hasUnsavedDebt)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            if (target == SheetValue.Hidden && currentHasUnsavedDebt) {
                showExitGuard = true
                false
            } else {
                true
            }
        }
    )

    fun requestCloseDebtSheet() {
        if (hasUnsavedDebt) showExitGuard = true else onDismiss()
    }

    val parsedAmount = remember(amountText) { amountText.toBigDecimalOrNull() }
    val amountInWords = remember(parsedAmount, selectedCurrency) {
        if (parsedAmount != null && parsedAmount > BigDecimal.ZERO) {
            ArabicNumberToWords.convert(parsedAmount, selectedCurrency)
        } else ""
    }

    val isLent = direction == DebtDirection.LENT
    val accentColor = if (isLent) semantic.income else semantic.expense

    ModalBottomSheet(
        onDismissRequest = { requestCloseDebtSheet() },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isLent) "تسجيل دين أقرضتُه (لي)" else "تسجيل دين اقترضتُه (عليّ)",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
                IconButton(onClick = { requestCloseDebtSheet() }) {
                    Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                }
            }

            ChipSelectorRow(
                items = listOf(
                    DebtDirection.LENT.name to "أقرضتُ شخصاً (لي)",
                    DebtDirection.BORROWED.name to "اقترضتُ من شخص (عليّ)"
                ),
                selectedKey = direction.name,
                onSelect = { direction = DebtDirection.valueOf(it) }
            )

            var counterpartySuggestions by remember { mutableStateOf<List<LearnedSuggestion>>(emptyList()) }
            LaunchedEffect(counterpartyName, debtState.counterpartyCorpus) {
                if (counterpartyName.isBlank()) {
                    counterpartySuggestions = emptyList()
                } else {
                    delay(180L)
                    counterpartySuggestions = withContext(Dispatchers.Default) {
                        debtState.counterpartyCorpus.search(counterpartyName, maxResults = 5)
                    }
                }
            }
            OutlinedTextField(
                value = counterpartyName,
                onValueChange = { counterpartyName = it },
                label = { Text(if (isLent) "اسم المدين الكامل (الشخص المستلم)" else "اسم الدائن الكامل (الشخص المُقرض)") },
                leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                modifier = Modifier.fillMaxWidth().testTag("debt_counterparty_name_input")
            )
            if (counterpartyName.isNotBlank() && counterpartySuggestions.isNotEmpty()) {
                SmartLearnedSuggestionsPanel(
                    query = counterpartyName,
                    suggestions = counterpartySuggestions,
                    onSelect = { s ->
                        counterpartyName = s.text
                        if (counterpartyPhone.isBlank() && s.secondaryInfo.isNotBlank()) {
                            counterpartyPhone = s.secondaryInfo
                        }
                    },
                    testTagPrefix = "debt_party_suggestion"
                )
            }

            OutlinedTextField(
                value = counterpartyPhone,
                onValueChange = { counterpartyPhone = it },
                label = { Text("رقم الهاتف / واتساب (لإرسال الإثبات مباشرة)") },
                placeholder = { Text("مثال: +9639xxxxxxxx") },
                leadingIcon = { Icon(Icons.Filled.Phone, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                modifier = Modifier.fillMaxWidth().testTag("debt_counterparty_phone_input")
            )

            Text("العملة", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            ChipSelectorRow(
                items = remember(debtState.currencies) { debtState.currencies.map { it.code to "${it.code} • ${it.nameAr}" } },
                selectedKey = selectedCurrency,
                onSelect = { selectedCurrency = it }
            )

            AmountFieldWithCalculator(
                value = amountText,
                onValueChange = { amountText = it },
                label = "مبلغ الدين",
                currencyCode = selectedCurrency,
                testTag = "debt_amount_input",
                imeAction = ImeAction.Next
            )

            // Live Arabic Number-to-Words (التفقيط) preview
            if (amountInWords.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = accentColor.copy(alpha = 0.09f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.EditNote, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                        Text(
                            text = "التفقيط القانوني: $amountInWords",
                            style = MaterialTheme.typography.labelMedium,
                            color = accentColor,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Text(
                text = if (isLent) "المحفظة التي خرج منها المال (بعملة $selectedCurrency)" else "المحفظة التي دخل إليها المال (بعملة $selectedCurrency)",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            if (matchingWallets.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.warning.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "لا توجد محفظة مخصّصة لعملة $selectedCurrency. كل حساب يقبل قيوداً بعملته فقط.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        FilledTonalButton(
                            onClick = {
                                viewModel.runSafely("تم إنشاء صندوق $selectedCurrency") {
                                    val created = viewModel.repository.createWallet(
                                        name = "صندوق $selectedCurrency",
                                        type = com.example.hesabati.core.model.WalletType.POCKET_CASH,
                                        accessMode = com.example.hesabati.core.model.WalletAccessMode.SHARED,
                                        defaultCurrency = selectedCurrency,
                                        allowedOwnerIds = listOf(com.example.hesabati.core.accounting.PERSONAL_OWNER_ID)
                                    )
                                    selectedWalletId = created.id
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("إنشاء «صندوق $selectedCurrency» الآن")
                        }
                    }
                }
            } else {
                ChipSelectorRow(
                    items = matchingWallets.map { it.wallet.id to "${it.wallet.name} [${it.wallet.defaultCurrencyCode}]" },
                    selectedKey = selectedWalletId,
                    onSelect = { selectedWalletId = it }
                )
            }

            Text("طريقة التسليم والاستلام", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            ChipSelectorRow(
                items = listOf(
                    "نقداً باليد" to "نقداً باليد",
                    "تحويل بنكي" to "تحويل بنكي",
                    "حوالة مالية" to "حوالة مالية",
                    "شيك / سند" to "شيك / سند"
                ),
                selectedKey = handoverMethod,
                onSelect = { handoverMethod = it }
            )

            var debtNoteSuggestions by remember { mutableStateOf<List<LearnedSuggestion>>(emptyList()) }
            LaunchedEffect(notes, debtState.debts) {
                if (notes.isBlank()) {
                    debtNoteSuggestions = emptyList()
                } else {
                    delay(180L)
                    debtNoteSuggestions = withContext(Dispatchers.Default) {
                        SmartInputLearningEngine.suggestTextItems(
                            query = notes,
                            candidates = debtState.debts.map { Triple(it.notes, "", it.createdAtEpochMs) },
                            maxResults = 5
                        )
                    }
                }
            }
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("سبب الدين / ملاحظات الاتفاق (اختياري)") },
                leadingIcon = { Icon(Icons.Filled.Notes, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = if (showLegalExtras) ImeAction.Next else ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                    onDone = { focusManager.clearFocus() }
                ),
                modifier = Modifier.fillMaxWidth()
            )
            if (notes.isNotBlank() && debtNoteSuggestions.isNotEmpty()) {
                SmartLearnedSuggestionsPanel(
                    query = notes,
                    suggestions = debtNoteSuggestions,
                    onSelect = { notes = it.text },
                    testTagPrefix = "debt_note_suggestion"
                )
            }

            // Expandable Legal Extras (National ID, Witness, Installments, Due Date)
            Surface(
                onClick = { showLegalExtras = !showLegalExtras },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Text("بيانات توثيق إضافية (رقم الهوية، الشاهد، الاستحقاق)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                    Icon(
                        imageVector = if (showLegalExtras) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null
                    )
                }
            }

            AnimatedVisibility(visible = showLegalExtras) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = counterpartyNationalId,
                        onValueChange = { counterpartyNationalId = it },
                        label = { Text("رقم الهوية / جواز السفر للطرف المقابل (اختياري)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = witnessName,
                        onValueChange = { witnessName = it },
                        label = { Text("اسم الشاهد (اختياري — يقوّي الإثبات القانوني)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = witnessPhone,
                        onValueChange = { witnessPhone = it },
                        label = { Text("رقم هاتف الشاهد (اختياري)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = installmentCountText,
                            onValueChange = { installmentCountText = it.filter { c -> c.isDigit() } },
                            label = { Text("عدد الأقساط") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = dueDaysText,
                            onValueChange = { dueDaysText = it.filter { c -> c.isDigit() } },
                            label = { Text("الاستحقاق بعد (يوم)") },
                            placeholder = { Text("30") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(checked = openProofAfterSave, onCheckedChange = { openProofAfterSave = it })
                Text(
                    "فتح شاشة إرسال رسالة الإثبات القانوني فوراً بعد الحفظ",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
            }

            var debtIdentity by remember(initialDirection) { mutableStateOf(OperationRequestIdentity()) }
            var lastDebtSig by remember(initialDirection) { mutableStateOf<String?>(null) }

            Button(
                onClick = {
                    val amt = parsedAmount ?: return@Button
                    if (isSaving || counterpartyName.isBlank() || amt <= BigDecimal.ZERO || selectedWalletId.isBlank()) return@Button
                    val dueDays = dueDaysText.toLongOrNull()
                    val sig = listOf(
                        direction.name, counterpartyName.trim(), counterpartyPhone.trim(),
                        counterpartyNationalId.trim(), witnessName.trim(), witnessPhone.trim(),
                        handoverMethod, selectedWalletId, selectedCurrency, amt.stripTrailingZeros().toPlainString(),
                        installmentCountText.trim(), dueDays?.toString().orEmpty(), notes.trim()
                    ).joinToString("|")
                    if (lastDebtSig != null && lastDebtSig != sig) {
                        debtIdentity = OperationRequestIdentity()
                    }
                    lastDebtSig = sig
                    val dueEpoch = dueDays?.takeIf { it > 0 }?.let { debtIdentity.operationDateEpochMs + it * 86_400_000L }
                    onSaveDebt(
                        NewDebtParams(
                            direction = direction,
                            counterpartyName = counterpartyName.trim(),
                            counterpartyPhone = counterpartyPhone.trim(),
                            counterpartyNationalId = counterpartyNationalId.trim(),
                            witnessName = witnessName.trim(),
                            witnessPhone = witnessPhone.trim(),
                            handoverMethod = handoverMethod,
                            walletId = selectedWalletId,
                            currencyCode = selectedCurrency,
                            amount = amt,
                            installmentCount = installmentCountText.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                            dueDateEpochMs = dueEpoch,
                            notes = notes.trim()
                        ),
                        debtIdentity,
                        openProofAfterSave
                    )
                },
                enabled = !isSaving && counterpartyName.isNotBlank() && (parsedAmount ?: BigDecimal.ZERO) > BigDecimal.ZERO && selectedWalletId.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("save_debt_button")
            ) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text("جاري حفظ الدين...", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (openProofAfterSave) "حفظ الدين وإعداد الإثبات القانوني" else "حفظ الدين وترحيل القيد",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showExitGuard) {
        UnsavedEntryExitDialog(
            title = "الخروج دون حفظ الدين؟",
            message = "لديك بيانات دين لم تُحفظ بعد. هل تريد متابعة الإدخال أم تجاهل البيانات والخروج؟",
            canSaveAsDraft = false,
            onContinueEditing = { showExitGuard = false },
            onDiscardAndExit = {
                showExitGuard = false
                onDismiss()
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordDebtPaymentSheet(
    debt: DebtEntity,
    debtState: DebtUiState,
    viewModel: HesabatiViewModel,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onConfirmPayment: (walletId: String, principal: BigDecimal, fee: BigDecimal, note: String, identity: OperationRequestIdentity, shareReceipt: Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = LocalHesabatiColors.current
    val focusManager = LocalFocusManager.current
    val isLent = debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE
    val accent = if (isLent) semantic.income else semantic.expense

    var principalText by remember { mutableStateOf(debt.remainingAmount.stripTrailingZeros().toPlainString()) }
    var feeText by remember { mutableStateOf("0") }
    var note by remember { mutableStateOf("") }
    val matchingWallets = remember(debtState.wallets, debt.currencyCode) {
        debtState.wallets.filter {
            it.wallet.defaultCurrencyCode.equals(debt.currencyCode, ignoreCase = true)
        }
    }
    var selectedWalletId by remember {
        mutableStateOf(matchingWallets.firstOrNull()?.wallet?.id ?: "")
    }
    LaunchedEffect(matchingWallets, debt.currencyCode) {
        if (matchingWallets.none { it.wallet.id == selectedWalletId }) {
            selectedWalletId = matchingWallets.firstOrNull()?.wallet?.id.orEmpty()
        }
    }
    var shareReceiptAfterSave by remember { mutableStateOf(true) }

    val parsedPrincipal = remember(principalText) { principalText.toBigDecimalOrNull() ?: BigDecimal.ZERO }
    val willFullyClear = parsedPrincipal.compareTo(debt.remainingAmount) == 0

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = if (isLent) "استرداد دفعة من ${debt.counterpartyName}" else "سداد دفعة لصالح ${debt.counterpartyName}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = accent
            )
            Text(
                text = "المتبقي حالياً: ${MoneyFormatter.format(debt.remainingAmount, debt.currencyCode, debtState.useArabicDigits, false)}",
                style = MaterialTheme.typography.bodyMedium,
                color = semantic.textSecondary
            )

            // Quick amount chips: Full / Half
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = { principalText = debt.remainingAmount.stripTrailingZeros().toPlainString() },
                    label = { Text("كامل المتبقي") }
                )
                AssistChip(
                    onClick = {
                        val half = debt.remainingAmount.divide(BigDecimal(2), 2, RoundingMode.HALF_UP)
                        principalText = half.stripTrailingZeros().toPlainString()
                    },
                    label = { Text("نصف المتبقي") }
                )
            }

            AmountFieldWithCalculator(
                value = principalText,
                onValueChange = { principalText = it },
                label = "مبلغ الدفعة",
                currencyCode = debt.currencyCode,
                imeAction = ImeAction.Next
            )

            Text("المحفظة (بعملة ${debt.currencyCode} فقط)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            if (matchingWallets.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.warning.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "لا توجد محفظة بعملة ${debt.currencyCode}. أنشئ محفظة بعملة ${debt.currencyCode} لإتمام الدفعة.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        FilledTonalButton(
                            onClick = {
                                viewModel.runSafely("تم إنشاء صندوق ${debt.currencyCode}") {
                                    val created = viewModel.repository.createWallet(
                                        name = "صندوق ${debt.currencyCode}",
                                        type = com.example.hesabati.core.model.WalletType.POCKET_CASH,
                                        accessMode = com.example.hesabati.core.model.WalletAccessMode.SHARED,
                                        defaultCurrency = debt.currencyCode,
                                        allowedOwnerIds = listOf(com.example.hesabati.core.accounting.PERSONAL_OWNER_ID)
                                    )
                                    selectedWalletId = created.id
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("إنشاء «صندوق ${debt.currencyCode}» الآن")
                        }
                    }
                }
            } else {
                ChipSelectorRow(
                    items = matchingWallets.map { it.wallet.id to "${it.wallet.name} [${it.wallet.defaultCurrencyCode}]" },
                    selectedKey = selectedWalletId,
                    onSelect = { selectedWalletId = it }
                )
            }

            AmountFieldWithCalculator(
                value = feeText,
                onValueChange = { feeText = it },
                label = "عمولة تحويل / رسوم (اختياري)",
                currencyCode = debt.currencyCode,
                imeAction = ImeAction.Next
            )

            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("ملاحظة الدفعة (اختياري)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth()
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = shareReceiptAfterSave, onCheckedChange = { shareReceiptAfterSave = it })
                Text(
                    text = if (willFullyClear) "إرسال إيصال المخالصة وإبراء الذمة النهائي عبر واتساب فوراً"
                    else "إرسال إيصال إثبات الدفعة عبر واتساب فوراً",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
            }

            var paymentIdentity by remember(debt.id) { mutableStateOf(OperationRequestIdentity()) }
            var lastPaymentSig by remember(debt.id) { mutableStateOf<String?>(null) }

            Button(
                onClick = {
                    if (isSaving || parsedPrincipal <= BigDecimal.ZERO || selectedWalletId.isBlank()) return@Button
                    val fee = feeText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    val sig = "${debt.id}|$selectedWalletId|${parsedPrincipal.stripTrailingZeros().toPlainString()}|${fee.stripTrailingZeros().toPlainString()}|${note.trim()}"
                    if (lastPaymentSig != null && lastPaymentSig != sig) {
                        paymentIdentity = OperationRequestIdentity()
                    }
                    lastPaymentSig = sig
                    onConfirmPayment(selectedWalletId, parsedPrincipal, fee, note, paymentIdentity, shareReceiptAfterSave)
                },
                enabled = !isSaving && parsedPrincipal > BigDecimal.ZERO && parsedPrincipal <= debt.remainingAmount && selectedWalletId.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text("جاري تسجيل الدفعة...", fontWeight = FontWeight.Bold)
                } else {
                    Text(
                        text = if (willFullyClear) "تأكيد السداد النهائي وإصدار المخالصة" else "تأكيد الدفعة",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DebtLegalProofSheet(
    debt: DebtEntity,
    payments: List<DebtPaymentEntity>,
    debtState: DebtUiState,
    viewModel: HesabatiViewModel,
    onDismiss: () -> Unit,
    onRequestPayment: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = LocalHesabatiColors.current
    val isLent = debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE
    val accent = if (isLent) semantic.income else semantic.expense

    var showIdentityEditor by remember { mutableStateOf(debtState.userFullName.isBlank()) }
    var userFullNameInput by remember(debtState.userFullName) { mutableStateOf(debtState.userFullName) }
    var userNationalIdInput by remember(debtState.userNationalId) { mutableStateOf(debtState.userNationalId) }

    var showConfirmDialog by remember { mutableStateOf(false) }
    var showEditDetailsDialog by remember { mutableStateOf(false) }
    var isExportingPdf by remember { mutableStateOf(false) }

    val docNo = remember(debt.id, debt.documentNumber) { DebtLegalProofEngine.resolveDocumentNumber(debt) }
    val fingerprint = remember(debt, debtState.userFullName) {
        DebtLegalProofEngine.computeLegalFingerprint(debt, debtState.userFullName)
    }
    val legalMessage = remember(debt, payments, debtState.userFullName, debtState.userNationalId, debtState.useArabicDigits) {
        DebtLegalProofEngine.buildDebtProofWhatsAppMessage(
            debt = debt,
            userFullName = debtState.userFullName,
            userNationalId = debtState.userNationalId,
            payments = payments,
            useArabicDigits = debtState.useArabicDigits
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "إثبات الدين وكشف الحساب القانوني",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${debt.counterpartyName} • $docNo • $fingerprint",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.textSecondary
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                }
            }

            // Verification Status Banner
            val statusColor = when {
                debt.proofConfirmedAtEpochMs != null -> semantic.income
                debt.proofSentAtEpochMs != null -> semantic.warning
                else -> semantic.transfer
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = statusColor.copy(alpha = 0.11f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.30f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            imageVector = if (debt.proofConfirmedAtEpochMs != null) Icons.Filled.Verified else Icons.Filled.Gavel,
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = DebtLegalProofEngine.proofStatusLabel(debt),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor
                        )
                    }
                    Text(
                        text = if (isLent) {
                            "لتعزيز الحجية القانونية أمام القضاء: أرسل هذا السند عبر واتساب لرقم المدين واطلب منه الرد خطياً بنص الإقرار المرفق في نفس المحادثة، أو اطبع سند PDF ووقّعه بحضور شاهد."
                        } else {
                            "هذا النص مصاغ كإقرار قانوني صريح منك بالمديونية؛ إرساله من رقمك للدائن يمنحه دليلاً خطياً واضحاً يحفظ حقه وحقك."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (debt.proofConfirmedAtEpochMs != null) {
                        Text(
                            text = "تاريخ التأكيد: ${DebtLegalProofEngine.formatDateTime(debt.proofConfirmedAtEpochMs)}" +
                                if (debt.proofConfirmationNote.isNotBlank()) " • ${debt.proofConfirmationNote}" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.income,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // User Legal Identity Inline Card (so creditor/debtor full legal name appears accurately)
            HesabatiCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("اسمك القانوني في السندات", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        Text(
                            text = debtState.userFullName.ifBlank { "لم يُحدّد بعد — أضف اسمك الكامل ليظهر في السند القانوني" },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (debtState.userFullName.isBlank()) semantic.warning else semantic.textSecondary
                        )
                    }
                    TextButton(onClick = { showIdentityEditor = !showIdentityEditor }) {
                        Text(if (showIdentityEditor) "إخفاء" else "تعديل")
                    }
                }
                AnimatedVisibility(visible = showIdentityEditor) {
                    val focusManager = LocalFocusManager.current
                    Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = userFullNameInput,
                            onValueChange = { userFullNameInput = it },
                            label = { Text("اسمك الثلاثي / الكامل كما في الهوية") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = userNationalIdInput,
                            onValueChange = { userNationalIdInput = it },
                            label = { Text("رقم الهوية / الجواز (اختياري)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                viewModel.setUserLegalIdentity(userFullNameInput, userNationalIdInput)
                                showIdentityEditor = false
                            },
                            enabled = userFullNameInput.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("حفظ اسمي في السندات القانونية")
                        }
                    }
                }
            }

            // Primary Send Proof CTA (WhatsApp Direct to Counterparty Phone)
            Button(
                onClick = {
                    val channel = ShareManager.shareDirectToWhatsAppPhone(
                        context = context,
                        phoneNumber = debt.counterpartyPhone,
                        text = legalMessage
                    )
                    viewModel.runSafely("تم فتح الإرسال وتوثيق وقت إرسال الإثبات") {
                        viewModel.repository.markDebtProofSent(debt.id, channel)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF128C7E), contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("send_debt_proof_whatsapp_btn")
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (debt.counterpartyPhone.isNotBlank()) "إرسال إثبات الدين عبر واتساب للطرف الآخر"
                    else "إرسال إثبات الدين عبر واتساب / رسالة",
                    fontWeight = FontWeight.Bold
                )
            }

            // Secondary Proof & Document Actions
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        ShareManager.copyToClipboard(context, "إثبات دين $docNo", legalMessage)
                        viewModel.showMessage("تم نسخ نص الإثبات القانوني للحافظة")
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(44.dp)
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("نسخ", maxLines = 1)
                }
                FilledTonalButton(
                    enabled = !isExportingPdf,
                    onClick = {
                        if (isExportingPdf) return@FilledTonalButton
                        isExportingPdf = true
                        scope.launch {
                            try {
                                val body = withContext(Dispatchers.Default) {
                                    DebtLegalProofEngine.buildDebtStatementPdfBody(
                                        debt = debt,
                                        payments = payments,
                                        userFullName = debtState.userFullName,
                                        userNationalId = debtState.userNationalId,
                                        useArabicDigits = debtState.useArabicDigits
                                    )
                                }
                                val pdfTitle = if (isLent) "سند إقرار بدين وكشف حساب (لي)" else "سند إقرار بدين وكشف حساب (عليّ)"
                                val pdfFile = ArabicPdfGenerator.generateReportPdfAsync(
                                    context = context,
                                    title = pdfTitle,
                                    subtitle = "${debt.counterpartyName} | رقم السند: $docNo",
                                    bodyText = body,
                                    fileNamePrefix = "debt_proof_$docNo"
                                )
                                ShareManager.shareFileViaFileProvider(
                                    context = context,
                                    file = pdfFile,
                                    mimeType = "application/pdf",
                                    captionText = "سند إقرار دين وكشف حساب رسمي — $docNo"
                                )
                            } finally {
                                isExportingPdf = false
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(44.dp).testTag("export_debt_pdf_btn")
                ) {
                    Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("سند PDF", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { showEditDetailsDialog = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(44.dp)
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("تعديل", maxLines = 1)
                }
            }

            // Confirm Counterparty Acknowledgment Button
            if (debt.proofConfirmedAtEpochMs == null) {
                OutlinedButton(
                    onClick = { showConfirmDialog = true },
                    border = BorderStroke(1.dp, semantic.income),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(46.dp).testTag("confirm_debt_proof_btn")
                ) {
                    Icon(Icons.Filled.Verified, contentDescription = null, tint = semantic.income, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("تثبيت استلام الإقرار الخطي من الطرف الآخر", color = semantic.income, fontWeight = FontWeight.Bold)
                }
            }

            // Live Legal Message Preview Box
            Text("معاينة نص رسالة الإثبات القانوني:", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, semantic.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = legalMessage,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
                }
            }

            // Payment History & Individual Legal Receipts
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("سجل الدفعات وإيصالات السداد (${payments.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (debt.status != DebtStatus.PAID) {
                        TextButton(onClick = onRequestPayment) {
                            Text(if (isLent) "+ استرداد دفعة" else "+ سداد دفعة", color = accent, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (payments.isEmpty()) {
                item {
                    Text("لم تُسجّل أي دفعات سداد على هذا الدين بعد.", style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
                }
            } else {
                items(payments, key = { it.id }) { payment ->
                    HesabatiCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = MoneyFormatter.format(payment.principalPaid, payment.currencyCode, debtState.useArabicDigits, false),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = semantic.income
                                    )
                                }
                                Text(
                                    text = DebtLegalProofEngine.formatDateTime(payment.paidAtEpochMs) +
                                        if (payment.note.isNotBlank()) " • ${payment.note}" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = semantic.textSecondary
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    val receiptMsg = DebtLegalProofEngine.buildPaymentReceiptLegalMessage(
                                        debt = debt,
                                        payment = payment,
                                        userFullName = debtState.userFullName,
                                        useArabicDigits = debtState.useArabicDigits
                                    )
                                    ShareManager.shareDirectToWhatsAppPhone(context, debt.counterpartyPhone, receiptMsg)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Filled.Receipt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("إيصال", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    if (showConfirmDialog) {
        var confirmNote by remember { mutableStateOf("تم استلام الرد الخطي بالإقرار عبر واتساب") }
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            title = { Text("تأكيد توثيق الإقرار") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("أضف ملاحظة توثق كيفية تأكيد الطرف الآخر للدين (مثلاً: رد بالموافقة عبر واتساب أو توقيع سند PDF):", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = confirmNote,
                        onValueChange = { confirmNote = it },
                        label = { Text("ملاحظة التأكيد") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.runSafely("تم تثبيت توثيق الدين وإقرار الطرف الآخر") {
                        viewModel.repository.markDebtProofConfirmed(debt.id, confirmNote)
                    }
                    showConfirmDialog = false
                }) { Text("تثبيت التوثيق") }
            },
            dismissButton = { TextButton(onClick = { showConfirmDialog = false }) { Text("إلغاء") } }
        )
    }

    if (showEditDetailsDialog) {
        var phone by remember { mutableStateOf(debt.counterpartyPhone) }
        var nationalId by remember { mutableStateOf(debt.counterpartyNationalId) }
        var witness by remember { mutableStateOf(debt.witnessName) }
        var witnessPh by remember { mutableStateOf(debt.witnessPhone) }
        var handover by remember { mutableStateOf(debt.handoverMethod.ifBlank { "نقداً باليد" }) }
        var noteText by remember { mutableStateOf(debt.notes) }
        val focusManager = LocalFocusManager.current

        AlertDialog(
            onDismissRequest = { showEditDetailsDialog = false },
            title = { Text("تعديل بيانات التوثيق") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = phone, onValueChange = { phone = it },
                        label = { Text("هاتف / واتساب الطرف الآخر") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    OutlinedTextField(
                        value = nationalId, onValueChange = { nationalId = it },
                        label = { Text("رقم الهوية / الوثيقة") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    OutlinedTextField(
                        value = witness, onValueChange = { witness = it },
                        label = { Text("اسم الشاهد") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    OutlinedTextField(
                        value = witnessPh, onValueChange = { witnessPh = it },
                        label = { Text("هاتف الشاهد") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    ChipSelectorRow(
                        items = listOf("نقداً باليد" to "نقداً", "تحويل بنكي" to "بنكي", "حوالة مالية" to "حوالة"),
                        selectedKey = handover,
                        onSelect = { handover = it }
                    )
                    OutlinedTextField(
                        value = noteText, onValueChange = { noteText = it },
                        label = { Text("البيان / الملاحظات") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() })
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.runSafely("تم تحديث بيانات التوثيق بنجاح") {
                        viewModel.repository.updateDebtLegalDetails(
                            debtId = debt.id,
                            counterpartyPhone = phone,
                            counterpartyNationalId = nationalId,
                            witnessName = witness,
                            witnessPhone = witnessPh,
                            handoverMethod = handover,
                            notes = noteText
                        )
                    }
                    showEditDetailsDialog = false
                }) { Text("حفظ") }
            },
            dismissButton = { TextButton(onClick = { showEditDetailsDialog = false }) { Text("إلغاء") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AllDebtsReportSheet(
    debtState: DebtUiState,
    viewModel: HesabatiViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = LocalHesabatiColors.current
    var reportText by remember { mutableStateOf("جاري تحضير التقرير...") }
    var isExportingPdf by remember { mutableStateOf(false) }

    LaunchedEffect(debtState.debts, debtState.userFullName, debtState.useArabicDigits) {
        val allPayments = withContext(Dispatchers.IO) {
            viewModel.repository.db.personalWealthDao().getAllDebtPaymentsOnce()
        }
        reportText = DebtLegalProofEngine.buildAllDebtsSummaryReportAsync(
            debts = debtState.debts,
            payments = allPayments,
            userFullName = debtState.userFullName,
            useArabicDigits = debtState.useArabicDigits
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("تقرير الديون والذمم الشامل", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "إغلاق") }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { ShareManager.shareTextViaWhatsAppOrChooser(context, reportText) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF128C7E), contentColor = Color.White),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("واتساب", fontWeight = FontWeight.Bold)
                }
                FilledTonalButton(
                    onClick = {
                        ShareManager.copyToClipboard(context, "تقرير الديون الشامل", reportText)
                        viewModel.showMessage("تم نسخ تقرير الديون الشامل")
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("نسخ")
                }
                FilledTonalButton(
                    enabled = !isExportingPdf,
                    onClick = {
                        if (isExportingPdf) return@FilledTonalButton
                        isExportingPdf = true
                        scope.launch {
                            try {
                                val file = ArabicPdfGenerator.generateReportPdfAsync(
                                    context = context,
                                    title = "تقرير الديون والذمم الشامل",
                                    subtitle = debtState.userFullName.ifBlank { "حساباتي — سجل الديون" },
                                    bodyText = reportText.replace("*", ""),
                                    fileNamePrefix = "debts_portfolio_report"
                                )
                                ShareManager.shareFileViaFileProvider(
                                    context = context,
                                    file = file,
                                    mimeType = "application/pdf",
                                    captionText = "تقرير الديون والذمم الشامل — حساباتي"
                                )
                            } finally {
                                isExportingPdf = false
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isExportingPdf) "جاري..." else "PDF")
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, semantic.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = reportText,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
