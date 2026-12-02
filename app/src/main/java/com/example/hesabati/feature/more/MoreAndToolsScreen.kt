package com.example.hesabati.feature.more

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import android.net.Uri
import com.example.hesabati.core.accounting.FinancialIntegrityChecker
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.DailyClosingEntity
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.FiscalYearStatus
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.money.MoneyFormatter
import com.example.hesabati.core.reporting.ArabicPdfGenerator
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.reporting.ShareManager
import com.example.hesabati.core.reporting.XlsxCsvEngine
import com.example.hesabati.core.security.SecurityManager
import com.example.hesabati.integration.StandardAccountingExcelIntegration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.hesabati.viewmodel.AppShellUiState
import com.example.hesabati.viewmodel.HesabatiViewModel
import com.example.hesabati.viewmodel.ReconciliationMode
import com.example.hesabati.viewmodel.TrialBalanceLoadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun MoreAndToolsScreen(
    shellState: AppShellUiState,
    viewModel: HesabatiViewModel,
    initialSubRoute: String? = null,
    onConsumeInitialSubRoute: () -> Unit = {}
) {
    var activeSubRoute by remember { mutableStateOf<String?>(initialSubRoute) }

    LaunchedEffect(initialSubRoute) {
        if (!initialSubRoute.isNullOrBlank()) {
            activeSubRoute = initialSubRoute
            onConsumeInitialSubRoute()
        }
    }

    if (activeSubRoute != null) {
        BackHandler { activeSubRoute = null }
        when (activeSubRoute) {
            "reports" -> ReportsCenterSubScreen(viewModel, onBack = { activeSubRoute = null })
            "integrity_check" -> FinancialIntegritySubScreen(viewModel, onBack = { activeSubRoute = null })
            "exchange_rates" -> ExchangeRatesSubScreen(viewModel, onBack = { activeSubRoute = null })
            "reconciliation" -> CashReconciliationSubScreen(viewModel, onBack = { activeSubRoute = null })
            "daily_closing" -> DailyClosingSubScreen(viewModel, onBack = { activeSubRoute = null })
            "fiscal_year" -> FiscalYearSubScreen(shellState, viewModel, onBack = { activeSubRoute = null })
            "audit_log" -> AuditLogSubScreen(viewModel, onBack = { activeSubRoute = null })
            "backup" -> BackupAndRestoreSubScreen(viewModel, onBack = { activeSubRoute = null })
            "settings" -> SettingsAndSecuritySubScreen(viewModel, onBack = { activeSubRoute = null })
            else -> activeSubRoute = null
        }
        return
    }

    val semantic = LocalHesabatiColors.current
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("المزيد والأدوات المحاسبية", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "حساباتي | أموالك تحت سيطرتك — تعمل محلياً 100% ومشفّرة بالكامل",
                style = MaterialTheme.typography.bodySmall,
                color = semantic.textSecondary
            )
        }

        // System Health Quick Strip
        item {
            HesabatiCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("حالة السلامة المحاسبية", style = MaterialTheme.typography.labelMedium, color = semantic.textSecondary)
                        Text(
                            if (shellState.unresolvedConflictsCount == 0) "لا توجد تعارضات مسجلة" else "توجد ${shellState.unresolvedConflictsCount} تعارضات للمراجعة",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (shellState.unresolvedConflictsCount == 0) semantic.income else semantic.warning
                        )
                    }
                    StatusBadge(
                        text = shellState.activeFiscalYear?.label ?: "سنة مالية",
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        item { SectionHeader(title = "التقارير والرقابة المحاسبية") }
        item {
            MoreMenuItem(
                icon = Icons.Filled.Assessment,
                title = "مركز التقارير وميزان المراجعة",
                subtitle = "تقارير عربية PDF، تصدير Excel (.xlsx) وCSV، وملف تصدير للبرامج المحاسبية (ERP)",
                tag = "menu_reports",
                onClick = { activeSubRoute = "reports" }
            )
        }
        item {
            MoreMenuItem(
                icon = Icons.Filled.HealthAndSafety,
                title = "فحص سلامة البيانات المالية (16 فحصاً)",
                subtitle = "مدقق محاسبي للقراءة فقط يتحقق من توازن القيود، الذهب، الديون، المدخرات والمحافظ دون أي تعديل",
                tag = "menu_integrity_check",
                onClick = { activeSubRoute = "integrity_check" }
            )
        }
        item {
            MoreMenuItem(
                icon = Icons.Filled.FactCheck,
                title = "الجرد والمطابقة النقدية (عدّاد الفئات)",
                subtitle = "حاسبة فئات العملة ومقارنة النقد الفعلي بالدفتري وقيد تسوية الفروقات بموافقتك",
                tag = "menu_reconciliation",
                onClick = { activeSubRoute = "reconciliation" }
            )
        }
        item {
            MoreMenuItem(
                icon = Icons.Filled.TaskAlt,
                title = "معالج الإغلاق اليومي",
                subtitle = "مراجعة السلف والمقبوضات والمصاريف والتسليمات وحفظ إغلاق اليوم",
                tag = "menu_daily_closing",
                onClick = { activeSubRoute = "daily_closing" }
            )
        }
        item {
            MoreMenuItem(
                icon = Icons.Filled.EventRepeat,
                title = "السنة المالية والإغلاق السنوي",
                subtitle = "إقفال الحسابات المؤقتة في الأرباح المرحلة وتدوير الأرصدة الدائمة بأمان دون تكرار",
                tag = "menu_fiscal_year",
                onClick = { activeSubRoute = "fiscal_year" }
            )
        }

        item { SectionHeader(title = "العملات والأمان والنسخ الاحتياطي") }
        item {
            MoreMenuItem(
                icon = Icons.Filled.CurrencyExchange,
                title = "العملات وأسعار الصرف اليدوية",
                subtitle = "إدارة العملات (USD, SYP, EUR, TRY, SAR...) وتسجيل أسعار الصرف التاريخية يدوياً",
                tag = "menu_fx",
                onClick = { activeSubRoute = "exchange_rates" }
            )
        }
        item {
            MoreMenuItem(
                icon = Icons.Filled.EnhancedEncryption,
                title = "النسخ الاحتياطي المشفر والاستعادة",
                subtitle = "إنشاء ملف .hesabati-backup مشفر بـ AES-256-GCM وتصديره لـ Google Drive أو الهاتف",
                tag = "menu_backup",
                onClick = { activeSubRoute = "backup" }
            )
        }
        item {
            MoreMenuItem(
                icon = Icons.Filled.Policy,
                title = "سجل التدقيق المحاسبي (Audit Log)",
                subtitle = "سجل غير قابل للتعديل لكافة العمليات الحساسة والقيود العكسية",
                tag = "menu_audit_log",
                onClick = { activeSubRoute = "audit_log" }
            )
        }
        item {
            MoreMenuItem(
                icon = Icons.Filled.Settings,
                title = "الإعدادات والأمان والمظهر",
                subtitle = "رمز PIN، البصمة، الوضع الداكن، الأرقام العربية/الإنجليزية، منع لقطات الشاشة",
                tag = "menu_settings",
                onClick = { activeSubRoute = "settings" }
            )
        }
    }
}

@Composable
private fun MoreMenuItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit
) {
    HesabatiCard(onClick = onClick, modifier = Modifier.testTag(tag)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalHesabatiColors.current.textSecondary)
            }
            Icon(Icons.Filled.ChevronLeft, contentDescription = null, tint = LocalHesabatiColors.current.textSecondary)
        }
    }
}

@Composable
private fun SubScreenTopBar(title: String, onBack: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("subscreen_back_button")) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "رجوع")
            }
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}

// =====================================================================
// 1. REPORTS CENTER, TRIAL BALANCE & ERP ACCOUNTING EXPORT
// =====================================================================

