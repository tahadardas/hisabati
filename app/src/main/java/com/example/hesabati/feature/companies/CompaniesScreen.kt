package com.example.hesabati.feature.companies

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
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
import androidx.core.content.ContextCompat
import com.example.hesabati.core.accounting.LedgerBalanceCalculator
import com.example.hesabati.core.database.CustomerImportBatchEntity
import com.example.hesabati.core.database.ExpenseFundingSplitEntity
import com.example.hesabati.core.database.IntercompanyFinancingEntity
import com.example.hesabati.core.database.ReportSnapshotEntity
import com.example.hesabati.core.database.SettlementEntity
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.reporting.ArabicPdfGenerator
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.reporting.ShareManager
import com.example.hesabati.core.reporting.XlsxCsvEngine
import com.example.hesabati.data.OperationRequestIdentity
import com.example.hesabati.integration.ContactsImporter
import com.example.hesabati.viewmodel.CompanyDashboardUi
import com.example.hesabati.viewmodel.CompanyDetailUiState
import com.example.hesabati.viewmodel.CompanyListUiState
import com.example.hesabati.viewmodel.HesabatiViewModel
import com.example.hesabati.viewmodel.OperationKey
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun CompaniesScreen(
    companyListState: CompanyListUiState,
    companyDetailState: CompanyDetailUiState,
    viewModel: HesabatiViewModel,
    listState: LazyListState = rememberLazyListState(),
    onQuickAction: (TransactionType) -> Unit
) {
    var selectedCompanyId by remember { mutableStateOf<String?>(null) }
    var showAddCompanyDialog by remember { mutableStateOf(false) }
    var isExportingCardReport by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(selectedCompanyId) {
        viewModel.selectCompanyDetail(selectedCompanyId)
    }

    val selectedDashboard = companyListState.companyDashboards.firstOrNull { it.company.id == selectedCompanyId }

    if (selectedDashboard != null) {
        BackHandler { selectedCompanyId = null }
        CompanyDetailScreen(
            dashboard = selectedDashboard,
            detailState = companyDetailState,
            viewModel = viewModel,
            onBack = { selectedCompanyId = null },
            onQuickAction = onQuickAction
        )
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("الشركات والإدارة المهنية", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("فصل كامل بين عهد الشركات والأموال الشخصية", style = MaterialTheme.typography.bodySmall, color = LocalHesabatiColors.current.textSecondary)
                }
                FilledTonalButton(
                    onClick = { showAddCompanyDialog = true },
                    modifier = Modifier.testTag("add_company_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("شركة جديدة")
                }
            }
            Spacer(Modifier.height(12.dp))

            if (companyListState.companyDashboards.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Filled.Business,
                    title = "لا توجد شركات مضافة بعد",
                    description = "أضف الشركات التي تعمل معها لمتابعة السلف، مقبوضات الزبائن، التسليمات، التسويات، والتقارير اليومية عبر واتساب.",
                    actionText = "إضافة أول شركة",
                    onAction = { showAddCompanyDialog = true }
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(companyListState.companyDashboards, key = { it.company.id }) { cd ->
                        val cur = cd.currencyCode
                        val fmt = { v: BigDecimal -> MoneyFormatter.format(v, cur, companyListState.useArabicDigits, companyListState.hideBalances) }
                        HesabatiCard(
                            onClick = { selectedCompanyId = cd.company.id },
                            modifier = Modifier.testTag("company_card_${cd.company.shortCode}")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(cd.company.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    val phoneSuffix = cd.company.primaryAccountantWhatsapp.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                                    Text(
                                        "المحاسب: ${cd.company.primaryAccountantName.ifBlank { "غير محدد" }}$phoneSuffix • العملة: $cur",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = LocalHesabatiColors.current.textSecondary
                                    )
                                }
                                StatusBadge(cd.company.shortCode, LocalHesabatiColors.current.transfer)
                            }
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(8.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column {
                                    Text("النقد بحوزتي", style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                                    Text(fmt(cd.cashInCustody), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = LocalHesabatiColors.current.transfer)
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("مصاريف غير معتمدة", style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                                    Text(fmt(cd.unapprovedExpensesTotal), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = LocalHesabatiColors.current.warning)
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text("مستحقات لي", style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                                    Text(fmt(cd.receivablesForMe), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = LocalHesabatiColors.current.income)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(
                                enabled = !isExportingCardReport,
                                onClick = {
                                    if (isExportingCardReport) return@Button
                                    isExportingCardReport = true
                                    scope.launch {
                                        try {
                                            val (text, snapId) = generateAndSaveCompanyDailyReport(
                                                dashboard = cd,
                                                useArabicDigits = companyListState.useArabicDigits,
                                                viewModel = viewModel
                                            )
                                            if (cd.company.primaryAccountantWhatsapp.isBlank()) {
                                                viewModel.showMessage("أضف رقم واتساب المحاسب داخل بطاقة الشركة للإرسال المباشر — سيتم فتح اختيار المحادثة")
                                            }
                                            val ch = ShareManager.shareDirectToWhatsAppPhone(
                                                context = context,
                                                phoneNumber = cd.company.primaryAccountantWhatsapp,
                                                text = text,
                                                preferBusiness = false
                                            )
                                            viewModel.runSafely {
                                                viewModel.repository.recordShareAndConfirmation(
                                                    snapId,
                                                    cd.company.id,
                                                    ch,
                                                    cd.company.primaryAccountantWhatsapp
                                                )
                                            }
                                        } finally {
                                            isExportingCardReport = false
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = LocalHesabatiColors.current.income),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("company_card_whatsapp_${cd.company.shortCode}")
                            ) {
                                Icon(Icons.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("إرسال التقرير بالواتساب للمحاسب", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddCompanyDialog) {
        AddCompanyDialog(
            companyListState = companyListState,
            viewModel = viewModel,
            onDismiss = { showAddCompanyDialog = false }
        )
    }
}

@Composable
private fun CompanyDetailScreen(
    dashboard: CompanyDashboardUi,
    detailState: CompanyDetailUiState,
    viewModel: HesabatiViewModel,
    onBack: () -> Unit,
    onQuickAction: (TransactionType) -> Unit
) {
    val company = dashboard.company
    val cur = dashboard.currencyCode
    val semantic = LocalHesabatiColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun fmt(v: BigDecimal) = MoneyFormatter.format(v, cur, detailState.useArabicDigits, detailState.hideBalances)

    var subTab by remember { mutableIntStateOf(0) }
    var showWhatsAppPreview by remember { mutableStateOf(false) }
    var showEditAccountantDialog by remember { mutableStateOf(false) }
    var previewReportText by remember { mutableStateOf("") }
    var previewSnapshotId by remember { mutableStateOf<String?>(null) }
    var isPreparingReport by remember { mutableStateOf(false) }
    var isExportingPdf by remember { mutableStateOf(false) }
    var settlingSplit by remember { mutableStateOf<ExpenseFundingSplitEntity?>(null) }
    var approvingIntercompany by remember { mutableStateOf<IntercompanyFinancingEntity?>(null) }
    var settlingIntercompany by remember { mutableStateOf<IntercompanyFinancingEntity?>(null) }
    var reversingApprovalSettlement by remember { mutableStateOf<SettlementEntity?>(null) }
    var showAddCustomerDialog by remember { mutableStateOf(false) }
    var importedContactsPreview by remember { mutableStateOf<List<ContactsImporter.DeviceContactCandidate>?>(null) }
    var importedRowsPreview by remember { mutableStateOf<List<XlsxCsvEngine.ParsedCustomerRow>?>(null) }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            scope.launch(Dispatchers.IO) {
                val list = ContactsImporter.loadDeviceContacts(context)
                withContext(Dispatchers.Main) { importedContactsPreview = list }
            }
        } else {
            viewModel.showMessage("لم يتم منح صلاحية قراءة جهات الاتصال — يمكنك إضافة الزبائن يدوياً أو من Excel/CSV")
        }
    }

    val excelCsvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val name = uri.lastPathSegment.orEmpty().lowercase()
                val parsed = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        if (name.endsWith(".xlsx")) XlsxCsvEngine.parseCustomersFromXlsx(stream)
                        else XlsxCsvEngine.parseCustomersFromCsv(stream)
                    } ?: emptyList()
                }.getOrElse { emptyList() }
                withContext(Dispatchers.Main) {
                    if (parsed.isEmpty()) viewModel.showMessage("تعذر قراءة بيانات الزبائن من الملف")
                    else importedRowsPreview = parsed
                }
            }
        }
    }

    val compAdvances = detailState.advances
    val compCollections = detailState.collections
    val compExpenses = detailState.expenses
    val compSplitsByExpense = detailState.expenseSplitsByExpenseId
    val compSettlements = detailState.settlements
    val compIntercompany = detailState.intercompanyFinancings
    val compCustomers = detailState.customers

    fun prepareDailyReport(sendDirectImmediately: Boolean = false) {
        if (isPreparingReport) return
        isPreparingReport = true
        scope.launch {
            try {
                val (text, snapId) = generateAndSaveCompanyDailyReport(
                    dashboard = dashboard,
                    useArabicDigits = detailState.useArabicDigits,
                    viewModel = viewModel
                )
                previewReportText = text
                previewSnapshotId = snapId
                if (sendDirectImmediately) {
                    if (company.primaryAccountantWhatsapp.isBlank()) {
                        viewModel.showMessage("لم يتم تسجيل رقم واتساب للمحاسب — يمكنك إضافته من «تعديل رقم المحاسب» أو اختيار المحادثة الآن")
                    }
                    val ch = ShareManager.shareDirectToWhatsAppPhone(
                        context = context,
                        phoneNumber = company.primaryAccountantWhatsapp,
                        text = text,
                        preferBusiness = false
                    )
                    viewModel.runSafely {
                        viewModel.repository.recordShareAndConfirmation(snapId, company.id, ch, company.primaryAccountantWhatsapp)
                    }
                } else {
                    showWhatsAppPreview = true
                }
            } finally {
                isPreparingReport = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Header
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "رجوع")
                    }
                    Column {
                        Text(company.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        val phoneLabel = company.primaryAccountantWhatsapp.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                        Text(
                            "المحاسب: ${company.primaryAccountantName.ifBlank { "غير محدد" }}$phoneLabel • $cur",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.textSecondary
                        )
                    }
                }
                FilledTonalButton(
                    onClick = { prepareDailyReport(sendDirectImmediately = false) },
                    modifier = Modifier.testTag("company_whatsapp_report_button")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("تقرير واتساب")
                }
            }
        }

        ScrollableTabRow(selectedTabIndex = subTab, edgePadding = 12.dp) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("لوحة الشركة") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("السلف (${compAdvances.size})") })
            Tab(selected = subTab == 2, onClick = { subTab = 2 }, text = { Text("المقبوضات (${compCollections.size})") })
            Tab(selected = subTab == 3, onClick = { subTab = 3 }, text = { Text("مركز التسويات") })
            Tab(selected = subTab == 4, onClick = { subTab = 4 }, text = { Text("الزبائن (${detailState.customerCount})") })
        }

        when (subTab) {
            0 -> {
                // 12-Metric Company Dashboard
                LazyColumn(
                    contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MetricKpiTile("النقد بحوزتي", fmt(dashboard.cashInCustody), semantic.transfer, modifier = Modifier.weight(1f))
                            MetricKpiTile("المتبقي من السلف نقداً", fmt(dashboard.remainingAdvancesCash), semantic.income, modifier = Modifier.weight(1f))
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MetricKpiTile("رصيد السلف لدى المحاسب", fmt(dashboard.advanceBalanceWithAccountant), MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                            MetricKpiTile("السلف المستلمة إجمالاً", fmt(dashboard.totalAdvancesReceived), semantic.textSecondary, modifier = Modifier.weight(1f))
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MetricKpiTile("مقبوضات الزبائن", fmt(dashboard.totalCustomerCollections), semantic.income, modifier = Modifier.weight(1f))
                            MetricKpiTile("المقبوضات غير المسلمة", fmt(dashboard.undeliveredCollectionsCash), semantic.warning, modifier = Modifier.weight(1f))
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MetricKpiTile("مصاريف غير معتمدة", fmt(dashboard.unapprovedExpensesTotal), semantic.expense, modifier = Modifier.weight(1f))
                            MetricKpiTile("مصاريف ممولة شخصياً (لي)", fmt(dashboard.receivablesForMe), semantic.income, modifier = Modifier.weight(1f))
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MetricKpiTile("إجمالي العهد عليّ", fmt(dashboard.payablesOnMe), semantic.warning, modifier = Modifier.weight(1f))
                            MetricKpiTile(
                                "آخر تقرير / تسوية",
                                dashboard.lastDailyReportDate ?: "لا يوجد",
                                subtitle = "تسوية: ${dashboard.lastSettlementDate ?: "لا يوجد"}",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    item {
                        HesabatiCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("محاسب الشركة (إرسال واتساب مباشر)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    Text(
                                        text = "${company.primaryAccountantName.ifBlank { "لم يُحدد اسم المحاسب" }} • ${company.primaryAccountantWhatsapp.ifBlank { "لم يُضف رقم واتساب بعد" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantic.textSecondary
                                    )
                                }
                                TextButton(
                                    onClick = { showEditAccountantDialog = true },
                                    modifier = Modifier.testTag("edit_accountant_button")
                                ) {
                                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("تعديل الرقم")
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { prepareDailyReport(sendDirectImmediately = true) },
                                    colors = ButtonDefaults.buttonColors(containerColor = semantic.income),
                                    modifier = Modifier
                                        .weight(1.3f)
                                        .height(48.dp)
                                        .testTag("send_company_accountant_whatsapp_button")
                                ) {
                                    Icon(Icons.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("إرسال بالواتساب للمحاسب", fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = { prepareDailyReport(sendDirectImmediately = false) },
                                    modifier = Modifier.weight(0.9f).height(48.dp)
                                ) {
                                    Text("معاينة / PDF")
                                }
                            }
                        }
                    }
                    item {
                        SectionHeader("عمليات سريعة للشركة")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onQuickAction(TransactionType.COMPANY_ADVANCE) }, modifier = Modifier.weight(1f)) { Text("سلفة") }
                            Button(onClick = { onQuickAction(TransactionType.CUSTOMER_COLLECTION) }, modifier = Modifier.weight(1f)) { Text("قبض") }
                            Button(onClick = { onQuickAction(TransactionType.COMPANY_EXPENSE) }, modifier = Modifier.weight(1f)) { Text("مصروف") }
                            OutlinedButton(onClick = { onQuickAction(TransactionType.CASH_HANDOVER) }, modifier = Modifier.weight(1f)) { Text("تسليم") }
                        }
                    }
                }
            }

            1 -> {
                LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (compAdvances.isEmpty()) {
                        item {
                            EmptyStateCard(Icons.Filled.AccountBalanceWallet, "لا توجد سلف مسجلة", "سجل استلام سلفة جديدة لهذه الشركة.", "استلام سلفة", { onQuickAction(TransactionType.COMPANY_ADVANCE) })
                        }
                    } else {
                        items(compAdvances, key = { it.id }) { adv ->
                            val derivedStatus = LedgerBalanceCalculator.deriveAdvanceStatus(adv.amount, adv.spentAmount, adv.approvedAmount, adv.returnedAmount)
                            HesabatiCard {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("${adv.internalNumber} • ${ReportingEngine.formatDateArabic(adv.receivedAtEpochMs)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    StatusBadge(derivedStatus.labelAr, if (derivedStatus == AdvanceStatus.CLOSED) semantic.income else semantic.warning)
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(adv.description, style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
                                Spacer(Modifier.height(8.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("المبلغ: ${fmt(adv.amount)}", style = MaterialTheme.typography.labelMedium)
                                    Text("المصروف: ${fmt(adv.spentAmount)}", style = MaterialTheme.typography.labelMedium)
                                    Text("المعتمد: ${fmt(adv.approvedAmount)}", style = MaterialTheme.typography.labelMedium, color = semantic.income)
                                }
                                Spacer(Modifier.height(4.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("المتبقي نقداً: ${fmt(adv.remainingCash)}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = semantic.transfer)
                                    Text("الرصيد المحاسبي: ${fmt(adv.expectedAccountingBalance)}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        if (detailState.advancesHasMore) {
                            item(key = "adv_load_more") {
                                OutlinedButton(onClick = { viewModel.loadMoreCompanyAdvances() }, modifier = Modifier.fillMaxWidth()) {
                                    Text("تحميل المزيد من السلف")
                                }
                            }
                        }
                    }
                }
            }

            2 -> {
                LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (compCollections.isEmpty()) {
                        item {
                            EmptyStateCard(Icons.Filled.CallReceived, "لا توجد مقبوضات من الزبائن", "سجّل عملية قبض من زبون لتتبعها وتسليمها للمحاسب.", "تسجيل قبض", { onQuickAction(TransactionType.CUSTOMER_COLLECTION) })
                        }
                    } else {
                        items(compCollections, key = { it.id }) { col ->
                            HesabatiCard {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f)) {
                                        Text(col.customerNameSnapshot, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        Text("${col.receiptNumber} • ${col.customerPhoneSnapshot} • ${ReportingEngine.formatDateArabic(col.collectedAtEpochMs)}", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                                    }
                                    Text(fmt(col.amount), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = semantic.income)
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("المسلّم: ${fmt(col.handedOverAmount)}", style = MaterialTheme.typography.labelSmall)
                                    Text("مصروف منه: ${fmt(col.spentFromCollectionAmount)}", style = MaterialTheme.typography.labelSmall)
                                    Text("المتبقي نقداً: ${fmt(col.remainingCash)}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = if (col.remainingCash > BigDecimal.ZERO) semantic.warning else semantic.income)
                                }
                            }
                        }
                        if (detailState.collectionsHasMore) {
                            item(key = "col_load_more") {
                                OutlinedButton(onClick = { viewModel.loadMoreCompanyCollections() }, modifier = Modifier.fillMaxWidth()) {
                                    Text("تحميل المزيد من المقبوضات")
                                }
                            }
                        }
                    }
                }
            }

            3 -> {
                // Settlement Center (strictly separates accounting approval vs cash reimbursement + Intercompany)
                // FIX 25: OTHER_COMPANY_EXCEPTION splits are approved exclusively through activeIntercompany below.
                val pendingSplits = remember(compExpenses, compSplitsByExpense) {
                    compExpenses.flatMap { exp ->
                        compSplitsByExpense[exp.id].orEmpty()
                            .filter {
                                it.sourceType != FundingSourceType.OTHER_COMPANY_EXCEPTION && (
                                    it.pendingApprovalAmount > BigDecimal.ZERO ||
                                        (it.sourceType == FundingSourceType.PERSONAL_CASH && it.remainingToReimburse > BigDecimal.ZERO)
                                    )
                            }
                            .map { sp -> exp to sp }
                    }
                }
                val activeIntercompany = remember(compIntercompany) {
                    compIntercompany.filter {
                        it.remainingToApprove > BigDecimal.ZERO || it.remainingToSettle > BigDecimal.ZERO
                    }
                }
                LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        SectionHeader("مصاريف بانتظار الاعتماد أو الاسترداد (${pendingSplits.size})")
                    }
                    if (pendingSplits.isEmpty()) {
                        item {
                            EmptyStateCard(Icons.Filled.CheckCircle, "جميع المصاريف مسوّاة", "لا توجد مصاريف معلقة بانتظار اعتماد المحاسب أو الاسترداد حالياً.")
                        }
                    } else {
                        items(pendingSplits, key = { it.second.id }) { (exp, split) ->
                            HesabatiCard {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(exp.description, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    if (split.sourceType == FundingSourceType.PERSONAL_CASH) {
                                        Text(
                                            "المصدر: ${split.sourceType.labelAr} • متبقي للاعتماد المحاسبي: ${fmt(split.pendingApprovalAmount)} • متبقي للاسترداد النقدي: ${fmt(split.remainingToReimburse)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = semantic.warning
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (split.pendingApprovalAmount > BigDecimal.ZERO) {
                                                Button(
                                                    onClick = { settlingSplit = split },
                                                    modifier = Modifier.weight(1f).testTag("settle_personal_split_button_${split.id}")
                                                ) {
                                                    Text("اعتماد محاسبي")
                                                }
                                            }
                                            if (split.remainingToReimburse > BigDecimal.ZERO) {
                                                FilledTonalButton(
                                                    onClick = { onQuickAction(TransactionType.REIMBURSEMENT) },
                                                    modifier = Modifier.weight(1f).testTag("reimburse_personal_split_button_${split.id}")
                                                ) {
                                                    Text("استرداد نقدي")
                                                }
                                            }
                                        }
                                    } else {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                "المصدر: ${split.sourceType.labelAr} • المتبقي للاعتماد: ${fmt(split.pendingApprovalAmount)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = semantic.warning,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Button(
                                                onClick = { settlingSplit = split },
                                                modifier = Modifier.testTag("settle_split_button")
                                            ) {
                                                Text("اعتماد")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (activeIntercompany.isNotEmpty()) {
                        item {
                            SectionHeader("التمويل الاستثنائي بين الشركات (${activeIntercompany.size})")
                        }
                        items(activeIntercompany, key = { it.id }) { ic ->
                            val isBorrower = ic.borrowerCompanyId == company.id
                            val otherCompName = detailState.companies.firstOrNull {
                                it.id == if (isBorrower) ic.lenderCompanyId else ic.borrowerCompanyId
                            }?.name ?: "شركة أخرى"
                            val fmtIc = { v: BigDecimal -> MoneyFormatter.format(v, ic.currencyCode, detailState.useArabicDigits, detailState.hideBalances) }
                            HesabatiCard {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            if (isBorrower) "مدين لـ $otherCompName" else "دائن على $otherCompName",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        StatusBadge(
                                            text = if (isBorrower) "التزام بين شركات" else "مستحق من شركة",
                                            color = if (isBorrower) semantic.warning else semantic.income
                                        )
                                    }
                                    Text(
                                        "الأصل: ${fmtIc(ic.amount)} • متبقي للاعتماد: ${fmtIc(ic.remainingToApprove)} • متبقي للتسوية النقدية: ${fmtIc(ic.remainingToSettle)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantic.textSecondary
                                    )
                                    if (ic.notes.isNotBlank()) {
                                        Text(ic.notes, style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (ic.remainingToApprove > BigDecimal.ZERO) {
                                            OutlinedButton(
                                                onClick = { approvingIntercompany = ic },
                                                modifier = Modifier.weight(1f).testTag("approve_ic_${ic.id}")
                                            ) { Text("اعتماد") }
                                        }
                                        if (ic.remainingToSettle > BigDecimal.ZERO) {
                                            Button(
                                                onClick = { settlingIntercompany = ic },
                                                modifier = Modifier.weight(1f).testTag("settle_ic_${ic.id}")
                                            ) { Text("تسوية نقدية") }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionHeader("سجل التسويات المعتمدة (${compSettlements.size})")
                    }
                    items(compSettlements, key = { it.id }) { s ->
                        val canReverseApproval = !s.isReversed && s.transactionId == null && (
                            s.settlementType == SettlementType.INTERCOMPANY_APPROVAL ||
                                s.settlementType == SettlementType.PERSONAL_EXPENSE_APPROVAL
                            )
                        HesabatiCard {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(s.settlementType.labelAr, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    Text("المحاسب: ${s.accountantName} • قيد خارجي: ${s.externalEntryNumber.ifBlank { "-" }}", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(fmt(s.approvedAmount), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = semantic.income)
                                    if (canReverseApproval) {
                                        TextButton(
                                            onClick = { reversingApprovalSettlement = s },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("reverse_approval_${s.id}")
                                        ) {
                                            Text("إلغاء الاعتماد", color = semantic.expense, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (detailState.settlementsHasMore) {
                        item(key = "settle_load_more") {
                            OutlinedButton(onClick = { viewModel.loadMoreCompanySettlements() }, modifier = Modifier.fillMaxWidth()) {
                                Text("تحميل المزيد من التسويات")
                            }
                        }
                    }
                    if (detailState.expensesHasMore) {
                        item(key = "exp_load_more") {
                            OutlinedButton(onClick = { viewModel.loadMoreCompanyExpenses() }, modifier = Modifier.fillMaxWidth()) {
                                Text("عرض المزيد من مصاريف الشركة")
                            }
                        }
                    }
                }
            }

            4 -> {
                // Customers & Import (Contacts, Excel, CSV, Template) — SQLite debounced search & pagination
                Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = detailState.customerSearchQuery,
                        onValueChange = { viewModel.setCompanyCustomerSearch(it) },
                        placeholder = { Text("بحث بالاسم العربي أو رقم الهاتف...") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (detailState.customerSearchQuery.isNotBlank()) {
                                IconButton(onClick = { viewModel.setCompanyCustomerSearch("") }) {
                                    Icon(Icons.Filled.Clear, contentDescription = "مسح")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(onClick = { showAddCustomerDialog = true }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) {
                            Text("إضافة", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                                    scope.launch(Dispatchers.IO) {
                                        val list = ContactsImporter.loadDeviceContacts(context)
                                        withContext(Dispatchers.Main) { importedContactsPreview = list }
                                    }
                                } else {
                                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(6.dp)
                        ) {
                            Text("جهات الاتصال", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { excelCsvPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(6.dp)
                        ) {
                            Text("Excel/CSV", style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton(onClick = {
                            scope.launch {
                                val tpl = withContext(Dispatchers.IO) {
                                    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                                    XlsxCsvEngine.writeXlsxWorkbook(
                                        File(dir, "hesabati_customers_template.xlsx"),
                                        "قالب الزبائن",
                                        listOf("الاسم", "الهاتف", "رقم الحساب", "العنوان", "ملاحظات"),
                                        listOf(listOf("شركة مثال التجارية", "+963900000000", "ACC-101", "دمشق", "زبون جملة"))
                                    )
                                }
                                ShareManager.shareFileViaFileProvider(context, tpl, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "قالب استيراد الزبائن")
                            }
                        }) {
                            Icon(Icons.Filled.Download, contentDescription = "قالب Excel")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(compCustomers, key = { it.id }) { cust ->
                            HesabatiCard {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(cust.fullName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        Text(cust.primaryPhone.ifBlank { "بدون هاتف" }, style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
                                    }
                                    Icon(Icons.Filled.Person, contentDescription = null, tint = semantic.income)
                                }
                            }
                        }
                        if (detailState.customersHasMore) {
                            item(key = "cust_load_more") {
                                OutlinedButton(onClick = { viewModel.loadMoreCompanyCustomers() }, modifier = Modifier.fillMaxWidth()) {
                                    Text("تحميل المزيد من الزبائن")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // WhatsApp Report Preview & Manual Confirmation Dialog
    if (showWhatsAppPreview) {
        AlertDialog(
            onDismissRequest = { showWhatsAppPreview = false },
            title = { Text("معاينة التقرير اليومي - ${company.name}") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "المحاسب: ${company.primaryAccountantName.ifBlank { "غير محدد" }} (${company.primaryAccountantWhatsapp.ifBlank { "بدون رقم" }})",
                            style = MaterialTheme.typography.labelLarge,
                            color = semantic.income,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showEditAccountantDialog = true }) {
                            Text("تعديل")
                        }
                    }
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp)) {
                        Text(previewReportText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            ShareManager.copyToClipboard(context, "تقرير حساباتي", previewReportText)
                            viewModel.showMessage("تم نسخ التقرير")
                        }, modifier = Modifier.weight(1f)) { Text("نسخ") }
                        OutlinedButton(
                            enabled = !isExportingPdf,
                            onClick = {
                                if (isExportingPdf) return@OutlinedButton
                                isExportingPdf = true
                                scope.launch {
                                    try {
                                        val pdf = ArabicPdfGenerator.generateReportPdfAsync(
                                            context,
                                            "التقرير المالي اليومي - ${company.name}",
                                            "صادر عن تطبيق حساباتي",
                                            previewReportText
                                        )
                                        ShareManager.shareFileViaFileProvider(context, pdf, "application/pdf", "التقرير اليومي PDF")
                                        previewSnapshotId?.let { id ->
                                            viewModel.runSafely { viewModel.repository.recordShareAndConfirmation(id, company.id, "PDF_SHARE", company.primaryAccountantWhatsapp) }
                                        }
                                    } finally {
                                        isExportingPdf = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text(if (isExportingPdf) "جاري التحضير..." else "PDF عربي") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = {
                                val ch = ShareManager.shareDirectToWhatsAppPhone(
                                    context = context,
                                    phoneNumber = company.primaryAccountantWhatsapp,
                                    text = previewReportText,
                                    preferBusiness = false
                                )
                                previewSnapshotId?.let { id ->
                                    viewModel.runSafely { viewModel.repository.recordShareAndConfirmation(id, company.id, ch, company.primaryAccountantWhatsapp) }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = semantic.income),
                            modifier = Modifier.weight(1f).testTag("preview_send_accountant_whatsapp_button")
                        ) { Text("واتساب المحاسب") }
                        FilledTonalButton(
                            onClick = {
                                val ch = ShareManager.shareDirectToWhatsAppPhone(
                                    context = context,
                                    phoneNumber = company.primaryAccountantWhatsapp,
                                    text = previewReportText,
                                    preferBusiness = true
                                )
                                previewSnapshotId?.let { id ->
                                    viewModel.runSafely { viewModel.repository.recordShareAndConfirmation(id, company.id, ch, company.primaryAccountantWhatsapp) }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("واتساب أعمال") }
                    }
                    HorizontalDivider()
                    Text("تأكيد يدوي (لا يُفترض الإرسال تلقائياً):", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            previewSnapshotId?.let { id ->
                                viewModel.runSafely("تم توثيق تأكيد إرسال التقرير يدوياً") {
                                    viewModel.repository.confirmReportStage(id, company.id, ConfirmationStage.USER_CONFIRMED_SENT)
                                }
                            }
                        }, modifier = Modifier.weight(1f)) { Text("أكدت الإرسال ✓") }
                        TextButton(onClick = {
                            previewSnapshotId?.let { id ->
                                viewModel.runSafely("تم توثيق استلام المحاسب للتقرير") {
                                    viewModel.repository.confirmReportStage(id, company.id, ConfirmationStage.ACCOUNTANT_CONFIRMED_RECEIPT, company.primaryAccountantName)
                                }
                            }
                        }, modifier = Modifier.weight(1f)) { Text("أكد المحاسب الاستلام ✓") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showWhatsAppPreview = false }) { Text("إغلاق") } }
        )
    }

    if (showEditAccountantDialog) {
        val focusManager = LocalFocusManager.current
        var accName by remember(company.id) { mutableStateOf(company.primaryAccountantName) }
        var accPhone by remember(company.id) { mutableStateOf(company.primaryAccountantWhatsapp) }
        AlertDialog(
            onDismissRequest = { showEditAccountantDialog = false },
            title = { Text("بيانات محاسب ${company.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "أدخل رقم الواتساب مع الرمز الدولي (مثال: +9639xxxxxxxx) ليتم فتح محادثة المحاسب مباشرة عند الضغط على زر الإرسال.",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.textSecondary
                    )
                    OutlinedTextField(
                        value = accName,
                        onValueChange = { accName = it },
                        label = { Text("اسم المحاسب") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = accPhone,
                        onValueChange = { accPhone = it },
                        label = { Text("رقم واتساب المحاسب (مع الرمز الدولي)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("accountant_whatsapp_input")
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateCompanyAccountant(company.id, accName, accPhone)
                    showEditAccountantDialog = false
                }) { Text("حفظ") }
            },
            dismissButton = { TextButton(onClick = { showEditAccountantDialog = false }) { Text("إلغاء") } }
        )
    }

    // Expense Split Approval / Partial Settlement Dialog (FIX 19 & FIX 48)
    settlingSplit?.let { split ->
        val focusManager = LocalFocusManager.current
        var approveAmt by remember(split.id) { mutableStateOf(split.pendingApprovalAmount.stripTrailingZeros().toPlainString()) }
        var accName by remember(split.id) { mutableStateOf(company.primaryAccountantName) }
        var extRef by remember(split.id) { mutableStateOf("") }
        var requestIdentity by remember(split.id) { mutableStateOf(OperationRequestIdentity()) }
        var lastAttemptSig by remember(split.id) { mutableStateOf<String?>(null) }
        var isSubmitting by remember(split.id) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!isSubmitting) settlingSplit = null },
            title = { Text("اعتماد وتسوية مصروف (${split.sourceType.labelAr})") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (split.sourceType == FundingSourceType.PERSONAL_CASH) {
                            "ملاحظة محاسبية: الاعتماد المحاسبي يوثّق اعتراف الشركة بالمصروف دون صرف نقد، وتبقى المطالبة للاسترداد النقدي منفصلة."
                        } else {
                            "ملاحظة محاسبية: الاعتماد يخفض العهدة ويصفر المصروف المعلق دون خصم النقد مجدداً."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.income
                    )
                    AmountFieldWithCalculator(approveAmt, { approveAmt = it }, "المبلغ المعتمد", cur, testTag = "settle_amount_input")
                    OutlinedTextField(
                        value = accName,
                        onValueChange = { accName = it },
                        label = { Text("اسم المحاسب المعتمد") },
                        enabled = !isSubmitting,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = extRef,
                        onValueChange = { extRef = it },
                        label = { Text("رقم القيد المحاسبي الخارجي (اختياري)") },
                        enabled = !isSubmitting,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSubmitting,
                    onClick = {
                        val bd = approveAmt.toBigDecimalOrNull() ?: BigDecimal.ZERO
                        val sig = "${split.id}|${approveAmt.trim()}|${accName.trim()}|${extRef.trim()}"
                        if (lastAttemptSig != null && lastAttemptSig != sig) {
                            requestIdentity = OperationRequestIdentity()
                        }
                        lastAttemptSig = sig
                        val identity = requestIdentity
                        val opKey = "settle_split_${identity.idempotencyKey}"
                        if (viewModel.isOperationInFlight(opKey)) return@Button
                        isSubmitting = true
                        viewModel.runSafely(
                            successMsg = "تم اعتماد التسوية المحاسبية بنجاح",
                            operationKey = opKey,
                            onResult = { res ->
                                isSubmitting = false
                                if (res.isSuccess) settlingSplit = null
                            }
                        ) {
                            viewModel.repository.settleCompanyExpenseSplit(
                                expenseSplitId = split.id,
                                approveAmount = bd,
                                accountantName = accName,
                                externalEntryNumber = extRef,
                                approvalDateEpochMs = identity.operationDateEpochMs,
                                idempotencyKey = identity.idempotencyKey
                            )
                        }
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري الاعتماد...")
                    } else {
                        Text("اعتماد نهائي")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isSubmitting, onClick = { settlingSplit = null }) { Text("إلغاء") } }
        )
    }

    // Intercompany Financing Approval Dialog (FIX 19 & FIX 48)
    approvingIntercompany?.let { ic ->
        val focusManager = LocalFocusManager.current
        var amtText by remember(ic.id) { mutableStateOf(ic.remainingToApprove.stripTrailingZeros().toPlainString()) }
        var accName by remember(ic.id) { mutableStateOf(company.primaryAccountantName) }
        var extRef by remember(ic.id) { mutableStateOf("") }
        var requestIdentity by remember(ic.id) { mutableStateOf(OperationRequestIdentity()) }
        var lastAttemptSig by remember(ic.id) { mutableStateOf<String?>(null) }
        var isSubmitting by remember(ic.id) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!isSubmitting) approvingIntercompany = null },
            title = { Text("اعتماد تمويل بين الشركات") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AmountFieldWithCalculator(amtText, { amtText = it }, "المبلغ المعتمد", ic.currencyCode)
                    OutlinedTextField(
                        value = accName,
                        onValueChange = { accName = it },
                        label = { Text("اسم المحاسب") },
                        enabled = !isSubmitting,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = extRef,
                        onValueChange = { extRef = it },
                        label = { Text("مرجع القيد الخارجي (اختياري)") },
                        enabled = !isSubmitting,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSubmitting,
                    onClick = {
                        val bd = amtText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                        val sig = "${ic.id}|${amtText.trim()}|${accName.trim()}|${extRef.trim()}"
                        if (lastAttemptSig != null && lastAttemptSig != sig) {
                            requestIdentity = OperationRequestIdentity()
                        }
                        lastAttemptSig = sig
                        val identity = requestIdentity
                        val opKey = "approve_ic_${identity.idempotencyKey}"
                        if (viewModel.isOperationInFlight(opKey)) return@Button
                        isSubmitting = true
                        viewModel.runSafely(
                            successMsg = "تم اعتماد التمويل بين الشركات بنجاح",
                            operationKey = opKey,
                            onResult = { res ->
                                isSubmitting = false
                                if (res.isSuccess) approvingIntercompany = null
                            }
                        ) {
                            viewModel.repository.approveIntercompanyFinancing(
                                financingId = ic.id,
                                approveAmount = bd,
                                accountantName = accName,
                                externalEntryNumber = extRef,
                                approvalDateEpochMs = identity.operationDateEpochMs,
                                idempotencyKey = identity.idempotencyKey
                            )
                        }
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري الاعتماد...")
                    } else {
                        Text("اعتماد")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isSubmitting, onClick = { approvingIntercompany = null }) { Text("إلغاء") } }
        )
    }

    // Intercompany Cash Settlement Dialog (FIX 19 & FIX 48)
    settlingIntercompany?.let { ic ->
        val icWallets = detailState.wallets.filter { it.wallet.defaultCurrencyCode.equals(ic.currencyCode, ignoreCase = true) }
        var amtText by remember(ic.id) { mutableStateOf(ic.remainingToSettle.stripTrailingZeros().toPlainString()) }
        var debtorWalletId by remember(ic.id) { mutableStateOf(icWallets.firstOrNull()?.wallet?.id.orEmpty()) }
        var creditorWalletId by remember(ic.id) { mutableStateOf(icWallets.firstOrNull()?.wallet?.id.orEmpty()) }
        var debtorSource by remember(ic.id) { mutableStateOf(FundingSourceType.COMPANY_ADVANCE) }
        var notes by remember(ic.id) { mutableStateOf("") }
        var requestIdentity by remember(ic.id) { mutableStateOf(OperationRequestIdentity()) }
        var lastAttemptSig by remember(ic.id) { mutableStateOf<String?>(null) }
        var isSubmitting by remember(ic.id) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!isSubmitting) settlingIntercompany = null },
            title = { Text("تسوية نقدية بين الشركتين") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AmountFieldWithCalculator(amtText, { amtText = it }, "مبلغ التسوية", ic.currencyCode)
                    Text("مصدر التسديد من الشركة المدينة:", style = MaterialTheme.typography.labelMedium)
                    ChipSelectorRow(
                        items = listOf(
                            FundingSourceType.COMPANY_ADVANCE.name to "من السلفة",
                            FundingSourceType.CUSTOMER_COLLECTION.name to "من المقبوضات"
                        ),
                        selectedKey = debtorSource.name,
                        onSelect = { debtorSource = FundingSourceType.valueOf(it) }
                    )
                    if (icWallets.isNotEmpty()) {
                        Text("محفظة الدفع (${ic.currencyCode}):", style = MaterialTheme.typography.labelMedium)
                        ChipSelectorRow(icWallets.map { it.wallet.id to it.wallet.name }, debtorWalletId, { debtorWalletId = it })
                        Text("محفظة الاستلام للدائنة (${ic.currencyCode}):", style = MaterialTheme.typography.labelMedium)
                        ChipSelectorRow(icWallets.map { it.wallet.id to it.wallet.name }, creditorWalletId, { creditorWalletId = it })
                    }
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("ملاحظات التسوية (اختياري)") },
                        enabled = !isSubmitting,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSubmitting && debtorWalletId.isNotBlank() && creditorWalletId.isNotBlank(),
                    onClick = {
                        val bd = amtText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                        val sig = "${ic.id}|${amtText.trim()}|$debtorWalletId|$creditorWalletId|${debtorSource.name}|${notes.trim()}"
                        if (lastAttemptSig != null && lastAttemptSig != sig) {
                            requestIdentity = OperationRequestIdentity()
                        }
                        lastAttemptSig = sig
                        val identity = requestIdentity
                        val opKey = "settle_ic_${identity.idempotencyKey}"
                        if (viewModel.isOperationInFlight(opKey)) return@Button
                        isSubmitting = true
                        viewModel.runSafely(
                            successMsg = "تم ترحيل التسوية النقدية بين الشركتين بنجاح",
                            operationKey = opKey,
                            onResult = { res ->
                                isSubmitting = false
                                if (res.isSuccess) settlingIntercompany = null
                            }
                        ) {
                            viewModel.repository.settleIntercompanyFinancing(
                                financingId = ic.id,
                                debtorWalletId = debtorWalletId,
                                creditorWalletId = creditorWalletId,
                                debtorSourceType = debtorSource,
                                amount = bd,
                                notes = notes,
                                dateEpochMs = identity.operationDateEpochMs,
                                idempotencyKey = identity.idempotencyKey
                            )
                        }
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري الترحيل...")
                    } else {
                        Text("ترحيل التسوية")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isSubmitting, onClick = { settlingIntercompany = null }) { Text("إلغاء") } }
        )
    }

    // FIX 24: Reverse Non-Transactional Approval Dialog (Intercompany / Personal-Funded)
    reversingApprovalSettlement?.let { st ->
        var revReason by remember(st.id) { mutableStateOf("") }
        var revIdentity by remember(st.id) { mutableStateOf(OperationRequestIdentity()) }
        var lastRevSig by remember(st.id) { mutableStateOf<String?>(null) }
        var isReversing by remember(st.id) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!isReversing) reversingApprovalSettlement = null },
            title = { Text("إلغاء اعتماد محاسبي") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "سيتم إلغاء الاعتماد المحاسبي فقط وإعادة المبلغ إلى المتبقي للاعتماد دون المساس بأي أرصدة نقدية، وتوثيق ذلك في سجل التدقيق.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = revReason,
                        onValueChange = { revReason = it },
                        label = { Text("سبب إلغاء الاعتماد (إلزامي)") },
                        enabled = !isReversing,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isReversing && revReason.trim().isNotBlank(),
                    onClick = {
                        val reasonClean = revReason.trim()
                        val sig = "${st.id}|$reasonClean"
                        if (lastRevSig != null && lastRevSig != sig) {
                            revIdentity = OperationRequestIdentity()
                        }
                        lastRevSig = sig
                        val key = revIdentity.idempotencyKey
                        isReversing = true
                        val callback: (Result<Unit>) -> Unit = { res ->
                            isReversing = false
                            if (res.isSuccess) reversingApprovalSettlement = null
                        }
                        if (st.settlementType == SettlementType.INTERCOMPANY_APPROVAL) {
                            viewModel.reverseIntercompanyApproval(st.id, reasonClean, key, callback)
                        } else {
                            viewModel.reversePersonalExpenseApproval(st.id, reasonClean, key, callback)
                        }
                    }
                ) {
                    if (isReversing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري الإلغاء...")
                    } else {
                        Text("تأكيد إلغاء الاعتماد")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isReversing, onClick = { reversingApprovalSettlement = null }) { Text("إلغاء") } }
        )
    }

    // Add Customer Dialog
    if (showAddCustomerDialog) {
        val focusManager = LocalFocusManager.current
        var cName by remember { mutableStateOf("") }
        var cPhone by remember { mutableStateOf("") }
        var cAcc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddCustomerDialog = false },
            title = { Text("إضافة زبون لشركة ${company.name}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = cName,
                        onValueChange = { cName = it },
                        label = { Text("الاسم الكامل") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = cPhone,
                        onValueChange = { cPhone = it },
                        label = { Text("رقم الهاتف / واتساب") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = cAcc,
                        onValueChange = { cAcc = it },
                        label = { Text("رقم حساب الزبون في الشركة") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.runSafely("تم حفظ بطاقة الزبون") {
                        viewModel.repository.upsertCustomer(cName, cPhone, company.id, cAcc)
                    }
                    showAddCustomerDialog = false
                }) { Text("حفظ") }
            },
            dismissButton = { TextButton(onClick = { showAddCustomerDialog = false }) { Text("إلغاء") } }
        )
    }

    // Device Contacts Preview & Safe Duplicate-Checked Import
    importedContactsPreview?.let { list ->
        val selectedPhones = remember(list) { mutableStateListOf<String>().apply { addAll(list.take(20).map { it.normalizedPhone }) } }
        AlertDialog(
            onDismissRequest = { importedContactsPreview = null },
            title = { Text("معاينة استيراد جهات الاتصال (${list.size})") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(list.take(50), key = { it.normalizedPhone }) { c ->
                        val checked = c.normalizedPhone in selectedPhones
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = checked, onCheckedChange = { if (it) selectedPhones.add(c.normalizedPhone) else selectedPhones.remove(c.normalizedPhone) })
                            Column {
                                Text(c.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(c.phone, style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val chosen = list.filter { it.normalizedPhone in selectedPhones }
                    viewModel.runSafely("تم استيراد الزبائن المختارين مع فحص التكرار") {
                        var imported = 0
                        var skipped = 0
                        for (item in chosen) {
                            val dup = viewModel.repository.findCustomerByPhone(item.phone)
                            if (dup != null) { skipped++; continue }
                            viewModel.repository.upsertCustomer(item.displayName, item.phone, company.id)
                            imported++
                        }
                        viewModel.repository.insertImportBatch(CustomerImportBatchEntity(sourceType = "CONTACTS", fileName = "جهات الاتصال", companyId = company.id, importedCount = imported, updatedCount = 0, skippedCount = skipped))
                    }
                    importedContactsPreview = null
                }) { Text("استيراد (${selectedPhones.size})") }
            },
            dismissButton = { TextButton(onClick = { importedContactsPreview = null }) { Text("إلغاء") } }
        )
    }

    // Excel / CSV Import Preview Dialog
    importedRowsPreview?.let { rows ->
        val validCount = rows.count { it.error == null }
        val errorCount = rows.count { it.error != null }
        AlertDialog(
            onDismissRequest = { importedRowsPreview = null },
            title = { Text("معاينة استيراد Excel / CSV") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("صفوف صالحة: $validCount | صفوف بأخطاء: $errorCount", style = MaterialTheme.typography.labelLarge, color = semantic.income)
                    rows.take(8).forEach { r ->
                        Text("${r.rowNumber}. ${r.fullName} — ${r.phone} ${r.error ?: ""}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.runSafely("تم استيراد الزبائن من الملف بنجاح") {
                        var imported = 0
                        var skipped = 0
                        for (r in rows.filter { it.error == null }) {
                            val dup = viewModel.repository.findCustomerByPhone(r.phone) ?: viewModel.repository.findCustomerByNormalizedName(r.fullName)
                            if (dup != null) { skipped++; continue }
                            viewModel.repository.upsertCustomer(r.fullName, r.phone, company.id, r.accountNumber, address = r.address, notes = r.notes)
                            imported++
                        }
                        viewModel.repository.insertImportBatch(CustomerImportBatchEntity(sourceType = "XLSX_CSV", fileName = "ملف خارجي", companyId = company.id, importedCount = imported, updatedCount = 0, skippedCount = skipped))
                    }
                    importedRowsPreview = null
                }) { Text("تأكيد الاستيراد") }
            },
            dismissButton = { TextButton(onClick = { importedRowsPreview = null }) { Text("إلغاء") } }
        )
    }
}

/**
 * Computes exact ledger-based carried-forward opening cash and strictly currency-isolated
 * company daily report text using direct SQLite snapshots on Dispatchers.IO, saving an immutable ReportSnapshotEntity.
 */
private suspend fun generateAndSaveCompanyDailyReport(
    dashboard: CompanyDashboardUi,
    useArabicDigits: Boolean,
    viewModel: HesabatiViewModel
): Pair<String, String> = withContext(Dispatchers.IO) {
    val company = dashboard.company
    val cur = dashboard.currencyCode
    val todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val profDao = viewModel.repository.db.professionalDao()

    val compAdvances = viewModel.repository.db.withTransaction {
        profDao.getCompanyAdvances(company.id).filter { !it.isReversed && it.companyId == company.id }
    }
    val compCollections = viewModel.repository.db.withTransaction {
        profDao.getCompanyCollections(company.id).filter { !it.isReversed && it.companyId == company.id }
    }
    val compExpensesForCur = viewModel.repository.db.withTransaction {
        profDao.getCompanyExpenses(company.id).filter { !it.isReversed && it.companyId == company.id && it.currencyCode.equals(cur, true) }
    }
    val compSplitsForCur = viewModel.repository.db.withTransaction {
        compExpensesForCur.flatMap { exp -> profDao.getSplitsForExpense(exp.id) }
    }
    val compHandovers = viewModel.repository.db.withTransaction {
        profDao.getCompanyHandovers(company.id).filter { !it.isReversed && it.companyId == company.id }
    }
    val compIntercompany = viewModel.repository.db.withTransaction {
        profDao.getAllIntercompanyFinancingsOnce().filter { !it.isReversed }
    }

    val todayAdvs = compAdvances.filter { it.receivedAtEpochMs >= todayStart && it.currencyCode.equals(cur, true) }
    val todayCols = compCollections.filter { it.collectedAtEpochMs >= todayStart && it.currencyCode.equals(cur, true) }
    val splitsByExp = compSplitsForCur.groupBy { it.companyExpenseId }
    val todayExps = compExpensesForCur.filter { it.expenseDateEpochMs >= todayStart }
        .map { exp -> exp to splitsByExp[exp.id].orEmpty() }
    val todayHands = compHandovers.filter { it.handedOverAtEpochMs >= todayStart && it.currencyCode.equals(cur, true) }

    val (carriedAdv, carriedCol) = viewModel.repository.computeCompanyOpeningCashForDate(
        companyOwnerId = company.ownerId,
        currencyCode = cur,
        dayStartEpochMs = todayStart
    )

    val pendingAdvSet = compSplitsForCur
        .filter { it.sourceType == FundingSourceType.COMPANY_ADVANCE }
        .fold(BigDecimal.ZERO) { a, s -> a.add(s.pendingApprovalAmount) }
    val pendingColSet = compSplitsForCur
        .filter { it.sourceType == FundingSourceType.CUSTOMER_COLLECTION }
        .fold(BigDecimal.ZERO) { a, s -> a.add(s.pendingApprovalAmount) }
    val approvedExpsTotal = compExpensesForCur.fold(BigDecimal.ZERO) { a, e -> a.add(e.approvedAmount) }
    val unapprovedExpsTotal = compExpensesForCur.fold(BigDecimal.ZERO) { a, e -> a.add(e.unapprovedAmount) }
    val icSummaryLines = compIntercompany
        .filter { (it.borrowerCompanyId == company.id || it.lenderCompanyId == company.id) && it.currencyCode.equals(cur, true) && it.remainingToSettle > BigDecimal.ZERO }
        .map { ic ->
            val fmtIc = MoneyFormatter.format(ic.remainingToSettle, cur, useArabicDigits, hideBalances = false)
            if (ic.borrowerCompanyId == company.id) "تمويل استثنائي مستحق السداد (متبقي للتسوية): $fmtIc"
            else "تمويل استثنائي ممنوح لشركة أخرى (متبقي للاسترداد): $fmtIc"
        }

    val repNum = viewModel.repository.generateReportNumber("DR-${LocalDate.now().year}")
    val reportData = ReportingEngine.CompanyDailyReportData(
        reportNumber = repNum,
        company = company,
        dateText = ReportingEngine.formatDateArabic(System.currentTimeMillis()),
        currencyCode = cur,
        carriedForwardAdvanceCash = carriedAdv,
        carriedForwardCollectionsCash = carriedCol,
        todayAdvances = todayAdvs,
        todayCollections = todayCols,
        todayExpenses = todayExps,
        todayHandovers = todayHands,
        closingAdvanceCash = dashboard.remainingAdvancesCash,
        closingCollectionsCash = dashboard.undeliveredCollectionsCash,
        pendingAdvanceSettlement = pendingAdvSet,
        pendingCollectionSettlement = pendingColSet,
        pendingPersonalReceivable = dashboard.receivablesForMe,
        approvedExpensesTotal = approvedExpsTotal,
        unapprovedExpensesTotal = unapprovedExpsTotal,
        intercompanySummaryLines = icSummaryLines
    )
    val text = ReportingEngine.buildCompanyDailyWhatsAppText(reportData, useArabicDigits)
    val snap = ReportSnapshotEntity(
        reportNumber = repNum,
        reportType = ReportType.COMPANY_DAILY,
        companyId = company.id,
        currencyCode = cur,
        title = "التقرير اليومي - ${company.name}",
        formattedTextContent = text
    )
    viewModel.repository.saveReportSnapshot(snap)
    text to snap.id
}

@Composable
private fun AddCompanyDialog(
    companyListState: CompanyListUiState,
    viewModel: HesabatiViewModel,
    onDismiss: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    var name by remember { mutableStateOf("") }
    var shortCode by remember { mutableStateOf("") }
    var baseCurrency by remember { mutableStateOf("USD") }
    var accName by remember { mutableStateOf("") }
    var accWhatsapp by remember { mutableStateOf("") }
    var openingAdv by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة شركة مستقلة") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم الشركة") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    singleLine = true
                )
                OutlinedTextField(
                    value = shortCode,
                    onValueChange = { shortCode = it },
                    label = { Text("اختصار (مثال: ABC)") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    singleLine = true
                )
                ChipSelectorRow(companyListState.currencies.map { it.code to "${it.code} (${it.symbol})" }, baseCurrency, { baseCurrency = it })
                OutlinedTextField(
                    value = accName,
                    onValueChange = { accName = it },
                    label = { Text("اسم المحاسب الأساسي") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    singleLine = true
                )
                OutlinedTextField(
                    value = accWhatsapp,
                    onValueChange = { accWhatsapp = it },
                    label = { Text("واتساب المحاسب") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    singleLine = true
                )
                AmountFieldWithCalculator(openingAdv, { openingAdv = it }, "رصيد سلفة افتتاحي (اختياري)", baseCurrency, imeAction = ImeAction.Done)
            }
        },
        confirmButton = {
            Button(onClick = {
                viewModel.runSafely("تمت إضافة الشركة بنجاح") {
                    viewModel.repository.createCompany(
                        name = name,
                        shortCode = shortCode,
                        baseCurrency = baseCurrency,
                        accountantName = accName,
                        accountantWhatsapp = accWhatsapp,
                        openingAdvanceBalance = openingAdv.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                        openingWalletId = companyListState.wallets.firstOrNull {
                            it.wallet.defaultCurrencyCode.equals(baseCurrency, ignoreCase = true)
                        }?.wallet?.id
                    )
                }
                onDismiss()
            }) { Text("حفظ الشركة") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
