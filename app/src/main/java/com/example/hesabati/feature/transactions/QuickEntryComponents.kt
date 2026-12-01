package com.example.hesabati.feature.transactions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.CompanyEntity
import com.example.hesabati.core.database.CurrencyEntity
import com.example.hesabati.core.database.CustomerEntity
import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.database.PersonalCategoryEntity
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.smart.LearnedSuggestion
import com.example.hesabati.core.smart.PreIndexedDescriptionCorpus
import com.example.hesabati.core.smart.PreIndexedTextCorpus
import com.example.hesabati.core.smart.TransactionEntryDraft
import com.example.hesabati.viewmodel.QuickEntryWalletOption
import com.example.hesabati.viewmodel.WalletSourceBalanceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.math.BigDecimal

@Composable
fun QuickEntryHeader(
    isEditMode: Boolean,
    isFullEditSupported: Boolean,
    editingTransaction: FinancialTransactionEntity?,
    restoredFromDraft: Boolean,
    hasUnsavedChanges: Boolean,
    draftSaveStatusMessage: String?,
    savedDraft: TransactionEntryDraft?,
    onSaveDraftAndClose: () -> Unit,
    onRequestClose: () -> Unit,
    onDiscardAndResetDraft: () -> Unit,
    onApplyExistingDraft: (TransactionEntryDraft) -> Unit,
    onDiscardExistingDraft: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                if (!isEditMode && draftSaveStatusMessage != null && hasUnsavedChanges) {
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
                            text = draftSaveStatusMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalHesabatiColors.current.income,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("draft_persisted_status")
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!isEditMode && hasUnsavedChanges) {
                    IconButton(
                        onClick = onSaveDraftAndClose,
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
                    onClick = onRequestClose,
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
                    TextButton(onClick = onDiscardAndResetDraft) {
                        Text("بدء قيد جديد")
                    }
                }
            }
        } else if (!isEditMode && savedDraft != null && !hasUnsavedChanges) {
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
                        Text(savedDraft.summaryArabic(), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onApplyExistingDraft(savedDraft) }) {
                            Text("استرجاع", fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = onDiscardExistingDraft) {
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
        }
    }
}

@Composable
fun TransactionTypeSelector(
    selectedType: TransactionType,
    onSelectType: (TransactionType) -> Unit
) {
    val typeItems = remember {
        listOf(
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
        ).map { it.name to it.labelAr }
    }
    ChipSelectorRow(
        items = typeItems,
        selectedKey = selectedType.name,
        onSelect = { onSelectType(TransactionType.valueOf(it)) }
    )
}

@Composable
fun AmountSection(
    amountText: String,
    isFxType: Boolean,
    currencyCode: String,
    onAmountChange: (String) -> Unit
) {
    AmountFieldWithCalculator(
        value = amountText,
        onValueChange = onAmountChange,
        label = if (isFxType) "المبلغ المدفوع / المباع" else "المبلغ",
        currencyCode = currencyCode,
        testTag = "entry_amount_input"
    )
}

