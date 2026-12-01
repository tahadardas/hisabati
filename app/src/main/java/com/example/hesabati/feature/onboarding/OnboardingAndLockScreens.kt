package com.example.hesabati.feature.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.example.R
import com.example.hesabati.core.designsystem.*
import com.example.hesabati.core.model.WalletAccessMode
import com.example.hesabati.core.model.WalletType
import com.example.hesabati.core.security.SecurityManager
import com.example.hesabati.viewmodel.AppShellUiState
import com.example.hesabati.viewmodel.HesabatiViewModel
import kotlinx.coroutines.launch
import java.math.BigDecimal

@Composable
fun OnboardingScreen(
    shellState: AppShellUiState,
    viewModel: HesabatiViewModel
) {
    var step by remember { mutableIntStateOf(0) }
    var evalCurrency by remember { mutableStateOf("USD") }
    var pinCode by remember { mutableStateOf("") }
    var walletName by remember { mutableStateOf("صندوق الجيب المشترك") }
    var walletCurrency by remember { mutableStateOf("USD") }
    var walletCurrencyCustomized by remember { mutableStateOf(false) }
    var walletType by remember { mutableStateOf(WalletType.POCKET_CASH) }
    var walletMode by remember { mutableStateOf(WalletAccessMode.SHARED) }
    var openingPersonal by remember { mutableStateOf("") }
    var companyName by remember { mutableStateOf("") }
    var companyCurrency by remember { mutableStateOf("SYP") }
    var accountantName by remember { mutableStateOf("") }
    var accountantWhatsapp by remember { mutableStateOf("") }
    var openingAdvance by remember { mutableStateOf("") }

    var showRestoreDialog by remember { mutableStateOf(false) }
    var restoreBytes by remember { mutableStateOf<ByteArray?>(null) }
    var restorePassphrase by remember { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()?.let { bytes ->
                restoreBytes = bytes
                showRestoreDialog = true
            }
        }
    }

    val focusManager = LocalFocusManager.current
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.systemBars
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                repeat(4) { idx ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (idx <= step) MaterialTheme.colorScheme.secondary
                                else MaterialTheme.colorScheme.outline
                            )
                    )
                }
            }

            when (step) {
                0 -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(
                                Brush.verticalGradient(
                                    listOf(HesabatiPalette.EmeraldDeep, Color(0xFF145245))
                                )
                            )
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Image(
                                painter = painterResource(R.drawable.hesabati_app_icon_1795608667631),
                                contentDescription = "شعار حساباتي",
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(20.dp))
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "حساباتي | HESABATI",
                                style = MaterialTheme.typography.headlineMedium,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "أموالك تحت سيطرتك.",
                                style = MaterialTheme.typography.titleMedium,
                                color = HesabatiPalette.AccentGold
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "نظام محاسبي هجين لإدارة أموالك الشخصية وعهد الشركات والمقبوضات والذهب دون إنترنت وبقاعدة بيانات مشفرة بالكامل.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.88f),
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    HesabatiCard {
                        Text("عملة التقييم الشخصية الافتراضية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "تُستخدم لحساب صافي الثروة الإجمالي بناءً على أسعار الصرف اليدوية التي تدخلها.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalHesabatiColors.current.textSecondary
                        )
                        Spacer(Modifier.height(10.dp))
                        ChipSelectorRow(
                            items = listOf("USD" to "دولار USD", "SYP" to "ليرة سورية SYP", "EUR" to "يورو EUR", "SAR" to "ريال SAR", "AED" to "درهم AED", "TRY" to "ليرة TRY"),
                            selectedKey = evalCurrency,
                            onSelect = {
                                evalCurrency = it
                                if (!walletCurrencyCustomized) walletCurrency = it
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = { restorePicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth().height(50.dp).testTag("onboarding_restore_button")
                    ) {
                        Icon(Icons.Filled.Restore, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("استعادة نسخة احتياطية سابقة (.hesabati-backup)")
                    }
                }

                1 -> {
                    HesabatiCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Filled.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                            Text("حماية البيانات والتشفير", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "قاعدة بياناتك مشفرة تلقائياً عبر SQLCipher ومفتاح محمي في Android Keystore. يمكنك تفعيل رمز PIN إضافي لقفل التطبيق (اختياري الآن ويمكن تغييره لاحقاً).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalHesabatiColors.current.textSecondary
                        )
                        Spacer(Modifier.height(14.dp))
                        OutlinedTextField(
                            value = pinCode,
                            onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pinCode = it },
                            label = { Text("رمز PIN (4 إلى 6 أرقام — اختياري)") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("onboarding_pin_input")
                        )
                    }
                }

                2 -> {
                    HesabatiCard {
                        Text("إنشاء المحفظة الأولى", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "المحفظة المشتركة تتيح حفظ أموالك الشخصية وأموال الشركات في نفس الجيب مع فصل كامل للملكية.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalHesabatiColors.current.textSecondary
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = walletName,
                            onValueChange = { walletName = it },
                            label = { Text("اسم المحفظة") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("onboarding_wallet_name")
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("عملة هذا الحساب (ثابتة — لا يقبل قيوداً إلا بعملته)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        ChipSelectorRow(
                            items = listOf("USD" to "USD ($)", "SYP" to "SYP (ل.س)", "EUR" to "EUR (€)", "TRY" to "TRY (₺)", "SAR" to "SAR (ر.س)", "AED" to "AED (د.إ)"),
                            selectedKey = walletCurrency,
                            onSelect = {
                                walletCurrency = it
                                walletCurrencyCustomized = true
                            }
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("نمط المحفظة", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        ChipSelectorRow(
                            items = WalletAccessMode.entries.map { it.name to it.labelAr },
                            selectedKey = walletMode.name,
                            onSelect = { walletMode = WalletAccessMode.valueOf(it) }
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("نوع المحفظة", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        ChipSelectorRow(
                            items = WalletType.entries.take(5).map { it.name to it.labelAr },
                            selectedKey = walletType.name,
                            onSelect = { walletType = WalletType.valueOf(it) }
                        )
                        Spacer(Modifier.height(12.dp))
                        AmountFieldWithCalculator(
                            value = openingPersonal,
                            onValueChange = { openingPersonal = it },
                            label = "الرصيد الشخصي الافتتاحي (اختياري)",
                            currencyCode = walletCurrency,
                            testTag = "onboarding_opening_balance"
                        )
                    }
                }

                3 -> {
                    HesabatiCard {
                        Text("إضافة شركة تعمل معها (اختياري)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "يمكنك إضافة شركة الآن أو تخطي هذه الخطوة وإضافة عدد غير محدود من الشركات لاحقاً.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalHesabatiColors.current.textSecondary
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = companyName,
                            onValueChange = { companyName = it },
                            label = { Text("اسم الشركة") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("onboarding_company_name")
                        )
                        Spacer(Modifier.height(8.dp))
                        ChipSelectorRow(
                            items = listOf("USD" to "USD ($)", "SYP" to "SYP (ل.س)", "EUR" to "EUR (€)", "TRY" to "TRY (₺)", "SAR" to "SAR (ر.س)"),
                            selectedKey = companyCurrency,
                            onSelect = { companyCurrency = it }
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = accountantName,
                            onValueChange = { accountantName = it },
                            label = { Text("اسم المحاسب الأساسي") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = accountantWhatsapp,
                            onValueChange = { accountantWhatsapp = it },
                            label = { Text("رقم واتساب المحاسب") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        AmountFieldWithCalculator(
                            value = openingAdvance,
                            onValueChange = { openingAdvance = it },
                            label = "رصيد سلفة افتتاحي بحوزتك (اختياري)",
                            currencyCode = companyCurrency,
                            testTag = "onboarding_opening_advance"
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (step > 0) {
                    OutlinedButton(
                        onClick = { step-- },
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) {
                        Text("السابق")
                    }
                }
                Button(
                    onClick = {
                        if (step < 3) {
                            step++
                        } else {
                            viewModel.finishOnboarding(
                                evalCurrency = evalCurrency,
                                walletName = walletName,
                                walletCurrency = walletCurrency,
                                walletType = walletType,
                                walletMode = walletMode,
                                openingPersonalAmount = openingPersonal.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                                companyName = companyName,
                                companyCurrency = companyCurrency,
                                accountantName = accountantName,
                                accountantWhatsapp = accountantWhatsapp,
                                openingAdvance = openingAdvance.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                                pinCode = pinCode.takeIf { it.length >= 4 }
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(1.5f)
                        .height(52.dp)
                        .testTag(if (step < 3) "onboarding_next_button" else "onboarding_finish_button")
                ) {
                    Text(
                        text = if (step < 3) "التالي" else "بدء استخدام حساباتي",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    if (showRestoreDialog && restoreBytes != null) {
        AlertDialog(
            onDismissRequest = { showRestoreDialog = false },
            title = { Text("استعادة النسخة المشفرة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("أدخل كلمة الاستعادة التي استخدمتها عند إنشاء النسخة الاحتياطية:")
                    OutlinedTextField(
                        value = restorePassphrase,
                        onValueChange = { restorePassphrase = it },
                        label = { Text("كلمة الاستعادة") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val bytes = restoreBytes ?: return@Button
                    scope.launch {
                        val res = viewModel.backupEngine.restoreFromEncryptedBytes(bytes, restorePassphrase)
                        viewModel.showMessage(res.getOrElse { it.message ?: "فشلت الاستعادة" })
                        if (res.isSuccess) {
                            viewModel.securityManager.completeOnboarding()
                            showRestoreDialog = false
                        }
                    }
                }) { Text("استعادة") }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreDialog = false }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
fun SecurityLockScreen(
    shellState: AppShellUiState,
    viewModel: HesabatiViewModel
) {
    var enteredPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun triggerBiometric() {
        val activity = context as? FragmentActivity ?: return
        val bm = BiometricManager.from(context)
        if (bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK) != BiometricManager.BIOMETRIC_SUCCESS) {
            errorMsg = "البصمة غير مفعّلة على هذا الجهاز"
            return
        }
        val executor = ContextCompat.getMainExecutor(context)
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                viewModel.unlockSession()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                errorMsg = errString.toString()
            }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("فتح تطبيق حساباتي")
            .setSubtitle("تأكيد الهوية للوصول إلى بياناتك المالية المشفرة")
            .setNegativeButtonText("استخدام رمز PIN")
            .build()
        prompt.authenticate(info)
    }

    LaunchedEffect(shellState.securityPrefs.biometricEnabled) {
        if (shellState.securityPrefs.biometricEnabled) triggerBiometric()
    }

    Scaffold(
        containerColor = HesabatiPalette.EmeraldDeep,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 24.dp)) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = "التطبيق مقفل", tint = HesabatiPalette.AccentGold, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.height(14.dp))
                Text("حساباتي مقفل", style = MaterialTheme.typography.headlineMedium, color = Color.White, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("أدخل رمز الحماية لمتابعة عملك", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.78f))
                Spacer(Modifier.height(22.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(6) { idx ->
                        val filled = idx < enteredPin.length
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(if (filled) HesabatiPalette.AccentGold else Color.White.copy(alpha = 0.28f))
                        )
                    }
                }
                if (errorMsg != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(errorMsg!!, color = Color(0xFFFFB4AB), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))
                rows.forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { digit ->
                            Surface(
                                onClick = {
                                    if (enteredPin.length < 6) {
                                        enteredPin += digit
                                        errorMsg = null
                                    }
                                },
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.12f),
                                modifier = Modifier.weight(1f).height(62.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(digit, style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        onClick = { if (shellState.securityPrefs.biometricEnabled) triggerBiometric() },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.08f),
                        modifier = Modifier.weight(1f).height(62.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Fingerprint, contentDescription = "بصمة الإصبع", tint = HesabatiPalette.AccentGold)
                        }
                    }
                    Surface(
                        onClick = { if (enteredPin.length < 6) enteredPin += "0" },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.12f),
                        modifier = Modifier.weight(1f).height(62.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("0", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                    Surface(
                        onClick = { if (enteredPin.isNotEmpty()) enteredPin = enteredPin.dropLast(1) },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.08f),
                        modifier = Modifier.weight(1f).height(62.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Backspace, contentDescription = "مسح", tint = Color.White)
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        scope.launch {
                            when (val res = viewModel.securityManager.verifyPin(enteredPin)) {
                                SecurityManager.PinVerifyResult.Success -> viewModel.unlockSession()
                                is SecurityManager.PinVerifyResult.Failed -> {
                                    enteredPin = ""
                                    errorMsg = "رمز غير صحيح — المحاولات المتبقية: ${res.remainingAttempts}"
                                }
                                is SecurityManager.PinVerifyResult.LockedOut -> {
                                    enteredPin = ""
                                    errorMsg = "تم القفل مؤقتاً لمدة ${res.secondsRemaining} ثانية لحماية بياناتك"
                                }
                                is SecurityManager.PinVerifyResult.CorruptedConfig -> {
                                    enteredPin = ""
                                    errorMsg = res.message
                                }
                            }
                        }
                    },
                    enabled = enteredPin.length >= 4,
                    colors = ButtonDefaults.buttonColors(containerColor = HesabatiPalette.AccentGold, contentColor = HesabatiPalette.EmeraldDeep),
                    modifier = Modifier.fillMaxWidth().height(52.dp).testTag("unlock_pin_button")
                ) {
                    Text("فتح التطبيق", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