@Composable
private fun ReportsCenterSubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val semantic = LocalHesabatiColors.current
    val reportsState by viewModel.reportsState.collectAsStateWithLifecycle()
    val dashState by viewModel.dashboardState.collectAsStateWithLifecycle()
    val tbState = reportsState.trialBalanceLoadState
    val ar = reportsState.useArabicDigits
    fun fmt(v: BigDecimal, c: String) = MoneyFormatter.format(v, c, ar, hideBalances = false)

    LaunchedEffect(reportsState.dataRevision) {
        viewModel.ensureReportsComputed()
    }

    val netWorthReportText = remember(dashState, reportsState, tbState) {
        buildString {
            appendLine("التقرير الشخصي الشامل — حساباتي")
            appendLine("التاريخ: ${ReportingEngine.formatDateArabic(System.currentTimeMillis())}")
            appendLine("عملة التقييم: ${dashState.evalCurrency}")
            appendLine("━━━━━━━━━━━━━━━━━━━━")
            appendLine("صافي الثروة الشخصية الحقيقي: ${fmt(dashState.netWorth, dashState.evalCurrency)}")
            appendLine("النقد الشخصي المملوك: ${fmt(dashState.personalCash, dashState.evalCurrency)}")
            appendLine("المخصص لأهداف الادخار: ${fmt(dashState.totalSavingsAllocated, dashState.evalCurrency)}")
            appendLine("المتاح الحقيقي للصرف: ${fmt(dashState.availableToSpend, dashState.evalCurrency)}")
            appendLine("قيمة أصول الذهب: ${fmt(dashState.goldSummary?.estimatedMarketValue ?: dashState.goldSummary?.totalCostBasis ?: BigDecimal.ZERO, dashState.evalCurrency)}")
            appendLine("المستحقات والديون لي: ${fmt(dashState.totalPersonalReceivables, dashState.evalCurrency)}")
            appendLine("الالتزامات والديون عليّ: ${fmt(dashState.totalPersonalLiabilities, dashState.evalCurrency)}")
            appendLine()
            appendLine("ملخص الشهر الحالي:")
            appendLine("- الدخل الشخصي: ${fmt(dashState.monthlyIncome, dashState.evalCurrency)}")
            appendLine("- المصاريف الشخصية: ${fmt(dashState.monthlyExpense, dashState.evalCurrency)}")
            appendLine()
            appendLine("أموال الشركات في العهدة (منفصلة تماماً عن الثروة الشخصية):")
            appendLine("- الإجمالي في العهدة: ${fmt(dashState.totalCompanyFundsInCustody, dashState.evalCurrency)}")
            dashState.companyDashboards.forEach { cd ->
                appendLine("  • ${cd.company.name}: نقد بالعهدة ${fmt(cd.cashInCustody, cd.currencyCode)} | مستحق لي ${fmt(cd.receivablesForMe, cd.currencyCode)}")
            }
            appendLine("━━━━━━━━━━━━━━━━━━━━")
            val tbStatusLabel = when (tbState) {
                TrialBalanceLoadState.LOADING -> "جاري التحقق..."
                TrialBalanceLoadState.STALE -> "قيد التحديث..."
                TrialBalanceLoadState.ERROR -> "تعذر التحقق"
                TrialBalanceLoadState.EMPTY, TrialBalanceLoadState.READY ->
                    if (reportsState.isTrialBalanceBalanced) "متوازن 100%" else "غير متوازن"
            }
            appendLine("حالة ميزان المراجعة: $tbStatusLabel")
            if (!dashState.isValuationComplete) {
                appendLine("تنبيه تقييم: توجد عملات بدون سعر صرف يدوي (${dashState.missingRateCurrencies.joinToString(", ")}) ولم تُدمج في الإجمالي.")
            }
        }
    }
    var balanceMode by remember { mutableStateOf("FUNCTIONAL") }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("مركز التقارير وميزان المراجعة", onBack)
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HesabatiCard {
                    Text("التقرير الشخصي وصافي الثروة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(netWorthReportText, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val pdf = withContext(Dispatchers.IO) {
                                        ArabicPdfGenerator.generateReportPdf(
                                            context = context,
                                            title = "التقرير الشخصي وصافي الثروة",
                                            subtitle = "حساباتي | ${ReportingEngine.formatDateArabic(System.currentTimeMillis())}",
                                            bodyText = netWorthReportText,
                                            fileNamePrefix = "personal_net_worth"
                                        )
                                    }
                                    ShareManager.shareFileViaFileProvider(context, pdf, "application/pdf")
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("export_personal_pdf_btn")
                        ) {
                            Icon(Icons.Filled.PictureAsPdf, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("تصدير PDF")
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val file = withContext(Dispatchers.IO) {
                                        val snapshot = viewModel.repository.reportRepository.getFullTransactionReportSnapshot(
                                            dataRevision = reportsState.dataRevision
                                        )
                                        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                                        val out = File(dir, "hesabati_transactions_${System.currentTimeMillis()}.xlsx")
                                        val headers = listOf("رقم السند", "التاريخ", "النوع", "المبلغ", "العملة", "الحالة", "البيان")
                                        val rows = snapshot.transactions.map { tx ->
                                            listOf(
                                                tx.documentNumber,
                                                ReportingEngine.formatDateArabic(tx.transactionDateEpochMs),
                                                tx.transactionType.labelAr,
                                                tx.amount.toPlainString(),
                                                tx.currencyCode,
                                                tx.status.labelAr,
                                                tx.description
                                            )
                                        }
                                        XlsxCsvEngine.writeXlsxWorkbook(out, "سجل الحركات", headers, rows)
                                    }
                                    ShareManager.shareFileViaFileProvider(
                                        context,
                                        file,
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("export_transactions_xlsx_btn")
                        ) {
                            Icon(Icons.Filled.TableView, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("تصدير Excel")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val snapshot = viewModel.repository.reportRepository.getErpExportSnapshot(
                                            dataRevision = reportsState.dataRevision
                                        )
                                        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                                        val out = File(dir, "hesabati_erp_journal_${System.currentTimeMillis()}.xlsx")
                                        StandardAccountingExcelIntegration().exportJournalEntriesToFile(
                                            outputFile = out,
                                            transactions = snapshot.transactions,
                                            journalLines = snapshot.journalLines
                                        )
                                    }
                                }
                                res.onSuccess { f ->
                                    ShareManager.shareFileViaFileProvider(
                                        context, f, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                                    )
                                }.onFailure { viewModel.showMessage(it.message ?: "فشل تصدير ملف ERP") }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("export_erp_journal_btn")
                    ) {
                        Icon(Icons.Filled.AccountTree, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("تصدير قيود اليومية للبرامج المحاسبية (ERP Excel)")
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("ميزان المراجعة وأرصدة العملات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        val (badgeText, badgeColor) = when (tbState) {
                            TrialBalanceLoadState.LOADING -> "جاري التحقق..." to semantic.transfer
                            TrialBalanceLoadState.STALE -> "قيد التحديث..." to semantic.warning
                            TrialBalanceLoadState.ERROR -> "تعذر التحقق" to semantic.expense
                            TrialBalanceLoadState.EMPTY, TrialBalanceLoadState.READY ->
                                if (reportsState.isTrialBalanceBalanced) "متوازن 100%" to semantic.income
                                else "غير متوازن" to semantic.expense
                        }
                        StatusBadge(text = badgeText, color = badgeColor)
                    }
                    ChipSelectorRow(
                        items = listOf(
                            "FUNCTIONAL" to "ميزان المراجعة الوظيفي (المتوازن)",
                            "ORIGINAL" to "أرصدة العملات الأصلية"
                        ),
                        selectedKey = balanceMode,
                        onSelect = { balanceMode = it }
                    )
                }
            }

            when (tbState) {
                TrialBalanceLoadState.LOADING -> {
                    item {
                        HesabatiCard {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                                Text("جاري حساب ومطابقة ميزان المراجعة...", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                TrialBalanceLoadState.ERROR -> {
                    item {
                        HesabatiCard {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = reportsState.reportsError ?: "حدث خطأ أثناء حساب ميزان المراجعة",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = semantic.expense
                                )
                                Button(onClick = { viewModel.ensureReportsComputed(force = true) }) {
                                    Text("إعادة المحاولة")
                                }
                            }
                        }
                    }
                }
                TrialBalanceLoadState.STALE -> {
                    item {
                        HesabatiCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("تغيرت البيانات — جاري تحديث الميزان...", style = MaterialTheme.typography.bodySmall, color = semantic.warning)
                                TextButton(onClick = { viewModel.ensureReportsComputed(force = true) }) {
                                    Text("تحديث")
                                }
                            }
                        }
                    }
                }
                TrialBalanceLoadState.EMPTY -> {
                    item {
                        EmptyStateCard(
                            icon = if (balanceMode == "FUNCTIONAL") Icons.Filled.Balance else Icons.Filled.CurrencyExchange,
                            title = if (balanceMode == "FUNCTIONAL") "لا توجد قيود مرحّلة بعد" else "لا توجد أرصدة عملات أصلية بعد",
                            description = if (balanceMode == "FUNCTIONAL")
                                "ستظهر جميع الحسابات المدينة والدائنة بالعملة الوظيفية المتوازنة هنا تلقائياً."
                            else
                                "ستظهر أرصدة كل حساب بعملته الأصلية (بما في ذلك حسابات الصرافة متعددة العملات) هنا."
                        )
                    }
                }
                TrialBalanceLoadState.READY -> {
                    if (balanceMode == "FUNCTIONAL") {
                        items(reportsState.functionalTrialBalanceRows) { row ->
                            HesabatiCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${row.accountRole.codePrefix} • ${row.accountRole.titleAr}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        Text("${row.ownerName} • عملة وظيفية: ${row.functionalCurrencyCode}", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("مدين: ${fmt(row.totalFunctionalDebit, row.functionalCurrencyCode)}", style = MaterialTheme.typography.labelMedium, color = semantic.income)
                                        Text("دائن: ${fmt(row.totalFunctionalCredit, row.functionalCurrencyCode)}", style = MaterialTheme.typography.labelMedium, color = semantic.transfer)
                                    }
                                }
                            }
                        }
                    } else {
                        items(reportsState.originalCurrencyBalanceRows) { row ->
                            HesabatiCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${row.accountRole.codePrefix} • ${row.accountRole.titleAr}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        Text("${row.ownerName} • عملة أصلية: ${row.currencyCode}", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("مدين: ${fmt(row.totalDebit, row.currencyCode)}", style = MaterialTheme.typography.labelSmall, color = semantic.income)
                                        Text("دائن: ${fmt(row.totalCredit, row.currencyCode)}", style = MaterialTheme.typography.labelSmall, color = semantic.transfer)
                                        Text("الصافي: ${fmt(row.netDebitMinusCredit, row.currencyCode)}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// 1B. READ-ONLY FINANCIAL INTEGRITY CHECKER (16 INVARIANTS)
// =====================================================================

@Composable
private fun FinancialIntegritySubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val semantic = LocalHesabatiColors.current
    val reportsState by viewModel.reportsState.collectAsStateWithLifecycle()
    val report = reportsState.integrityReport
    var selectedConflictForResolution by remember { mutableStateOf<com.example.hesabati.core.database.IntegrityConflictEntity?>(null) }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("فحص سلامة البيانات المالية", onBack)
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HesabatiCard {
                    Text("المدقق المحاسبي التلقائي (للقراءة فقط)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "يفحص القواعد المحاسبية داخل لقطة متسقة للقراءة فقط: توازن القيود اليومية وميزان المراجعة الوظيفي، منع الأرصدة النقدية السالبة على مستوى المصدر، تطابق عهد السلف والمقبوضات والمحافظ والذهب والديون والمدخرات، وصلاحية السنوات المالية وسجل التعارضات — دون تعديل أي بيانات.",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.textSecondary
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { viewModel.runFinancialIntegrityCheck() },
                        enabled = !reportsState.isRunningIntegrityCheck,
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("run_integrity_check_btn")
                    ) {
                        if (reportsState.isRunningIntegrityCheck) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(8.dp))
                            Text("جاري الفحص المحاسبي الشامل...")
                        } else {
                            Icon(Icons.Filled.VerifiedUser, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("تشغيل الفحص الآن")
                        }
                    }
                }
            }

            val unresolvedConflicts = reportsState.integrityConflicts.filter { !it.isResolved }

            if (unresolvedConflicts.isNotEmpty()) {
                item {
                    HesabatiCard(containerColor = semantic.warning.copy(alpha = 0.12f)) {
                        Text(
                            "تعارضات سلامة مسجّلة غير محلولة (${unresolvedConflicts.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = semantic.warning
                        )
                        Spacer(Modifier.height(6.dp))
                        unresolvedConflicts.forEach { conflict ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "• [${conflict.conflictType}] ${conflict.descriptionAr}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantic.textSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { selectedConflictForResolution = conflict }) {
                                    Text("معالجة", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            if (report != null) {
                val statusColor = when (report.status) {
                    FinancialIntegrityChecker.AuditStatus.HEALTHY -> semantic.income
                    FinancialIntegrityChecker.AuditStatus.HEALTHY_WITH_WARNINGS -> semantic.warning
                    FinancialIntegrityChecker.AuditStatus.CRITICAL_ERRORS -> semantic.expense
                    FinancialIntegrityChecker.AuditStatus.INCOMPLETE_AUDIT -> semantic.expense
                }
                val statusTitle = when (report.status) {
                    FinancialIntegrityChecker.AuditStatus.HEALTHY -> "الحالة: جميع القواعد المحاسبية سليمة (${report.status.labelAr})"
                    FinancialIntegrityChecker.AuditStatus.HEALTHY_WITH_WARNINGS -> "الحالة: ${report.status.labelAr} — يرجى مراجعة التنبيهات أدناه"
                    FinancialIntegrityChecker.AuditStatus.CRITICAL_ERRORS -> "الحالة: ${report.status.labelAr} — يمنع الإغلاق السنوي قبل المعالجة"
                    FinancialIntegrityChecker.AuditStatus.INCOMPLETE_AUDIT -> "الحالة: ${report.status.labelAr} — تعذر التحقق الكامل من السجلات"
                }
                item {
                    HesabatiCard(
                        containerColor = statusColor.copy(alpha = 0.08f)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = statusTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = statusColor,
                                modifier = Modifier.weight(1f)
                            )
                            StatusBadge(
                                text = "${report.passedChecks}/${report.executedChecks}",
                                color = statusColor
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "وقت الفحص: ${ReportingEngine.formatDateArabic(report.checkedAtEpochMs)}\n" +
                                "• الحركات المفحوصة: ${report.checkedTransactionsCount} • القيود: ${report.checkedJournalEntriesCount} • السطور: ${report.checkedJournalLinesCount}\n" +
                                "• مشاكل حرجة: ${report.criticalCount} • تحذيرات: ${report.warningCount} • الفحوص المنفذة: ${report.executedChecks}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (report.status == FinancialIntegrityChecker.AuditStatus.HEALTHY && report.issues.isEmpty()) {
                    item {
                        EmptyStateCard(
                            icon = Icons.Filled.CheckCircle,
                            title = "جميع الفحوصات المنفذة (${report.executedChecks}) ناجحة",
                            description = "لم يتم العثور على أي اختلالات أو تعارضات في القيود المزدوجة أو الجداول التشغيلية."
                        )
                    }
                } else {
                    items(report.issues) { issue ->
                        val color = when (issue.severity) {
                            FinancialIntegrityChecker.IntegritySeverity.CRITICAL -> semantic.expense
                            FinancialIntegrityChecker.IntegritySeverity.WARNING -> semantic.warning
                            FinancialIntegrityChecker.IntegritySeverity.INFO -> semantic.transfer
                        }
                        HesabatiCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(issue.category, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                StatusBadge(issue.severity.labelAr, color)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(issue.descriptionAr, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(4.dp))
                            Text("الإجراء المقترح: ${issue.suggestedActionAr}", style = MaterialTheme.typography.labelSmall, color = color)
                        }
                    }
                }
            }
        }
    }
    selectedConflictForResolution?.let { conflict ->
        var noteInput by remember(conflict.id) { mutableStateOf("") }
        var selectedCmd by remember(conflict.id) { mutableStateOf("RepairMissingAllocationReference") }
        AlertDialog(
            onDismissRequest = { selectedConflictForResolution = null },
            title = { Text("معالجة تعارض موثقة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(conflict.descriptionAr, style = MaterialTheme.typography.bodySmall)
                    ChipSelectorRow(
                        items = listOf(
                            "RepairMissingAllocationReference" to "إصلاح مرجع تخصيص",
                            "ResolveHistoricalDuplicate" to "حل تكرار تاريخي",
                            "ReconcileCustodySource" to "مطابقة مصدر عهدة"
                        ),
                        selectedKey = selectedCmd,
                        onSelect = { selectedCmd = it }
                    )
                    OutlinedTextField(
                        value = noteInput,
                        onValueChange = { noteInput = it },
                        label = { Text("ملاحظة التدقيق والإثبات") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = noteInput.isNotBlank(),
                    onClick = {
                        val cmd = when (selectedCmd) {
                            "ResolveHistoricalDuplicate" -> com.example.hesabati.data.HesabatiRepository.RemediationCommand.ResolveHistoricalDuplicate(
                                conflictId = conflict.id,
                                keepRecordId = conflict.relatedId ?: conflict.recordId,
                                duplicateRecordId = conflict.recordId,
                                note = noteInput
                            )
                            "ReconcileCustodySource" -> com.example.hesabati.data.HesabatiRepository.RemediationCommand.ReconcileCustodySource(
                                conflictId = conflict.id,
                                companyId = reportsState.companies.firstOrNull()?.id.orEmpty(),
                                walletId = conflict.recordId,
                                currencyCode = reportsState.evalCurrency,
                                note = noteInput
                            )
                            else -> com.example.hesabati.data.HesabatiRepository.RemediationCommand.RepairMissingAllocationReference(
                                conflictId = conflict.id,
                                transactionId = conflict.relatedId ?: conflict.recordId,
                                note = noteInput
                            )
                        }
                        viewModel.runSafely("تم التحقق من الإصلاح وإغلاق التعارض") {
                            viewModel.repository.resolveIntegrityConflict(cmd)
                        }
                        selectedConflictForResolution = null
                    }
                ) { Text("تنفيذ والتحقق") }
            },
            dismissButton = {
                TextButton(onClick = { selectedConflictForResolution = null }) { Text("إلغاء") }
            }
        )
    }
}

// =====================================================================
// 2. MANUAL EXCHANGE RATES & CURRENCIES
// =====================================================================

@Composable
private fun ExchangeRatesSubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val settingsState by viewModel.settingsState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var fromCur by remember { mutableStateOf("USD") }
    var toCur by remember { mutableStateOf("SYP") }
    var rateText by remember { mutableStateOf("") }
    var noteText by remember { mutableStateOf("سعر السوق اليدوي") }
    var showAddCurrency by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("العملات وأسعار الصرف اليدوية", onBack)
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HesabatiCard {
                    Text("إضافة سعر صرف يدوي", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "التطبيق لا يجلب أسعار صرف من الإنترنت أبداً. كل تحويل وتقييم يعتمد على الأسعار التي تسجلها يدوياً.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalHesabatiColors.current.textSecondary
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("من عملة:", style = MaterialTheme.typography.labelMedium)
                    ChipSelectorRow(
                        items = settingsState.currencies.map { it.code to it.code },
                        selectedKey = fromCur,
                        onSelect = { fromCur = it }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("إلى عملة:", style = MaterialTheme.typography.labelMedium)
                    ChipSelectorRow(
                        items = settingsState.currencies.map { it.code to it.code },
                        selectedKey = toCur,
                        onSelect = { toCur = it }
                    )
                    Spacer(Modifier.height(8.dp))
                    AmountFieldWithCalculator(
                        value = rateText,
                        onValueChange = { rateText = it },
                        label = "سعر الصرف (1 $fromCur يساوي كم $toCur)",
                        currencyCode = toCur,
                        testTag = "fx_rate_input"
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        label = { Text("مصدر السعر / ملاحظة") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val r = rateText.toBigDecimalOrNull() ?: return@Button
                                viewModel.runSafely("تم حفظ سعر الصرف اليدوي") {
                                    viewModel.repository.addManualExchangeRate(fromCur, toCur, r, sourceNote = noteText)
                                }
                                rateText = ""
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("save_fx_rate_btn")
                        ) { Text("حفظ السعر") }
                        OutlinedButton(
                            onClick = { showAddCurrency = true },
                            modifier = Modifier.height(48.dp)
                        ) { Text("عملة جديدة") }
                    }
                }
            }

            item { SectionHeader(title = "سجل أسعار الصرف التاريخية") }
            if (settingsState.exchangeRates.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Filled.CurrencyExchange,
                        title = "لا توجد أسعار صرف مسجلة بعد",
                        description = "أضف سعر الصرف يدوياً لتفعيل تقييم صافي الثروة متعدد العملات."
                    )
                }
            } else {
                items(settingsState.exchangeRates, key = { it.id }) { r ->
                    HesabatiCard {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("1 ${r.fromCurrency} = ${r.rate.stripTrailingZeros().toPlainString()} ${r.toCurrency}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text("${ReportingEngine.formatDateArabic(r.effectiveDateEpochMs)} • ${r.sourceNote}", style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                            }
                            StatusBadge(text = "يدوي", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }

    if (showAddCurrency) {
        var code by remember { mutableStateOf("") }
        var nameAr by remember { mutableStateOf("") }
        var symbol by remember { mutableStateOf("") }
        var decimals by remember { mutableStateOf("2") }
        AlertDialog(
            onDismissRequest = { showAddCurrency = false },
            title = { Text("إضافة عملة مخصصة") },
            text = {
                val focusManager = LocalFocusManager.current
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("الرمز (مثل KWD)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    OutlinedTextField(
                        value = nameAr,
                        onValueChange = { nameAr = it },
                        label = { Text("الاسم بالعربية") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    OutlinedTextField(
                        value = symbol,
                        onValueChange = { symbol = it },
                        label = { Text("الاختصار (د.ك)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
                    )
                    OutlinedTextField(
                        value = decimals,
                        onValueChange = { decimals = it.filter { c -> c.isDigit() } },
                        label = { Text("عدد الخانات العشرية") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() })
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.runSafely("تمت إضافة العملة $code") {
                        viewModel.repository.addCustomCurrency(code, nameAr, code, symbol, decimals.toIntOrNull() ?: 2, "1,5,10,20,50,100")
                    }
                    showAddCurrency = false
                }) { Text("حفظ") }
            },
            dismissButton = { TextButton(onClick = { showAddCurrency = false }) { Text("إلغاء") } }
        )
    }
}

// =====================================================================
// 3. CASH RECONCILIATION CENTER WITH BANKNOTE DENOMINATION CALCULATOR
// =====================================================================

@Composable
private fun CashReconciliationSubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val semantic = LocalHesabatiColors.current
    val cashRecState by viewModel.cashReconciliationState.collectAsStateWithLifecycle()
    var reconciliationMode by remember { mutableStateOf(ReconciliationMode.FULL_WALLET) }
    var selectedWalletId by remember(cashRecState.wallets) {
        mutableStateOf(cashRecState.wallets.firstOrNull()?.wallet?.id.orEmpty())
    }
    val selectedWalletUi = cashRecState.wallets.firstOrNull { it.wallet.id == selectedWalletId }
    val currencyCode = selectedWalletUi?.wallet?.defaultCurrencyCode ?: cashRecState.evalCurrency

    val walletSlices = remember(selectedWalletUi, currencyCode) {
        selectedWalletUi?.ownerSlices?.filter { it.currencyCode.equals(currencyCode, true) }.orEmpty()
    }
    var selectedOwnerId by remember(selectedWalletId, walletSlices) {
        mutableStateOf(walletSlices.firstOrNull()?.ownerId.orEmpty())
    }
    var selectedSourceType by remember(selectedOwnerId) {
        mutableStateOf(
            if (selectedOwnerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH
            else FundingSourceType.COMPANY_ADVANCE
        )
    }
    // Explicit target owner/source for FULL_WALLET variance (never silently assumed!)
    var fullModeVarianceOwnerId by remember(selectedWalletId) { mutableStateOf<String?>(null) }
    var fullModeVarianceSourceType by remember(selectedWalletId) { mutableStateOf<FundingSourceType?>(null) }

    var useCalculator by remember { mutableStateOf(true) }
    var manualActualText by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var postAdjustment by remember { mutableStateOf(false) }

    val selectedCurrencyObj = cashRecState.currencies.firstOrNull { it.code.equals(currencyCode, true) }
    val denominations = remember(selectedCurrencyObj) {
        selectedCurrencyObj?.denominationsCsv
            ?.split(",")
            ?.mapNotNull { it.trim().toBigDecimalOrNull() }
            ?.sortedDescending()
            .orEmpty()
            .ifEmpty { listOf(BigDecimal(100), BigDecimal(50), BigDecimal(20), BigDecimal(10), BigDecimal(5), BigDecimal(1)) }
    }
    val counts = remember(currencyCode) { mutableStateMapOf<BigDecimal, String>() }

    val countedFromDenoms = denominations.fold(BigDecimal.ZERO) { acc, denom ->
        val qty = counts[denom]?.toBigDecimalOrNull() ?: BigDecimal.ZERO
        acc.add(denom.multiply(qty))
    }
    val actualCounted = if (useCalculator) countedFromDenoms else (manualActualText.toBigDecimalOrNull() ?: BigDecimal.ZERO)
    val bookBalance = when (reconciliationMode) {
        ReconciliationMode.FULL_WALLET -> selectedWalletUi?.totalsByCurrency?.get(currencyCode) ?: BigDecimal.ZERO
        ReconciliationMode.OWNER_SLICE ->
            if (selectedOwnerId.isBlank()) BigDecimal.ZERO
            else cashRecState.getSourceBalance(selectedWalletId, selectedOwnerId, selectedSourceType, currencyCode)
    }
    val variance = actualCounted.subtract(bookBalance)

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("الجرد والمطابقة النقدية", onBack)
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HesabatiCard {
                    Text("نوع الجرد النقدي", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    ChipSelectorRow(
                        items = listOf(
                            ReconciliationMode.FULL_WALLET.name to "جرد المحفظة الكاملة",
                            ReconciliationMode.OWNER_SLICE.name to "جرد حصة مالك ومصدر"
                        ),
                        selectedKey = reconciliationMode.name,
                        onSelect = { reconciliationMode = ReconciliationMode.valueOf(it) }
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("اختر المحفظة للجرد (عملة الجرد ثابتة حسب المحفظة)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    ChipSelectorRow(
                        items = cashRecState.wallets.map { it.wallet.id to "${it.wallet.name} [${it.wallet.defaultCurrencyCode}]" },
                        selectedKey = selectedWalletId,
                        onSelect = { selectedWalletId = it }
                    )
                    if (reconciliationMode == ReconciliationMode.OWNER_SLICE && walletSlices.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("المالك داخل المحفظة:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        ChipSelectorRow(
                            items = walletSlices.map { it.ownerId to it.ownerName },
                            selectedKey = selectedOwnerId,
                            onSelect = { ownerId ->
                                selectedOwnerId = ownerId
                                selectedSourceType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else FundingSourceType.COMPANY_ADVANCE
                            }
                        )
                        Spacer(Modifier.height(6.dp))
                        val allowedSources = if (selectedOwnerId == PERSONAL_OWNER_ID) {
                            listOf(FundingSourceType.PERSONAL_CASH to "نقد شخصي")
                        } else {
                            listOf(
                                FundingSourceType.COMPANY_ADVANCE to "سلف الشركة",
                                FundingSourceType.CUSTOMER_COLLECTION to "مقبوضات الزبائن"
                            )
                        }
                        ChipSelectorRow(
                            items = allowedSources.map { it.first.name to it.second },
                            selectedKey = selectedSourceType.name,
                            onSelect = { selectedSourceType = FundingSourceType.valueOf(it) }
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    StatusBadge(
                        text = "عملة الحساب المقفلة: $currencyCode",
                        color = semantic.gold
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("الرصيد الدفتري في المحفظة", style = MaterialTheme.typography.labelMedium, color = semantic.textSecondary)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    MoneyFormatter.format(bookBalance, currencyCode, cashRecState.useArabicDigits),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("الفرق (الفعلي - الدفتري)", style = MaterialTheme.typography.labelMedium, color = semantic.textSecondary)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    MoneyFormatter.format(variance, currencyCode, cashRecState.useArabicDigits),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = when {
                                        variance.compareTo(BigDecimal.ZERO) == 0 -> semantic.income
                                        variance > BigDecimal.ZERO -> semantic.transfer
                                        else -> semantic.expense
                                    }
                                )
                            }
                        }
                    }

                    // Show owner slices inside selected wallet so accountant knows exact breakdown
                    if (walletSlices.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(6.dp))
                        Text("تفصيل الملكية داخل هذه المحفظة:", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                        walletSlices.forEach { s ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(s.ownerName, style = MaterialTheme.typography.bodySmall)
                                Text(MoneyFormatter.format(s.balance, s.currencyCode, cashRecState.useArabicDigits), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            }
                        }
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
                        Text("عدّاد فئات الأوراق النقدية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Switch(checked = useCalculator, onCheckedChange = { useCalculator = it })
                    }
                    Spacer(Modifier.height(8.dp))
                    if (useCalculator) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            denominations.forEach { denom ->
                                val qtyStr = counts[denom] ?: ""
                                val subtotal = denom.multiply(qtyStr.toBigDecimalOrNull() ?: BigDecimal.ZERO)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "فئة ${denom.stripTrailingZeros().toPlainString()}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(88.dp)
                                    )
                                    OutlinedTextField(
                                        value = qtyStr,
                                        onValueChange = { counts[denom] = it.filter { c -> c.isDigit() } },
                                        placeholder = { Text("العدد") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.width(100.dp)
                                    )
                                    Text(
                                        text = "= ${MoneyFormatter.format(subtotal, currencyCode, cashRecState.useArabicDigits)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    } else {
                        AmountFieldWithCalculator(
                            value = manualActualText,
                            onValueChange = { manualActualText = it },
                            label = "النقد الفعلي المعدود يدوياً",
                            currencyCode = currencyCode,
                            testTag = "reconcile_manual_actual_input"
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "إجمالي النقد الفعلي: ${MoneyFormatter.format(actualCounted, currencyCode, cashRecState.useArabicDigits)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(8.dp))
                    val recFocusManager = LocalFocusManager.current
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        label = { Text("سبب الفرق (في حال وجود عجز أو زيادة)") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { recFocusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("ملاحظات الجرد") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (variance.compareTo(BigDecimal.ZERO) != 0) {
                        if (reconciliationMode == ReconciliationMode.FULL_WALLET && walletSlices.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "حدد المالك ومصدر التمويل الذي يتحمل هذا الفرق قبل الترحيل:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = semantic.warning
                            )
                            Spacer(Modifier.height(4.dp))
                            ChipSelectorRow(
                                items = walletSlices.map { it.ownerId to it.ownerName },
                                selectedKey = fullModeVarianceOwnerId.orEmpty(),
                                onSelect = { ownerId ->
                                    fullModeVarianceOwnerId = ownerId
                                    fullModeVarianceSourceType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else FundingSourceType.COMPANY_ADVANCE
                                }
                            )
                            fullModeVarianceOwnerId?.let { chosenOwner ->
                                val srcOptions = if (chosenOwner == PERSONAL_OWNER_ID) {
                                    listOf(FundingSourceType.PERSONAL_CASH to "نقد شخصي")
                                } else {
                                    listOf(
                                        FundingSourceType.COMPANY_ADVANCE to "سلف الشركة",
                                        FundingSourceType.CUSTOMER_COLLECTION to "مقبوضات الزبائن"
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                ChipSelectorRow(
                                    items = srcOptions.map { it.first.name to it.second },
                                    selectedKey = fullModeVarianceSourceType?.name.orEmpty(),
                                    onSelect = { fullModeVarianceSourceType = FundingSourceType.valueOf(it) }
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = postAdjustment, onCheckedChange = { postAdjustment = it })
                            Text(
                                "أوافق صراحةً على ترحيل قيد تسوية فرق الجرد الآن (لن يُرحّل بدون موافقتك)",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            if (selectedWalletId.isBlank()) return@Button
                            val denomSummary = denominations.joinToString(",") { d ->
                                "${d.stripTrailingZeros().toPlainString()}:${counts[d] ?: "0"}"
                            }
                            val opKey = "REC_${selectedWalletId}_${cashRecState.ledgerRevision}_${System.currentTimeMillis()}"
                            val opEpoch = System.currentTimeMillis()
                            viewModel.runSafely("تم حفظ نتيجة الجرد بنجاح") {
                                when (reconciliationMode) {
                                    ReconciliationMode.FULL_WALLET -> viewModel.repository.reconcileFullWalletCash(
                                        walletId = selectedWalletId,
                                        currencyCode = currencyCode,
                                        actualCountedBalance = actualCounted,
                                        denominationsJson = denomSummary,
                                        reason = reason.ifBlank { if (variance.compareTo(BigDecimal.ZERO) == 0) "مطابق تماماً" else "فرق جرد" },
                                        notes = notes,
                                        postAdjustmentNow = postAdjustment,
                                        adjustmentOwnerId = fullModeVarianceOwnerId,
                                        adjustmentSourceType = fullModeVarianceSourceType,
                                        idempotencyKey = opKey,
                                        expectedBookBalanceFromUi = bookBalance,
                                        expectedLedgerRevision = cashRecState.ledgerRevision,
                                        operationDateEpochMs = opEpoch
                                    )
                                    ReconciliationMode.OWNER_SLICE -> viewModel.repository.reconcileWalletCash(
                                        walletId = selectedWalletId,
                                        ownerId = selectedOwnerId.ifBlank { PERSONAL_OWNER_ID },
                                        currencyCode = currencyCode,
                                        fundingSourceType = selectedSourceType,
                                        actualCountedBalance = actualCounted,
                                        denominationsJson = denomSummary,
                                        reason = reason.ifBlank { if (variance.compareTo(BigDecimal.ZERO) == 0) "مطابق تماماً" else "فرق جرد" },
                                        notes = notes,
                                        postAdjustmentNow = postAdjustment,
                                        idempotencyKey = opKey,
                                        expectedBookBalanceFromUi = bookBalance,
                                        expectedLedgerRevision = cashRecState.ledgerRevision,
                                        operationDateEpochMs = opEpoch
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("save_reconciliation_btn")
                    ) { Text("حفظ الجرد") }
                }
            }

            if (cashRecState.reconciliations.isNotEmpty()) {
                item { SectionHeader(title = "سجل عمليات الجرد السابقة") }
                items(cashRecState.reconciliations, key = { it.id }) { rec ->
                    HesabatiCard {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("الفعلي: ${MoneyFormatter.format(rec.actualCountedBalance, rec.currencyCode)} | الدفتري: ${MoneyFormatter.format(rec.bookBalance, rec.currencyCode)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                Text("${ReportingEngine.formatDateArabic(rec.reconciledAtEpochMs)} • ${rec.reason}", style = MaterialTheme.typography.labelSmall, color = semantic.textSecondary)
                            }
                            StatusBadge(
                                text = if (rec.variance.compareTo(BigDecimal.ZERO) == 0) "مطابق" else "فرق ${rec.variance}",
                                color = if (rec.variance.compareTo(BigDecimal.ZERO) == 0) semantic.income else semantic.warning
                            )
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// 4. DAILY CLOSING WIZARD
// =====================================================================

@Composable
private fun DailyClosingSubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val reportsState by viewModel.reportsState.collectAsStateWithLifecycle()
    val dashState by viewModel.dashboardState.collectAsStateWithLifecycle()
    val todayKey = remember { LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd")) }
    val pendingItems = dashState.companyDashboards.count {
        it.undeliveredCollectionsCash > BigDecimal.ZERO || it.unapprovedExpensesTotal > BigDecimal.ZERO
    }
    val todayAlreadyClosed = reportsState.dailyClosings.any { it.closingDateKey == todayKey && it.scopeKey == "ALL" && it.isFinalized }
    var isClosingDay by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("معالج الإغلاق اليومي", onBack)
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HesabatiCard {
                    Text("مراجعة اليوم: $todayKey", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("• عدد مقبوضات الزبائن اليوم: ${dashState.todayCollectionsCount}", style = MaterialTheme.typography.bodyMedium)
                    Text("• الدخل الشخصي اليوم: ${MoneyFormatter.format(dashState.todayIncome, dashState.evalCurrency, reportsState.useArabicDigits)}", style = MaterialTheme.typography.bodyMedium)
                    Text("• المصاريف الشخصية اليوم: ${MoneyFormatter.format(dashState.todayExpense, dashState.evalCurrency, reportsState.useArabicDigits)}", style = MaterialTheme.typography.bodyMedium)
                    Text("• عناصر بانتظار التسليم أو الاعتماد: $pendingItems", style = MaterialTheme.typography.bodyMedium, color = if (pendingItems > 0) LocalHesabatiColors.current.warning else LocalHesabatiColors.current.income)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "ملاحظة محاسبية: بعد اعتماد الإغلاق اليومي لا يمكن إعادة فتح اليوم المغلق؛ أي تصحيح لاحق يتم عبر قيد عكسي أو قيد تصحيحي في يوم مفتوح.",
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalHesabatiColors.current.textSecondary
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (isClosingDay) return@Button
                            isClosingDay = true
                            viewModel.runSafely(
                                successMsg = "تم اعتماد وحفظ الإغلاق اليومي لتاريخ $todayKey",
                                operationKey = "daily_close_$todayKey",
                                onResult = { isClosingDay = false }
                            ) {
                                viewModel.repository.saveDailyClosing(
                                    scopeKey = "ALL",
                                    dateKey = todayKey
                                )
                            }
                        },
                        enabled = !todayAlreadyClosed && !isClosingDay,
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("confirm_daily_closing_btn")
                    ) {
                        if (isClosingDay) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(8.dp))
                            Text("جاري اعتماد الإغلاق...")
                        } else {
                            Icon(Icons.Filled.TaskAlt, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (todayAlreadyClosed) "يوم $todayKey مغلق ومعتمد" else "اعتماد وحفظ الإغلاق اليومي")
                        }
                    }
                }
            }

            if (reportsState.dailyClosings.isNotEmpty()) {
                item { SectionHeader(title = "سجل الإغلاقات اليومية") }
                items(reportsState.dailyClosings, key = { it.id }) { dc ->
                    HesabatiCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("إغلاق يوم ${dc.closingDateKey} (${dc.scopeKey})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                if (dc.openingBalanceSummary.isNotBlank()) {
                                    Text(dc.openingBalanceSummary, style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                                }
                                Text(dc.closingBalanceSummary, style = MaterialTheme.typography.bodySmall, color = LocalHesabatiColors.current.textSecondary)
                                if (!dc.reopenedReason.isNullOrBlank()) {
                                    Text(
                                        "سجل تاريخي — سبب إعادة الفتح السابقة: ${dc.reopenedReason}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = LocalHesabatiColors.current.warning
                                    )
                                }
                            }
                            StatusBadge(
                                text = if (dc.isFinalized) "مغلق نهائياً" else "سجل قديم مفتوح",
                                color = if (dc.isFinalized) LocalHesabatiColors.current.income else LocalHesabatiColors.current.warning
                            )
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// 5. FISCAL YEAR CLOSING (IDEMPOTENT, ZERO DOUBLE COUNTING)
// =====================================================================

@Composable
private fun FiscalYearSubScreen(
    shellState: AppShellUiState,
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val reportsState by viewModel.reportsState.collectAsStateWithLifecycle()
    LaunchedEffect(reportsState.dataRevision) { viewModel.ensureReportsComputed() }
    var showCloseConfirm by remember { mutableStateOf(false) }
    var backupPassphrase by remember { mutableStateOf("") }
    val activeFy = shellState.activeFiscalYear

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("السنة المالية والإغلاق السنوي", onBack)
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HesabatiCard {
                    Text("كيف يعمل الإغلاق السنوي في حساباتي؟", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "1) يتم أخذ نسخة احتياطية مشفرة قبل الإغلاق.\n" +
                            "2) يتم التحقق من توازن ميزان المراجعة 100%.\n" +
                            "3) يتم إقفال الحسابات المؤقتة فقط (الإيرادات والمصاريف) في حساب الأرباح المرحلة.\n" +
                            "4) تستمر الأرصدة الدائمة (النقد، الذهب، الديون، السلف والمقبوضات والمصاريف غير المعتمدة) دون أي ترحيل مزدوج أو فقدان تاريخ.\n" +
                            "5) تُفتح السنة الجديدة تلقائياً وتُقفل السنة القديمة ضد التعديل (عملية Idempotent تمنع التكرار).",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalHesabatiColors.current.textSecondary
                    )
                    if (activeFy != null) {
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { showCloseConfirm = true },
                            enabled = reportsState.isTrialBalanceBalanced,
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("close_fiscal_year_btn")
                        ) {
                            Icon(Icons.Filled.LockClock, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("إغلاق ${activeFy.label} وفتح السنة التالية")
                        }
                    }
                }
            }

            item { SectionHeader(title = "السنوات المالية") }
            items(reportsState.fiscalYears, key = { it.id }) { fy ->
                HesabatiCard {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(fy.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text("${ReportingEngine.formatDateArabic(fy.startDateEpochMs)} ⟵ ${ReportingEngine.formatDateArabic(fy.endDateEpochMs)}", style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                        }
                        StatusBadge(
                            text = if (fy.status == FiscalYearStatus.OPEN) "مفتوحة" else "مغلقة",
                            color = if (fy.status == FiscalYearStatus.OPEN) LocalHesabatiColors.current.income else LocalHesabatiColors.current.warning
                        )
                    }
                }
            }
        }
    }

    if (showCloseConfirm && activeFy != null) {
        var isClosingYear by remember(activeFy.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!isClosingYear) showCloseConfirm = false },
            title = { Text("تأكيد الإغلاق السنوي") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("أدخل كلمة استعادة (6 أحرف فأكثر) لأخذ نسخة احتياطية مشفرة موثّقة وإغلاق ${activeFy.label} ضمن قفل صيانة واحد:")
                    OutlinedTextField(
                        value = backupPassphrase,
                        onValueChange = { backupPassphrase = it },
                        label = { Text("كلمة استعادة النسخة قبل الإغلاق") },
                        enabled = !isClosingYear,
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isClosingYear && backupPassphrase.length >= 6,
                    onClick = {
                        val pass = backupPassphrase
                        isClosingYear = true
                        viewModel.closeFiscalYearWithBackup(
                            fiscalYearId = activeFy.id,
                            fiscalYearLabel = activeFy.label,
                            recoveryPassphrase = pass
                        ) { res ->
                            isClosingYear = false
                            if (res.isSuccess) {
                                backupPassphrase = ""
                                showCloseConfirm = false
                            }
                        }
                    }
                ) {
                    if (isClosingYear) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري الإغلاق...")
                    } else {
                        Text("تنفيذ الإغلاق")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isClosingYear, onClick = { showCloseConfirm = false }) { Text("إلغاء") } }
        )
    }
}

// =====================================================================
// 6. IMMUTABLE AUDIT LOG VIEWER
// =====================================================================

@Composable
private fun AuditLogSubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val reportsState by viewModel.reportsState.collectAsStateWithLifecycle()
    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("سجل التدقيق المحاسبي", onBack)
        if (reportsState.auditLogs.isEmpty()) {
            Box(Modifier.padding(16.dp)) {
                EmptyStateCard(
                    icon = Icons.Filled.Policy,
                    title = "لا توجد أحداث تدقيق بعد",
                    description = "سيتم تسجيل جميع العمليات المالية والتعديلات الحساسة هنا تلقائياً."
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(reportsState.auditLogs, key = { it.id }) { log ->
                    HesabatiCard {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(log.action, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Text(ReportingEngine.formatDateArabic(log.createdAtEpochMs), style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(log.summary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

// =====================================================================
// 7. ENCRYPTED BACKUP & RESTORE CENTER (.hesabati-backup + SAF / GOOGLE DRIVE)
// =====================================================================

@Composable
private fun BackupAndRestoreSubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val backupState by viewModel.backupState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var autoPassphrase by remember { mutableStateOf("") }
    var showAutoPassDialog by remember { mutableStateOf(false) }
    var pendingExportFile by remember { mutableStateOf<File?>(null) }
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    var restorePassphrase by remember { mutableStateOf("") }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var isCreatingBackup by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }

    val safExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val src = pendingExportFile
        if (uri != null && src != null) {
            scope.launch {
                val res = viewModel.backupEngine.exportBackupToUri(src, uri)
                viewModel.showMessage(
                    res.fold(
                        onSuccess = { "تم تصدير النسخة المشفرة بنجاح (${it / 1024} KB)" },
                        onFailure = { it.message ?: "فشل التصدير" }
                    )
                )
            }
        }
    }

    // FIX 16: Real persistent SAF folder selection via OpenDocumentTree() (creates unique dated files per backup)
    val safAutoTargetLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val permissionTaken = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.isSuccess
            if (permissionTaken) {
                viewModel.setBackupSafUri(uri.toString())
            } else {
                viewModel.showMessage(
                    "لم يمنح مزود التخزين صلاحية كتابة دائمة لهذا المجلد (مثل بعض إعدادات Google Drive). يمكنك اختيار مجلد محلي متزامن أو استخدام التصدير اليدوي المشفر."
                )
            }
        }
    }

    val safImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            restoreUri = uri
            restorePassphrase = ""
            showRestoreDialog = true
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("النسخ الاحتياطي المشفر والاستعادة", onBack)
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HesabatiCard {
                    Text("إنشاء نسخة احتياطية مشفرة (.hesabati-backup v3)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "تُشفّر قاعدة البيانات ومفتاح SQLCipher والتفضيلات المالية والمرفقات الداخلية معاً بتشفير تدفقي AES-256-GCM + PBKDF2 وفحص SHA-256 بعد تفريغ WAL الكامل.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalHesabatiColors.current.textSecondary
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("كلمة استعادة النسخة (6 أحرف على الأقل — احفظها بأمان)") },
                        enabled = !isCreatingBackup,
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("backup_passphrase_input")
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (isCreatingBackup) return@Button
                                val p = passphrase
                                isCreatingBackup = true
                                viewModel.runSafely(
                                    successMsg = "تم إنشاء النسخة الاحتياطية المشفرة بنجاح",
                                    operationKey = "create_manual_backup",
                                    onResult = { res ->
                                        isCreatingBackup = false
                                        if (res.isSuccess) passphrase = ""
                                    }
                                ) {
                                    viewModel.backupEngine.createLocalBackup(p, tier = "MANUAL")
                                }
                            },
                            enabled = !isCreatingBackup && passphrase.length >= 6,
                            modifier = Modifier.weight(1f).height(48.dp).testTag("create_local_backup_btn")
                        ) {
                            if (isCreatingBackup) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                Spacer(Modifier.width(6.dp))
                                Text("جاري النسخ...")
                            } else {
                                Icon(Icons.Filled.Save, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("نسخة محلية")
                            }
                        }
                        OutlinedButton(
                            onClick = { safImportLauncher.launch(arrayOf("*/*")) },
                            enabled = !isCreatingBackup && !isRestoring,
                            modifier = Modifier.weight(1f).height(48.dp).testTag("restore_backup_btn")
                        ) {
                            Icon(Icons.Filled.Restore, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("استعادة نسخة")
                        }
                    }
                }
            }

            item {
                HesabatiCard {
                    Text("النسخ الاحتياطي التلقائي اليومي (WorkManager)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    SettingToggleRow(
                        title = "تفعيل النسخ اليومي التلقائي",
                        subtitle = "يحتفظ بـ 7 يومية + 4 أسبوعية + 12 شهرية مع حماية النسخ اليدوية وما قبل الإغلاق والنسخ بانتظار التصدير",
                        checked = backupState.backupPrefs.dailyBackupEnabled
                    ) { viewModel.setDailyBackupEnabled(it) }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("عبارة التشفير للنسخ التلقائي", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = if (backupState.backupPrefs.hasAutoBackupPassphrase) "مضبوطة ومحمية داخل Android Keystore ✓" else "غير مضبوطة — يجب ضبطها ليتمكن النسخ التلقائي من العمل",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (backupState.backupPrefs.hasAutoBackupPassphrase) LocalHesabatiColors.current.income else LocalHesabatiColors.current.warning
                            )
                        }
                        Row {
                            TextButton(onClick = { showAutoPassDialog = true }) {
                                Text(if (backupState.backupPrefs.hasAutoBackupPassphrase) "تغيير" else "ضبط")
                            }
                            if (backupState.backupPrefs.hasAutoBackupPassphrase) {
                                TextButton(onClick = { viewModel.clearAutoBackupPassphrase() }) {
                                    Text("مسح", color = LocalHesabatiColors.current.expense)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("مجلد التصدير التلقائي عبر SAF", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = if (!backupState.backupPrefs.backupSafUri.isNullOrBlank()) {
                                    "مربوط بمجلد خارجي — يُنشئ ملفاً مؤرخاً مستقلاً لكل نسخة ✓"
                                } else {
                                    "اختياري — اختر مجلداً دائماً عبر SAF (في حال عدم دعم Google Drive للمجلدات الدائمة استخدم التصدير اليدوي)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalHesabatiColors.current.textSecondary
                            )
                            if (!backupState.backupPrefs.backupSafLastError.isNullOrBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "تنبيه التصدير السحابي: ${backupState.backupPrefs.backupSafLastError}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LocalHesabatiColors.current.expense
                                )
                            }
                        }
                        Row {
                            TextButton(onClick = { safAutoTargetLauncher.launch(null) }) {
                                Text("اختيار مجلد")
                            }
                            if (!backupState.backupPrefs.backupSafUri.isNullOrBlank()) {
                                TextButton(onClick = { viewModel.setBackupSafUri(null) }) {
                                    Text("إلغاء", color = LocalHesabatiColors.current.expense)
                                }
                            }
                        }
                    }
                }
            }

            item { SectionHeader(title = "النسخ الاحتياطية المحفوظة (${backupState.backupHistory.size})") }
            if (backupState.backupHistory.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Filled.CloudDone,
                        title = "لم يتم إنشاء نسخ احتياطية بعد",
                        description = "أنشئ أول نسخة مشفرة الآن لحماية بياناتك المالية."
                    )
                }
            } else {
                items(backupState.backupHistory, key = { it.id }) { bkp ->
                    val cloudStatusLabel = when (bkp.cloudExportStatus.uppercase()) {
                        "CLOUD_EXPORTED" -> "مصدّر خارجياً ✓"
                        "CLOUD_PENDING" -> "بانتظار التصدير الخارجي"
                        "CLOUD_FAILED" -> "فشل التصدير الخارجي"
                        else -> "محلي فقط"
                    }
                    val cloudStatusColor = when (bkp.cloudExportStatus.uppercase()) {
                        "CLOUD_EXPORTED" -> LocalHesabatiColors.current.income
                        "CLOUD_PENDING" -> LocalHesabatiColors.current.warning
                        "CLOUD_FAILED" -> LocalHesabatiColors.current.expense
                        else -> LocalHesabatiColors.current.textSecondary
                    }
                    HesabatiCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(bkp.fileName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(
                                    "${ReportingEngine.formatDateArabic(bkp.createdAtEpochMs)} • ${(bkp.sizeBytes / 1024).coerceAtLeast(1)} KB • ${bkp.retentionTags.ifBlank { bkp.tier }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LocalHesabatiColors.current.textSecondary
                                )
                                Text(
                                    text = buildString {
                                        append(cloudStatusLabel)
                                        if (!bkp.cloudLastError.isNullOrBlank()) append(" (${bkp.cloudLastError})")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cloudStatusColor
                                )
                            }
                            TextButton(onClick = {
                                val f = File(bkp.filePath)
                                if (f.exists()) {
                                    pendingExportFile = f
                                    safExportLauncher.launch(bkp.fileName)
                                } else {
                                    viewModel.showMessage("ملف النسخة غير موجود على الجهاز")
                                }
                            }) {
                                Icon(Icons.Filled.CloudUpload, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("تصدير / Drive")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAutoPassDialog) {
        AlertDialog(
            onDismissRequest = { showAutoPassDialog = false },
            title = { Text("عبارة النسخ الاحتياطي التلقائي") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("تُحفظ العبارة مشفّرة عبر Android Keystore لاستخدامها في النسخ اليومي التلقائي. احفظ نسخة منها لديك للاستعادة على جهاز جديد.")
                    OutlinedTextField(
                        value = autoPassphrase,
                        onValueChange = { autoPassphrase = it },
                        label = { Text("عبارة التشفير (6 أحرف فأكثر)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = autoPassphrase.length >= 6,
                    onClick = {
                        val p = autoPassphrase
                        viewModel.setAutoBackupPassphrase(p) { res ->
                            if (res.isSuccess) {
                                autoPassphrase = ""
                                showAutoPassDialog = false
                            }
                        }
                    }
                ) { Text("حفظ بأمان") }
            },
            dismissButton = { TextButton(onClick = { showAutoPassDialog = false }) { Text("إلغاء") } }
        )
    }

    if (showRestoreDialog && restoreUri != null) {
        AlertDialog(
            onDismissRequest = { if (!isRestoring) showRestoreDialog = false },
            title = { Text("استعادة نسخة مشفرة (استبدال ذرّي آمن)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("أدخل كلمة الاستعادة. سيتم التحقق من التشفير وSHA-256 وفحص سلامة قاعدة البيانات في منطقة عزل مؤقتة (Staging) مع سجل استرداد ونسخة تراجع قبل أي استبدال:")
                    OutlinedTextField(
                        value = restorePassphrase,
                        onValueChange = { restorePassphrase = it },
                        label = { Text("كلمة الاستعادة") },
                        enabled = !isRestoring,
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isRestoring && restorePassphrase.isNotBlank(),
                    onClick = {
                        val uri = restoreUri ?: return@Button
                        isRestoring = true
                        viewModel.runSafely(
                            successMsg = "تم استعادة النسخة الاحتياطية والتحقق من سلامتها بنجاح",
                            loadingLabel = "جاري فحص واستعادة النسخة الاحتياطية...",
                            operationKey = "restore_backup",
                            onResult = { res ->
                                isRestoring = false
                                if (res.isSuccess) {
                                    showRestoreDialog = false
                                    restorePassphrase = ""
                                }
                            }
                        ) {
                            viewModel.backupEngine.restoreFromUri(uri, restorePassphrase)
                        }
                    }
                ) {
                    if (isRestoring) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("جاري الاستعادة...")
                    } else {
                        Text("استعادة آمنة")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !isRestoring, onClick = { showRestoreDialog = false }) { Text("إلغاء") } }
        )
    }
}

// =====================================================================
// 8. SETTINGS, SECURITY & APPEARANCE
// =====================================================================

@Composable
private fun SettingsAndSecuritySubScreen(
    viewModel: HesabatiViewModel,
    onBack: () -> Unit
) {
    val settingsState by viewModel.settingsState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showPinDialog by remember { mutableStateOf(false) }
    var showDisablePinDialog by remember { mutableStateOf(false) }
    var currentPinInput by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenTopBar("الإعدادات والأمان والمظهر", onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HesabatiCard {
                Text("المظهر والتنسيق", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                SettingToggleRow("الوضع الداكن الفخم", "لوحة ألوان داكنة مريحة للعين غير سوداء مصمتة", settingsState.appearancePrefs.darkMode) {
                    viewModel.setDarkMode(it)
                }
                SettingToggleRow("استخدام الأرقام العربية (٠١٢٣)", "التبديل بين الأرقام الإنجليزية والعربية", settingsState.appearancePrefs.useArabicDigits) {
                    viewModel.setArabicDigits(it)
                }
                SettingToggleRow("إخفاء الأرصدة (وضع الخصوصية)", "إخفاء المبالغ مؤقتاً عند استخدام التطبيق أمام الآخرين", settingsState.appearancePrefs.hideBalances) {
                    viewModel.toggleHideBalances()
                }
                Spacer(Modifier.height(8.dp))
                Text("عملة التقييم الافتراضية لصافي الثروة:", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                ChipSelectorRow(
                    items = settingsState.currencies.map { it.code to it.code },
                    selectedKey = settingsState.financialPrefs.evaluationCurrency,
                    onSelect = { viewModel.setEvaluationCurrency(it) }
                )
            }

            HesabatiCard {
                Text("الأمان وحماية البيانات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                SettingToggleRow("منع لقطات الشاشة وتسجيلها (FLAG_SECURE)", "حماية شاشاتك المالية من الالتقاط", settingsState.securityPrefs.blockScreenshots) {
                    viewModel.setBlockScreenshots(it)
                }
                SettingToggleRow("فتح القفل بالبصمة (BiometricPrompt)", "استخدام بصمة الإصبع أو الوجه إلى جانب PIN", settingsState.securityPrefs.biometricEnabled) { enabled ->
                    if (!enabled) {
                        viewModel.setBiometricEnabled(false)
                    } else if (!settingsState.securityPrefs.pinEnabled) {
                        viewModel.setBiometricEnabled(true)
                    } else {
                        val activity = context as? androidx.fragment.app.FragmentActivity
                        val bm = androidx.biometric.BiometricManager.from(context)
                        val canBio = bm.canAuthenticate(
                            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                                androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
                        ) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
                        if (activity == null || !canBio) {
                            viewModel.showMessage("يرجى إعداد البصمة في إعدادات الجهاز أولاً لتفعيل هذا الخيار")
                        } else {
                            val executor = androidx.core.content.ContextCompat.getMainExecutor(context)
                            val prompt = androidx.biometric.BiometricPrompt(
                                activity,
                                executor,
                                object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                                    override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) {
                                        viewModel.setBiometricEnabled(true, biometricVerified = true)
                                    }
                                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                                        viewModel.showMessage(errString.toString())
                                    }
                                }
                            )
                            val info = androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                                .setTitle("تفعيل فتح القفل بالبصمة")
                                .setSubtitle("تحقق من بصمتك لتفعيل المصادقة البيومترية")
                                .setNegativeButtonText("إلغاء")
                                .build()
                            prompt.authenticate(info)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            currentPinInput = ""
                            newPin = ""
                            showPinDialog = true
                        },
                        modifier = Modifier.weight(1f).height(48.dp).testTag("configure_pin_btn")
                    ) {
                        Text(if (settingsState.securityPrefs.pinEnabled) "تغيير رمز PIN" else "تفعيل رمز PIN")
                    }
                    if (settingsState.securityPrefs.pinEnabled) {
                        OutlinedButton(
                            onClick = { viewModel.lockSession() },
                            modifier = Modifier.height(48.dp)
                        ) { Text("قفل الآن") }
                        TextButton(onClick = {
                            currentPinInput = ""
                            showDisablePinDialog = true
                        }) { Text("إلغاء PIN") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("مهلة القفل التلقائي عند الخروج (بالدقائق):", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                ChipSelectorRow(
                    items = listOf("0" to "فوري", "1" to "1 د", "5" to "5 د", "15" to "15 د"),
                    selectedKey = settingsState.securityPrefs.autoLockMinutes.toString(),
                    onSelect = { viewModel.setAutoLockMinutes(it.toIntOrNull() ?: 1) }
                )
            }

            HesabatiCard {
                Text("عن تطبيق حساباتي | HESABATI", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "أموالك تحت سيطرتك.\nنظام محاسبي وشخصي مستقل يعمل محلياً 100% بدون خوادم أو إنترنت، بمحرك قيد مزدوج حقيقي وقاعدة بيانات مشفّرة بالكامل (SQLCipher + Android Keystore).",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalHesabatiColors.current.textSecondary
                )
            }
        }
    }

    if (showPinDialog) {
        val isChanging = settingsState.securityPrefs.pinEnabled
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text(if (isChanging) "تغيير رمز PIN للحماية" else "تعيين رمز PIN للحماية") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isChanging) {
                        OutlinedTextField(
                            value = currentPinInput,
                            onValueChange = { if (it.length <= 6) currentPinInput = it.filter { c -> c.isDigit() } },
                            label = { Text("رمز PIN الحالي (مطلوب للتحقق)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = { if (it.length <= 6) newPin = it.filter { c -> c.isDigit() } },
                        label = { Text(if (isChanging) "رمز PIN الجديد (4 إلى 6 أرقام)" else "رمز PIN (4 إلى 6 أرقام)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isChanging) {
                            viewModel.changePin(currentPinInput, newPin) { res ->
                                if (res is SecurityManager.PinVerifyResult.Success) {
                                    currentPinInput = ""
                                    newPin = ""
                                    showPinDialog = false
                                }
                            }
                        } else {
                            viewModel.setPin(newPin) { res ->
                                if (res.isSuccess) {
                                    newPin = ""
                                    showPinDialog = false
                                }
                            }
                        }
                    },
                    enabled = newPin.length >= 4 && (!isChanging || currentPinInput.length >= 4)
                ) { Text("حفظ الرمز") }
            },
            dismissButton = { TextButton(onClick = { showPinDialog = false }) { Text("إلغاء") } }
        )
    }

    if (showDisablePinDialog) {
        AlertDialog(
            onDismissRequest = { showDisablePinDialog = false },
            title = { Text("تأكيد إلغاء رمز PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("لأمان حسابك، يجب التحقق من رمز PIN الحالي قبل إلغاء الحماية:")
                    OutlinedTextField(
                        value = currentPinInput,
                        onValueChange = { if (it.length <= 6) currentPinInput = it.filter { c -> c.isDigit() } },
                        label = { Text("رمز PIN الحالي") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = currentPinInput.length >= 4,
                    onClick = {
                        viewModel.disablePin(currentPinInput) { res ->
                            if (res is SecurityManager.PinVerifyResult.Success) {
                                currentPinInput = ""
                                showDisablePinDialog = false
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LocalHesabatiColors.current.expense)
                ) { Text("تأكيد الإلغاء") }
            },
            dismissButton = { TextButton(onClick = { showDisablePinDialog = false }) { Text("تراجع") } }
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = LocalHesabatiColors.current.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