@Composable
fun CurrencySection(
    currencies: List<CurrencyEntity>,
    selectedCurrency: String,
    onSelectCurrency: (String) -> Unit
) {
    val currencyItems = remember(currencies) {
        currencies.map { it.code to "${it.code} (${it.symbol})" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("العملة", style = MaterialTheme.typography.labelLarge)
        ChipSelectorRow(
            items = currencyItems,
            selectedKey = selectedCurrency,
            onSelect = onSelectCurrency
        )
    }
}

@Composable
fun CompanySection(
    companies: List<CompanyEntity>,
    selectedCompanyId: String,
    isCompanyRequired: Boolean,
    onSelectCompany: (String) -> Unit
) {
    if (companies.isEmpty() && isCompanyRequired) {
        StatusBadge("يرجى إضافة شركة من تبويب الشركات أولاً", LocalHesabatiColors.current.warning)
    } else if (companies.isNotEmpty()) {
        val companyItems = remember(companies) {
            companies.map { it.id to "${it.name} [${it.baseCurrencyCode}]" }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("الشركة", style = MaterialTheme.typography.labelLarge)
            ChipSelectorRow(
                items = companyItems,
                selectedKey = selectedCompanyId,
                onSelect = onSelectCompany
            )
        }
    }
}

@Composable
fun WalletSection(
    selectedType: TransactionType,
    currencyCode: String,
    selectedWalletId: String,
    eligibleSourceWallets: List<QuickEntryWalletOption>,
    selectedWallet: QuickEntryWalletOption?,
    destWalletId: String,
    destTargetCurrency: String,
    eligibleDestWallets: List<QuickEntryWalletOption>,
    isCreatingWallet: Boolean,
    onSelectSourceWallet: (String, String) -> Unit,
    onSelectDestWallet: (String) -> Unit,
    onCreateSourceWallet: () -> Unit,
    onCreateDestWallet: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            if (selectedType == TransactionType.WALLET_TRANSFER) "المحفظة المرسلة (بعملة $currencyCode)"
            else "المحفظة / الحساب (بعملة $currencyCode)",
            style = MaterialTheme.typography.labelLarge
        )
        if (eligibleSourceWallets.isEmpty()) {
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
                        enabled = !isCreatingWallet,
                        onClick = onCreateSourceWallet,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("إنشاء «صندوق $currencyCode» الآن")
                    }
                }
            }
        } else {
            val walletItems = remember(eligibleSourceWallets) {
                eligibleSourceWallets.map { it.walletId to "${it.wallet.name} [${it.currencyCode}]" }
            }
            ChipSelectorRow(
                items = walletItems,
                selectedKey = selectedWalletId,
                onSelect = { wId ->
                    val chosen = eligibleSourceWallets.firstOrNull { it.walletId == wId }
                    onSelectSourceWallet(wId, chosen?.currencyCode ?: currencyCode)
                }
            )
            if (selectedWallet != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = LocalHesabatiColors.current.income, modifier = Modifier.size(14.dp))
                    Text(
                        text = "عملة «${selectedWallet.wallet.name}»: ${selectedWallet.currencyCode} — مقفل ولا يقبل قيوداً إلا بعملته",
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalHesabatiColors.current.textSecondary
                    )
                }
            }
        }

        val isFx = selectedType == TransactionType.FX_BUY || selectedType == TransactionType.FX_SELL
        if (selectedType == TransactionType.WALLET_TRANSFER || isFx) {
            Text(
                text = if (isFx) "المحفظة المستلمة (بعملة $destTargetCurrency فقط)"
                else "المحفظة المستلمة (بعملة $currencyCode فقط)",
                style = MaterialTheme.typography.labelLarge
            )
            if (eligibleDestWallets.isEmpty()) {
                Surface(
                    color = LocalHesabatiColors.current.warning.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (isFx) {
                                "لا توجد محفظة مخصّصة لعملة $destTargetCurrency لاستلام المبلغ المحوّل."
                            } else {
                                "تحتاج لمحفظة ثانية بنفس العملة ($currencyCode) لإتمام التحويل."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        FilledTonalButton(
                            enabled = !isCreatingWallet,
                            onClick = onCreateDestWallet,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("إنشاء محفظة بعملة $destTargetCurrency الآن")
                        }
                    }
                }
            } else {
                val destItems = remember(eligibleDestWallets) {
                    eligibleDestWallets.map { it.walletId to "${it.wallet.name} [${it.currencyCode}]" }
                }
                ChipSelectorRow(
                    items = destItems,
                    selectedKey = destWalletId,
                    onSelect = onSelectDestWallet
                )
            }
        }
    }
}

