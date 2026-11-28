package com.example

import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.hesabati.HesabatiApplication
import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.designsystem.HesabatiTheme
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.feature.companies.CompaniesScreen
import com.example.hesabati.feature.dashboard.DashboardScreen
import com.example.hesabati.feature.more.MoreAndToolsScreen
import com.example.hesabati.feature.onboarding.OnboardingScreen
import com.example.hesabati.feature.onboarding.SecurityLockScreen
import com.example.hesabati.feature.personal.PersonalFinanceScreen
import com.example.hesabati.feature.transactions.QuickTransactionEntrySheet
import com.example.hesabati.feature.transactions.TransactionDetailSheet
import com.example.hesabati.feature.transactions.TransactionsScreen
import com.example.hesabati.viewmodel.HesabatiViewModel
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    private var backgroundedAtMs: Long = 0L
    private var activeViewModel: HesabatiViewModel? = null
    private var activeGeneration: Long = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as HesabatiApplication

        setContent {
            val recoveryError by app.recoveryErrorState.collectAsStateWithLifecycle()
            val recoveryBanner by app.recoveryBannerMessage.collectAsStateWithLifecycle()
            val dbGeneration by app.databaseGeneration.collectAsStateWithLifecycle()

            // FIX 09 & 11: Fail-closed Recovery Error Screen when startup recovery or rollback fails.
            if (recoveryError != null || !app.isDatabaseReady) {
                HesabatiTheme(darkTheme = false) {
                    RecoveryErrorScreen(
                        errorMessage = recoveryError ?: "قاعدة البيانات غير جاهزة حالياً — يلزم إتمام التعافي أولاً.",
                        onRetryRecovery = { app.retryStartupRecovery() },
                        onRestoreBackupUri = { uri, pass -> app.recoverByRestoringBackupUri(uri, pass) }
                    )
                }
                return@setContent
            }

            // FIX 12: On database generation change (e.g. after verified restore), clear ViewModelStore
            // so old ViewModels, coroutines, and Flow observers are actually cancelled and replaced!
            val viewModel = remember(dbGeneration) {
                if (activeGeneration != -1L && activeGeneration != dbGeneration) {
                    viewModelStore.clear()
                }
                activeGeneration = dbGeneration
                androidx.lifecycle.ViewModelProvider(
                    this@MainActivity,
                    HesabatiViewModel.Factory(app.repository, app.securityManager, app.backupEngine)
                )["hesabati_vm_gen_$dbGeneration", HesabatiViewModel::class.java].also {
                    activeViewModel = it
                }
            }
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            // Dynamically apply FLAG_SECURE based on user's security preference
            LaunchedEffect(uiState.prefs.blockScreenshots) {
                if (uiState.prefs.blockScreenshots) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            HesabatiTheme(darkTheme = uiState.prefs.darkMode) {
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(recoveryBanner) {
                    val banner = recoveryBanner
                    if (!banner.isNullOrBlank()) {
                        snackbarHostState.showSnackbar(banner, duration = SnackbarDuration.Long)
                        app.clearRecoveryBanner()
                    }
                }

                LaunchedEffect(uiState.snackbarMessage) {
                    val msg = uiState.snackbarMessage
                    if (!msg.isNullOrBlank()) {
                        snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
                        viewModel.clearSnackbar()
                    }
                }

                when {
                    !uiState.isLoaded -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "حساباتي",
                                    style = MaterialTheme.typography.headlineLarge,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(12.dp))
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }

                    !uiState.prefs.onboardingCompleted -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            OnboardingScreen(uiState = uiState, viewModel = viewModel)
                            SnackbarHost(
                                hostState = snackbarHostState,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                                    .imePadding()
                            )
                        }
                    }

                    uiState.isLocked -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            SecurityLockScreen(uiState = uiState, viewModel = viewModel)
                            SnackbarHost(
                                hostState = snackbarHostState,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                                    .imePadding()
                            )
                        }
                    }

                    else -> {
                        // FIX 12: Keying shell by dbGeneration resets all open financial forms/sheets on restore!
                        key(dbGeneration) {
                            HesabatiMainShell(
                                uiState = uiState,
                                viewModel = viewModel,
                                snackbarHostState = snackbarHostState
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundedAtMs = System.currentTimeMillis()
    }

    override fun onResume() {
        super.onResume()
        val vm = activeViewModel ?: return
        val state = vm.uiState.value
        if (state.prefs.pinEnabled && backgroundedAtMs > 0L) {
            val elapsedMs = System.currentTimeMillis() - backgroundedAtMs
            val thresholdMs = state.prefs.autoLockMinutes * 60_000L
            if (elapsedMs >= thresholdMs) {
                vm.lockSession()
            }
        }
    }
}

@Composable
private fun RecoveryErrorScreen(
    errorMessage: String,
    onRetryRecovery: suspend () -> Boolean,
    onRestoreBackupUri: suspend (Uri, String) -> Result<String>
) {
    val scope = rememberCoroutineScope()
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var passphrase by remember { mutableStateOf("") }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            selectedUri = uri
            statusMessage = null
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.systemBars
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Filled.WarningAmber,
                contentDescription = "حالة تعافي مطلوبة",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "وضع حماية البيانات والتعافي",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(16.dp)
                )
            }
            if (!statusMessage.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = statusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    if (isBusy) return@Button
                    isBusy = true
                    statusMessage = null
                    scope.launch {
                        val ok = onRetryRecovery()
                        isBusy = false
                        if (!ok) {
                            statusMessage = "لم ينجح التعافي التلقائي بعد — يمكنك الاستعادة من ملف نسخة احتياطية سليمة."
                        }
                    }
                },
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("recovery_retry_button")
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("إعادة محاولة التعافي التلقائي")
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { openBackupLauncher.launch(arrayOf("*/*")) },
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("recovery_select_backup_button")
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("استعادة من ملف نسخة احتياطية (.hesabati-backup)")
            }
            if (isBusy) {
                Spacer(Modifier.height(16.dp))
                CircularProgressIndicator()
            }
        }
    }

    selectedUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) selectedUri = null },
            title = { Text("أدخل كلمة الاستعادة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "سيتم التحقق الكامل من التشفير وChecksum وسلامة قاعدة البيانات قبل الاستبدال.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("مفتاح الاستعادة") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy && passphrase.length >= 6,
                    onClick = {
                        isBusy = true
                        scope.launch {
                            val res = onRestoreBackupUri(uri, passphrase)
                            isBusy = false
                            selectedUri = null
                            passphrase = ""
                            statusMessage = res.fold(
                                onSuccess = { it },
                                onFailure = { it.message ?: "فشلت الاستعادة من الملف المحدد" }
                            )
                        }
                    }
                ) {
                    Text("استعادة")
                }
            },
            dismissButton = {
                TextButton(enabled = !isBusy, onClick = { selectedUri = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

private data class NavTabItem(
    val index: Int,
    val label: String,
    val icon: ImageVector,
    val tag: String
)

@Composable
private fun HesabatiMainShell(
    uiState: com.example.hesabati.viewmodel.HesabatiUiState,
    viewModel: HesabatiViewModel,
    snackbarHostState: SnackbarHostState
) {
    var currentTab by remember { mutableIntStateOf(0) }
    var moreInitialSubRoute by remember { mutableStateOf<String?>(null) }
    var personalInitialTab by remember { mutableStateOf<Int?>(null) }
    var personalInitialDebtDirection by remember { mutableStateOf<DebtDirection?>(null) }
    var activeEntryType by remember { mutableStateOf<TransactionType?>(null) }
    var resumeDraftOnOpen by remember { mutableStateOf(false) }
    var selectedTransaction by remember { mutableStateOf<FinancialTransactionEntity?>(null) }
    var editingTransaction by remember { mutableStateOf<FinancialTransactionEntity?>(null) }

    fun openNewEntry(type: TransactionType, resumeSavedDraft: Boolean = false) {
        val draft = uiState.savedDraft
        val shouldResume = resumeSavedDraft || (draft != null && draft.toTransactionType() == type)
        resumeDraftOnOpen = shouldResume
        activeEntryType = if (shouldResume && draft != null) draft.toTransactionType() else type
    }

    val navTabs = remember {
        listOf(
            NavTabItem(0, "الرئيسية", Icons.Filled.Home, "nav_tab_dashboard"),
            NavTabItem(1, "الحركات", Icons.Filled.ReceiptLong, "nav_tab_transactions"),
            NavTabItem(2, "الشركات", Icons.Filled.BusinessCenter, "nav_tab_companies"),
            NavTabItem(3, "أموالي", Icons.Filled.AccountBalanceWallet, "nav_tab_personal"),
            NavTabItem(4, "المزيد", Icons.Filled.GridView, "nav_tab_more")
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 840.dp

        val mainContent: @Composable (PaddingValues) -> Unit = { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
            ) {
                when (currentTab) {
                    0 -> DashboardScreen(
                        uiState = uiState,
                        viewModel = viewModel,
                        onQuickAction = { openNewEntry(it, resumeSavedDraft = false) },
                        onResumeDraft = {
                            val draftType = uiState.savedDraft?.toTransactionType() ?: TransactionType.PERSONAL_EXPENSE
                            openNewEntry(draftType, resumeSavedDraft = true)
                        },
                        onNavigateTab = { currentTab = it },
                        onNavigateSubRoute = { sub ->
                            moreInitialSubRoute = sub
                            currentTab = 4
                        },
                        onOpenDebts = { dir ->
                            personalInitialTab = 4
                            personalInitialDebtDirection = dir
                            currentTab = 3
                        },
                        onSelectTransaction = { selectedTransaction = it }
                    )
                    1 -> TransactionsScreen(
                        uiState = uiState,
                        viewModel = viewModel,
                        onSelectTransaction = { selectedTransaction = it },
                        onOpenNewEntry = { openNewEntry(it, resumeSavedDraft = false) },
                        onResumeDraft = {
                            val draftType = uiState.savedDraft?.toTransactionType() ?: TransactionType.PERSONAL_EXPENSE
                            openNewEntry(draftType, resumeSavedDraft = true)
                        }
                    )
                    2 -> CompaniesScreen(
                        uiState = uiState,
                        viewModel = viewModel,
                        onQuickAction = { openNewEntry(it, resumeSavedDraft = false) }
                    )
                    3 -> PersonalFinanceScreen(
                        uiState = uiState,
                        viewModel = viewModel,
                        onQuickAction = { openNewEntry(it, resumeSavedDraft = false) },
                        initialTab = personalInitialTab,
                        onConsumeInitialTab = { personalInitialTab = null },
                        initialDebtDirection = personalInitialDebtDirection,
                        onConsumeInitialDebtDirection = { personalInitialDebtDirection = null }
                    )
                    4 -> MoreAndToolsScreen(
                        uiState = uiState,
                        viewModel = viewModel,
                        initialSubRoute = moreInitialSubRoute,
                        onConsumeInitialSubRoute = { moreInitialSubRoute = null }
                    )
                }
            }
        }

        if (useRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    header = {
                        FloatingActionButton(
                            onClick = {
                                val draft = uiState.savedDraft
                                if (draft != null) openNewEntry(draft.toTransactionType(), resumeSavedDraft = true)
                                else openNewEntry(TransactionType.CUSTOMER_COLLECTION, resumeSavedDraft = false)
                            },
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary,
                            modifier = Modifier.testTag("fab_add_transaction")
                        ) {
                            Icon(
                                if (uiState.savedDraft != null) Icons.Filled.Drafts else Icons.Filled.Add,
                                contentDescription = if (uiState.savedDraft != null) "إكمال المسودة المحفوظة" else "حركة جديدة"
                            )
                        }
                    }
                ) {
                    navTabs.forEach { tab ->
                        NavigationRailItem(
                            selected = currentTab == tab.index,
                            onClick = { currentTab = tab.index },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag(tab.tag)
                        )
                    }
                }
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    contentWindowInsets = WindowInsets.systemBars
                ) { inner -> mainContent(inner) }
            }
        } else {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                contentWindowInsets = WindowInsets.systemBars,
                floatingActionButton = {
                    val draft = uiState.savedDraft
                    if (draft != null) {
                        ExtendedFloatingActionButton(
                            onClick = { openNewEntry(draft.toTransactionType(), resumeSavedDraft = true) },
                            icon = { Icon(Icons.Filled.Drafts, contentDescription = "إكمال المسودة المحفوظة") },
                            text = { Text("إكمال المسودة", fontWeight = FontWeight.Bold) },
                            shape = RoundedCornerShape(18.dp),
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary,
                            modifier = Modifier.testTag("fab_add_transaction")
                        )
                    } else {
                        FloatingActionButton(
                            onClick = { openNewEntry(TransactionType.CUSTOMER_COLLECTION, resumeSavedDraft = false) },
                            shape = RoundedCornerShape(18.dp),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.testTag("fab_add_transaction")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = "إضافة حركة مالية")
                        }
                    }
                },
                bottomBar = {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 2.dp
                        ) {
                            navTabs.forEach { tab ->
                                NavigationBarItem(
                                    selected = currentTab == tab.index,
                                    onClick = { currentTab = tab.index },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label, maxLines = 1, fontWeight = if (currentTab == tab.index) FontWeight.Bold else FontWeight.Normal) },
                                    modifier = Modifier.testTag(tab.tag)
                                )
                            }
                        }
                    }
                }
            ) { inner -> mainContent(inner) }
        }
    }

    // Universal Quick Entry Bottom Sheet
    activeEntryType?.let { type ->
        QuickTransactionEntrySheet(
            initialType = type,
            uiState = uiState,
            viewModel = viewModel,
            resumeDraft = resumeDraftOnOpen,
            onDismiss = {
                activeEntryType = null
                resumeDraftOnOpen = false
            }
        )
    }

    // Transaction Double-Entry Detail, Pre-Closing Edit & Reversal Sheet
    selectedTransaction?.let { tx ->
        TransactionDetailSheet(
            transaction = tx,
            uiState = uiState,
            viewModel = viewModel,
            onEditTransaction = { toEdit ->
                selectedTransaction = null
                editingTransaction = toEdit
            },
            onDismiss = { selectedTransaction = null }
        )
    }

    // Pre-Daily-Closing Transaction Edit Sheet
    editingTransaction?.let { tx ->
        QuickTransactionEntrySheet(
            initialType = tx.transactionType,
            uiState = uiState,
            viewModel = viewModel,
            editingTransaction = tx,
            onDismiss = { editingTransaction = null }
        )
    }
}
