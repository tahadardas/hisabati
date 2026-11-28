package com.example.hesabati.feature.transactions

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.accounting.FundingSplit
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.database.JournalLineEntity
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.money.ArabicTextUtils
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.reporting.ShareManager
import com.example.hesabati.core.smart.SmartInputLearningEngine
import com.example.hesabati.core.smart.TransactionEntryDraft
import com.example.hesabati.data.EditableTransactionPayload
import com.example.hesabati.data.HesabatiRepository
import com.example.hesabati.data.LedgerPostingService
import com.example.hesabati.data.OperationRequestIdentity
import com.example.hesabati.feature.dashboard.TransactionRowCard
import com.example.hesabati.viewmodel.HesabatiUiState
import com.example.hesabati.viewmodel.HesabatiViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.util.UUID

@Composable
fun TransactionsScreen(
    uiState: HesabatiUiState,
    viewModel: HesabatiViewModel,
    onSelectTransaction: (FinancialTransactionEntity) -> Unit,
    onOpenNewEntry: (TransactionType) -> Unit,
    onResumeDraft: () -> Unit = {}
) {
    var searchQuery by remember { mutableStateOf("") }
    var filterScope by remember { mutableStateOf("ALL") }

    val filtered = remember(uiState.transactions, searchQuery, filterScope) {
        val normQ = ArabicTextUtils.normalizeArabicSearch(searchQuery)
        uiState.transactions.filter { tx ->
            val matchScope = when (filterScope) {
                "COMPANY" -> tx.transactionType.isCompanyRelated
                "PERSONAL" -> !tx.transactionType.isCompanyRelated
                "REVERSED" -> tx.status == TransactionStatus.REVERSED || tx.transactionType == TransactionType.REVERSAL
                else -> true
            }
            val matchQ = normQ.isBlank() ||
                ArabicTextUtils.normalizeArabicSearch(tx.description).contains(normQ) ||
                ArabicTextUtils.normalizeArabicSearch(tx.transactionType.labelAr).contains(normQ) ||
                tx.documentNumber.contains(normQ, ignoreCase = true) ||
                tx.amount.toPlainString().contains(normQ)
            matchScope && matchQ
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Text("سجل الحركات والقيود", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))

        uiState.savedDraft?.let { draft ->
            SavedDraftResumeCard(
                draft = draft,
                onResume = onResumeDraft,
                onDiscard = { viewModel.clearTransactionDraft(showToast = true) }
            )
            Spacer(Modifier.height(10.dp))
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("ابحث بالبيان، رقم السند، النوع، المبلغ...") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "بحث") },
            trailingIcon = {
                if (searchQuery.isNotBlank()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Filled.Clear, contentDescription = "مسح البحث")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("transactions_search_input")
        )
        Spacer(Modifier.height(8.dp))

        ChipSelectorRow(
            items = listOf("ALL" to "الكل (${uiState.transactions.size})", "COMPANY" to "شركات", "PERSONAL" to "شخصي", "REVERSED" to "قيود عكسية"),
            selectedKey = filterScope,
            onSelect = { filterScope = it }
        )
        Spacer(Modifier.height(10.dp))

        if (filtered.isEmpty()) {
            EmptyStateCard(
                icon = Icons.Filled.ReceiptLong,
                title = "لا توجد حركات مطابقة",
                description = "جرّب تغيير الفلتر أو أضف حركة مالية جديدة.",
                actionText = "حركة جديدة",
                onAction = { onOpenNewEntry(TransactionType.PERSONAL_EXPENSE) }
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.id }) { tx ->
                    TransactionRowCard(
                        tx = tx,
                        useArabicDigits = uiState.prefs.useArabicDigits,
                        hideBalances = uiState.prefs.hideBalances,
                        onClick = { onSelectTransaction(tx) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionDetailSheet(
    transaction: FinancialTransactionEntity,
    uiState: HesabatiUiState,
    viewModel: HesabatiViewModel,
    onEditTransaction: (FinancialTransactionEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var journalLines by remember(transaction.id) { mutableStateOf<List<JournalLineEntity>>(emptyList()) }
    var showReverseDialog by remember { mutableStateOf(false) }
    var reverseReason by remember { mutableStateOf("") }
    val company = remember(transaction.companyId, uiState.companies) {
        transaction.companyId?.let { cid -> uiState.companies.firstOrNull { it.id == cid } }
    }
    val isDayClosed = remember(transaction.id, uiState.dailyClosings) {
        HesabatiRepository.isDayClosed(transaction.transactionDateEpochMs, transaction.companyId, uiState.dailyClosings)
    }
    val canEditBeforeClosing = remember(transaction.id, transaction.status, uiState.dailyClosings, uiState.fiscalYears) {
        HesabatiRepository.canEditTransactionBeforeDailyClosing(transaction, uiState.dailyClosings, uiState.fiscalYears)
    }

    LaunchedEffect(transaction.id) {
        journalLines = viewModel.repository.getJournalLinesForTransaction(transaction.id)
    }

    val detailSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = detailSheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(transaction.transactionType.labelAr, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("${transaction.documentNumber} • ${ReportingEngine.formatDateArabic(transaction.transactionDateEpochMs)}", style = MaterialTheme.typography.bodySmall, color = LocalHesabatiColors.current.textSecondary)
                }
                StatusBadge(
                    text = transaction.status.labelAr,
                    color = if (transaction.status == TransactionStatus.POSTED) LocalHesabatiColors.current.income else LocalHesabatiColors.current.warning
                )
            }

            HesabatiCard {
                Text("المبلغ الأساسي", style = MaterialTheme.typography.labelMedium, color = LocalHesabatiColors.current.textSecondary)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        MoneyFormatter.format(transaction.amount, transaction.currencyCode, uiState.prefs.useArabicDigits),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text("البيان: ${transaction.description}", style = MaterialTheme.typography.bodyMedium)
                if (!transaction.attachmentUri.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text("مرفق السند محفوظ بنجاح", style = MaterialTheme.typography.labelMedium, color = LocalHesabatiColors.current.income)
                }
            }

            Text("القيد المحاسبي الناتج (القيد المزدوج)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            HesabatiCard {
                if (journalLines.isEmpty()) {
                    Text("لا توجد سطور قيد", style = MaterialTheme.typography.bodySmall)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        journalLines.forEach { line ->
                            val isDebit = line.debit > BigDecimal.ZERO
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${if (isDebit) "من حـ/" else "إلى حـ/"} ${line.accountRole.titleAr}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "الكود ${line.accountRole.codePrefix} • ${line.fundingSourceType?.labelAr ?: ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = LocalHesabatiColors.current.textSecondary
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    StatusBadge(
                                        text = if (isDebit) "مدين" else "دائن",
                                        color = if (isDebit) LocalHesabatiColors.current.income else LocalHesabatiColors.current.transfer
                                    )
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            MoneyFormatter.format(if (isDebit) line.debit else line.credit, line.currencyCode, uiState.prefs.useArabicDigits),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            }

            if (company != null) {
                Button(
                    onClick = {
                        val walletName = uiState.wallets.firstOrNull { it.wallet.id == transaction.walletId }?.wallet?.name.orEmpty()
                        val col = uiState.collections.firstOrNull { it.transactionId == transaction.id }
                        val handover = uiState.handovers.firstOrNull { it.transactionId == transaction.id }
                        val compExp = uiState.companyExpenses.firstOrNull { it.transactionId == transaction.id }
                        val splitsSummary = compExp?.let { exp ->
                            uiState.expenseSplits
                                .filter { it.companyExpenseId == exp.id }
                                .joinToString(" + ") { sp ->
                                    "${sp.sourceType.labelAr}: ${MoneyFormatter.format(sp.amount, transaction.currencyCode, uiState.prefs.useArabicDigits)}"
                                }
                        }.orEmpty()
                        val msg = ReportingEngine.buildCompanyTransactionWhatsAppMessage(
                            company = company,
                            transaction = transaction,
                            walletName = walletName,
                            customerName = col?.customerNameSnapshot.orEmpty(),
                            customerPhone = col?.customerPhoneSnapshot.orEmpty(),
                            handoverRecipient = handover?.accountantName.orEmpty(),
                            fundingSourcesSummary = splitsSummary,
                            useArabicDigits = uiState.prefs.useArabicDigits
                        )
                        if (company.primaryAccountantWhatsapp.isBlank()) {
                            viewModel.showMessage("لم يتم تسجيل رقم واتساب للمحاسب — سيتم فتح قائمة المشاركة لاختيار المحادثة")
                        }
                        ShareManager.shareDirectToWhatsAppPhone(
                            context = context,
                            phoneNumber = company.primaryAccountantWhatsapp,
                            text = msg,
                            preferBusiness = false
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LocalHesabatiColors.current.income),
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("send_tx_accountant_whatsapp_button")
                ) {
                    Icon(Icons.Filled.Send, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (company.primaryAccountantName.isNotBlank()) {
                            "إرسال بالواتساب لمحاسب الشركة (${company.primaryAccountantName})"
                        } else {
                            "إرسال بالواتساب لمحاسب الشركة"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (transaction.status == TransactionStatus.POSTED &&
                transaction.transactionType != TransactionType.REVERSAL &&
                transaction.transactionType != TransactionType.YEAR_CLOSING
            ) {
                if (canEditBeforeClosing) {
                    Button(
                        onClick = { onEditTransaction(transaction) },
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("edit_transaction_button")
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("تعديل الحركة (قبل إغلاق اليوم)", fontWeight = FontWeight.Bold)
                    }
                } else if (isDayClosed) {
                    Surface(
                        color = LocalHesabatiColors.current.warning.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = null, tint = LocalHesabatiColors.current.warning, modifier = Modifier.size(18.dp))
                            Text(
                                "تم إغلاق هذا اليوم — لا يمكن التعديل المباشر، ويمكن التصحيح عبر قيد عكسي أدناه.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = { showReverseDialog = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalHesabatiColors.current.expense),
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("reverse_transaction_button")
                ) {
                    Icon(Icons.Filled.Undo, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("تصحيح عبر قيد عكسي (دون حذف القيد المرحّل)")
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showReverseDialog) {
        var reverseIdentity by remember(transaction.id) { mutableStateOf(OperationRequestIdentity()) }
        var lastReverseSig by remember(transaction.id) { mutableStateOf<String?>(null) }
        var isReversing by remember(transaction.id) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!isReversing) showReverseDialog = false },
            title = { Text("تأكيد إنشاء قيد عكسي") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("لا يتم حذف القيود المرحلة أبداً. سيتم إنشاء قيد عكسي متوازن وتوثيقه في سجل التدقيق.")
                    OutlinedTextField(
                        value = reverseReason,
                        onValueChange = { reverseReason = it },
                        label = { Text("سبب التصحيح / العكس") },
                        enabled = !isReversing,
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isReversing,
                    onClick = {
                        val effectiveReason = reverseReason.ifBlank { "تصحيح محاسبي" }
                        val sig = "${transaction.id}|$effectiveReason"
                        if (lastReverseSig != null && lastReverseSig != sig) {
                            reverseIdentity = OperationRequestIdentity()
                        }
                        lastReverseSig = sig
                        val identity = reverseIdentity
                        isReversing = true
                        viewModel.runSafely(
                            successMsg = "تم إنشاء القيد العكسي بنجاح",
                            operationKey = "rev_tx_${identity.idempotencyKey}",
                            onResult = { res ->
                                isReversing = false
                                if (res.isSuccess) {
                                    showReverseDialog = false
                                    onDismiss()
                                }
                            }
                        ) {
                            viewModel.repository.reverseTransaction(
                                originalTransactionId = transaction.id,
                                reason = effectiveReason,
                                idempotencyKey = identity.idempotencyKey,
                                reversalDateEpochMs = identity.operationDateEpochMs
                            )
                        }
                    }
                ) {
                    if (isReversing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري العكس...")
                    } else {
                        Text("تأكيد العكس")
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = !isReversing, onClick = { showReverseDialog = false }) { Text("إلغاء") }
            }
        )
    }
}

private data class QuickEntryInitialState(
    val restoredFromDraft: Boolean,
    val normalizedType: TransactionType,
    val amountText: String,
    val selectedWalletId: String,
    val currencyCode: String,
    val destWalletId: String,
    val selectedCompanyId: String,
    val selectedCustomerId: String?,
    val customerManualName: String,
    val customerManualPhone: String,
    val selectedCategoryId: String,
    val description: String,
    val attachmentUri: String?,
    val splitFromAdvance: String,
    val splitFromCollection: String,
    val splitFromPersonal: String,
    val advSplitWalletId: String,
    val colSplitWalletId: String,
    val personalSplitWalletId: String,
    val splitFromOtherCompany: String,
    val otherCompanyLenderId: String,
    val useMultiSource: Boolean,
    val singleFundingSource: FundingSourceType,
    val handoverSource: FundingSourceType,
    val handoverRecipient: String,
    val salaryFromCompanyCustody: Boolean,
    val fxBoughtCurrency: String,
    val fxBoughtAmount: String,
    val fxCommission: String,
    val requestIdentity: OperationRequestIdentity
)

private fun computeQuickEntryInitialState(
    initialType: TransactionType,
    uiState: HesabatiUiState,
    editingTransaction: FinancialTransactionEntity?,
    existingCollection: com.example.hesabati.core.database.CollectionEntity?,
    existingExpenseSplits: List<com.example.hesabati.core.database.ExpenseFundingSplitEntity>,
    existingHandover: com.example.hesabati.core.database.HandoverEntity?,
    resumeDraft: Boolean
): QuickEntryInitialState {
    val draft = if (editingTransaction == null && resumeDraft) uiState.savedDraft else null
    val rawType = editingTransaction?.transactionType ?: draft?.toTransactionType() ?: initialType
    val normalizedType = when (rawType) {
        TransactionType.PERSONAL_FUNDED_EXPENSE -> TransactionType.COMPANY_EXPENSE
        TransactionType.ADVANCE_RETURN -> TransactionType.CASH_HANDOVER
        else -> rawType
    }
    val walletIds = uiState.wallets.map { it.wallet.id }.toSet()
    val walletId = editingTransaction?.walletId
        ?: draft?.walletId?.takeIf { it in walletIds }
        ?: uiState.prefs.lastWalletId.takeIf { it in walletIds }
        ?: uiState.wallets.firstOrNull()?.wallet?.id.orEmpty()
    val walletCur = uiState.wallets.firstOrNull { it.wallet.id == walletId }?.wallet?.defaultCurrencyCode
    val currency = editingTransaction?.currencyCode
        ?: draft?.currencyCode?.takeIf { it.isNotBlank() }
        ?: walletCur
        ?: uiState.prefs.lastCurrencyCode.ifBlank { uiState.evalCurrency }
    val defaultDest = uiState.wallets.firstOrNull {
        it.wallet.id != walletId && it.wallet.defaultCurrencyCode.equals(currency, true)
    }?.wallet?.id.orEmpty()
    val destId = editingTransaction?.destinationWalletId
        ?: draft?.destWalletId?.takeIf { it in walletIds }
        ?: defaultDest
    val companyId = editingTransaction?.companyId
        ?: draft?.companyId?.takeIf { it.isNotBlank() }
        ?: uiState.prefs.lastCompanyId.ifBlank { uiState.companies.firstOrNull()?.id.orEmpty() }
    val customerId = editingTransaction?.customerId
        ?: draft?.customerId?.takeIf { it.isNotBlank() }
    val manualName = if (editingTransaction != null) {
        if (editingTransaction.customerId == null) existingCollection?.customerNameSnapshot.orEmpty() else ""
    } else {
        draft?.customerManualName.orEmpty()
    }
    val manualPhone = if (editingTransaction != null) {
        if (editingTransaction.customerId == null) existingCollection?.customerPhoneSnapshot.orEmpty() else ""
    } else {
        draft?.customerManualPhone.orEmpty()
    }
    val categoryId = editingTransaction?.categoryId
        ?: draft?.categoryId?.takeIf { it.isNotBlank() }
        ?: uiState.prefs.lastCategoryId.ifBlank { uiState.categories.firstOrNull { !it.isIncome }?.id.orEmpty() }

    val advSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.COMPANY_ADVANCE }
    val colSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.CUSTOMER_COLLECTION }
    val perSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.PERSONAL_CASH }
    val othSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.OTHER_COMPANY_EXCEPTION }

    val singleSource = existingExpenseSplits.firstOrNull()?.sourceType
        ?: if (editingTransaction?.transactionType == TransactionType.PERSONAL_FUNDED_EXPENSE) FundingSourceType.PERSONAL_CASH
        else draft?.toSingleFundingSource() ?: FundingSourceType.COMPANY_ADVANCE

    val hSource = existingHandover?.sourceType
        ?: if (editingTransaction?.transactionType == TransactionType.ADVANCE_RETURN) FundingSourceType.COMPANY_ADVANCE
        else draft?.toHandoverSource() ?: FundingSourceType.CUSTOMER_COLLECTION

    val salaryCustody = if (editingTransaction != null) {
        editingTransaction.transactionType in listOf(TransactionType.SALARY, TransactionType.BONUS) && !editingTransaction.companyId.isNullOrBlank()
    } else {
        draft?.salaryFromCompanyCustody ?: false
    }

    val restoredKey = draft?.operationIdempotencyKey?.takeIf { it.isNotBlank() }
    val restoredDate = draft?.operationDateEpochMs?.takeIf { it > 0L }
    val identity = if (restoredKey != null && restoredDate != null) {
        OperationRequestIdentity(restoredKey, restoredDate)
    } else {
        OperationRequestIdentity()
    }

    return QuickEntryInitialState(
        restoredFromDraft = draft != null,
        normalizedType = normalizedType,
        amountText = editingTransaction?.amount?.stripTrailingZeros()?.toPlainString() ?: draft?.amountText.orEmpty(),
        selectedWalletId = walletId,
        currencyCode = currency,
        destWalletId = destId,
        selectedCompanyId = companyId,
        selectedCustomerId = customerId,
        customerManualName = manualName,
        customerManualPhone = manualPhone,
        selectedCategoryId = categoryId,
        description = editingTransaction?.description ?: draft?.description.orEmpty(),
        attachmentUri = editingTransaction?.attachmentUri ?: draft?.attachmentUri?.takeIf { it.isNotBlank() },
        splitFromAdvance = advSplit?.amount?.stripTrailingZeros()?.toPlainString() ?: draft?.splitFromAdvance.orEmpty(),
        splitFromCollection = colSplit?.amount?.stripTrailingZeros()?.toPlainString() ?: draft?.splitFromCollection.orEmpty(),
        splitFromPersonal = perSplit?.amount?.stripTrailingZeros()?.toPlainString() ?: draft?.splitFromPersonal.orEmpty(),
        advSplitWalletId = advSplit?.walletId ?: walletId,
        colSplitWalletId = colSplit?.walletId ?: walletId,
        personalSplitWalletId = perSplit?.walletId ?: walletId,
        splitFromOtherCompany = othSplit?.amount?.stripTrailingZeros()?.toPlainString().orEmpty(),
        otherCompanyLenderId = uiState.companies.firstOrNull { it.id != companyId }?.id.orEmpty(),
        useMultiSource = if (editingTransaction != null) existingExpenseSplits.size > 1 else draft?.useMultiSource ?: false,
        singleFundingSource = singleSource,
        handoverSource = hSource,
        handoverRecipient = existingHandover?.accountantName ?: draft?.handoverRecipient.orEmpty(),
        salaryFromCompanyCustody = salaryCustody,
        fxBoughtCurrency = editingTransaction?.secondaryCurrencyCode
            ?: draft?.fxBoughtCurrency?.takeIf { it.isNotBlank() }
            ?: if (currency == "USD") "SYP" else "USD",
        fxBoughtAmount = editingTransaction?.secondaryAmount?.stripTrailingZeros()?.toPlainString()
            ?: draft?.fxBoughtAmount.orEmpty(),
        fxCommission = draft?.fxCommission.orEmpty(),
        requestIdentity = identity
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickTransactionEntrySheet(
    initialType: TransactionType,
    uiState: HesabatiUiState,
    viewModel: HesabatiViewModel,
    editingTransaction: FinancialTransactionEntity? = null,
    resumeDraft: Boolean = false,
    onDismiss: () -> Unit
) {
    val editingTxId = editingTransaction?.id
    val isEditMode = editingTransaction != null
    val isFullEditSupported = editingTransaction == null || HesabatiRepository.isFullyEditableType(editingTransaction.transactionType)

    val existingCollection = remember(editingTxId, uiState.collections) {
        if (editingTxId == null) null else uiState.collections.firstOrNull { it.transactionId == editingTxId }
    }
    val existingCompanyExpense = remember(editingTxId, uiState.companyExpenses) {
        if (editingTxId == null) null else uiState.companyExpenses.firstOrNull { it.transactionId == editingTxId }
    }
    val existingCompanyExpenseId = existingCompanyExpense?.id
    val existingExpenseSplits = remember(existingCompanyExpenseId, uiState.expenseSplits) {
        if (existingCompanyExpenseId == null) emptyList() else uiState.expenseSplits.filter { it.companyExpenseId == existingCompanyExpenseId }
    }
    val existingHandover = remember(editingTxId, uiState.handovers) {
        if (editingTxId == null) null else uiState.handovers.firstOrNull { it.transactionId == editingTxId }
    }

    val initState = remember(editingTxId, resumeDraft) {
        computeQuickEntryInitialState(
            initialType = initialType,
            uiState = uiState,
            editingTransaction = editingTransaction,
            existingCollection = existingCollection,
            existingExpenseSplits = existingExpenseSplits,
            existingHandover = existingHandover,
            resumeDraft = resumeDraft
        )
    }

    var restoredFromDraft by remember(editingTxId, resumeDraft) { mutableStateOf(initState.restoredFromDraft) }
    var selectedType by remember(editingTxId, resumeDraft) { mutableStateOf(initState.normalizedType) }
    var amountText by remember(editingTxId, resumeDraft) { mutableStateOf(initState.amountText) }
    var selectedWalletId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.selectedWalletId) }
    var currencyCode by remember(editingTxId, resumeDraft) { mutableStateOf(initState.currencyCode) }
    var destWalletId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.destWalletId) }
    var selectedCompanyId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.selectedCompanyId) }
    var selectedCustomerId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.selectedCustomerId) }
    var customerManualName by remember(editingTxId, resumeDraft) { mutableStateOf(initState.customerManualName) }
    var customerManualPhone by remember(editingTxId, resumeDraft) { mutableStateOf(initState.customerManualPhone) }
    var selectedCategoryId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.selectedCategoryId) }
    var description by remember(editingTxId, resumeDraft) { mutableStateOf(initState.description) }
    var attachmentUri by remember(editingTxId, resumeDraft) { mutableStateOf(initState.attachmentUri) }

    var splitFromAdvance by remember(editingTxId, resumeDraft) { mutableStateOf(initState.splitFromAdvance) }
    var splitFromCollection by remember(editingTxId, resumeDraft) { mutableStateOf(initState.splitFromCollection) }
    var splitFromPersonal by remember(editingTxId, resumeDraft) { mutableStateOf(initState.splitFromPersonal) }
    var advSplitWalletId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.advSplitWalletId) }
    var colSplitWalletId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.colSplitWalletId) }
    var personalSplitWalletId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.personalSplitWalletId) }
    var splitFromOtherCompany by remember(editingTxId, resumeDraft) { mutableStateOf(initState.splitFromOtherCompany) }
    var otherCompanyLenderId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.otherCompanyLenderId) }
    var otherCompanyLenderSource by remember(editingTxId, resumeDraft) { mutableStateOf(FundingSourceType.COMPANY_ADVANCE) }
    var otherCompanySplitWalletId by remember(editingTxId, resumeDraft) { mutableStateOf(initState.selectedWalletId) }
    var useMultiSource by remember(editingTxId, resumeDraft) { mutableStateOf(initState.useMultiSource) }
    var singleFundingSource by remember(editingTxId, resumeDraft) { mutableStateOf(initState.singleFundingSource) }

    var handoverSource by remember(editingTxId, resumeDraft) { mutableStateOf(initState.handoverSource) }
    var handoverRecipient by remember(editingTxId, resumeDraft) { mutableStateOf(initState.handoverRecipient) }
    var salaryFromCompanyCustody by remember(editingTxId, resumeDraft) { mutableStateOf(initState.salaryFromCompanyCustody) }

    var fxBoughtCurrency by remember(editingTxId, resumeDraft) { mutableStateOf(initState.fxBoughtCurrency) }
    var fxBoughtAmount by remember(editingTxId, resumeDraft) { mutableStateOf(initState.fxBoughtAmount) }
    var fxCommission by remember(editingTxId, resumeDraft) { mutableStateOf(initState.fxCommission) }

    var requestIdentity by remember(editingTxId, resumeDraft) { mutableStateOf(initState.requestIdentity) }
    var lastAttemptedPayloadSig by remember(editingTxId) { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var showExitGuardDialog by remember { mutableStateOf(false) }
    var wasExplicitlyDiscarded by remember { mutableStateOf(false) }
    var wasSubmittedSuccessfully by remember { mutableStateOf(false) }
    var autoDraftSavedVisible by remember { mutableStateOf(initState.restoredFromDraft) }
    var savingsProtectionMessage by remember { mutableStateOf<String?>(null) }
    var savingsProtectionAddAnother by remember { mutableStateOf(false) }

    fun buildCurrentDraft(): TransactionEntryDraft = TransactionEntryDraft(
        transactionTypeName = selectedType.name,
        amountText = amountText,
        currencyCode = currencyCode,
        walletId = selectedWalletId,
        destWalletId = destWalletId,
        companyId = selectedCompanyId,
        customerId = selectedCustomerId.orEmpty(),
        customerManualName = customerManualName,
        customerManualPhone = customerManualPhone,
        categoryId = selectedCategoryId,
        description = description,
        attachmentUri = attachmentUri.orEmpty(),
        useMultiSource = useMultiSource,
        singleFundingSourceName = singleFundingSource.name,
        splitFromAdvance = splitFromAdvance,
        splitFromCollection = splitFromCollection,
        splitFromPersonal = splitFromPersonal,
        handoverSourceName = handoverSource.name,
        handoverRecipient = handoverRecipient,
        salaryFromCompanyCustody = salaryFromCompanyCustody,
        fxBoughtCurrency = fxBoughtCurrency,
        fxBoughtAmount = fxBoughtAmount,
        fxCommission = fxCommission,
        savedAtEpochMs = System.currentTimeMillis(),
        operationIdempotencyKey = requestIdentity.idempotencyKey,
        operationDateEpochMs = requestIdentity.operationDateEpochMs
    )

    fun applyDraft(draft: TransactionEntryDraft) {
        selectedType = when (val t = draft.toTransactionType()) {
            TransactionType.PERSONAL_FUNDED_EXPENSE -> TransactionType.COMPANY_EXPENSE
            TransactionType.ADVANCE_RETURN -> TransactionType.CASH_HANDOVER
            else -> t
        }
        amountText = draft.amountText
        if (draft.currencyCode.isNotBlank()) currencyCode = draft.currencyCode
        if (draft.walletId.isNotBlank() && uiState.wallets.any { it.wallet.id == draft.walletId }) {
            selectedWalletId = draft.walletId
        }
        if (draft.destWalletId.isNotBlank() && uiState.wallets.any { it.wallet.id == draft.destWalletId }) {
            destWalletId = draft.destWalletId
        }
        if (draft.companyId.isNotBlank()) selectedCompanyId = draft.companyId
        selectedCustomerId = draft.customerId.ifBlank { null }
        customerManualName = draft.customerManualName
        customerManualPhone = draft.customerManualPhone
        if (draft.categoryId.isNotBlank()) selectedCategoryId = draft.categoryId
        description = draft.description
        attachmentUri = draft.attachmentUri.ifBlank { null }
        useMultiSource = draft.useMultiSource
        singleFundingSource = draft.toSingleFundingSource()
        splitFromAdvance = draft.splitFromAdvance
        splitFromCollection = draft.splitFromCollection
        splitFromPersonal = draft.splitFromPersonal
        handoverSource = draft.toHandoverSource()
        handoverRecipient = draft.handoverRecipient
        salaryFromCompanyCustody = draft.salaryFromCompanyCustody
        if (draft.fxBoughtCurrency.isNotBlank()) fxBoughtCurrency = draft.fxBoughtCurrency
        fxBoughtAmount = draft.fxBoughtAmount
        fxCommission = draft.fxCommission
        if (draft.operationIdempotencyKey.isNotBlank() && draft.operationDateEpochMs > 0L) {
            requestIdentity = OperationRequestIdentity(draft.operationIdempotencyKey, draft.operationDateEpochMs)
        }
        lastAttemptedPayloadSig = null
        restoredFromDraft = true
    }

    val hasUnsavedChanges = if (isEditMode && editingTransaction != null) {
        amountText != editingTransaction.amount.stripTrailingZeros().toPlainString() ||
            description != editingTransaction.description ||
            selectedWalletId != editingTransaction.walletId.orEmpty() ||
            currencyCode != editingTransaction.currencyCode
    } else {
        amountText.isNotBlank() ||
            description.isNotBlank() ||
            customerManualName.isNotBlank() ||
            customerManualPhone.isNotBlank() ||
            handoverRecipient.isNotBlank() ||
            fxBoughtAmount.isNotBlank() ||
            splitFromAdvance.isNotBlank() ||
            splitFromCollection.isNotBlank() ||
            splitFromPersonal.isNotBlank() ||
            attachmentUri != null
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) attachmentUri = uri.toString()
    }

    val supportedTypes = listOf(
        TransactionType.CUSTOMER_COLLECTION,
        TransactionType.COMPANY_EXPENSE,
        TransactionType.PERSONAL_EXPENSE,
        TransactionType.COMPANY_ADVANCE,
        TransactionType.CASH_HANDOVER,
        TransactionType.WALLET_TRANSFER,
        TransactionType.SALARY,
        TransactionType.PERSONAL_INCOME,
        TransactionType.REIMBURSEMENT,
        TransactionType.FX_BUY,
        TransactionType.FX_SELL,
        TransactionType.OPENING_BALANCE
    )

    val isFxType = selectedType == TransactionType.FX_BUY || selectedType == TransactionType.FX_SELL

    fun buildCompanyExpenseSplits(comp: com.example.hesabati.core.database.CompanyEntity, totalAmt: BigDecimal): List<FundingSplit> {
        return if (useMultiSource) {
            buildList {
                (splitFromAdvance.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    add(FundingSplit(FundingSourceType.COMPANY_ADVANCE, advSplitWalletId.ifBlank { selectedWalletId }, comp.ownerId, it))
                }
                (splitFromCollection.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    add(FundingSplit(FundingSourceType.CUSTOMER_COLLECTION, colSplitWalletId.ifBlank { selectedWalletId }, comp.ownerId, it))
                }
                (splitFromPersonal.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    add(FundingSplit(FundingSourceType.PERSONAL_CASH, personalSplitWalletId.ifBlank { selectedWalletId }, PERSONAL_OWNER_ID, it))
                }
                (splitFromOtherCompany.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    val lenderComp = uiState.companies.firstOrNull { c -> c.id == otherCompanyLenderId }
                        ?: throw IllegalArgumentException("يرجى اختيار الشركة المموّلة للتمويل الاستثنائي")
                    add(
                        FundingSplit(
                            sourceType = FundingSourceType.OTHER_COMPANY_EXCEPTION,
                            walletId = otherCompanySplitWalletId.ifBlank { selectedWalletId },
                            ownerId = lenderComp.ownerId,
                            amount = it,
                            otherCompanyId = lenderComp.id,
                            allowIntercompanyException = true,
                            lenderSourceType = otherCompanyLenderSource
                        )
                    )
                }
            }
        } else {
            val lenderComp = if (singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION) {
                uiState.companies.firstOrNull { c -> c.id == otherCompanyLenderId }
                    ?: throw IllegalArgumentException("يرجى اختيار الشركة المموّلة")
            } else null
            val owner = when (singleFundingSource) {
                FundingSourceType.PERSONAL_CASH -> PERSONAL_OWNER_ID
                FundingSourceType.OTHER_COMPANY_EXCEPTION -> lenderComp!!.ownerId
                else -> comp.ownerId
            }
            listOf(
                FundingSplit(
                    sourceType = singleFundingSource,
                    walletId = selectedWalletId,
                    ownerId = owner,
                    amount = totalAmt,
                    otherCompanyId = lenderComp?.id,
                    allowIntercompanyException = singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION,
                    lenderSourceType = otherCompanyLenderSource
                )
            )
        }
    }

    fun resetForNext() {
        amountText = ""
        description = ""
        selectedCustomerId = null
        customerManualName = ""
        customerManualPhone = ""
        handoverRecipient = ""
        splitFromAdvance = ""
        splitFromCollection = ""
        splitFromPersonal = ""
        splitFromOtherCompany = ""
        fxBoughtAmount = ""
        fxCommission = ""
        attachmentUri = null
        requestIdentity = OperationRequestIdentity()
        lastAttemptedPayloadSig = null
        isSaving = false
    }

    fun computeCurrentFormSignature(): String = listOf(
        selectedType.name, amountText.trim(), currencyCode.uppercase(), selectedWalletId, destWalletId,
        selectedCompanyId, selectedCustomerId.orEmpty(), customerManualName.trim(), customerManualPhone.trim(),
        selectedCategoryId, description.trim(), attachmentUri.orEmpty(), useMultiSource.toString(),
        singleFundingSource.name, splitFromAdvance.trim(), splitFromCollection.trim(), splitFromPersonal.trim(),
        splitFromOtherCompany.trim(), otherCompanyLenderId, otherCompanyLenderSource.name,
        advSplitWalletId, colSplitWalletId, personalSplitWalletId, otherCompanySplitWalletId,
        handoverSource.name, handoverRecipient.trim(), salaryFromCompanyCustody.toString(),
        fxBoughtCurrency.uppercase(), fxBoughtAmount.trim(), fxCommission.trim()
    ).joinToString("|")

    fun submit(addAnother: Boolean, allowAutoReleaseSavings: Boolean = false) {
        if (isSaving) return
        val amt = amountText.toBigDecimalOrNull()
        if (isFullEditSupported && (amt == null || amt <= BigDecimal.ZERO)) {
            viewModel.showMessage("يرجى إدخال مبلغ صحيح أكبر من صفر")
            return
        }
        if (isFullEditSupported && selectedWalletId.isBlank()) {
            viewModel.showMessage("لا توجد محفظة مختارة بعملة $currencyCode. اختر محفظة أو أنشئ حساباً بعملة $currencyCode أولاً")
            return
        }
        val chosenSourceWallet = uiState.wallets.firstOrNull { it.wallet.id == selectedWalletId }?.wallet
        if (isFullEditSupported && chosenSourceWallet != null && !chosenSourceWallet.defaultCurrencyCode.equals(currencyCode, ignoreCase = true)) {
            viewModel.showMessage("الحساب «${chosenSourceWallet.name}» مخصّص لعملة ${chosenSourceWallet.defaultCurrencyCode} فقط ولا يقبل قيوداً بعملة $currencyCode")
            return
        }
        if (isFullEditSupported && (selectedType == TransactionType.WALLET_TRANSFER || isFxType)) {
            val expectedDestCur = if (isFxType) fxBoughtCurrency else currencyCode
            val chosenDestWallet = uiState.wallets.firstOrNull { it.wallet.id == destWalletId }?.wallet
            if (chosenDestWallet == null) {
                viewModel.showMessage("يرجى اختيار أو إنشاء المحفظة المستلمة بعملة $expectedDestCur أولاً")
                return
            }
            if (!chosenDestWallet.defaultCurrencyCode.equals(expectedDestCur, ignoreCase = true)) {
                viewModel.showMessage("المحفظة المستلمة «${chosenDestWallet.name}» بعملة ${chosenDestWallet.defaultCurrencyCode} ولا تقبل قيوداً بعملة $expectedDestCur")
                return
            }
        }
        val formSig = computeCurrentFormSignature()
        if (lastAttemptedPayloadSig != null && lastAttemptedPayloadSig != formSig) {
            requestIdentity = OperationRequestIdentity()
        }
        lastAttemptedPayloadSig = formSig
        val currentIdentity = requestIdentity
        val currentKey = currentIdentity.idempotencyKey
        val currentDateEpochMs = currentIdentity.operationDateEpochMs
        val opKey = if (editingTransaction != null) "edit_tx_${editingTransaction.id}" else "post_tx_$currentKey"
        if (viewModel.isOperationInFlight(opKey)) return
        isSaving = true

        if (editingTransaction != null) {
            viewModel.runSafely(
                successMsg = "تم تعديل الحركة قبل إغلاق اليوم بنجاح",
                operationKey = opKey,
                onResult = { res ->
                    isSaving = false
                    if (res.isSuccess) {
                        onDismiss()
                    }
                }
            ) {
                val comp = uiState.companies.firstOrNull { it.id == selectedCompanyId }
                val splits = if (selectedType == TransactionType.COMPANY_EXPENSE && comp != null) {
                    buildCompanyExpenseSplits(comp, amt ?: editingTransaction.amount)
                } else emptyList()

                viewModel.repository.editTransactionBeforeDailyClosing(
                    originalTransactionId = editingTransaction.id,
                    payload = EditableTransactionPayload(
                        amount = amt ?: editingTransaction.amount,
                        currencyCode = currencyCode,
                        walletId = selectedWalletId.ifBlank { editingTransaction.walletId },
                        destinationWalletId = destWalletId.ifBlank { editingTransaction.destinationWalletId },
                        companyId = selectedCompanyId.ifBlank { editingTransaction.companyId },
                        customerId = selectedCustomerId,
                        customerNameFallback = customerManualName.ifBlank { existingCollection?.customerNameSnapshot.orEmpty() },
                        customerPhoneFallback = customerManualPhone.ifBlank { existingCollection?.customerPhoneSnapshot.orEmpty() },
                        categoryId = selectedCategoryId.ifBlank { null },
                        description = description,
                        attachmentUri = attachmentUri,
                        fundingSplits = splits,
                        singleFundingSource = singleFundingSource,
                        handoverSource = handoverSource,
                        handoverRecipient = handoverRecipient,
                        salaryFromCompanyCustody = salaryFromCompanyCustody,
                        fxBoughtAmount = fxBoughtAmount.toBigDecimalOrNull(),
                        fxBoughtCurrency = fxBoughtCurrency,
                        fxCommission = fxCommission.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                        evalCurrency = uiState.evalCurrency
                    )
                )
            }
            return
        }

        val validAmt = amt ?: run {
            isSaving = false
            return
        }
        viewModel.runSafely(
            successMsg = "تم حفظ وترحيل القيد المحاسبي بنجاح",
            operationKey = opKey,
            onResult = { res ->
                isSaving = false
                if (res.isSuccess) {
                    wasSubmittedSuccessfully = true
                    restoredFromDraft = false
                    autoDraftSavedVisible = false
                    if (addAnother) {
                        wasSubmittedSuccessfully = false
                        resetForNext()
                    } else {
                        onDismiss()
                    }
                } else {
                    val errMsg = res.exceptionOrNull()?.message.orEmpty()
                    if (errMsg.startsWith(LedgerPostingService.SAVINGS_PROTECTION_PREFIX)) {
                        savingsProtectionAddAnother = addAnother
                        savingsProtectionMessage = errMsg.removePrefix(LedgerPostingService.SAVINGS_PROTECTION_PREFIX).trim()
                    }
                }
            }
        ) {
            when (selectedType) {
                TransactionType.COMPANY_ADVANCE -> {
                    require(selectedCompanyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postCompanyAdvance(
                        companyId = selectedCompanyId,
                        walletId = selectedWalletId,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        description = description,
                        attachmentUri = attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.CUSTOMER_COLLECTION -> {
                    require(selectedCompanyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postCustomerCollection(
                        companyId = selectedCompanyId,
                        customerId = selectedCustomerId,
                        customerNameFallback = customerManualName.ifBlank { "زبون نقدي" },
                        customerPhoneFallback = customerManualPhone,
                        customerAccountNumberFallback = "",
                        walletId = selectedWalletId,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        description = description,
                        attachmentUri = attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.COMPANY_EXPENSE -> {
                    require(selectedCompanyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    val comp = uiState.companies.firstOrNull { it.id == selectedCompanyId }
                        ?: throw IllegalArgumentException("يرجى اختيار الشركة")
                    val splits = buildCompanyExpenseSplits(comp, validAmt)
                    viewModel.repository.postCompanyExpense(
                        companyId = selectedCompanyId,
                        expenseCategory = description.ifBlank { "مصروف شركة" },
                        totalAmount = validAmt,
                        currencyCode = currencyCode,
                        splits = splits,
                        description = description.ifBlank { "مصروف شركة" },
                        attachmentUri = attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey,
                        allowAutoReleaseSavings = allowAutoReleaseSavings
                    )
                }
                TransactionType.CASH_HANDOVER -> {
                    require(selectedCompanyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postCashHandover(
                        companyId = selectedCompanyId,
                        walletId = selectedWalletId,
                        sourceType = handoverSource,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        accountantName = handoverRecipient,
                        notes = description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.REIMBURSEMENT -> {
                    require(selectedCompanyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postReimbursement(
                        companyId = selectedCompanyId,
                        personalWalletId = selectedWalletId,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        description = description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.SALARY, TransactionType.BONUS -> {
                    viewModel.repository.postSalaryOrBonus(
                        personalWalletId = selectedWalletId,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        isBonus = selectedType == TransactionType.BONUS,
                        description = description,
                        fromCompanyId = if (salaryFromCompanyCustody) selectedCompanyId.takeIf { it.isNotBlank() } else null,
                        fromCompanyWalletId = if (salaryFromCompanyCustody) selectedWalletId else null,
                        fromCompanySourceType = if (salaryFromCompanyCustody) handoverSource else null,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.PERSONAL_INCOME -> {
                    viewModel.repository.postPersonalIncome(
                        walletId = selectedWalletId,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        categoryId = selectedCategoryId.takeIf { it.isNotBlank() },
                        description = description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.PERSONAL_EXPENSE -> {
                    viewModel.repository.postPersonalExpense(
                        walletId = selectedWalletId,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        categoryId = selectedCategoryId.takeIf { it.isNotBlank() },
                        description = description,
                        attachmentUri = attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey,
                        allowAutoReleaseSavings = allowAutoReleaseSavings
                    )
                }
                TransactionType.WALLET_TRANSFER -> {
                    val transferOwner = if (selectedCompanyId.isNotBlank() && singleFundingSource != FundingSourceType.PERSONAL_CASH) {
                        uiState.companies.firstOrNull { it.id == selectedCompanyId }?.ownerId ?: PERSONAL_OWNER_ID
                    } else PERSONAL_OWNER_ID
                    viewModel.repository.postWalletTransfer(
                        ownerId = transferOwner,
                        companyId = if (transferOwner == PERSONAL_OWNER_ID) null else selectedCompanyId,
                        fundingSourceType = if (transferOwner == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else singleFundingSource,
                        fromWalletId = selectedWalletId,
                        toWalletId = destWalletId,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        description = description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.FX_BUY, TransactionType.FX_SELL -> {
                    val bought = fxBoughtAmount.toBigDecimalOrNull() ?: throw IllegalArgumentException("أدخل المبلغ المقابل للعملة المستلمة")
                    viewModel.repository.postFxExchange(
                        ownerId = PERSONAL_OWNER_ID,
                        fromWalletId = selectedWalletId,
                        toWalletId = destWalletId,
                        soldAmount = validAmt,
                        soldCurrency = currencyCode,
                        boughtAmount = bought,
                        boughtCurrency = fxBoughtCurrency,
                        commissionInSold = fxCommission.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                        functionalCurrency = uiState.evalCurrency,
                        functionalValue = null,
                        isBuy = selectedType == TransactionType.FX_BUY,
                        description = description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey,
                        allowAutoReleaseSavings = allowAutoReleaseSavings
                    )
                }
                TransactionType.OPENING_BALANCE -> {
                    val owner = if (selectedCompanyId.isNotBlank() && singleFundingSource != FundingSourceType.PERSONAL_CASH) {
                        uiState.companies.firstOrNull { it.id == selectedCompanyId }?.ownerId ?: PERSONAL_OWNER_ID
                    } else PERSONAL_OWNER_ID
                    viewModel.repository.postOpeningBalance(
                        ownerId = owner,
                        companyId = if (owner == PERSONAL_OWNER_ID) null else selectedCompanyId,
                        walletId = selectedWalletId,
                        fundingSourceType = if (owner == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else singleFundingSource,
                        amount = validAmt,
                        currencyCode = currencyCode,
                        description = description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                else -> Unit
            }
            viewModel.securityManager.rememberLastEntryDefaults(
                companyId = selectedCompanyId.takeIf { it.isNotBlank() },
                walletId = selectedWalletId,
                currencyCode = currencyCode,
                categoryId = selectedCategoryId.takeIf { it.isNotBlank() }
            )
            viewModel.clearTransactionDraftImmediate()
        }
    }

    // Automatic Draft Mode: continuously persists unfinished input (debounced 350ms) so even
    // unexpected exit, app switch, or system kill preserves the user's draft automatically.
    val currentHasUnsaved by rememberUpdatedState(hasUnsavedChanges)
    val currentIsSaving by rememberUpdatedState(isSaving)
    val currentSubmitted by rememberUpdatedState(wasSubmittedSuccessfully)
    val currentDiscarded by rememberUpdatedState(wasExplicitlyDiscarded)
    val currentBuildDraft by rememberUpdatedState(::buildCurrentDraft)

    LaunchedEffect(
        isEditMode,
        selectedType,
        amountText,
        currencyCode,
        selectedWalletId,
        destWalletId,
        selectedCompanyId,
        selectedCustomerId,
        customerManualName,
        customerManualPhone,
        selectedCategoryId,
        description,
        attachmentUri,
        useMultiSource,
        singleFundingSource,
        splitFromAdvance,
        splitFromCollection,
        splitFromPersonal,
        handoverSource,
        handoverRecipient,
        salaryFromCompanyCustody,
        fxBoughtCurrency,
        fxBoughtAmount,
        fxCommission
    ) {
        if (!isEditMode && !isSaving && !wasExplicitlyDiscarded && !wasSubmittedSuccessfully && hasUnsavedChanges) {
            delay(350L)
            if (!isSaving && !wasExplicitlyDiscarded && !wasSubmittedSuccessfully) {
                viewModel.saveTransactionDraft(buildCurrentDraft(), showToast = false)
                autoDraftSavedVisible = true
            }
        }
    }

    DisposableEffect(isEditMode) {
        onDispose {
            if (!isEditMode && !currentSubmitted && !currentDiscarded && currentHasUnsaved) {
                viewModel.saveTransactionDraft(currentBuildDraft(), showToast = false)
            }
        }
    }

    val focusManager = LocalFocusManager.current
    val entrySheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            if (target == SheetValue.Hidden && currentHasUnsaved && !currentIsSaving) {
                showExitGuardDialog = true
                false
            } else {
                true
            }
        }
    )

    fun requestClose() {
        if (hasUnsavedChanges && !isSaving) {
            showExitGuardDialog = true
        } else {
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = { requestClose() },
        sheetState = entrySheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        if (isEditMode) "تعديل حركة قبل إغلاق اليوم" else "تسجيل حركة مالية جديدة",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (!isEditMode && autoDraftSavedVisible && hasUnsavedChanges) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Filled.CloudDone,
                                contentDescription = null,
                                tint = LocalHesabatiColors.current.income,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "وضع المسودة مفعّل — يتم الحفظ تلقائياً",
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalHesabatiColors.current.income,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!isEditMode && hasUnsavedChanges) {
                        IconButton(
                            onClick = {
                                viewModel.saveTransactionDraft(buildCurrentDraft(), showToast = true)
                                onDismiss()
                            },
                            modifier = Modifier.testTag("entry_save_draft_icon_button")
                        ) {
                            Icon(
                                Icons.Filled.Drafts,
                                contentDescription = "حفظ كمسودة",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(
                        onClick = { requestClose() },
                        modifier = Modifier.testTag("entry_close_button")
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                    }
                }
            }

            if (!isEditMode && restoredFromDraft) {
                Surface(
                    color = LocalHesabatiColors.current.warning.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Drafts, contentDescription = null, tint = LocalHesabatiColors.current.warning, modifier = Modifier.size(18.dp))
                            Text("تم استرجاع المسودة تلقائياً", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(onClick = {
                            wasExplicitlyDiscarded = true
                            viewModel.clearTransactionDraft(showToast = true)
                            restoredFromDraft = false
                            autoDraftSavedVisible = false
                            resetForNext()
                            wasExplicitlyDiscarded = false
                        }) {
                            Text("بدء قيد جديد")
                        }
                    }
                }
            } else if (!isEditMode && uiState.savedDraft != null && !hasUnsavedChanges) {
                val existingDraft = uiState.savedDraft
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("لديك مسودة محفوظة", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(existingDraft.summaryArabic(), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { applyDraft(existingDraft) }) {
                                Text("استرجاع", fontWeight = FontWeight.Bold)
                            }
                            TextButton(onClick = { viewModel.clearTransactionDraft(showToast = true) }) {
                                Text("حذف", color = LocalHesabatiColors.current.expense)
                            }
                        }
                    }
                }
            }

            if (isEditMode && editingTransaction != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (isFullEditSupported) {
                            "السند ${editingTransaction.documentNumber} (${editingTransaction.transactionType.labelAr}) • سيتم عكس القيد السابق وترحيل القيد المعدّل تلقائياً ضمن نفس اليوم."
                        } else {
                            "السند ${editingTransaction.documentNumber} (${editingTransaction.transactionType.labelAr}) • يمكنك تعديل البيان والملاحظات مباشرة قبل إغلاق اليوم."
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            } else {
                ChipSelectorRow(
                    items = supportedTypes.map { it.name to it.labelAr },
                    selectedKey = selectedType.name,
                    onSelect = { selectedType = TransactionType.valueOf(it) }
                )
            }

            if (isFullEditSupported) {
            AmountFieldWithCalculator(
                value = amountText,
                onValueChange = { amountText = it },
                label = if (isFxType) "المبلغ المدفوع / المباع" else "المبلغ",
                currencyCode = currencyCode,
                testTag = "entry_amount_input"
            )

            val selectedWalletObj = uiState.wallets.firstOrNull { it.wallet.id == selectedWalletId }?.wallet
            val walletsForCurrency = uiState.wallets.filter {
                it.wallet.defaultCurrencyCode.equals(currencyCode, ignoreCase = true)
            }
            val destTargetCurrency = if (isFxType) fxBoughtCurrency else currencyCode
            val destWalletsForCurrency = uiState.wallets.filter {
                it.wallet.defaultCurrencyCode.equals(destTargetCurrency, ignoreCase = true) &&
                    (isFxType || it.wallet.id != selectedWalletId)
            }

            // Keep source wallet synced if wallets list changes (e.g. after 1-tap wallet creation)
            LaunchedEffect(uiState.wallets, currencyCode) {
                val curMatch = uiState.wallets.firstOrNull {
                    it.wallet.id == selectedWalletId && it.wallet.defaultCurrencyCode.equals(currencyCode, true)
                }
                if (curMatch == null) {
                    selectedWalletId = uiState.wallets.firstOrNull {
                        it.wallet.defaultCurrencyCode.equals(currencyCode, true)
                    }?.wallet?.id.orEmpty()
                }
                val firstCurWallet = uiState.wallets.firstOrNull { it.wallet.defaultCurrencyCode.equals(currencyCode, true) }?.wallet?.id.orEmpty()
                if (walletsForCurrency.none { it.wallet.id == advSplitWalletId }) advSplitWalletId = firstCurWallet
                if (walletsForCurrency.none { it.wallet.id == colSplitWalletId }) colSplitWalletId = firstCurWallet
                if (walletsForCurrency.none { it.wallet.id == personalSplitWalletId }) personalSplitWalletId = firstCurWallet
                if (walletsForCurrency.none { it.wallet.id == otherCompanySplitWalletId }) otherCompanySplitWalletId = firstCurWallet
            }
            LaunchedEffect(uiState.wallets, destTargetCurrency, selectedWalletId, selectedType) {
                if (selectedType == TransactionType.WALLET_TRANSFER || isFxType) {
                    val validDest = destWalletsForCurrency.any { it.wallet.id == destWalletId }
                    if (!validDest) {
                        destWalletId = destWalletsForCurrency.firstOrNull()?.wallet?.id.orEmpty()
                    }
                }
            }

            Text("العملة", style = MaterialTheme.typography.labelLarge)
            ChipSelectorRow(
                items = uiState.currencies.map { it.code to "${it.code} (${it.symbol})" },
                selectedKey = currencyCode,
                onSelect = { newCur ->
                    currencyCode = newCur
                    selectedWalletId = uiState.wallets.firstOrNull {
                        it.wallet.defaultCurrencyCode.equals(newCur, true)
                    }?.wallet?.id.orEmpty()
                    if (isFxType && fxBoughtCurrency.equals(newCur, true)) {
                        fxBoughtCurrency = uiState.currencies.firstOrNull { !it.code.equals(newCur, true) }?.code ?: "USD"
                    }
                }
            )

            if (selectedType.isCompanyRelated || selectedType == TransactionType.WALLET_TRANSFER || selectedType == TransactionType.OPENING_BALANCE || (selectedType == TransactionType.SALARY && salaryFromCompanyCustody)) {
                if (uiState.companies.isEmpty() && selectedType.isCompanyRelated) {
                    StatusBadge("يرجى إضافة شركة من تبويب الشركات أولاً", LocalHesabatiColors.current.warning)
                } else if (uiState.companies.isNotEmpty()) {
                    Text("الشركة", style = MaterialTheme.typography.labelLarge)
                    ChipSelectorRow(
                        items = uiState.companies.map { it.id to "${it.name} [${it.baseCurrencyCode}]" },
                        selectedKey = selectedCompanyId,
                        onSelect = { id ->
                            selectedCompanyId = id
                            uiState.companies.firstOrNull { it.id == id }?.let { comp ->
                                currencyCode = comp.baseCurrencyCode
                                selectedWalletId = uiState.wallets.firstOrNull {
                                    it.wallet.defaultCurrencyCode.equals(comp.baseCurrencyCode, true)
                                }?.wallet?.id.orEmpty()
                            }
                        }
                    )
                }
            }

            Text(
                if (selectedType == TransactionType.WALLET_TRANSFER) "المحفظة المرسلة (بعملة $currencyCode)"
                else "المحفظة / الحساب (بعملة $currencyCode)",
                style = MaterialTheme.typography.labelLarge
            )
            if (walletsForCurrency.isEmpty()) {
                Surface(
                    color = LocalHesabatiColors.current.warning.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "لا توجد محفظة مخصّصة لعملة $currencyCode. كل حساب يقبل قيوداً بعملته فقط.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        FilledTonalButton(
                            onClick = {
                                viewModel.runSafely("تم إنشاء صندوق $currencyCode بنجاح") {
                                    val created = viewModel.repository.createWallet(
                                        name = "صندوق $currencyCode",
                                        type = WalletType.POCKET_CASH,
                                        accessMode = WalletAccessMode.SHARED,
                                        defaultCurrency = currencyCode,
                                        allowedOwnerIds = listOf(PERSONAL_OWNER_ID)
                                    )
                                    withContext(Dispatchers.Main) {
                                        selectedWalletId = created.id
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("إنشاء «صندوق $currencyCode» الآن")
                        }
                    }
                }
            } else {
                ChipSelectorRow(
                    items = walletsForCurrency.map { it.wallet.id to "${it.wallet.name} [${it.wallet.defaultCurrencyCode}]" },
                    selectedKey = selectedWalletId,
                    onSelect = { wId ->
                        selectedWalletId = wId
                        uiState.wallets.firstOrNull { it.wallet.id == wId }?.let { w ->
                            currencyCode = w.wallet.defaultCurrencyCode
                        }
                    }
                )
                if (selectedWalletObj != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = LocalHesabatiColors.current.income, modifier = Modifier.size(14.dp))
                        Text(
                            text = "عملة «${selectedWalletObj.name}»: ${selectedWalletObj.defaultCurrencyCode} — مقفل ولا يقبل قيوداً إلا بعملته",
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalHesabatiColors.current.textSecondary
                        )
                    }
                }
            }

            if (isFxType) {
                Text(if (selectedType == TransactionType.FX_BUY) "العملة المشتراة" else "العملة المستلمة مقابل البيع", style = MaterialTheme.typography.labelLarge)
                ChipSelectorRow(
                    items = uiState.currencies.filter { !it.code.equals(currencyCode, true) }.map { it.code to "${it.code} (${it.symbol})" },
                    selectedKey = fxBoughtCurrency,
                    onSelect = { fxBoughtCurrency = it }
                )
                AmountFieldWithCalculator(fxBoughtAmount, { fxBoughtAmount = it }, "المبلغ المستلم", fxBoughtCurrency, testTag = "fx_bought_input")
                AmountFieldWithCalculator(fxCommission, { fxCommission = it }, "عمولة الصرافة (اختياري)", currencyCode, testTag = "fx_comm_input")
            }

            if (selectedType == TransactionType.WALLET_TRANSFER || isFxType) {
                Text(
                    text = if (isFxType) "المحفظة المستلمة (بعملة $fxBoughtCurrency فقط)"
                    else "المحفظة المستلمة (بعملة $currencyCode فقط)",
                    style = MaterialTheme.typography.labelLarge
                )
                if (destWalletsForCurrency.isEmpty()) {
                    Surface(
                        color = LocalHesabatiColors.current.warning.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (isFxType) {
                                    "لا توجد محفظة مخصّصة لعملة $fxBoughtCurrency لاستلام المبلغ المحوّل."
                                } else {
                                    "تحتاج لمحفظة ثانية بنفس العملة ($currencyCode) لإتمام التحويل."
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                            FilledTonalButton(
                                onClick = {
                                    viewModel.runSafely("تم إنشاء محفظة بعملة $destTargetCurrency") {
                                        val created = viewModel.repository.createWallet(
                                            name = if (isFxType) "صندوق $destTargetCurrency" else "صندوق $destTargetCurrency (2)",
                                            type = WalletType.POCKET_CASH,
                                            accessMode = WalletAccessMode.SHARED,
                                            defaultCurrency = destTargetCurrency,
                                            allowedOwnerIds = listOf(PERSONAL_OWNER_ID)
                                        )
                                        withContext(Dispatchers.Main) {
                                            destWalletId = created.id
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("إنشاء محفظة بعملة $destTargetCurrency الآن")
                            }
                        }
                    }
                } else {
                    ChipSelectorRow(
                        items = destWalletsForCurrency.map { it.wallet.id to "${it.wallet.name} [${it.wallet.defaultCurrencyCode}]" },
                        selectedKey = destWalletId,
                        onSelect = { destWalletId = it }
                    )
                }
            }

            if (selectedType == TransactionType.CUSTOMER_COLLECTION) {
                Text("الزبون", style = MaterialTheme.typography.labelLarge)
                if (uiState.customers.isNotEmpty()) {
                    ChipSelectorRow(
                        items = listOf("" to "إدخال سريع") + uiState.customers.take(12).map { it.id to it.fullName },
                        selectedKey = selectedCustomerId.orEmpty(),
                        onSelect = { selectedCustomerId = it.ifBlank { null } }
                    )
                }
                if (selectedCustomerId == null) {
                    val customerSuggestions = remember(customerManualName, uiState.customers, uiState.collections) {
                        val candidates = buildList {
                            uiState.customers.forEach { c -> add(Triple(c.fullName, c.primaryPhone, c.createdAtEpochMs)) }
                            uiState.collections.forEach { col ->
                                if (col.customerNameSnapshot.isNotBlank() && col.customerNameSnapshot != "زبون نقدي") {
                                    add(Triple(col.customerNameSnapshot, col.customerPhoneSnapshot, col.collectedAtEpochMs))
                                }
                            }
                        }
                        SmartInputLearningEngine.suggestTextItems(customerManualName, candidates, maxResults = 5)
                    }
                    OutlinedTextField(
                        value = customerManualName,
                        onValueChange = { customerManualName = it },
                        label = { Text("اسم الزبون") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("entry_customer_name_input")
                    )
                    if (customerManualName.isNotBlank() && customerSuggestions.isNotEmpty()) {
                        SmartLearnedSuggestionsPanel(
                            query = customerManualName,
                            suggestions = customerSuggestions,
                            onSelect = { s ->
                                customerManualName = s.text
                                if (customerManualPhone.isBlank() && s.secondaryInfo.isNotBlank()) {
                                    customerManualPhone = s.secondaryInfo
                                }
                            },
                            testTagPrefix = "customer_suggestion"
                        )
                    }
                    OutlinedTextField(
                        value = customerManualPhone,
                        onValueChange = { customerManualPhone = it },
                        label = { Text("رقم هاتف الزبون (اختياري)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (selectedType == TransactionType.COMPANY_EXPENSE) {
                val activeComp = uiState.companies.firstOrNull { it.id == selectedCompanyId }
                val otherCompanies = uiState.companies.filter { it.id != selectedCompanyId }
                val fmtAvail = { v: BigDecimal -> MoneyFormatter.format(v, currencyCode, uiState.prefs.useArabicDigits) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("مصدر تمويل المصروف", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("مصادر متعددة", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.width(4.dp))
                        Switch(checked = useMultiSource, onCheckedChange = { useMultiSource = it })
                    }
                }
                if (!useMultiSource) {
                    val singleOptions = buildList {
                        add(FundingSourceType.COMPANY_ADVANCE.name to "من السلفة")
                        add(FundingSourceType.CUSTOMER_COLLECTION.name to "من المقبوضات")
                        add(FundingSourceType.PERSONAL_CASH.name to "من المال الشخصي")
                        if (otherCompanies.isNotEmpty()) {
                            add(FundingSourceType.OTHER_COMPANY_EXCEPTION.name to "تمويل من شركة أخرى")
                        }
                    }
                    ChipSelectorRow(
                        items = singleOptions,
                        selectedKey = singleFundingSource.name,
                        onSelect = { singleFundingSource = FundingSourceType.valueOf(it) }
                    )
                    if (singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION && otherCompanies.isNotEmpty()) {
                        if (otherCompanies.none { it.id == otherCompanyLenderId }) {
                            otherCompanyLenderId = otherCompanies.first().id
                        }
                        Text("الشركة المموّلة:", style = MaterialTheme.typography.labelMedium)
                        ChipSelectorRow(
                            items = otherCompanies.map { it.id to it.name },
                            selectedKey = otherCompanyLenderId,
                            onSelect = { otherCompanyLenderId = it }
                        )
                        ChipSelectorRow(
                            items = listOf(
                                FundingSourceType.COMPANY_ADVANCE.name to "من سلفة الشركة الممولة",
                                FundingSourceType.CUSTOMER_COLLECTION.name to "من مقبوضات الشركة الممولة"
                            ),
                            selectedKey = otherCompanyLenderSource.name,
                            onSelect = { otherCompanyLenderSource = FundingSourceType.valueOf(it) }
                        )
                    }
                    if (activeComp != null && selectedWalletId.isNotBlank()) {
                        val effOwner = when (singleFundingSource) {
                            FundingSourceType.PERSONAL_CASH -> PERSONAL_OWNER_ID
                            FundingSourceType.OTHER_COMPANY_EXCEPTION -> otherCompanies.firstOrNull { it.id == otherCompanyLenderId }?.ownerId ?: activeComp.ownerId
                            else -> activeComp.ownerId
                        }
                        val effSource = if (singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION) otherCompanyLenderSource else singleFundingSource
                        val availBal = uiState.getSourceBalance(selectedWalletId, effOwner, effSource, currencyCode)
                        Text(
                            text = "المتاح حالياً في هذا المصدر والمحفظة: ${fmtAvail(availBal)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (availBal > BigDecimal.ZERO) LocalHesabatiColors.current.income else LocalHesabatiColors.current.warning
                        )
                    }
                } else {
                    HesabatiCard {
                        Text("وزّع إجمالي المصروف على المصادر والمحافظ المستقلة:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        val advAvail = activeComp?.let { uiState.getSourceBalance(advSplitWalletId.ifBlank { selectedWalletId }, it.ownerId, FundingSourceType.COMPANY_ADVANCE, currencyCode) } ?: BigDecimal.ZERO
                        AmountFieldWithCalculator(splitFromAdvance, { splitFromAdvance = it }, "من السلفة (المتاح: ${fmtAvail(advAvail)})", currencyCode, testTag = "split_advance_input")
                        if (walletsForCurrency.size > 1) {
                            ChipSelectorRow(walletsForCurrency.map { it.wallet.id to "محفظة السلفة: ${it.wallet.name}" }, advSplitWalletId.ifBlank { selectedWalletId }, { advSplitWalletId = it })
                        }
                        Spacer(Modifier.height(6.dp))
                        val colAvail = activeComp?.let { uiState.getSourceBalance(colSplitWalletId.ifBlank { selectedWalletId }, it.ownerId, FundingSourceType.CUSTOMER_COLLECTION, currencyCode) } ?: BigDecimal.ZERO
                        AmountFieldWithCalculator(splitFromCollection, { splitFromCollection = it }, "من مقبوضات الزبائن (المتاح: ${fmtAvail(colAvail)})", currencyCode, testTag = "split_collection_input")
                        if (walletsForCurrency.size > 1) {
                            ChipSelectorRow(walletsForCurrency.map { it.wallet.id to "محفظة المقبوضات: ${it.wallet.name}" }, colSplitWalletId.ifBlank { selectedWalletId }, { colSplitWalletId = it })
                        }
                        Spacer(Modifier.height(6.dp))
                        val persAvail = uiState.getSourceBalance(personalSplitWalletId.ifBlank { selectedWalletId }, PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, currencyCode)
                        AmountFieldWithCalculator(splitFromPersonal, { splitFromPersonal = it }, "من المال الشخصي (المتاح: ${fmtAvail(persAvail)})", currencyCode, testTag = "split_personal_input")
                        if (walletsForCurrency.size > 1) {
                            ChipSelectorRow(walletsForCurrency.map { it.wallet.id to "محفظة الشخصي: ${it.wallet.name}" }, personalSplitWalletId.ifBlank { selectedWalletId }, { personalSplitWalletId = it })
                        }
                        if (otherCompanies.isNotEmpty()) {
                            if (otherCompanies.none { it.id == otherCompanyLenderId }) {
                                otherCompanyLenderId = otherCompanies.first().id
                            }
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(6.dp))
                            Text("تمويل استثنائي من شركة أخرى (اختياري):", style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.warning)
                            ChipSelectorRow(otherCompanies.map { it.id to it.name }, otherCompanyLenderId, { otherCompanyLenderId = it })
                            ChipSelectorRow(
                                listOf(FundingSourceType.COMPANY_ADVANCE.name to "من سلفة المموّلة", FundingSourceType.CUSTOMER_COLLECTION.name to "من مقبوضات المموّلة"),
                                otherCompanyLenderSource.name,
                                { otherCompanyLenderSource = FundingSourceType.valueOf(it) }
                            )
                            val lenderOwnerId = otherCompanies.firstOrNull { it.id == otherCompanyLenderId }?.ownerId.orEmpty()
                            val icAvail = uiState.getSourceBalance(otherCompanySplitWalletId.ifBlank { selectedWalletId }, lenderOwnerId, otherCompanyLenderSource, currencyCode)
                            AmountFieldWithCalculator(splitFromOtherCompany, { splitFromOtherCompany = it }, "من شركة أخرى (المتاح: ${fmtAvail(icAvail)})", currencyCode, testTag = "split_intercompany_input")
                            if (walletsForCurrency.size > 1) {
                                ChipSelectorRow(walletsForCurrency.map { it.wallet.id to "محفظة المموّلة: ${it.wallet.name}" }, otherCompanySplitWalletId.ifBlank { selectedWalletId }, { otherCompanySplitWalletId = it })
                            }
                        }
                    }
                }
            }

            if (selectedType == TransactionType.CASH_HANDOVER) {
                Text("مصدر المبلغ المسلّم للمحاسب", style = MaterialTheme.typography.labelLarge)
                ChipSelectorRow(
                    items = listOf(
                        FundingSourceType.CUSTOMER_COLLECTION.name to "من المقبوضات (تخصيص FIFO)",
                        FundingSourceType.COMPANY_ADVANCE.name to "رد من السلفة"
                    ),
                    selectedKey = handoverSource.name,
                    onSelect = { handoverSource = FundingSourceType.valueOf(it) }
                )
                val recipientSuggestions = remember(handoverRecipient, uiState.handovers, uiState.companies) {
                    val candidates = buildList {
                        uiState.companies.forEach { comp ->
                            if (comp.primaryAccountantName.isNotBlank()) {
                                add(Triple(comp.primaryAccountantName, comp.name, comp.createdAtEpochMs))
                            }
                        }
                        uiState.handovers.forEach { h ->
                            if (h.accountantName.isNotBlank()) {
                                add(Triple(h.accountantName, "", h.handedOverAtEpochMs))
                            }
                        }
                    }
                    SmartInputLearningEngine.suggestTextItems(handoverRecipient, candidates, maxResults = 5)
                }
                OutlinedTextField(
                    value = handoverRecipient,
                    onValueChange = { handoverRecipient = it },
                    label = { Text("اسم المحاسب أو المستلم") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (recipientSuggestions.isNotEmpty()) {
                    SmartLearnedSuggestionsPanel(
                        query = handoverRecipient,
                        suggestions = recipientSuggestions,
                        onSelect = { handoverRecipient = it.text },
                        emptyQueryLabel = "المحاسبون والمستلمون السابقون:",
                        testTagPrefix = "recipient_suggestion"
                    )
                }
            }

            if (selectedType == TransactionType.SALARY && uiState.companies.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("استلام الراتب من أموال الشركة بحوزتي؟", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = salaryFromCompanyCustody, onCheckedChange = { salaryFromCompanyCustody = it })
                }
                if (salaryFromCompanyCustody) {
                    ChipSelectorRow(
                        items = listOf(
                            FundingSourceType.COMPANY_ADVANCE.name to "خصم من عهدة السلفة",
                            FundingSourceType.CUSTOMER_COLLECTION.name to "خصم من المقبوضات"
                        ),
                        selectedKey = handoverSource.name,
                        onSelect = { handoverSource = FundingSourceType.valueOf(it) }
                    )
                }
            }

            if (selectedType == TransactionType.PERSONAL_EXPENSE || selectedType == TransactionType.PERSONAL_INCOME) {
                val cats = uiState.categories.filter { it.isIncome == (selectedType == TransactionType.PERSONAL_INCOME) }
                Text("التصنيف", style = MaterialTheme.typography.labelLarge)
                ChipSelectorRow(
                    items = cats.map { it.id to it.nameAr },
                    selectedKey = selectedCategoryId,
                    onSelect = { selectedCategoryId = it }
                )
            }

            // FX bought currency & amount rendered directly above destination wallet selector

            val ownerLabel = if (selectedType.isCompanyRelated && selectedType != TransactionType.REIMBURSEMENT) {
                uiState.companies.firstOrNull { it.id == selectedCompanyId }?.name ?: "الشركة"
            } else "الأموال الشخصية"
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text(
                        text = "المالك المستهدف: $ownerLabel • نوع القيد: ${selectedType.labelAr}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            } // end if (isFullEditSupported)

            val descriptionSuggestions = remember(description, selectedType, uiState.transactions) {
                SmartInputLearningEngine.suggestDescriptions(
                    query = description,
                    transactions = uiState.transactions,
                    currentType = selectedType,
                    maxResults = 7
                )
            }
            val categoryNamesById = remember(uiState.categories) {
                uiState.categories.associate { it.id to it.nameAr }
            }

            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("البيان / الملاحظات") },
                placeholder = { Text("ابدأ بكتابة أول حرف لإظهار الاقتراحات المتعلّمة...") },
                trailingIcon = {
                    if (description.isNotBlank()) {
                        IconButton(onClick = { description = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "مسح البيان")
                        }
                    }
                },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().testTag("entry_description_input")
            )

            SmartLearnedSuggestionsPanel(
                query = description,
                suggestions = descriptionSuggestions,
                onSelect = { suggestion ->
                    description = suggestion.text
                    if ((selectedType == TransactionType.PERSONAL_EXPENSE || selectedType == TransactionType.PERSONAL_INCOME) &&
                        !suggestion.preferredCategoryId.isNullOrBlank()
                    ) {
                        val validCat = uiState.categories.firstOrNull {
                            it.id == suggestion.preferredCategoryId &&
                                it.isIncome == (selectedType == TransactionType.PERSONAL_INCOME)
                        }
                        if (validCat != null) {
                            selectedCategoryId = validCat.id
                        }
                    }
                },
                emptyQueryLabel = "بيانات سابقة متكررة (اضغط للإدخال السريع):",
                subtitleResolver = { s ->
                    s.preferredCategoryId?.let { catId -> categoryNamesById[catId]?.let { "التصنيف: $it" } }.orEmpty()
                },
                testTagPrefix = "description_suggestion"
            )

            if (isFullEditSupported) {
                OutlinedButton(
                    onClick = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.AttachFile, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (attachmentUri == null) "إرفاق صورة سند (اختياري)" else "تم اختيار صورة السند ✓")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!isEditMode) {
                    OutlinedButton(
                        onClick = { submit(addAnother = true) },
                        enabled = !isSaving,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) {
                        Text("حفظ وإضافة أخرى", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
                Button(
                    onClick = { submit(addAnother = false) },
                    enabled = !isSaving,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1.25f).height(52.dp).testTag("entry_save_button")
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("جاري الحفظ...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isEditMode) "حفظ التعديل" else "حفظ وترحيل", fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    savingsProtectionMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { savingsProtectionMessage = null },
            icon = { Icon(Icons.Filled.Savings, contentDescription = null, tint = LocalHesabatiColors.current.warning) },
            title = { Text("حماية أموال المدخرات المخصصة") },
            text = {
                Text(
                    "$msg\n\nهل تريد تحرير الجزء الناقص تلقائياً من أهداف الادخار وإتمام العملية ضمن نفس المعاملة الذرّية؟",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val addMore = savingsProtectionAddAnother
                        savingsProtectionMessage = null
                        submit(addAnother = addMore, allowAutoReleaseSavings = true)
                    },
                    modifier = Modifier.testTag("confirm_savings_release_button")
                ) {
                    Text("تحرير من المدخرات وإتمام العملية")
                }
            },
            dismissButton = {
                TextButton(onClick = { savingsProtectionMessage = null }) {
                    Text("إلغاء وتعديل المبلغ")
                }
            }
        )
    }

    if (showExitGuardDialog) {
        UnsavedEntryExitDialog(
            title = if (isEditMode) "الخروج دون حفظ التعديل؟" else "حفظ القيد في وضع المسودة؟",
            message = if (isEditMode) {
                "أجريت تعديلات على هذا القيد ولم تحفظها بعد. هل تريد متابعة التعديل أم تجاهل التعديلات؟"
            } else {
                "بيانات القيد محفوظة تلقائياً كمسودة. يمكنك الخروج الآن والعودة لإكمالها لاحقاً من نفس النقطة."
            },
            canSaveAsDraft = !isEditMode,
            onSaveAsDraft = if (!isEditMode) {
                {
                    viewModel.saveTransactionDraft(buildCurrentDraft(), showToast = true)
                    showExitGuardDialog = false
                    onDismiss()
                }
            } else null,
            onContinueEditing = { showExitGuardDialog = false },
            onDiscardAndExit = {
                if (!isEditMode) {
                    wasExplicitlyDiscarded = true
                    viewModel.clearTransactionDraft(showToast = true)
                }
                showExitGuardDialog = false
                onDismiss()
            }
        )
    }
}