@Composable
fun CustomerSection(
    customers: List<CustomerEntity>,
    customerCorpus: PreIndexedTextCorpus,
    selectedCustomerId: String?,
    customerManualName: String,
    customerManualPhone: String,
    focusManager: FocusManager,
    onSelectCustomerId: (String?) -> Unit,
    onManualNameChange: (String) -> Unit,
    onManualPhoneChange: (String) -> Unit
) {
    val customerChipItems = remember(customers) {
        listOf("" to "إدخال سريع") + customers.take(12).map { it.id to it.fullName }
    }
    var suggestions by remember { mutableStateOf<List<LearnedSuggestion>>(emptyList()) }

    // V3 FIX 48: Debounced off-main-thread lookup on pre-indexed customer corpus
    LaunchedEffect(customerManualName, customerCorpus, selectedCustomerId) {
        if (selectedCustomerId != null || customerManualName.isBlank()) {
            suggestions = emptyList()
        } else {
            delay(180L)
            suggestions = withContext(Dispatchers.Default) {
                customerCorpus.search(customerManualName, maxResults = 5)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("الزبون", style = MaterialTheme.typography.labelLarge)
        if (customers.isNotEmpty()) {
            ChipSelectorRow(
                items = customerChipItems,
                selectedKey = selectedCustomerId.orEmpty(),
                onSelect = { onSelectCustomerId(it.ifBlank { null }) }
            )
        }
        if (selectedCustomerId == null) {
            OutlinedTextField(
                value = customerManualName,
                onValueChange = onManualNameChange,
                label = { Text("اسم الزبون") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("entry_customer_name_input")
            )
            if (customerManualName.isNotBlank() && suggestions.isNotEmpty()) {
                SmartLearnedSuggestionsPanel(
                    query = customerManualName,
                    suggestions = suggestions,
                    onSelect = { s ->
                        onManualNameChange(s.text)
                        if (customerManualPhone.isBlank() && s.secondaryInfo.isNotBlank() && s.secondaryInfo != "عميل مسجل" && s.secondaryInfo != "مقبوض سابق") {
                            onManualPhoneChange(s.secondaryInfo)
                        }
                    },
                    testTagPrefix = "customer_suggestion"
                )
            }
            OutlinedTextField(
                value = customerManualPhone,
                onValueChange = onManualPhoneChange,
                label = { Text("رقم هاتف الزبون (اختياري)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun FundingSplitSection(
    activeCompany: CompanyEntity?,
    otherCompanies: List<CompanyEntity>,
    currencyCode: String,
    useArabicDigits: Boolean,
    selectedWalletId: String,
    eligibleCurrencyWallets: List<QuickEntryWalletOption>,
    walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal>,
    useMultiSource: Boolean,
    singleFundingSource: FundingSourceType,
    splitFromAdvance: String,
    splitFromCollection: String,
    splitFromPersonal: String,
    splitFromOtherCompany: String,
    advSplitWalletId: String,
    colSplitWalletId: String,
    personalSplitWalletId: String,
    otherCompanySplitWalletId: String,
    otherCompanyLenderId: String,
    otherCompanyLenderSource: FundingSourceType,
    onUseMultiSourceChange: (Boolean) -> Unit,
    onSingleSourceChange: (FundingSourceType) -> Unit,
    onSplitAdvanceChange: (String) -> Unit,
    onSplitCollectionChange: (String) -> Unit,
    onSplitPersonalChange: (String) -> Unit,
    onSplitOtherCompanyChange: (String) -> Unit,
    onAdvSplitWalletChange: (String) -> Unit,
    onColSplitWalletChange: (String) -> Unit,
    onPersonalSplitWalletChange: (String) -> Unit,
    onOtherCompanySplitWalletChange: (String) -> Unit,
    onOtherCompanyLenderChange: (String) -> Unit,
    onOtherCompanyLenderSourceChange: (FundingSourceType) -> Unit
) {
    fun getAvail(walletId: String, ownerId: String, src: FundingSourceType): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, src, currencyCode.uppercase())] ?: BigDecimal.ZERO

    fun fmtAvail(v: BigDecimal): String = MoneyFormatter.format(v, currencyCode, useArabicDigits)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("مصدر تمويل المصروف", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("مصادر متعددة", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(4.dp))
                Switch(checked = useMultiSource, onCheckedChange = onUseMultiSourceChange)
            }
        }
        if (!useMultiSource) {
            val singleOptions = remember(otherCompanies.isNotEmpty()) {
                buildList {
                    add(FundingSourceType.COMPANY_ADVANCE.name to "من السلفة")
                    add(FundingSourceType.CUSTOMER_COLLECTION.name to "من المقبوضات")
                    add(FundingSourceType.PERSONAL_CASH.name to "من المال الشخصي")
                    if (otherCompanies.isNotEmpty()) {
                        add(FundingSourceType.OTHER_COMPANY_EXCEPTION.name to "تمويل من شركة أخرى")
                    }
                }
            }
            ChipSelectorRow(
                items = singleOptions,
                selectedKey = singleFundingSource.name,
                onSelect = { onSingleSourceChange(FundingSourceType.valueOf(it)) }
            )
            if (singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION && otherCompanies.isNotEmpty()) {
                val resolvedLender = otherCompanies.firstOrNull { it.id == otherCompanyLenderId } ?: otherCompanies.first()
                LaunchedEffect(resolvedLender.id, otherCompanyLenderId) {
                    if (resolvedLender.id != otherCompanyLenderId) {
                        onOtherCompanyLenderChange(resolvedLender.id)
                    }
                }
                Text("الشركة المموّلة:", style = MaterialTheme.typography.labelMedium)
                ChipSelectorRow(
                    items = remember(otherCompanies) { otherCompanies.map { it.id to it.name } },
                    selectedKey = resolvedLender.id,
                    onSelect = onOtherCompanyLenderChange
                )
                ChipSelectorRow(
                    items = remember {
                        listOf(
                            FundingSourceType.COMPANY_ADVANCE.name to "من سلفة الشركة الممولة",
                            FundingSourceType.CUSTOMER_COLLECTION.name to "من مقبوضات الشركة الممولة"
                        )
                    },
                    selectedKey = otherCompanyLenderSource.name,
                    onSelect = { onOtherCompanyLenderSourceChange(FundingSourceType.valueOf(it)) }
                )
            }
            if (activeCompany != null && selectedWalletId.isNotBlank()) {
                val effOwner = when (singleFundingSource) {
                    FundingSourceType.PERSONAL_CASH -> PERSONAL_OWNER_ID
                    FundingSourceType.OTHER_COMPANY_EXCEPTION ->
                        otherCompanies.firstOrNull { it.id == otherCompanyLenderId }?.ownerId ?: activeCompany.ownerId
                    else -> activeCompany.ownerId
                }
                val effSource = if (singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION) otherCompanyLenderSource else singleFundingSource
                val availBal = getAvail(selectedWalletId, effOwner, effSource)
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
                val advAvail = activeCompany?.let { getAvail(advSplitWalletId.ifBlank { selectedWalletId }, it.ownerId, FundingSourceType.COMPANY_ADVANCE) } ?: BigDecimal.ZERO
                AmountFieldWithCalculator(splitFromAdvance, onSplitAdvanceChange, "من السلفة (المتاح: ${fmtAvail(advAvail)})", currencyCode, testTag = "split_advance_input")
                if (eligibleCurrencyWallets.size > 1) {
                    ChipSelectorRow(
                        items = eligibleCurrencyWallets.map { it.walletId to "محفظة السلفة: ${it.wallet.name}" },
                        selectedKey = advSplitWalletId.ifBlank { selectedWalletId },
                        onSelect = onAdvSplitWalletChange
                    )
                }
                Spacer(Modifier.height(6.dp))
                val colAvail = activeCompany?.let { getAvail(colSplitWalletId.ifBlank { selectedWalletId }, it.ownerId, FundingSourceType.CUSTOMER_COLLECTION) } ?: BigDecimal.ZERO
                AmountFieldWithCalculator(splitFromCollection, onSplitCollectionChange, "من مقبوضات الزبائن (المتاح: ${fmtAvail(colAvail)})", currencyCode, testTag = "split_collection_input")
                if (eligibleCurrencyWallets.size > 1) {
                    ChipSelectorRow(
                        items = eligibleCurrencyWallets.map { it.walletId to "محفظة المقبوضات: ${it.wallet.name}" },
                        selectedKey = colSplitWalletId.ifBlank { selectedWalletId },
                        onSelect = onColSplitWalletChange
                    )
                }
                Spacer(Modifier.height(6.dp))
                val persAvail = getAvail(personalSplitWalletId.ifBlank { selectedWalletId }, PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH)
                AmountFieldWithCalculator(splitFromPersonal, onSplitPersonalChange, "من المال الشخصي (المتاح: ${fmtAvail(persAvail)})", currencyCode, testTag = "split_personal_input")
                if (eligibleCurrencyWallets.size > 1) {
                    ChipSelectorRow(
                        items = eligibleCurrencyWallets.map { it.walletId to "محفظة الشخصي: ${it.wallet.name}" },
                        selectedKey = personalSplitWalletId.ifBlank { selectedWalletId },
                        onSelect = onPersonalSplitWalletChange
                    )
                }
                if (otherCompanies.isNotEmpty()) {
                    val resolvedLender = otherCompanies.firstOrNull { it.id == otherCompanyLenderId } ?: otherCompanies.first()
                    LaunchedEffect(resolvedLender.id, otherCompanyLenderId) {
                        if (resolvedLender.id != otherCompanyLenderId) {
                            onOtherCompanyLenderChange(resolvedLender.id)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(6.dp))
                    Text("تمويل استثنائي من شركة أخرى (اختياري):", style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.warning)
                    ChipSelectorRow(otherCompanies.map { it.id to it.name }, resolvedLender.id, onOtherCompanyLenderChange)
                    ChipSelectorRow(
                        listOf(
                            FundingSourceType.COMPANY_ADVANCE.name to "من سلفة المموّلة",
                            FundingSourceType.CUSTOMER_COLLECTION.name to "من مقبوضات المموّلة"
                        ),
                        otherCompanyLenderSource.name,
                        { onOtherCompanyLenderSourceChange(FundingSourceType.valueOf(it)) }
                    )
                    val icAvail = getAvail(otherCompanySplitWalletId.ifBlank { selectedWalletId }, resolvedLender.ownerId, otherCompanyLenderSource)
                    AmountFieldWithCalculator(splitFromOtherCompany, onSplitOtherCompanyChange, "من شركة أخرى (المتاح: ${fmtAvail(icAvail)})", currencyCode, testTag = "split_intercompany_input")
                    if (eligibleCurrencyWallets.size > 1) {
                        ChipSelectorRow(
                            items = eligibleCurrencyWallets.map { it.walletId to "محفظة المموّلة: ${it.wallet.name}" },
                            selectedKey = otherCompanySplitWalletId.ifBlank { selectedWalletId },
                            onSelect = onOtherCompanySplitWalletChange
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FxExchangeSection(
    isBuy: Boolean,
    soldCurrency: String,
    currencies: List<CurrencyEntity>,
    fxBoughtCurrency: String,
    fxBoughtAmount: String,
    fxCommission: String,
    onBoughtCurrencyChange: (String) -> Unit,
    onBoughtAmountChange: (String) -> Unit,
    onCommissionChange: (String) -> Unit
) {
    val targetItems = remember(currencies, soldCurrency) {
        currencies.filter { !it.code.equals(soldCurrency, true) }.map { it.code to "${it.code} (${it.symbol})" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (isBuy) "العملة المشتراة" else "العملة المستلمة مقابل البيع", style = MaterialTheme.typography.labelLarge)
        ChipSelectorRow(
            items = targetItems,
            selectedKey = fxBoughtCurrency,
            onSelect = onBoughtCurrencyChange
        )
        AmountFieldWithCalculator(fxBoughtAmount, onBoughtAmountChange, "المبلغ المستلم", fxBoughtCurrency, testTag = "fx_bought_input")
        AmountFieldWithCalculator(fxCommission, onCommissionChange, "عمولة الصرافة (اختياري)", soldCurrency, testTag = "fx_comm_input")
    }
}

@Composable
fun SalarySection(
    selectedType: TransactionType,
    hasCompanies: Boolean,
    salaryFromCompanyCustody: Boolean,
    handoverSource: FundingSourceType,
    handoverRecipient: String,
    handoverCorpus: PreIndexedTextCorpus,
    companies: List<CompanyEntity>,
    personalCategories: List<PersonalCategoryEntity>,
    selectedCategoryId: String,
    focusManager: FocusManager,
    onSalaryCustodyChange: (Boolean) -> Unit,
    onHandoverSourceChange: (FundingSourceType) -> Unit,
    onHandoverRecipientChange: (String) -> Unit,
    onCategorySelect: (String) -> Unit
) {
    var recipientSuggestions by remember { mutableStateOf<List<LearnedSuggestion>>(emptyList()) }

    LaunchedEffect(selectedType, handoverRecipient, handoverCorpus, companies) {
        if (selectedType != TransactionType.CASH_HANDOVER) {
            recipientSuggestions = emptyList()
        } else {
            delay(180L)
            recipientSuggestions = withContext(Dispatchers.Default) {
                val base = handoverCorpus.search(handoverRecipient, maxResults = 5).toMutableList()
                if (handoverRecipient.isBlank()) {
                    for (comp in companies) {
                        if (comp.primaryAccountantName.isNotBlank() &&
                            base.none { it.text.equals(comp.primaryAccountantName, ignoreCase = true) }
                        ) {
                            base += LearnedSuggestion(
                                text = comp.primaryAccountantName,
                                usageCount = 1,
                                lastUsedEpochMs = 0L,
                                secondaryInfo = comp.name
                            )
                        }
                    }
                }
                base.take(5)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (selectedType == TransactionType.CASH_HANDOVER) {
            Text("مصدر المبلغ المسلّم للمحاسب", style = MaterialTheme.typography.labelLarge)
            ChipSelectorRow(
                items = remember {
                    listOf(
                        FundingSourceType.CUSTOMER_COLLECTION.name to "من المقبوضات (تخصيص FIFO)",
                        FundingSourceType.COMPANY_ADVANCE.name to "رد من السلفة"
                    )
                },
                selectedKey = handoverSource.name,
                onSelect = { onHandoverSourceChange(FundingSourceType.valueOf(it)) }
            )
            OutlinedTextField(
                value = handoverRecipient,
                onValueChange = onHandoverRecipientChange,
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
                    onSelect = { onHandoverRecipientChange(it.text) },
                    emptyQueryLabel = "المحاسبون والمستلمون السابقون:",
                    testTagPrefix = "recipient_suggestion"
                )
            }
        }

        if (selectedType == TransactionType.SALARY && hasCompanies) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("استلام الراتب من أموال الشركة بحوزتي؟", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = salaryFromCompanyCustody, onCheckedChange = onSalaryCustodyChange)
            }
            if (salaryFromCompanyCustody) {
                ChipSelectorRow(
                    items = remember {
                        listOf(
                            FundingSourceType.COMPANY_ADVANCE.name to "خصم من عهدة السلفة",
                            FundingSourceType.CUSTOMER_COLLECTION.name to "خصم من المقبوضات"
                        )
                    },
                    selectedKey = handoverSource.name,
                    onSelect = { onHandoverSourceChange(FundingSourceType.valueOf(it)) }
                )
            }
        }

        if (selectedType == TransactionType.PERSONAL_EXPENSE || selectedType == TransactionType.PERSONAL_INCOME) {
            val isIncome = selectedType == TransactionType.PERSONAL_INCOME
            val cats = remember(personalCategories, isIncome) {
                personalCategories.filter { it.isIncome == isIncome }.map { it.id to it.nameAr }
            }
            Text("التصنيف", style = MaterialTheme.typography.labelLarge)
            ChipSelectorRow(
                items = cats,
                selectedKey = selectedCategoryId,
                onSelect = onCategorySelect
            )
        }
    }
}

@Composable
fun DescriptionSection(
    description: String,
    selectedType: TransactionType,
    descriptionCorpus: PreIndexedDescriptionCorpus,
    categories: List<PersonalCategoryEntity>,
    onDescriptionChange: (String) -> Unit,
    onSuggestionApplied: (LearnedSuggestion) -> Unit
) {
    var suggestions by remember { mutableStateOf<List<LearnedSuggestion>>(emptyList()) }
    val categoryNamesById = remember(categories) { categories.associate { it.id to it.nameAr } }

    // V3 FIX 48: Off-Main-Thread debounced smart description lookup without losing text field focus
    LaunchedEffect(description, selectedType, descriptionCorpus) {
        if (description.isNotBlank()) delay(180L)
        suggestions = withContext(Dispatchers.Default) {
            descriptionCorpus.search(description, selectedType, maxResults = 6)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = description,
            onValueChange = onDescriptionChange,
            label = { Text("البيان / الملاحظات") },
            placeholder = { Text("ابدأ بكتابة أول حرف لإظهار الاقتراحات المتعلّمة...") },
            trailingIcon = {
                if (description.isNotBlank()) {
                    IconButton(onClick = { onDescriptionChange("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = "مسح البيان")
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth().testTag("entry_description_input")
        )

        SmartLearnedSuggestionsPanel(
            query = description,
            suggestions = suggestions,
            onSelect = onSuggestionApplied,
            emptyQueryLabel = "بيانات سابقة متكررة (اضغط للإدخال السريع):",
            subtitleResolver = { s ->
                s.preferredCategoryId?.let { catId -> categoryNamesById[catId]?.let { "التصنيف: $it" } }.orEmpty()
            },
            testTagPrefix = "description_suggestion"
        )
    }
}

@Composable
fun AttachmentSection(
    hasAttachment: Boolean,
    onPickImage: () -> Unit
) {
    OutlinedButton(
        onClick = onPickImage,
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(Icons.Filled.AttachFile, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text(if (!hasAttachment) "إرفاق صورة سند (اختياري)" else "تم اختيار صورة السند ✓")
    }
}

@Composable
fun QuickEntryFooter(
    isEditMode: Boolean,
    isSaving: Boolean,
    onSaveAndAddAnother: () -> Unit,
    onSaveAndClose: () -> Unit
) {
    Surface(
        tonalElevation = 4.dp,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!isEditMode) {
                    OutlinedButton(
                        onClick = onSaveAndAddAnother,
                        enabled = !isSaving,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) {
                        Text("حفظ وإضافة أخرى", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
                Button(
                    onClick = onSaveAndClose,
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
        }
    }
}
