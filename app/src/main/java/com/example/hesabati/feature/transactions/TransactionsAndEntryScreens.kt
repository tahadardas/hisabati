package com.example.hesabati.feature.transactions

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.*
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.reporting.ShareManager
import com.example.hesabati.data.EditableTransactionPayload
import com.example.hesabati.data.HesabatiRepository
import com.example.hesabati.data.LedgerPostingService
import com.example.hesabati.data.OperationRequestIdentity
import com.example.hesabati.feature.dashboard.TransactionRowCard
import com.example.hesabati.viewmodel.HesabatiViewModel
import com.example.hesabati.viewmodel.OperationKey
import com.example.hesabati.viewmodel.QuickEntryUiState
import com.example.hesabati.viewmodel.TransactionsUiState
import com.example.hesabati.viewmodel.WalletSummaryUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.math.BigDecimal

@Composable
fun TransactionsScreen(
    uiState: TransactionsUiState,
    savedDraftSummary: String? = null,
    viewModel: HesabatiViewModel,
    listState: LazyListState = rememberLazyListState(),
    onSelectTransaction: (FinancialTransactionEntity) -> Unit,
    onOpenNewEntry: (TransactionType) -> Unit,
    onResumeDraft: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Text("سجل الحركات والقيود", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))

        savedDraftSummary?.let { summary ->
            SavedDraftResumeCard(
                draftSummary = summary,
                onResume = onResumeDraft,
                onDiscard = { viewModel.clearTransactionDraft(showToast = true) }
            )
            Spacer(Modifier.height(10.dp))
        }

        OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = { viewModel.setTransactionSearchQuery(it) },
            placeholder = { Text("ابحث بالبيان، رقم السند، النوع، المبلغ...") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "بحث") },
            trailingIcon = {
                if (uiState.searchQuery.isNotBlank()) {
                    IconButton(onClick = { viewModel.setTransactionSearchQuery("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = "مسح البحث")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("transactions_search_input")
        )
        Spacer(Modifier.height(8.dp))

        ChipSelectorRow(
            items = listOf(
                "ALL" to "الكل (${uiState.totalTransactionCount})",
                "COMPANY" to "شركات",
                "PERSONAL" to "شخصي",
                "REVERSED" to "قيود عكسية"
            ),
            selectedKey = uiState.scopeFilter,
            onSelect = { viewModel.setTransactionScopeFilter(it) }
        )
        Spacer(Modifier.height(10.dp))

        if (uiState.isLoading && uiState.items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (uiState.items.isEmpty()) {
            EmptyStateCard(
                icon = Icons.Filled.ReceiptLong,
                title = "لا توجد حركات مطابقة",
                description = "جرّب تغيير الفلتر أو أضف حركة مالية جديدة.",
                actionText = "حركة جديدة",
                onAction = { onOpenNewEntry(TransactionType.PERSONAL_EXPENSE) }
            )
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(uiState.items, key = { it.id }) { tx ->
                    TransactionRowCard(
                        tx = tx,
                        useArabicDigits = uiState.useArabicDigits,
                        hideBalances = uiState.hideBalances,
                        onClick = { onSelectTransaction(tx) }
                    )
                }
                if (uiState.hasMore || uiState.isLoadingMore) {
                    item(key = "tx_load_more") {
                        LaunchedEffect(uiState.items.size, uiState.hasMore) {
                            if (uiState.hasMore && !uiState.isLoadingMore) {
                                viewModel.loadNextTransactionsPage()
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (uiState.isLoadingMore) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            } else {
                                OutlinedButton(onClick = { viewModel.loadNextTransactionsPage() }) {
                                    Text("تحميل المزيد من الحركات")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionDetailSheet(
    transaction: FinancialTransactionEntity,
    companies: List<CompanyEntity>,
    wallets: List<WalletSummaryUi>,
    dailyClosings: List<DailyClosingEntity>,
    fiscalYears: List<FiscalYearEntity>,
    useArabicDigits: Boolean,
    viewModel: HesabatiViewModel,
    onEditTransaction: (FinancialTransactionEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var journalLines by remember(transaction.id) { mutableStateOf<List<JournalLineEntity>>(emptyList()) }
    var colMirror by remember(transaction.id) { mutableStateOf<CollectionEntity?>(null) }
    var expMirror by remember(transaction.id) { mutableStateOf<CompanyExpenseEntity?>(null) }
    var expSplits by remember(transaction.id) { mutableStateOf<List<ExpenseFundingSplitEntity>>(emptyList()) }
    var handoverMirror by remember(transaction.id) { mutableStateOf<HandoverEntity?>(null) }

    var showReverseDialog by remember { mutableStateOf(false) }
    var reverseReason by remember { mutableStateOf("") }

    val company = remember(transaction.companyId, companies) {
        transaction.companyId?.let { cid -> companies.firstOrNull { it.id == cid } }
    }
    val isDayClosed = remember(transaction.id, dailyClosings) {
        HesabatiRepository.isDayClosed(transaction.transactionDateEpochMs, transaction.companyId, dailyClosings)
    }
    val canEditBeforeClosing = remember(transaction.id, transaction.status, dailyClosings, fiscalYears) {
        HesabatiRepository.canEditTransactionBeforeDailyClosing(transaction, dailyClosings, fiscalYears)
    }

    LaunchedEffect(transaction.id) {
        withContext(Dispatchers.IO) {
            val profDao = viewModel.repository.db.professionalDao()
            val lines = viewModel.repository.getJournalLinesForTransaction(transaction.id)
            val col = profDao.getCollectionByTransactionId(transaction.id)
            val exp = profDao.getCompanyExpenseByTransactionId(transaction.id)
            val splits = if (exp != null) profDao.getSplitsForExpense(exp.id) else emptyList()
            val handover = profDao.getHandoverByTransactionId(transaction.id)
            withContext(Dispatchers.Main) {
                journalLines = lines
                colMirror = col
                expMirror = exp
                expSplits = splits
                handoverMirror = handover
            }
        }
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
                        MoneyFormatter.format(transaction.amount, transaction.currencyCode, useArabicDigits),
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
                                            MoneyFormatter.format(if (isDebit) line.debit else line.credit, line.currencyCode, useArabicDigits),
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
                        val walletName = wallets.firstOrNull { it.wallet.id == transaction.walletId }?.wallet?.name.orEmpty()
                        val splitsSummary = if (expMirror != null) {
                            expSplits.joinToString(" + ") { sp ->
                                "${sp.sourceType.labelAr}: ${MoneyFormatter.format(sp.amount, transaction.currencyCode, useArabicDigits)}"
                            }
                        } else ""
                        val msg = ReportingEngine.buildCompanyTransactionWhatsAppMessage(
                            company = company,
                            transaction = transaction,
                            walletName = walletName,
                            customerName = colMirror?.customerNameSnapshot.orEmpty(),
                            customerPhone = colMirror?.customerPhoneSnapshot.orEmpty(),
                            handoverRecipient = handoverMirror?.accountantName.orEmpty(),
                            fundingSourcesSummary = splitsSummary,
                            useArabicDigits = useArabicDigits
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickTransactionEntrySheet(
    initialType: TransactionType,
    entryState: QuickEntryUiState,
    viewModel: HesabatiViewModel,
    editingTransaction: FinancialTransactionEntity? = null,
    resumeDraft: Boolean = false,
    onDismiss: () -> Unit
) {
    val isFullEditSupported = editingTransaction == null || HesabatiRepository.isFullyEditableType(editingTransaction.transactionType)
    val formState = rememberQuickEntryFormState(
        initialType = initialType,
        entryState = entryState,
        editingTransaction = editingTransaction,
        resumeDraft = resumeDraft,
        isFullEditSupported = isFullEditSupported
    )

    // Hydrate single-row edit mirrors off-Main-Thread when editing an existing transaction
    LaunchedEffect(editingTransaction?.id) {
        val tx = editingTransaction ?: return@LaunchedEffect
        val (col, splits, handover) = withContext(Dispatchers.IO) {
            val profDao = viewModel.repository.db.professionalDao()
            val c = profDao.getCollectionByTransactionId(tx.id)
            val exp = profDao.getCompanyExpenseByTransactionId(tx.id)
            val sp = if (exp != null) profDao.getSplitsForExpense(exp.id) else emptyList()
            val ho = profDao.getHandoverByTransactionId(tx.id)
            Triple(c, sp, ho)
        }
        formState.hydrateEditDetails(tx, col, splits, handover, entryState.companies)
    }

    var isCreatingWallet by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val mime = context.contentResolver.getType(uri).orEmpty()
                    if (mime.isNotBlank() && !mime.startsWith("image/")) {
                        throw IllegalArgumentException("يسمح بإرفاق الصور فقط")
                    }
                    val attDir = java.io.File(context.filesDir, "attachments").apply { mkdirs() }
                    val ext = when {
                        mime.contains("png", true) -> "png"
                        mime.contains("webp", true) -> "webp"
                        else -> "jpg"
                    }
                    val destFile = java.io.File(attDir, "att_${java.util.UUID.randomUUID().toString().take(12)}.$ext")
                    val maxBytes = 10L * 1024L * 1024L
                    var copied = 0L
                    context.contentResolver.openInputStream(uri)?.use { ins ->
                        destFile.outputStream().use { outs ->
                            val buf = ByteArray(16384)
                            while (true) {
                                val r = ins.read(buf)
                                if (r <= 0) break
                                copied += r
                                if (copied > maxBytes) {
                                    destFile.delete()
                                    throw IllegalArgumentException("حجم المرفق يتجاوز الحد الأقصى (10MB)")
                                }
                                outs.write(buf, 0, r)
                            }
                        }
                    } ?: throw IllegalStateException("تعذر فتح المرفق المحدد")
                    destFile.absolutePath
                }.onSuccess { localPath ->
                    withContext(Dispatchers.Main) {
                        formState.attachmentUri = localPath
                    }
                }.onFailure { err ->
                    viewModel.showMessage(err.message ?: "تعذر حفظ المرفق محلياً")
                }
            }
        }
    }

    // V3 FIX 47: Lightweight wallet selection sync driven ONLY by config/ownership (NO balances!)
    val eligibleSourceWallets = remember(
        entryState.lightweightWallets,
        formState.currencyCode,
        formState.selectedType,
        formState.selectedCompanyId,
        entryState.companies,
        formState.singleFundingSource,
        formState.otherCompanyLenderId,
        formState.salaryFromCompanyCustody
    ) {
        filterEligibleSourceWallets(
            lightweightWallets = entryState.lightweightWallets,
            currencyCode = formState.currencyCode,
            selectedType = formState.selectedType,
            selectedCompanyId = formState.selectedCompanyId,
            companies = entryState.companies,
            singleFundingSource = formState.singleFundingSource,
            otherCompanyLenderId = formState.otherCompanyLenderId,
            salaryFromCompanyCustody = formState.salaryFromCompanyCustody
        )
    }

    val currencyWallets = remember(entryState.lightweightWallets, formState.currencyCode) {
        entryState.lightweightWallets.filter {
            it.isActive && it.currencyCode.equals(formState.currencyCode, ignoreCase = true)
        }
    }

    val destTargetCurrency = if (formState.isFxType) formState.fxBoughtCurrency else formState.currencyCode
    val eligibleDestWallets = remember(
        entryState.lightweightWallets,
        destTargetCurrency,
        formState.selectedWalletId,
        formState.isFxType
    ) {
        entryState.lightweightWallets.filter {
            it.isActive &&
                it.currencyCode.equals(destTargetCurrency, ignoreCase = true) &&
                (formState.isFxType || it.walletId != formState.selectedWalletId)
        }
    }

    // Keep source & split wallet selections valid without overriding valid choices or coupling to balances
    LaunchedEffect(eligibleSourceWallets, currencyWallets, formState.currencyCode) {
        if (eligibleSourceWallets.none { it.walletId == formState.selectedWalletId }) {
            val fallback = eligibleSourceWallets.firstOrNull()?.walletId.orEmpty()
            if (formState.selectedWalletId != fallback) {
                formState.selectedWalletId = fallback
            }
        }
        val firstCurWallet = currencyWallets.firstOrNull()?.walletId.orEmpty()
        if (currencyWallets.none { it.walletId == formState.advSplitWalletId }) formState.advSplitWalletId = firstCurWallet
        if (currencyWallets.none { it.walletId == formState.colSplitWalletId }) formState.colSplitWalletId = firstCurWallet
        if (currencyWallets.none { it.walletId == formState.personalSplitWalletId }) formState.personalSplitWalletId = firstCurWallet
        if (currencyWallets.none { it.walletId == formState.otherCompanySplitWalletId }) formState.otherCompanySplitWalletId = firstCurWallet
    }

    LaunchedEffect(eligibleDestWallets, destTargetCurrency, formState.selectedType) {
        if (formState.selectedType == TransactionType.WALLET_TRANSFER || formState.isFxType) {
            if (eligibleDestWallets.none { it.walletId == formState.destWalletId }) {
                formState.destWalletId = eligibleDestWallets.firstOrNull()?.walletId.orEmpty()
            }
        }
    }

    // V3 FIX 46: Unified debounced draft persistence (700ms IO single-writer with generation token)
    val currentSubmitted by rememberUpdatedState(formState.wasSubmittedSuccessfully)
    val currentDiscarded by rememberUpdatedState(formState.wasExplicitlyDiscarded)
    val currentIsSaving by rememberUpdatedState(entryState.isSavingTransaction)

    LaunchedEffect(formState.isEditMode) {
        if (!formState.isEditMode) {
            snapshotFlow { formState.buildCurrentDraft() to formState.hasUnsavedChanges() }
                .distinctUntilChanged()
                .collect { (draft, unsaved) ->
                    if (!currentSubmitted && !currentDiscarded && !currentIsSaving && unsaved) {
                        viewModel.saveTransactionDraft(draft, showToast = false, debounceMs = 700L)
                    }
                }
        }
    }

    DisposableEffect(formState.isEditMode) {
        onDispose {
            if (!formState.isEditMode && !currentSubmitted && !currentDiscarded && formState.hasUnsavedChanges()) {
                viewModel.saveTransactionDraft(formState.buildCurrentDraft(), showToast = false, debounceMs = 0L)
            }
        }
    }

    fun submit(addAnother: Boolean, allowAutoReleaseSavings: Boolean = false) {
        if (entryState.isSavingTransaction) return
        val amt = formState.amountText.toBigDecimalOrNull()
        if (isFullEditSupported && (amt == null || amt <= BigDecimal.ZERO)) {
            viewModel.showMessage("يرجى إدخال مبلغ صحيح أكبر من صفر")
            return
        }
        if (isFullEditSupported && formState.selectedWalletId.isBlank()) {
            viewModel.showMessage("لا توجد محفظة مختارة بعملة ${formState.currencyCode}. اختر محفظة أو أنشئ حساباً بعملة ${formState.currencyCode} أولاً")
            return
        }
        val chosenSourceWallet = entryState.lightweightWallets.firstOrNull { it.walletId == formState.selectedWalletId }
        if (isFullEditSupported && chosenSourceWallet != null && !chosenSourceWallet.currencyCode.equals(formState.currencyCode, ignoreCase = true)) {
            viewModel.showMessage("الحساب «${chosenSourceWallet.wallet.name}» مخصّص لعملة ${chosenSourceWallet.currencyCode} فقط ولا يقبل قيوداً بعملة ${formState.currencyCode}")
            return
        }
        if (isFullEditSupported && (formState.selectedType == TransactionType.WALLET_TRANSFER || formState.isFxType)) {
            val chosenDestWallet = entryState.lightweightWallets.firstOrNull { it.walletId == formState.destWalletId }
            if (chosenDestWallet == null) {
                viewModel.showMessage("يرجى اختيار أو إنشاء المحفظة المستلمة بعملة $destTargetCurrency أولاً")
                return
            }
            if (!chosenDestWallet.currencyCode.equals(destTargetCurrency, ignoreCase = true)) {
                viewModel.showMessage("المحفظة المستلمة «${chosenDestWallet.wallet.name}» بعملة ${chosenDestWallet.currencyCode} ولا تقبل قيوداً بعملة $destTargetCurrency")
                return
            }
        }

        // V3 FIX 35: Synchronously freeze immutable submission snapshot before launching coroutine
        val cmd = runCatching {
            formState.buildImmutableSubmission(
                editingTransaction = editingTransaction,
                evalCurrency = entryState.evalCurrency,
                companies = entryState.companies,
                allowAutoReleaseSavings = allowAutoReleaseSavings
            )
        }.getOrElse { err ->
            viewModel.showMessage(err.message ?: "يرجى التحقق من بيانات الإدخال")
            return
        }

        val currentKey = cmd.requestIdentity.idempotencyKey
        val currentDateEpochMs = cmd.requestIdentity.operationDateEpochMs

        if (editingTransaction != null) {
            viewModel.runOperation(
                operationKey = OperationKey.SaveTransactionLoading,
                successMsg = "تم تعديل الحركة قبل إغلاق اليوم بنجاح",
                onResult = { res ->
                    if (res.isSuccess) onDismiss()
                }
            ) {
                viewModel.repository.editTransactionBeforeDailyClosing(
                    originalTransactionId = editingTransaction.id,
                    payload = EditableTransactionPayload(
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        walletId = cmd.walletId.ifBlank { editingTransaction.walletId },
                        destinationWalletId = cmd.destWalletId.ifBlank { editingTransaction.destinationWalletId },
                        companyId = cmd.companyId.ifBlank { editingTransaction.companyId },
                        customerId = cmd.customerId,
                        customerNameFallback = cmd.customerManualName,
                        customerPhoneFallback = cmd.customerManualPhone,
                        categoryId = cmd.categoryId.ifBlank { null },
                        description = cmd.description,
                        attachmentUri = cmd.attachmentUri,
                        fundingSplits = cmd.fundingSplits,
                        singleFundingSource = cmd.singleFundingSource,
                        handoverSource = cmd.handoverSource,
                        handoverRecipient = cmd.handoverRecipient,
                        salaryFromCompanyCustody = cmd.salaryFromCompanyCustody,
                        fxBoughtAmount = cmd.fxBoughtAmount,
                        fxBoughtCurrency = cmd.fxBoughtCurrency,
                        fxCommission = cmd.fxCommission,
                        evalCurrency = cmd.evalCurrency
                    )
                )
            }
            return
        }

        viewModel.runOperation(
            operationKey = OperationKey.SaveTransactionLoading,
            successMsg = "تم حفظ وترحيل القيد المحاسبي بنجاح",
            onResult = { res ->
                if (res.isSuccess) {
                    formState.wasSubmittedSuccessfully = true
                    if (addAnother) {
                        formState.wasSubmittedSuccessfully = false
                        formState.resetForNext()
                    } else {
                        onDismiss()
                    }
                } else {
                    val errMsg = res.exceptionOrNull()?.message.orEmpty()
                    if (errMsg.startsWith(LedgerPostingService.SAVINGS_PROTECTION_PREFIX)) {
                        formState.savingsProtectionAddAnother = addAnother
                        formState.savingsProtectionMessage = errMsg.removePrefix(LedgerPostingService.SAVINGS_PROTECTION_PREFIX).trim()
                    }
                }
            }
        ) {
            when (cmd.transactionType) {
                TransactionType.COMPANY_ADVANCE -> {
                    require(cmd.companyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postCompanyAdvance(
                        companyId = cmd.companyId,
                        walletId = cmd.walletId,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        description = cmd.description,
                        attachmentUri = cmd.attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.CUSTOMER_COLLECTION -> {
                    require(cmd.companyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postCustomerCollection(
                        companyId = cmd.companyId,
                        customerId = cmd.customerId,
                        customerNameFallback = cmd.customerManualName.ifBlank { "زبون نقدي" },
                        customerPhoneFallback = cmd.customerManualPhone,
                        customerAccountNumberFallback = "",
                        walletId = cmd.walletId,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        description = cmd.description,
                        attachmentUri = cmd.attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.COMPANY_EXPENSE -> {
                    require(cmd.companyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postCompanyExpense(
                        companyId = cmd.companyId,
                        expenseCategory = cmd.description.ifBlank { "مصروف شركة" },
                        totalAmount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        splits = cmd.fundingSplits,
                        description = cmd.description.ifBlank { "مصروف شركة" },
                        attachmentUri = cmd.attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey,
                        allowAutoReleaseSavings = cmd.allowAutoReleaseSavings
                    )
                }
                TransactionType.CASH_HANDOVER -> {
                    require(cmd.companyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postCashHandover(
                        companyId = cmd.companyId,
                        walletId = cmd.walletId,
                        sourceType = cmd.handoverSource,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        accountantName = cmd.handoverRecipient,
                        notes = cmd.description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.REIMBURSEMENT -> {
                    require(cmd.companyId.isNotBlank()) { "يرجى اختيار الشركة" }
                    viewModel.repository.postReimbursement(
                        companyId = cmd.companyId,
                        personalWalletId = cmd.walletId,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        description = cmd.description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.SALARY, TransactionType.BONUS -> {
                    viewModel.repository.postSalaryOrBonus(
                        personalWalletId = cmd.walletId,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        isBonus = cmd.transactionType == TransactionType.BONUS,
                        description = cmd.description,
                        fromCompanyId = if (cmd.salaryFromCompanyCustody) cmd.companyId.takeIf { it.isNotBlank() } else null,
                        fromCompanyWalletId = if (cmd.salaryFromCompanyCustody) cmd.walletId else null,
                        fromCompanySourceType = if (cmd.salaryFromCompanyCustody) cmd.handoverSource else null,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.PERSONAL_INCOME -> {
                    viewModel.repository.postPersonalIncome(
                        walletId = cmd.walletId,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        categoryId = cmd.categoryId.takeIf { it.isNotBlank() },
                        description = cmd.description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.PERSONAL_EXPENSE -> {
                    viewModel.repository.postPersonalExpense(
                        walletId = cmd.walletId,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        categoryId = cmd.categoryId.takeIf { it.isNotBlank() },
                        description = cmd.description,
                        attachmentUri = cmd.attachmentUri,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey,
                        allowAutoReleaseSavings = cmd.allowAutoReleaseSavings
                    )
                }
                TransactionType.WALLET_TRANSFER -> {
                    val transferOwner = if (cmd.companyId.isNotBlank() && cmd.singleFundingSource != FundingSourceType.PERSONAL_CASH) {
                        entryState.companies.firstOrNull { it.id == cmd.companyId }?.ownerId ?: PERSONAL_OWNER_ID
                    } else PERSONAL_OWNER_ID
                    viewModel.repository.postWalletTransfer(
                        ownerId = transferOwner,
                        companyId = if (transferOwner == PERSONAL_OWNER_ID) null else cmd.companyId,
                        fundingSourceType = if (transferOwner == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else cmd.singleFundingSource,
                        fromWalletId = cmd.walletId,
                        toWalletId = cmd.destWalletId,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        description = cmd.description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                TransactionType.FX_BUY, TransactionType.FX_SELL -> {
                    val bought = cmd.fxBoughtAmount ?: throw IllegalArgumentException("أدخل المبلغ المقابل للعملة المستلمة")
                    viewModel.repository.postFxExchange(
                        ownerId = PERSONAL_OWNER_ID,
                        fromWalletId = cmd.walletId,
                        toWalletId = cmd.destWalletId,
                        soldAmount = cmd.amount,
                        soldCurrency = cmd.currencyCode,
                        boughtAmount = bought,
                        boughtCurrency = cmd.fxBoughtCurrency,
                        commissionInSold = cmd.fxCommission,
                        functionalCurrency = cmd.evalCurrency,
                        functionalValue = null,
                        isBuy = cmd.transactionType == TransactionType.FX_BUY,
                        description = cmd.description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey,
                        allowAutoReleaseSavings = cmd.allowAutoReleaseSavings
                    )
                }
                TransactionType.OPENING_BALANCE -> {
                    val owner = if (cmd.companyId.isNotBlank() && cmd.singleFundingSource != FundingSourceType.PERSONAL_CASH) {
                        entryState.companies.firstOrNull { it.id == cmd.companyId }?.ownerId ?: PERSONAL_OWNER_ID
                    } else PERSONAL_OWNER_ID
                    viewModel.repository.postOpeningBalance(
                        ownerId = owner,
                        companyId = if (owner == PERSONAL_OWNER_ID) null else cmd.companyId,
                        walletId = cmd.walletId,
                        fundingSourceType = if (owner == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else cmd.singleFundingSource,
                        amount = cmd.amount,
                        currencyCode = cmd.currencyCode,
                        description = cmd.description,
                        dateEpochMs = currentDateEpochMs,
                        idempotencyKey = currentKey
                    )
                }
                else -> Unit
            }
            viewModel.securityManager.rememberLastEntryDefaults(
                companyId = cmd.companyId.takeIf { it.isNotBlank() },
                walletId = cmd.walletId,
                currencyCode = cmd.currencyCode,
                categoryId = cmd.categoryId.takeIf { it.isNotBlank() }
            )
            viewModel.clearTransactionDraftImmediate()
        }
    }

    val focusManager = LocalFocusManager.current
    val entrySheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            if (target == SheetValue.Hidden && formState.hasUnsavedChanges() && !entryState.isSavingTransaction) {
                formState.showExitGuardDialog = true
                false
            } else {
                true
            }
        }
    )

    fun requestClose() {
        if (formState.hasUnsavedChanges() && !entryState.isSavingTransaction) {
            formState.showExitGuardDialog = true
        } else {
            onDismiss()
        }
    }

    val showCompanySection = formState.selectedType.isCompanyRelated ||
        formState.selectedType == TransactionType.WALLET_TRANSFER ||
        formState.selectedType == TransactionType.OPENING_BALANCE ||
        (formState.selectedType == TransactionType.SALARY && formState.salaryFromCompanyCustody)

    val activeCompany = remember(entryState.companies, formState.selectedCompanyId) {
        entryState.companies.firstOrNull { it.id == formState.selectedCompanyId }
    }
    val otherCompanies = remember(entryState.companies, formState.selectedCompanyId) {
        entryState.companies.filter { it.id != formState.selectedCompanyId }
    }
    val selectedWalletOpt = remember(entryState.lightweightWallets, formState.selectedWalletId) {
        entryState.lightweightWallets.firstOrNull { it.walletId == formState.selectedWalletId }
    }
    val walletIdsSet = remember(entryState.lightweightWallets) {
        entryState.lightweightWallets.map { it.walletId }.toSet()
    }

    ModalBottomSheet(
        onDismissRequest = { requestClose() },
        sheetState = entrySheetState
    ) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "entry_header") {
                    QuickEntryHeader(
                        isEditMode = formState.isEditMode,
                        isFullEditSupported = isFullEditSupported,
                        editingTransaction = editingTransaction,
                        restoredFromDraft = formState.restoredFromDraft,
                        hasUnsavedChanges = formState.hasUnsavedChanges(),
                        draftSaveStatusMessage = entryState.draftSaveStatusMessage,
                        savedDraft = entryState.savedDraft,
                        onSaveDraftAndClose = {
                            viewModel.saveTransactionDraft(formState.buildCurrentDraft(), showToast = true, debounceMs = 0L)
                            onDismiss()
                        },
                        onRequestClose = { requestClose() },
                        onDiscardAndResetDraft = {
                            formState.wasExplicitlyDiscarded = true
                            viewModel.clearTransactionDraft(showToast = true)
                            formState.resetForNext()
                            formState.wasExplicitlyDiscarded = false
                        },
                        onApplyExistingDraft = { formState.applyDraft(it, walletIdsSet) },
                        onDiscardExistingDraft = { viewModel.clearTransactionDraft(showToast = true) }
                    )
                }

                if (!formState.isEditMode) {
                    item(key = "entry_type_selector") {
                        TransactionTypeSelector(
                            selectedType = formState.selectedType,
                            onSelectType = { formState.selectedType = it }
                        )
                    }
                }

                if (isFullEditSupported) {
                    item(key = "entry_amount") {
                        AmountSection(
                            amountText = formState.amountText,
                            isFxType = formState.isFxType,
                            currencyCode = formState.currencyCode,
                            onAmountChange = { formState.amountText = it }
                        )
                    }

                    item(key = "entry_currency") {
                        CurrencySection(
                            currencies = entryState.currencies,
                            selectedCurrency = formState.currencyCode,
                            onSelectCurrency = { newCur ->
                                formState.currencyCode = newCur
                                val nextW = filterEligibleSourceWallets(
                                    lightweightWallets = entryState.lightweightWallets,
                                    currencyCode = newCur,
                                    selectedType = formState.selectedType,
                                    selectedCompanyId = formState.selectedCompanyId,
                                    companies = entryState.companies,
                                    singleFundingSource = formState.singleFundingSource,
                                    otherCompanyLenderId = formState.otherCompanyLenderId,
                                    salaryFromCompanyCustody = formState.salaryFromCompanyCustody
                                ).firstOrNull()?.walletId.orEmpty()
                                formState.selectedWalletId = nextW
                                if (formState.isFxType && formState.fxBoughtCurrency.equals(newCur, true)) {
                                    formState.fxBoughtCurrency = entryState.currencies
                                        .firstOrNull { !it.code.equals(newCur, true) }?.code ?: "USD"
                                }
                            }
                        )
                    }

                    if (showCompanySection) {
                        item(key = "entry_company") {
                            CompanySection(
                                companies = entryState.companies,
                                selectedCompanyId = formState.selectedCompanyId,
                                isCompanyRequired = formState.selectedType.isCompanyRelated,
                                onSelectCompany = { id ->
                                    formState.selectedCompanyId = id
                                    entryState.companies.firstOrNull { it.id == id }?.let { comp ->
                                        formState.currencyCode = comp.baseCurrencyCode
                                    }
                                }
                            )
                        }
                    }

                    if (formState.isFxType) {
                        item(key = "entry_fx") {
                            FxExchangeSection(
                                isBuy = formState.selectedType == TransactionType.FX_BUY,
                                soldCurrency = formState.currencyCode,
                                currencies = entryState.currencies,
                                fxBoughtCurrency = formState.fxBoughtCurrency,
                                fxBoughtAmount = formState.fxBoughtAmount,
                                fxCommission = formState.fxCommission,
                                onBoughtCurrencyChange = { formState.fxBoughtCurrency = it },
                                onBoughtAmountChange = { formState.fxBoughtAmount = it },
                                onCommissionChange = { formState.fxCommission = it }
                            )
                        }
                    }

                    item(key = "entry_wallets") {
                        WalletSection(
                            selectedType = formState.selectedType,
                            currencyCode = formState.currencyCode,
                            selectedWalletId = formState.selectedWalletId,
                            eligibleSourceWallets = eligibleSourceWallets,
                            selectedWallet = selectedWalletOpt,
                            destWalletId = formState.destWalletId,
                            destTargetCurrency = destTargetCurrency,
                            eligibleDestWallets = eligibleDestWallets,
                            isCreatingWallet = isCreatingWallet,
                            onSelectSourceWallet = { wId, wCur ->
                                formState.selectedWalletId = wId
                                formState.currencyCode = wCur
                            },
                            onSelectDestWallet = { formState.destWalletId = it },
                            onCreateSourceWallet = {
                                if (isCreatingWallet) return@WalletSection
                                isCreatingWallet = true
                                val targetCur = formState.currencyCode
                                viewModel.runSafely(
                                    successMsg = "تم إنشاء صندوق $targetCur بنجاح",
                                    operationKey = "create_wallet_$targetCur",
                                    onResult = { isCreatingWallet = false }
                                ) {
                                    val created = viewModel.repository.createWallet(
                                        name = "صندوق $targetCur",
                                        type = WalletType.POCKET_CASH,
                                        accessMode = WalletAccessMode.SHARED,
                                        defaultCurrency = targetCur,
                                        allowedOwnerIds = listOf(PERSONAL_OWNER_ID)
                                    )
                                    withContext(Dispatchers.Main) { formState.selectedWalletId = created.id }
                                }
                            },
                            onCreateDestWallet = {
                                if (isCreatingWallet) return@WalletSection
                                isCreatingWallet = true
                                val targetCur = destTargetCurrency
                                viewModel.runSafely(
                                    successMsg = "تم إنشاء محفظة بعملة $targetCur",
                                    operationKey = "create_dest_wallet_$targetCur",
                                    onResult = { isCreatingWallet = false }
                                ) {
                                    val created = viewModel.repository.createWallet(
                                        name = if (formState.isFxType) "صندوق $targetCur" else "صندوق $targetCur (2)",
                                        type = WalletType.POCKET_CASH,
                                        accessMode = WalletAccessMode.SHARED,
                                        defaultCurrency = targetCur,
                                        allowedOwnerIds = listOf(PERSONAL_OWNER_ID)
                                    )
                                    withContext(Dispatchers.Main) { formState.destWalletId = created.id }
                                }
                            }
                        )
                    }

                    if (formState.selectedType == TransactionType.CUSTOMER_COLLECTION) {
                        item(key = "entry_customer") {
                            CustomerSection(
                                customers = entryState.customers,
                                customerCorpus = entryState.customerCorpus,
                                selectedCustomerId = formState.selectedCustomerId,
                                customerManualName = formState.customerManualName,
                                customerManualPhone = formState.customerManualPhone,
                                focusManager = focusManager,
                                onSelectCustomerId = { formState.selectedCustomerId = it },
                                onManualNameChange = { formState.customerManualName = it },
                                onManualPhoneChange = { formState.customerManualPhone = it }
                            )
                        }
                    }

                    if (formState.selectedType == TransactionType.COMPANY_EXPENSE) {
                        item(key = "entry_funding_split") {
                            FundingSplitSection(
                                activeCompany = activeCompany,
                                otherCompanies = otherCompanies,
                                currencyCode = formState.currencyCode,
                                useArabicDigits = entryState.useArabicDigits,
                                selectedWalletId = formState.selectedWalletId,
                                eligibleCurrencyWallets = currencyWallets,
                                walletSourceBalances = entryState.walletSourceBalances,
                                useMultiSource = formState.useMultiSource,
                                singleFundingSource = formState.singleFundingSource,
                                splitFromAdvance = formState.splitFromAdvance,
                                splitFromCollection = formState.splitFromCollection,
                                splitFromPersonal = formState.splitFromPersonal,
                                splitFromOtherCompany = formState.splitFromOtherCompany,
                                advSplitWalletId = formState.advSplitWalletId,
                                colSplitWalletId = formState.colSplitWalletId,
                                personalSplitWalletId = formState.personalSplitWalletId,
                                otherCompanySplitWalletId = formState.otherCompanySplitWalletId,
                                otherCompanyLenderId = formState.otherCompanyLenderId,
                                otherCompanyLenderSource = formState.otherCompanyLenderSource,
                                onUseMultiSourceChange = { formState.useMultiSource = it },
                                onSingleSourceChange = { formState.singleFundingSource = it },
                                onSplitAdvanceChange = { formState.splitFromAdvance = it },
                                onSplitCollectionChange = { formState.splitFromCollection = it },
                                onSplitPersonalChange = { formState.splitFromPersonal = it },
                                onSplitOtherCompanyChange = { formState.splitFromOtherCompany = it },
                                onAdvSplitWalletChange = { formState.advSplitWalletId = it },
                                onColSplitWalletChange = { formState.colSplitWalletId = it },
                                onPersonalSplitWalletChange = { formState.personalSplitWalletId = it },
                                onOtherCompanySplitWalletChange = { formState.otherCompanySplitWalletId = it },
                                onOtherCompanyLenderChange = { formState.otherCompanyLenderId = it },
                                onOtherCompanyLenderSourceChange = { formState.otherCompanyLenderSource = it }
                            )
                        }
                    }

                    if (formState.selectedType == TransactionType.CASH_HANDOVER ||
                        formState.selectedType == TransactionType.SALARY ||
                        formState.selectedType == TransactionType.PERSONAL_EXPENSE ||
                        formState.selectedType == TransactionType.PERSONAL_INCOME
                    ) {
                        item(key = "entry_salary_handover_cat") {
                            SalarySection(
                                selectedType = formState.selectedType,
                                hasCompanies = entryState.companies.isNotEmpty(),
                                salaryFromCompanyCustody = formState.salaryFromCompanyCustody,
                                handoverSource = formState.handoverSource,
                                handoverRecipient = formState.handoverRecipient,
                                handoverCorpus = entryState.handoverCorpus,
                                companies = entryState.companies,
                                personalCategories = entryState.categories,
                                selectedCategoryId = formState.selectedCategoryId,
                                focusManager = focusManager,
                                onSalaryCustodyChange = { formState.salaryFromCompanyCustody = it },
                                onHandoverSourceChange = { formState.handoverSource = it },
                                onHandoverRecipientChange = { formState.handoverRecipient = it },
                                onCategorySelect = { formState.selectedCategoryId = it }
                            )
                        }
                    }

                    item(key = "entry_owner_badge") {
                        val ownerLabel = if (formState.selectedType.isCompanyRelated && formState.selectedType != TransactionType.REIMBURSEMENT) {
                            activeCompany?.name ?: "الشركة"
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
                                    text = "المالك المستهدف: $ownerLabel • نوع القيد: ${formState.selectedType.labelAr}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }

                item(key = "entry_description") {
                    DescriptionSection(
                        description = formState.description,
                        selectedType = formState.selectedType,
                        descriptionCorpus = entryState.descriptionCorpus,
                        categories = entryState.categories,
                        onDescriptionChange = { formState.description = it },
                        onSuggestionApplied = { suggestion ->
                            formState.description = suggestion.text
                            if ((formState.selectedType == TransactionType.PERSONAL_EXPENSE || formState.selectedType == TransactionType.PERSONAL_INCOME) &&
                                !suggestion.preferredCategoryId.isNullOrBlank()
                            ) {
                                val validCat = entryState.categories.firstOrNull {
                                    it.id == suggestion.preferredCategoryId &&
                                        it.isIncome == (formState.selectedType == TransactionType.PERSONAL_INCOME)
                                }
                                if (validCat != null) {
                                    formState.selectedCategoryId = validCat.id
                                }
                            }
                        }
                    )
                }

                if (isFullEditSupported) {
                    item(key = "entry_attachment") {
                        AttachmentSection(
                            hasAttachment = formState.attachmentUri != null,
                            onPickImage = {
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                        )
                    }
                }
            }

            QuickEntryFooter(
                isEditMode = formState.isEditMode,
                isSaving = entryState.isSavingTransaction,
                onSaveAndAddAnother = { submit(addAnother = true) },
                onSaveAndClose = { submit(addAnother = false) }
            )
        }
    }

    formState.savingsProtectionMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { formState.savingsProtectionMessage = null },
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
                        val addMore = formState.savingsProtectionAddAnother
                        formState.savingsProtectionMessage = null
                        submit(addAnother = addMore, allowAutoReleaseSavings = true)
                    },
                    modifier = Modifier.testTag("confirm_savings_release_button")
                ) {
                    Text("تحرير من المدخرات وإتمام العملية")
                }
            },
            dismissButton = {
                TextButton(onClick = { formState.savingsProtectionMessage = null }) {
                    Text("إلغاء وتعديل المبلغ")
                }
            }
        )
    }

    if (formState.showExitGuardDialog) {
        UnsavedEntryExitDialog(
            title = if (formState.isEditMode) "الخروج دون حفظ التعديل؟" else "حفظ القيد في وضع المسودة؟",
            message = if (formState.isEditMode) {
                "أجريت تعديلات على هذا القيد ولم تحفظها بعد. هل تريد متابعة التعديل أم تجاهل التعديلات؟"
            } else {
                "بيانات القيد محفوظة تلقائياً كمسودة. يمكنك الخروج الآن والعودة لإكمالها لاحقاً من نفس النقطة."
            },
            canSaveAsDraft = !formState.isEditMode,
            onSaveAsDraft = if (!formState.isEditMode) {
                {
                    viewModel.saveTransactionDraft(formState.buildCurrentDraft(), showToast = true, debounceMs = 0L)
                    formState.showExitGuardDialog = false
                    onDismiss()
                }
            } else null,
            onContinueEditing = { formState.showExitGuardDialog = false },
            onDiscardAndExit = {
                if (!formState.isEditMode) {
                    formState.wasExplicitlyDiscarded = true
                    viewModel.clearTransactionDraft(showToast = true)
                }
                formState.showExitGuardDialog = false
                onDismiss()
            }
        )
    }
}
